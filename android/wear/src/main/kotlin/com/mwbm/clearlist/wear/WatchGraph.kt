package com.mwbm.clearlist.wear

import com.mwbm.clearlist.core.wear.BlobStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchDataLayer
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchOutbox
import com.mwbm.clearlist.core.wear.WatchSession
import com.mwbm.clearlist.core.wear.WatchSnapshotCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import com.mwbm.clearlist.wear.standalone.StandaloneWatchPhone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The watch app's one session with the phone (iOS `WatchConnectivityManager.shared`): its queue and kept lists on
 * [outboxStorage] and [listsStorage], the phone through [phone]. It starts once, whoever needs it first (the screen,
 * the listener service the phone wakes, the Tile): the kept lists, then the Data Layer with the phone's last lists.
 * [tilesChanged] is told whenever what the Tile shows has changed.
 */
class WatchGraph(
    outboxStorage: BlobStore,
    listsStorage: BlobStore,
    val phone: WatchPhone,
    private val scope: CoroutineScope,
    private val tilesChanged: () -> Unit = {},
    /** The server in the phone's place on a standalone watch (W42): pulled at start and every 15 minutes while the app lives. */
    private val standalone: StandaloneWatchPhone? = null,
) {
    private val outbox = WatchOutbox(outboxStorage)
    val session: WatchSession = WatchSession(outbox, WatchSnapshotCache(listsStorage, outbox), phone).also { standalone?.attach(it) }

    private val start: Deferred<Unit> by lazy {
        val started = CompletableDeferred<Unit>()
        scope.launch {
            try {
                session.load()
                val available = phone.isAvailable()
                session.activate(available, if (available) phone.lastLists() else null)
                standalone?.let { server ->
                    scope.launch {
                        while (true) {
                            server.refresh()
                            delay(StandaloneWatchPhone.REFRESH_MILLIS)
                        }
                    }
                }
            } finally {
                started.complete(Unit)
            }
        }
        scope.launch {
            session.state
                .map { listOf(it.lists, it.groceryListId, it.style, it.nowNext) }
                .distinctUntilChanged()
                .drop(1)
                .collect { tilesChanged() }
        }
        started
    }

    /** Waits until the session has started (starting it if nothing has yet). */
    suspend fun started() {
        start.await()
    }

    /** The phone's lists changed (a data item at [WatchDataLayer.LISTS_PATH]). */
    suspend fun listsChanged(entries: Map<String, Any?>) {
        started()
        PhoneListsContext.of(entries)?.let { session.receive(it) }
    }

    /** A message from the phone: its answer to a tick. */
    suspend fun messageReceived(
        path: String,
        bytes: ByteArray,
    ) {
        if (path != WatchDataLayer.WATCH_PATH) return
        val receipt = WatchMessage.decode(bytes) as? WatchMessage.Receipt ?: return
        started()
        session.receive(receipt)
    }

    /** The phone's Clearlist came within reach or went (iOS `sessionReachabilityDidChange`). */
    suspend fun phoneReachability(
        capability: String,
        reachable: Boolean,
    ) {
        if (capability != WatchDataLayer.PHONE_CAPABILITY) return
        started()
        session.reachabilityChanged(reachable)
    }
}
