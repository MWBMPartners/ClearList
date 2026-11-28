package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS TripPlanEditsTests (ClearlistTests/TripViewModelTests.swift:150-253): the edits the trip screens make. */
class TripPlanEditsTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val london = ZoneId.of("Europe/London")
    private val days = listOf("2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04")

    private fun at(
        day: String,
        minute: Int,
    ): Instant = checkNotNull(TripTime.instant(day, minute, london))

    private val stop =
        ClearList(
            name = "London",
            emoji = "🧭",
            layout = TripLayout.ITINERARY,
            eventDate = TripTime.noon("2026-06-01", london),
            eventEndDate = TripTime.noon("2026-06-04", london),
        )

    /** The stop's items as the screens would hold them. */
    private var items = emptyList<ListItem>()

    private fun add(
        draft: PlanDraft,
        day: String?,
    ): ListItem {
        val added = checkNotNull(TripPlanEdits.addPlan(draft, null, day, items, days, london))
        items = added.items
        return added.plan
    }

    private fun item(plan: ListItem) = items.first { it.id == plan.id }

    private fun names(day: String) = TripPlanEdits.plans(items, day).map { it.name }

    @Test
    fun `the add bar parses a timed plan into the day`() {
        val draft = checkNotNull(PlanTextParser.parse("10:30-12:00 Tower of London @ Tower Hill", gb))
        val plan = add(draft, "2026-06-02")
        assertEquals("Tower of London", plan.name)
        assertEquals("2026-06-02", plan.dayDate)
        assertEquals(at("2026-06-02", 630), plan.startAt)
        assertEquals(90, plan.durationMinutes)
        assertEquals("📍 Tower Hill", plan.notes)
        assertEquals(1, TripPlanEdits.plans(items, "2026-06-02").size)
        assertNull(TripPlanEdits.addPlan(PlanDraft(name = "  "), null, null, items, days, london))
    }

    @Test
    fun `an idea remembers a time and keeps it when moved to a day`() {
        val idea = add(PlanDraft(name = "Dinner", startMinute = 1140), null)
        assertTrue(idea.dayDate == null && idea.startAt == at("2026-06-01", 1140))
        assertEquals(listOf("Dinner"), TripPlanEdits.ideas(items, days).map { it.name })
        items = TripPlanEdits.move(items, idea.id, "2026-06-03", london, true)
        assertTrue(item(idea).dayDate == "2026-06-03" && item(idea).startAt == at("2026-06-03", 1140))
        items = TripPlanEdits.move(items, idea.id, null, london, true)
        assertTrue(item(idea).dayDate == null && item(idea).startAt == at("2026-06-03", 1140))
    }

    @Test
    fun `moving onto a day reflows later plans`() {
        val day = "2026-06-02"
        val x = add(PlanDraft(name = "X", startMinute = 540, durationMinutes = 60), day)
        val y = add(PlanDraft(name = "Y", startMinute = 660, durationMinutes = 60), day)
        // R5 shape: P (10:30, 60) arrives; Y starts inside it, so it moves to 11:30.
        val p = add(PlanDraft(name = "P", startMinute = 630, durationMinutes = 60), null)
        items = TripPlanEdits.move(items, p.id, day, london, true)
        assertTrue(item(x).startAt == at(day, 540) && item(p).startAt == at(day, 630) && item(y).startAt == at(day, 690))
        assertEquals(listOf("X", "P", "Y"), names(day))
    }

    @Test
    fun `reordering takes the slot and pushes later plans`() {
        val day = "2026-06-02"
        val plans =
            listOf("A", "B", "C").mapIndexed {
                index,
                name,
                ->
                add(PlanDraft(name = name, startMinute = 600 + index * 60, durationMinutes = 60), day)
            }
        items = TripPlanEdits.reorder(items, day, plans[2].id, 0, london, true)
        assertEquals(listOf("C", "A", "B"), names(day))
        assertTrue(
            item(plans[2]).startAt == at(day, 600) && item(plans[0]).startAt == at(day, 660) && item(plans[1]).startAt == at(day, 720),
        )
    }

    @Test
    fun `shrinking the range moves plans to ideas and undo restores`() {
        val a = add(PlanDraft(name = "A"), "2026-06-01")
        val b = add(PlanDraft(name = "B"), "2026-06-02")
        val c = add(PlanDraft(name = "C"), "2026-06-04")
        val oldStart = stop.eventDate
        val oldEnd = stop.eventEndDate
        val shrunkStop =
            stop.copy(eventDate = TripTime.noon("2026-06-02", london), eventEndDate = TripTime.noon("2026-06-03", london))
        val newDays = TripTree.days(shrunkStop, listOf(shrunkStop), london)
        val shrunk = assertNotNull(TripPlanEdits.shrink(shrunkStop, items, days, newDays, oldStart, oldEnd))
        assertEquals("Moved 2 plans to Ideas", shrunk.undo.message)
        items = shrunk.items
        assertTrue(item(a).dayDate == null && item(c).dayDate == null && item(b).dayDate == "2026-06-02")
        val (restoredStop, restored) = assertNotNull(TripPlanEdits.undo(shrunk.undo, shrunkStop, items))
        items = restored
        assertTrue(item(a).dayDate == "2026-06-01" && item(c).dayDate == "2026-06-04")
        assertTrue(restoredStop.eventDate == oldStart && restoredStop.eventEndDate == oldEnd)
        // Growing moves nothing.
        assertNull(TripPlanEdits.shrink(stop, items, days, days + "2026-06-05", oldStart, oldEnd))
    }

    @Test
    fun `move earlier and later take the neighbouring slot and stop at the ends`() {
        val day = "2026-06-02"
        val plans =
            listOf("A", "B", "C").mapIndexed {
                index,
                name,
                ->
                add(PlanDraft(name = name, startMinute = 600 + index * 60, durationMinutes = 60), day)
            }
        assertTrue(!TripPlanEdits.canShift(items, plans[0].id, -1) && TripPlanEdits.canShift(items, plans[0].id, 1))
        items = TripPlanEdits.shift(items, plans[2].id, -1, london, true)
        assertEquals(listOf("A", "C", "B"), names(day))
        // At the day's end nothing moves; an idea has no neighbours.
        assertEquals(items, TripPlanEdits.shift(items, plans[1].id, 1, london, true))
        val idea = add(PlanDraft(name = "Idea"), null)
        assertEquals(items, TripPlanEdits.shift(items, idea.id, 1, london, true))
    }

    @Test
    fun `only the changed plans are written, and a late place lookup fills only a plan still without one`() {
        val day = "2026-06-02"
        val a = add(PlanDraft(name = "A", startMinute = 600, durationMinutes = 60), day)
        val b = add(PlanDraft(name = "B", startMinute = 900, durationMinutes = 60), day)
        val c = add(PlanDraft(name = "C", startMinute = 960, durationMinutes = 60), null)
        val before = items
        items = TripPlanEdits.move(items, c.id, day, london, true)
        // Nothing overlaps: A and B are as they were, to the sub-second part.
        assertEquals(before.first { it.id == a.id }, items.first { it.id == a.id })
        assertEquals(before.first { it.id == b.id }, items.first { it.id == b.id })
        val place =
            com.mwbm.clearlist.core.model
                .Place("Tower of London", "EC3N", 51.508, -0.076, null, "Europe/London")
        val noted = item(a).copy(notes = "📍 Tower\nmy own note")
        val filled = TripPlanEdits.applyLateLookup(noted, place, "Tower")
        assertEquals("Tower of London", filled.place?.name)
        assertEquals("my own note", filled.notes)
        // Picked meanwhile: the lookup changes nothing.
        val picked = noted.copy(place = place.copy(name = "Chosen"))
        assertEquals(picked, TripPlanEdits.applyLateLookup(picked, place, "Tower"))
        // Another query's line stays; only the exact line goes when a query is given.
        assertEquals("📍 Other", TripPlanEdits.removingPlaceLine("📍 Other", query = "Tower"))
        assertNull(TripPlanEdits.removingPlaceLine("📍 Tower"))
        assertNull(TripPlanEdits.removingPlaceLine(null))
    }

    @Test
    fun `changing a stop's zone keeps wall-clock times, and sub-stops that inherit it follow`() {
        val paris = ZoneId.of("Europe/Paris")
        val trip = ClearList(name = "Trip", layout = TripLayout.ITINERARY)
        val parent = stop.copy(rootListId = trip.id, parentListId = trip.id)
        val inheriting =
            ClearList(
                name = "Sub",
                layout = TripLayout.ITINERARY,
                parentListId = parent.id,
                rootListId = trip.id,
                eventDate = TripTime.noon("2026-06-02", london),
            )
        val own =
            ClearList(
                name = "Own",
                layout = TripLayout.ITINERARY,
                parentListId = parent.id,
                rootListId = trip.id,
                place =
                    com.mwbm.clearlist.core.model
                        .Place("Rome", null, 41.9, 12.5, null, "Europe/Rome"),
            )
        val lists = listOf(trip, parent, inheriting, own)
        assertEquals(listOf(inheriting.id), TripPlanEdits.inheritingDescendants(parent, lists).map { it.id })
        val plan = ListItem(name = "Dinner", startAt = at("2026-06-02", 1140), durationMinutes = 60)
        val moved = TripPlanEdits.rezone(parent, lists, mapOf(parent.id to listOf(plan)), london, paris)
        assertEquals(
            TripTime.instant("2026-06-02", 1140, paris),
            moved.items
                .getValue(parent.id)
                .single()
                .startAt,
        )
        assertEquals(TripTime.noon("2026-06-02", paris), moved.lists.single().eventDate)
    }
}
