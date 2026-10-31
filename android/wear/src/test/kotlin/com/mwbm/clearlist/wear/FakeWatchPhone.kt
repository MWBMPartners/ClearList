package com.mwbm.clearlist.wear

import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchMessage
import java.util.concurrent.CopyOnWriteArrayList

/** The phone as a test plays it: reachable or not, what the watch sent it, the lists it last left. */
class FakeWatchPhone(
    var available: Boolean = true,
    var reachable: Boolean = true,
    var last: PhoneListsContext? = WatchGallery.context(),
) : WatchPhone {
    val sent: MutableList<WatchMessage> = CopyOnWriteArrayList()

    override suspend fun isAvailable() = available

    override suspend fun lastLists() = last

    override suspend fun isReachable() = reachable

    override suspend fun send(message: WatchMessage): Boolean {
        if (!reachable) return false
        sent += message
        return true
    }

    fun toggles() = sent.filterIsInstance<WatchMessage.Toggle>()
}
