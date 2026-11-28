package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** Port of iOS TravelModeTests (TravelTests.swift): the mode is the earlier plan's own field, with the default as fallback. */
class TravelModeTest {
    @Test
    fun theModeIsStoredOnTheEarlierPlanAndFallsBackToTheDefault() {
        val a = ListItem(id = UUID.randomUUID(), name = "A", place = Place("A", null, 51.5, -0.1, null, null))
        val b = ListItem(id = UUID.randomUUID(), name = "B", place = Place("B", null, 51.6, -0.2, null, null))
        assertEquals(TravelMode.WALK, TravelMode.effective(a.travelModeToNext, TravelMode.WALK))
        val withMode = a.copy(travelModeToNext = TravelMode.TRANSIT.raw)
        assertEquals(TravelMode.TRANSIT, TravelMode.effective(withMode.travelModeToNext, TravelMode.WALK))
        // The stored word passes the wire rule, so it syncs.
        assertEquals("transit", ServerBounds.travelMode(withMode.travelModeToNext))
        assertEquals(TravelPoint(51.5, -0.1), TripPlanEdits.travelPlan(a).point)
        assertEquals(1, TravelGaps.pairs(listOf(a, b).map(TripPlanEdits::travelPlan)).size)
        val crossed = b.copy(crossedOutAt = Instant.parse("2026-11-12T00:00:00Z"))
        assertEquals(emptyList(), TravelGaps.pairs(listOf(a, crossed).map(TripPlanEdits::travelPlan)))
    }
}
