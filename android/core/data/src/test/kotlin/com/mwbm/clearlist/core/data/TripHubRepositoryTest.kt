package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingPlan
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.HomeFacts
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.TripHub
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.TripHubPacking
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.featureslogic.cancelBy
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [TripHubRepository]: what was accepted is stored, and nothing else. Ports of iOS `TripHubWriterTests`. */
class TripHubRepositoryTest {
    private val store = InMemoryStore()
    private val zone = ZoneId.of("Europe/Rome")
    private val rome = Place("Rome", null, 41.893, 12.483, null, "Europe/Rome")
    private val now = at("2027-04-29")
    private var photos: Set<UUID> = emptySet()

    private fun at(
        day: String,
        minute: Int = 720,
    ): Instant = TripTime.instant(day, minute, zone)!!

    private fun TestScope.repository(): TripHubRepository {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(null),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, FakeBackend(), store, InMemoryPreferenceStore(), backgroundScope)
        return TripHubRepository(store, { flowOf(photos) }, engine, auth, { now }, { zone })
    }

    private fun trip(): ClearList =
        tripList().copy(
            backupAccountScope = ClearList.UNASSIGNED_SCOPE,
            eventPlace = rome.name,
            place = rome,
            eventDate = at("2027-05-01"),
            eventEndDate = at("2027-05-06"),
        )

    private fun list(id: UUID): ClearList = assertNotNull(store.lists[id])

    private fun item(id: UUID): ListItem = assertNotNull(store.item(id))

    private fun itemsOf(listId: UUID): List<ListItem> =
        store.items.values
            .filter { it.first == listId }
            .map { it.second }

    @Test
    fun `the packing list is the one inside the trip`() =
        runTest {
            val hub = repository()
            val root = trip()
            store.put(root)
            assertNull(assertNotNull(hub.facts(root.id)).packing)
            val list = assertNotNull(hub.addPackingList(root.id))
            store.put(
                list,
                ListItem(name = "Socks"),
                ListItem(name = "Tent", isChecked = true),
                ListItem(name = "Skis", crossedOutAt = now),
            )
            val facts = assertNotNull(hub.facts(root.id))
            assertEquals(TripHubPacking(1, 2), facts.packing)
            // Home says so, and the hub doesn't take a sock for a plan.
            val items = facts.lists.associate { it.id to itemsOf(it.id) }
            assertEquals(1, HomeFacts.trips(facts.lists, items, ClearList.GUEST_SCOPE, now, zone).single().unpacked)
            assertTrue(facts.input(now).plans.isEmpty())
            assertEquals(1, TripHub.make(facts.input(now)).packingLeft)
            // A trip that is itself a packing list can't tell one from a stop.
            store.put(root.copy(listType = ListType.PACKING))
            assertNull(hub.addPackingList(root.id))
            assertNull(assertNotNull(hub.facts(root.id)).packing)
        }

    @Test
    fun `an accepted change writes only what still reads as it did`() =
        runTest {
            val hub = repository()
            val root = trip()
            val flight =
                ListItem(
                    name = "Flight BA2490",
                    dayDate = "2027-05-01",
                    startAt = at("2027-05-01", 600),
                    endAt = at("2027-05-01", 720),
                    place = rome,
                    bookingRef = "ABC123",
                )
            val other = ListItem(name = "Lunch", dayDate = "2027-05-02", startAt = at("2027-05-02", 780), sortOrder = 1)
            store.put(root, flight, other)
            val said =
                BookingFacts(
                    type = "flight",
                    reference = "ABC123",
                    number = "BA2490",
                    startDate = "2027-05-01",
                    startTime = "10:00",
                    startZone = "Europe/Rome",
                    endDate = "2027-05-01",
                    endTime = "12:00",
                    endZone = "Europe/Rome",
                    place = "Rome",
                )
            val new =
                said.copy(
                    startDate = "2027-05-02",
                    endDate = "2027-05-02",
                    place = "Rome Ciampino",
                    cancelBy = "2027-04-20 18:00 Europe/Rome",
                )
            val facts = assertNotNull(hub.facts(root.id))
            val input = TripBookings.input(flight, facts, new, 20, BookingSaid(said, 10), zoneAssumed = true)
            val changes = BookingPlan.compare(input).result.changes
            assertEquals(setOf("start", "end", "place", "cancelBy"), changes.map { it.field }.toSet())
            // The person renames the place between the preview and the tap.
            store.put(root, flight.copy(place = rome.copy(name = "Terminal 3")))
            val ciampino = Place("Ciampino", null, 41.8, 12.6, null, "Europe/Rome")
            val edit = assertNotNull(hub.acceptBooking(root.id, flight.id, changes, input, ciampino, remembers = true))
            assertEquals(listOf("place"), edit.kept)
            assertEquals(setOf("start", "end", "cancelBy"), edit.applied.toSet())
            val stored = item(flight.id)
            assertEquals("2027-05-02", stored.dayDate)
            assertEquals(at("2027-05-02", 600), stored.startAt)
            assertEquals(at("2027-05-02", 720), stored.endAt)
            assertEquals("Terminal 3", stored.place?.name)
            assertEquals(true, stored.cancelBy?.zoneAssumed)
            assertEquals(new, stored.bookingSaid?.facts)
            assertEquals(other.startAt, item(other.id).startAt)
            // The same message again asks for nothing it already did.
            val again = BookingPlan.compare(TripBookings.input(stored, assertNotNull(hub.facts(root.id)), new, 20)).result.changes
            assertTrue(again.none { it.field in setOf("start", "end", "cancelBy") })
        }

    @Test
    fun `a new place needs its position`() =
        runTest {
            val hub = repository()
            val root = trip()
            val dinner = ListItem(name = "Dinner", dayDate = "2027-05-02", place = rome, bookingRef = "TABLE77")
            store.put(root, dinner)
            val said = BookingFacts(type = "restaurant", reference = "TABLE77", startDate = "2027-05-02", place = "Rome")
            val input =
                TripBookings.input(dinner, assertNotNull(hub.facts(root.id)), said.copy(place = "Da Enzo"), null, BookingSaid(said))
            val changes = BookingPlan.compare(input).result.changes
            assertEquals(listOf("place"), hub.acceptBooking(root.id, dinner.id, changes, input, remembers = false)?.kept)
            assertEquals(rome, item(dinner.id).place)
            val enzo = Place("Trattoria Da Enzo", null, 41.888, 12.477, null, "Europe/Rome")
            assertEquals(listOf("place"), hub.acceptBooking(root.id, dinner.id, changes, input, enzo, remembers = false)?.applied)
            assertEquals(enzo.copy(name = "Da Enzo"), item(dinner.id).place)
            assertNull(item(dinner.id).bookingSaidJson)
        }

    @Test
    fun `a stay's end is its check-out plan`() =
        runTest {
            val hub = repository()
            val root = trip()
            store.put(root)
            val plans = mutableListOf<ListItem>()
            for (draft in TripStay.drafts("Hotel Roma", rome, "2027-05-01", "2027-05-03", zone, "x")) {
                plans += assertNotNull(importedPlan(draft, plans, now))
            }
            store.put(root, plans[0].copy(bookingRef = "HOTEL9"), plans[1])
            val (checkIn, checkOut) = plans.map { it.id }
            val facts = assertNotNull(hub.facts(root.id))
            assertEquals(checkIn, TripBookings.checkIn(item(checkOut), facts).id)
            val said =
                BookingFacts(
                    type = "hotel",
                    reference = "HOTEL9",
                    startDate = "2027-05-01",
                    startTime = "15:00",
                    startZone = "Europe/Rome",
                    endDate = "2027-05-03",
                    endTime = "11:00",
                    endZone = "Europe/Rome",
                )
            val input = TripBookings.input(item(checkIn), facts, said.copy(endDate = "2027-05-04"), 2, BookingSaid(said, 1))
            val changes = BookingPlan.compare(input).result.changes
            assertEquals(listOf("end"), changes.map { it.field })
            hub.acceptBooking(root.id, checkIn, changes, input, remembers = false)
            assertEquals("2027-05-04" to at("2027-05-04", 660), item(checkOut).run { dayDate to startAt })
            assertEquals("2027-05-01" to null, item(checkIn).run { dayDate to endAt })
            // Cancelled: both are crossed out and stay on the trip.
            assertTrue(hub.cancelBooking(root.id, checkIn))
            assertTrue(itemsOf(root.id).size == 2 && itemsOf(root.id).all { it.isCrossedOut && it.crossedOutBy == null })
        }

    @Test
    fun `a copy is one new personal trip however often it is tapped`() =
        runTest {
            val hub = repository()
            val root =
                trip().copy(travellers = 4, projectBudgetMinor = 100_000, projectBudgetCurrency = "EUR", stayDraftJson = "draft")
            val flight =
                ListItem(
                    name = "Flight ABC123",
                    dayDate = "2027-05-01",
                    startAt = at("2027-05-01", 600),
                    bookingRef = "ABC123",
                    costMinor = 9_900,
                    currency = "EUR",
                    assignedTo = "Sam",
                    isChecked = true,
                    cancelByText = "2027-04-20 Europe/Rome",
                    bookingSaidJson = "{}",
                )
            val packing = stopList("Packing", root).copy(listType = ListType.PACKING)
            store.put(root, flight)
            store.put(packing, ListItem(name = "Socks", isChecked = true))
            photos = setOf(flight.id)
            val token = UUID.randomUUID()
            val parts = listOf("plans", "places", "lists", "notes", "budget")
            val preview = assertNotNull(hub.copyPreview(root.id, "2028-05-01", parts, token))
            assertEquals(listOf("Flight ABC123"), preview.namesWithReferences.map { it.name })
            assertTrue(preview.result.leftOut.any { it.what == "attachments" && it.count == 1 })
            val made = assertNotNull(hub.copy(preview.result, root.id))
            assertEquals(4, store.lists.size)
            assertFalse(made.isSharedRemotely)
            assertNotEquals(root.id, made.id)
            assertEquals(root.accentColorHex, made.accentColorHex)
            assertEquals("2028-05-01", TripTree.days(made, store.lists.values.toList(), zone).first())
            assertEquals(TripHubMoney(100_000, "EUR"), made.tripBudget)
            assertEquals(null to null, made.travellers to made.stayDraftJson)
            val copied = itemsOf(made.id).single()
            assertEquals("2028-05-01" to at("2028-05-01", 600), copied.dayDate to copied.startAt)
            assertFalse(copied.isChecked)
            val left = with(copied) { listOf(bookingRef, costMinor, assignedTo, cancelByText, bookingSaidJson) }
            assertEquals(List(left.size) { null }, left)
            assertEquals(TripHubPacking(1, 1), hub.facts(made.id)?.packing)
            // Tapped again, and after a relaunch with the same code: the same trip, with what was done to it since.
            store.put(made.copy(name = "Italy again"))
            val again = assertNotNull(hub.copyPreview(root.id, "2028-05-01", listOf("plans"), token))
            assertEquals("Italy again", hub.copy(again.result, root.id)?.name)
            assertEquals(4 to 4, store.lists.size to store.items.size)
            // A refused preview writes nothing.
            assertNull(hub.copy(assertNotNull(hub.copyPreview(root.id, "soon", parts, UUID.randomUUID())).result, root.id))
            assertEquals(4, store.lists.size)
        }

    @Test
    fun `an accepted draft becomes a stay's two plans, once`() =
        runTest {
            val hub = repository()
            val root = trip()
            val museum = ListItem(name = "Museum", place = rome)
            val walk = ListItem(name = "Walk", place = rome, dayDate = "2027-05-02")
            store.put(root, museum, walk)
            val draft =
                StayDraft(
                    id = "0a1b2c3d-0000-4000-8000-00000000000f",
                    activities = listOf(museum, walk).map { StayDraft.Activity(it.id.toString()) },
                    bases = listOf(StayDraft.Base("b1", "Hotel Roma", 41.9, 12.5)),
                    stays = listOf(StayDraft.Stay("b1", "2027-05-01", 3)),
                )
            assertTrue(hub.saveStayDraft(root.id, draft))
            assertEquals(StayDraft.Reading.Draft(draft), StayDraft.read(list(root.id).stayDraftJson))
            // Nothing is on the trip until it is accepted.
            assertEquals(2, itemsOf(root.id).size)
            val days = mapOf(museum.id.toString() to "2027-05-03", walk.id.toString() to "2027-05-04")
            val accepted = assertNotNull(hub.acceptStay(root.id, days))
            assertEquals("ok" to listOf(walk.id.toString()), accepted.status to accepted.leftAlone)
            assertEquals("2027-05-03" to "2027-05-02", item(museum.id).dayDate to item(walk.id).dayDate)
            val stay = itemsOf(root.id).filter { it.name.endsWith("Hotel Roma") }.sortedBy { it.dayDate }
            assertEquals(
                listOf("Check in: Hotel Roma" to "2027-05-01", "Check out: Hotel Roma" to "2027-05-04"),
                stay.map { it.name to it.dayDate },
            )
            assertTrue(stay.all { it.costMinor == null && it.bookingRef == null && it.place?.latitude == 41.9 })
            assertEquals("", list(root.id).stayDraftJson)
            assertNull(hub.acceptStay(root.id))
            // The other phone had the same draft: nothing is made twice.
            store.put(list(root.id).copy(stayDraftJson = draft.text))
            hub.acceptStay(root.id)
            assertEquals(4, itemsOf(root.id).size)
        }

    @Test
    fun `a newer app's draft is not written over`() =
        runTest {
            val hub = repository()
            val newer = """{"v":2,"id":"x"}"""
            val root = trip().copy(stayDraftJson = newer)
            store.put(root)
            assertFalse(hub.saveStayDraft(root.id, StayDraft("a")))
            assertFalse(hub.saveStayDraft(root.id, null))
            assertNull(hub.acceptStay(root.id))
            assertEquals(root, list(root.id))
        }

    @Test
    fun `travellers and the budget are set, bounded and taken away, never on a view-only copy`() =
        runTest {
            val hub = repository()
            val root = trip()
            store.put(root)
            assertTrue(hub.setTravellers(root.id, 200))
            assertTrue(hub.setBudget(root.id, TripHubMoney(90_000, "EUR")))
            assertFalse(hub.setBudget(root.id, TripHubMoney(-1, "EUR")))
            assertEquals(99 to TripHubMoney(90_000, "EUR"), list(root.id).run { travellers to tripBudget })
            assertTrue(hub.setTravellers(root.id, null) && hub.setBudget(root.id, null))
            // Marked, so the next backup clears them on the server.
            assertEquals(0 to 0L, list(root.id).run { travellers to projectBudgetMinor })
            val viewed = trip().copy(isSharedRemotely = true, sharedAccountScope = ClearList.GUEST_SCOPE, shareRole = ShareRole.VIEWER)
            store.put(viewed)
            assertFalse(hub.setTravellers(viewed.id, 2))
            assertEquals(viewed, list(viewed.id))
            assertFalse(hub.setTravellers(UUID.randomUUID(), 2))
        }
}
