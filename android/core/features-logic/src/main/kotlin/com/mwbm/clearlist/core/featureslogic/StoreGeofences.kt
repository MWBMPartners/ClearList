package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.StoreLocation
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Location access as the store screens see it (iOS `CLAuthorizationStatus`).
 * Android: [WHEN_IN_USE] is foreground location, [ALWAYS] adds background
 * location ("Allow all the time"), [DENIED] is a refusal the app can't ask again.
 */
public enum class LocationAccess { NOT_DETERMINED, WHEN_IN_USE, ALWAYS, DENIED }

/** A permission prompt to show. */
public enum class LocationRequest { ASK_WHEN_IN_USE, ASK_ALWAYS }

/** What to do after location access changes. */
public enum class AccessChangeAction { REGISTER_GEOFENCES, ASK_ALWAYS }

/** What a request for the current position does now. */
public enum class FixStep { WAIT_FOR_ACCESS, REQUEST, FAIL }

/** Why the store screen shows its "Open Settings" alert (iOS `StoreLocationsView.LocationProblem`). */
public enum class LocationProblem(
    public val message: String,
) {
    DENIED("Location access is off for Clearlist. Turn it on in Settings to save stores and get arrival alerts."),
    NEEDS_ALWAYS("Arrival alerts need location access set to \u201CAllow all the time\u201D. You can change this in Settings."),
    NO_FIX("Couldn't find your current location. Check your signal and try again."),
}

/** The store screen's banner (iOS `StoreLocationsView`'s authorization section). */
public enum class StoreAccessBanner { NONE, LOCATION_REQUIRED, ARRIVAL_ALERTS_OFF }

/** Location permission rules (iOS `LocationService`'s authorization half). */
public object LocationPermissions {
    public fun isAuthorized(access: LocationAccess): Boolean = access == LocationAccess.WHEN_IN_USE || access == LocationAccess.ALWAYS

    /** Geofences only wake the app with background access. */
    public fun canSendArrivalAlerts(access: LocationAccess): Boolean = access == LocationAccess.ALWAYS

    /** Arrival alerts can now only be turned on in Settings: refused, or the "all the time" prompt was already offered. */
    public fun arrivalAlertsNeedSettings(
        access: LocationAccess,
        requestedAlways: Boolean,
    ): Boolean = access == LocationAccess.DENIED || (access == LocationAccess.WHEN_IN_USE && requestedAlways)

    public fun banner(access: LocationAccess): StoreAccessBanner =
        when {
            !isAuthorized(access) -> StoreAccessBanner.LOCATION_REQUIRED
            !canSendArrivalAlerts(access) -> StoreAccessBanner.ARRIVAL_ALERTS_OFF
            else -> StoreAccessBanner.NONE
        }

    /**
     * The banner button: the alert sending the user to Settings when the app
     * can't ask any more ("Enable Location" when refused, "Turn On Arrival
     * Alerts" once the background prompt was offered), else null and the app
     * asks with [enableArrivalAlerts].
     */
    public fun problem(
        access: LocationAccess,
        requestedAlways: Boolean,
    ): LocationProblem? =
        when (banner(access)) {
            StoreAccessBanner.LOCATION_REQUIRED -> LocationProblem.DENIED.takeIf { access == LocationAccess.DENIED }
            StoreAccessBanner.ARRIVAL_ALERTS_OFF ->
                LocationProblem.NEEDS_ALWAYS.takeIf {
                    arrivalAlertsNeedSettings(
                        access,
                        requestedAlways,
                    )
                }
            StoreAccessBanner.NONE -> null
        }

    /** Foreground access first; background access is always its own, second prompt. */
    public fun enableArrivalAlerts(access: LocationAccess): LocationRequest =
        if (access == LocationAccess.NOT_DETERMINED) LocationRequest.ASK_WHEN_IN_USE else LocationRequest.ASK_ALWAYS

