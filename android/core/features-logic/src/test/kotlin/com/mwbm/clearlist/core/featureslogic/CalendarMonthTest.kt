package com.mwbm.clearlist.core.featureslogic

import java.time.DayOfWeek
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ports of iOS CalendarMonthTests (ClearlistTests/DateRangeTests.swift, same names): a month laid out for the range
 * calendar (F2 §4.3), and its words. Weekdays are numbered as iOS numbers them: 1 is Sunday, 2 Monday.
 */
class CalendarMonthTest {
    private val sunday = 1
    private val monday = 2

    @Test
    fun leadingBlanksForMondayAndSundayStarts() {
        // 1 June 2026 is a Monday.
        val mondayFirst = CalendarMonth.weeks(2026, 6, monday)
        assertEquals("2026-06-01", mondayFirst[0][0])
        val sundayFirst = CalendarMonth.weeks(2026, 6, sunday)
        assertEquals(listOf(null, "2026-06-01"), sundayFirst[0].take(2))
        assertEquals(5, mondayFirst.size)
        assertEquals(5, sundayFirst.size)
        assertTrue((mondayFirst + sundayFirst).all { it.size == 7 })
        // The last row is filled out with blanks: Tuesday 30 June, then five blanks (Monday start).
        assertEquals(listOf("2026-06-29", "2026-06-30", null, null, null, null, null), mondayFirst.last())
    }

    @Test
    fun aTwentyEightDayFebruaryFillsFourRowsExactly() {
        // 1 February 2026 is a Sunday.
        val weeks = CalendarMonth.weeks(2026, 2, sunday)
        assertEquals(4, weeks.size)
        assertEquals("2026-02-01", weeks[0][0])
        assertEquals("2026-02-28", weeks[3][6])
        assertTrue(weeks.flatten().none { it == null })
    }

    @Test
    fun aSixRowMonth() {
        // 1 March 2026 is a Sunday: six blanks before it when weeks start on Monday.
        val weeks = CalendarMonth.weeks(2026, 3, monday)
        assertEquals(6, weeks.size)
        assertEquals(listOf(null, null, null, null, null, null, "2026-03-01"), weeks[0])
        assertEquals(listOf("2026-03-30", "2026-03-31", null, null, null, null, null), weeks[5])
        assertEquals(31, weeks.flatten().count { it != null })
    }

    @Test
    fun leapYears() {
        assertEquals("2028-02-29", CalendarMonth.weeks(2028, 2, monday).flatten().last { it != null })
        assertEquals("2000-02-29", CalendarMonth.weeks(2000, 2, monday).flatten().last { it != null })
        assertEquals("2100-02-28", CalendarMonth.weeks(2100, 2, monday).flatten().last { it != null })
        assertEquals("2026-02-28", CalendarMonth.weeks(2026, 2, monday).flatten().last { it != null })
    }

    @Test
    fun monthsStepAcrossYears() {
        assertEquals(2027 to 1, CalendarMonth.adding(1, 2026, 12))
        assertEquals(2025 to 12, CalendarMonth.adding(-1, 2026, 1))
        assertEquals(2026 to 6, CalendarMonth.adding(0, 2026, 6))
        assertEquals(2027 to 6, CalendarMonth.adding(12, 2026, 6))
        assertEquals(2024 to 5, CalendarMonth.adding(-25, 2026, 6))
    }

    @Test
    fun weekdaysCountFromSunday() {
        assertEquals(monday, CalendarMonth.weekday(java.time.LocalDate.of(2026, 6, 1)))
        assertEquals(sunday, CalendarMonth.weekday(java.time.LocalDate.of(2026, 2, 1)))
        assertEquals(7, CalendarMonth.weekday(java.time.LocalDate.of(2026, 6, 6)))
        assertEquals(monday, CalendarMonth.firstWeekday(Locale.UK))
        assertEquals(sunday, CalendarMonth.firstWeekday(Locale.US))
        assertEquals(DayOfWeek.MONDAY, CalendarMonth.weekdayOrder(monday).first())
        assertEquals(DayOfWeek.SUNDAY, CalendarMonth.weekdayOrder(monday).last())
        assertEquals(DayOfWeek.SUNDAY, CalendarMonth.weekdayOrder(sunday).first())
        assertEquals(DayOfWeek.SATURDAY, CalendarMonth.weekdayOrder(sunday).last())
        assertEquals(DayOfWeek.SATURDAY, CalendarMonth.weekdayOrder(7).first())
    }

    @Test
    fun weekdayInitialsFollowTheFirstWeekday() {
        // Pinned for ART too (CLAUDE.md): the CLDR narrow stand-alone names, which iOS shows over the grid.
        assertEquals(listOf("M", "T", "W", "T", "F", "S", "S"), CalendarMonth.weekdayInitials(monday, Locale.UK))
        assertEquals(listOf("S", "M", "T", "W", "T", "F", "S"), CalendarMonth.weekdayInitials(sunday, Locale.US))
    }

    @Test
    fun theCalendarsWords() {
        assertEquals("June 2026", TripText.monthTitle(2026, 6, Locale.UK))
        assertEquals("1 day", TripText.dayCount(1))
        assertEquals("4 days", TripText.dayCount(4))
        assertEquals("Plan Colosseum on Tue 16 Jun", TripText.planIdeaOn("Colosseum", "2026-06-16", Locale.UK))
    }
}
