package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.TripAiFixtures.draftId
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleState
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleSuggestion
import com.mwbm.clearlist.core.network.TripAiFixtures.lower
import com.mwbm.clearlist.core.network.TripAiFixtures.stopId
import com.mwbm.clearlist.core.network.TripAiFixtures.tripId
import com.mwbm.clearlist.core.network.TripAiFixtures.with
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiWire
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A local trip's accepted AI suggestions becoming plans (AI trips A1; iOS `TripAITests` local cases, ClearlistTests/TripAITests.swift,
 * under the same names): [TripAiLocalApply] over [InMemoryStore] and [TripRepository].
 */
class TripAiLocalApplyTest {
    private val store = InMemoryStore()
    private val prefs = InMemoryPreferenceStore()
    private val paris = ZoneId.of("Europe/Paris")

    private fun at(text: String): Instant = TripAiStamp.parse(text)!!

    private fun TestScope.auth(signedIn: Boolean): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
            InMemorySessionStore(if (signedIn) SupabaseSession("token", "refresh", 4_102_444_800, "acct") else null),
            backgroundScope,
        )

    private fun TestScope.applier(signedIn: Boolean = true): TripAiLocalApply {
        val auth = auth(signedIn)
        val engine = SharedListSyncEngine(auth, FakeBackend(), store, prefs, backgroundScope)
        return TripAiLocalApply(TripRepository(store, engine, auth), store, auth, prefs)
    }

    private class Trip(
        val root: ClearList,
        val stop: ClearList,
        val morning: ListItem,
        val noon: ListItem,
    )

    /** A local trip "Paris" with a stop and two plans of the person's own. */
    private fun localTrip(): Trip {
        val root = ClearList(id = tripId, name = "Paris", layout = TripLayout.ITINERARY)
        val stop =
            ClearList(
                id = stopId,
                name = "Paris stop",
                layout = TripLayout.ITINERARY,
                parentListId = tripId,
                rootListId = tripId,
                place = Place("Paris", null, 48.85, 2.35, null, "Europe/Paris"),
                eventDate = TripTime.noon("2027-03-01", paris),
                eventEndDate = TripTime.noon("2027-03-03", paris),
            )

        fun plan(
            name: String,
            hour: Int,
            order: Int,
        ) = ListItem(
            name = name,
            sortOrder = order,
            dayDate = "2027-03-01",
            startAt = at("2027-03-01T%02d:00:00Z".format(hour)),
            endAt = at("2027-03-01T%02d:00:00Z".format(hour + 1)),
        )
        val morning = plan("Breakfast", 7, 0)
        val noon = plan("Lunch", 11, 1)
        store.put(root)
        store.put(stop, morning, noon)
        return Trip(root, stop, morning, noon)
    }

    private fun stopItems(): List<ListItem> =
        store.items.values
            .filter { it.first == stopId }
            .map { it.second }

    private fun state(
        drafts: List<JsonObject>,
        mode: String = "local",
    ): TripAiState = TripAiWire.state(exampleState(mode = mode, suggestions = drafts).toString())

    private fun accepted(drafts: List<Triple<UUID, UUID?, String>>): TripAiState =
        state(
            drafts.map { (id, item, status) ->
                exampleSuggestion(id = id, status = status, acceptedItem = item, name = "Draft ${id.toString().take(4)}")
                    .with("startAt" to "2027-03-01T13:00:00Z", "endAt" to "2027-03-01T14:30:00Z")
            },
        )

    @Test
    fun `local accept inserts each plan once`() =
        runTest {
            val apply = applier()
            localTrip()
            val itemId = UUID.randomUUID()
            val state = accepted(listOf(Triple(draftId, itemId, "accepted")))
            val ledger = mutableSetOf<String>()
            val added = apply.apply(state, ledger)
            assertTrue(added.size == 1 && added[0].id == itemId, "the plan keeps the id the server returned")
            val plan = added[0]
            assertTrue(plan.name.startsWith("Draft") && plan.dayDate == "2027-03-01")
            assertTrue(plan.startAt == at("2027-03-01T13:00:00Z") && plan.endAt == at("2027-03-01T14:30:00Z"))
            assertEquals("Musée d'Orsay", plan.place?.name)
            assertEquals("Europe/Paris", plan.place?.timeZoneId)
            assertEquals("walk", plan.travelModeToNext)
            assertTrue(plan.notes == null && plan.addedBy == null && store.items[itemId]?.first == stopId && stopItems().size == 3)
            assertEquals(setOf(lower(itemId)), ledger)
            // The same reply again, or a later poll that still lists the draft, adds nothing.
            assertTrue(apply.apply(state, ledger).isEmpty())
            assertEquals(3, stopItems().size)
            // A fresh run of the app with the ledger gone still finds the plan on the stop.
            val empty = mutableSetOf<String>()
            assertTrue(apply.apply(state, empty).isEmpty())
            assertTrue(empty == setOf(lower(itemId)) && stopItems().size == 3)
        }

    @Test
    fun `a deleted accepted plan is never added back`() =
        runTest {
            val apply = applier()
            localTrip()
            val itemId = UUID.randomUUID()
            val state = accepted(listOf(Triple(draftId, itemId, "accepted")))
            val first = apply.applyAndRecord(state)
            assertEquals(1, first.size)
            assertEquals(setOf(lower(itemId)), TripAiLedger.load(prefs, "acct", tripId))
            // The person deletes the plan; the next poll still lists the accepted draft (the server keeps it 90 days).
            store.items.remove(itemId)
            assertTrue(apply.applyAndRecord(state).isEmpty())
            assertTrue(stopItems().none { it.id == itemId })
            // Signed out, nothing is recorded or applied.
            assertTrue(applier(signedIn = false).applyAndRecord(state).isEmpty())
            assertNull(prefs.getString(TripAiLedger.key("guest", tripId)))
        }

    @Test
    fun `local accept keeps other plans where they are`() =
        runTest {
            val apply = applier()
            val trip = localTrip()
            // A draft that lands between the two plans: nothing is re-flowed.
            val draft =
                exampleSuggestion(id = draftId, status = "accepted", acceptedItem = UUID.randomUUID())
                    .with("startAt" to "2027-03-01T07:30:00Z", "endAt" to "2027-03-01T11:30:00Z")
            val state = state(listOf(draft))

            data class Where(
                val id: UUID,
                val day: String?,
                val start: Instant?,
                val end: Instant?,
                val duration: Int?,
            )

            fun places() =
                listOf(trip.morning, trip.noon)
                    .map {
                        store.items.getValue(it.id).second
                    }.map { Where(it.id, it.dayDate, it.startAt, it.endAt, it.durationMinutes) }
            val before = places()
            val added = apply.apply(state, mutableSetOf())
            assertEquals(1, added.size)
            assertEquals(before, places())
            assertTrue(stopItems().size == 3 && store.item(trip.morning.id)?.startAt == at("2027-03-01T07:00:00Z"))
            assertEquals(at("2027-03-01T11:00:00Z"), store.item(trip.noon.id)?.startAt)
        }

    @Test
    fun `unaccepted drafts never become plans`() =
        runTest {
            val apply = applier()
            localTrip()
            val a = UUID.randomUUID()
            val b = UUID.randomUUID()
            val c = UUID.randomUUID()
            val d = UUID.randomUUID()
            // Suggested, discarded and superseded drafts, a status from the future, and an accepted draft with no plan id yet.
            val local =
                accepted(
                    listOf(
                        Triple(a, null, "suggested"),
                        Triple(b, UUID.randomUUID(), "discarded"),
                        Triple(c, UUID.randomUUID(), "superseded"),
                        Triple(d, UUID.randomUUID(), "archived"),
                        Triple(UUID.randomUUID(), null, "accepted"),
                    ),
                )
            val ledger = mutableSetOf<String>()
            assertTrue(apply.apply(local, ledger).isEmpty())
            assertTrue(stopItems().size == 2 && ledger.isEmpty())
            // A shared trip's accepted drafts are real plans already: the apps insert nothing.
            val sharedState =
                state(listOf(exampleSuggestion(id = draftId, status = "accepted", acceptedItem = UUID.randomUUID())), mode = "shared")
            assertTrue(apply.apply(sharedState, ledger).isEmpty())
            // A draft on a stop that's gone can't be placed, and isn't recorded either.
            val orphan =
                exampleSuggestion(id = draftId, status = "accepted", acceptedItem = UUID.randomUUID()).with(
                    "listId" to lower(UUID.randomUUID()),
                )
            assertTrue(apply.apply(state(listOf(orphan)), ledger).isEmpty())
            assertTrue(ledger.isEmpty() && stopItems().size == 2)
        }
}
