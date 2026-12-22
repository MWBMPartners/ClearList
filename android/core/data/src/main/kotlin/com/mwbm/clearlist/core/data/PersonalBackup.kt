package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.UniversalColumns
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.isTreeRefusal
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Uploads personal lists (not shared ones, which the engine owns) that changed
 * since this account's last successful backup (iOS `SupabaseSyncService`;
 * API_CONTRACT §8). The server copy is write-only: nothing is ever deleted
 * or restored from it. Safe to run on every foreground: upserts are idempotent.
 */
public object PersonalBackup {
    public const val ITEM_CHUNK: Int = 400

    /**
     * One list's rows, captured before any request. Unchanged [fingerprint] means nothing to upload; it's marked
     * ([STRUCTURE_MARK]) when the row carries a shape, so the next backup knows the server holds one. [of] brings the rows
     * within the server bounds; [syncAll] cuts the stored list and items first, as iOS's `Snapshot` cuts its models.
     */
    public data class Snapshot(
        val listId: String,
        val list: JsonObject,
        val items: List<JsonObject>,
        val fingerprint: String,
    ) {
        public companion object {
            /** [previous] is this device's last backed-up fingerprint of the list (null for none). */
            public fun of(
                list: ClearList,
                items: List<ListItem>,
                userId: String,
                previous: String? = null,
            ): Snapshot {
                val bounded = list.fitServerBounds()
                // Only the owner writes these rows, so each carries every optional column, null when unset: a value
                // cleared since the last backup is cleared on the server too, and can't return if the list is shared
                // (ServicesSupabaseService.swift:34-61). The tree's structure goes only once set (`backup`): a device that
                // hasn't yet received a move into a shared trip must never move the list back out (M5 §4.10). The one
                // exception is this device's own last backup having sent a shape: the four nulls then reshape the row, so a
                // list moved out of a personal trip leaves it (review 2, S3).
                val listRow = SupabaseRows.list(bounded, userId, soleWriter = true, backup = true)
                val sentRow =
                    if (hadStructure(previous)) {
                        SupabaseRows.list(bounded, userId, soleWriter = true, backup = true, structureBackedUp = true)
                    } else {
                        listRow
                    }
                // Item order isn't stable across launches; the fingerprint must be.
                val itemRows =
                    items
                        .map { it.fitServerBounds() }
                        .sortedBy { it.id.toString() }
                        .map { SupabaseRows.item(it, bounded.id, userId, soleWriter = true, backup = true) }
                // The hash leaves the nulls out: once they've landed, the next backup's row (without them) is unchanged.
                val canonical = canonical(JsonArray(listOf(listRow, JsonArray(itemRows)))).toString()
                val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
                val hash = Base64.getEncoder().encodeToString(digest)
                val fingerprint = if (SyncedListMetadata.from(bounded).hasStructure) STRUCTURE_MARK + hash else hash
                return Snapshot(bounded.id.toString(), sentRow, itemRows, fingerprint)
            }

            /**
             * Prefixes the fingerprint of a row that sent a shape (base64 never holds a ":"). Fingerprints from before it read
             * as shapeless: no nulls are sent for them (ServicesSupabaseService.swift:79-84).
             */
            public const val STRUCTURE_MARK: String = "tree:"

            /** Whether the backup that recorded [fingerprint] sent a shape. */
            public fun hadStructure(fingerprint: String?): Boolean = fingerprint?.startsWith(STRUCTURE_MARK) == true

            /** Object keys sorted at every level, so equal rows always hash alike. */
            private fun canonical(element: JsonElement): JsonElement =
                when (element) {
                    is JsonObject -> JsonObject(element.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
                    is JsonArray -> JsonArray(element.map(::canonical))
                    else -> element
                }
        }

        /**
         * This snapshot with no structure columns in its list row (the four of [SyncedListMetadata.STRUCTURE_COLUMN_NAMES]):
         * the upsert then keeps the shape the server holds (merge-duplicates writes only the columns sent). Same
         * [fingerprint], so the shape the guard refused isn't sent again until the list changes.
         */
        public fun droppingStructure(): Snapshot =
            copy(list = JsonObject(list.filterKeys { it !in SyncedListMetadata.STRUCTURE_COLUMN_NAMES }))
    }

    /** The two table writers, injectable so tests can count requests. */
    public class Uploader(
        public val lists: suspend (List<JsonObject>) -> Unit,
        public val items: suspend (List<JsonObject>) -> Unit,
        /** Finds out whether the server takes details and purposes, which otherwise wait here. */
        public val probe: suspend () -> Unit = {},
    )

    /**
     * Which top-level lists are backed up: active, not templates, not below a trip, personal, and adopted by this account. A
     * trip's stops go with it ([backedUp]).
     */
    public fun isBackedUp(
        list: ClearList,
        scope: String,
    ): Boolean = !list.isArchived && !list.isTemplate && list.parentListId == null && list.isEligibleForBackup(scope)

    /**
     * The lists a backup sends, parents first (M5 §4.10; iOS `backedUp`, ServicesSupabaseService.swift:120-131): every eligible
     * top-level list that isn't archived or a template ([isBackedUp]), each followed by its eligible live stops by depth,
     * whatever their (filed) archive flag. A stop of an ineligible trip, or an orphan, is never backed up; the list rows go
     * by depth ([com.mwbm.clearlist.core.sync.SupabaseRows.listBatches]).
     */
    public fun backedUp(
        lists: List<ClearList>,
        scope: String,
    ): List<ClearList> {
        val seen = HashSet<UUID>()
        val byId = lists.associateBy { it.id }
        return lists
            .filter { isBackedUp(it, scope) }
            .flatMap { root ->
                // A group root goes whenever any of its lists does, even archived itself (D16): the lists' `group_id` names it.
                val group = root.groupId?.let(byId::get)?.takeIf { isGroupRootToBackUp(it, scope) }
                listOfNotNull(group) + root +
                    TripTree.descendants(root.id, lists).filter { !it.isTemplate && it.isEligibleForBackup(scope) }
            }.filter { seen.add(it.id) }
    }

    private suspend fun hasUniversal(
        lists: List<ClearList>,
        store: SharedListStore,
        scope: String,
    ): Boolean =
        lists.any { list -> !list.purpose.isNullOrEmpty() || store.items(list.id, scope).any { !it.factsJson.isNullOrEmpty() } }

    /** A group root the backup sends for its lists: personal and adopted by this account, archived or not (D16, §8). */
    private fun isGroupRootToBackUp(
        list: ClearList,
        scope: String,
    ): Boolean = list.isGroup && !list.isTemplate && list.isEligibleForBackup(scope)

    /**
     * Backs up this account's changed personal lists and remembers what landed (iOS `syncAll`,
     * ServicesSupabaseService.swift:101-119). It works for the enclosing [AccountOperation]'s account, else the current
     * one, and only while that account is still current and signed in: a backup started for an account that has
     * changed since does nothing, and one the account changes under sends nothing more (its requests are refused) and
     * keeps no ledger, so the next backup for that account sends everything it hadn't confirmed.
     */
    public suspend fun syncAll(
        auth: AuthClient,
        store: SharedListStore,
        prefs: PreferenceStore,
        uploader: Uploader,
        pruner: Pruner? = null,
    ) {
        val lease = currentCoroutineContext()[AccountOperation]?.lease ?: auth.accountLease
        if (!isCurrent(auth, lease)) return
        withContext(AccountOperation(lease)) {
            if (!auth.isAuthenticated) return@withContext
            val userId = auth.currentUserId?.lowercase() ?: return@withContext
            // iOS's `Snapshot` cuts the list and its items to the server bounds on the device too, so what's kept here
            // is what the server gets.
            val all = store.allLists()
            val key = ledgerKey(lease.scope)
            val uploaded = readLedger(prefs.getString(key))
            // A personal list's details or purpose wait until the server is known to take them.
            if (!UniversalColumns.live && hasUniversal(backedUp(all, lease.scope), store, lease.scope)) uploader.probe()
            val snapshots =
                backedUp(all, lease.scope)
                    .mapNotNull { list ->
                        val (bounded, items) = store.fitToServerBounds(list.id, lease.scope) ?: return@mapNotNull null
                        // Still backed up as it's stored now: a top-level list by its own rule, a stop by its trip's.
                        val eligible =
                            if (bounded.parentListId ==
                                null
                            ) {
                                isBackedUp(bounded, lease.scope) || isGroupRootToBackUp(bounded, lease.scope)
                            } else {
                                bounded.isEligibleForBackup(lease.scope)
                            }
                        if (eligible && !bounded.isTemplate) Snapshot.of(bounded, items, userId, uploaded[bounded.id.toString()]) else null
                    }
            val before = uploaded.keys.mapTo(HashSet()) { it.lowercase() }
            val landed: List<String>
            try {
                landed = upload(snapshots, uploaded, uploader)
            } catch (_: CancellationException) {
                // A request refused because the account changed (iOS's `catch { return }`); a real cancellation ends here.
                currentCoroutineContext().ensureActive()
                return@withContext
            }
            // An account switch mid-upload must not write this ledger, nor any under the next account.
            if (!isCurrent(auth, lease)) return@withContext
            prefs.putString(key, SyncJson.encodeToString(MapSerializer(String.serializer(), String.serializer()), uploaded))
            // GDPR DEV-05 (API_CONTRACT 8.1): after the uploads, prune what this device no longer holds.
            if (pruner != null) {
                val pending = PrunePending.load(prefs, lease.scope)
                pending.forget = forgetting(pending.forget, before, all)
                try {
                    prune(snapshots, uploaded, landed, pending, pruner)
                } finally {
                    if (isCurrent(auth, lease)) pending.save(prefs, lease.scope)
                }
            }
        }
    }

    /** The prune call (`clearlist_backup_prune`): any status comes back; a lost connection is an exception. */
    public fun interface Pruner {
        public suspend fun call(
            lists: List<JsonObject>,
            forget: List<String>,
        ): HttpResponse
    }

    /**
     * What the server still has to be told, per account (lowercase ids): [lists] to prune to their sent item ids, [forget] lists
     * gone from this device. Kept in `clearlist.backup.<scope>.prune` and `.forget`, so a failed call retries on the next run.
     */
    public class PrunePending(
        public var lists: Set<String> = emptySet(),
        public var forget: Set<String> = emptySet(),
    ) {
        public fun save(
            prefs: PreferenceStore,
            scope: String,
        ) {
            prefs.putString(forgetKey(scope), encode(forget))
            prefs.putString(pruneKey(scope), encode(lists))
        }

        public companion object {
            public fun load(
                prefs: PreferenceStore,
                scope: String,
            ): PrunePending = PrunePending(decode(prefs.getString(pruneKey(scope))), decode(prefs.getString(forgetKey(scope))))

            private fun encode(ids: Set<String>): String = SyncJson.encodeToString(ListSerializer(String.serializer()), ids.sorted())

            private fun decode(saved: String?): Set<String> =
                saved
                    ?.let {
                        try {
                            SyncJson.decodeFromString(ListSerializer(String.serializer()), it).toSet()
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                    }.orEmpty()
        }
    }

    public fun forgetKey(scope: String): String = "clearlist.backup.$scope.forget"

    public fun pruneKey(scope: String): String = "clearlist.backup.$scope.prune"

    public const val PRUNE_LISTS_PER_CALL: Int = 200
    public const val PRUNE_FORGET_PER_CALL: Int = 500
    public const val PRUNE_ITEMS_PER_LIST: Int = 10_000

    /**
     * The pending forget set after a run: the lists this device backed up before ([backedUpBefore]) that are gone from the
     * local store. A list that is archived, a template, shared or in another account's scope still exists, so it is never
     * forgotten (it merely stops being backed up); an id that is back on the device leaves the set.
     */
    public fun forgetting(
        pending: Set<String>,
        backedUpBefore: Set<String>,
        lists: List<ClearList>,
    ): Set<String> {
        val existing = lists.mapTo(HashSet()) { it.id.toString().lowercase() }
        return (pending + backedUpBefore) - existing
    }

    /**
     * Sends the prune for lists whose rows landed (this run, or an earlier run whose prune failed) and for the forgotten
     * ones. Never for a list whose current rows aren't on the server ([uploaded] doesn't hold its fingerprint), so the server
     * never loses an item it hasn't been sent. Quiet: a failure keeps the pending ids for the next run, `PGRST202` (no RPC
     * yet) sends nothing more, and only a code is ever logged (nothing here logs at all).
     */
    public suspend fun prune(
        snapshots: List<Snapshot>,
        uploaded: Map<String, String>,
        landed: List<String>,
        pending: PrunePending,
        pruner: Pruner,
    ) {
        val current = snapshots.mapTo(HashSet()) { it.listId.lowercase() }
        pending.lists = (pending.lists + landed.map { it.lowercase() }).filterTo(HashSet()) { it in current }
        val entries =
            snapshots
                .filter { it.listId.lowercase() in pending.lists && uploaded[it.listId] == it.fingerprint }
                .mapNotNull { snapshot ->
                    val ids =
                        snapshot.items
                            .mapNotNull { (it["id"] as? JsonPrimitive)?.content?.lowercase() }
                            .distinct()
                            .sorted()
                    if (ids.size > PRUNE_ITEMS_PER_LIST) {
                        null
                    } else {
                        snapshot.listId.lowercase() to
                            JsonObject(
                                mapOf(
                                    "list_id" to JsonPrimitive(snapshot.listId.lowercase()),
                                    "item_ids" to JsonArray(ids.map(::JsonPrimitive)),
                                ),
                            )
                    }
                }
        val forget = pending.forget.sorted()
        if (entries.isEmpty() && forget.isEmpty()) return
        val listChunks = entries.chunked(PRUNE_LISTS_PER_CALL)
        val forgetChunks = forget.chunked(PRUNE_FORGET_PER_CALL)
        for (index in 0 until maxOf(listChunks.size, forgetChunks.size)) {
            val lists = listChunks.getOrElse(index) { emptyList() }
            val ids = forgetChunks.getOrElse(index) { emptyList() }
            val reply =
                try {
                    pruner.call(lists.map { it.second }, ids)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return // offline, signed out or refused: the next run retries
                }
            if (reply.status in 200..299) {
                pending.lists = pending.lists - lists.map { it.first }.toSet()
                pending.forget = pending.forget - ids.toSet()
                continue
            }
            val code = SupabaseError.http(reply.status, reply.body).code
            if (reply.status == 404 && code == "PGRST202") return
            if (reply.status == 400 && code == "22023") {
                // A client bug: the whole call was refused. Drop it so it isn't resent every run.
                pending.lists = pending.lists - lists.map { it.first }.toSet()
                pending.forget = pending.forget - ids.toSet()
                continue
            }
            return
        }
    }

    /** iOS `(try? manager.validate(lease)) != nil`: [lease] is still the account the app works for. */
    private suspend fun isCurrent(
        auth: AuthClient,
        lease: AccountLease,
    ): Boolean =
        try {
            auth.validate(lease)
            true
        } catch (_: CancellationException) {
            // A real cancellation ends here; a refused lease just means there is nothing to do.
            currentCoroutineContext().ensureActive()
            false
        }

    public fun ledgerKey(scope: String): String = "clearlist.backup.$scope.fingerprints"

    /**
     * Sends every snapshot whose fingerprint differs from [uploaded] in one
     * bulk upsert per table and records what landed. A bulk statement is all or
     * nothing, so when the server rejects it (4xx: one bad row) each list is
     * retried on its own ([sendAlone]); offline or a server error stops the run
     * until the next foreground. Lists that no longer exist leave the ledger. Returns the ids of the lists whose rows landed in
     * this run (for the prune).
     */
    public suspend fun upload(
        snapshots: List<Snapshot>,
        uploaded: MutableMap<String, String>,
        uploader: Uploader,
    ): List<String> {
        val current = snapshots.mapTo(HashSet()) { it.listId }
        uploaded.keys.retainAll(current)
        val changed = snapshots.filter { uploaded[it.listId] != it.fingerprint }
        if (changed.isEmpty()) return emptyList()
        val landed = ArrayList<String>()
        try {
            send(changed, uploader)
            changed.forEach {
                uploaded[it.listId] = it.fingerprint
                landed += it.listId
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isRejection(e)) return landed
            for (snapshot in changed) {
                try {
                    sendAlone(snapshot, uploader)
                    uploaded[snapshot.listId] = snapshot.fingerprint
                    landed += snapshot.listId
                } catch (inner: CancellationException) {
                    throw inner
                } catch (inner: Exception) {
                    if (!isRejection(inner)) return landed
                }
            }
        }
        return landed
    }

    /**
     * One list on its own. A shape the tree guard refuses (HTTP 400, `23514 clearlist_tree:`) is a stale one: this device
     * hasn't yet received the list's move into a shared trip, or a stop with bills would leave its trip (`has_bills`,
     * migration 20261107160100; seams review S3). The list then goes again without its shape, which the server keeps,
     * instead of being refused at every foreground and its items never backed up.
     */
    private suspend fun sendAlone(
        snapshot: Snapshot,
        uploader: Uploader,
    ) {
        try {
            send(listOf(snapshot), uploader)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isTreeRefusal) throw e
            send(listOf(snapshot.droppingStructure()), uploader)
        }
    }

    /** Lists first (items reference them), then items in chunks of [ITEM_CHUNK]. */
    private suspend fun send(
        snapshots: List<Snapshot>,
        uploader: Uploader,
    ) {
        uploader.lists(snapshots.map { it.list })
        snapshots.flatMap { it.items }.chunked(ITEM_CHUNK).forEach { uploader.items(it) }
    }

    /** The server refused the rows themselves: not sign-in, not connectivity. */
    private fun isRejection(error: Exception): Boolean = error is SupabaseError.Http && error.status in 400..499 && error.status != 401

    private fun readLedger(saved: String?): MutableMap<String, String> =
        saved
            ?.let {
                try {
                    SyncJson.decodeFromString(MapSerializer(String.serializer(), String.serializer()), it)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }?.toMutableMap() ?: mutableMapOf()
}
