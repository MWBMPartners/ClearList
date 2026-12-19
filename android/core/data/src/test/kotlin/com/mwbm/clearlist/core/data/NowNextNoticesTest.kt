package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextText
import com.mwbm.clearlist.core.featureslogic.NowNextTrip
import com.mwbm.clearlist.core.featureslogic.Ongoing
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Now and next's notices (holiday plan M9a §2.4, §2.6, §5.1): the ongoing notification and its alarms, the leave reminders' alarms with
 * their two ledgers, and the leg asking, over fake surfaces. The leave-reminder tests are named after iOS's `LeaveReminderSchedulerTests`
 * and `NowNextLegTests` (NowNextServiceTests.swift).
 */
class NowNextNoticesTest {
    private val london = ZoneId.of("Europe/London")
    private val uk = Locale.UK
    private val tripId = "11111111-2222-3333-4444-555555555555"
    private val stopId = "66666666-7777-8888-9999-aaaaaaaaaaaa"
    private val day1 = "2026-06-02"
    private val base = 1_780_000_000L

    private class FakeSurface : NowNextSurface {
        val posts = mutableListOf<NowNextPost>()
        var cancels = 0
        val armed = linkedMapOf<String, Instant>()
        val calls = mutableListOf<String>()

        override fun post(post: NowNextPost) {
            posts += post
            calls += "post ${post.planId}"
        }

        override fun cancel() {
            cancels++
            calls += "cancel"
        }

        override fun arm(
            name: String,
            at: Instant,
        ) {
            armed[name] = at
        }

        override fun disarm(name: String) {
            armed.remove(name)
            calls += "disarm $name"
        }
    }

    private class FakeAlarms : LeaveAlarms {
        val armed = linkedMapOf<String, LeaveAlarm>()
        val added = mutableListOf<LeaveAlarm>()
        val removed = mutableListOf<String>()

        override fun arm(alarm: LeaveAlarm) {
            added += alarm
            armed[alarm.id] = alarm
        }

        override fun cancel(id: String) {
            removed += id
            armed.remove(id)
        }
    }

    private val testScope = TestScope()
    private val surface = FakeSurface()
    private val alarms = FakeAlarms()
    private val prefs = InMemoryPreferenceStore()
    private val feed = MutableStateFlow(NowNextData())
    private val enabled = MutableStateFlow(true)
    private var canPostOngoing = true
    private var canPostLeave = true
    private var foreground = true
    private var now = base
    private val asked = mutableListOf<JsonObject>()
    private val trips = mapOf(tripId to NowNextTrip("Spring tour", "🧭", "#2DD4BF"))

    private val travel =
        TravelEtaStore(
            scope = testScope.backgroundScope,
            fetch = { body ->
                asked += body
                val count = body.getValue("to").jsonArray.size
                HttpResponse(200, """{"etas":[${(0 until count).joinToString(",") { """{"seconds":840,"meters":1100}""" }}]}""")
            },
            isSignedIn = { true },
            gate = null,
            cache = TravelCache(null),
            quota = TravelQuota(null),
            clock = { Instant.ofEpochSecond(now) },
            monotonicMs = { now * 1000 },
            sleep = { now += it / 1000 },
            io = Dispatchers.Unconfined,
        )

    private fun notices(store: InMemoryPreferenceStore = prefs) =
        NowNextNotices(
            feed = feed,
            surface = surface,
            leaveAlarms = alarms,
            prefs = store,
            leaveReminders = enabled,
            canPostOngoing = { canPostOngoing },
            canPostLeave = { canPostLeave },
            isForeground = { foreground },
            travel = travel,
            clock = { Instant.ofEpochSecond(now) },
            locale = { uk },
            use24Hour = { true },
        )

    private fun plan(
        id: String,
        start: Long,
        travel: Long? = 900,
        name: String = "Plan $id",
        zone: String = "Europe/London",
        reminds: Boolean = true,
        coordinates: Boolean = false,
    ) = NowNextPlan(
        id = id,
        tripId = tripId,
        stopId = stopId,
        day = day1,
        name = name,
        start = start,
        zoneId = zone,
        remindsHere = reminds,
        travelSeconds = travel,
        travelMode = if (travel == null) null else TravelMode.WALK,
        hasCoordinates = coordinates,
    )

    private fun show(vararg plans: NowNextPlan) {
        feed.value = NowNextData(plans.toList(), trips)
    }

