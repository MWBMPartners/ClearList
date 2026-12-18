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

    /** F7 §1: a place whose days the user set keeps them; the others share the rest around it. */
    @Test
    fun splitDaysShareTheRestAroundTheUsersOwnDays() {
        val first = "2027-03-01"
        val last = "2027-03-15"
        assertEquals(pairs(TripSplit.ranges(first, last, 3)), pairs(TripSplit.ranges(first, last, 3, emptyMap())))
        assertEquals(
            listOf("2027-03-01/2027-03-04", "2027-03-04/2027-03-10", "2027-03-10/2027-03-15"),
            pairs(TripSplit.ranges(first, last, 3, mapOf(0 to ("2027-03-01" to "2027-03-04")))),
        )
        assertEquals(
            listOf("2027-03-01/2027-03-06", "2027-03-06/2027-03-09", "2027-03-09/2027-03-15"),
            pairs(TripSplit.ranges(first, last, 3, mapOf(1 to ("2027-03-06" to "2027-03-09")))),
        )
        assertEquals(
            listOf("2027-03-01/2027-03-07", "2027-03-07/2027-03-12", "2027-03-12/2027-03-15"),
            pairs(TripSplit.ranges(first, last, 3, mapOf(2 to ("2027-03-12" to "2027-03-15")))),
        )
        // A place given the whole trip leaves the others its last day.
        assertEquals(
            listOf("2027-03-01/2027-03-15", "2027-03-15/2027-03-15", "2027-03-15/2027-03-15"),
            pairs(TripSplit.ranges(first, last, 3, mapOf(0 to (first to last)))),
        )
        assertTrue(TripSplit.ranges(first, "March", 2, emptyMap()).isEmpty())
    }
}
