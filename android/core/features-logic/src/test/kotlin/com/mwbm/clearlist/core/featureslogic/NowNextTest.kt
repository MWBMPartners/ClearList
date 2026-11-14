package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** NowNextVectors.json ([NowNextVectors.JSON]), read as iOS's `NowNextVectors` (NowNextTests.swift) reads it. */
private object NowNextVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(NowNextVectors.JSON).jsonObject }
    const val TRIP = "11111111-2222-3333-4444-555555555555"
    const val STOP = "66666666-7777-8888-9999-aaaaaaaaaaaa"

    fun rows(key: String): List<JsonObject> = root.getValue(key).jsonArray.map { it.jsonObject }

    fun long(
        row: JsonObject,
        key: String,
    ): Long? = row[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long

    fun plan(row: JsonObject): NowNextPlan {
        val travel = long(row, "travelSeconds")
        return NowNextPlan(
            id = row.getValue("id").jsonPrimitive.content,
            tripId = TRIP,
            stopId = STOP,
            day = "2026-06-02",
            name = row.getValue("name").jsonPrimitive.content,
            start = row.getValue("start").jsonPrimitive.long,
            zoneId = root.getValue("zone").jsonPrimitive.content,
            checked = row.getValue("checked").jsonPrimitive.boolean,
            crossedOut = row.getValue("crossedOut").jsonPrimitive.boolean,
            onDay = row.getValue("onDay").jsonPrimitive.boolean,
            remindsHere = row.getValue("remindsHere").jsonPrimitive.boolean,
            travelSeconds = travel,
            travelMode = if (travel == null) null else TravelMode.WALK,
        )
    }

    val plans: List<NowNextPlan> get() = rows("plans").map(::plan)

    fun phase(
        kind: String,
        until: Long,
    ): NowNext.Phase =
        when (kind) {
            "leaveIn" -> NowNext.Phase.LeaveIn(until)
            "timeToLeave" -> NowNext.Phase.TimeToLeave(until)
            "startsIn" -> NowNext.Phase.StartsIn(until)
            else -> NowNext.Phase.StartingNow
        }

    fun pairs(element: JsonElement): List<Pair<String, Long>> =
        element.jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.long }
}

private fun plan(
    id: String = "a",
    start: Long,
    travel: Long? = null,
    mode: TravelMode? = TravelMode.WALK,
    zone: String = "Europe/London",
    checked: Boolean = false,
    crossedOut: Boolean = false,
    onDay: Boolean = true,
    reminds: Boolean = true,
): NowNextPlan =
    NowNextPlan(
        id = id,
        tripId = NowNextVectorFile.TRIP,
        stopId = NowNextVectorFile.STOP,
        day = "2026-06-02",
        name = "Plan $id",
        start = start,
        zoneId = zone,
        checked = checked,
        crossedOut = crossedOut,
        onDay = onDay,
        remindsHere = reminds,
        travelSeconds = travel,
        travelMode = if (travel == null) null else mode,
    )

private fun ids(plans: List<NowNextPlan>): List<String> = plans.map { it.id }

private val LONDON: ZoneId = ZoneId.of("Europe/London")
private val BRITISH: Locale = Locale.UK

/**
 * Ports of iOS NowNextTests and NowNextPresentationTests (ClearlistTests/NowNextTests.swift, NowNextPresentationTests.swift),
 * under the same names, against the same vectors (NowNextVectors.json), plus Android's ongoing notification. They run on ART
 * through `:compat:device` too.
 */
class NowNextTest {
    @Test
    fun upcomingSkipsDoneCrossedOutAndIdeas() {
        val plans = NowNextVectorFile.plans
        assertEquals(listOf("p1", "p2", "p7", "p3"), ids(NowNext.upcoming(plans, 1_780_358_400)))
        assertEquals(2, NowNext.upcoming(plans, 1_780_358_400, limit = 2).size)
        assertTrue(NowNext.upcoming(plans, 1_780_358_400, limit = 0).isEmpty())
        // A plan that has started is "now", not "next"; the start itself is not upcoming.
        val one = listOf(plan(start = 1_000))
        assertEquals(1, NowNext.upcoming(one, 999).size)
        assertTrue(NowNext.upcoming(one, 1_000).isEmpty())
        // Equal starts are ordered by id.
        val tie = listOf(plan("b", start = 50), plan("a", start = 50))
        assertEquals(listOf("a", "b"), ids(NowNext.upcoming(tie, 0)))
        // Each flag alone takes a plan out.
        for (hidden in listOf(plan(checked = true, start = 50), plan(crossedOut = true, start = 50), plan(onDay = false, start = 50))) {
            assertTrue(NowNext.upcoming(listOf(hidden), 0).isEmpty())
        }
    }

