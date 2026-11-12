package com.mwbm.clearlist.core.featureslogic

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Days and time for trips (holiday plan M5, docs/plans/designs/M5-trips.md §5), a port of iOS's `TripTime`
 * (UtilitiesTripDays.swift): a stop's days come from its date range in its zone, a stop's dates are stored at local noon,
 * a plan's time is a UTC instant shown in the stop's zone. Plain values only: instants, local dates ("yyyy-MM-dd") and
 * zones. Both platforms answer the shared vectors (TripVectors.json) the same way.
 */
public object TripTime {
    /** A stop reads at most this many days. */
    public const val DAY_LIMIT: Int = 92

    private const val DAY_SECONDS = 86_400L

    /** The zone's offset from UTC, in seconds, at [epoch] (seconds since 1970). */
    public fun offset(
        zone: ZoneId,
        epoch: Long,
    ): Long =
        zone.rules
            .getOffset(Instant.ofEpochSecond(epoch))
            .totalSeconds
            .toLong()

    /** `yyyy-MM-dd` of [instant] in [zone]. */
    public fun localDate(
        instant: Instant,
        zone: ZoneId,
    ): String = localDate(instant.epochSecond, zone)

    /** `yyyy-MM-dd` of [epoch] (seconds) in [zone]. */
    public fun localDate(
        epoch: Long,
        zone: ZoneId,
    ): String = LocalDate.ofEpochDay(Math.floorDiv(epoch + offset(zone, epoch), DAY_SECONDS)).toString()

    /** Minutes since local midnight (0..1439) of [instant] in [zone]. */
    public fun minuteOfDay(
        instant: Instant,
        zone: ZoneId,
    ): Int = minuteOfDay(instant.epochSecond, zone)

    public fun minuteOfDay(
        epoch: Long,
        zone: ZoneId,
    ): Int = (Math.floorMod(epoch + offset(zone, epoch), DAY_SECONDS) / 60).toInt()

    /**
     * The instant of local [day] at [minute] (0..1439) in [zone]; null when [day] isn't a real "yyyy-MM-dd" date.
     *
     * The wall time read as UTC is `naive`; `offA` is the zone's offset a day before it and `offB` a day after; the
     * candidates are `naive - offA` and `naive - offB`, each valid when the zone's offset at it is the one used. Both
     * valid and different (a repeated hour) takes the earlier; one valid takes it; none (a skipped hour) takes the first,
     * which lands after the gap, shifted forward by its length. That is `ZonedDateTime.of(...)`'s rule, written out so
     * iOS (which has no such call) gives the same answer.
     */
    public fun instant(
        day: String,
        minute: Int,
        zone: ZoneId,
    ): Instant? {
        val date = parseDay(day) ?: return null
        val naive = date.toEpochDay() * DAY_SECONDS + minute * 60L
        val offA = offset(zone, naive - DAY_SECONDS)
        val offB = offset(zone, naive + DAY_SECONDS)
        val c1 = naive - offA
        val c2 = naive - offB
        val valid1 = offset(zone, c1) == offA
        val valid2 = offset(zone, c2) == offB
        val chosen =
            if (valid1 && valid2) {
                minOf(c1, c2)
            } else if (valid2) {
                c2
            } else {
                c1
            }
        return Instant.ofEpochSecond(chosen)
    }

    /** Local noon of [day] in [zone]: how a stop's first and last day are stored. */
    public fun noon(
        day: String,
        zone: ZoneId,
    ): Instant? = instant(day, 720, zone)

    /**
     * A stop's local days: [EventRange.days] from its start to its (effective) end in [zone], at most [limit]; no start
     * means no days (the stop's plans are Ideas).
     */
    public fun days(
        start: Instant?,
        end: Instant?,
        zone: ZoneId,
        limit: Int = DAY_LIMIT,
    ): List<String> = if (start == null) emptyList() else EventRange.days(start, end, zone, limit)

    /** A trip's days: the sorted union of every node's days (a trip without stops: the root's own). */
    public fun tripDays(nodeDays: List<List<String>>): List<String> = nodeDays.flatten().toSortedSet().toList()

    /**
     * 1-based position of [day] counted from the first of [tripDays] by calendar arithmetic, so a clock change never
     * shifts it. Null without trip days or for a day that isn't a date.
     */
    public fun dayNumber(
        day: String,
        tripDays: List<String>,
    ): Int? {
        val first = tripDays.firstOrNull()?.let(::parseDay) ?: return null
        val date = parseDay(day) ?: return null
        return (date.toEpochDay() - first.toEpochDay()).toInt() + 1
    }

    /** [instant] on [toDay] at the same local time of day, read in [from] and written in [to]. */
    public fun moveTime(
        instant: Instant,
        from: ZoneId,
        toDay: String,
        to: ZoneId,
    ): Instant? = instant(toDay, minuteOfDay(instant, from), to)

    /**
     * The same local date and wall-clock time in another zone: what a stop's range noons and its timed plans become when
     * the stop's place (and so its zone) is replaced.
     */
    public fun rezone(
        instant: Instant,
        from: ZoneId,
        to: ZoneId,
    ): Instant? = instant(localDate(instant, from), minuteOfDay(instant, from), to)

    /** A real "yyyy-MM-dd" date; null otherwise (four, two and two ASCII digits, no sign). */
    public fun parseDay(day: String): LocalDate? {
        if (day.length != 10 || day[4] != '-' || day[7] != '-') return null
        if (day.indices.any { it != 4 && it != 7 && day[it] !in '0'..'9' }) return null
        return try {
            LocalDate.of(day.substring(0, 4).toInt(), day.substring(5, 7).toInt(), day.substring(8, 10).toInt())
        } catch (_: DateTimeException) {
            null
        }
    }
}