    private fun at(
        day: String,
        minute: Int,
    ): Long = TripTime.instant(day, minute, london)!!.epochSecond

    private fun instant(seconds: Long): Instant = Instant.ofEpochSecond(seconds)

    // The ongoing notification (§2.4)

    @Test
    fun `the ongoing notification opens an hour before leaving`() =
        testScope.runTest {
            // Starts in 2 h with 15 min of travel: leave by +1 h 45, so it opens at +45 min.
            show(plan("p1", base + 7_200))
            notices().refresh()
            assertTrue(surface.posts.isEmpty(), "Not yet")
            assertEquals(mapOf(Ongoing.OPEN to instant(base + 2_700)), surface.armed)
            now = base + 2_700
            notices().refresh()
            val post = surface.posts.single()
            assertEquals("p1", post.planId)
            assertEquals(tripId, post.rootId)
            assertEquals(stopId, post.stopId)
            assertEquals(day1, post.day)
            assertEquals("Next: Plan p1 ${NowNextText.time(base + 7_200, london, uk, true)}", post.title)
            assertNull(post.directionsLink, "A plan with no place has nothing to direct to")
            assertEquals("Leave by ${NowNextText.time(base + 6_300, london, uk, true)} · 15 min walking", post.text)
            assertEquals(instant(base + 6_300), post.countdownTo, "Counting down to leave-by")
            assertEquals("#2DD4BF", post.accentColorHex)
            assertEquals(setOf(Ongoing.LEAVE, Ongoing.START), surface.armed.keys, "The open alarm has done its work")
            assertEquals("p1", prefs.getString(NowNextNotices.POSTED_KEY))
        }

    @Test
    fun `a plan with a place carries its directions link, in lowercase ids`() =
        testScope.runTest {
            show(plan("p1", base + 3_000, coordinates = true))
            notices().refresh()
            assertEquals("clearlist://directions?trip=$tripId&plan=p1", surface.posts.single().directionsLink)
        }

    @Test
    fun `it posts again at leave by and hands over at the start`() =
        testScope.runTest {
            val first = plan("p1", base + 7_200)
            val second = plan("p2", base + 12_600, travel = null, name = "Dinner")
            show(first, second)
            val sut = notices()
            now = base + 3_600
            sut.refresh()
            assertEquals(instant(base + 6_300), surface.posts.last().countdownTo)
            // Leave-by: the phase is "Time to leave", counting down to the start.
            now = base + 6_300
            sut.refresh()
            assertEquals("Time to leave · 15 min walking", surface.posts.last().text)
            assertEquals(instant(base + 7_200), surface.posts.last().countdownTo)
            assertEquals(setOf(Ongoing.START), surface.armed.keys, "The leave alarm is spent")
            // The start: the next plan is up, its own hour not yet open (no travel: an hour before its start).
            now = base + 7_200
            sut.refresh()
            assertEquals(1, surface.cancels, "The first plan's notification goes")
            assertEquals(mapOf(Ongoing.OPEN to instant(base + 12_600 - 3_600)), surface.armed)
            assertNull(prefs.getString(NowNextNotices.POSTED_KEY))
            now = base + 12_600 - 3_600
            sut.refresh()
            val handedOver = surface.posts.last()
            assertEquals("p2", handedOver.planId)
            assertEquals("Spring tour".let { "🧭 $it" }, handedOver.text, "No place and no travel: the trip line")
            assertEquals(instant(base + 12_600), handedOver.countdownTo)
        }

    @Test
    fun `notifications refused post nothing and arm nothing for the ongoing notification`() =
        testScope.runTest {
            show(plan("p1", base + 3_000))
            val sut = notices()
            sut.refresh()
            assertEquals(1, surface.posts.size)
            canPostOngoing = false
            sut.refresh()
            assertEquals(1, surface.cancels)
            assertTrue(surface.armed.isEmpty())
            assertNull(prefs.getString(NowNextNotices.POSTED_KEY))
            assertNull(prefs.getString(NowNextNotices.ARMED_KEY))
        }

    // Leave reminders (§2.6)

