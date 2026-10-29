package com.mwbm.clearlist.core.featureslogic

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.sign

/**
 * The unit and amount SwiftUI's `Date.formatted(.relative(presentation: .named))` says a date in: "next week",
 * "tomorrow", "in 6 days", "in 2 hours", "now" (swift-foundation `Date.RelativeFormatStyle._largestNonZeroComponent`,
 * which the share sheet's invite expiry uses, ViewsShareListSheet.swift:358-361). It differs from
 * [RelativeAge] (`RelativeDateTimeFormatter`, which truncates):
 * - Both dates are first brought to whole seconds apart, rounding half away from zero.
 * - Days and longer count from the start of the reference's day, week, month or year (its end, for a past date), so
 *   tomorrow at 00:01 is "tomorrow" seen at 23:59, and seven days less a minute is "next week". The week starts on the
 *   locale's first day ([firstDayOfWeek]).
 * - Hours, minutes and seconds round from the next unit down (30 minutes or more makes the hour one more) and carry
 *   into the next unit up when they reach it (23 h 30 min is "tomorrow").
 * The screen says it in words with ICU, as Foundation does (`ureldatefmt_format`).
 */
public data class RelativeNamed(
    val unit: RelativeAge.Field,
    /** Negative in the past; zero only for the same second ("now"). */
    val value: Long,
) {
    public companion object {
        public fun of(
            date: Instant,
            now: Instant,
            zone: ZoneId,
            firstDayOfWeek: DayOfWeek,
        ): RelativeNamed {
            val dest = date.atZone(zone)
            // Date is finer than a second, the smallest unit: the reference moves to whole seconds from the date.
            val ref = date.plusSeconds(roundedSeconds(Duration.between(date, now))).atZone(zone)
            val largest = components(UNITS, ref, dest).firstOrNull { it.value != 0L } ?: RelativeNamed(RelativeAge.Field.SECOND, 0)
            return when (largest.unit) {
                RelativeAge.Field.HOUR, RelativeAge.Field.MINUTE, RelativeAge.Field.SECOND -> rounded(ref, dest, largest.unit)
                else -> aligned(largest.unit, ref, dest, firstDayOfWeek) ?: largest
            }
        }

        private val UNITS = RelativeAge.Field.entries

        private fun chrono(unit: RelativeAge.Field): ChronoUnit =
            when (unit) {
                RelativeAge.Field.YEAR -> ChronoUnit.YEARS
                RelativeAge.Field.MONTH -> ChronoUnit.MONTHS
                RelativeAge.Field.WEEK -> ChronoUnit.WEEKS
                RelativeAge.Field.DAY -> ChronoUnit.DAYS
                RelativeAge.Field.HOUR -> ChronoUnit.HOURS
                RelativeAge.Field.MINUTE -> ChronoUnit.MINUTES
                RelativeAge.Field.SECOND -> ChronoUnit.SECONDS
            }

        /** Foundation's `dateComponents(_:from:to:)`: each unit in turn, largest first, the remainder carried on. */
        private fun components(
            units: List<RelativeAge.Field>,
            from: ZonedDateTime,
            to: ZonedDateTime,
        ): List<RelativeNamed> {
            var start = from
            return units.map { unit ->
                val amount = start.until(to, chrono(unit))
                start = start.plus(amount, chrono(unit))
                RelativeNamed(unit, amount)
            }
        }

        /** Hours, minutes and seconds: rounded from the next unit down, carried into the next unit up. */
        private fun rounded(
            ref: ZonedDateTime,
            dest: ZonedDateTime,
            largest: RelativeAge.Field,
        ): RelativeNamed {
            val units = UNITS.filter { it.ordinal >= largest.ordinal }
            val parts = components(units, ref, dest)
            var value = parts.first().value
            // The next unit down: minutes or seconds out of 60 (whole seconds have no fraction to round).
            val next = parts.getOrNull(1)?.value ?: 0L
            if (abs(next) * 2 >= 60) value += next.sign
            if (value == 0L) return RelativeNamed(largest, 0)
            val shifted = dest.minus(value, chrono(largest))
            val carried = components(UNITS, shifted, dest).firstOrNull { it.value != 0L }
            return if (carried != null && carried.unit != largest) carried else RelativeNamed(largest, value)
        }

        /** Days and longer: counted from the start (or, for a past date, the end) of the reference's day, week, month or year. */
        private fun aligned(
            unit: RelativeAge.Field,
            ref: ZonedDateTime,
            dest: ZonedDateTime,
            firstDayOfWeek: DayOfWeek,
        ): RelativeNamed? {
            val day = ref.toLocalDate()
            val startDate =
                when (unit) {
                    RelativeAge.Field.YEAR -> day.withDayOfYear(1)
                    RelativeAge.Field.MONTH -> day.withDayOfMonth(1)
                    RelativeAge.Field.WEEK -> day.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
                    else -> day
                }
            val start = startDate.atStartOfDay(ref.zone)
            val from = if (ref.isBefore(dest)) start else start.plus(1, chrono(unit)).minusSeconds(1)
            return components(UNITS, from, dest).firstOrNull { it.value != 0L }
        }

        /** [apart] in whole seconds, half away from zero (Swift `rounded(increment: 1, rule: .toNearestOrAwayFromZero)`). */
        private fun roundedSeconds(apart: Duration): Long {
            // Beyond about 30 years a fraction of a second can't matter, and nanoseconds would overflow past 292.
            if (abs(apart.seconds) > 1_000_000_000L) return apart.seconds
            val nanos = apart.toNanos()
            val whole = nanos / 1_000_000_000L
            val rest = nanos % 1_000_000_000L
            return if (abs(rest) >= 500_000_000L) whole + rest.sign else whole
        }
    }
}
