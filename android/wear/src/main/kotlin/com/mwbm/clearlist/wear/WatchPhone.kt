package com.mwbm.clearlist.wear

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.mwbm.clearlist.core.wear.PhoneLink
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchDataLayer
import com.mwbm.clearlist.core.wear.WatchMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/** The phone as the watch app reaches it: [PhoneLink], and whether the Data Layer is there at all. */
interface WatchPhone : PhoneLink {
    /** The Data Layer can be used on this watch (iOS: the session activates). */
    suspend fun isAvailable(): Boolean

    /** The lists the phone last left in the Data Layer (iOS `receivedApplicationContext`), if any. */
    suspend fun lastLists(): PhoneListsContext?
}

/**
 * The Wear OS Data Layer (Play services' Wearable): the phone's Clearlist found by its capability (it's reachable while
 * a phone with it is connected), messages sent to it, and the lists it put in a data item.
 */
class DataLayerWatchPhone(
    context: Context,
) : WatchPhone {
    private val capabilities = Wearable.getCapabilityClient(context)
    private val messages = Wearable.getMessageClient(context)
    private val data = Wearable.getDataClient(context)
    private val nodes = Wearable.getNodeClient(context)

    /** The connected phone with Clearlist, the nearest first. */
    private suspend fun phoneNode(): String? =
        guarded(null) {
            capabilities
                .getCapability(WatchDataLayer.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .await()
                .nodes
                .sortedByDescending { it.isNearby }
                .firstOrNull()
                ?.id
        }

    override suspend fun isReachable(): Boolean = phoneNode() != null

    /** Some node has the phone app's capability, reachable or not (iOS `isCompanionAppInstalled`), which decides the standalone mode (W42). */
    suspend fun isPhoneInstalled(): Boolean =
        guarded(false) {
            capabilities
                .getCapability(WatchDataLayer.PHONE_CAPABILITY, CapabilityClient.FILTER_ALL)
                .await()
                .nodes
                .isNotEmpty()
        }

    override suspend fun send(message: WatchMessage): Boolean {
        val node = phoneNode() ?: return false
        return guarded(false) {
            messages.sendMessage(node, WatchDataLayer.PHONE_PATH, WatchMessage.encode(message)).await()
            true
        }
    }

    override suspend fun isAvailable(): Boolean =
        guarded(false) {
            nodes.localNode.await()
            true
        }

    override suspend fun lastLists(): PhoneListsContext? =
        guarded(null) {
            val uri =
                Uri
                    .Builder()
                    .scheme(PutDataRequest.WEAR_URI_SCHEME)
                    .path(WatchDataLayer.LISTS_PATH)
                    .build()
            val items = data.getDataItems(uri).await()
            try {
                items.firstOrNull()?.let { PhoneListsContext.of(DataMapItem.fromDataItem(it).dataMap.entries()) }
            } finally {
                items.release()
            }
        }

    /** Play services missing, out of date or refusing: as if there were no phone. */
    private inline fun <T> guarded(
        fallback: T,
        action: () -> T,
    ): T =
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fallback
        }
}

/** A data item's entries, as [PhoneListsContext.of] reads them. */
@Suppress("DEPRECATION")
fun DataMap.entries(): Map<String, Any?> = keySet().associateWith { get<Any?>(it) }