    @Test
    fun `leave alarms are armed and recorded`() =
        testScope.runTest {
            val plan = plan("p1", base + 7_200, name = "Tower of London")
            show(plan)
            notices().refresh()
            val alarm = alarms.armed.getValue("clearlist.leave.p1")
            assertEquals(instant(base + 7_200 - 900 - 600), alarm.fireAt)
            assertEquals(instant(base + 7_200 - 900), alarm.leaveBy)
            assertEquals(instant(base + 7_200), alarm.start)
            assertEquals("Tower of London", alarm.name)
            assertEquals("15 min walking · starts ${NowNextText.time(base + 7_200, london, uk, true)}", alarm.body)
            assertEquals(listOf(tripId, stopId, day1), listOf(alarm.rootId, alarm.stopId, alarm.day))
            // The ledger is iOS's: the same key and JSON.
            val ledger = Json.parseToJsonElement(checkNotNull(prefs.getString("clearlist.trip.leaveScheduled"))).jsonObject
            val record = ledger.getValue("clearlist.leave.p1").jsonObject
            assertEquals(
                listOf("p1", "${base + 7_200 - 1_500}", "${base + 7_200}"),
                listOf("plan", "fireAt", "start").map { record.getValue(it).jsonPrimitive.content },
            )
        }

    @Test
    fun `a reminder is ten minutes before leave by with the right words`() =
        testScope.runTest {
            show(plan("p1", base + 7_200, name = "Tower of London"))
            notices().refresh()
            val alarm = alarms.added.single()
            assertEquals("clearlist.leave.p1", alarm.id)
            assertEquals(7_200 - 900 - 600, alarm.fireAt.epochSecond - base)
            assertEquals("Leave in 10 min for Tower of London", alarm.delivery(alarm.fireAt)?.title)
            assertTrue(alarm.body.startsWith("15 min walking"))
        }

    @Test
    fun `a plan without travel gets no reminder`() =
        testScope.runTest {
            show(plan("p1", base + 7_200, travel = null))
            notices().refresh()
            assertTrue(alarms.added.isEmpty())
        }

    @Test
    fun `never late a reminder less than five seconds ahead is not armed`() =
        testScope.runTest {
            show(plan("late", base + 1_500 + 4), plan("ok", base + 1_500 + 5))
            notices().refresh()
            assertEquals(listOf("clearlist.leave.ok"), alarms.added.map { it.id })
            assertEquals(
                5,
                alarms.added
                    .single()
                    .fireAt.epochSecond - base,
            )
        }

    @Test
    fun `nothing beyond a day ahead and at most six are held`() =
        testScope.runTest {
            val plans = (0 until 8).map { plan("p$it", base + 3_600 + it * 600L) } + plan("tomorrow", base + 86_400 + 3_600)
            show(*plans.toTypedArray())
            notices().refresh()
            assertEquals((0 until 6).map { "clearlist.leave.p$it" }, alarms.added.map { it.id })
            assertEquals(LeaveNotices.MAX_PENDING, alarms.armed.size)
        }

    @Test
    fun `a changed eta moves the reminder by replacing the same id`() =
        testScope.runTest {
            val sut = notices()
            show(plan("p1", base + 7_200, travel = 900))
            sut.refresh()
            now = base + 60
            show(plan("p1", base + 7_200, travel = 1_800))
            sut.refresh()
            assertEquals(listOf("clearlist.leave.p1", "clearlist.leave.p1"), alarms.added.map { it.id })
            assertEquals(1, alarms.armed.size)
            assertEquals(instant(base + 7_200 - 1_800 - 600), alarms.armed.getValue("clearlist.leave.p1").fireAt)
        }

    @Test
    fun `a plan that moved or went away is removed or replaced`() =
        testScope.runTest {
            val sut = notices()
            show(plan("p1", base + 7_200), plan("p2", base + 9_000))
            sut.refresh()
            now = base + 30
            show(plan("p1", base + 7_200).copy(checked = true), plan("p2", base + 10_800))
            sut.refresh()
            assertEquals(listOf("clearlist.leave.p1"), alarms.removed)
            assertEquals(listOf("clearlist.leave.p2"), alarms.armed.keys.toList())
            assertEquals(instant(base + 10_800 - 900 - 600), alarms.armed.getValue("clearlist.leave.p2").fireAt)
        }

    @Test
    fun `a fired reminder is not repeated for the same start but is for a moved plan`() =
        testScope.runTest {
            val sut = notices()
            val plan = plan("p1", base + 7_200)
            show(plan)
            sut.refresh()
            val fireAt = base + 7_200 - 900 - 600
            alarms.added.clear()
            // The reminder has gone off by the next look, 5 minutes later: it is recorded, and not armed again.
            now = fireAt + 300
            sut.refresh()
            assertEquals(mapOf("p1" to plan.start), sut.fired)
            assertTrue(alarms.added.isEmpty())
            assertTrue(sut.armedLeaveIds.isEmpty())
            // The plan moves an hour later: a new start, so it is reminded again.
            now = fireAt + 600
            show(plan.copy(start = plan.start + 3_600))
            sut.refresh()
            assertEquals(listOf("clearlist.leave.p1"), alarms.added.map { it.id })
        }

