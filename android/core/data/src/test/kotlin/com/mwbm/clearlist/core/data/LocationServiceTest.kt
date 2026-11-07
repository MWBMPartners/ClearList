package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.StoreLocation
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Saved stores and arrival alerts (iOS `LocationService`, ServicesLocationService.swift) over fakes of Android's parts. */
class LocationServiceTest {
    private var now: Instant = Instant.parse("2026-10-30T12:00:00Z")
    private val groceries =
        ClearList(id = UUID.fromString("00000000-0000-0000-0000-0000000000a1"), name = "Groceries", listType = ListType.GROCERY)
    private val sharedCopy =
        ClearList(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000a2"),
            name = "Party",
            listType = ListType.GROCERY,
            isSharedRemotely = true,
            sharedAccountScope = "someone-else",
            shareRole = ShareRole.EDITOR,
        )
    private val lists = listOf(groceries, sharedCopy)
    private val stores = InMemoryStoreLocationStore()
    private val provider = FakeLocationProvider()
    private val geofencing = FakeGeofencing(provider)
    private val notices = RecordingStoreArrivalNotices()
    private val service =
        LocationService(
            stores,
            provider,
            geofencing,
            notices,
            listCopies = { id -> lists.filter { it.id == id } },
            accountScope = { "me" },
            clock = { now },
        )

    private fun store(
        name: String,
        visited: Instant? = null,
        linked: UUID? = null,
        latitude: Double = 51.5014,
        longitude: Double = -0.1419,
    ) = StoreLocation(
        id = UUID.nameUUIDFromBytes(name.toByteArray()),
        name = name,
        latitude = latitude,
        longitude = longitude,
        linkedListId = linked,
        createdAt = Instant.parse("2026-10-01T12:00:00Z"),
        lastVisitedAt = visited,
    )

    @Test
    fun `saving or deleting a store sets the geofences again, the most recently visited first`() =
        runTest {
            provider.access = LocationAccess.ALWAYS
            stores.add(store("Tesco Extra", visited = now.minusSeconds(3_600)))
            stores.add(store("Corner Shop", latitude = 200.0))
            val saved = service.saveStore("Aldi", GeoPoint(51.5155, -0.0922), linkedListId = groceries.id)

            assertEquals("Aldi", saved.name)
            assertEquals(groceries.id, saved.linkedListId)
            assertEquals(now, saved.createdAt)
            assertEquals(100.0, saved.radius)
            // The impossible coordinate is never handed to Play services; never-visited stores come last.
            assertEquals(listOf("Tesco Extra", "Aldi"), geofencing.monitored.map { it.name })

            service.deleteStores(listOf(saved.id, UUID.randomUUID()))
            assertEquals(listOf("Tesco Extra"), geofencing.monitored.map { it.name })
            assertEquals(2, geofencing.registrations.size)
        }

    @Test
    fun `without background access the geofences are cleared and none set`() =
        runTest {
            provider.access = LocationAccess.WHEN_IN_USE
            stores.add(store("Tesco Extra"))
            service.register()
            assertEquals(listOf(emptyList()), geofencing.registrations)
        }

    @Test
    fun `entering a store records the visit and alerts, naming the linked list this account sees`() =
        runTest {
            val tesco = store("Tesco Extra", linked = groceries.id)
            stores.add(tesco)

            // iOS's region identifier is the upper-case uuidString; Android's own is lower case: both are read.
            service.entered(listOf(tesco.id.toString().uppercase()))

            assertEquals(now, stores.store(tesco.id)?.lastVisitedAt)
            val alert = notices.posted.single()
            assertEquals("You're at Tesco Extra", alert.title)
            assertEquals("Start shopping for Groceries?", alert.body)
            assertEquals(groceries.id, alert.listId)
            assertEquals("storeArrival-Tesco Extra", alert.id)
        }

