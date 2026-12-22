package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.model.AppStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

/** The phone's Clearlist as the watch reaches it: the Data Layer on Wear OS, a fake in tests. */
public interface PhoneLink {
    /** Whether the phone's Clearlist can be messaged now (iOS `WCSession.isReachable`). */
    public suspend fun isReachable(): Boolean

    /** Sends [message] to the phone now; false when it couldn't be sent (iOS `sendMessage`'s error handler). */
    public suspend fun send(message: WatchMessage): Boolean
}

/** What the watch shows (iOS `WatchConnectivityManager`'s published state). */
public data class WatchState(
    val lists: List<WatchListSnapshot> = emptyList(),
    val groceryListId: String = "",
    /** Ticks can be made: the Data Layer is up and the phone has an account (iOS `isReadyForChanges`). */
    val isReadyForChanges: Boolean = false,
    /** "Couldn't Sync Changes" and why (iOS `syncError`). */
    val syncError: String? = null,
    /** The phone's style, which the watch's look follows (W39). */
    val style: AppStyle = AppStyle.NATIVE,
    /** The next plans, at most four. */
    val nowNext: List<WatchNowNext> = emptyList(),
    /** The cooking step in hand on the phone; null when nothing is cooking. Read only here. */
    val cooking: CookingGlance? = null,
    /** Changes made on the watch the phone hasn't answered for yet (ticks, adds, reviews). */
    val queued: Int = 0,
) {
    /** Approvals and chores by the List Rules (`ChoresModel`, §8.5). */
    val chores: WatchChores get() = WatchChores.make(lists)

    /** The list featured first: the grocery list, else the first pinned, else the first (iOS `groceryList`). */
    val groceryList: WatchListSnapshot? get() = WatchListSnapshot.primary(lists, groceryListId)

    public fun list(id: String): WatchListSnapshot? = lists.firstOrNull { it.id == id }
}

/**
 * The watch's side of the phone link (iOS `WatchConnectivityManager`, WatchConnectivityManager.swift): it shows the
 * lists the phone last sent, keeps them (with the watch's own ticks) for the next launch, and sends each tick to the
 * phone as a queued operation.
 *
 * A tick is queued first ([WatchOutbox], with its operation id and this watch's next sequence), shown at once, then
 * sent while the phone can be reached. It stays queued until the phone answers for it: sent ticks aren't sent again in
 * the meantime (in flight), but every one still queued is sent again when the phone comes back, when the watch starts,
 * and when fresh lists arrive. A replay keeps its operation id and sequence, so the phone, which acknowledges a
 * redelivery without applying it twice, never ticks twice. Lists from the phone are shown with the queued ticks over
 * them until the phone accepts those. A phone that moved to another account drops the old account's ticks; a signed-out
 * phone clears the watch.
 */
