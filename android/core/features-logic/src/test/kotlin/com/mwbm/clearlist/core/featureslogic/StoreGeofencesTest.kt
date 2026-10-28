package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.LocationAccess.ALWAYS
import com.mwbm.clearlist.core.featureslogic.LocationAccess.DENIED
import com.mwbm.clearlist.core.featureslogic.LocationAccess.NOT_DETERMINED
import com.mwbm.clearlist.core.featureslogic.LocationAccess.WHEN_IN_USE
import com.mwbm.clearlist.core.model.StoreLocation
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Store geofences, location access and arrival alerts (iOS `LocationService`, `StoreLocationsView`). */
class StoreGeofencesTest {
    private val now: Instant = Instant.parse("2026-10-27T12:00:00Z")

    private fun store(
        name: String,
        latitude: Double = 51.5,
        longitude: Double = -0.12,
        radius: Double = 100.0,
        visited: Instant? = null,
        created: Instant = now,
        linked: UUID? = null,
    ) = StoreLocation(
        id = UUID.nameUUIDFromBytes(name.toByteArray()),
        name = name,
        latitude = latitude,
        longitude = longitude,
        radius = radius,
        linkedListId = linked,
        createdAt = created,
        lastVisitedAt = visited,
    )

    @Test
    fun `access decides the banner, the prompt and when only Settings can help`() {
        assertEquals(StoreAccessBanner.LOCATION_REQUIRED, LocationPermissions.banner(NOT_DETERMINED))
        assertEquals(StoreAccessBanner.LOCATION_REQUIRED, LocationPermissions.banner(DENIED))
        assertEquals(StoreAccessBanner.ARRIVAL_ALERTS_OFF, LocationPermissions.banner(WHEN_IN_USE))
        assertEquals(StoreAccessBanner.NONE, LocationPermissions.banner(ALWAYS))

        // Never asked: ask for foreground access; after that, background is its own prompt.
        assertEquals(LocationRequest.ASK_WHEN_IN_USE, LocationPermissions.enableArrivalAlerts(NOT_DETERMINED))
        assertEquals(LocationRequest.ASK_ALWAYS, LocationPermissions.enableArrivalAlerts(WHEN_IN_USE))
        assertNull(LocationPermissions.problem(NOT_DETERMINED, requestedAlways = false))
        assertNull(LocationPermissions.problem(WHEN_IN_USE, requestedAlways = false))
        // The background prompt is offered once; then only Settings.
        assertEquals(LocationProblem.NEEDS_ALWAYS, LocationPermissions.problem(WHEN_IN_USE, requestedAlways = true))
        assertEquals(LocationProblem.DENIED, LocationPermissions.problem(DENIED, requestedAlways = false))
        assertNull(LocationPermissions.problem(ALWAYS, requestedAlways = true))

        assertTrue(LocationPermissions.arrivalAlertsNeedSettings(DENIED, requestedAlways = false))
        assertFalse(LocationPermissions.arrivalAlertsNeedSettings(NOT_DETERMINED, requestedAlways = true))
        assertFalse(LocationPermissions.arrivalAlertsNeedSettings(ALWAYS, requestedAlways = true))
        assertTrue(LocationPermissions.isAuthorized(WHEN_IN_USE))
        assertFalse(LocationPermissions.canSendArrivalAlerts(WHEN_IN_USE))
    }

    @Test
    fun `access changes register fences, ask for background next, and answer waiting fixes`() {
        assertEquals(AccessChangeAction.REGISTER_GEOFENCES, LocationPermissions.afterChange(WHEN_IN_USE, ALWAYS))
        assertEquals(AccessChangeAction.ASK_ALWAYS, LocationPermissions.afterChange(NOT_DETERMINED, WHEN_IN_USE))
        // Downgraded from Always: don't nag again.
        assertNull(LocationPermissions.afterChange(ALWAYS, WHEN_IN_USE))
        assertNull(LocationPermissions.afterChange(NOT_DETERMINED, DENIED))

        assertEquals(FixStep.WAIT_FOR_ACCESS, LocationPermissions.fixStep(NOT_DETERMINED))
        assertEquals(FixStep.REQUEST, LocationPermissions.fixStep(WHEN_IN_USE))
        assertEquals(FixStep.REQUEST, LocationPermissions.fixStep(ALWAYS))
        assertEquals(FixStep.FAIL, LocationPermissions.fixStep(DENIED))
    }