    @Test
    fun momentsFollowTheVectors() {
        val plans = NowNextVectorFile.plans
        for (row in NowNextVectorFile.rows("moments")) {
            val now = row.getValue("now").jsonPrimitive.long
            val up = NowNext.upcoming(plans, now, limit = 3)
            assertEquals(row.getValue("upcoming").jsonArray.map { it.jsonPrimitive.content }, ids(up), "upcoming at $now")
            val expected = row.getValue("phase").takeUnless { it is JsonNull }?.jsonObject
            if (up.isNotEmpty() && expected != null) {
                val until = NowNextVectorFile.long(expected, "until") ?: 0L
                val want = NowNextVectorFile.phase(expected.getValue("kind").jsonPrimitive.content, until)
                assertEquals(want, NowNext.phase(up.first(), now), "phase at $now")
            } else {
                assertTrue(up.isEmpty() && expected == null, "no plan, no phase at $now")
            }
            val activity =
                row
                    .getValue("activity")
                    .takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.content
            assertEquals(activity, NowNext.activityTarget(plans, now)?.id, "activity at $now")
        }
    }

    @Test
    fun activityWindowIsEightHoursInclusive() {
        val p = listOf(plan(start = 8 * 3_600))
        assertEquals("a", NowNext.activityTarget(p, 0)?.id)
        assertNull(NowNext.activityTarget(p, -1))
        // Only the first upcoming plan is the target, even when a later one is nearer the window.
        assertNull(NowNext.activityTarget(listOf(plan("a", start = 9 * 3_600), plan("b", start = 10 * 3_600)), 0))
    }

    @Test
    fun phaseWithoutTravelCountsToTheStart() {
        val p = plan(start = 1_000)
        assertEquals(NowNext.Phase.StartsIn(1_000), NowNext.phase(p, 0))
        assertEquals(NowNext.Phase.StartsIn(1_000), NowNext.phase(p, 999))
        assertEquals(NowNext.Phase.StartingNow, NowNext.phase(p, 1_000))
        assertNull(NowNext.leaveBy(p))
    }

    @Test
    fun leaveByRoundsTravelUpToWholeMinutes() {
        val leaves = NowNextVectorFile.root.getValue("leaveBy").jsonObject
        for (p in NowNextVectorFile.plans) {
            assertEquals(
                leaves
                    .getValue(p.id)
                    .takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.long,
                NowNext.leaveBy(p),
                "leaveBy ${p.id}",
            )
        }
        assertEquals(6_000L - 60, NowNext.leaveBy(plan(start = 6_000, travel = 1)))
        assertEquals(6_000L - 60, NowNext.leaveBy(plan(start = 6_000, travel = 60)))
        assertEquals(6_000L - 120, NowNext.leaveBy(plan(start = 6_000, travel = 61)))
        assertEquals(6_000L - 60, NowNext.leaveBy(plan(start = 6_000, travel = 0))) // at least a minute, as the gap row
        assertEquals(6_000L - 23 * 60, NowNext.leaveBy(plan(start = 6_000, travel = 1_330)))
    }

    @Test
    fun leaveNoticesFollowTheVectors() {
        for (row in NowNextVectorFile.rows("moments")) {
            val now = row.getValue("now").jsonPrimitive.long
            val got = LeaveNotices.plan(NowNextVectorFile.plans, now, emptyMap()).map { it.plan.id to it.fireAt }
            assertEquals(NowNextVectorFile.pairs(row.getValue("notices")), got, "notices at $now")
        }
        for (row in NowNextVectorFile.rows("notices")) {
            val given = row.getValue("plans")
            val plans =
                if (given is JsonPrimitive) {
                    NowNextVectorFile.plans
                } else {
                    given.jsonArray.map {
                        NowNextVectorFile.plan(
                            it.jsonObject,
                        )
                    }
                }
            val fired = row.getValue("fired").jsonObject.mapValues { it.value.jsonPrimitive.long }
            val got = LeaveNotices.plan(plans, row.getValue("now").jsonPrimitive.long, fired).map { it.plan.id to it.fireAt }
            assertEquals(NowNextVectorFile.pairs(row.getValue("expect")), got, row.getValue("name").jsonPrimitive.content)
        }
    }

