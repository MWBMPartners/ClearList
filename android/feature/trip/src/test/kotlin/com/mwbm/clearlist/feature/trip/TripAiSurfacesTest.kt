package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripAiCache
import com.mwbm.clearlist.core.data.TripAiLocalApply
import com.mwbm.clearlist.core.data.TripAiStore
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.TripTreeRows
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.featureslogic.NowNext
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextWidgetContent
import com.mwbm.clearlist.core.featureslogic.Ongoing
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetSnapshots
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.TripAiClient
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleState
import com.mwbm.clearlist.core.network.TripAiFixtures.exampleSuggestion
import com.mwbm.clearlist.core.network.TripAiFixtures.lower
import com.mwbm.clearlist.core.network.TripAiFixtures.meId
import com.mwbm.clearlist.core.network.TripAiFixtures.stopId
import com.mwbm.clearlist.core.network.TripAiFixtures.tripId
import com.mwbm.clearlist.core.network.TripAiFixtures.with
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiWire
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.wear.WatchPayload
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.io.path.createTempDirectory

/**
 * AI trips A4 (iOS `TripAISurfacesTests`, ClearlistTests/TripAISurfacesTests.swift, under the same names): suggestions are drafts, and a
 * draft is not a plan. With the real [TripAiStore] holding `suggested`, accepted-not-applied and `discarded` drafts of a trip, every
 * companion surface produces what it produces with none: the calendar file ([TripCalendar.ics], trip and day), Now and next
 * ([NowNextFeed.collect]), the leave reminders ([LeaveNotices.plan]), the home-screen widget's content ([NowNextWidgetContent] and the
 * list snapshots), the ongoing notification ([NowNext.ongoing]; iOS's Live Activity target is the same first plan) and the Wear payload
 * ([WatchPayload.encoded]). Once [TripAiLocalApply] has made a plan of an accepted draft, every surface shows it like any plan.
 *
 * Every surface is a pure function of the lists and plans in the store; none reads [TripAiStore], and these are the real functions the
 * Glance widget, the notifications and the Data Layer call.
 */
class TripAiSurfacesTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val day1 = "2027-03-01"
    private val day2 = "2027-03-02"
    private val account = lower(meId)
    private val exportedAt = Instant.parse("2027-02-27T10:00:00Z")
    private val now = TripTime.instant(day1, 540, paris)!!.epochSecond

    private fun at(minute: Int): Instant = TripTime.instant(day1, minute, paris)!!

    private val root =
        ClearList(
            id = tripId,
            name = "Spring tour",
            emoji = "🧭",
            accentColorHex = "#2DD4BF",
            layout = TripLayout.ITINERARY,
            eventDate = TripTime.noon(day1, paris),
            eventEndDate = TripTime.noon(day2, paris),
        )
    private val stop =
        ClearList(
            id = stopId,
            name = "Paris",
            layout = TripLayout.ITINERARY,
            parentListId = tripId,
            rootListId = tripId,
            place = Place("Paris", "France", 48.85, 2.35, null, "Europe/Paris"),
            eventDate = TripTime.noon(day1, paris),
            eventEndDate = TripTime.noon(day2, paris),
        )

    private fun plan(
        name: String,
        minute: Int,
        order: Int,
    ) = ListItem(
        name = name,
        sortOrder = order,
        dayDate = day1,
        startAt = at(minute),
        endAt = at(minute + 60),
        durationMinutes = 60,
    )

    /** A personal trip: the root and one Paris stop of two days with two timed plans of the person's own on the first. */
    private val store =
        InMemoryStore().also {
            it.put(root)
            it.put(stop, plan("Museum", 600, 0), plan("Lunch", 840, 1))
        }

    /** Everything the companion surfaces make of the trip. */
    private data class Surfaces(
        val tripCalendar: String?,
        val dayCalendar: String?,
        val nowNext: List<NowNextPlan>,
        val leaveNotices: List<LeaveNotices.Notice>,
        val widget: NowNextWidgetContent?,
        val ongoing: Ongoing,
        val widgetLists: List<WidgetListSnapshot>,
        val watchPayload: String?,
    )

    private fun surfaces(): Surfaces {
        val lists = store.lists.values.toList()
        val items =
            lists.associate { list ->
                list.id to
                    store.items.values
                        .filter { it.first == list.id }
                        .map { it.second }
            }
        val snapshot = TripCalendarShare.snapshot(root, lists, items, paris, exportedAt)
        val collected = NowNextFeed.collect(listOf(TripTreeRows(lists, items)), TravelMode.WALK, null, paris) { null }
        // A travel time on every plan so the leave reminders have something to work from.
        val plans = collected.plans.map { it.copy(travelSeconds = 600) }
        val data =
            WidgetSnapshots.of(
                lists.filter { !it.isArchived },
                lists.associate { it.key to items.getValue(it.id) },
                emptyMap(),
                account,
                "",
            )
        return Surfaces(
            tripCalendar = TripCalendar.ics(snapshot, TripCalendar.Scope.Trip),
            dayCalendar = TripCalendar.ics(snapshot, TripCalendar.Scope.Day(stopId, day1)),
            nowNext = plans,
            leaveNotices = LeaveNotices.plan(plans, now, emptyMap()),
            widget = NowNextWidgetContent.of(plans, collected.trips, now, Locale.UK, true),
            ongoing = NowNext.ongoing(plans, now),
            widgetLists = data.lists,
            watchPayload = WatchPayload.encoded(data.lists.map(WatchCompanion.Companion::watchSnapshot))?.toString(Charsets.UTF_8),
        )
    }

    private fun draft(
        name: String,
        minute: Int?,
        day: String? = day1,
        status: String = "suggested",
        item: UUID? = null,
    ): JsonObject =
        exampleSuggestion(id = UUID.randomUUID(), status = status, acceptedItem = item, name = name, timed = minute != null)
            .with(
                "dayDate" to day,
                *(
                    if (minute != null) {
                        arrayOf(
                            "startAt" to TripTime.instant(day ?: day1, minute, paris)!!.toString(),
                            "endAt" to TripTime.instant(day ?: day1, minute + 60, paris)!!.toString(),
                        )
                    } else {
                        emptyArray()
                    }
                ),
            )

    private fun state(
        drafts: List<JsonObject>,
        mode: String = "local",
    ): TripAiState = TripAiWire.state(exampleState(mode = mode, suggestions = drafts, run = null).toString())

    private fun TestScope.applier(): TripAiLocalApply {
        val auth = auth()
        val engine = SharedListSyncEngine(auth, FakeBackend(), store, InMemoryPreferenceStore(), backgroundScope)
        return TripAiLocalApply(TripRepository(store, engine, auth), store, auth, InMemoryPreferenceStore())
    }

    private fun TestScope.auth(): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> throw IOException("offline") },
            InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, account)),
            backgroundScope,
        )

    /** The real store holding [state] as the trip's cached state (the way a poll or the cache leaves it). */
    private suspend fun TestScope.holding(state: TripAiState): TripAiStore {
        val auth = auth()
        val directory = File(createTempDirectory("trip-ai-surfaces").toFile(), "trip-ai")
        TripAiCache(directory).write(account, tripId, 1_800_000_000, state)
        val held =
            TripAiStore(
                auth,
                TripAiClient(SupabaseRest(SupabaseConfig("https://example.invalid", "anon"), auth, InMemoryInviteTokenStore())),
                backgroundScope,
                TripAiCache(directory),
                InMemoryPreferenceStore(),
                now = { exportedAt },
                sleep = { false },
            )
        held.refresh(tripId)
        return held
    }

    /** Drafts of every kind: on the surfaces' own day between the person's plans, on another day, untimed, accepted and discarded. */
    @Test
    fun `drafts stay out of companion surfaces`() =
        runTest {
            val before = surfaces()
            assertTrue("calendars", before.tripCalendar != null && before.dayCalendar != null)
            assertEquals("plans", 2, before.nowNext.size)
            assertEquals("leave notices", 2, before.leaveNotices.size)
            assertTrue("lists", before.widgetLists.isNotEmpty())
            assertNotNull("widget", before.widget)
            assertNotNull("ongoing", before.ongoing.show)
            assertNotNull("watch", before.watchPayload)

            val drafts =
                listOf(
                    draft("AI Walk in Hyde Park", 720),
                    draft("AI Tea at Fortnum", 960),
                    draft("AI Sky Garden", 660, day = day2),
                    draft("AI Greenwich Idea", null, day = null),
                    // Accepted on the server, the plan not made on this device yet.
                    draft("AI Accepted Concert", 1_080, status = "accepted", item = UUID.randomUUID()),
                    draft("AI Accepted Idea", null, day = null, status = "accepted", item = UUID.randomUUID()),
                    draft("AI Discarded", 700, status = "discarded"),
                )
            val held = holding(state(drafts))
            assertEquals("The store holds them all", drafts.size, held.state(tripId)?.suggestions?.size)

            val after = surfaces()
            assertEquals(before, after)
            assertEquals(before.tripCalendar, after.tripCalendar)
            assertEquals(before.dayCalendar, after.dayCalendar)
            assertEquals(before.nowNext, after.nowNext)
            assertEquals(before.leaveNotices, after.leaveNotices)
            assertEquals(before.widget, after.widget)
            assertEquals(before.ongoing, after.ongoing)
            assertEquals(before.widgetLists, after.widgetLists)
            assertEquals(before.watchPayload, after.watchPayload)
            val everything =
                listOfNotNull(after.tripCalendar, after.dayCalendar, after.watchPayload) + after.nowNext.map { it.name } +
                    after.widgetLists.flatMap { list -> list.items.map { it.name } } + listOfNotNull(after.widget?.planName)
            for (text in everything) assertFalse(text, text.contains("AI "))
            assertEquals("Holding a state never makes a plan", 2, planCount())

            // A draft of a trip that is not a local one is still not a plan: only a local trip's accepted drafts are ever inserted.
            val ledger = mutableSetOf<String>()
            assertTrue(applier().apply(state(drafts, mode = "shared"), ledger).isEmpty())
            assertEquals(before, surfaces())

            // Applying a local state inserts the accepted ones only, never a suggested or discarded one.
            val added = applier().apply(state(drafts), ledger)
            assertEquals(setOf("AI Accepted Concert", "AI Accepted Idea"), added.map { it.name }.toSet())
        }

    @Test
    fun `accepted plan joins the surfaces like any plan`() =
        runTest {
            val before = surfaces()
            val itemId = UUID.randomUUID()
            val accepted = draft("AI Walk in Hyde Park", 660, status = "accepted", item = itemId)
            val suggested = draft("AI Never Accepted", 780)
            val added = applier().apply(state(listOf(accepted, suggested)), mutableSetOf())
            assertEquals(listOf(itemId), added.map { it.id })

            val after = surfaces()
            val id = lower(itemId)
            assertNotEquals(before, after)
            assertTrue(after.tripCalendar!!.contains("SUMMARY:AI Walk in Hyde Park"))
            assertTrue(after.dayCalendar!!.contains("SUMMARY:AI Walk in Hyde Park"))
            assertFalse(after.tripCalendar.contains("AI Never Accepted"))
            val walk = after.nowNext.first { it.id == id }
            assertEquals("AI Walk in Hyde Park", walk.name)
            assertEquals(at(660).epochSecond, walk.start)
            assertEquals("Europe/Paris", walk.zoneId)
            assertEquals(lower(stopId), walk.stopId)
            assertEquals(lower(tripId), walk.tripId)
            assertEquals(3, after.nowNext.size)
            assertTrue(after.leaveNotices.any { it.plan.id == id })
            // The plan between the two: Museum is still the next one, and the new plan is what comes after it.
            assertEquals("Museum", after.widget?.planName)
            assertEquals("AI Walk in Hyde Park", after.widget?.then?.planName)
            assertEquals("Museum", after.ongoing.show?.name)
            assertEquals(before.ongoing, after.ongoing)
            val stopList = after.widgetLists.first { it.id == stopId.toString() }
            assertTrue(stopList.items.any { it.name == "AI Walk in Hyde Park" })
            assertFalse(after.widgetLists.flatMap { list -> list.items.map { it.name } }.contains("AI Never Accepted"))
            assertNotNull(after.watchPayload)
            assertNotEquals(before.watchPayload, after.watchPayload)
        }

    private fun planCount(): Int = store.items.values.count { it.first == stopId }
}