    /** After access changes: background access registers the geofences; a first foreground grant asks for background next. */
    public fun afterChange(
        previous: LocationAccess,
        current: LocationAccess,
    ): AccessChangeAction? =
        when {
            current == LocationAccess.ALWAYS -> AccessChangeAction.REGISTER_GEOFENCES
            current == LocationAccess.WHEN_IN_USE && previous == LocationAccess.NOT_DETERMINED -> AccessChangeAction.ASK_ALWAYS
            else -> null
        }

    /**
     * A one-shot position fix: waits while access is undecided, then requests
     * it, or fails at once when refused, so a caller ("Save Store Location?")
     * never hangs. Run again for waiting callers whenever access changes.
     */
    public fun fixStep(access: LocationAccess): FixStep =
        when {
            access == LocationAccess.NOT_DETERMINED -> FixStep.WAIT_FOR_ACCESS
            isAuthorized(access) -> FixStep.REQUEST
            else -> FixStep.FAIL
        }
}

/** Which stores get a geofence, and finding a saved store near you (iOS `LocationService`). */
public object StoreGeofences {
    /** iOS's region-monitoring cap; Android allows 100, kept at 20 for parity. */
    public const val LIMIT: Int = 20

    /** Within this many metres of a saved store, shopping doesn't offer to save the place again. */
    public const val NEARBY_METRES: Double = 200.0

    /**
     * The stores to monitor: most recently visited first (never-visited last,
     * then newest saved), skipping a synced or imported store with an
     * impossible coordinate or radius, up to [limit].
     */
    public fun monitored(
        stores: List<StoreLocation>,
        limit: Int = LIMIT,
    ): List<StoreLocation> =
        stores
            .sortedWith(ORDER)
            .filter { isValidCoordinate(it.latitude, it.longitude) && it.radius.isFinite() && it.radius > 0 }
            .take(limit)

    /**
     * iOS's order for saved stores (`SortDescriptor(\StoreLocation.lastVisitedAt, order: .reverse)`, which SQLite
     * sorts with never-visited stores last): the most recently visited first, then the newest saved, then by id, so
     * stores iOS leaves in no order always come out the same way.
     */
    public val ORDER: Comparator<StoreLocation> =
        compareByDescending<StoreLocation, Instant?>(nullsFirst()) { it.lastVisitedAt }
            .thenByDescending { it.createdAt }
            .thenBy { it.id }

    /** iOS `CLLocationCoordinate2DIsValid`. */
    public fun isValidCoordinate(
        latitude: Double,
        longitude: Double,
    ): Boolean = latitude in -90.0..90.0 && longitude in -180.0..180.0

    /** The nearest saved store within [withinMetres] of a position, if any. */
    public fun nearbyStore(
        stores: List<StoreLocation>,
        latitude: Double,
        longitude: Double,
        withinMetres: Double = NEARBY_METRES,
    ): StoreLocation? =
        stores
            .map { it to distanceMetres(latitude, longitude, it.latitude, it.longitude) }
            .filter { it.second <= withinMetres }
            .minByOrNull { it.second }
            ?.first

