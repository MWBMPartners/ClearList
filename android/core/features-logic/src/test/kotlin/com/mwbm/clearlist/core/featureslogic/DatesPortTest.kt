package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS cases about dates and the trip day: `TripViewModelTests` (late lookup, the pin line, writing only the changed slots) and
 * `ShareSeedTests.liveEventShowsUntilTheCelebrationEnds`, under iOS's names.
 */
class DatesPortTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val london = ZoneId.of("Europe/London")
    private val days = listOf("2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04")

    private fun at(
        day: String,
        minute: Int,
    ): Instant = checkNotNull(TripTime.instant(day, minute, london))

    private fun added(text: String): ListItem {
        val draft = assertNotNull(PlanTextParser.parse(text, gb))
        return assertNotNull(TripPlanEdits.addPlan(draft, null, null, emptyList(), days, london)).plan
    }

    @Test
    fun theLateLookupNeverOverwritesThePersonsOwnPick() {
        val plan = added("Lunch @ Dishoom")
        assertEquals("📍 Dishoom", plan.notes)
        val mine = Place("Dishoom Covent Garden", null, 51.5, -0.12)
        val picked = plan.copy(place = mine, notes = null)
        val after = TripPlanEdits.applyLateLookup(picked, Place("Dishoom Shoreditch", null, 51.52, -0.08), "Dishoom")
        assertEquals(mine, after.place, "a place picked meanwhile stays")
        val other = added("Tea @ Fortnum")
        val found = TripPlanEdits.applyLateLookup(other, Place("Fortnum & Mason", null, 51.5, -0.14), "Fortnum")
        assertTrue(found.place?.name == "Fortnum & Mason" && found.notes == null)
    }

    @Test
    fun onlyThePinLineGoesWhenAPlaceArrives() {
        assertNull(TripPlanEdits.removingPlaceLine("📍 Dishoom"))
        assertEquals("Book a table", TripPlanEdits.removingPlaceLine("📍 Dishoom\nBook a table"))
        assertEquals("Book a table", TripPlanEdits.removingPlaceLine("Book a table"))
        assertEquals("📍 Dishoom\nmine", TripPlanEdits.removingPlaceLine("📍 Dishoom\nmine", query = "Other"))
        assertNull(TripPlanEdits.removingPlaceLine(null))
    }

    /**
     * A write names the slots that changed and touches only those: a plan whose start has a sub-second part (older data) survives a
     * write that doesn't name it. Android's writes are [TripPlanEdits.normalize] (an order that moved) and [TripPlanEdits.reflow] (times
     * pushed), each of which writes only what moved.
     */
    @Test
    fun writingTouchesOnlyTheChangedSlots() {
        val day = "2026-06-02"
        val fractional = at(day, 600).plusMillis(400)
        val a = ListItem(name = "A", sortOrder = 0, dayDate = day, startAt = fractional, durationMinutes = 60)
        val b = ListItem(name = "B", sortOrder = 7, dayDate = day, startAt = at(day, 720), durationMinutes = 60)
        // The order of B moved (a gap closes): only B is written.
        val normalised = TripPlanEdits.normalize(listOf(a, b), day)
        assertEquals(
            fractional,
            normalised.first { it.id == a.id }.startAt,
            "an unchanged plan isn't rewritten (nor truncated to whole seconds)",
        )
        assertEquals(1, normalised.first { it.id == b.id }.sortOrder)
        assertEquals(at(day, 720), normalised.first { it.id == b.id }.startAt)

        // B's time changed and pushes C: A, earlier, keeps its stored start.
        val c = ListItem(name = "C", sortOrder = 2, dayDate = day, startAt = at(day, 750), durationMinutes = 60)
        val pushed = TripPlanEdits.reflow(listOf(a, b.copy(sortOrder = 1), c), day, b.id, null, london, true).items
        assertEquals(fractional, pushed.first { it.id == a.id }.startAt)
        assertEquals(at(day, 780), pushed.first { it.id == c.id }.startAt, "C starts when B ends")
        assertEquals(at(day, 720), pushed.first { it.id == b.id }.startAt)
    }

    /** iOS `ClearList.liveEvent(at:)`: the event shows while its countdown still does, until the celebration ends (Android: the widget's [WidgetCountdown]). */
    @Test
    fun liveEventShowsUntilTheCelebrationEnds() {
        val event = Instant.ofEpochSecond(1_800_000_000)
        assertNotNull(WidgetCountdown.of(event, event.minusSeconds(1), london))
        assertEquals(WidgetCountdown.ItsTime, WidgetCountdown.of(event, event.plusSeconds(3_599), london))
        assertNull(WidgetCountdown.of(event, event.plusSeconds(3_600), london))
        assertNull(WidgetCountdown.of(null, event, london))
    }
}