public class WatchSession(
    private val outbox: WatchOutbox,
    private val cache: WatchSnapshotCache,
    private val phone: PhoneLink,
    private val clock: () -> Instant = Instant::now,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(WatchState())
    public val state: StateFlow<WatchState> = mutableState.asStateFlow()

    /** Ticks sent as messages and not yet answered: later flushes skip them until the phone may have missed them. */
    private val inFlight = mutableSetOf<UUID>()

    /** The Data Layer is up (iOS: the session activated). */
    private var activated = false

    private var loaded = false

    /** The lists as the phone sent them, with the watch's own ticks over them but not its reviews (those are laid over by [shown]). */
    private var base: List<WatchListSnapshot> = emptyList()

    /** The kept lists, as iOS reads its App Group as the manager starts. Reads storage: call off the main thread. */
    public suspend fun load(): Unit = mutex.withLock { loadIfNeeded() }

    private fun loadIfNeeded() {
        if (loaded) return
        loaded = true
        base = cache.lists()
        mutableState.update {
            it.copy(
                lists = shown(),
                groceryListId = cache.groceryListId(),
                style = cache.style(),
                nowNext = cache.nowNext(),
                cooking = cache.cooking(),
                queued = queuedCount(),
            )
        }
    }

    /** [base] with the queued reviews over it: an approved or rejected row leaves the approvals at once (§8.5). */
    private fun shown(): List<WatchListSnapshot> {
        val scope = runCatching { outbox.activeScope() }.getOrNull() ?: return base
        var lists = base
        for (entry in runCatching { outbox.entries(scope) }.getOrDefault(emptyList())) {
            if (entry is OutboxEntry.Review) lists = WatchListSnapshot.reviewed(entry.action, entry.itemIds, entry.listId, lists) ?: lists
        }
        return lists
    }

    private fun queuedCount(): Int = runCatching { outbox.activeScope().let { outbox.entries(it).size } }.getOrDefault(0)

    /**
     * The Data Layer is up ([available]) or not (iOS `activationDidCompleteWith`): with the lists the phone last left
     * ([received]) shown only if the watch has none of its own (a kept optimistic tick may be newer), then a sync asked
     * for and the queue sent.
     */
    public suspend fun activate(
        available: Boolean,
        received: PhoneListsContext?,
    ): Unit =
        mutex.withLock {
            loadIfNeeded()
            activated = available
            mutableState.update { it.copy(isReadyForChanges = available) }
            if (!available) return@withLock
            inFlight.clear()
            if (state.value.lists.isEmpty() && received != null) applyContext(received)
            requestSyncLocked()
            flushLocked()
        }

    /** Ticks or unticks an item and sends it to the phone (iOS `toggleItem(listID:itemID:currentlyChecked:)`). */
    public suspend fun toggleItem(
        listId: String,
        itemId: String,
        currentlyChecked: Boolean,
    ): Unit =
        mutex.withLock {
            if (!activated) return@withLock
            reporting {
                val lists = state.value.lists
                val list = lists.firstOrNull { it.id == listId }
                val scope = list?.accountScope
                if (list == null || list.items.none { it.id == itemId } || scope == null) {
                    throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
                }
                if (!list.allowsChanges) throw WatchInboxException(WatchInboxError.READ_ONLY)
                // W16: a tap the rules refuse, or on a tick already waiting, does nothing.
                if (list.items.first { it.id == itemId }.let { !it.isChecked && !it.canTick }) return@reporting
                val newState = !currentlyChecked
                outbox.enqueueOrderedToggle(WatchToggle(listId, itemId, newState, clock()), scope)
                base = WatchListSnapshot.mirroring(newState, itemId, listId, base) ?: base
                mutableState.update { it.copy(lists = shown(), queued = queuedCount()) }
                cache.writeLists(base, scope)
                flushLocked()
            }
        }

    /**
     * Queues [text] to add to [listId] (iOS `add(listID:text:)`, S53): the phone splits it into items and adds them by the List
     * Rules. Nothing shows until the phone's next lists; the entry waits in the outbox while the phone is away.
     */
    public suspend fun addItem(
        listId: String,
        text: String,
    ): Unit =
        mutex.withLock {
            if (!activated) return@withLock
            reporting {
                val trimmed = text.trim()
                val list = state.value.list(listId)
                val scope = list?.accountScope
                if (trimmed.isEmpty()) return@reporting
                if (list == null || scope == null) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
                if (list.canAdd != true) throw WatchInboxException(WatchInboxError.READ_ONLY)
                outbox.enqueueAdd(listId, trimmed, scope, clock())
                mutableState.update { it.copy(queued = queuedCount()) }
                flushLocked()
            }
        }

    /**
     * Approves or rejects waiting ticks (iOS `review(listID:itemIDs:action:)`, W33): the rows leave the approvals at once, and
     * the phone sends the review. Only an admin of the list may ([WatchListSnapshot.isAdmin]).
     */
    public suspend fun review(
        listId: String,
        itemIds: List<String>,
        action: WatchReviewAction,
    ): Unit =
        mutex.withLock {
            if (!activated) return@withLock
            reporting {
                val list = state.value.list(listId)
                val scope = list?.accountScope
                if (list == null || scope == null || itemIds.isEmpty()) throw WatchInboxException(WatchInboxError.ACCOUNT_CHANGED)
                if (list.isAdmin != true) throw WatchInboxException(WatchInboxError.READ_ONLY)
                outbox.enqueueReview(listId, itemIds.take(MAX_REVIEW_ITEMS), action, scope, clock())
                mutableState.update { it.copy(lists = shown(), queued = queuedCount()) }
                flushLocked()
            }
        }

    /** Sends each queued change the phone hasn't got in flight, once per flush (iOS `flushOutbox`). */
    public suspend fun flushOutbox(): Unit = mutex.withLock { flushLocked() }

    /** Sends each queued tick the phone hasn't got in flight, once per flush (iOS `flushPendingToggles`). */
    public suspend fun flushPendingToggles(): Unit = flushOutbox()

    /** Asks the phone to send its lists again (iOS `requestSync`). */
    public suspend fun requestSync(): Unit = mutex.withLock { requestSyncLocked() }

    /**
     * The phone came within reach or went (iOS `sessionReachabilityDidChange`): back in reach, every queued tick may
     * have been missed, so all are sent again, after a sync is asked for.
     */
    public suspend fun reachabilityChanged(reachable: Boolean): Unit =
        mutex.withLock {
            if (!reachable || !activated) return@withLock
            inFlight.clear()
            requestSyncLocked()
            flushLocked()
        }

    /** Lists from the phone (iOS `didReceiveApplicationContext`). */
    public suspend fun receive(context: PhoneListsContext): Unit = mutex.withLock { applyContext(context) }

    /** The phone's answer to one tick (iOS `apply(_ receipt:)`). */
    public suspend fun receive(receipt: WatchMessage.Receipt): Unit =
        mutex.withLock {
            if (receipt.accepted) {
                val id = receipt.operationId ?: return@withLock
                val scope = receipt.accountScope ?: return@withLock
                inFlight.remove(id)
                reporting { outbox.acknowledge(setOf(id), scope) }
                mutableState.update { it.copy(queued = queuedCount()) }
                return@withLock
            }
            mutableState.update { it.copy(syncError = receipt.message) }
            // Older phones name no tick: every one in flight may be sent again.
            val id = receipt.operationId
            if (id == null) {
                inFlight.clear()
                return@withLock
            }
            inFlight.remove(id)
            // A refused add or review can never succeed as it is: it leaves the queue, and a review's rows come back (§8.5).
            val refusedScope = receipt.accountScope
            val watchActive = runCatching { outbox.activeScope() }.getOrNull()
            if (refusedScope != null && refusedScope == watchActive) {
                val entry = runCatching { outbox.entries(refusedScope) }.getOrDefault(emptyList()).firstOrNull { it.id == id }
                if (entry is OutboxEntry.Add || entry is OutboxEntry.Review) {
                    reporting { outbox.remove(setOf(id), refusedScope) }
                    mutableState.update { it.copy(lists = shown(), queued = queuedCount()) }
                    return@withLock
                }
            }
            // A refused tick for an account the watch no longer uses can never be accepted: drop it, with every other
            // one for an inactive account. (When the phone switches first, its next lists do the same.)
            val rejectedScope = receipt.accountScope ?: return@withLock
            val watchScope = runCatching { outbox.activeScope() }.getOrNull() ?: return@withLock
            if (rejectedScope == watchScope) return@withLock
            reporting { outbox.discardToggles(exceptScope = watchScope) }
        }

    /** "Couldn't Sync Changes" dismissed. */
    public fun dismissSyncError() {
        mutableState.update { it.copy(syncError = null) }
    }

    private suspend fun requestSyncLocked() {
        if (phone.isReachable()) phone.send(WatchMessage.RequestSync)
    }

    private suspend fun flushLocked() {
        if (!activated) return
        reporting {
            // No account yet (the phone has sent nothing): nothing can be queued, so there's nothing to send. iOS
            // reports this as "Open Clearlist before adding changes from another app." at a new Watch's first start.
            val scope =
                try {
                    outbox.activeScope()
                } catch (e: WatchInboxException) {
                    if (e.error == WatchInboxError.UNAVAILABLE) return@reporting
                    throw e
                }
            val pending = outbox.orderedEntries(scope).filter { it.id !in inFlight }
            if (pending.any { it is OutboxEntry.Toggle && (it.toggle.sourceId == null || it.toggle.sourceSequence == null) }) {
                throw WatchInboxException(WatchInboxError.CORRUPT)
            }
            // Out of reach, they stay queued and go when the phone is back (reachabilityChanged).
            if (pending.isEmpty() || !phone.isReachable()) return@reporting
            for (entry in pending) {
                inFlight += entry.id
                val message =
                    when (entry) {
                        is OutboxEntry.Toggle -> WatchMessage.Toggle(entry.toggle, scope, entry.id)
                        is OutboxEntry.Add -> WatchMessage.Add(entry.listId, entry.text, scope, entry.id)
                        is OutboxEntry.Review -> WatchMessage.Review(entry.listId, entry.itemIds, entry.action, scope, entry.id)
                    }
                // Not sent: no longer held, so the next flush tries it again.
                if (!phone.send(message)) inFlight -= entry.id
            }
        }
    }

    /** iOS `applyApplicationContext`. */
    private suspend fun applyContext(context: PhoneListsContext) {
        val scope = context.accountScope
        reporting {
            if (scope.isEmpty()) {
                outbox.deactivate()
                cache.clear()
                base = emptyList()
                mutableState.update {
                    it.copy(
                        lists = emptyList(),
                        groceryListId = "",
                        isReadyForChanges = false,
                        style = AppStyle.NATIVE,
                        nowNext = emptyList(),
                        cooking = null,
                        queued = 0,
                    )
                }
                return@reporting
            }
            val decoded = context.decodedLists() ?: return@reporting
            if (decoded.any { it.accountScope != scope }) return@reporting
            outbox.activate(scope)
            // The phone moved to this account: ticks queued for any other one can never be accepted.
            outbox.discardToggles(exceptScope = scope)
            // Optimistic ticks stay shown until the phone accepts them.
            var lists = decoded
            for (entry in outbox.toggles(scope)) {
                lists = WatchListSnapshot.mirroring(entry.toggle.targetChecked, entry.toggle.itemId, entry.toggle.listId, lists) ?: lists
            }
            base = lists
            val nowNext = context.decodedNowNext()
            cache.writeLists(lists, scope)
            cache.writeGroceryListId(context.groceryListId, scope)
            val cooking = CookingGlance.decode(context.cooking)
            cache.writeLook(context.style, nowNext, scope, cooking)
            mutableState.update {
                it.copy(
                    lists = shown(),
                    groceryListId = context.groceryListId,
                    isReadyForChanges = activated,
                    style = context.appStyle(),
                    nowNext = nowNext,
                    cooking = cooking,
                    queued = queuedCount(),
                )
            }
            flushLocked()
        }
    }

    private companion object {
        /** `clearlist_review_ticks` takes at most this many items (CompanionReviews). */
        const val MAX_REVIEW_ITEMS = 50
    }

    /** Runs [action], showing a queue failure as "Couldn't Sync Changes" (iOS `catch { syncError = … }`). */
    private inline fun reporting(action: () -> Unit) {
        try {
            action()
        } catch (e: WatchInboxException) {
            mutableState.update { it.copy(syncError = e.message) }
        }
    }
}