    @Test
    fun leaveNoticesCarryTheirIdAndLeaveBy() {
        val notice = LeaveNotices.plan(listOf(plan("ABC", start = 50_000, travel = 600)), 0, emptyMap()).first()
        assertEquals("clearlist.leave.ABC", notice.id)
        assertEquals(50_000L - 600, notice.leaveBy)
        assertEquals(50_000L - 1_200, notice.fireAt)
    }

    @Test
    fun leaveNoticesSkipPlansForSomeoneElse() {
        val mine = plan("a", start = 10_000, travel = 600)
        val theirs = plan("b", start = 10_000, travel = 600, reminds = false)
        assertEquals(listOf("a"), ids(LeaveNotices.plan(listOf(mine, theirs), 0, emptyMap()).map { it.plan }))
    }

    @Test
    fun leaveNoticesAreNeverLate() {
        // fireAt = 10 000 − 600 − 600 = 8 800.
        val p = listOf(plan(start = 10_000, travel = 600))
        assertEquals(1, LeaveNotices.plan(p, 8_795, emptyMap()).size) // exactly 5 s ahead
        assertTrue(LeaveNotices.plan(p, 8_796, emptyMap()).isEmpty()) // 4 s ahead is too close
        assertTrue(LeaveNotices.plan(p, 8_800, emptyMap()).isEmpty())
        // No travel time, no reminder.
        assertTrue(LeaveNotices.plan(listOf(plan(start = 10_000)), 0, emptyMap()).isEmpty())
    }

    @Test
    fun leaveNoticesStayWithinADay() {
        val p = listOf(plan(start = 86_400 + 1_200, travel = 600)) // fireAt = now + 86 400: exactly a day
        assertEquals(1, LeaveNotices.plan(p, 0, emptyMap()).size)
        assertTrue(LeaveNotices.plan(listOf(plan(start = 86_400 + 1_201, travel = 600)), 0, emptyMap()).isEmpty())
    }

    @Test
    fun leaveNoticesKeepTheSixSoonest() {
        val plans = (0 until 9).map { plan("p$it", start = 10_000L + (8 - it) * 1_000, travel = 600) }
        val notices = LeaveNotices.plan(plans, 0, emptyMap())
        assertEquals(LeaveNotices.MAX_PENDING, notices.size)
        assertEquals(listOf("p8", "p7", "p6", "p5", "p4", "p3"), notices.map { it.plan.id })
        assertEquals(notices.map { it.fireAt }.sorted(), notices.map { it.fireAt })
    }

    @Test
    fun aFiredNoticeIsNotRepeatedForTheSameStart() {
        val p = plan(start = 10_000, travel = 600)
        val notice = LeaveNotices.plan(listOf(p), 0, emptyMap())
        assertEquals(1, notice.size)
        // The refresh after the notice's fireAt records it...
        val ledger = LeaveNotices.fired(emptyMap(), notice, notice[0].fireAt)
        assertEquals(mapOf("a" to 10_000L), ledger)
        // ...and a plan at the same start isn't scheduled again, even if the ETA moved its fireAt into the future.
        assertTrue(LeaveNotices.plan(listOf(plan(start = 10_000, travel = 1_800)), 100, ledger).isEmpty())
        // A notice that hasn't fired yet isn't recorded.
        assertTrue(LeaveNotices.fired(emptyMap(), notice, notice[0].fireAt - 1).isEmpty())
    }

    @Test
    fun aMovedPlanIsRemindedAgain() {
        val moved = plan(start = 20_000, travel = 600)
        assertEquals(1, LeaveNotices.plan(listOf(moved), 9_000, mapOf("a" to 10_000L)).size)
    }

