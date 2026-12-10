package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Ports of iOS TripPlanEditsSetTimeTests (ClearlistTests/TripPlanEditsSetTimeTests.swift, same names): the one rule that
 * sets a plan's time from the card, "Set Time…" and Item Details (F2 §4.1).
 */
class TripPlanEditsSetTimeTest {
    private val london = ZoneId.of("Europe/London")
    private val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
    private val day = "2026-06-02"

    private fun at(
        day: String,
        minute: Int,
    ): Instant = checkNotNull(TripTime.instant(day, minute, london))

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

    @Test
    fun aTimedPlanKeepsItsDayAndEndOffset() {
        val plan = add(PlanDraft(name = "Museum", startMinute = 600), day)
        items = items.map { if (it.id == plan.id) it.copy(endAt = at(day, 690)) else it }
        items = TripPlanEdits.setTime(items, plan.id, 14 * 60, london, enabled = true)
        assertEquals(day, item(plan).dayDate)
        assertEquals(at(day, 840), item(plan).startAt)
        assertEquals(at(day, 930), item(plan).endAt)
    }

    @Test
    fun aTimedPlanReflowsLaterPlans() {
        val x = add(PlanDraft(name = "X", startMinute = 540, durationMinutes = 60), day)
        val y = add(PlanDraft(name = "Y", startMinute = 660, durationMinutes = 60), day)
        // X moves to 10:30 for an hour; Y (11:00) now starts inside it, so it moves to 11:30.
        items = TripPlanEdits.setTime(items, x.id, 630, london, enabled = true)
        assertEquals(at(day, 630), item(x).startAt)
        assertEquals(at(day, 690), item(y).startAt)
        assertEquals(listOf("X", "Y"), TripPlanEdits.plans(items, day).map { it.name })
    }

    @Test
    fun anUntimedPlanStartsOnItsDay() {
        val plan = add(PlanDraft(name = "Gelato"), day)
        items = TripPlanEdits.setTime(items, plan.id, 15 * 60, london, enabled = true, anchorDay = "2026-06-01")
        assertEquals(at(day, 900), item(plan).startAt)
        assertNull(item(plan).endAt)
        // In Ideas the time is remembered on the anchor day.
        val idea = add(PlanDraft(name = "Opera"), null)
        items = TripPlanEdits.setTime(items, idea.id, 20 * 60, london, enabled = true, anchorDay = "2026-06-01")
        assertNull(item(idea).dayDate)
        assertEquals(at("2026-06-01", 1200), item(idea).startAt)
        // Without an anchor an idea has nowhere to keep the time.
        val other = add(PlanDraft(name = "Walk"), null)
        items = TripPlanEdits.setTime(items, other.id, 600, london, enabled = true)
        assertNull(item(other).startAt)
    }

    @Test
    fun nilClearsAllThreeAndNormalises() {
        val a = add(PlanDraft(name = "A", startMinute = 600, durationMinutes = 90), day)
        val b = add(PlanDraft(name = "B", startMinute = 540), day)
        items = items.map { if (it.id == b.id) it.copy(endAt = at(day, 570)) else it }
        items = TripPlanEdits.setTime(items, a.id, null, london, enabled = true)
        assertNull(item(a).startAt)
        assertNull(item(a).endAt)
        assertNull(item(a).durationMinutes)
        assertEquals(day, item(a).dayDate)
        // The day's order is normalised: sort orders are 0…n−1 again.
        assertEquals(listOf(0, 1), TripPlanEdits.plans(items, day).map { it.sortOrder }.sorted())
        // An unknown id changes nothing.
        assertEquals(items, TripPlanEdits.setTime(items, java.util.UUID.randomUUID(), 600, london, enabled = true))
    }
}
