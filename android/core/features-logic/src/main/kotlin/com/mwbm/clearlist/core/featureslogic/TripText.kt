package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.DateFormats
import com.mwbm.clearlist.core.common.MinorUnits
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * The words and the small rules behind the trip screens (holiday plan M5, docs/plans/designs/M5-trips.md §6.3-6.5), a port
 * of iOS's UtilitiesTripText.swift: dates in words, plan and day labels for TalkBack, the countdown's target, "Now and
 * next", overlap and free-time notes, the add bar's target, who sees the owner-only controls. Pure values, so
 * `TripViewModelTest` pins the same answers as iOS's `TripViewModelTests`. Dates are local "yyyy-MM-dd" strings read
 * as Gregorian dates; only the display follows the reader's locale.
 */
public object TripText {
    private fun format(
        day: String,
        locale: Locale,
        pattern: String,
    ): String {
        val date = TripTime.parseDay(day) ?: return day
        return DateFormats.formatter(pattern, locale).format(date)
    }

    /** "Sun 2 Jun" (day headers); iOS `headerDate`. */
    public fun headerDate(
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = format(day, locale, "EEE d MMM")

    /** "2 Jun" (the add bar's placeholder). */
    public fun shortDate(
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = format(day, locale, "d MMM")

    /** "Sunday 2 June" (labels read aloud). */
    public fun longDate(
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = format(day, locale, "EEEE d MMMM")

    /** "Sun" (a day chip). */
    public fun weekday(
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = format(day, locale, "EEE")

    /** "2" (a day chip), in the reader's digits. */
    public fun dayOfMonth(
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = format(day, locale, "d")

    /**
     * "Mon 1 – Tue 9 Jun": the first day without its month when both are in one month, the whole of each otherwise (with
     * the year when the years differ); one day reads "Mon 1 Jun".
     */
    public fun dayRange(
        first: String,
        last: String?,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (last == null || last <= first) return headerDate(first, locale)
        val a: LocalDate = TripTime.parseDay(first) ?: return first
        val b: LocalDate = TripTime.parseDay(last) ?: return first
        if (a.year != b.year) {
            return format(first, locale, "EEE d MMM y") + " – " + format(last, locale, "EEE d MMM y")
        }
        if (a.monthValue == b.monthValue) return format(first, locale, "EEE d") + " – " + headerDate(last, locale)
        return headerDate(first, locale) + " – " + headerDate(last, locale)
    }

    /** "10:30" in [zone] (12 or 24 hour from the locale, or [use24Hour]). */
    public fun time(
        instant: Instant,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = DueText.time(instant, zone, locale, use24Hour)

    /** "1 h 30 min", "45 min", "2 h". */
    public fun duration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0 && m > 0) {
            "$h h $m min"
        } else if (h > 0) {
            "$h h"
        } else {
            "$m min"
        }
    }

    /** "12 plans", "1 plan", "No plans yet". */
    public fun planCount(n: Int): String =
        if (n == 0) {
            "No plans yet"
        } else if (n == 1) {
            "1 plan"
        } else {
            "$n plans"
        }

    /** "2 stops", "1 stop". */
    public fun stopCount(n: Int): String = if (n == 1) "1 stop" else "$n stops"

    /** "4 days", "1 day": the range calendar's count (F2 §4.3). */
    public fun dayCount(n: Int): String = if (n == 1) "1 day" else "$n days"

    /** "June 2026": the range calendar's month (F2 §4.3); iOS `monthTitle`. */
    public fun monthTitle(
        year: Int,
        month: Int,
        locale: Locale = Locale.getDefault(),
    ): String = format(LocalDate.of(year, month, 1).toString(), locale, "LLLL y")

    /** "Plan Colosseum on Tue 16 Jun": an idea suggestion chip's label (F2 §3.2). */
    public fun planIdeaOn(
        name: String,
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = "Plan $name on ${headerDate(day, locale)}"

    /** "Day 2 · Sun 2 Jun". */
    public fun dayTitle(
        number: Int,
        day: String,
        locale: Locale = Locale.getDefault(),
    ): String = "Day $number · ${headerDate(day, locale)}"

    /** One day's weather as the views know it: the condition's name ("Clear"), its symbol and the high. */
    public data class DayWeather(
        val conditionName: String,
        val symbol: String,
        val high: String,
    )

    /** "Sunday 2 June, Clear, high 22°" (a chip's label): the weather part only when known. */
    public fun dayLabel(
        day: String,
        weather: DayWeather?,
        locale: Locale = Locale.getDefault(),
    ): String = longDate(day, locale) + (weather?.let { ", ${it.conditionName}, high ${it.high}" } ?: "")

    /** "Day 2, Sunday 2 June, Clear, high 22°" (a header's label). */
    public fun dayHeaderLabel(
        number: Int,
        day: String,
        weather: DayWeather?,
        locale: Locale = Locale.getDefault(),
    ): String = "Day $number, ${dayLabel(day, weather, locale)}"

    /** "10:30–12:00", "10:30 · 1 h 30 min", "10:30"; null for an untimed plan. */
    public fun planTime(
        start: Instant?,
        end: Instant?,
        durationMinutes: Int?,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String? {
        start ?: return null
        val from = time(start, zone, locale)
        if (end != null) return "$from–${time(end, zone, locale)}"
        if (durationMinutes != null) return "$from · ${duration(durationMinutes)}"
        return from
    }

    /** The secondary line: place name, "Ref ABC123" and the cost, joined with " · "; null when none. */
    public fun planDetails(
        placeName: String?,
        bookingRef: String?,
        costMinor: Long?,
        currency: String?,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val parts = mutableListOf<String>()
        if (!placeName.isNullOrEmpty()) parts += placeName
        if (!bookingRef.isNullOrEmpty()) parts += "Ref $bookingRef"
        cost(costMinor, currency, locale)?.let { parts += it }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    public fun cost(
        minor: Long?,
        currency: String?,
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (minor == null || currency.isNullOrEmpty()) return null
        return MinorUnits.text(minor, currency, locale)
    }

    /**
     * A plan read aloud: "10:30 to 12:00, British Museum, Great Russell Street, booking ABC123, £24.00", then ", done" or
     * ", crossed out". A duration reads "10:30, 1 h 30 min".
     */
    @Suppress("LongParameterList")
    public fun planLabel(
        name: String,
        start: Instant?,
        end: Instant?,
        durationMinutes: Int?,
        zone: ZoneId,
        placeName: String?,
        bookingRef: String?,
        costMinor: Long?,
        currency: String?,
        isChecked: Boolean,
        isCrossedOut: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val parts = mutableListOf<String>()
        if (start != null) {
            val from = time(start, zone, locale)
            if (end != null) {
                parts += "$from to ${time(end, zone, locale)}"
            } else if (durationMinutes != null) {
                parts += from
                parts += duration(durationMinutes)
            } else {
                parts += from
            }
        }
        parts += name
        if (!placeName.isNullOrEmpty() && placeName != name) parts += placeName
        if (!bookingRef.isNullOrEmpty()) parts += "booking $bookingRef"
        cost(costMinor, currency, locale)?.let { parts += it }
        if (isChecked) {
            parts += "done"
        } else if (isCrossedOut) {
            parts += "crossed out"
        }
        return parts.joinToString(", ")
    }

    /**
     * "09:30 your time": a plan's start on the device's clock, only when the stop's zone differs from the device's at
     * that moment; null otherwise.
     */
    public fun yourTime(
        instant: Instant,
        stopZone: ZoneId,
        deviceZone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (stopZone.rules.getOffset(instant) == deviceZone.rules.getOffset(instant)) return null
        return "${time(instant, deviceZone, locale)} your time"
    }
}

/** What the overview's flip clock counts down to (§6.3); iOS `TripCountdown`. */
public object TripCountdown {
    /** The earliest timed plan on the trip's first day, else local midnight of that day in [zone]; null without days. */
    public fun target(
        firstDay: String?,
        startsOnFirstDay: List<Instant>,
        zone: ZoneId,
    ): Instant? {
        firstDay ?: return null
        startsOnFirstDay.minOrNull()?.let { return it }
        return TripTime.instant(firstDay, 0, zone)
    }

    public sealed interface Phase {
        public data class Before(
            val target: Instant,
        ) : Phase

        /** Day [day] of [total]. */
        public data class During(
            val day: Int,
            val total: Int,
        ) : Phase

        public data object After : Phase
    }

    /**
     * Before departure the clock; during the trip "Day n of total"; after it nothing. [target] is the clock's time, [days]
     * the trip's days and [today] the local date in the first node's zone.
     */
    public fun phase(
        target: Instant?,
        days: List<String>,
        today: String,
        now: Instant,
    ): Phase {
        val first = days.firstOrNull()
        val last = days.lastOrNull()
        if (target == null || first == null || last == null) return Phase.After
        if (now < target && today <= first) return Phase.Before(target)
        if (today > last) return Phase.After
        if (today < first) return Phase.Before(target)
        val number = TripTime.dayNumber(today, days) ?: (days.indexOfFirst { it >= today }.takeIf { it >= 0 }?.plus(1) ?: days.size)
        return Phase.During(number, days.size)
    }
}

/** One timed plan, for "Now and next". */
public data class TimedPlan(
    val id: String,
    val name: String,
    val start: Instant?,
    /** `planEnd`: the end, else start + duration, else the start. */
    val end: Instant?,
    val crossedOut: Boolean = false,
)

/** iOS `TripNowNext`. */
public object TripNowNext {
    public data class Result(
        /** The plan under way: `start ≤ now < end` (zero-length plans are never now). */
        val current: TimedPlan?,
        /** The first plan starting after now. */
        val next: TimedPlan?,
    )

    private val order: Comparator<TimedPlan> = compareBy<TimedPlan>({ it.start ?: Instant.MAX }, { it.id })

    public fun compute(
        plans: List<TimedPlan>,
        now: Instant,
    ): Result {
        val timed = plans.filter { it.start != null && !it.crossedOut }
        val current =
            timed
                .filter { plan ->
                    val start = plan.start
                    val end = plan.end
                    start != null && end != null && start <= now && now < end
                }.minWithOrNull(order)
        val next = timed.filter { (it.start ?: Instant.MIN) > now }.minWithOrNull(order)
        return Result(current, next)
    }

    /** "Now · Tower of London · until 12:00". */
    public fun nowLine(
        plan: TimedPlan,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String? = plan.end?.let { "Now · ${plan.name} · until ${TripText.time(it, zone, locale)}" }

    /** "Next · Dinner · 19:00". */
    public fun nextLine(
        plan: TimedPlan,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String? = plan.start?.let { "Next · ${plan.name} · ${TripText.time(it, zone, locale)}" }

    /**
     * The day's map pin ([DayMap.pins]) of the "Next" plan, for the card's Directions (F4 §2); null when nothing is next or it has
     * no place. Ids are compared without case, as iOS compares its uppercase `uuidString` with the pins' lowercase ids.
     */
    public fun directions(
        result: Result,
        pins: List<DayMapPin>,
    ): DayMapPin? {
        val next = result.next?.id?.lowercase() ?: return null
        return pins.firstOrNull { it.id.lowercase() == next }
    }
}

/** A plan on a day as the Day screen's rows read it (times in epoch seconds). */
public data class DayRowPlan(
    val id: String,
    val name: String,
    val start: Long?,
    val end: Long?,
    val crossedOut: Boolean = false,
)

/** iOS `TripDayRows`. */
public object TripDayRows {
    /**
     * "Overlaps \(previous name)" per plan id: a timed plan that starts before the previous timed, not crossed-out plan (in
     * day order) ends. [plans] are in day order ([DayOrder]).
     */
    public fun overlaps(plans: List<DayRowPlan>): Map<String, String> = overlapping(plans).mapValues { "Overlaps ${it.value}" }

    /** The name of the plan each overlapping plan runs into, by the later plan's id. */
    public fun overlapping(plans: List<DayRowPlan>): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var previous: DayRowPlan? = null
        for (plan in plans) {
            if (plan.start == null || plan.crossedOut) continue
            val before = previous
            val end = before?.let { it.end ?: it.start }
            if (before != null && end != null && plan.start < end) result[plan.id] = before.name
            previous = plan
        }
        return result
    }

    /**
     * The free time of at least 15 minutes between consecutive timed, not crossed-out plans: the earlier plan's id and the
     * minutes. [plans] are in day order.
     */
    public fun freeTime(plans: List<DayRowPlan>): Map<String, Int> {
        val result = linkedMapOf<String, Int>()
        var previous: DayRowPlan? = null
        for (plan in plans) {
            if (plan.start == null || plan.crossedOut) continue
            val before = previous
            val end = before?.let { it.end ?: it.start }
            if (before != null && end != null && plan.start - end >= 15 * 60) result[before.id] = ((plan.start - end) / 60).toInt()
            previous = plan
        }
        return result
    }
}

/** iOS `TripAddBar`. */
public object TripAddBar {
    /** Where a submitted plan goes: the selected day, or Ideas while Ideas is at the top or the stop has no days. */
    public fun targetDay(
        selected: String?,
        days: List<String>,
        ideasAtTop: Boolean,
    ): String? {
        if (ideasAtTop || days.isEmpty()) return null
        return if (selected != null && selected in days) selected else days.first()
    }

    /** "Add a plan to 2 Jun…" or "Add an idea…". */
    public fun placeholder(
        selected: String?,
        days: List<String>,
        ideasAtTop: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val day = targetDay(selected, days, ideasAtTop) ?: return "Add an idea…"
        return "Add a plan to ${TripText.shortDate(day, locale)}…"
    }

    /**
     * Where the bar's plan goes for a [selection]: the day, Ideas, or (All) today's rule with the day in view
     * (iOS `TripAddBar.targetDay(selection:days:dayInView:ideasAtTop:)`, UtilitiesTripText.swift:332-339).
     */
    public fun targetDay(
        selection: StopAgendaSelection?,
        days: List<String>,
        dayInView: String?,
        ideasAtTop: Boolean,
    ): String? =
        when (selection) {
            is StopAgendaSelection.Day -> selection.day.takeIf { it in days }
            StopAgendaSelection.Ideas -> null
            StopAgendaSelection.All, null -> targetDay(dayInView, days, ideasAtTop)
        }

    /** The bar's placeholder for a [selection] (iOS `TripAddBar.placeholder(selection:…)`, UtilitiesTripText.swift:341-346). */
    public fun placeholder(
        selection: StopAgendaSelection?,
        days: List<String>,
        dayInView: String?,
        ideasAtTop: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val day = targetDay(selection, days, dayInView, ideasAtTop) ?: return "Add an idea…"
        return "Add a plan to ${TripText.shortDate(day, locale)}…"
    }
}

/**
 * What a stop's screen shows (F1 §1; iOS `StopAgendaSelection`, UtilitiesTripText.swift:310-331): the Ideas, one day, or the whole
 * itinerary.
 */
public sealed interface StopAgendaSelection {
    public data object Ideas : StopAgendaSelection

    public data class Day(
        val day: String,
    ) : StopAgendaSelection

    public data object All : StopAgendaSelection

    public companion object {
        /**
         * The selection a stop's screen opens on: [today] (in the stop's zone) if it is one of the [days], else the first day.
         * Null when the stop has no days (no strip, no selection).
         */
        public fun opening(
            days: List<String>,
            today: String,
        ): StopAgendaSelection? {
            val first = days.firstOrNull() ?: return null
            return Day(if (today in days) today else first)
        }

        /** [selection] kept while it still exists; a vanished day applies the opening rule again, and no days leaves none. */
        public fun reconciled(
            selection: StopAgendaSelection?,
            days: List<String>,
            today: String,
        ): StopAgendaSelection? =
            when {
                days.isEmpty() -> null
                selection == Ideas || selection == All -> selection
                selection is Day && selection.day in days -> selection
                else -> opening(days, today)
            }
    }
}

/**
 * What this person may do on a trip: owners (and personal trips) shape it and add stops; editors and owners change
 * plans; viewers only read (iOS `TripAccess`).
 */
public data class TripAccess(
    val canShape: Boolean,
    val canEdit: Boolean,
) {
    public constructor(isShared: Boolean, role: String?) : this(
        canShape = !isShared || role == "owner",
        canEdit = !isShared || role == "owner" || role == "editor" || role == "member",
    )

    val showsAddStop: Boolean get() = canShape
    val showsOwnerOnlyNote: Boolean get() = !canShape
    val showsStopMenu: Boolean get() = canShape
    val allowsDrag: Boolean get() = canEdit
    val showsAddBar: Boolean get() = canEdit
}

/** The drag payload for a plan: a plain string, so no custom type is declared (iOS `PlanDrag`). */
public object PlanDrag {
    public const val PREFIX: String = "clearlist-plan:"

    public fun payload(id: UUID): String = PREFIX + id.toString().lowercase(Locale.ROOT)

    public fun plan(payload: String): UUID? {
        if (!payload.startsWith(PREFIX)) return null
        val text = payload.substring(PREFIX.length)
        return try {
            UUID.fromString(text).takeIf { it.toString() == text.lowercase(Locale.ROOT) }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Features that exist in the code but aren't switched on yet. */
public object TripFeatures {
    /** M9's map button on the Day screen (on since M9a, iOS `TripFeatures.dayMap`). */
    public const val DAY_MAP: Boolean = true
}

/** Whole-string money parsing for the plan's cost (iOS `MinorUnits.parseExact` / `plain`, ViewsPlanDetailsSection.swift:14-48). */
public object MinorUnitsText {
    /**
     * "24.50" → 2450 in the currency's minor units; null for text that isn't an amount or has more decimals than the
     * currency has. Whole text, no floating point. (A plan's cost refuses extra decimals; a bill's amounts round them half
     * up instead, `MinorUnits.parse` in `:core:common`; iOS d33cb900.)
     */
    @Suppress("ReturnCount")
    public fun parseExact(
        text: String,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): Long? {
        var input = text.trim()
        val separator =
            java.text.DecimalFormatSymbols
                .getInstance(locale)
                .decimalSeparator
        if (separator != '.' && input.contains(separator)) {
            if (input.contains('.')) return null
            input = input.replace(separator, '.')
        }
        val parts = input.split('.')
        if (input.isEmpty() || parts.size !in 1..2 || !parts.all { part -> part.all { it in '0'..'9' } }) return null
        if (parts[0].isEmpty() && parts.size == 1) return null
        val digits = MinorUnits.exponent(code)
        val fraction = if (parts.size == 2) parts[1] else ""
        if (fraction.length > digits || parts[0].length > 15) return null
        val whole = if (parts[0].isEmpty()) 0L else parts[0].toLong()
        val padded = fraction + "0".repeat(digits - fraction.length)
        var scale = 1L
        repeat(digits) { scale *= 10 }
        val product =
            try {
                Math.multiplyExact(whole, scale)
            } catch (_: ArithmeticException) {
                return null
            }
        return product + (if (padded.isEmpty()) 0L else padded.toLong())
    }

    /** 2450 → "24.50" for editing (the locale's separator). */
    public fun plain(
        minor: Long,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        val digits = MinorUnits.exponent(code)
        if (digits == 0) return minor.toString()
        var scale = 1L
        repeat(digits) { scale *= 10 }
        val fraction = (minor % scale).toString()
        val padded = "0".repeat(digits - fraction.length) + fraction
        return "${minor / scale}${java.text.DecimalFormatSymbols.getInstance(locale).decimalSeparator}$padded"
    }
}
