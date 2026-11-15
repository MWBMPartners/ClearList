package com.mwbm.clearlist.core.featureslogic

import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Ports of iOS StopAgendaSelectionTests (ClearlistTests/StopAgendaSelectionTests.swift, same names): the stop screen's selection
 * (F1 §1.3, §1.4), where it opens, how it reconciles, and where the add bar's plan goes.
 */
class StopAgendaSelectionTest {
    private val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
    private val gb = Locale.UK

    @Test
    fun opensOnTodayWhenItIsOneOfTheDays() {
        assertEquals(StopAgendaSelection.Day("2026-06-02"), StopAgendaSelection.opening(days, "2026-06-02"))
    }

    @Test
    fun opensOnTheFirstDayWhenTodayIsOutOfRange() {
        assertEquals(StopAgendaSelection.Day("2026-06-01"), StopAgendaSelection.opening(days, "2026-05-31"))
        assertEquals(StopAgendaSelection.Day("2026-06-01"), StopAgendaSelection.opening(days, "2026-06-04"))
    }

    @Test
    fun opensOnNothingWithoutDays() {
        assertNull(StopAgendaSelection.opening(emptyList(), "2026-06-02"))
    }

    @Test
    fun todayIsTakenInTheStopsZoneNotThePhones() {
        // 2026-06-02 23:30 in London is already 2026-06-03 in Tokyo; the stop's zone decides.
        val london = ZoneId.of("Europe/London")
        val tokyo = ZoneId.of("Asia/Tokyo")
        val instant = checkNotNull(TripTime.instant("2026-06-02", 23 * 60 + 30, london))
        assertEquals(StopAgendaSelection.Day("2026-06-03"), StopAgendaSelection.opening(days, TripTime.localDate(instant, tokyo)))
        assertEquals(StopAgendaSelection.Day("2026-06-02"), StopAgendaSelection.opening(days, TripTime.localDate(instant, london)))
    }

    @Test
    fun reconcileKeepsIdeasAllAndAnExistingDay() {
        assertEquals(StopAgendaSelection.Ideas, StopAgendaSelection.reconciled(StopAgendaSelection.Ideas, days, "2026-06-02"))
        assertEquals(StopAgendaSelection.All, StopAgendaSelection.reconciled(StopAgendaSelection.All, days, "2026-06-02"))
        assertEquals(
            StopAgendaSelection.Day("2026-06-03"),
            StopAgendaSelection.reconciled(StopAgendaSelection.Day("2026-06-03"), days, "2026-06-01"),
        )
    }

    @Test
    fun reconcileAppliesTheOpeningRuleWhenTheSelectedDayIsGone() {
        val gone = StopAgendaSelection.Day("2026-06-09")
        assertEquals(StopAgendaSelection.Day("2026-06-02"), StopAgendaSelection.reconciled(gone, days, "2026-06-02"))
        assertEquals(StopAgendaSelection.Day("2026-06-01"), StopAgendaSelection.reconciled(gone, days, "2026-07-01"))
        assertEquals(StopAgendaSelection.Day("2026-06-01"), StopAgendaSelection.reconciled(null, days, "2026-07-01"))
    }

    @Test
    fun reconcileLeavesNothingWhenTheDaysAreGone() {
        assertNull(StopAgendaSelection.reconciled(StopAgendaSelection.Day("2026-06-02"), emptyList(), "2026-06-02"))
        assertNull(StopAgendaSelection.reconciled(StopAgendaSelection.Ideas, emptyList(), "2026-06-02"))
        assertNull(StopAgendaSelection.reconciled(StopAgendaSelection.All, emptyList(), "2026-06-02"))
    }

    @Test
    fun addBarFollowsADaySelection() {
        // The scroll position and ideasAtTop don't matter on a day.
        val selection = StopAgendaSelection.Day("2026-06-02")
        assertEquals("2026-06-02", TripAddBar.targetDay(selection, days, "2026-06-03", true))
        assertEquals("Add a plan to 2 Jun…", TripAddBar.placeholder(selection, days, null, true, gb))
    }

    @Test
    fun addBarOnIdeasAddsAnIdea() {
        assertNull(TripAddBar.targetDay(StopAgendaSelection.Ideas, days, "2026-06-02", false))
        assertEquals("Add an idea…", TripAddBar.placeholder(StopAgendaSelection.Ideas, days, "2026-06-02", false, gb))
    }

    @Test
    fun addBarInAllKeepsTodaysRule() {
        val all = StopAgendaSelection.All
        assertEquals("2026-06-02", TripAddBar.targetDay(all, days, "2026-06-02", false))
        assertNull(TripAddBar.targetDay(all, days, "2026-06-02", true))
        assertEquals("2026-06-01", TripAddBar.targetDay(all, days, null, false))
        assertEquals("Add a plan to 3 Jun…", TripAddBar.placeholder(all, days, "2026-06-03", false, gb))
        assertEquals("Add an idea…", TripAddBar.placeholder(all, days, "2026-06-03", true, gb))
    }

    @Test
    fun addBarWithoutADaySelectionOrDaysAddsAnIdea() {
        assertNull(TripAddBar.targetDay(null, emptyList(), null, false))
    }
}
