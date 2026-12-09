package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ports of iOS TripSplitTests (ClearlistTests/DateRangeTests.swift, same names): New List's places share the trip's days
 * (F5 §1, docs/plans/designs/F5-trip-setup.md).
 */
class TripSplitTest {
    private fun pairs(ranges: List<Pair<String, String>>): List<String> = ranges.map { "${it.first}/${it.second}" }

    @Test
    fun splitDaysShareTheTravelDays() {
        assertEquals(
            listOf("2027-03-01/2027-03-08", "2027-03-08/2027-03-15"),
            pairs(TripSplit.ranges("2027-03-01", "2027-03-15", 2)),
        )
        assertEquals(listOf("2027-03-01/2027-03-15"), pairs(TripSplit.ranges("2027-03-01", "2027-03-15", 1)))
        // Across a month end: 28 February to 6 March over three places.
        assertEquals(
            listOf("2027-02-28/2027-03-02", "2027-03-02/2027-03-04", "2027-03-04/2027-03-06"),
            pairs(TripSplit.ranges("2027-02-28", "2027-03-06", 3)),
        )
        assertTrue(TripSplit.ranges("2027-03-01", "2027-03-15", 0).isEmpty())
        assertTrue(TripSplit.ranges("March", "2027-03-15", 2).isEmpty())
    }

    @Test
    fun splitDaysGiveTheSpareDayToTheEarlierStops() {
        assertEquals(
            listOf("2027-03-01/2027-03-08", "2027-03-08/2027-03-14"),
            pairs(TripSplit.ranges("2027-03-01", "2027-03-14", 2)),
        )
        assertEquals(
            listOf("2027-03-01/2027-03-04", "2027-03-04/2027-03-07", "2027-03-07/2027-03-10"),
            pairs(TripSplit.ranges("2027-03-01", "2027-03-10", 3)),
        )
        assertEquals(
            listOf("2027-03-01/2027-03-04", "2027-03-04/2027-03-07", "2027-03-07/2027-03-09"),
            pairs(TripSplit.ranges("2027-03-01", "2027-03-09", 3)),
        )
    }

    @Test
    fun splitDaysPutEveryPlaceOnADayWhenThereAreMorePlacesThanDays() {
        assertEquals(
            listOf("2027-03-01/2027-03-01", "2027-03-01/2027-03-01", "2027-03-01/2027-03-01"),
            pairs(TripSplit.ranges("2027-03-01", "2027-03-01", 3)),
        )
        assertEquals(
            listOf("2027-03-01/2027-03-02", "2027-03-02/2027-03-02", "2027-03-02/2027-03-02"),
            pairs(TripSplit.ranges("2027-03-01", "2027-03-02", 3)),
        )
    }
}
