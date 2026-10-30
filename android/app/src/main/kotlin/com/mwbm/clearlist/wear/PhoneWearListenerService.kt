package com.mwbm.clearlist.wear

import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.wear.WatchDataLayer
import com.mwbm.clearlist.core.wear.WatchMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a watch sends the phone, as the phone's side of iOS's `WCSessionDelegate` receives it: a tick or a sync request
 * from the watch [node] ([WatchCompanion.receive], on the main thread, where the sync engine lives), and a watch with
 * Clearlist connecting, which gets the lists at once. Waits at most [LIMIT_MS] for the lists of a just-started app.
 */
@Singleton
class PhoneWatchMessages
    @Inject
    constructor(
        private val companion: WatchCompanion,
    ) {
        suspend fun messageReceived(
            node: String,
            path: String,
            bytes: ByteArray,
        ) {
            if (path != WatchDataLayer.PHONE_PATH) return
            val message = WatchMessage.decode(bytes) ?: return
            withTimeoutOrNull(LIMIT_MS) { withContext(Dispatchers.Main.immediate) { companion.receive(node, message) } }
        }

        suspend fun capabilityChanged(
            name: String,
            watches: Int,
        ) {
            if (name != WatchDataLayer.WATCH_CAPABILITY || watches == 0) return
            withTimeoutOrNull(LIMIT_MS) { companion.watchConnected() }
        }

        private companion object {
            const val LIMIT_MS = 15_000L
        }
    }

/**
 * Play services' listener for the watch's messages and its Clearlist's capability. It may start the app's process; it
 * finishes each message before returning, as the service may be stopped once a callback returns.
 */
@AndroidEntryPoint
class PhoneWearListenerService : WearableListenerService() {
    @Inject lateinit var messages: PhoneWatchMessages

    override fun onMessageReceived(event: MessageEvent) {
        val node = event.sourceNodeId
        val path = event.path
        val data = event.data
        runBlocking { messages.messageReceived(node, path, data) }
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        val name = info.name
        val watches = info.nodes.size
        runBlocking { messages.capabilityChanged(name, watches) }
    }
}