    @Test
    fun firedLedgerForgetsOldPlans() {
        val now = 1_000_000L
        val ledger = LeaveNotices.fired(mapOf("old" to now - 86_401, "edge" to now - 86_400, "new" to now + 5), emptyList(), now)
        assertEquals(mapOf("edge" to now - 86_400, "new" to now + 5), ledger)
    }

    @Test
    fun imminentNoticesAreLeftOnlyForPlansStillToRemind() {
        val p = plan(start = 10_000, travel = 600)
        val armed = LeaveNotices.plan(listOf(p), 0, emptyMap()).single() // fires at 8 800

        fun imminent(
            plans: List<NowNextPlan>,
            now: Long,
            lateBy: Long = 0,
        ) = LeaveNotices.imminent(listOf(armed), plans, now, lateBy).map { it.id }
        // Inside its last 5 s (too late to plan again, so plan no longer wants it): left as it is.
        assertEquals(listOf(armed.id), imminent(listOf(p), armed.fireAt - 4))
        assertTrue(LeaveNotices.plan(listOf(p), armed.fireAt - 4, emptyMap()).isEmpty())
        // Further ahead it is plan's to keep; once its moment has passed it has gone off, unless it may be late by up to lateBy.
        assertTrue(imminent(listOf(p), armed.fireAt - 5).isEmpty())
        assertTrue(imminent(listOf(p), armed.fireAt).isEmpty())
        assertEquals(listOf(armed.id), imminent(listOf(p), armed.fireAt + 299, LeaveNotices.INEXACT_LATE))
        assertTrue(imminent(listOf(p), armed.fireAt + 300, LeaveNotices.INEXACT_LATE).isEmpty())
        assertEquals(300L, LeaveNotices.INEXACT_LATE)
        // A longer journey keeps it; done, crossed out, moved, someone else's, without travel or another plan loses it.
        assertEquals(listOf(armed.id), imminent(listOf(plan(start = 10_000, travel = 660)), armed.fireAt - 3))
        val changed =
            listOf(
                plan(start = 10_000, travel = 600, checked = true),
                plan(start = 10_000, travel = 600, crossedOut = true),
                plan(start = 13_600, travel = 600),
                plan(start = 10_000, travel = 600, reminds = false),
                plan(start = 10_000, travel = null),
                plan(id = "b", start = 10_000, travel = 600),
            )
        for (plan in changed) assertTrue(imminent(listOf(plan), armed.fireAt - 3).isEmpty(), "$plan")
    }

    @Test
    fun minutesLeftFollowTheVectors() {
        for (row in NowNextVectorFile.rows("minutesLeft")) {
            val leave = row.getValue("leaveBy").jsonPrimitive.long
            val now = row.getValue("now").jsonPrimitive.long
            assertEquals(row.getValue("minutes").jsonPrimitive.int, LeaveNotices.minutesLeft(leave, now), "now $now")
        }
        assertEquals(1, LeaveNotices.minutesLeft(100, 99))
        assertEquals(0, LeaveNotices.minutesLeft(100, 100))
    }

    @Test
    fun tripDayLinksNeedAStopAndARealDate() {
        for (row in NowNextVectorFile.rows("dayLinks")) {
            val stop =
                row
                    .getValue("stop")
                    .takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.content
            val day =
                row
                    .getValue("day")
                    .takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.content
            assertEquals(row.getValue("valid").jsonPrimitive.boolean, TripDayLink.parse(stop, day) != null, "$row")
        }
        val stop = NowNextVectorFile.STOP
        val upper = TripDayLink.parse(stop.uppercase(Locale.ROOT), "2026-03-29") // the spring-forward day
        assertEquals(TripDayLink.Target(stop, "2026-03-29"), upper)
        assertNull(TripDayLink.parse(stop, "2026-6-2"))
        assertNull(TripDayLink.parse("${stop}0", "2026-06-02"))
        assertNull(TripDayLink.parse(stop.replace('-', '_'), "2026-06-02"))
        assertNull(TripDayLink.parse(stop.replace('6', 'g'), "2026-06-02"))
        val stored = TripDayLink.stored(assertNotNull(upper))
        assertEquals("$stop|2026-03-29", stored)
        assertEquals(upper, TripDayLink.parseStored(stored))
        assertNull(TripDayLink.parseStored("junk"))
        assertNull(TripDayLink.parseStored(null))
        assertNull(TripDayLink.parseStored("$stop|2026-03-29|x"))
        val url = TripDayLink.url(NowNextVectorFile.TRIP.uppercase(Locale.ROOT), stop, "2026-06-02")
        assertEquals("clearlist://list?id=${NowNextVectorFile.TRIP}&stop=$stop&day=2026-06-02", url)
    }