    @Test
    fun `a store linked to a list this account doesn't see, or none, asks about no list`() =
        runTest {
            val party = store("Party Shop", linked = sharedCopy.id)
            val plain = store("Corner Shop")
            stores.add(party)
            stores.add(plain)

            service.entered(listOf(party.id.toString(), plain.id.toString()))

            assertEquals(listOf("Time to start shopping?", "Time to start shopping?"), notices.posted.map { it.body })
            // The tap still names the linked list, as iOS's userInfo does; opening it finds nothing this account sees.
            assertEquals(listOf(sharedCopy.id, null), notices.posted.map { it.listId })
        }

    @Test
    fun `a second entry within two hours records the visit without alerting again`() =
        runTest {
            val tesco = store("Tesco Extra")
            stores.add(tesco)
            service.entered(listOf(tesco.id.toString()))
            now = now.plusSeconds(2 * 3_600 - 1)
            service.entered(listOf(tesco.id.toString()))
            assertEquals(1, notices.posted.size)
            assertEquals(now, stores.store(tesco.id)?.lastVisitedAt)

            now = now.plusSeconds(2 * 3_600)
            service.entered(listOf(tesco.id.toString()))
            assertEquals(2, notices.posted.size)
        }

    @Test
    fun `entries for stores no longer saved, or ids that aren't stores, are ignored`() =
        runTest {
            service.entered(listOf(UUID.randomUUID().toString(), "not-a-store"))
            assertTrue(notices.posted.isEmpty())
        }

    @Test
    fun `finishing a shop offers to save the store only with access, a position and no saved store nearby`() =
        runTest {
            val here = GeoPoint(51.5014, -0.1419)
            provider.current = here
            assertFalse(service.offersToSaveStore(), "no access")

            provider.access = LocationAccess.WHEN_IN_USE
            assertFalse(service.offersToSaveStore(), "no position yet")

            service.refreshCurrentLocation()
            assertEquals(1, provider.fixesAsked)
            assertTrue(service.offersToSaveStore())

            // A saved store 150 m away is near enough (iOS's 200 m).
            stores.add(store("Tesco Extra", latitude = 51.5014 + 150.0 / 111_200.0))
            assertFalse(service.offersToSaveStore())
        }

    @Test
    fun `the device's last position stands in when the shop took none`() =
        runTest {
            provider.access = LocationAccess.ALWAYS
            provider.last = GeoPoint(51.5079, -0.1281)
            assertEquals(GeoPoint(51.5079, -0.1281), service.currentLocation())
            assertTrue(service.offersToSaveStore())
        }

    @Test
    fun `save store here saves a fresh position linked to the list, or nothing without one`() =
        runTest {
            provider.access = LocationAccess.ALWAYS
            assertNull(service.saveStoreHere("Tesco Extra", groceries.id))
            assertTrue(stores.all().isEmpty())

            provider.current = GeoPoint(51.5, -0.12)
            val saved = service.saveStoreHere("Tesco Extra", groceries.id)
            assertEquals(listOf(saved), stores.all())
            assertEquals(51.5, saved?.latitude)
            assertEquals(groceries.id, saved?.linkedListId)
        }

    @Test
    fun `no position is asked for without access`() =
        runTest {
            provider.current = GeoPoint(51.5, -0.12)
            provider.access = LocationAccess.DENIED
            service.refreshCurrentLocation()
            assertNull(service.requestCurrentLocation())
            assertEquals(0, provider.fixesAsked)
        }

    @Test
    fun `linking changes only a store still saved`() =
        runTest {
            val tesco = store("Tesco Extra")
            stores.add(tesco)
            service.link(tesco.id, groceries.id)
            service.link(UUID.randomUUID(), groceries.id)
            assertEquals(groceries.id, stores.store(tesco.id)?.linkedListId)
            assertEquals(1, stores.all().size)
            service.link(tesco.id, null)
            assertNull(stores.store(tesco.id)?.linkedListId)
        }
}
