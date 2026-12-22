package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.ProjectError
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.RecipeSharingError
import com.mwbm.clearlist.core.network.RecipeWire
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * A project's links to lists, trips and recipes (docs/API_CONTRACT.md §14.2-§14.6; iOS `ProjectLinkStore`,
 * ServicesProjectLinks.swift). A shared project's are the server's, read and written through three RPCs: online only,
 * never queued, and kept in memory only, so no name of someone else's target is stored. A personal project's stay on the
 * device (`ClearList.projectLinks`) until it is shared; then the targets are uploaded and the links added. A server
 * without the migration (404 PGRST202) hides them.
 */
public class ProjectLinkStore internal constructor(
    private val auth: AuthClient,
    private val backend: SharedListBackend,
    private val store: SharedListStore,
    private val clock: () -> Instant,
    /** What the shared plans' recipe links lead to (§16). */
    public val recipes: RecipeShareStore,
) {
    /**
     * Rewrites the link ids held by a plan's meals and by what it put on [targetId] (§16.1), before the local links are
     * dropped. The engine sets it: the items are its to edit and send.
     */
    internal var moveLinks: suspend (projectId: UUID, ids: Map<UUID, UUID>, targetId: UUID) -> Unit = { _, _, _ -> }

    private val byProject = MutableStateFlow<Map<UUID, ProjectWire.Links>>(emptyMap())

    /** The links of the shared projects on screen or seen this run. */
    public val links: StateFlow<Map<UUID, ProjectWire.Links>> get() = byProject.asStateFlow()

    private val unavailable = MutableStateFlow(false)

    /** The server has no link functions: controls for them stay hidden. */
    public val isUnavailable: StateFlow<Boolean> get() = unavailable.asStateFlow()

    private val uploading = HashSet<UUID>()

    private val scope: String get() = auth.accountLease.scope

    /** Whether the project's links are the server's. */
    public fun isShared(project: ClearList): Boolean =
        project.isSharedRemotely && project.isVisible(scope) && project.shareRole != ShareRole.REVOKED

    public suspend fun refresh(projectId: UUID) {
        if (!auth.isAuthenticated) return
        val lease = auth.accountLease
        try {
            val fetched = withContext(AccountOperation(lease)) { fetch(projectId) }
            if (lease != auth.accountLease) return
            byProject.update { it + (projectId to fetched) }
            unavailable.value = false
        } catch (e: ProjectError) {
            if (e.refusal == ProjectWire.Refusal.Unavailable) {
                unavailable.value = true
                forget(projectId)
            } else if (e.refusal == ProjectWire.Refusal.Forbidden) {
                forget(projectId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: what was read this run stays.
        }
    }

    /** Foreground: a target renamed, unshared or deleted doesn't touch the project. */
    public suspend fun refreshAll() {
        for (id in byProject.value.keys) refresh(id)
    }

    internal fun forget(projectId: UUID) {
        byProject.update { it - projectId }
    }

    internal fun reset() {
        byProject.value = emptyMap()
        unavailable.value = false
        recipes.reset()
    }

    /**
     * A shared project: added on the server now, or not at all. A personal one: kept on the device. Throws [ProjectError],
     * or [IOException] offline. Returns the new link's id, so it can be taken back even when the links can't be re-read.
     */
    public suspend fun add(
        listId: UUID,
        role: ProjectRole,
        projectId: UUID,
    ): UUID? =
        withContext(AccountOperation(auth.accountLease)) {
            val project = store.list(projectId, scope) ?: return@withContext null
            if (!isShared(project)) return@withContext keep(LocalProjectLink.Kind.LIST, listId, role, projectId)
            val target = store.list(listId, scope) ?: throw ProjectError(ProjectWire.Refusal.TargetUnavailable)
            upload(target)
            val reply = write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, role, listId, null))
            refresh(projectId)
            ProjectWire.addedLink(reply.body)
        }

    /** A personal project's link to a recipe on this device. A shared one's is made by [linkRecipe]. */
    public suspend fun addRecipe(
        recipeId: UUID,
        role: ProjectRole,
        projectId: UUID,
    ) {
        keep(LocalProjectLink.Kind.RECIPE, recipeId, role, projectId)
    }

    /**
     * The project's link to the person's own recipe, made if there is none: what a meal holds. On a shared project the
     * recipe goes to the server first, and linking shares nothing. Without the server's functions the link stays here,
     * unless [serverOnly] asks for the refusal instead. [role] null: any link to it will do, else one is made for the menu.
     */
    public suspend fun linkRecipe(
        recipeId: UUID,
        projectId: UUID,
        role: ProjectRole? = null,
        serverOnly: Boolean = false,
    ): UUID =
        withContext(AccountOperation(auth.accountLease)) {
            val project = store.list(projectId, scope) ?: throw ProjectError(ProjectWire.Refusal.TargetUnavailable)
            val held = project.projectLinks.firstOrNull { it.target == recipeId && (role == null || it.role == role) }
            if (held != null) return@withContext held.id
            val made = role ?: ProjectRole.MENU
            if (!isShared(project) || unavailable.value) {
                if (serverOnly && isShared(project)) throw ProjectError(ProjectWire.Refusal.Unavailable)
                return@withContext keep(LocalProjectLink.Kind.RECIPE, recipeId, made, projectId)
            }
            byProject.value[projectId]
                ?.links
                ?.firstOrNull { it.targetId == recipeId && (role == null || it.role == role) }
                ?.let { return@withContext it.id }
            try {
                if (!recipes.publish(recipeId)) throw RecipeSharingError(RecipeWire.Refusal.Conflict)
                val reply = write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, made, null, recipeId))
                refresh(projectId)
                recipes.refresh(projectId)
                ProjectWire.addedLink(reply.body) ?: throw ProjectError(ProjectWire.Refusal.Other(reply.status))
            } catch (e: RecipeSharingError) {
                if (e.refusal != RecipeWire.Refusal.Unavailable || serverOnly) throw e
                keep(LocalProjectLink.Kind.RECIPE, recipeId, made, projectId)
            }
        }

    /** The plan's link to a shopping list, made if there is none: what a shopping item holds. */
    public suspend fun linkShoppingList(
        listId: UUID,
        projectId: UUID,
    ): UUID =
        withContext(AccountOperation(auth.accountLease)) {
            val project = store.list(projectId, scope) ?: throw ProjectError(ProjectWire.Refusal.TargetUnavailable)
            project.projectLinks.firstOrNull { it.target == listId }?.let { return@withContext it.id }
            if (isShared(project)) {
                byProject.value[projectId]
                    ?.links
                    ?.firstOrNull { it.targetId == listId && it.role == ProjectRole.SHOPPING }
                    ?.let { return@withContext it.id }
            }
            if (!isShared(project) || unavailable.value) {
                return@withContext keep(LocalProjectLink.Kind.LIST, listId, ProjectRole.SHOPPING, projectId)
            }
            val target = store.list(listId, scope) ?: throw ProjectError(ProjectWire.Refusal.TargetUnavailable)
            upload(target)
            val reply = write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, ProjectRole.SHOPPING, listId, null))
            refresh(projectId)
            ProjectWire.addedLink(reply.body) ?: throw ProjectError(ProjectWire.Refusal.Other(reply.status))
        }

    private suspend fun keep(
        kind: LocalProjectLink.Kind,
        target: UUID,
        role: ProjectRole,
        projectId: UUID,
        id: UUID = UUID.randomUUID(),
    ): UUID {
        var full = false
        var kept = id
        store.updateList(projectId, scope) { project ->
            val local = project.projectLinks
            val held = local.firstOrNull { it.target == target && it.role == role }
            full = false
            kept = held?.id ?: id
            when {
                held != null -> project
                local.size >= ProjectLayout.MAX_LINKS -> project.also { full = true }
                else ->
                    project.copy(
                        projectLinks = local + LocalProjectLink(id = id, role = role, kind = kind, target = target),
                        updatedAt = clock(),
                    )
            }
        }
        if (full) throw ProjectError(ProjectWire.Refusal.TooMany)
        return kept
    }

    public suspend fun remove(
        linkId: UUID,
        projectId: UUID,
    ) {
        withContext(AccountOperation(auth.accountLease)) {
            val project = store.list(projectId, scope) ?: return@withContext
            if (project.projectLinks.any { it.id == linkId }) {
                drop(linkId, projectId)
                return@withContext
            }
            write(ProjectWire.REMOVE_PATH, ProjectWire.removeBody(projectId, linkId))
            refresh(projectId)
        }
    }

    private suspend fun drop(
        linkId: UUID,
        projectId: UUID,
    ) {
        store.updateList(projectId, scope) {
            it.copy(projectLinks = it.projectLinks.filterNot { link -> link.id == linkId }, updatedAt = clock())
        }
    }

    /** After a project is shared, and again when it opens: the links kept on the device go up, each once. */
    public suspend fun uploadPending(projectId: UUID) {
        withContext(AccountOperation(auth.accountLease)) {
            val project = store.list(projectId, scope) ?: return@withContext
            if (!isShared(project) || project.shareRole == ShareRole.VIEWER || unavailable.value) return@withContext
            val pending = project.projectLinks
            if (pending.isEmpty() || !uploading.add(projectId)) return@withContext
            try {
                for (link in pending) {
                    var newId: UUID? = null
                    val done =
                        when (link.kind) {
                            LocalProjectLink.Kind.LIST -> {
                                val target = store.list(link.target, scope)
                                if (target == null) {
                                    true
                                } else {
                                    try {
                                        upload(target)
                                        val reply =
                                            write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, link.role, link.target, null))
                                        newId = ProjectWire.addedLink(reply.body)
                                        true
                                    } catch (e: ProjectError) {
                                        // It can never go: drop it rather than ask again for good.
                                        e.refusal == ProjectWire.Refusal.TargetUnavailable ||
                                            e.refusal == ProjectWire.Refusal.NotLinkable
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        false // Offline: it stays for the next time.
                                    }
                                }
                            }

                            // The recipe goes up first. Anything that stops it leaves the link here, under its own id.
                            LocalProjectLink.Kind.RECIPE -> {
                                try {
                                    if (recipes.publish(link.target)) {
                                        val reply =
                                            write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, link.role, null, link.target))
                                        newId = ProjectWire.addedLink(reply.body)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // Offline, refused, or a server without the functions.
                                }
                                newId != null
                            }
                        }
                    if (!done) continue
                    // Its meals and shopping items follow the link's new id in the same step (§16.1).
                    newId?.let { moveLinks(projectId, mapOf(link.id to it), link.target) }
                    drop(link.id, projectId)
                }
            } finally {
                uploading -= projectId
            }
            refresh(projectId)
        }
    }

    /** Before Stop Sharing: the links as the server has them now. False when they can't be read, so nothing is lost. */
    internal suspend fun readBeforeUnsharing(projectId: UUID): Boolean {
        forget(projectId)
        refresh(projectId)
        recipes.refresh(projectId)
        return projectId in byProject.value || unavailable.value
    }

    /**
     * Stop Sharing: the server forgets the links, so the ones this person can open stay on the device, under their own
     * ids: a planned meal names its recipe by the link, and shopping items name their list's. Someone else's recipe can't
     * be opened without the link, so it isn't kept.
     */
    internal suspend fun keepOnDevice(projectId: UUID) {
        val open = byProject.value[projectId]?.links ?: return
        val others =
            recipes.linked.value[projectId]
                .orEmpty()
                .filterNot { it.mine }
                .mapTo(HashSet()) { it.linkId }
        for (link in open) {
            val target = link.targetId ?: continue
            if (link.state != ProjectWire.Link.State.OPEN || link.id in others) continue
            val kind = if (link.kind == "recipe") LocalProjectLink.Kind.RECIPE else LocalProjectLink.Kind.LIST
            try {
                keep(kind, target, link.role, projectId, link.id)
            } catch (_: ProjectError) {
                return // Full.
            }
        }
    }

    private suspend fun fetch(projectId: UUID): ProjectWire.Links {
        val reply = write(ProjectWire.LINKS_PATH, ProjectWire.linksBody(projectId))
        return ProjectWire.links(reply.body) ?: throw IOException("clearlist_project_links: unreadable reply")
    }

    private suspend fun write(
        path: String,
        body: JsonObject,
    ): HttpResponse {
        val reply = backend.projectCall(path, body)
        if (reply.status !in 200..299) throw ProjectError(ProjectWire.refusal(reply.status, reply.body))
        return reply
    }

    /** A personal target gets a row only its owner can read, as the personal backup sends it, with the lists it sits in. */
    private suspend fun upload(target: ClearList) {
        if (target.isSharedRemotely) return
        val account = scope
        val userId = auth.currentUserId?.lowercase()
        if ((target.backupAccountScope != ClearList.UNASSIGNED_SCOPE && target.backupAccountScope != account) || userId == null) {
            throw ProjectError(ProjectWire.Refusal.TargetUnavailable)
        }
        val chain = mutableListOf(target)
        while (chain.size < 6) {
            val above = chain.last().parentListId ?: chain.last().groupId ?: break
            val parent = store.list(above, account)?.takeIf { !it.isSharedRemotely } ?: break
            chain += parent
        }
        val rows =
            chain.mapNotNull { list ->
                store.updateList(list.id, account) { it.copy(backupAccountScope = account) }
                store.updateList(list.id, account) { it.fitServerBounds() }
            }
        backend.upsertListRows(rows.map { SupabaseRows.list(it, userId, soleWriter = true, backup = true) })
    }
}
