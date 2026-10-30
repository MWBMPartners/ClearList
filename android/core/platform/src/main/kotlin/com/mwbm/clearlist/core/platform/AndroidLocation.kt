package com.mwbm.clearlist.core.platform

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import com.mwbm.clearlist.core.data.GeoPoint
import com.mwbm.clearlist.core.data.Geofencing
import com.mwbm.clearlist.core.data.LocationPrompt
import com.mwbm.clearlist.core.data.LocationProvider
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.model.StoreLocation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Where the app's location access stands, in iOS's terms (`CLAuthorizationStatus`, J3d's [LocationAccess]): precise
 * location in the foreground is When In Use; with background location too ("Allow all the time", Android 10+; before
 * Android 10 foreground access always included it) it's Always. Without precise location, the app can ask again until
 * Android stops showing its prompt, and only then is it Denied: never asked ([LocationPrompt]), or Android would show
 * its prompt again ([Activity.shouldShowRequestPermissionRationale]), is Not Determined. Approximate location alone
 * isn't access here: a store saved two kilometres out, or a geofence Android won't set, is no use.
 */
public object AndroidLocationAccess {
    /** Whether Android has a separate background-location permission (Android 10+). */
    public val hasBackgroundPermission: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Foreground access, asked as iOS's When In Use: precise location, with approximate as Android 12+ wants it asked too. */
    public val foregroundPermissions: Array<String> =
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** iOS's Always: Android 10+'s background permission ("Allow all the time"), asked on its own after foreground access. */
    @SuppressLint("InlinedApi")
    public const val BACKGROUND_PERMISSION: String = Manifest.permission.ACCESS_BACKGROUND_LOCATION

    public fun hasForeground(context: Context): Boolean = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)

    /** Geofences can wake the app: precise location, and background location from Android 10. */
    public fun hasBackground(context: Context): Boolean =
        hasForeground(context) && (!hasBackgroundPermission || granted(context, BACKGROUND_PERMISSION))

    /** [activity] tells a refusal Android will still ask about from one it won't; without it, an answered prompt's refusal is final. */
    public fun read(
        context: Context,
        askedBefore: Boolean,
        activity: Activity? = null,
    ): LocationAccess =
        when {
            hasBackground(context) -> LocationAccess.ALWAYS
            hasForeground(context) -> LocationAccess.WHEN_IN_USE
            !askedBefore -> LocationAccess.NOT_DETERMINED
            activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == true -> LocationAccess.NOT_DETERMINED
            else -> LocationAccess.DENIED
        }

    /**
     * The app's page in Android's settings, where location can be allowed all the time (iOS's "Open Settings",
     * `UIApplication.openSettingsURLString`, opens the app's own page in Settings).
     */
    public fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun granted(
        context: Context,
        permission: String,
    ): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * The device's position from Play services' fused location provider (iOS `CLLocationManager` with
 * `kCLLocationAccuracyHundredMeters`, whose one-shot request uses whatever gets there: here high accuracy, as a
 * balanced request never answers on a phone without network location, the emulator among them). Nothing is asked
 * without precise location access.
 */
public class FusedLocationProvider(
    private val context: Context,
    private val prompt: LocationPrompt,
) : LocationProvider {
    private val client by lazy { LocationServices.getFusedLocationProviderClient(context) }

    override fun access(): LocationAccess = AndroidLocationAccess.read(context, prompt.hasAsked)

    @SuppressLint("MissingPermission")
    override suspend fun lastFix(): GeoPoint? {
        if (!AndroidLocationAccess.hasForeground(context)) return null
        return awaitOrNull(client.lastLocation)?.toPoint()
    }

    @SuppressLint("MissingPermission")
    override suspend fun currentFix(): GeoPoint? {
        if (!AndroidLocationAccess.hasForeground(context)) return null
        val cancellation = CancellationTokenSource()
        val request =
            CurrentLocationRequest
                .Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(MAX_AGE_MILLIS)
                .setDurationMillis(TIMEOUT_MILLIS)
                .build()
        return awaitOrNull(client.getCurrentLocation(request, cancellation.token), cancellation)?.toPoint()
    }

    private fun Location.toPoint() = GeoPoint(latitude, longitude)

    private companion object {
        /** A position a few seconds old is as good as a new one (iOS `requestLocation` answers with a recent fix). */
        const val MAX_AGE_MILLIS = 10_000L

        /** iOS's one-shot request gives up within about ten seconds (`didFailWithError`). */
        const val TIMEOUT_MILLIS = 15_000L
    }
}

/**
 * Geofences around saved stores on Play services' `GeofencingClient` (iOS region monitoring), each alerting on entry
 * only and never on registering while already inside, as iOS's regions don't. Entries go to [receiver], which hands the
 * store ids ([entered]) to the app. Android keeps them through app updates but not a reboot, cleared app data or
 * location turned off; the app sets them again at launch, after a reboot and when Play services says they lapsed.
 */
public class GmsGeofencing(
    private val context: Context,
    private val receiver: Class<out BroadcastReceiver>,
) : Geofencing {
    private val client by lazy { LocationServices.getGeofencingClient(context) }

    /** Play services fills the intent in with the geofences entered, so it must be mutable (Android 12+). */
    private val pendingIntent: PendingIntent by lazy {
        val flags =
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        PendingIntent.getBroadcast(context, 0, Intent(context, receiver).setAction(ACTION), flags)
    }

    @SuppressLint("MissingPermission")
    override suspend fun monitor(stores: List<StoreLocation>) {
        awaitOrNull(client.removeGeofences(pendingIntent))
        if (stores.isEmpty() || !AndroidLocationAccess.hasBackground(context)) return
        val fences =
            stores.map { store ->
                Geofence
                    .Builder()
                    .setRequestId(store.id.toString())
                    .setCircularRegion(store.latitude, store.longitude, store.radius.toFloat())
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                    .build()
            }
        // No initial trigger: like iOS's `startMonitoring`, a store you're already in alerts only once you've left and come back.
        val request =
            GeofencingRequest
                .Builder()
                .setInitialTrigger(0)
                .addGeofences(fences)
                .build()
        try {
            awaitOrNull(client.addGeofences(request, pendingIntent))
        } catch (_: SecurityException) {
            // Access went between the check and the request.
        }
    }

    /** What a geofencing broadcast says. */
    public sealed interface Event {
        /** The stores (by id) whose geofences were entered. */
        public data class Entered(
            val storeIds: List<String>,
        ) : Event

        /** Play services dropped every geofence (location turned off): set them again. */
        public data object Lapsed : Event
    }

    public companion object {
        internal const val ACTION: String = "com.mwbm.clearlist.STORE_ARRIVAL"

        /** The broadcast [intent] read, or null for one that isn't an entry or a lapse. */
        public fun event(intent: Intent): Event? {
            if (intent.action != ACTION) return null
            val event = GeofencingEvent.fromIntent(intent) ?: return null
            if (event.hasError()) return Event.Lapsed.takeIf { event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE }
            if (event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) return null
            return Event.Entered(event.triggeringGeofences.orEmpty().map { it.requestId })
        }
    }
}

/** A Play services task's result, or null when it failed or was cancelled; cancelling the caller cancels [cancellation]. */
private suspend fun <T> awaitOrNull(
    task: Task<T>,
    cancellation: CancellationTokenSource? = null,
): T? =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancellation?.cancel() }
        task.addOnCompleteListener { done ->
            continuation.resume(if (done.isSuccessful) done.result else null)
        }
    }