    @Test
    fun remindersFollowAssigneesOnSharedTripsOnly() {
        // Personal trip: everyone, whatever the assignee.
        assertTrue(NowNext.remindsHere(false, "n:sam", null, "ME"))
        // Shared: unassigned reaches everyone; an assignee reaches only that account, case-insensitively.
        assertTrue(NowNext.remindsHere(true, null, null, null))
        assertTrue(NowNext.remindsHere(true, "u:abc", "ABC", "abc"))
        assertTrue(!NowNext.remindsHere(true, "u:abc", "abc", "def"))
        assertTrue(!NowNext.remindsHere(true, "n:sam", null, "abc"))
        assertTrue(!NowNext.remindsHere(true, "u:abc", "abc", null))
    }

    @Test
    fun promptShowsOnlyWhenItCanHelp() {
        fun shows(off: Int): Boolean {
            val on = (0 until 5).map { it != off }
            return LeavePrompt.shows(on[0], on[1], !on[2], on[3], on[4])
        }
        assertTrue(LeavePrompt.shows(enabled = true, notAskedYet = true, dismissed = false, isToday = true, hasUpcomingTimedPlan = true))
        for (i in 0 until 5) assertTrue(!shows(i), "condition $i off")
    }

    @Test
    fun textsReadInBritishEnglish() {
        val plans = NowNextVectorFile.plans
        val p1 = plans[0]
        val p2 = plans[1]
        assertEquals("Leave in 10 min for British Museum", NowNextText.leaveTitle(10, p1.name))
        assertEquals("14 min walking · starts 10:30", NowNextText.leaveBody(p1, BRITISH))
        assertEquals("23 min by public transport · starts 13:00", NowNextText.leaveBody(p2.copy(travelMode = TravelMode.TRANSIT), BRITISH))
        assertEquals("Next · Tower of London · 13:00", NowNextText.caption(p2.name, p2.start, LONDON, BRITISH))
        assertEquals("9 min driving", TravelText.journey(9, TravelMode.DRIVE))
        assertEquals("1 h 5 min walking", TravelText.journey(65, TravelMode.WALK))
        // Without travel there's no journey; without a mode neither.
        assertEquals("Starts 19:00", NowNextText.leaveBody(plans[2], BRITISH))
        assertNull(NowNextText.journey(p1.copy(travelMode = null)))
        // The 24-hour switch, pinned for both runtimes.
        assertEquals("10:30", NowNextText.time(p1.start, LONDON, Locale.US, use24Hour = true))
        assertEquals("Time to leave for Tower of London", NowNextText.timeToLeaveTitle("Tower of London"))
        assertEquals("Leave in 4 min for X", NowNextText.leaveTitleAt(1_000, 1_000 - 190, "X"))
        assertEquals("Time to leave for X", NowNextText.leaveTitleAt(1_000, 1_000, "X"))
    }

    // MARK: Time zones and DST

    @Test
    fun timesShowInTheStopsZoneAcrossDaylightSaving() {
        // 2026-03-29 01:00Z is when London springs forward: 00:59Z is 00:59 GMT, 01:00Z is 02:00 BST.
        val after = 1_774_746_000L
        val before = after - 60
        val ny = ZoneId.of("America/New_York")
        assertEquals("00:59", NowNextText.time(before, LONDON, BRITISH))
        assertEquals("02:00", NowNextText.time(after, LONDON, BRITISH))
        assertEquals("21:00", NowNextText.time(after, ny, BRITISH)) // 28 March 21:00 the evening before: EDT
        // And the autumn fall-back (2026-10-25 01:00Z): 00:30Z is 01:30 BST and 01:30Z is 01:30 GMT, an hour apart.
        assertEquals("01:30", NowNextText.time(1_792_891_800L - 3_600, LONDON, BRITISH))
        assertEquals("01:30", NowNextText.time(1_792_891_800L, LONDON, BRITISH))
    }

