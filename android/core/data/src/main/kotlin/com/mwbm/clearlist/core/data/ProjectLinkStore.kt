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
) {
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
    }

    /**
     * A shared project: added on the server now, or not at all. A personal one: kept on the device. Throws [ProjectError],
     * or [IOException] offline.
     */
    public suspend fun add(
        listId: UUID,
        role: ProjectRole,
        projectId: UUID,
    ) {
        withContext(AccountOperation(auth.accountLease)) {
            val project = store.list(projectId, scope) ?: return@withContext
            if (!isShared(project)) {
                keep(LocalProjectLink.Kind.LIST, listId, role, projectId)
                return@withContext
            }
            val target = store.list(listId, scope) ?: throw ProjectError(ProjectWire.Refusal.TargetUnavailable)
            upload(target)
            write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, role, listId, null))
            refresh(projectId)
        }
    }

    /** A recipe saved on this device has no row on the server, so its link stays here. */
    public suspend fun addRecipe(
        recipeId: UUID,
        role: ProjectRole,
        projectId: UUID,
    ) {
        keep(LocalProjectLink.Kind.RECIPE, recipeId, role, projectId)
    }

    private suspend fun keep(
        kind: LocalProjectLink.Kind,
        target: UUID,
        role: ProjectRole,
        projectId: UUID,
        id: UUID = UUID.randomUUID(),
    ) {
        var full = false
        store.updateList(projectId, scope) { project ->
            val local = project.projectLinks
            full = false
            when {
                local.any { it.target == target && it.role == role } -> project
                local.size >= ProjectLayout.MAX_LINKS -> project.also { full = true }
                else ->
                    project.copy(
                        projectLinks = local + LocalProjectLink(id = id, role = role, kind = kind, target = target),
                        updatedAt = clock(),
                    )
            }
        }
        if (full) throw ProjectError(ProjectWire.Refusal.TooMany)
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
            val pending = project.projectLinks.filter { it.kind == LocalProjectLink.Kind.LIST }
            if (pending.isEmpty() || !uploading.add(projectId)) return@withContext
            try {
                for (link in pending) {
                    val target = store.list(link.target, scope)
                    var done = target == null
                    if (target != null) {
                        try {
                            upload(target)
                            write(ProjectWire.ADD_PATH, ProjectWire.addBody(projectId, link.role, link.target, null))
                            done = true
                        } catch (e: ProjectError) {
                            // It can never go: drop it rather than ask again for good.
                            done = e.refusal == ProjectWire.Refusal.TargetUnavailable || e.refusal == ProjectWire.Refusal.NotLinkable
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Offline: it stays for the next time.
                        }
                    }
                    if (done) drop(link.id, projectId)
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
        return projectId in byProject.value || unavailable.value
    }

    /**
     * Stop Sharing: the server forgets the links, so the ones this person can open stay on the device, under their own
     * ids: a planned meal names its recipe by the link.
     */
    internal suspend fun keepOnDevice(projectId: UUID) {
        val open = byProject.value[projectId]?.links ?: return
        for (link in open) {
            val target = link.targetId ?: continue
            if (link.state != ProjectWire.Link.State.OPEN || link.kind == "recipe") continue
            try {
                keep(LocalProjectLink.Kind.LIST, target, link.role, projectId, link.id)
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