    @Test
    fun `a fired reminder is not repeated when a shorter journey moves it later`() =
        testScope.runTest {
            // The dedupe on its own (iOS aFiredReminderIsNotRepeatedWhenAShorterJourneyMovesItLater): the new moment is still ahead,
            // so only the fired ledger keeps it from coming again.
            val sut = notices()
            show(plan("p1", base + 7_200, travel = 900))
            sut.refresh()
            val fireAt = base + 7_200 - 900 - 600
            now = fireAt
            sut.leaveDelivered("p1", base + 7_200)
            // Two minutes after it went off the journey is 5 min: leave-by is 10 min later and its reminder time still ahead, but the
            // start is the same.
            now = fireAt + 120
            show(plan("p1", base + 7_200, travel = 300))
            sut.refresh()
            assertEquals(mapOf("p1" to base + 7_200), sut.fired)
            assertEquals(1, alarms.added.size, "Reminded once for this start")
            assertTrue(sut.armedLeaveIds.isEmpty())
        }

    @Test
    fun `a reminder about to go off is left to fire`() =
        testScope.runTest {
            val sut = notices()
            val plan = plan("p1", base + 7_200)
            show(plan)
            sut.refresh()
            val fireAt = base + 7_200 - 900 - 600
            // A look 3 s before it goes off (or inside an inexact alarm's window): too late to arm it again, and cancelling would lose it.
            now = fireAt - 3
            sut.refresh()
            assertTrue(alarms.removed.isEmpty(), "It is left to fire")
            assertEquals(1, alarms.added.size, "…and not armed again")
            assertEquals(listOf("clearlist.leave.p1"), alarms.armed.keys.toList())
            assertEquals(listOf("clearlist.leave.p1"), sut.armedLeaveIds.toList(), "It stays in the ledger…")
            // An inexact alarm still not delivered a minute after its mark: still left alone, and recorded.
            now = fireAt + 60
            show(plan("p1", base + 7_200, travel = 300))
            sut.refresh()
            assertEquals(mapOf("p1" to plan.start), sut.fired, "…until it has fired")
            assertTrue(alarms.removed.isEmpty())
            assertEquals(1, alarms.added.size, "A shorter journey doesn't repeat it")
        }

    @Test
    fun `in its last seconds a done plans reminder goes and a longer journey keeps it`() =
        testScope.runTest {
            val sut = notices()
            show(plan("p1", base + 7_200), plan("p2", base + 7_200), plan("p3", base + 7_200))
            sut.refresh()
            val fireAt = base + 7_200 - 900 - 600
            // 3 s before they go off: p1 is done, p2's journey grows by a minute (its new moment has passed: it still goes off at the one
            // armed), p3 moved an hour later (the same id, armed again for the new start).
            now = fireAt - 3
            show(plan("p1", base + 7_200).copy(checked = true), plan("p2", base + 7_200, travel = 960), plan("p3", base + 10_800))
            sut.refresh()
            assertEquals(listOf("clearlist.leave.p1"), alarms.removed)
            assertEquals(setOf("clearlist.leave.p2", "clearlist.leave.p3"), alarms.armed.keys)
            assertEquals(
                listOf("clearlist.leave.p1", "clearlist.leave.p2", "clearlist.leave.p3", "clearlist.leave.p3"),
                alarms.added.map { it.id },
            )
            assertEquals(instant(base + 10_800 - 1_500), alarms.armed.getValue("clearlist.leave.p3").fireAt)
            assertEquals(setOf("clearlist.leave.p2", "clearlist.leave.p3"), sut.armedLeaveIds)
        }

    @Test
    fun `a delivered alarm is remembered and the next one armed`() =
        testScope.runTest {
            val sut = notices()
            show(plan("p1", base + 7_200), plan("p2", base + 9_000))
            sut.refresh()
            now = base + 7_200 - 900 - 600
            sut.leaveDelivered("p1", base + 7_200)
            assertEquals(mapOf("p1" to base + 7_200), sut.fired)
            assertEquals(listOf("clearlist.leave.p2"), sut.armedLeaveIds.toList())
        }

