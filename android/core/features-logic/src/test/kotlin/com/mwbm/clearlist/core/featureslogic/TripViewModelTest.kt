package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS TripViewModelTests (ClearlistTests/TripViewModelTests.swift): the words and small rules behind the trip
 * screens, pinned for en_GB. They run on ART through `:compat:device` too.
 */
class TripViewModelTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val london = ZoneId.of("Europe/London")
    private val sunny = TripText.DayWeather("Clear", "sun.max.fill", "22°")

    private fun at(
        day: String,
        minute: Int,
        zone: ZoneId = london,
    ): Instant = checkNotNull(TripTime.instant(day, minute, zone))

    @Test
    fun `day headers read day date and weather`() {
        assertEquals("Day 2 · Tue 2 Jun", TripText.dayTitle(2, "2026-06-02", gb))
        assertEquals("Day 7 · Sun 7 Jun", TripText.dayTitle(7, "2026-06-07", gb))
        assertEquals("Day 2, Sunday 7 June, Clear, high 22°", TripText.dayHeaderLabel(2, "2026-06-07", sunny, gb))
        assertEquals("Day 2, Sunday 7 June", TripText.dayHeaderLabel(2, "2026-06-07", null, gb))
        assertEquals("Mon 1 – Tue 9 Jun", TripText.dayRange("2026-06-01", "2026-06-09", gb))
        assertEquals("Sat 30 May – Tue 2 Jun", TripText.dayRange("2026-05-30", "2026-06-02", gb))
        assertEquals("Mon 1 Jun", TripText.dayRange("2026-06-01", null, gb))
    }

    @Test
    fun `chip labels read the whole day`() {
        assertEquals("Sunday 7 June, Clear, high 22°", TripText.dayLabel("2026-06-07", sunny, gb))
        assertEquals("Sunday 7 June", TripText.dayLabel("2026-06-07", null, gb))
        assertEquals("Sun", TripText.weekday("2026-06-07", gb))
        assertEquals("7", TripText.dayOfMonth("2026-06-07", gb))
        assertEquals("2 Jun", TripText.shortDate("2026-06-02", gb))
    }

    @Test
    fun `plan labels join time place booking and cost`() {
        val start = at("2026-06-02", 630)
        val end = at("2026-06-02", 720)

        fun label(
            end: Instant? = null,
            duration: Int? = null,
            done: Boolean = false,
            crossed: Boolean = false,
        ) = TripText.planLabel(
            "British Museum",
            start,
            end,
            duration,
            london,
            "Great Russell Street",
            "ABC123",
            2400,
            "GBP",
            done,
            crossed,
            gb,
        )
        assertEquals("10:30 to 12:00, British Museum, Great Russell Street, booking ABC123, £24.00", label(end = end))
        assertEquals(
            "10:30, 1 h 30 min, British Museum, Great Russell Street, booking ABC123, £24.00, done",
            label(duration = 90, done = true),
        )
        assertTrue(label(crossed = true).endsWith(", crossed out"))
        assertEquals("Walk", TripText.planLabel("Walk", null, null, null, london, null, null, null, null, false, false, gb))
        assertEquals("10:30–12:00", TripText.planTime(start, end, null, london, gb))
        assertEquals("10:30 · 1 h 30 min", TripText.planTime(start, null, 90, london, gb))
        assertEquals("10:30", TripText.planTime(start, null, null, london, gb))
        assertEquals("British Museum · Ref ABC123 · £24.00", TripText.planDetails("British Museum", "ABC123", 2400, "GBP", gb))
        assertEquals("2 h", TripText.duration(120))
        assertEquals("45 min", TripText.duration(45))
        assertTrue(TripText.planCount(0) == "No plans yet" && TripText.planCount(1) == "1 plan" && TripText.planCount(12) == "12 plans")
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals("18:30 your time", TripText.yourTime(start, london, tokyo, gb))
        assertNull(TripText.yourTime(start, london, london, gb))
    }

    @Test
    fun `plan overlap notes name the previous plan`() {
        fun plan(
            id: String,
            start: Long,
            end: Long,
            crossed: Boolean = false,
        ) = DayRowPlan(id, id, start, end, crossed)
        val r6 = listOf(plan("X", 9 * 3600, 10 * 3600), plan("Y", 10 * 3600, 11 * 3600), plan("P", 10 * 3600 + 1800, 11 * 3600 + 1800))
        assertEquals(mapOf("P" to "Overlaps Y"), TripDayRows.overlaps(r6))
        val r12 = listOf(plan("A", 22 * 3600 + 1800, 24 * 3600 + 1800), plan("B", 23 * 3600 + 1800, 24 * 3600))
        assertEquals(mapOf("B" to "Overlaps A"), TripDayRows.overlaps(r12))
        val crossed = listOf(plan("A", 0, 7200), plan("B", 3600, 5400, crossed = true), plan("C", 7200, 9000))
        assertTrue(TripDayRows.overlaps(crossed).isEmpty())
    }

    @Test
    fun `add bar targets the selected day or ideas`() {
        val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
        assertEquals("2026-06-02", TripAddBar.targetDay("2026-06-02", days, false))
        assertNull(TripAddBar.targetDay("2026-06-02", days, true))
        assertEquals("2026-06-01", TripAddBar.targetDay(null, days, false))
        assertEquals("2026-06-01", TripAddBar.targetDay("2026-06-09", days, false))
        assertNull(TripAddBar.targetDay(null, emptyList(), false))
        assertEquals("Add a plan to 2 Jun…", TripAddBar.placeholder("2026-06-02", days, false, gb))
        assertEquals("Add an idea…", TripAddBar.placeholder("2026-06-02", days, true, gb))
        assertEquals("Add an idea…", TripAddBar.placeholder(null, emptyList(), false, gb))
    }

    @Test
    fun `free time shows from fifteen minutes`() {
        fun plan(
            id: String,
            start: Long,
            end: Long,
        ) = DayRowPlan(id, id, start, end)
        val plans =
            listOf(
                plan("A", 36_000, 43_200),
                plan("B", 43_200 + 14 * 60, 50_000),
                plan("C", 50_000 + 15 * 60, 52_000),
                plan("D", 52_000 + 90 * 60, 60_000),
            )
        assertEquals(mapOf("B" to 15, "C" to 90), TripDayRows.freeTime(plans))
        assertEquals("1 h 30 min free", TripText.duration(90) + " free")
    }

    @Test
    fun `owner only controls hide for members`() {
        val owner = TripAccess(true, "owner")
        val personal = TripAccess(false, null)
        val editor = TripAccess(true, "editor")
        val viewer = TripAccess(true, "viewer")
        for (access in listOf(owner, personal)) {
            assertTrue(access.showsAddStop && access.showsStopMenu && access.canEdit && !access.showsOwnerOnlyNote)
        }
        assertTrue(!editor.showsAddStop && editor.showsOwnerOnlyNote && editor.canEdit && editor.allowsDrag && editor.showsAddBar)
        assertTrue(!viewer.showsAddStop && viewer.showsOwnerOnlyNote && !viewer.canEdit && !viewer.allowsDrag && !viewer.showsAddBar)
    }

    @Test
    fun `countdown targets the first plan or midnight`() {
        val first = "2026-06-01"
        val nine = at(first, 540)
        val eleven = at(first, 660)
        assertEquals(nine, TripCountdown.target(first, listOf(eleven, nine), london))
        assertEquals(at(first, 0), TripCountdown.target(first, emptyList(), london))
        assertNull(TripCountdown.target(null, listOf(nine), london))
        val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
        assertEquals(TripCountdown.Phase.Before(nine), TripCountdown.phase(nine, days, "2026-05-30", at("2026-05-30", 600)))
        assertEquals(TripCountdown.Phase.During(2, 3), TripCountdown.phase(nine, days, "2026-06-02", at("2026-06-02", 600)))
        assertEquals(TripCountdown.Phase.After, TripCountdown.phase(nine, days, "2026-06-04", at("2026-06-04", 600)))
        assertEquals(TripCountdown.Phase.After, TripCountdown.phase(null, emptyList(), "2026-06-02", at("2026-05-30", 600)))
    }

    @Test
    fun `now and next read the day`() {
        fun plan(
            id: String,
            start: Int,
            end: Int?,
            crossed: Boolean = false,
        ) = TimedPlan(id, id, at("2026-06-02", start), end?.let { at("2026-06-02", it) }, crossed)
        val plans = listOf(plan("Museum", 630, 720), plan("Lunch", 780, 840), plan("Dinner", 1140, 1140), plan("Struck", 700, 760, true))
        val during = TripNowNext.compute(plans, at("2026-06-02", 660))
        assertTrue(during.current?.id == "Museum" && during.next?.id == "Lunch")
        assertEquals("Now · Museum · until 12:00", TripNowNext.nowLine(during.current, london, gb))
        assertEquals("Next · Lunch · 13:00", TripNowNext.nextLine(during.next, london, gb))
        val gap = TripNowNext.compute(plans, at("2026-06-02", 720))
        assertTrue(gap.current == null && gap.next?.id == "Lunch")
        val dinner = TripNowNext.compute(plans, at("2026-06-02", 1140))
        assertTrue(dinner.current == null && dinner.next == null)
        assertEquals("Museum", TripNowNext.compute(plans, at("2026-06-02", 60)).next?.id)
    }

    /** F4 §2: Directions on the Now and next card go to the "Next" plan's place, with the leg's mode. */
    @Test
    fun `directions go to where the next plan is`() {
        fun plan(
            id: String,
            start: Int,
            end: Int,
        ) = TimedPlan(id, id, at("2026-06-02", start), at("2026-06-02", end))
        val museum = TravelPoint(51.5194, -0.127)
        val dishoom = TravelPoint(51.5128, -0.1269)
        val plans = listOf(plan("A1B2", 630, 720), plan("C3D4", 780, 840), plan("E5F6", 900, 960))
        // The map's pins: lowercase ids; lunch is reached by transit, the Tower has no place.
        val pins =
            DayMap.pins(
                listOf(
                    DayMapPlan("a1b2", "Museum", museum, null, checked = false, crossedOut = false, travelModeToNext = "transit"),
                    DayMapPlan("c3d4", "Lunch", dishoom, null, checked = false, crossedOut = false, travelModeToNext = null),
                    DayMapPlan("e5f6", "Tower", null, null, checked = false, crossedOut = false, travelModeToNext = null),
                ),
                TravelMode.WALK,
            )
        // Under way at the museum: lunch is next, by transit; its uppercase id finds the lowercase pin.
        val lunch = TripNowNext.directions(TripNowNext.compute(plans, at("2026-06-02", 660)), pins)
        assertEquals("c3d4", lunch?.id)
        assertEquals(dishoom, lunch?.point)
        assertEquals(TravelMode.TRANSIT, lunch?.modeIn)
        // Before the day: the museum, by the default.
        assertEquals(TravelMode.WALK, TripNowNext.directions(TripNowNext.compute(plans, at("2026-06-02", 60)), pins)?.modeIn)
        // At lunch: the Tower is next and has no place.
        assertNull(TripNowNext.directions(TripNowNext.compute(plans, at("2026-06-02", 800)), pins))
        // After the day: nothing is next.
        assertNull(TripNowNext.directions(TripNowNext.compute(plans, at("2026-06-02", 1000)), pins))
    }

    @Test
    fun `plan drag payloads are lowercase strings`() {
        val id = UUID.randomUUID()
        assertEquals("clearlist-plan:" + id.toString().lowercase(), PlanDrag.payload(id))
        assertEquals(id, PlanDrag.plan(PlanDrag.payload(id)))
        assertNull(PlanDrag.plan("something else"))
        assertFalse(PlanDrag.plan("clearlist-plan:1-1-1-1-1") != null)
    }

    @Test
    fun `costs parse as whole minor units`() {
        assertEquals(2400L, MinorUnitsText.parseExact("24", "GBP", gb))
        assertEquals(2450L, MinorUnitsText.parseExact("24.5", "GBP", gb))
        assertEquals(7L, MinorUnitsText.parseExact("0.07", "GBP", gb))
        assertNull(MinorUnitsText.parseExact("24.123", "GBP", gb))
        assertEquals(1500L, MinorUnitsText.parseExact("1500", "JPY", gb))
        assertNull(MinorUnitsText.parseExact("1.5", "JPY", gb))
        assertEquals(1234L, MinorUnitsText.parseExact("1.234", "KWD", gb))
        assertNull(MinorUnitsText.parseExact("abc", "GBP", gb))
        assertNull(MinorUnitsText.parseExact("-3", "GBP", gb))
        assertEquals("24.50", MinorUnitsText.plain(2450, "GBP", gb))
        assertEquals("0.07", MinorUnitsText.plain(7, "GBP", gb))
        assertEquals("1500", MinorUnitsText.plain(1500, "JPY", gb))
        // The reader's decimal separator, as on iOS: a German phone types "24,5".
        assertEquals(2450L, MinorUnitsText.parseExact("24,5", "EUR", Locale.GERMANY))
        assertEquals("24,50", MinorUnitsText.plain(2450, "EUR", Locale.GERMANY))
    }
}
