package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.ListStats
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.sync.CoalescedWrite
import com.mwbm.clearlist.core.sync.CoalescingRunner
import com.mwbm.clearlist.core.sync.ItemAttribution
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.ListSubscriberCounts
import com.mwbm.clearlist.core.sync.OfflineItemJournal
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SerialItemPushCoordinator
import com.mwbm.clearlist.core.sync.SharedPullCursor
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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
    /** Live updates; without one the engine still syncs by pulling. */
    private val realtime: RealtimeClient? = null,
) {
    private var configuredLease: AccountLease? = null

    /** Completes once [configure] has loaded the configured account's queues and lists. */
    private var configuring: CompletableDeferred<Unit>? = null
    private val operations = HashSet<Job>()

    private val sharedListIds = HashSet<UUID>()

    /** Lists that stopped sharing here, old id → new id ([rekeyedId]). */
    private val rekeyedLists = HashMap<UUID, UUID>()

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

    private val reconcileAllRunner = CoalescingRunner(scope)
    private val recentlyChanged = MutableStateFlow<Set<UUID>>(emptySet())

    /** Items a collaborator just changed, for three seconds (drives the row glow). */
    public val recentlyChangedItemIds: StateFlow<Set<UUID>> get() = recentlyChanged.asStateFlow()

    /** Lists whose realtime channel is joined, and the screens holding each one. */
    private val subscribedLists = HashSet<UUID>()
    private var subscriberCounts = ListSubscriberCounts()
    private val shoppingListIds = HashSet<UUID>()
    private val online = MutableStateFlow<Map<UUID, Set<String>>>(emptyMap())
    private val shoppersByList = MutableStateFlow<Map<UUID, List<String>>>(emptyMap())
    private val activityByList = MutableStateFlow<Map<UUID, List<ActivityEntry>>>(emptyMap())
    private var refreshCollector: Job? = null

    /** Inbound changes apply one at a time, in arrival order, even when the database suspends. */
    private val inbound = Mutex()

    /**
     * Writes of synced rows take turns, as iOS makes them all on the main actor: a server row being read, merged and
     * written back, and a screen's write with the call reporting it ([localEdit]). Between suspensions either could
     * otherwise land inside the other, the engine writing back a merge of the row as it was before the screen's edit,
     * or the screen reporting its edit of a row the engine has since changed.
     */
    private val rows = Mutex()

    /** User ids present on each list right now. */
    public val onlineUserIds: StateFlow<Map<UUID, Set<String>>> get() = online.asStateFlow()

    /** Other members shopping each list right now, by name ("Jo is shopping now"). */
    public val shoppers: StateFlow<Map<UUID, List<String>>> get() = shoppersByList.asStateFlow()

    /** Each list's feed, newest first, at most [ActivityEntry.FEED_LIMIT]. */
    public val activity: StateFlow<Map<UUID, List<ActivityEntry>>> get() = activityByList.asStateFlow()

    /** Members of each shared list, the owner included. */
    public val members: StateFlow<Map<UUID, List<ListShareMember>>> get() = membersByList.asStateFlow()

    @Serializable
    internal data class QueuedDelete(
        val itemID: String,
        val listID: String,
    )

    private val accountScope: String get() = configuredLease?.scope ?: ClearList.GUEST_SCOPE
    private val pullCursor: SharedPullCursor get() = SharedPullCursor(prefs, accountScope)
    private val myUserId: String? get() = auth.currentUserId?.lowercase()

    /** "Someone" until the profile name has loaded. */
    public val myName: String get() = cachedDisplayName ?: "Someone"

    /** The real name only: a placeholder must never be stored as attribution. */
    public val myDisplayNameIfLoaded: String? get() = cachedDisplayName

    // Configuration

    /**
     * Call once the database is ready, and again after an account change, once `AuthClient` has moved to the new
     * account ([SharedListAccountTransitions.completed]). A call while another is still loading the account's queues
     * waits for it, so whoever calls next finds the engine configured (iOS configures in one synchronous step).
     */
    public suspend fun configure() {
        if (configuredLease != null) {
            configuring?.await()
            return
        }
        val lease = auth.accountLease
        configuredLease = lease
        val loaded = CompletableDeferred<Unit>()
        configuring = loaded
        realtime?.onReconnected = {
            launch {
                auth.refreshIfNeeded()
                reconcileAllShared()
                flushQueues()
            }
        }
        // Joined channels hold the JWT they joined with: hand them every new one.
        refreshCollector = scope.launch { auth.sessionRefreshed.collect { realtime?.refreshAccessToken() } }
        try {
            loadQueues()
            rebuildSharedListCache()
        } finally {
            loaded.complete(Unit)
            if (configuring === loaded) configuring = null
        }
        if (configuredLease != lease || !auth.isAuthenticated) return
        launch {
            loadMyDisplayName()
            reconcileAllShared()
            flushQueues()
        }
    }

    /** Back in the foreground: catch up on anything missed, then replay the queues. */
    public fun handleForeground() {
        if (configuredLease == null || !auth.isAuthenticated) return
        launch {
            auth.refreshIfNeeded()
            realtime?.refreshAccessToken()
            reconcileAllShared()
            flushQueues()
        }
    }

    /** Writes the queues now, before an account change replaces them. */
    public fun saveBeforeAccountTransition() {
        persistQueues()
    }

    /**
     * After the account has been deleted on the server: removes its shared
     * copies from this device and every queue, cursor and backup ledger kept
     * for it. Only for the account the engine is configured for.
     */
    public suspend fun removeDeletedAccountData(scope: String) {
        if (scope != accountScope || scope == ClearList.GUEST_SCOPE) throw CancellationException("Not the configured account")
        for (list in store.sharedLists(scope)) {
            if (list.sharedAccountScope == scope) {
                forgetList(list.id)
                store.deleteList(list.id, scope)
            }
        }
        queuedDeletes.clear()
        queuedUpsertItemIds.clear()
        itemJournal = OfflineItemJournal()
        listMetadataJournal = ListMetadataJournal()
        pendingPushItemIds.clear()
        pendingPushListIds.clear()
        // Absorb the write forgetList scheduled, so it can't re-create the keys swept below.
        queueWriter.now()
        for (prefix in listOf("$QUEUE_PREFIX.$scope.", "clearlist.sharedSync.$scope.", "clearlist.backup.$scope.")) {
            prefs.keys(prefix).forEach(prefs::remove)
        }
    }

    /**
     * While an account deletion is pending: stops every operation, channel and
     * push for the account (iOS `suspendNetworking`). The queues stay, for the
     * deletion to remove or a refused deletion to keep.
     */
    public fun suspendNetworking() {
        operations.toList().forEach { it.cancel() }
        operations.clear()
        reconcileAllRunner.cancel()
        subscriberCounts = ListSubscriberCounts()
        subscribedLists.toList().forEach(::closeChannel)
        realtime?.disconnect()
        pushFlushJob?.cancel()
        pushFlushJob = null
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
        recentlyChanged.value = emptySet()
        reconcileAllRunner.cancel()
        refreshCollector?.cancel()
        refreshCollector = null
        subscribedLists.forEach { realtime?.leave(CoopChannel.topic(it)) }
        subscribedLists.clear()
        subscriberCounts = ListSubscriberCounts()
        realtime?.disconnect()
        realtime?.onReconnected = null
        shoppingListIds.clear()
        online.value = emptyMap()
        shoppersByList.value = emptyMap()
        activityByList.value = emptyMap()
    }

    public suspend fun loadMyDisplayName(): String? =
        try {
            fetchMyDisplayName()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    /**
     * The profile's display name, null when it has none. Throws when it couldn't be read, so "no name" is never
     * guessed from a failed request (iOS `fetchMyDisplayName`); once read, the name is kept for presence, the feed
     * and attribution.
     */
    public suspend fun fetchMyDisplayName(): String? {
        cachedDisplayName?.let { return it }
        val name = backend.fetchMyDisplayName()
        if (isCurrentOperation()) cachedDisplayName = name
        return name
    }

    /**
     * Sets the display name on the profile and every membership row (iOS `setDisplayName`, `set_display_name`):
     * trimmed, 1 to 60 characters, else [com.mwbm.clearlist.core.network.SupabaseError.InvalidInput] with the rule
     * before any request. The saved name is used from now on. Returns it.
     */
    public suspend fun setDisplayName(name: String): String {
        val saved = backend.setDisplayName(name)
        if (isCurrentOperation()) cachedDisplayName = saved
        return saved
    }

    /**
     * Runs a screen's write of a synced row and the calls that report it ([itemToggled], [listEdited] …) as one step,
     * never interleaved with the engine applying a server row ([ListRepository] wraps every write in it). Calls nest;
     * keep network calls out of it.
     */
    public suspend fun <T> localEdit(block: suspend () -> T): T = rowsTurn(block)

    private suspend fun <T> rowsTurn(block: suspend () -> T): T {
        if (currentCoroutineContext()[RowsTurn]?.lock === rows) return block()
        return rows.withLock { withContext(RowsTurn(rows)) { block() } }
    }

    /** Marks a coroutine that holds [lock], so its own nested calls go straight in. */
    private class RowsTurn(
        val lock: Mutex,
    ) : AbstractCoroutineContextElement(RowsTurn) {
        companion object Key : CoroutineContext.Key<RowsTurn>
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
        // A viewer's edit can never be sent, so it isn't journalled either.
        if (!auth.isAuthenticated || !syncs(list) || list.isSharedViewer) return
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
            // Crossed-out items don't hold the list open, as the server's `all_done` (ServicesSharedListSyncEngine.swift:711-714).
            launch { alerts.itemCollected(list.id, ListStats(store.items(list.id, list.copyScope), null).allCollected) }
        }
        val me = myUserId
        val to = fields.assigneeId
        if (to != null && to != baseline?.assigneeId && to != me) alerts.itemGiven(item.id, list.id)
        // Blank as Swift's `.whitespacesAndNewlines` has it.
        val noted = SwiftText.trimmed(fields.notes.orEmpty()).isNotEmpty()
        if (baseline != null && fields.notes != baseline.notes && to != null && to != me && noted) {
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
                if (attributed.addedBy != stored.item.addedBy) attributed.addedBy?.let { store.setAddedBy(itemId, it, list.copyScope) }
                row
            } else {
                SupabaseRows.item(stored.item, list.id, myUserId)
            }
        val fullBody = JsonObject(body + entry.fields.fullBodyFields())
        val baseline = entry.baseline
        // The journal entry this request sends must be on disk before it leaves.
        prefs.flush()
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
                    prefs.flush()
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
            pushItem(outgoing(stored.item, list), list)
        }
        for (listId in listIds) store.list(listId, accountScope)?.let { pushListMetadata(outgoing(it)) }
    }

    // Share / join / leave / manage

    /**
     * Shares a list for the first time: uploads the list and every item,
     * creates the owner membership, marks the copy shared, opens its channel
     * and returns an invite. Once the server holds the list and membership, a
     * later failure still leaves the copy marked shared (so it isn't backed
     * up twice as a personal list) before the error is rethrown.
     */
    public suspend fun shareList(
        listId: UUID,
        inviteRole: InviteRole = InviteRole.EDITOR,
    ): ShareInvite =
        withLease {
            val uid = myUserId
            if (!auth.isAuthenticated || uid == null) throw SharedListError.NotAuthenticated()
            var list = requireList(listId)
            if (!list.isVisible(accountScope) ||
                (list.backupAccountScope != ClearList.UNASSIGNED_SCOPE && list.backupAccountScope != accountScope)
            ) {
                throw SharedListError.JoinFailed(
                    "This list belongs to another backup account. Make a personal copy before sharing it from this account.",
                )
            }
            loadMyDisplayName()
            requireList(listId)
            store.updateList(listId, accountScope) { it.copy(backupAccountScope = accountScope) }
            // The list and every item cut to the server bounds where they're stored, so this copy is what's uploaded.
            val (bounded, items) = store.fitToServerBounds(listId, accountScope) ?: throw CancellationException("The list is gone")
            list = bounded
            // Attributed to the sharer once, like any first upload. The rows are still the owner's alone (nobody has
            // joined), so they carry every optional column, null when unset: a value cleared since the personal backup (the
            // same ids) must not survive on the server (ServicesSharedListSyncEngine.swift:389-394, :1645-1649).
            val outbound =
                items.map { item ->
                    val (attributed, row) = ItemAttribution.firstPushRow(item, listId, uid, cachedDisplayName, soleWriter = true)
                    if (attributed.addedBy != item.addedBy) attributed.addedBy?.let { store.setAddedBy(item.id, it, list.copyScope) }
                    Triple(item.id, SyncedItemFields.from(attributed), row)
                }
            val sentMetadata = SyncedListMetadata.from(list)
            backend.upsertListRows(listOf(SupabaseRows.list(list, uid, soleWriter = true)))
            list = requireList(listId)
            listMetadataJournal.receive(sentMetadata, SyncedListMetadata.from(list), listId)
            persistQueues()
            backend.bootstrapOwnerMembership(listId, cachedDisplayName)
            try {
                requireList(listId)
                backend.upsertListItemRows(outbound.map { it.third })
                requireList(listId)
                for ((itemId, fields) in outbound) {
                    serverFields[itemId] = fields
                    itemJournal.remember(fields, itemId, listId)
                }
                persistQueues()
                markShared(listId, uid)
                backend.createShareInvite(listId, inviteRole)
            } catch (e: Exception) {
                // Only repair a copy still live for this account; a cancelled or switched one stays as it is.
                if (e !is CancellationException && isCurrentOperation()) {
                    runCatching { markShared(listId, uid) }
                }
                throw e
            }
        }

    private suspend fun markShared(
        listId: UUID,
        uid: String,
    ) {
        val shared =
            requireList(listId).copy(
                isSharedRemotely = true,
                sharedAccountScope = accountScope,
                shareRole = ShareRole.OWNER,
                shareOwnerId = uid,
            )
        store.saveList(shared)
        sharedListIds += listId
        openChannel(shared)
    }

    /** Another invite link for a list that's already shared. */
    public suspend fun createInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite =
        withLease {
            if (!auth.isAuthenticated) throw SharedListError.NotAuthenticated()
            requireList(listId)
            backend.createShareInvite(listId, role)
        }

    public suspend fun refreshInvites(listId: UUID): List<ShareInvite> =
        withLease {
            requireList(listId)
            backend.fetchShareInvites(listId)
        }

    public suspend fun revokeInvite(invite: ShareInvite): Unit = withLease { backend.revokeShareInvite(invite.id) }

    /**
     * Joins with an invite token (from a link): creates or reuses the local
     * copy, takes the server's details as its baseline and opens the channel,
     * whose first pull is a full one. Returns the list's id for navigation.
     */
    public suspend fun joinList(token: String): UUID =
        withLease {
            if (configuredLease == null) throw SharedListError.NotConfigured()
            if (!auth.isAuthenticated) throw SharedListError.NotAuthenticated()
            loadMyDisplayName()
            val result = backend.acceptInvite(token)
            val listId = result.joinedListId
            if (listId == null) {
                val unavailable = result.error == SupabaseError.ACCOUNT_UNAVAILABLE
                val reason = if (unavailable) SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE else result.error
                throw SharedListError.JoinFailed(reason ?: "Couldn't join this list.")
            }
            if (!isCurrentOperation()) throw CancellationException("The account changed")
            val listType = ListType.fromRaw(result.listType ?: "")
            val local =
                store.list(listId, accountScope)
                    ?: ClearList(
                        id = listId,
                        name = result.listName ?: "Shared List",
                        listType = listType,
                        emoji = result.listEmoji ?: listType.defaultEmoji,
                        accentColorHex = result.accentColorHex ?: "#007AFF",
                    )
            // The server's details replace a stale local copy (a revoked copy joined again) and become the merge baseline.
            val metadata =
                SyncedListMetadata(
                    name = result.listName ?: local.name,
                    emoji = result.listEmoji ?: local.emoji,
                    accentColorHex = result.accentColorHex ?: local.accentColorHex,
                    budget = result.budget,
                )
            val role = ShareRole.fromRaw(result.role)?.takeIf { it != ShareRole.REVOKED } ?: ShareRole.EDITOR
            openChannel(activateSharedCopy(local, role, result.ownerId, metadata))
            listId
        }

    /** A member leaves: the feed records it first, then the local copy goes (it's the owner's list). */
    public suspend fun leaveList(listId: UUID): Unit =
        withLease {
            requireList(listId)
            backend.leaveSharedList(listId, cachedDisplayName)
            requireList(listId)
            forgetList(listId)
            store.deleteList(listId, accountScope)
        }

    /**
     * The owner stops sharing: every invite and membership goes, and the list
     * lives on here as a personal copy with new ids for it and its items, so it
     * can't collide with the server's rows. If the server step fails nothing
     * changes locally and it can simply be retried. Returns the new id.
     */
    public suspend fun stopSharing(listId: UUID): UUID =
        withLease {
            requireList(listId)
            try {
                backend.unshareList(listId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw SharedListError.StopSharingFailed()
            }
            val list = requireList(listId)
            forgetList(listId)
            val detached =
                list.copy(
                    id = UUID.randomUUID(),
                    isSharedRemotely = false,
                    sharedAccountScope = null,
                    shareRole = null,
                    shareOwnerId = null,
                )
            // Recorded first, so a screen that sees the old id go knows where the list went.
            rekeyedLists[listId] = detached.id
            // Its items get new ids too, and keep their photos and the list's recipes.
            store.rekeyList(listId, list.copyScope, detached)
            detached.id
        }

    /**
     * The id a list took when it stopped sharing on this device ([stopSharing]), or null. iOS gives the same model new
     * ids (ServicesSharedListSyncEngine.swift:546-547), so a screen showing it stays on it; Android re-keys the row,
     * and screens follow it here ([observeListFollowingRekeys]) instead of reading the old id going as the list gone.
     */
    public fun rekeyedId(listId: UUID): UUID? = rekeyedLists[listId]

    /**
     * Deletes a shared list from this device without tombstoning its items for
     * everyone else: a member leaves, an owner stops sharing first (members
     * keep a read-only copy) and removes the server row, and a revoked copy is
     * just forgotten. Personal lists are deleted directly by their caller.
     */
    public suspend fun deleteList(listId: UUID) {
        val list = store.list(listId, accountScope) ?: throw CancellationException("The list is gone")
        if (!list.isSharedRemotely) throw SharedListError.NotConfigured()
        when (list.shareRole) {
            ShareRole.REVOKED -> {
                forgetList(listId)
                store.deleteList(listId, list.copyScope)
            }
            ShareRole.OWNER -> {
                val detachedId = stopSharing(listId)
                // Don't leave a memberless row behind on the server.
                try {
                    backend.softDeleteList(listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Nobody can reach it any more; it only costs storage.
                }
                store.deleteList(detachedId, accountScope)
            }
            else -> leaveList(listId)
        }
    }

    public suspend fun removeMember(
        member: ListShareMember,
        listId: UUID,
    ): Unit =
        withLease {
            requireList(listId)
            backend.removeMember(listId, member.userId)
            requireList(listId)
            refreshMembersQuietly(listId)
        }

    public suspend fun updateRole(
        member: ListShareMember,
        role: InviteRole,
        listId: UUID,
    ): Unit =
        withLease {
            requireList(listId)
            backend.updateMemberRole(listId, member.userId, role.raw)
            requireList(listId)
            refreshMembersQuietly(listId)
        }

    /**
     * Mute or Unmute Alerts for this account on a shared list (iOS `ListDetailView.setAlertsMuted`): asks the server,
     * then reads the members again, whose own row then says so ([members]). Throws when the server couldn't be asked;
     * a member list that can't be read again is left to the next refresh, as iOS's `try?` leaves it.
     */
    public suspend fun setAlertsMuted(
        listId: UUID,
        muted: Boolean,
    ): Unit =
        withLease {
            backend.setListMuted(listId, muted)
            refreshMembersQuietly(listId)
        }

    /**
     * Who's coming to the list's event (iOS `fetchRSVPs`): each member's reply by lowercase user id. Throws when it
     * couldn't be read, as the account it was asked for has gone.
     */
    public suspend fun fetchRsvps(listId: UUID): Map<String, String> = withLease { backend.fetchRsvps(listId) }

    /** The user's reply to the list's event, or null to take it back (iOS `setRSVP`); throws when it couldn't be saved. */
    public suspend fun setRsvp(
        listId: UUID,
        status: RsvpStatus?,
    ): Unit = withLease { backend.setRsvp(listId, status) }

    /** Runs a user action as the configured account; it fails with cancellation once the account changes. */
    private suspend fun <T> withLease(action: suspend () -> T): T {
        val lease = configuredLease ?: throw SharedListError.NotConfigured()
        return withContext(AccountOperation(lease)) {
            if (!isCurrentOperation()) throw CancellationException("The account changed")
            action()
        }
    }

    /** The list as it is now for this account, or cancellation (iOS `requireAvailableList`). */
    private suspend fun requireList(listId: UUID): ClearList {
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        return store.list(listId, accountScope)?.takeIf { it.isVisible(accountScope) } ?: throw CancellationException("The list is gone")
    }

    // Subscribe / unsubscribe and inbound realtime

    /**
     * A screen showing a shared list (list detail, shopping mode, share sheet)
     * opens its channel and reconciles. Counted per list: balance every call
     * with [unsubscribe]; the channel stays open until the last presenter leaves.
     */
    public fun subscribe(list: ClearList) {
        subscriberCounts.add(list.id)
        openChannel(list)
    }

    public fun unsubscribe(listId: UUID) {
        if (subscriberCounts.remove(listId)) closeChannel(listId)
    }

    /** Nothing opens while an account deletion is pending, at start-up too (iOS `openChannel`'s guard, :297). */
    private fun openChannel(list: ClearList) {
        if (!auth.isAuthenticated || auth.hasPendingAccountDeletion || !syncs(list) || list.shareRole == ShareRole.REVOKED) return
        val listId = list.id
        if (sharedListIds.add(listId)) launch { seedMissingBaselines(list) }
        if (listId in subscribedLists) {
            launch { reconcile(listId) }
            return
        }
        val realtime = realtime ?: return
        subscribedLists += listId
        val channel = realtime.channel(CoopChannel.topic(listId))
        channel.onPostgresChange = { change -> launch { inbound.withLock { handleRemoteChange(change, listId) } } }
        channel.onPresenceChange = { members ->
            if (configuredLease == auth.accountLease && !auth.hasPendingAccountDeletion) {
                online.value = online.value + (listId to CoopChannel.onlineUserIds(members))
                shoppersByList.value = shoppersByList.value + (listId to CoopChannel.shoppers(members, myUserId))
            }
        }
        realtime.join(channel, CoopChannel.bindings(listId), myUserId, presencePayload(listId))
        launch {
            reconcile(listId)
            refreshMembersQuietly(listId)
            refreshActivity(listId)
            flushQueues()
        }
    }

    private fun closeChannel(listId: UUID) {
        if (!subscribedLists.remove(listId)) return
        realtime?.leave(CoopChannel.topic(listId))
        online.value = online.value - listId
        shoppersByList.value = shoppersByList.value - listId
    }

    /** Shopping mode on a shared list shows "<name> is shopping now" to everyone else on it. */
    public fun setShopping(
        shopping: Boolean,
        listId: UUID,
    ) {
        if (shopping == (listId in shoppingListIds)) return
        if (shopping) shoppingListIds += listId else shoppingListIds -= listId
        if (listId !in subscribedLists) return
        realtime?.let { it.updatePresence(it.channel(CoopChannel.topic(listId)), presencePayload(listId)) }
    }

    private fun presencePayload(listId: UUID) = CoopChannel.presencePayload(myName, listId in shoppingListIds, myUserId)

    /** One streamed row change (API_CONTRACT §4.3). Never advances the pull cursor: only a completed pull may. */
    internal suspend fun handleRemoteChange(
        change: RealtimePostgresChange,
        listId: UUID,
    ) {
        when (change.table) {
            "list_items" -> {
                val remote = decodeRecord(change.record, RemoteListItem.serializer()) ?: return
                if (isMine(remote.lastModifiedBy)) return
                val list = store.list(listId, accountScope)?.takeIf { syncs(it) && it.shareRole != ShareRole.REVOKED } ?: return
                applyRemoteItem(remote, list, pulse = true)
            }
            "grocery_lists" -> {
                val remote = decodeRecord(change.record, RemoteList.serializer()) ?: return
                // Our own echo, always: a later local edit must never be rebased onto it.
                if (isMine(remote.lastModifiedBy)) return
                val list = store.list(listId, accountScope)?.takeIf { syncs(it) && it.shareRole != ShareRole.REVOKED } ?: return
                applyRemoteList(remote, list)
            }
            "list_activity" -> {
                val row = decodeRecord(change.record, ListActivityRow.serializer()) ?: return
                val entry = ActivityEntry.from(row) ?: return
                val feed = listOf(entry) + activityByList.value[listId].orEmpty()
                activityByList.value = activityByList.value + (listId to feed.take(ActivityEntry.FEED_LIMIT))
            }
            "list_shares" -> {
                // A DELETE carries only the key and reaches every list's channel: react only to this list's rows.
                if (change.kind == RealtimePostgresChange.Kind.DELETE) {
                    val rowId = (change.oldRecord["id"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: return
                    if (membersByList.value[listId]?.any { it.id.lowercase() == rowId } != true) return
                }
                refreshMembersQuietly(listId)
            }
        }
    }

    private fun isMine(userId: String?): Boolean = userId != null && userId.lowercase() == myUserId

    private fun <T> decodeRecord(
        record: JsonObject,
        serializer: KSerializer<T>,
    ): T? {
        if (record.isEmpty()) return null
        return try {
            SyncJson.decodeFromJsonElement(serializer, record)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // Reconcile (pull)

    /**
     * Imports lists shared with this account elsewhere, then pulls every shared
     * list. Overlapping triggers (start-up, foreground, reconnect) share one
     * pass, so the import can't race itself into duplicate lists.
     */
    public suspend fun reconcileAllShared() {
        val lease = configuredLease ?: return
        reconcileAllRunner.run {
            withContext(AccountOperation(lease)) {
                if (!isCurrentOperation()) return@withContext
                importRemoteSharedLists()
                if (!isCurrentOperation()) return@withContext
                rebuildSharedListCache()
                for (listId in sharedListIds.toList()) reconcile(listId)
            }
        }
    }

    /**
     * Brings in shared lists that exist on the server but not here (made on the
     * website, or joined on another device) and restores a revoked copy whose
     * membership was granted again. A local list stays private unless it's
     * already shared.
     */
    private suspend fun importRemoteSharedLists() {
        if (!auth.isAuthenticated) return
        val shares =
            try {
                backend.fetchMyShares()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
        if (!isCurrentOperation()) return
        for (share in shares) {
            val listId = runCatching { UUID.fromString(share.listId) }.getOrNull() ?: continue
            val role = ShareRole.fromRaw(share.role) ?: ShareRole.EDITOR
            val existing = store.list(listId, accountScope)
            if (existing != null && existing.shareRole != ShareRole.REVOKED) {
                if (existing.isSharedRemotely) setShareRole(role, existing)
                continue
            }
            val remote =
                try {
                    backend.fetchRemoteList(listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (remote == null || remote.deletedAt != null) continue
            if (!isCurrentOperation()) return
            // A join or another pass may have created the copy meanwhile.
            val current = store.list(listId, accountScope)
            if (current != null) {
                if (current.shareRole == ShareRole.REVOKED) {
                    activateSharedCopy(current, role, remote.userId, SyncedListMetadata.from(remote))
                }
                continue
            }
            val created =
                ClearList(
                    id = listId,
                    name = remote.name,
                    listType = ListType.fromRaw(remote.listType),
                    emoji = remote.emoji,
                    accentColorHex = remote.accentColorHex,
                    budget = ServerBounds.amount(remote.budget),
                )
            activateSharedCopy(created, role, remote.userId, SyncedListMetadata.from(remote))
        }
    }

    /**
     * Makes a local copy a live membership (a fresh join, or a revoked copy
     * joined again), un-archives it and forces a full pull. The server's
     * metadata replaces the local copy's and becomes the merge baseline, so a
     * stale copy can't be PATCHed over the owner's list. Items get baselines
     * too, so an edit before the first pull sends only the edited fields.
     */
    internal suspend fun activateSharedCopy(
        list: ClearList,
        role: ShareRole,
        ownerId: String?,
        metadata: SyncedListMetadata,
    ): ClearList {
        val activated =
            metadata
                .applyTo(
                    list.copy(
                        isSharedRemotely = true,
                        sharedAccountScope = accountScope,
                        shareRole = role,
                        shareOwnerId = ownerId,
                        isArchived = false,
                        archiveReason = null,
                    ),
                ).fitServerBounds()
        store.saveList(activated)
        listMetadataJournal.adopt(SyncedListMetadata.from(activated), activated.id)
        sharedListIds += activated.id
        seedMissingBaselines(activated)
        pullCursor.restart(activated.id)
        persistQueues()
        return activated
    }

    /**
     * Viewers can't write: a downgrade discards unsent edits and re-pulls
     * instead of retrying them forever. A promotion seeds baselines (the
     * read-only copy mirrors the server), so the first edit sends only itself.
     */
    internal suspend fun setShareRole(
        role: ShareRole,
        list: ClearList,
    ): ClearList {
        if (list.shareRole == role) return list
        val couldEdit = list.shareRole != null && !list.isSharedViewer
        // Only the role changes: whatever a screen wrote since [list] was read stays.
        val updated = rowsTurn { store.updateList(list.id, accountScope) { it.copy(shareRole = role) } } ?: return list
        if (couldEdit && updated.isSharedViewer) resetSyncState(list.id)
        if (!couldEdit && !updated.isSharedViewer && list.id in sharedListIds) seedMissingBaselines(updated)
        return updated
    }

    /**
     * A delta pull (a full one on the first run), then a push of local rows the
     * server has never seen. Every page arrives before anything is applied, and
     * the cursor only moves to a server time this pull received.
     */
    public suspend fun reconcile(listId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        val list = store.list(listId, accountScope) ?: return
        if (!syncs(list)) return
        val cursor = pullCursor
        val lastSync = cursor.lastSync(listId)
        val since = cursor.pullStart(listId)
        try {
            // The list row first: RLS hides it once access ends.
            val remoteList = backend.fetchRemoteList(listId)
            var current = availableList(listId) ?: return
            if (remoteList != null) {
                applyRemoteList(remoteList, current)
            } else if (current.shareRole != ShareRole.OWNER) {
                handleRevocation(listId)
                return
            }
            current = availableList(listId) ?: return
            // A tombstoned list revoked this copy: its items stay as they are in the archive.
            if (current.shareRole == ShareRole.REVOKED || listId !in sharedListIds) return

            val remoteItems = backend.fetchRemoteListItems(listId, since)
            current = availableList(listId) ?: return
            if (current.shareRole == ShareRole.REVOKED || listId !in sharedListIds) return
            var newest = lastSync
            for (remote in remoteItems) {
                applyRemoteItem(remote, current, pulse = false)
                val stamp = SupabaseTimestamp.parse(remote.updatedAt)
                if (stamp != null && (newest == null || stamp > newest)) newest = stamp
            }
            if (newest != null && newest != lastSync) cursor.advance(listId, newest)

            // A first pull: anything local the server doesn't know (made offline or before sharing) is pushed.
            if (lastSync == null && !current.isSharedViewer) {
                val remoteIds = remoteItems.mapNotNullTo(HashSet()) { runCatching { UUID.fromString(it.id) }.getOrNull() }
                for (item in store.items(listId, current.copyScope)) {
                    if (item.id in remoteIds) continue
                    // A complete pull without the row: any baseline is a seeded assumption, and the push must be an insert.
                    if (itemPushCoordinator.sentFields[item.id] == null) {
                        serverFields.remove(item.id)
                        itemJournal.forgetBaseline(item.id)
                    }
                    pushItem(outgoing(item, current), current)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: realtime, reconnect or the next foreground retries.
        }
    }

    /** The list as it is now, after a suspension: still this account's live shared copy (iOS `requireAvailableList`). */
    private suspend fun availableList(listId: UUID): ClearList? {
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        return store.list(listId, accountScope)?.takeIf { syncs(it) }
    }

    /**
     * Applies one server row: a tombstone deletes, anything else merges with unsent local edits. Read, merged and
     * written in one turn ([rows]), so a screen's edit lands before or after it, never in between.
     */
    internal suspend fun applyRemoteItem(
        remote: RemoteListItem,
        list: ClearList,
        pulse: Boolean,
    ): Unit = rowsTurn { applyRemoteItemInTurn(remote, list, pulse) }

    private suspend fun applyRemoteItemInTurn(
        remote: RemoteListItem,
        list: ClearList,
        pulse: Boolean,
    ) {
        val itemId = runCatching { UUID.fromString(remote.id) }.getOrNull() ?: return
        val key = itemId.toString()
        // A local delete waiting to be sent wins over any remote edit.
        if (queuedDeletes.any { it.itemID == key }) return
        val existing = store.item(itemId, accountScope)?.takeIf { it.listId == list.id }?.item

        if (remote.deletedAt != null) {
            serverFields.remove(itemId)
            itemJournal.removeItem(itemId)
            queuedUpsertItemIds.remove(key)
            queueWriter.request()
            if (existing != null) store.deleteItem(itemId, list.copyScope)
            return
        }

        val received = ItemAttribution.receive(remote, existing ?: ListItem(id = itemId, name = remote.name), isNew = existing == null)
        val incoming = SyncedItemFields.from(remote, received)
        val local = SyncedItemFields.from(received)
        val pending = itemJournal.merge(incoming, itemId)
        val merged =
            when {
                pending != null -> {
                    // Edits made since the journal's snapshot count too.
                    val withLatest = pending.merging(local, serverFields[itemId])
                    itemJournal.record(itemId, list.id, withLatest, incoming)
                    withLatest
                }
                // An ID-only queued edit without an ancestor must never be discarded.
                key in queuedUpsertItemIds && serverFields[itemId] == null -> local
                existing == null -> incoming
                else -> incoming.merging(local, serverFields[itemId])
            }
        store.saveItem(list.id, merged.applyTo(received), list.copyScope)
        serverFields[itemId] = incoming
        itemJournal.remember(incoming, itemId, list.id)
        queueWriter.request()

        if (pulse) {
            recentlyChanged.value = recentlyChanged.value + itemId
            launch {
                delay(PULSE)
                recentlyChanged.value = recentlyChanged.value - itemId
            }
        }
    }

    /**
     * The server's list row: a tombstone revokes this copy; otherwise its metadata merges with unsent local edits.
     * Merged into [list] as it's stored now, in one turn ([rows]): a screen's edit since [list] was read is kept.
     */
    internal suspend fun applyRemoteList(
        remote: RemoteList,
        list: ClearList,
    ): Unit =
        rowsTurn {
            val current = store.list(list.id, accountScope)?.takeIf { syncs(it) } ?: return@rowsTurn
            if (remote.deletedAt != null) {
                if (current.shareRole != ShareRole.OWNER) handleRevocation(current.id)
                return@rowsTurn
            }
            val merged = listMetadataJournal.receive(SyncedListMetadata.from(remote), SyncedListMetadata.from(current), current.id)
            // is_pinned and is_archived are personal: never applied from the server.
            store.saveList(merged.applyTo(current))
            queueWriter.request()
        }

    /** Access ended (removed, or the share torn down): keep the offline data as an archived, read-only copy. */
    internal suspend fun handleRevocation(listId: UUID): Unit =
        rowsTurn {
            forgetList(listId)
            store.list(listId, accountScope)?.let { store.saveList(it.copy(shareRole = ShareRole.REVOKED, isArchived = true)) }
        }

    /** Stops syncing a list entirely and drops every piece of its sync state. */
    internal suspend fun forgetList(listId: UUID) {
        subscriberCounts.forget(listId)
        closeChannel(listId)
        sharedListIds.remove(listId)
        activityByList.value = activityByList.value - listId
        membersByList.value = membersByList.value - listId
        resetSyncState(listId)
        pullCursor.forget(listId)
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
                prefs.flush()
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
        refreshMembersQuietly(UUID.fromString(delete.listID))
    }

    /**
     * Fetches a list's members and acts on our own row: a role the owner changed
     * applies now (a demoted editor would otherwise keep queuing refused
     * writes), and a missing row means we were removed. Throws when the members
     * couldn't be fetched, so the share sheet can offer a retry.
     */
    public suspend fun refreshMembers(listId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        val fetched = backend.fetchListMembers(listId)
        if (!isCurrentOperation()) return
        membersByList.value = membersByList.value + (listId to fetched)
        val me = myUserId ?: return
        val list = store.list(listId, accountScope) ?: return
        if (!list.isSharedRemotely || list.shareRole == ShareRole.REVOKED) return
        val own = fetched.firstOrNull { it.userId.lowercase() == me }
        if (own != null) {
            val role = ShareRole.fromRaw(own.role)?.takeIf { it != ShareRole.REVOKED }
            if (role != null && role != list.shareRole) setShareRole(role, list)
        } else if (list.shareRole != ShareRole.OWNER) {
            handleRevocation(listId)
        }
    }

    public suspend fun refreshActivity(listId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        val rows =
            try {
                backend.fetchActivity(listId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
        if (!isCurrentOperation()) return
        activityByList.value = activityByList.value + (listId to rows.mapNotNull { ActivityEntry.from(it) })
    }

    private suspend fun refreshMembersQuietly(listId: UUID) {
        try {
            refreshMembers(listId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next event, foreground or reconnect retries.
        }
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
                itemJournal.record(itemId, list.id, SyncedItemFields.from(outgoing(stored.item, list)), serverFields[itemId])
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
                rowsTurn {
                    val list = store.list(UUID.fromString(key), accountScope)
                    if (list != null && syncs(list)) store.saveList(entry.fields.applyTo(list))
                }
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
            rowsTurn {
                val listId = UUID.fromString(entry.listId)
                val list = store.list(listId, accountScope)?.takeIf { syncs(it) } ?: return@rowsTurn
                val itemId = UUID.fromString(key)
                val existing = store.item(itemId, accountScope)
                if (existing != null && existing.listId != listId) return@rowsTurn
                val item = existing?.item ?: ListItem(id = itemId, name = entry.fields.name)
                store.saveItem(listId, entry.fields.applyTo(item), list.copyScope)
                entry.baseline?.let { serverFields[itemId] = it } ?: serverFields.remove(itemId)
                if (key !in queuedUpsertItemIds) queuedUpsertItemIds += key
            }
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
        for (item in store.items(list.id, list.copyScope)) {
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
        val items = store.items(listId, accountScope)
        val queued = items.map { it.id.toString() }.toSet() + itemJournal.entries.filterValues { it.listId == list }.keys
        queuedUpsertItemIds.removeAll { it in queued }
        items.forEach { serverFields.remove(it.id) }
        itemJournal.removeList(listId)
        queueWriter.request()
    }

    /** A list the engine syncs for this account. */
    private fun syncs(list: ClearList): Boolean = list.isSharedRemotely && list.isVisible(accountScope)

    /**
     * A stored item about to be sent, cut to the server bounds where it's stored too, as iOS's `outgoingFields` cuts
     * the model it sends (ServicesSharedListSyncEngine.swift:1486-1489). Rows [ListRepository] wrote already are, so
     * this writes only one that got here another way; a view-only copy, which sends nothing, is left alone.
     */
    private suspend fun outgoing(
        item: ListItem,
        list: ClearList,
    ): ListItem =
        if (!syncs(list) || list.isSharedViewer) {
            item
        } else {
            store.fitItemToServerBounds(list.id, item, list.copyScope) ?: item.fitServerBounds()
        }

    /** [outgoing] for a stored list's details (iOS `outgoingMetadata`, :1491-1494). */
    private suspend fun outgoing(list: ClearList): ClearList =
        if (!syncs(list) || list.isSharedViewer) list else store.fitListToServerBounds(list, list.copyScope) ?: list.fitServerBounds()

    /**
     * The account whose copy this list is (this account for a personal list):
     * writes based on a list read earlier go back to that same copy, never to
     * another account's copy of the same id.
     */
    private val ClearList.copyScope: String get() = sharedAccountScope ?: accountScope

    /** Work for the configured account, launched with its lease so it goes inert after an account change. */
    private fun launch(work: suspend () -> Unit) {
        val lease = configuredLease ?: return
        val job =
            scope.launch {
                // iOS `launch` (:171): nothing runs for an account whose deletion is pending.
                withContext(AccountOperation(lease)) { if (isCurrentOperation() && !auth.hasPendingAccountDeletion) work() }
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
    internal val configuredAccount: AccountLease? get() = configuredLease
    internal val pendingDeletes: List<QueuedDelete> get() = queuedDeletes
    internal val pendingUpserts: List<String> get() = queuedUpsertItemIds
    internal val journal: OfflineItemJournal get() = itemJournal
    internal val metadataJournal: ListMetadataJournal get() = listMetadataJournal

    public companion object {
        internal const val QUEUE_PREFIX: String = "clearlist.coopQueue"
        public val PUSH_DEBOUNCE: Duration = 400.milliseconds
        public val PULSE: Duration = 3.seconds
    }
}
