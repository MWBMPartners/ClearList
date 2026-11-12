package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [TripRepository]: trip edits stored through [SharedListStore] (holiday plan M5, docs/plans/designs/M5-trips.md §8). Ports
 * of iOS `TripTreeTests` that need a store (ClearlistTests/TripTreeTests.swift), under the same names.
 */
class TripRepositoryTest {
    private val store = InMemoryStore()
    private val rome = Place("Rome", null, 41.893, 12.483, null, "Europe/Rome")
    private val tokyo = Place("Tokyo", null, 35.6762, 139.6503, null, "Asia/Tokyo")

    private fun TestScope.repository(): TripRepository {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(null),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, FakeBackend(), store, InMemoryPreferenceStore(), backgroundScope)
        return TripRepository(store, engine, auth, zone = { ZoneId.of("Europe/London") })
    }

    private fun instant(iso: String): Instant = SupabaseTimestamp.parse(iso)!!

    /** iOS `movingAPlanCopiesEveryFieldAndDeletesTheOriginal` (TripTreeTests.swift:175-223), through the store. */
    @Test
    fun `moving a plan copies every field and deletes the original`() =
        runTest {
            val trips = repository()
            val root = tripList()
            val romeStop = stopList("Rome", root, order = 0).copy(eventPlace = "Rome", place = rome)
            val tokyoStop = stopList("Tokyo", root, order = 1).copy(eventPlace = "Tokyo", place = tokyo)
            val plan =
                ListItem(
                    name = "Museum",
                    notes = "Book ahead",
                    estimatedPrice = 12.0,
                    sortOrder = 0,
                    dayDate = "2026-06-02",
                    startAt = instant("2026-06-02T08:30:00Z"), // 10:30 in Rome
                    endAt = instant("2026-06-02T10:00:00Z"),
                    place = Place("Vatican Museums", null, 41.9065, 12.4536, null, "Europe/Rome"),
                    bookingRef = "VAT-77",
                    costMinor = 2_000,
                    currency = "EUR",
                    travelModeToNext = "walk",
                    link = "https://www.museivaticani.va",
                    assignedTo = "Sam",
                ).withCrossedOut(true, "Sam", Instant.ofEpochSecond(1_780_000_000))
            val existing = ListItem(name = "Sushi", sortOrder = 4)
            store.put(root)
            store.put(romeStop, plan)
            store.put(tokyoStop, existing)

            val moved = assertNotNull(trips.movePlan(plan, romeStop, tokyoStop, "2026-06-05"))
            assertNotEquals(plan.id, moved.id)
            assertEquals(tokyoStop.id, store.items[moved.id]?.first)
            assertEquals(5, moved.sortOrder)
            assertEquals("2026-06-05", moved.dayDate)
            // 10:30 local time kept, now in Tokyo (UTC+9), and the end moves with it.
            assertEquals(instant("2026-06-05T01:30:00Z"), moved.startAt)
            assertEquals(instant("2026-06-05T03:00:00Z"), moved.endAt)
            assertEquals("Vatican Museums", moved.place?.name)
            assertEquals("VAT-77", moved.bookingRef)
            assertEquals(2_000L, moved.costMinor)
            assertEquals("EUR", moved.currency)
            assertEquals("walk", moved.travelModeToNext)
            assertEquals("Book ahead", moved.notes)
            assertEquals(12.0, moved.estimatedPrice)
            assertEquals("https://www.museivaticani.va", moved.link)
            assertEquals("Sam", moved.assignedTo)
            assertEquals("Sam", moved.crossedOutBy)
            assertNotNull(moved.crossedOutAt)
            assertNull(store.item(plan.id))
            assertTrue(store.items.values.none { it.second.id == plan.id })

            // To Ideas: the day goes, the times stay.
            val ideas = assertNotNull(trips.movePlan(moved, tokyoStop, romeStop, null))
            assertNull(ideas.dayDate)
            assertEquals(instant("2026-06-05T01:30:00Z"), ideas.startAt)
        }

    /** A personal trip's stop is added, reordered and deleted with its subtree here (ModelsTrip.swift:245-329). */
    @Test
    fun `a personal trip's stops are added, moved and deleted here`() =
        runTest {
            val trips = repository()
            val root = tripList()
            store.put(root)
            val first = assertNotNull(trips.addStop("Florence", null, "2026-06-01", "2026-06-03", root))
            val second = assertNotNull(trips.addStop("Rome", rome, null, null, root))
            val sub = assertNotNull(trips.addStop("Trastevere", null, null, null, second))
            assertEquals(listOf(root.id, first.id, second.id, sub.id), trips.tree(root.id).map { it.id })
            assertEquals(listOf(0, 1), listOf(first, second).map { it.sortOrderInParent })
            assertTrue(trips.move(store.lists.getValue(second.id), up = true))
            assertEquals(listOf(root.id, second.id, first.id, sub.id), trips.tree(root.id).map { it.id })
            assertNull(trips.addStop("Too deep", null, null, null, sub))
            trips.deleteStop(store.lists.getValue(second.id))
            assertEquals(listOf(root.id, first.id), trips.tree(root.id).map { it.id })
            assertNull(store.lists[sub.id])
            val out = assertNotNull(trips.moveOutOfTrip(store.lists.getValue(first.id)))
            assertNull(out.parentListId)
            assertTrue(out.isEverydayList)
        }
}
