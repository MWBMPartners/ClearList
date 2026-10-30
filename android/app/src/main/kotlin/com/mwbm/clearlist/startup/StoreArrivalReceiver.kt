package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.platform.GmsGeofencing
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * A saved store's geofence entered (iOS `locationManager(_:didEnterRegion:)`, which relaunches the app in the
 * background): the visit is recorded and "You're at {store}" posted ([LocationService.entered]). Also sets the
 * geofences again when Android drops them, which iOS's system never does: after a reboot, an update, or Play services
 * reporting them lapsed (location turned off).
 */
@AndroidEntryPoint
class StoreArrivalReceiver : BroadcastReceiver() {
    @Inject lateinit var location: LocationService

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val work: suspend () -> Unit =
            when (intent.action) {
                in REREGISTER -> location::register
                else ->
                    when (val event = GmsGeofencing.event(intent)) {
                        is GmsGeofencing.Event.Entered -> ({ location.entered(event.storeIds) })
                        GmsGeofencing.Event.Lapsed -> location::register
                        null -> return
                    }
            }
        val pending = goAsync()
        scope.launch {
            try {
                work()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** Android forgets geofences across a reboot; an update keeps them, but setting them again is harmless. */
        val REREGISTER: Set<String> = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
