package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.applying
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.RecipeSharingError
import com.mwbm.clearlist.core.network.RecipeWire
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * The recipes of the shared plans seen this run, and the writes of the person's own (docs/API_CONTRACT.md §16.3-§16.5; iOS
 * `RecipeShareStore`, ServicesRecipeSharing.swift). Online only, never queued. Someone else's recipe is held in memory only,
 * never written into the library. A server without the migration (404 PGRST202) hides sharing; the plan still works.
 */
public class RecipeShareStore internal constructor(
    private val auth: AuthClient,
    private val backend: SharedListBackend,
    private val recipes: RecipeStore?,
    private val clock: () -> Instant,
) {
    private val byProject = MutableStateFlow<Map<UUID, List<RecipeWire.Linked>>>(emptyMap())

    /** The recipes each shared plan seen this run lets this person open. */
    public val linked: StateFlow<Map<UUID, List<RecipeWire.Linked>>> get() = byProject.asStateFlow()

    private val unavailable = MutableStateFlow(false)

    /** The server has no recipe functions: sharing stays hidden. */
    public val isUnavailable: StateFlow<Boolean> get() = unavailable.asStateFlow()

    /** Other people's recipes, as last read. */
    private val reads = ConcurrentHashMap<UUID, RecipeWire.Read>()

    internal fun reset() {
        byProject.value = emptyMap()
        reads.clear()
        unavailable.value = false
    }

    /** The plan's recipes the person can open. Offline, what was read this run stays. */
    public suspend fun refresh(projectId: UUID) {
        if (!auth.isAuthenticated) return
        val lease = auth.accountLease
        try {
            val reply = withContext(AccountOperation(lease)) { call(RecipeWire.LINKED_PATH, RecipeWire.linkedBody(projectId)) }
            val fetched = RecipeWire.linked(reply.body) ?: return
            if (lease != auth.accountLease) return
            byProject.update { it + (projectId to fetched) }
            unavailable.value = false
            // A recipe no longer shared, or edited since, isn't shown from memory.
            val open =
                byProject.value.values
                    .flatten()
                    .groupBy({ it.recipeId }, { it.revision })
                    .mapValues { it.value.max() }
            reads.entries.removeAll { open[it.key] != it.value.revision }
        } catch (e: RecipeSharingError) {
            if (e.refusal == RecipeWire.Refusal.Unavailable) unavailable.value = true
            if (e.refusal == RecipeWire.Refusal.Unavailable || e.refusal == RecipeWire.Refusal.Forbidden) {
                byProject.update { it - projectId }
                reads.clear()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: what was read this run stays.
        }
    }

    /** Someone's recipe, to show while the plan is open. Throws [RecipeSharingError], or [IOException] offline. */
    public suspend fun read(recipeId: UUID): RecipeWire.Read {
        reads[recipeId]?.let { return it }
        val lease = auth.accountLease
        val read = withContext(AccountOperation(lease)) { fetch(recipeId) }
        if (lease == auth.accountLease) reads[recipeId] = read
        return read
    }

    /**
     * Sends the author's recipe: before its first link on a shared plan, and after each edit from then on. False for a
     * conflict: another device saved since, and the person chooses ([resolve]).
     */
    public suspend fun publish(recipeId: UUID): Boolean {
        val recipe = recipes?.recipe(recipeId) ?: throw RecipeSharingError(RecipeWire.Refusal.InvalidRequest)
        val text = recipe.document?.encoded() ?: throw RecipeSharingError(RecipeWire.Refusal.InvalidRequest)
        val saved =
            try {
                withContext(AccountOperation(auth.accountLease)) {
                    val reply = call(RecipeWire.SAVE_PATH, RecipeWire.saveBody(recipeId, text, recipe.sharedRevision ?: 0))
                    RecipeWire.saved(reply.body) ?: throw IOException("clearlist_save_recipe: unreadable reply")
                }
            } catch (e: RecipeSharingError) {
                if (e.refusal == RecipeWire.Refusal.Unavailable) unavailable.value = true
                throw e
            }
        if (saved.isConflict) return false
        keep(recipeId) { it.copy(sharedRevision = saved.revision) }
        return true
    }

    /** After a conflict: keep this device's recipe, or take the server's. */
    public suspend fun resolve(
        recipeId: UUID,
        keepMine: Boolean,
    ) {
        val server =
            try {
                withContext(AccountOperation(auth.accountLease)) { fetch(recipeId) }
            } catch (e: RecipeSharingError) {
                if (e.refusal != RecipeWire.Refusal.TargetUnavailable) throw e
                null // Gone from the server.
            }
        if (keepMine) {
            keep(recipeId) { it.copy(sharedRevision = server?.revision ?: 0) }
            publish(recipeId)
        } else if (server != null) {
            val document = server.document?.let(RecipeDocument::decode) ?: return
            keep(recipeId) { it.applying(document, clock())?.copy(sharedRevision = server.revision) ?: it }
        }
    }

    public suspend fun share(
        share: RecipeWire.Share,
        projectId: UUID,
        linkId: UUID,
    ) {
        withContext(AccountOperation(auth.accountLease)) {
            call(RecipeWire.SHARE_PATH, RecipeWire.shareBody(projectId, linkId, share))
        }
        refresh(projectId)
    }

    /** Deleting a recipe that was put on a plan: the server's copy first, so it can't be left behind. */
    public suspend fun deleteShared(recipe: Recipe) {
        if (recipe.sharedRevision == null || !auth.isAuthenticated) return
        withContext(AccountOperation(auth.accountLease)) {
            check(backend.deleteRecipe(RecipeWire.deletePath(recipe.id)))
        }
    }

    /** The stored recipe, changed: read again, so an edit or a delete made while the server answered stands. */
    private suspend fun keep(
        recipeId: UUID,
        change: (Recipe) -> Recipe,
    ) {
        val stored = recipes?.recipe(recipeId) ?: return
        val changed = change(stored)
        if (changed != stored) recipes.save(changed)
    }

    private suspend fun fetch(recipeId: UUID): RecipeWire.Read {
        val reply = call(RecipeWire.READ_PATH, RecipeWire.readBody(recipeId))
        return RecipeWire.read(reply.body) ?: throw IOException("clearlist_read_recipe: unreadable reply")
    }

    private suspend fun call(
        path: String,
        body: JsonObject,
    ): HttpResponse = backend.projectCall(path, body).also(::check)

    private fun check(reply: HttpResponse) {
        if (reply.status !in 200..299) throw RecipeSharingError(RecipeWire.refusal(reply.status, reply.body))
    }
}
