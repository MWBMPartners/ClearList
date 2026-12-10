package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.LocalDay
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
    /**
     * A range the app proposed and nobody has tapped yet (F5 §2, docs/plans/designs/F5-trip-setup.md): its first day is
     * likely right, so a later day only moves its last day.
     */
    val proposed: Boolean = false,
) {
    /**
     * The pick after a tap on [day]. On an untouched proposal a later day than its first becomes the last day. Otherwise,
     * with a whole range, or nothing, the tap starts a new range. With only a first day, a day before it becomes the new
     * first day, and the same day or a later one becomes the last day.
     */
    public fun tap(day: String): DateRangePick {
        val start = first
        return when {
            proposed && start != null && day > start -> DateRangePick(start, day)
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
 * A trip's days shared between its places (F5 §1; iOS `TripSplit`, UtilitiesDateRange.swift): the stops follow each other
 * in order, each starting on the day the one before ends (a travel day both share), and the last ends on the trip's last
 * day.
 */
public object TripSplit {
    /**
     * With `d` days and [count] places, each stop is `(d + count − 1) / count` days long, the earlier ones a day longer when
     * that doesn't divide. Empty for no places or days that don't parse.
     */
    public fun ranges(
        first: String,
        last: String,
        count: Int,
    ): List<Pair<String, String>> {
        val from = TripTime.parseDay(first)
        val to = TripTime.parseDay(last)
        if (count <= 0 || from == null || to == null) return emptyList()
        val days = maxOf((to.toEpochDay() - from.toEpochDay()).toInt() + 1, 1)
        val total = days + count - 1
        val ranges = mutableListOf<Pair<String, String>>()
        var start: LocalDate = from
        for (index in 0 until count) {
            val length = total / count + (if (index < total % count) 1 else 0)
            val end = start.plusDays((length - 1).toLong())
            ranges += LocalDay.format(start) to LocalDay.format(end)
            start = end
        }
        return ranges
    }

    /**
     * F7 §1 (docs/plans/designs/F7-suggest-dont-decide.md): the shares when some places' days are the user's ([pinned] by
     * index). Those keep their days; each run of the others shares the days between its neighbours (from the pinned place
     * before, else the trip's first day, to the pinned place after, else the trip's last day), as a trip's are shared. A run
     * with no days between its neighbours gets the day it starts on. Empty when a day doesn't parse.
     */
    public fun ranges(
        first: String,
        last: String,
        count: Int,
        pinned: Map<Int, Pair<String, String>>,
    ): List<Pair<String, String>> {
        if (count <= 0 || TripTime.parseDay(first) == null || TripTime.parseDay(last) == null) return emptyList()
        val result = mutableListOf<Pair<String, String>>()
        var index = 0
        while (index < count) {
            val pin = pinned[index]
            if (pin != null) {
                result += pin
                index += 1
                continue
            }
            var end = index
            while (end < count && pinned[end] == null) end += 1
            val from = result.lastOrNull()?.second ?: first
            val to = maxOf((if (end < count) pinned[end]?.first else null) ?: last, from)
            val shares = ranges(from, to, end - index)
            if (shares.size != end - index) return emptyList()
            result += shares
            index = end
        }
        return result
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
