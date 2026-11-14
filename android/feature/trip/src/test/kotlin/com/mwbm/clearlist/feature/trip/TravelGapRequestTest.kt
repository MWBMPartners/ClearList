package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.TravelGaps
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

/**
 * Ports of the `"none"` gap cases of iOS TripZoneScreenTests (M9b T7a: `theNoneGapShowsNoTravelTimeAndMakesNoRequest`,
 * `aGapNeedsBothPlacesAndTheNoneWordDrawsNoPair`): what a gap row asks the travel store for.
 */
class TravelGapRequestTest {
    private val london = ZoneId.of("Europe/London")
    private val a = Place("A", null, 51.5, -0.12, null, "Europe/London")
    private val b = Place("B", null, 51.51, -0.1, null, "Europe/London")

    private fun plan(
        name: String,
        at: Place?,
        mode: String? = null,
    ) = ListItem(name = name, place = at, travelModeToNext = mode)

    @Test
    fun theNoneGapShowsNoTravelTimeAndMakesNoRequest() {
        val flight = plan("Flight to Tokyo", a, TravelMode.NO_GAP)
        val arrival = plan("Arrive at Haneda", b)
        for (mode in TravelMode.entries) assertNull("$mode", travelRequest(flight, arrival, mode, london))
        // The same pair as a walk does ask.
        val walk = plan("Lunch", a, "walk")
        assertNotNull(travelRequest(walk, arrival, TravelMode.WALK, london))
        assertEquals(TravelMode.DRIVE, travelRequest(plan("Lunch", a), arrival, TravelMode.DRIVE, london)?.mode)
    }

    @Test
    fun aGapNeedsBothPlacesAndTheNoneWordDrawsNoPair() {
        assertNull(travelRequest(plan("A", a), plan("B", null), TravelMode.WALK, london))
        assertNull(travelRequest(plan("A", null), plan("B", b), TravelMode.WALK, london))
        val plans = listOf(plan("Flight", a, TravelMode.NO_GAP), plan("Arrive", b), plan("Hotel", a))
        val pairs = TravelGaps.pairs(plans.map(TripPlanEdits::travelPlan))
        assertEquals("only the pair after Arrive remains", listOf(plans[1].id.toString()), pairs.map { it.from })
    }

    /** Now and next and the leave reminders (M9a) ask `TravelRequests.gap`, which must be the row's request: none for a `"none"` gap. */
    @Test
    fun theSharedGapRequestIsTheRowsOwn() {
        val flight = plan("Flight to Tokyo", a, TravelMode.NO_GAP)
        val arrival = plan("Arrive at Haneda", b)
        for (mode in TravelMode.entries) assertNull("$mode", TravelRequests.gap(flight, arrival, london, mode))
        for (raw in listOf(null, "walk", "drive", "transit")) {
            val from = plan("Lunch", a, raw)
            for (default in TravelMode.entries) {
                val mode = TravelMode.effective(raw, default)
                val row = travelRequest(from, arrival, mode, london)
                assertEquals("$raw/$default", row, TravelRequests.gap(from, arrival, london, default))
            }
        }
    }
}
