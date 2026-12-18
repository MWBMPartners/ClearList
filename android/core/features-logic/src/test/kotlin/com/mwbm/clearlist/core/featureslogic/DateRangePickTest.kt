package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS DateRangePickTests (ClearlistTests/DateRangeTests.swift, same names): the range calendar's two taps
 * (F2 §4.3).
 */
class DateRangePickTest {
    @Test
    fun firstTapStarts() {
        val pick = DateRangePick().tap("2026-06-03")
        assertEquals(DateRangePick("2026-06-03", null), pick)
        assertTrue(pick.awaitingLast)
    }

    @Test
    fun anEarlierDayMovesTheStart() {
        assertEquals(DateRangePick("2026-06-01", null), DateRangePick("2026-06-03", null).tap("2026-06-01"))
    }

    @Test
    fun theSameDayMakesOneDay() {
        val pick = DateRangePick("2026-06-03", null).tap("2026-06-03")
        assertEquals(DateRangePick("2026-06-03", "2026-06-03"), pick)
        assertFalse(pick.awaitingLast)
        assertEquals("2026-06-03" to "2026-06-03", pick.saved)
        assertEquals(1, pick.dayCount)
    }

    @Test
    fun aLaterDayEndsTheRange() {
        val pick = DateRangePick("2026-06-03", null).tap("2026-06-06")
        assertEquals(DateRangePick("2026-06-03", "2026-06-06"), pick)
        assertEquals(4, pick.dayCount)
        assertTrue(pick.contains("2026-06-03"))
        assertTrue(pick.contains("2026-06-04"))
        assertTrue(pick.contains("2026-06-06"))
        assertFalse(pick.contains("2026-06-02"))
        assertFalse(pick.contains("2026-06-07"))
        // Across a month and a year.
        assertEquals(3, DateRangePick("2026-12-31", null).tap("2027-01-02").dayCount)
    }

    @Test
    fun aTapAfterAWholeRangeStartsAgain() {
        val range = DateRangePick("2026-06-03", "2026-06-06")
        assertEquals(DateRangePick("2026-06-10", null), range.tap("2026-06-10"))
        assertEquals(DateRangePick("2026-06-01", null), range.tap("2026-06-01"))
        assertEquals(DateRangePick("2026-06-04", null), range.tap("2026-06-04"))
    }

    /** F5 §2 (docs/plans/designs/F5-trip-setup.md): Add Stop's and Add Stay's proposal keeps its first day. */
    @Test
    fun aProposalTakesALaterDayAsItsLastDay() {
        val proposal = DateRangePick("2027-03-01", "2027-03-15", proposed = true)
        assertEquals(DateRangePick("2027-03-01", "2027-03-08"), proposal.tap("2027-03-08"))
        assertEquals(DateRangePick("2027-03-01", "2027-03-20"), proposal.tap("2027-03-20"))
        // A proposal with only its first day (a one-day stop) takes a later day the same way.
        assertEquals(DateRangePick("2027-03-01", "2027-03-02"), DateRangePick("2027-03-01", null, proposed = true).tap("2027-03-02"))
        // Once tapped it is an ordinary range: the next tap starts again.
        assertEquals(DateRangePick("2027-03-10", null), proposal.tap("2027-03-08").tap("2027-03-10"))
    }

    @Test
    fun aProposalStartsAgainOnItsFirstDayOrEarlier() {
        val proposal = DateRangePick("2027-03-08", "2027-03-15", proposed = true)
        assertEquals(DateRangePick("2027-03-08", null), proposal.tap("2027-03-08"))
        assertEquals(DateRangePick("2027-03-05", null), proposal.tap("2027-03-05"))
        assertEquals("2027-03-08" to "2027-03-15", proposal.saved)
        assertFalse(proposal.awaitingLast)
    }

    @Test
    fun anUnsetLastDaySavesAsTheFirst() {
        assertEquals("2026-06-03" to "2026-06-03", DateRangePick("2026-06-03", null).saved)
        assertEquals(1, DateRangePick("2026-06-03", null).dayCount)
        assertTrue(DateRangePick("2026-06-03", null).contains("2026-06-03"))
        assertNull(DateRangePick().saved)
        assertNull(DateRangePick().dayCount)
        assertFalse(DateRangePick().contains("2026-06-03"))
        assertFalse(DateRangePick().awaitingLast)
    }

    @Test
    fun theLastDayStaysWithinTheDayLimit() {
        val pick = DateRangePick("2026-06-01", null)
        // 1 June to 31 August is 92 days, a stop's most; 1 September would be the 93rd.
        assertTrue(pick.canTap("2026-08-31"))
        assertEquals(TripTime.DAY_LIMIT, pick.tap("2026-08-31").dayCount)
        assertFalse(pick.canTap("2026-09-01"))
        // A day before the first is a new first day; with a whole range, or nothing, every day starts one.
        assertTrue(pick.canTap("2025-01-01"))
        assertTrue(DateRangePick("2026-06-01", "2026-06-02").canTap("2027-06-01"))
        assertTrue(DateRangePick().canTap("2027-06-01"))
    }
}
