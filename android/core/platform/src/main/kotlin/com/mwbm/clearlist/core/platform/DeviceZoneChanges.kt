package com.mwbm.clearlist.core.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * When the phone's time zone changes (iOS `NSSystemTimeZoneDidChange`, `FollowsDeviceZone`, UtilitiesTripZone.swift): a flight
 * lands in another zone and the trip screens read `DeviceZone` again without a restart. Each change is one `Unit`; nothing is
 * sent for the zone the phone is already in, so a collector reads the zone itself.
 */
public fun interface DeviceZoneChanges {
    public fun changes(): Flow<Unit>

    public companion object {
        /** `ACTION_TIMEZONE_CHANGED`, a receiver registered while the flow is collected. */
        public fun changes(context: Context): Flow<Unit> =
            callbackFlow {
                val receiver =
                    object : BroadcastReceiver() {
                        override fun onReceive(
                            context: Context,
                            intent: Intent,
                        ) {
                            trySend(Unit)
                        }
                    }
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    IntentFilter(Intent.ACTION_TIMEZONE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                awaitClose { context.unregisterReceiver(receiver) }
            }

        /** The system's changes, for the app's graph. */
        public fun of(context: Context): DeviceZoneChanges = DeviceZoneChanges { changes(context) }
    }
}
