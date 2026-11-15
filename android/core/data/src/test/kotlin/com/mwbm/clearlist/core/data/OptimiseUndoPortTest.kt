package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.DayOptimise
import com.mwbm.clearlist.core.featureslogic.OptimisePair
import com.mwbm.clearlist.core.featureslogic.OptimisePlan
import com.mwbm.clearlist.core.featureslogic.TravelEstimate
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * iOS `TravelMatrixTests.undoOnAnotherStopDoesNothing` (ClearlistTests/TravelMatrixTests.swift:539): Undo carries the stop it applied to.
 * iOS passes the undo and the stop it is used on, and refuses a stop that isn't its own; Android's [OptimiseUndo] names its stop and
 * the view model reads that stop's items ([OptimiseEdits.undo] takes those), so another stop's plans, which the undo has no sort
 * orders for, are left as they are.
 */
class OptimiseUndoPortTest {
    private val day = "2026-06-02"
    private val zone = ZoneId.of("Europe/London")

    private fun plan(
        n: Int,
        name: String,
        order: Int,
        lat: Double,
        lng: Double,
        minute: Int? = null,
    ) = ListItem(
        id = UUID.fromString("00000000-0000-4000-8000-00000000000$n"),
        name = name,
        sortOrder = order,
        dayDate = day,
        startAt = minute?.let { TripTime.instant(day, it, zone) },
        durationMinutes = minute?.let { 60 },
        place = Place(name, "London", lat, lng, null, "Europe/London"),
    )

    @Test
    fun undoOnAnotherStopDoesNothing() {
        val stopId = UUID.fromString("00000000-0000-4000-8000-0000000000a0")
        val items =
            listOf(
                plan(1, "Hotel breakfast", 0, 51.5117, -0.124, minute = 480),
                plan(2, "Tate Modern", 1, 51.5076, -0.0994),
                plan(3, "Natural History Museum", 2, 51.4967, -0.1764),
                plan(4, "St Paul's Cathedral", 3, 51.5138, -0.0984),
            )
        val plans = OptimiseEdits.plans(items, day, TravelMode.WALK)
        val run = MatrixRun(plans, DayOptimise.solve(plans, estimates(plans)), usesEstimates = true, allEstimated = true, calls = 0)
        val applied = assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(run, stopId, day, items, TravelMode.WALK))
        assertTrue(applied.written.isNotEmpty(), "Apply changed the order")

        // Another stop's plans (other ids) are not this undo's: nothing is written and nothing moves.
        val other =
            listOf(
                plan(5, "Louvre", 0, 48.86, 2.33),
                plan(6, "Orsay", 1, 48.86, 2.32),
            )
        val (restored, written) = OptimiseEdits.undo(applied.undo, other)
        assertTrue(written.isEmpty())
        assertEquals(other, restored, "Left as they were")
    }

    /** The straight-line estimates, as TravelMatrixTest has them (what a signed-out person sees). */
    private fun estimates(plans: List<OptimisePlan>): Map<OptimisePair, Long> =
        DayOptimise.neededPairs(plans).associateWith { pair ->
            val from = plans.first { it.id == pair.from }
            TravelEstimate.seconds(checkNotNull(from.point), checkNotNull(plans.first { it.id == pair.to }.point), from.mode)
        }
}
