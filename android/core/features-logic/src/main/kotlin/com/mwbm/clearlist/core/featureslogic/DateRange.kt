package com.mwbm.clearlist.core.featureslogic

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * The range calendar's taps (F2 §4.3, docs/plans/designs/F2-fewer-taps-itineraries.md; iOS `DateRangePick`,
 * UtilitiesDateRange.swift): two taps set a stop's or a trip's days. Days are local dates ("yyyy-MM-dd"), which order as
 * strings.
 */
public data class DateRangePick(
    val first: String? = null,
    val last: String? = null,
) {
    /**
     * The pick after a tap on [day]. With a whole range, or nothing, the tap starts a new range. With only a first day, a
     * day before it becomes the new first day, and the same day or a later one becomes the last day.
     */
    public fun tap(day: String): DateRangePick {
        val start = first
        return when {
            start == null || last != null -> DateRangePick(day, null)
            day < start -> DateRangePick(day, null)
            else -> DateRangePick(start, day)
        }
    }

    /** True while the first day is set and the last isn't: the caption says "Tap the last day". */
    public val awaitingLast: Boolean get() = first != null && last == null

    /** The first and last day to save: an unset last day is the first (one day). Null with nothing picked. */
    public val saved: Pair<String, String>?
        get() {
            val start = first ?: return null
            val end = last
            return start to if (end != null && end > start) end else start
        }

    /** Whether [day] is inside the saved range, ends included: the calendar fills these. */
    public fun contains(day: String): Boolean {
        val (start, end) = saved ?: return false
        return day in start..end
    }

    /**
     * Whether a tap on [day] is offered. While the last day is awaited, a day more than [TripTime.DAY_LIMIT] days into
     * the range isn't, because a stop reads at most that many days. Every other day is.
     */
    public fun canTap(day: String): Boolean {
        val start = first
        if (!awaitingLast || start == null || day <= start) return true
        val from = TripTime.parseDay(start) ?: return true
        val to = TripTime.parseDay(day) ?: return false
        return to.toEpochDay() - from.toEpochDay() < TripTime.DAY_LIMIT
    }

    /** How many days the saved range spans, ends included; null with nothing picked. */
    public val dayCount: Int?
        get() {
            val (start, end) = saved ?: return null
            val from = TripTime.parseDay(start) ?: return null
            val to = TripTime.parseDay(end) ?: return null
            return (to.toEpochDay() - from.toEpochDay()).toInt() + 1
        }
}

/**
 * A month laid out for the range calendar (F2 §4.3; iOS `CalendarMonth`, UtilitiesDateRange.swift). Weekdays are numbered
 * as iOS's `Calendar` numbers them: 1 is Sunday, 2 Monday, through 7 Saturday.
 */
public object CalendarMonth {
    /**
     * [month] (1-12) of [year] as rows of 7 slots, each a day ("yyyy-MM-dd") or null: blanks before the 1st, so it falls
     * under its weekday when the week starts on [firstWeekday], and after the last day, to fill the last row.
     */
    public fun weeks(
        year: Int,
        month: Int,
        firstWeekday: Int,
    ): List<List<String?>> {
        val first = LocalDate.of(year, month, 1)
        val blanks = Math.floorMod(weekday(first) - firstWeekday, 7)
        val slots = ArrayList<String?>()
        repeat(blanks) { slots += null }
        for (day in 1..first.lengthOfMonth()) slots += first.withDayOfMonth(day).toString()
        while (slots.size % 7 != 0) slots += null
        return slots.chunked(7)
    }

    /** The year and month [months] after [year]-[month] (before, when negative). */
    public fun adding(
        months: Int,
        year: Int,
        month: Int,
    ): Pair<Int, Int> {
        val shifted = LocalDate.of(year, month, 1).plusMonths(months.toLong())
        return shifted.year to shifted.monthValue
    }

    /** The weekday of [date], 1 (Sunday) to 7 (Saturday). */
    public fun weekday(date: LocalDate): Int = date.dayOfWeek.value % 7 + 1

    /** The first weekday of [locale]'s week, 1 (Sunday) to 7 (Saturday): what iOS's `Calendar.firstWeekday` gives. */
    public fun firstWeekday(locale: Locale = Locale.getDefault()): Int = WeekFields.of(locale).firstDayOfWeek.value % 7 + 1

    /** The seven weekdays in the order a week starting on [firstWeekday] shows them, as [DayOfWeek]s for their initials. */
    public fun weekdayOrder(firstWeekday: Int): List<DayOfWeek> =
        (0 until 7).map { offset ->
            val ios = (firstWeekday - 1 + offset) % 7 + 1 // 1 = Sunday
            DayOfWeek.of((ios + 5) % 7 + 1) // ISO: 1 = Monday, 7 = Sunday
        }

    /**
     * The weekday initials over the grid's columns ("M", "T", … in English), in [weekdayOrder]: iOS reads
     * `veryShortStandaloneWeekdaySymbols`, the same CLDR names as Java's `NARROW_STANDALONE`.
     */
    public fun weekdayInitials(
        firstWeekday: Int,
        locale: Locale = Locale.getDefault(),
    ): List<String> = weekdayOrder(firstWeekday).map { it.getDisplayName(TextStyle.NARROW_STANDALONE, locale) }
}
