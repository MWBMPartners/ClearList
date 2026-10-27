package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.CoalescedWrite
import com.mwbm.clearlist.core.sync.ItemAttribution
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.OfflineItemJournal
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.SerialItemPushCoordinator
import com.mwbm.clearlist.core.sync.SharedPullCursor
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Keeps shared lists in step with the server and every other member's
 * device (iOS `SharedListSyncEngine`, `ServicesSharedListSyncEngine.swift`;
 * SYNC_SPEC). This file holds the outbound half: every local edit is
 * journalled durably before any request, each item has one request in flight
 * at a time, and queues replay after a restart or reconnect in the order
 * metadata → deletes → upserts.
 *
 * Android has no save observer: the repositories call the engine right after
 * each local write ([itemAdded], [itemToggled], [itemEdited] …). Changes the
 * engine itself applies from the server must not be reported back.
 *
 * Confine [scope] to one dispatcher, as iOS keeps the engine on the main actor.
 */
public class SharedListSyncEngine(
    private val auth: AuthClient,
    private val backend: SharedListBackend,
    private val store: SharedListStore,
    private val prefs: PreferenceStore,
    private val scope: CoroutineScope,
    private val alerts: ListAlerts? = null,
) {
    private var configuredLease: AccountLease? = null
    private val operations = HashSet<Job>()

    private val sharedListIds = HashSet<UUID>()

    /** The last field values the server is known to hold, per item: the ancestor for merges and field-level pushes. */
    private val serverFields = HashMap<UUID, SyncedItemFields>()

    // Outbound debounce for edits reported with [itemEdited] / [listEdited].
    private val pendingPushItemIds = LinkedHashSet<UUID>()
    private val pendingPushListIds = LinkedHashSet<UUID>()
    private var pushFlushJob: Job? = null

    // Offline replay queues (persisted).
    private val queuedDeletes = ArrayList<QueuedDelete>()
    private val queuedUpsertItemIds = ArrayList<String>()
    private var itemJournal = OfflineItemJournal()
    private var itemPushCoordinator = SerialItemPushCoordinator()
    private val deletesInFlight = HashSet<String>()
    private var listMetadataJournal = ListMetadataJournal()
    private val metadataPushesInFlight = HashSet<UUID>()
    private val queueWriter = CoalescedWrite(scope) { writeQueues() }

    private var cachedDisplayName: String? = null
    private val membersByList = MutableStateFlow<Map<UUID, List<ListShareMember>>>(emptyMap())

    /** Members of each shared list, the owner included. */
    public val members: StateFlow<Map<UUID, List<ListShareMember>>> get() = membersByList.asStateFlow()

    @Serializable
    internal data class QueuedDelete(
        val itemID: String,
        val listID: String,
    )

    private val accountScope: String get() = configuredLease?.scope ?: GUEST_SCOPE
    private val pullCursor: SharedPullCursor get() = SharedPullCursor(prefs, accountScope)
    private val myUserId: String? get() = auth.currentUserId?.lowercase()

    /** "Someone" until the profile name has loaded. */
    public val myName: String get() = cachedDisplayName ?: "Someone"

    /** The real name only: a placeholder must never be stored as attribution. */
    public val myDisplayNameIfLoaded: String? get() = cachedDisplayName

    // Configuration

    /** Call once the database is ready, and again after an account change. */
    public suspend fun configure() {
        if (configuredLease != null) return
        configuredLease = auth.accountLease
        loadQueues()
        rebuildSharedListCache()
        if (!auth.isAuthenticated) return
        launch {
            loadMyDisplayName()
            flushQueues()
        }
    }

    /**
     * Before an account change: persists the old account's queues, cancels its
     * operations and forgets everything in memory. In-flight work then finds
     * its lease stale and does nothing.
     */
    public fun resetForAccountTransition() {
        persistQueues()
        operations.toList().forEach { it.cancel() }
        operations.clear()
        pushFlushJob?.cancel()
        pushFlushJob = null
        configuredLease = null
        sharedListIds.clear()
        serverFields.clear()
        pendingPushItemIds.clear()
        pendingPushListIds.clear()
        queuedDeletes.clear()
        queuedUpsertItemIds.clear()
        itemJournal = OfflineItemJournal()
        listMetadataJournal = ListMetadataJournal()
        itemPushCoordinator = SerialItemPushCoordinator()
        deletesInFlight.clear()
        metadataPushesInFlight.clear()
        cachedDisplayName = null
        membersByList.value = emptyMap()
    }

    public suspend fun loadMyDisplayName(): String? {
        cachedDisplayName?.let { return it }
        val name =
            try {
                backend.fetchMyDisplayName()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        if (isCurrentOperation()) cachedDisplayName = name
        return name
    }

    // Outbound (hot paths). Call each right after the local write.

    public fun itemAdded(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        pushItem(item, list)
        launch { backend.logActivity(list.id, ActivityAction.ADDED, cachedDisplayName, item.name, item.emoji) }
    }

    public fun itemToggled(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        val action = if (item.isChecked) ActivityAction.CHECKED else ActivityAction.UNCHECKED
        pushItem(item, list)
        launch { backend.logActivity(list.id, action, cachedDisplayName, item.name, item.emoji) }
    }

    /** Given to someone, or to nobody: `claimed` when it's me, `assigned` with their name, or `unassigned`. */
    public fun itemAssigned(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        val isMine = item.assignedToUserId?.lowercase()?.let { it == myUserId } == true
        val action =
            when {
                item.assignedToUserId == null && item.assignedTo.isNullOrBlank() -> ActivityAction.UNASSIGNED
                isMine -> ActivityAction.CLAIMED
                else -> ActivityAction.ASSIGNED
            }
        val target = if (isMine) null else item.assignedTo
        pushItem(item, list)
        launch { backend.logActivity(list.id, action, cachedDisplayName, item.name, item.emoji, target) }
    }

    /** Several items given out at once (Share Out, Take Turns): one push each and no feed entries. */
    public fun itemsAssigned(
        items: List<ListItem>,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        items.forEach { pushItem(it, list) }
    }

    /**
     * Call before deleting a single item (never for a whole list: deleting a
     * list must not tombstone its items for every other member). A viewer's
     * deletion isn't sent; the next full pull restores the item.
     */
    public fun itemWillBeDeleted(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        if (list.isSharedViewer) {
            pullCursor.restart(list.id)
            return
        }
        val delete = QueuedDelete(item.id.toString(), list.id.toString())
        itemJournal.removeItem(item.id)
        queuedUpsertItemIds.remove(item.id.toString())
        enqueueDelete(delete)
        persistQueues()
        launch {
            backend.logActivity(list.id, ActivityAction.DELETED, cachedDisplayName, item.name, item.emoji)
            sendQueuedDelete(delete)
        }
    }

    /** Write-through for one item: journal first, then one request at a time. */
    public fun pushItem(
        item: ListItem,
        list: ClearList,
    ) {
        if (!auth.isAuthenticated || !syncs(list)) return
        val fields = SyncedItemFields.from(item.fitServerBounds())
        val baseline = itemPushCoordinator.sentFields[item.id] ?: serverFields[item.id]
        noteAlerts(item, list, fields, baseline)
        itemJournal.record(item.id, list.id, fields, baseline)
        // Journal before starting I/O: the process may die before the request fails.
        enqueueUpsert(item.id)
        persistQueues()
        launch { sendQueuedItem(item.id) }
    }

    /** Any other edit of a shared item (rename, quantity, notes …): sent after a 400 ms pause. */
    public fun itemEdited(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list) || list.isSharedViewer) return
        itemJournal.record(
            item.id,
            list.id,
            SyncedItemFields.from(item.fitServerBounds()),
            itemPushCoordinator.sentFields[item.id] ?: serverFields[item.id],
        )
        enqueueUpsert(item.id)
        queueWriter.request()
        pendingPushItemIds += item.id
        scheduleFlush()
    }

    /** An edit of a shared list's name, emoji, colour, budget or event: sent after a 400 ms pause. */
    public fun listEdited(list: ClearList) {
        if (!syncs(list) || list.isSharedViewer) return
        listMetadataJournal.record(SyncedListMetadata.from(list.fitServerBounds()), list.id)
        queueWriter.request()
        if (listMetadataJournal.pending[list.id.toString()] == null) return
        pendingPushListIds += list.id
        scheduleFlush()
    }

    public fun pushListMetadata(list: ClearList) {
        if (!syncs(list) || list.isSharedViewer) return
        listMetadataJournal.record(SyncedListMetadata.from(list.fitServerBounds()), list.id)
        persistQueues()
        launch { sendListMetadata(list.id) }
    }

    /** Whether the list's item edits are still on their way to the server (alerts wait for them). */
    public fun hasUnsentItems(listId: UUID): Boolean {
        val list = listId.toString()
        return queuedUpsertItemIds.any { itemJournal.entries[it]?.listId == list }
    }

    /** What this edit tells the list's other members (SYNC_SPEC §8.3); [ListAlerts] batches them. */
    private fun noteAlerts(
        item: ListItem,
        list: ClearList,
        fields: SyncedItemFields,
        baseline: SyncedItemFields?,
    ) {
        val alerts = alerts ?: return
        if (list.isSharedViewer) return
        if (baseline != null && fields.isChecked && !baseline.isChecked) {
            launch { alerts.itemCollected(list.id, store.items(list.id).all { it.isChecked }) }
        }
        val me = myUserId
        val to = fields.assigneeId
        if (to != null && to != baseline?.assigneeId && to != me) alerts.itemGiven(item.id, list.id)
        if (baseline != null && fields.notes != baseline.notes && to != null && to != me && !fields.notes.isNullOrBlank()) {
            alerts.itemNoted(item.id, list.id)
        }
    }

    private suspend fun sendQueuedItem(itemId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        itemPushCoordinator.flush(
            itemId,
            next = { itemJournal.entries[itemId.toString()]?.takeIf { configuredLease == auth.accountLease } },
            send = { entry -> send(itemId, entry) },
            acknowledge = { entry ->
                if (configuredLease == auth.accountLease) {
                    itemJournal.acknowledge(itemId, entry)
                    if (itemJournal.entries[itemId.toString()] == null) queuedUpsertItemIds.remove(itemId.toString())
                    queueWriter.request()
                }
            },
        )
    }

    /**
     * Sends one journal entry. No baseline means the server hasn't seen the
     * item: a full insert, attributed to the adder. Otherwise only the changed
     * columns, falling back to the full row when no live row matched.
     */
    private suspend fun send(
        itemId: UUID,
        entry: OfflineItemJournal.Entry,
    ) {
        val isInsert = entry.baseline == null
        if (isInsert && cachedDisplayName == null) loadMyDisplayName()
        val stored = store.item(itemId, accountScope)
        val list = stored?.let { store.list(it.listId, accountScope) }
        if (stored == null || list == null || list.id.toString() != entry.listId || !syncs(list) || list.isSharedViewer) {
            throw IllegalStateException("The item is no longer on a list this account can edit")
        }
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        // The full body and the PATCH describe the same captured revision, even if the item changes meanwhile.
        val body =
            if (isInsert) {
                val (attributed, row) = ItemAttribution.firstPushRow(stored.item, list.id, myUserId, cachedDisplayName)
                if (attributed.addedBy != stored.item.addedBy) attributed.addedBy?.let { store.setAddedBy(itemId, it) }
                row
            } else {
                SupabaseRows.item(stored.item, list.id, myUserId)
            }
        val fullBody = JsonObject(body + entry.fields.fullBodyFields())
        val baseline = entry.baseline
        if (baseline == null) {
            backend.upsertListItemRows(listOf(fullBody))
        } else {
            val patch = entry.fields.changes(baseline)
            if (patch.isEmpty()) return
            if (!backend.patchListItemRow(itemId, patch)) backend.upsertListItemRows(listOf(fullBody))
        }
        if (isCurrentOperation()) serverFields[itemId] = entry.fields
    }

    private suspend fun sendListMetadata(listId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated || !metadataPushesInFlight.add(listId)) return
        try {
            while (true) {
                val entry = listMetadataJournal.pending[listId.toString()] ?: return
                val list = store.list(listId, accountScope)
                if (list == null || !syncs(list)) return
                // A viewer's edit can never be sent; retrying it forever would also keep merging it over the server's copy.
                if (list.isSharedViewer) {
                    resetSyncState(listId)
                    return
                }
                try {
                    val patch = entry.fields.changes(entry.baseline)
                    if (patch.isNotEmpty()) backend.patchListMetadataRow(listId, patch)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return // The durable entry waits for the next flush.
                }
                if (!isCurrentOperation()) return
                listMetadataJournal.acknowledge(entry, listId)
                queueWriter.request()
            }
        } finally {
            if (configuredLease == auth.accountLease) metadataPushesInFlight.remove(listId)
        }
    }

    private fun scheduleFlush() {
        if (pushFlushJob != null) return
        pushFlushJob =
            scope.launch {
                delay(PUSH_DEBOUNCE)
                pushFlushJob = null
                flushPendingPushes()
            }
    }

    private suspend fun flushPendingPushes() {
        if (configuredLease != auth.accountLease) return
        val itemIds = pendingPushItemIds.toList()
        pendingPushItemIds.clear()
        val listIds = pendingPushListIds.toList()
        pendingPushListIds.clear()
        for (itemId in itemIds) {
            val stored = store.item(itemId, accountScope) ?: continue
            val list = store.list(stored.listId, accountScope) ?: continue
            pushItem(stored.item, list)
        }
        for (listId in listIds) store.list(listId, accountScope)?.let(::pushListMetadata)
    }

    // Offline queues

    private fun enqueueDelete(delete: QueuedDelete) {
        val itemId = UUID.fromString(delete.itemID)
        itemJournal.recordDeletion(itemId, UUID.fromString(delete.listID))
        queuedUpsertItemIds.remove(delete.itemID)
        pendingPushItemIds.remove(itemId)
        serverFields.remove(itemId)
        if (delete !in queuedDeletes) queuedDeletes += delete
    }

    private fun acknowledgeDelete(delete: QueuedDelete) {
        queuedDeletes.remove(delete)
        itemJournal.acknowledgeDeletion(UUID.fromString(delete.itemID))
        queueWriter.request()
    }

    private suspend fun sendQueuedDelete(delete: QueuedDelete) {
        if (!isCurrentOperation() || !auth.isAuthenticated || !deletesInFlight.add(delete.itemID)) return
        try {
            // An insert must finish first: a zero-row PATCH could otherwise be acknowledged before the late insert recreates the item.
            itemPushCoordinator.waitUntilIdle(UUID.fromString(delete.itemID))
            if (!isCurrentOperation() || delete !in queuedDeletes) return
            try {
                if (backend.softDeleteListItem(UUID.fromString(delete.itemID))) {
                    acknowledgeDelete(delete)
                } else {
                    resolveUnappliedDelete(delete)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The durable tombstone waits for the next retry.
            }
        } finally {
            if (configuredLease == auth.accountLease) deletesInFlight.remove(delete.itemID)
        }
    }

    /**
     * The delete changed no row. With no live row readable (never uploaded,
     * already deleted, access lost) there's nothing to delete. A live row we
     * couldn't change means we may no longer edit: keep the tombstone and
     * refresh our role.
     */
    private suspend fun resolveUnappliedDelete(delete: QueuedDelete) {
        val isLive = backend.fetchRemoteItemIsLive(UUID.fromString(delete.itemID))
        if (!isCurrentOperation() || delete !in queuedDeletes) return
        if (isLive != true) {
            acknowledgeDelete(delete)
            return
        }
        refreshMembers(UUID.fromString(delete.listID))
    }

    /** Fetches a list's members. Role changes and removals are handled with the realtime inbound path (J1c). */
    public suspend fun refreshMembers(listId: UUID) {
        val fetched = backend.fetchListMembers(listId)
        if (!isCurrentOperation()) return
        membersByList.value = membersByList.value + (listId to fetched)
    }

    private fun enqueueUpsert(itemId: UUID) {
        val key = itemId.toString()
        if (key !in queuedUpsertItemIds) queuedUpsertItemIds += key
    }

    /** Replays everything waiting, in order: list metadata, deletes, then item upserts. */
    public suspend fun flushQueues() {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        for (key in listMetadataJournal.pending.keys.toList()) {
            if (!isCurrentOperation()) return
            sendListMetadata(UUID.fromString(key))
        }
        for (delete in queuedDeletes.toList()) {
            if (!isCurrentOperation()) return
            sendQueuedDelete(delete)
        }
        for (key in queuedUpsertItemIds.toList()) {
            if (!isCurrentOperation()) return
            if (key !in queuedUpsertItemIds) continue
            val itemId = UUID.fromString(key)
            val stored = store.item(itemId, accountScope)
            val list = stored?.let { store.list(it.listId, accountScope) }
            if (stored == null || list == null || !syncs(list)) {
                queuedUpsertItemIds.remove(key)
                itemJournal.removeItem(itemId)
                continue
            }
            if (list.isSharedViewer) {
                resetSyncState(list.id)
                continue
            }
            if (itemJournal.entries[key] == null) {
                itemJournal.record(itemId, list.id, SyncedItemFields.from(stored.item.fitServerBounds()), serverFields[itemId])
                persistQueues()
            }
            sendQueuedItem(itemId)
        }
        queueWriter.request()
    }

    /** Writes the queues now: callers are about to start I/O and must not lose the journal to a crash. */
    private fun persistQueues() {
        if (configuredLease == null || configuredLease != auth.accountLease) return
        queueWriter.now()
    }

    private fun writeQueues() {
        val lease = configuredLease ?: return
        if (lease != auth.accountLease) return
        val prefix = "$QUEUE_PREFIX.${lease.scope}"
        prefs.putString("$prefix.deletes", SyncJson.encodeToString(ListSerializer(QueuedDelete.serializer()), queuedDeletes))
        prefs.putString("$prefix.upserts", SyncJson.encodeToString(ListSerializer(String.serializer()), queuedUpsertItemIds))
        prefs.putString("$prefix.itemJournal", SyncJson.encodeToString(OfflineItemJournal.serializer(), itemJournal))
        prefs.putString("$prefix.listMetadata", SyncJson.encodeToString(ListMetadataJournal.serializer(), listMetadataJournal))
    }

    /** Restores the queues and puts unsent edits back on the local copies (a crash may have lost the database write). */
    private suspend fun loadQueues() {
        val prefix = "$QUEUE_PREFIX.$accountScope"
        val metadata = decode(prefs.getString("$prefix.listMetadata"), ListMetadataJournal.serializer())
        val deletes = decode(prefs.getString("$prefix.deletes"), ListSerializer(QueuedDelete.serializer()))
        val upserts = decode(prefs.getString("$prefix.upserts"), ListSerializer(String.serializer()))
        val journal = decode(prefs.getString("$prefix.itemJournal"), OfflineItemJournal.serializer())
        if (metadata != null) {
            listMetadataJournal = metadata
            for ((key, entry) in metadata.pending) {
                val list = store.list(UUID.fromString(key), accountScope) ?: continue
                if (syncs(list)) store.saveList(entry.fields.applyTo(list))
            }
        }
        deletes?.let {
            queuedDeletes.clear()
            queuedDeletes += it
        }
        upserts?.let {
            queuedUpsertItemIds.clear()
            queuedUpsertItemIds += it
        }
        if (journal == null) return
        itemJournal = journal
        for ((itemKey, listKey) in journal.deletions) {
            val delete = QueuedDelete(itemKey, listKey)
            if (delete !in queuedDeletes) queuedDeletes += delete
            queuedUpsertItemIds.remove(itemKey)
        }
        for ((key, acknowledged) in journal.acknowledged) serverFields[UUID.fromString(key)] = acknowledged.fields
        for ((key, entry) in journal.entries) {
            if (queuedDeletes.any { it.itemID == key }) continue
            val listId = UUID.fromString(entry.listId)
            val list = store.list(listId, accountScope) ?: continue
            if (!syncs(list)) continue
            val itemId = UUID.fromString(key)
            val existing = store.item(itemId, accountScope)
            if (existing != null && existing.listId != listId) continue
            val item = existing?.item ?: ListItem(id = itemId, name = entry.fields.name)
            store.saveItem(listId, entry.fields.applyTo(item))
            entry.baseline?.let { serverFields[itemId] = it } ?: serverFields.remove(itemId)
            if (key !in queuedUpsertItemIds) queuedUpsertItemIds += key
        }
    }

    // Bookkeeping

    /** Lists that start being tracked here get baselines (iOS `rebuildSharedListCache`). */
    private suspend fun rebuildSharedListCache() {
        val lists = store.sharedLists(accountScope).filter { it.shareRole != ShareRole.REVOKED }
        val previous = sharedListIds.toSet()
        sharedListIds.clear()
        lists.mapTo(sharedListIds) { it.id }
        for (list in lists) if (list.id !in previous) seedMissingBaselines(list)
    }

    /**
     * A shared list or item without a baseline would send every field with
     * its next edit, reverting collaborators' changes with stale values.
     * Assume the local copy is what the server last held, so only later edits
     * are sent, and force a full pull, which takes the server's value for every
     * field not edited since. Rows with a known pending edit keep their state.
     */
    internal suspend fun seedMissingBaselines(list: ClearList) {
        if (list.shareRole == ShareRole.REVOKED) return
        listMetadataJournal.seedMissingBaseline(SyncedListMetadata.from(list), list.id)
        var requiresFullPull = false
        for (item in store.items(list.id)) {
            val key = item.id.toString()
            val fields = SyncedItemFields.from(item)
            val pending = key in queuedUpsertItemIds || queuedDeletes.any { it.itemID == key }
            if (itemJournal.seedMissingBaseline(fields, item.id, list.id, pending)) {
                serverFields[item.id] = fields
                requiresFullPull = true
            }
        }
        if (requiresFullPull) pullCursor.restart(list.id)
        queueWriter.request()
    }

    /** Drops unsent edits, queued deletes, baselines and the cursor, so the next (full) pull takes the server's copy wholesale. */
    internal suspend fun resetSyncState(listId: UUID) {
        val list = listId.toString()
        listMetadataJournal.removeList(listId)
        pullCursor.restart(listId)
        queuedDeletes.removeAll { it.listID == list }
        val items = store.items(listId)
        val queued = items.map { it.id.toString() }.toSet() + itemJournal.entries.filterValues { it.listId == list }.keys
        queuedUpsertItemIds.removeAll { it in queued }
        items.forEach { serverFields.remove(it.id) }
        itemJournal.removeList(listId)
        queueWriter.request()
    }

    /** A list the engine syncs for this account. */
    private fun syncs(list: ClearList): Boolean = list.isSharedRemotely && list.isVisible(accountScope)

    /** Work for the configured account, launched with its lease so it goes inert after an account change. */
    private fun launch(work: suspend () -> Unit) {
        val lease = configuredLease ?: return
        val job =
            scope.launch {
                withContext(AccountOperation(lease)) { if (isCurrentOperation()) work() }
            }
        operations += job
        job.invokeOnCompletion { operations -= job }
    }

    private suspend fun isCurrentOperation(): Boolean {
        val configured = configuredLease ?: return false
        if (configured != auth.accountLease) return false
        return currentCoroutineContext()[AccountOperation]?.lease?.let { it == configured } ?: true
    }

    /** Null for anything missing or unreadable: a damaged queue starts empty rather than crashing. */
    private fun <T> decode(
        saved: String?,
        serializer: KSerializer<T>,
    ): T? =
        saved?.let {
            try {
                SyncJson.decodeFromString(serializer, it)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    // Test and diagnostic views.
    internal val pendingDeletes: List<QueuedDelete> get() = queuedDeletes
    internal val pendingUpserts: List<String> get() = queuedUpsertItemIds
    internal val journal: OfflineItemJournal get() = itemJournal
    internal val metadataJournal: ListMetadataJournal get() = listMetadataJournal

    public companion object {
        public const val GUEST_SCOPE: String = "guest"
        internal const val QUEUE_PREFIX: String = "clearlist.coopQueue"
        public val PUSH_DEBOUNCE: Duration = 400.milliseconds
    }
}