    @Test
    fun `the fired ledger forgets plans from more than a day ago`() =
        testScope.runTest {
            val sut = notices()
            prefs.putString(NowNextNotices.FIRED_KEY, """{"old":${base - 86_400 - 1},"recent":${base - 3_600}}""")
            sut.refresh()
            assertEquals(mapOf("recent" to base - 3_600), sut.fired)
        }

    @Test
    fun `turning reminders off disarms them`() =
        testScope.runTest {
            val sut = notices()
            prefs.putString(NowNextNotices.FIRED_KEY, """{"x":${base + 100}}""")
            show(plan("p1", base + 7_200))
            sut.refresh()
            enabled.value = false
            sut.refresh()
            assertTrue(alarms.armed.isEmpty())
            assertEquals(listOf("clearlist.leave.p1"), alarms.removed, "Only leave alarms are removed")
            assertTrue(sut.armedLeaveIds.isEmpty())
            assertEquals(mapOf("x" to base + 100), sut.fired, "The fired ledger is kept")
            // Turned back on, it is armed again.
            enabled.value = true
            now = base + 10
            sut.refresh()
            assertEquals(listOf("clearlist.leave.p1"), alarms.armed.keys.toList())
        }

    @Test
    fun `without permission nothing is armed and armed ones go`() =
        testScope.runTest {
            val sut = notices()
            show(plan("p1", base + 7_200))
            sut.refresh()
            canPostLeave = false
            now = base + 10
            sut.refresh()
            assertTrue(alarms.armed.isEmpty())
            assertTrue(sut.armedLeaveIds.isEmpty())
            assertEquals(1, alarms.added.size)
        }

    @Test
    fun `a trip over leaves nothing armed`() =
        testScope.runTest {
            val sut = notices()
            show(plan("p1", base + 7_200))
            sut.refresh()
            now = base + 10
            show()
            sut.refresh()
            assertTrue(alarms.armed.isEmpty())
        }

    @Test
    fun `plans for someone else are not reminded`() =
        testScope.runTest {
            show(plan("p1", base + 7_200, reminds = false))
            notices().refresh()
            assertTrue(alarms.added.isEmpty())
        }

    @Test
    fun `the ledgers survive a launch`() =
        testScope.runTest {
            show(plan("p1", base + 7_200))
            notices().refresh()
            val again = notices() // a new process over the same prefs
            assertEquals(listOf("clearlist.leave.p1"), again.armedLeaveIds.toList())
            now = base + 7_200 - 900 - 600 + 1
            again.refresh()
            assertEquals(mapOf("p1" to base + 7_200), again.fired)
        }

    @Test
    fun `the moment is absolute across the spring forward gap`() =
        testScope.runTest {
            // 2026-03-29 01:00 GMT is the UK spring-forward moment: midnight to 03:00 BST is two real hours.
            val midnight = at("2026-03-29", 0)
            val start = at("2026-03-29", 3 * 60)
            assertEquals(2 * 3_600L, start - midnight)
            now = midnight
            show(plan("dst", start, travel = 600))
            notices().refresh()
            val alarm = alarms.added.single()
            assertEquals(2 * 3_600L - 600 - 600, alarm.fireAt.epochSecond - midnight)
            assertTrue(alarm.body.endsWith("starts 03:00"))
        }

    @Test
    fun `a zone change moves the words but not the moment`() =
        testScope.runTest {
            val start = base + 7_200
            show(plan("uk", start, zone = "Europe/London"), plan("ny", start, zone = "America/New_York"))
            notices().refresh()
            val ukAlarm = alarms.armed.getValue("clearlist.leave.uk")
            val nyAlarm = alarms.armed.getValue("clearlist.leave.ny")
            assertEquals(ukAlarm.fireAt, nyAlarm.fireAt)
            assertTrue(ukAlarm.body != nyAlarm.body, "The start reads in each plan's own zone")
            assertTrue(nyAlarm.body.endsWith(NowNextText.time(start, ZoneId.of("America/New_York"), uk, true)))
        }

