package com.mwbm.clearlist.wear

import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.mwbm.clearlist.core.wear.WatchDataLayer
import kotlinx.coroutines.runBlocking

/**
 * What the phone sends while the app may not be running (iOS's WCSession delegate callbacks): its lists, its answers
 * to ticks, and its Clearlist coming within reach, when every queued tick goes again. Play services calls these on a
 * worker thread and may stop the service once they return, so each finishes its work first.
 */
class WatchListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        // Read before the buffer is released.
        val lists =
            events
                .filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WatchDataLayer.LISTS_PATH }
                .map { DataMapItem.fromDataItem(it.dataItem).dataMap.entries() }
        runBlocking { lists.forEach { watchGraph.listsChanged(it) } }
    }

    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path
        val data = event.data
        runBlocking { watchGraph.messageReceived(path, data) }
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        val reachable = info.nodes.isNotEmpty()
        runBlocking { watchGraph.phoneReachability(info.name, reachable) }
    }
}