    @Test
    fun aZoneChangeMovesTheWordsButNotTheRules() {
        // The same instant on a plan in London (BST, UTC+1) and in New York (EDT, UTC−4).
        val start = 1_780_401_600L // 2026-06-02 12:00Z
        val inLondon = plan(start = start, travel = 840, zone = "Europe/London")
        val inNewYork = plan(start = start, travel = 840, zone = "America/New_York")
        val bodyLondon = NowNextText.leaveBody(inLondon, BRITISH)
        assertEquals("14 min walking · starts 13:00", bodyLondon)
        assertEquals("14 min walking · starts 08:00", NowNextText.leaveBody(inNewYork, BRITISH))
        val zone = ZoneId.of(inNewYork.zoneId)
        assertEquals("Next · Plan a · 08:00", NowNextText.caption(inNewYork.name, inNewYork.start, zone, BRITISH))
        assertEquals(NowNext.leaveBy(inLondon), NowNext.leaveBy(inNewYork))
        assertEquals(NowNext.phase(inLondon, start - 3_600), NowNext.phase(inNewYork, start - 3_600))
        assertEquals(
            LeaveNotices.plan(listOf(inLondon), 0, emptyMap()).map { it.fireAt },
            LeaveNotices.plan(listOf(inNewYork), 0, emptyMap()).map { it.fireAt },
        )
        // An unknown zone id falls back rather than failing.
        assertNotNull(NowNextText.leaveBody(inLondon.copy(zoneId = "Nowhere/Land"), BRITISH))
    }

    @Test
    fun leaveByAcrossTheSpringForwardGapIsPlainSeconds() {
        // A plan at 02:30 BST on 29 March (01:30Z) with a 30 min trip: leave 01:00Z, the second the clocks jump.
        val start = 1_774_746_000L + 1_800
        val p = plan(start = start, travel = 1_800, zone = "Europe/London")
        assertEquals(1_774_746_000L, NowNext.leaveBy(p))
        assertEquals("30 min walking · starts 02:30", NowNextText.leaveBody(p, BRITISH))
        assertEquals("02:00", NowNextText.time(NowNext.leaveBy(p)!!, LONDON, BRITISH))
    }

    // MARK: Presentation (NowNextPresentationTests)

    @Test
    fun phaseFollowsLeaveByAndStart() {
        val p = plan(start = 1_000, travel = 600)
        // leaveBy = 1 000 − 10 × 60 = 400.
        assertEquals(NowNext.Phase.LeaveIn(400), NowNext.phase(p, 399))
        assertEquals(NowNext.Phase.TimeToLeave(1_000), NowNext.phase(p, 400))
        assertEquals(NowNext.Phase.TimeToLeave(1_000), NowNext.phase(p, 999))
        assertEquals(NowNext.Phase.StartingNow, NowNext.phase(p, 1_000))
        val none = plan(start = 1_000)
        assertEquals(NowNext.Phase.StartsIn(1_000), NowNext.phase(none, 999))
        assertEquals(NowNext.Phase.StartingNow, NowNext.phase(none, 1_000))
    }

    @Test
    fun widgetBoundariesAreEveryLeaveByAndStart() {
        val plans = listOf(plan("a", start = 1_000, travel = 600), plan("b", start = 2_000, travel = 1_000 + 20), plan("c", start = 3_000))
        // a: leave 400, start 1 000; b: 1 020 s is 17 min, leave 980; c: 3 000.
        assertEquals(listOf(400L, 980L, 1_000L, 2_000L, 3_000L), NowNext.boundaries(plans, 0))
        assertEquals(listOf(2_000L, 3_000L), NowNext.boundaries(plans, 1_000))
        assertTrue(NowNext.boundaries(emptyList(), 0).isEmpty())
        // A leaveBy equal to the previous plan's start is listed once.
        val shared = listOf(plan("a", start = 1_000), plan("b", start = 2_020, travel = 1_020))
        assertEquals(listOf(1_000L, 2_020L), NowNext.boundaries(shared, 0).also { assertEquals(it.distinct(), it) })
        // The widget holds eight plans, so at most 16 (a leaveBy and a start each); without travel, one each.
        val many = (0 until 20).map { plan("e$it", start = 1_000L + it * 100, travel = 60) }
        assertEquals(NowNext.MAX_BOUNDARIES, NowNext.boundaries(many, 0).size)
        assertEquals(8, NowNext.boundaries((0 until 20).map { plan("e$it", start = 1_000L + it * 100) }, 0).size)
    }