    @Test
    fun `a late alarm says how long is left`() {
        val alarm = alarmFor(fireAt = base + 100, leaveBy = base + 700, start = base + 1_600)
        // On time: ten minutes. An inexact alarm up to five minutes late: the minutes left, rounded up.
        assertEquals("Leave in 10 min for Tower", alarm.delivery(instant(base + 100))?.title)
        assertEquals("Leave in 7 min for Tower", alarm.delivery(instant(base + 100 + 4 * 60 - 1))?.title)
        assertEquals("Leave in 1 min for Tower", alarm.delivery(instant(base + 700 - 1))?.title)
        // From leave-by on there is no time left: it is time.
        assertEquals("Time to leave for Tower", alarm.delivery(instant(base + 700))?.title)
        assertEquals("Time to leave for Tower", alarm.delivery(instant(base + 1_599))?.title)
        // After the start it is dropped: never late.
        assertNull(alarm.delivery(instant(base + 1_600)))
        assertEquals("14 min walking · starts 11:00", alarm.delivery(instant(base + 100))?.body)
    }

    private fun alarmFor(
        fireAt: Long,
        leaveBy: Long,
        start: Long,
    ) = LeaveAlarm(
        id = "clearlist.leave.p1",
        fireAt = instant(fireAt),
        leaveBy = instant(leaveBy),
        start = instant(start),
        name = "Tower",
        body = "14 min walking · starts 11:00",
        rootId = tripId,
        stopId = stopId,
        day = day1,
    )

    @Test
    fun `the alarm's plan id is its id without the prefix`() {
        assertEquals("p1", alarmFor(1, 2, 3).planId)
    }

    @Test
    fun `dueReminders and leave reminders fit under androids alarm limit`() {
        // iOS keeps six of its 64 slots free for leave reminders. Android's AlarmManager holds 500 alarms an app: due reminders (at most
        // 60), the lists' own notices, two for the event countdown and Now and next's own fit with room to spare, so none is reserved.
        assertEquals(500, NowNextNotices.ALARM_LIMIT)
        assertEquals(3 + 6, NowNextNotices.MAX_ALARMS)
        assertTrue(DueReminders.ROOM + NowNextNotices.MAX_ALARMS + 2 < NowNextNotices.ALARM_LIMIT)
    }

    // Legs (§2.2)

    private fun withLegs(vararg plans: NowNextPlan): NowNextData {
        val legs =
            plans.withIndex().associate { (index, plan) ->
                val request =
                    TravelRequests.of(
                        TravelPoint(51.5, -0.1),
                        TravelPoint(51.5 + index / 100.0, -0.05),
                        TravelMode.WALK,
                        null,
                        london,
                    )
                plan.id to NowNextLeg("now-next|x|${plan.id}", request)
            }
        return NowNextData(plans.toList(), trips, legs)
    }

    @Test
    fun `the next three legs are asked for in the foreground only`() =
        testScope.runTest {
            val plans =
                listOf(
                    plan("a", base + 600, travel = null),
                    plan("b", base + 1_200, travel = null),
                    plan("c", base + 1_800, travel = null),
                    plan("d", base + 2_400, travel = null),
                    plan("far", base + 13 * 3_600L, travel = null),
                )
            feed.value = withLegs(*plans.toTypedArray())
            foreground = false
            notices().refresh()
            travel.settle()
            assertTrue(asked.isEmpty(), "In the background nothing is fetched")
            foreground = true
            notices().refresh()
            travel.settle()
            assertEquals(1, asked.size, "One batch")
            assertEquals(
                3,
                asked
                    .single()
                    .getValue("to")
                    .jsonArray.size,
                "The first three upcoming plans within the horizon",
            )
        }

    @Test
    fun `a plan that already has a travel time or no leg is not asked for`() {
        val set =
            withLegs(plan("a", base + 600, travel = 300), plan("b", base + 1_200, travel = null), plan("c", base + 1_800, travel = null))
        val data = set.copy(legs = set.legs - "c")
        assertEquals(listOf("now-next|x|b"), data.askForLegs(base, travel).map { it.slot })
    }

    @Test
    fun `a fresh answer is not asked for again`() =
        testScope.runTest {
            val data = withLegs(plan("a", base + 600, travel = null))
            data.askForLegs(base, travel)
            travel.settle()
            data.askForLegs(base, travel)
            travel.settle()
            assertEquals(1, asked.size)
        }

    @Test
    fun `the two ledgers keep iOS's keys`() {
        assertEquals("clearlist.trip.leaveScheduled", NowNextNotices.SCHEDULED_KEY)
        assertEquals("clearlist.trip.leaveFired", NowNextNotices.FIRED_KEY)
        assertFalse(NowNextNotices.POSTED_KEY == NowNextNotices.ARMED_KEY)
    }
}