    @Test
    fun `the most recently visited valid stores are monitored, at most twenty`() {
        val stores =
            listOf(
                store("Never", created = now.minusSeconds(60)),
                store("Old", visited = now.minus(Duration.ofDays(9))),
                store("New", visited = now.minus(Duration.ofDays(1))),
                store("Never, newer"),
                store("Off the map", latitude = 91.0, visited = now),
                store("West of the map", longitude = -180.5, visited = now),
                store("No radius", radius = 0.0, visited = now),
                store("Endless radius", radius = Double.POSITIVE_INFINITY, visited = now),
                store("NaN", latitude = Double.NaN, visited = now),
            )
        assertEquals(listOf("New", "Old", "Never, newer", "Never"), StoreGeofences.monitored(stores).map { it.name })
        assertEquals(listOf("New", "Old"), StoreGeofences.monitored(stores, limit = 2).map { it.name })
        val many = (1..25).map { store("S$it", visited = now.minusSeconds(it.toLong())) }
        assertEquals((1..20).map { "S$it" }, StoreGeofences.monitored(many).map { it.name })
        // The edges of the map are valid.
        assertTrue(StoreGeofences.isValidCoordinate(-90.0, 180.0))
        assertTrue(StoreGeofences.isValidCoordinate(90.0, -180.0))
    }

    @Test
    fun `distances follow the WGS84 ellipsoid like Android's Location`() {
        // Reference values from GeographicLib on the same ellipsoid; Vincenty agrees to well under a millimetre.
        val cases =
            listOf(
                doubleArrayOf(0.0, 0.0, 0.0, 1.0, 111_319.4908),
                doubleArrayOf(0.0, 0.0, 1.0, 0.0, 110_574.3886),
                doubleArrayOf(0.0, 0.0, 90.0, 0.0, 10_001_965.7293),
                // Big Ben to the Eiffel Tower.
                doubleArrayOf(51.5007, -0.1246, 48.8584, 2.2945, 340_894.8161),
                doubleArrayOf(10.0, 20.0, -30.0, 140.0, 13_449_485.3109),
            )
        for ((lat1, lon1, lat2, lon2, metres) in cases.map { it.toList() }) {
            assertEquals(metres, StoreGeofences.distanceMetres(lat1, lon1, lat2, lon2), 1e-3, "$lat1,$lon1 → $lat2,$lon2")
            assertEquals(metres, StoreGeofences.distanceMetres(lat2, lon2, lat1, lon1), 1e-3, "$lat2,$lon2 → $lat1,$lon1")
        }
        assertEquals(0.0, StoreGeofences.distanceMetres(51.5, -0.12, 51.5, -0.12))
    }

    @Test
    fun `a saved store within 200 m stops the save-store offer`() {
        val near = store("Near", latitude = 51.5, longitude = -0.12)
        // 0.001° of latitude is about 111 m here.
        val nearer = store("Nearer", latitude = 51.501, longitude = -0.12)
        val far = store("Far", latitude = 51.51, longitude = -0.12)
        assertEquals("Nearer", StoreGeofences.nearbyStore(listOf(near, far, nearer), 51.5013, -0.12)?.name)
        assertEquals("Near", StoreGeofences.nearbyStore(listOf(near, far), 51.5017, -0.12)?.name)
        assertNull(StoreGeofences.nearbyStore(listOf(near, far), 51.5019, -0.12))
        assertNull(StoreGeofences.nearbyStore(emptyList(), 51.5, -0.12))
        // The limit itself counts as nearby.
        assertEquals("Near", StoreGeofences.nearbyStore(listOf(near), 51.5, -0.12, withinMetres = 0.0)?.name)
        assertEquals("Far", StoreGeofences.nearbyStore(listOf(near, far), 51.507, -0.12, withinMetres = 1_000.0)?.name)
    }

    @Test
    fun `arriving alerts once per two hours and names a visible linked list`() {
        val listId = UUID.randomUUID()
        val tesco = store("Tesco", linked = listId)
        val first = StoreArrival.entered(tesco, now, "Groceries")
        assertEquals(now, first.store.lastVisitedAt)
        assertEquals(
            StoreArrivalNotification("storeArrival-Tesco", "You're at Tesco", "Start shopping for Groceries?", listId),
            first.notification,
        )

        // GPS jitter at the edge: recorded, not alerted.
        val again = StoreArrival.entered(first.store, now.plus(Duration.ofMinutes(119)), "Groceries")
        assertNull(again.notification)
        assertEquals(now.plus(Duration.ofMinutes(119)), again.store.lastVisitedAt)
        val later = StoreArrival.entered(first.store, now.plus(Duration.ofHours(2)), null)
        assertEquals("Time to start shopping?", later.notification?.body)
        assertEquals(listId, later.notification?.listId)

        assertNull(StoreArrival.entered(store("Aldi"), now, null).notification?.listId)
    }
}