    @Test
    fun currentAndFollowingEntriesAtADate() {
        val trips = mapOf(NowNextVectorFile.TRIP to NowNextTrip("Spring tour", "🗼", "#336699"))
        val plans = listOf(plan("a", start = 1_000), plan("b", start = 2_000), plan("c", start = 3_000))
        assertEquals("a", NowNextWidgetContent.of(plans, trips, 0, BRITISH)?.planId)
        assertEquals("Plan b", NowNextWidgetContent.of(plans, trips, 0, BRITISH)?.then?.planName)
        assertEquals("b", NowNextWidgetContent.of(plans, trips, 1_000, BRITISH)?.planId)
        assertNull(NowNextWidgetContent.of(plans, trips, 2_500, BRITISH)?.then)
        assertNull(NowNextWidgetContent.of(plans, trips, 3_000, BRITISH))
        assertNull(NowNextWidgetContent.of(emptyList(), trips, 0, BRITISH))
        // A plan of a trip the widget doesn't know is skipped.
        assertNull(NowNextWidgetContent.of(plans, emptyMap(), 0, BRITISH))
    }

    @Test
    fun snapshotHoldsTheNextEightWithin36Hours() {
        val now = 1_000_000L
        val plans = (0 until 10).map { plan("p$it", start = now + 100 + it * 100) } + plan("p99", start = now + 36 * 3_600 + 1)
        assertEquals((0 until 8).map { "p$it" }, ids(NowNext.snapshotPlans(plans, now)))
        assertTrue(NowNext.snapshotPlans(listOf(plan("p1", start = now + 36 * 3_600 + 1)), now).isEmpty())
        assertEquals(1, NowNext.snapshotPlans(listOf(plan("p1", start = now + 36 * 3_600)), now).size)
    }

    @Test
    fun legsAreAskedForTheNextThreeWithinTwelveHours() {
        val plans =
            listOf(
                plan("p1", start = 100),
                plan("p2", start = 200),
                plan("p3", start = 12 * 3_600 + 1),
                plan("p4", start = 300),
                plan("p5", start = 400),
            )
        assertEquals(listOf("p1", "p2", "p4"), ids(NowNext.legsWorthAsking(plans, 0)))
        assertTrue(NowNext.legsWorthAsking(listOf(plan("p3", start = 12 * 3_600 + 1)), 0).isEmpty())
        assertEquals(1, NowNext.legsWorthAsking(listOf(plan("p3", start = 12 * 3_600)), 0).size)
    }

    @Test
    fun widgetContentFollowsThePhase() {
        val trips = mapOf(NowNextVectorFile.TRIP to NowNextTrip("Spring tour", "🗼", "#336699"))
        val p = plan(start = 1_780_401_600, travel = 840) // 13:00 BST, leave 12:46Z
        val start = p.start

        fun at(now: Long) = assertNotNull(NowNextWidgetContent.of(listOf(p), trips, now, BRITISH))
        val early = at(start - 3_600)
        assertEquals(NowNext.Phase.LeaveIn(start - 840), early.phase)
        assertEquals(Instant.ofEpochSecond(start - 840), early.countdownTo)
        assertNull(early.headline)
        assertEquals("Next · Plan a · 13:00", early.caption)
        assertEquals("14 min walking", early.journey)
        assertEquals("clearlist://list?id=${NowNextVectorFile.TRIP}&stop=${NowNextVectorFile.STOP}&day=2026-06-02", early.link)
        val leaving = at(start - 100)
        assertEquals(NowNext.Phase.TimeToLeave(start), leaving.phase)
        assertEquals(Instant.ofEpochSecond(start), leaving.countdownTo)
        assertEquals("Time to leave", leaving.headline)
        val bare = assertNotNull(NowNextWidgetContent.of(listOf(plan(start = start)), trips, start - 5, BRITISH))
        assertEquals(NowNext.Phase.StartsIn(start), bare.phase)
        assertNull(bare.headline)
        assertNull(bare.journey)
    }

