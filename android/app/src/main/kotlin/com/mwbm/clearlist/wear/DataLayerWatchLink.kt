package com.mwbm.clearlist.wear

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.mwbm.clearlist.core.data.WatchLink
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchDataLayer
import com.mwbm.clearlist.core.wear.WatchMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * The Wear OS Data Layer from the phone (iOS `WCSession` in `WatchConnectivityService`): watches with Clearlist found
 * by their capability, the lists put in one urgent data item that every watch gets (iOS's application context: the
 * latest only, kept while a watch is away), and answers sent to the watch that asked. A phone without Play services'
 * Wearable API, or with no watch, reaches none.
 */
class DataLayerWatchLink(
    context: Context,
) : WatchLink {
    // Made at first use, not while the application starts (the link is made for the watch companion in onCreate).
    private val capabilities by lazy { Wearable.getCapabilityClient(context) }
    private val data by lazy { Wearable.getDataClient(context) }
    private val messages by lazy { Wearable.getMessageClient(context) }

    override suspend fun canReachWatchApp(): Boolean =
        guarded(false) {
            capabilities
                .getCapability(WatchDataLayer.WATCH_CAPABILITY, CapabilityClient.FILTER_ALL)
                .await()
                .nodes
                .isNotEmpty()
        }

    override suspend fun putLists(context: PhoneListsContext) {
        guarded(Unit) {
            val request = PutDataMapRequest.create(WatchDataLayer.LISTS_PATH)
            val map = request.dataMap
            context.lists?.let { map.putByteArray(PhoneListsContext.LISTS, it) }
            map.putString(PhoneListsContext.ACCOUNT_SCOPE, context.accountScope)
            map.putString(PhoneListsContext.GROCERY_LIST_ID, context.groceryListId)
            map.putDouble(PhoneListsContext.TIMESTAMP, context.timestamp)
            // Version 2 (W39): the style the watch's look and icon follow, and the next plans.
            if (context.version >= 2) map.putInt(PhoneListsContext.VERSION, context.version)
            context.style?.let { map.putString(PhoneListsContext.STYLE, it) }
            context.nowNext?.let { map.putByteArray(PhoneListsContext.NOW_NEXT, it) }
            context.cooking?.let { map.putByteArray(PhoneListsContext.COOKING, it) }
            data.putDataItem(request.asPutDataRequest().setUrgent()).await()
        }
    }

    override suspend fun send(
        node: String,
        message: WatchMessage,
    ): Boolean =
        guarded(false) {
            messages.sendMessage(node, WatchDataLayer.WATCH_PATH, WatchMessage.encode(message)).await()
            true
        }

    private inline fun <T> guarded(
        fallback: T,
        action: () -> T,
    ): T =
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Play services missing, out of date or refusing: as if there were no watch.
            fallback
        }
}