    /**
     * Distance on the WGS84 ellipsoid by Vincenty's inverse formula, as
     * Android's `Location.distanceBetween` computes it (20 iterations at most).
     */
    public fun distanceMetres(
        latitude1: Double,
        longitude1: Double,
        latitude2: Double,
        longitude2: Double,
    ): Double {
        val a = 6378137.0
        val b = 6356752.3142
        val f = (a - b) / a
        val aSqMinusBSqOverBSq = (a * a - b * b) / (b * b)
        val lat1 = Math.toRadians(latitude1)
        val lat2 = Math.toRadians(latitude2)
        val bigL = Math.toRadians(longitude2) - Math.toRadians(longitude1)
        val u1 = atan((1.0 - f) * tan(lat1))
        val u2 = atan((1.0 - f) * tan(lat2))
        val cosU1 = cos(u1)
        val cosU2 = cos(u2)
        val sinU1 = sin(u1)
        val sinU2 = sin(u2)
        val cosU1cosU2 = cosU1 * cosU2
        val sinU1sinU2 = sinU1 * sinU2

        var bigA = 0.0
        var sigma = 0.0
        var deltaSigma = 0.0
        var lambda = bigL
        repeat(20) {
            val lambdaOrig = lambda
            val cosLambda = cos(lambda)
            val sinLambda = sin(lambda)
            val t1 = cosU2 * sinLambda
            val t2 = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda
            val sinSigma = sqrt(t1 * t1 + t2 * t2)
            val cosSigma = sinU1sinU2 + cosU1cosU2 * cosLambda
            sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = if (sinSigma == 0.0) 0.0 else cosU1cosU2 * sinLambda / sinSigma
            val cosSqAlpha = 1.0 - sinAlpha * sinAlpha
            val cos2SM = if (cosSqAlpha == 0.0) 0.0 else cosSigma - 2.0 * sinU1sinU2 / cosSqAlpha
            val uSquared = cosSqAlpha * aSqMinusBSqOverBSq
            bigA = 1 + (uSquared / 16384.0) * (4096.0 + uSquared * (-768 + uSquared * (320.0 - 175.0 * uSquared)))
            val bigB = (uSquared / 1024.0) * (256.0 + uSquared * (-128.0 + uSquared * (74.0 - 47.0 * uSquared)))
            val bigC = (f / 16.0) * cosSqAlpha * (4.0 + f * (4.0 - 3.0 * cosSqAlpha))
            val cos2SMSq = cos2SM * cos2SM
            deltaSigma = bigB * sinSigma *
                (
                    cos2SM +
                        (bigB / 4.0) *
                        (
                            cosSigma * (-1.0 + 2.0 * cos2SMSq) -
                                (bigB / 6.0) * cos2SM * (-3.0 + 4.0 * sinSigma * sinSigma) * (-3.0 + 4.0 * cos2SMSq)
                        )
                )
            lambda =
                bigL + (1.0 - bigC) * f * sinAlpha * (sigma + bigC * sinSigma * (cos2SM + bigC * cosSigma * (-1.0 + 2.0 * cos2SM * cos2SM)))
            if (abs((lambda - lambdaOrig) / lambda) < 1.0e-12) return b * bigA * (sigma - deltaSigma)
        }
        return b * bigA * (sigma - deltaSigma)
    }
}

/** The arrival notification (iOS `sendStoreArrivalNotification`). */
public data class StoreArrivalNotification(
    /** Replaces an earlier alert for the same store. */
    val id: String,
    val title: String,
    val body: String,
    /** Opens this list when tapped. */
    val listId: UUID?,
)

/** Entering a store's geofence (iOS `LocationService.handleRegionEntry`). */
public object StoreArrival {
    /** GPS jitter at the fence edge can re-trigger entry within minutes. */
    public val QUIET_PERIOD: Duration = Duration.ofHours(2)

    public data class Outcome(
        /** The store with this visit recorded; save it at once (the app may have been woken in the background). */
        val store: StoreLocation,
        /** Null when the store alerted within [QUIET_PERIOD]. */
        val notification: StoreArrivalNotification?,
    )

    /** [linkedListName] is the linked list's name when it is visible to the current account, else null. */
    public fun entered(
        store: StoreLocation,
        now: Instant,
        linkedListName: String?,
    ): Outcome {
        val recentlyAlerted = store.lastVisitedAt?.let { Duration.between(it, now) < QUIET_PERIOD } ?: false
        val visited = store.copy(lastVisitedAt = now)
        if (recentlyAlerted) return Outcome(visited, null)
        val notification =
            StoreArrivalNotification(
                id = "storeArrival-${store.name}",
                title = "You're at ${store.name}",
                body = linkedListName?.let { "Start shopping for $it?" } ?: "Time to start shopping?",
                listId = store.linkedListId,
            )
        return Outcome(visited, notification)
    }
}
