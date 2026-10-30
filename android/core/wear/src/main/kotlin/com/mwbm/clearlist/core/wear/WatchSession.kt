package com.mwbm.clearlist.core.wear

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
) {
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

    /** The kept lists, as iOS reads its App Group as the manager starts. Reads storage: call off the main thread. */
    public suspend fun load(): Unit = mutex.withLock { loadIfNeeded() }

    private fun loadIfNeeded() {
        if (loaded) return
        loaded = true
        mutableState.update { it.copy(lists = cache.lists(), groceryListId = cache.groceryListId()) }
    }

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
                val newState = !currentlyChecked
                outbox.enqueueOrderedToggle(WatchToggle(listId, itemId, newState, clock()), scope)
                val mirrored = WatchListSnapshot.mirroring(newState, itemId, listId, lists) ?: lists
                mutableState.update { it.copy(lists = mirrored) }
                cache.writeLists(mirrored, scope)
                flushLocked()
            }
        }

    /** Sends each queued tick the phone hasn't got in flight, once per flush (iOS `flushPendingToggles`). */
    public suspend fun flushPendingToggles(): Unit = mutex.withLock { flushLocked() }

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
            val pending = outbox.orderedToggles(scope).filter { it.id !in inFlight }
            if (pending.any { it.toggle.sourceId == null || it.toggle.sourceSequence == null }) {
                throw WatchInboxException(WatchInboxError.CORRUPT)
            }
            // Out of reach, they stay queued and go when the phone is back (reachabilityChanged).
            if (pending.isEmpty() || !phone.isReachable()) return@reporting
            for (entry in pending) {
                inFlight += entry.id
                // Not sent: no longer held, so the next flush tries it again.
                if (!phone.send(WatchMessage.Toggle(entry.toggle, scope, entry.id))) inFlight -= entry.id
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
                mutableState.update { it.copy(lists = emptyList(), groceryListId = "", isReadyForChanges = false) }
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
            cache.writeLists(lists, scope)
            cache.writeGroceryListId(context.groceryListId, scope)
            mutableState.update { it.copy(lists = lists, groceryListId = context.groceryListId, isReadyForChanges = activated) }
            flushLocked()
        }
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