    // MARK: Android's ongoing notification

    @Test
    fun theOngoingNotificationFollowsTheVectors() {
        val plans = NowNextVectorFile.plans
        for (row in NowNextVectorFile.rows("moments")) {
            val now = row.getValue("now").jsonPrimitive.long
            val want = row.getValue("ongoing").jsonObject
            val got = NowNext.ongoing(plans, now)
            assertEquals(
                want
                    .getValue("show")
                    .takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.content,
                got.show?.id,
                "show at $now",
            )
            val kind =
                want
                    .getValue("phase")
                    .takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.content
            val shown = got.show
            if (kind == null) {
                assertNull(got.phase, "phase at $now")
            } else {
                assertEquals(NowNext.phase(checkNotNull(shown), now), got.phase, "phase at $now")
                assertEquals(kind, phaseKind(checkNotNull(got.phase)), "phase kind at $now")
            }
            val alarms = want.getValue("alarms").jsonObject.mapValues { it.value.jsonPrimitive.long }
            assertEquals(alarms, got.alarms, "alarms at $now")
        }
    }

    @Test
    fun theOngoingWindowIsTheFinalHourBeforeLeaveByOrStart() {
        // Leave-by 6 000 − 600 = 5 400; opens at 5 400 − 3 600 = 1 800.
        val p = listOf(plan(start = 6_000, travel = 600))
        assertNull(NowNext.ongoing(p, 1_799).show)
        assertEquals(mapOf("open" to 1_800L), NowNext.ongoing(p, 1_799).alarms)
        assertEquals("a", NowNext.ongoing(p, 1_800).show?.id) // inclusive
        assertEquals(mapOf("leave" to 5_400L, "start" to 6_000L), NowNext.ongoing(p, 1_800).alarms)
        // At leave-by the leave alarm goes and the phase moves on; at the start the next plan takes over.
        assertEquals(mapOf("start" to 6_000L), NowNext.ongoing(p, 5_400).alarms)
        assertEquals(NowNext.Phase.TimeToLeave(6_000), NowNext.ongoing(p, 5_400).phase)
        assertEquals(Ongoing(null, null, emptyMap()), NowNext.ongoing(p, 6_000))
        // Without travel the hour counts back from the start.
        val bare = listOf(plan(start = 10_000))
        assertNull(NowNext.ongoing(bare, 6_399).show)
        assertEquals(mapOf("open" to 6_400L), NowNext.ongoing(bare, 6_399).alarms)
        assertEquals(mapOf("start" to 10_000L), NowNext.ongoing(bare, 6_400).alarms)
        // It is only ever the first upcoming plan.
        val two = listOf(plan("a", start = 100_000, travel = 600), plan("b", start = 50_000))
        assertEquals("b", NowNext.ongoing(two, 46_400).show?.id)
    }

    @Test
    fun ongoingTextReadsLikeTheGapRow() {
        val trip = NowNextTrip("Spring tour", "🗼", "#336699")
        val p = plan(start = 1_780_401_600, travel = 840).copy(placeName = "Tower of London")
        val leave = p.start - 840
        assertEquals("Leave by 12:46 · 14 min walking", NowNextText.ongoingText(p, NowNext.Phase.LeaveIn(leave), trip, BRITISH))
        assertEquals("Time to leave · 14 min walking", NowNextText.ongoingText(p, NowNext.Phase.TimeToLeave(p.start), trip, BRITISH))
        assertEquals("Tower of London", NowNextText.ongoingText(p, NowNext.Phase.StartsIn(p.start), trip, BRITISH))
        assertEquals("🗼 Spring tour", NowNextText.ongoingText(p.copy(placeName = null), NowNext.Phase.StartsIn(p.start), trip, BRITISH))
        assertEquals("Time to leave", NowNextText.ongoingText(p.copy(travelMode = null), NowNext.Phase.TimeToLeave(p.start), trip, BRITISH))
    }

    private fun phaseKind(phase: NowNext.Phase): String =
        when (phase) {
            is NowNext.Phase.LeaveIn -> "leaveIn"
            is NowNext.Phase.TimeToLeave -> "timeToLeave"
            is NowNext.Phase.StartsIn -> "startsIn"
            NowNext.Phase.StartingNow -> "startingNow"
        }
}
