package com.mwbm.clearlist.core.featureslogic

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * The axes the analytics charts draw, chosen the way Swift Charts' automatic axes look: a value axis from zero (or
 * the lowest value) to a round number in about three steps of 1, 2, 2.5 or 5 × 10ⁿ ("£0, £20, £40, £60" for £42),
 * and at most three date labels spread evenly across the dates ("21 Sep, 5 Oct, 19 Oct" for six weeks). Swift Charts
 * doesn't publish its rules; these match the iOS references in docs/ios-reference/analytics/.
 */
public object ChartScale {
    /** A value axis: labels and grid lines at every [step] from [min] to [max]. */
    public data class Ticks(
        val min: Double,
        val max: Double,
        val step: Double,
    ) {
        val values: List<Double>
            get() {
                val count = ((max - min) / step).toLong().coerceAtMost(MAX_TICKS)
                return (0..count).map { min + it * step }
            }
    }

    /** The value axis for values from [low] to [high] (both may be zero; zero is always on it). */
    public fun valueTicks(
        low: Double,
        high: Double,
    ): Ticks {
        val lo = minOf(0.0, low.takeIf { it.isFinite() } ?: 0.0)
        val hi = maxOf(0.0, high.takeIf { it.isFinite() } ?: 0.0)
        val span = hi - lo
        if (span <= 0) return Ticks(0.0, 1.0, 1.0)
        val step = niceStep(span / TARGET_STEPS)
        return Ticks(floor(lo / step) * step, ceil(hi / step) * step, step)
    }

    /** The smallest of 1, 2, 2.5 and 5 × 10ⁿ at least [raw]. */
    public fun niceStep(raw: Double): Double {
        val magnitude = 10.0.pow(floor(log10(raw)))
        return NICE.map { it * magnitude }.firstOrNull { it >= raw * (1 - 1e-9) } ?: (10 * magnitude)
    }

    /**
     * Date labels for points from day [firstDay] to day [lastDay] (days since the epoch): the smallest stride of a
     * day, two days, a week, two weeks, a month, two months, a quarter, half a year or a whole number of years that
     * leaves at most three labels inside the span, centred in it. One day (or one point) gets one label on it.
     */
    public fun dayTicks(
        firstDay: Long,
        lastDay: Long,
    ): List<Long> {
        val span = lastDay - firstDay
        if (span <= 0) return listOf(firstDay)
        val stride =
            DAY_STRIDES.firstOrNull { span / it <= MAX_DATE_LABELS }
                ?: (YEAR * ceil(span.toDouble() / (YEAR * MAX_DATE_LABELS)).toLong())
        val count = maxOf(1L, span / stride)
        val offset = (span - (count - 1) * stride) / 2
        return (0 until count).map { firstDay + offset + it * stride }
    }

    /** How far apart [automaticDateMarks] are: [count] days, weeks, months or years. */
    public enum class DateUnit { DAY, WEEK, MONTH, YEAR }

    public data class DateStride(
        val unit: DateUnit,
        val count: Int,
    )

    /** A date axis's marks: each one's day (its start in the device's calendar) and the stride between them. */
    public data class DateMarks(
        val stride: DateStride,
        val days: List<LocalDate>,
    )

    /**
     * The marks of a date axis Swift Charts draws on its own (`AxisMarks()` on dates, the basket tracker's chart), for
     * points from [from] to [to] in days since the epoch, fractions of a day included: the smallest of a day, two days,
     * a week, two weeks, a month, two months, a quarter, half a year or 1, 2, 5, 10… years that leaves at most six marks
     * inside the span, each at the start of its unit (weeks start on [firstDayOfWeek], every other one counted from
     * the epoch's first; months, quarters and years on calendar boundaries). Two weeks across 18 August–27 October 2026
     * give 31 Aug, 14 Sep, 28 Sep, 12 Oct and 26 Oct, as docs/ios-reference/analytics/basket-detail-* shows.
     */
    public fun automaticDateMarks(
        from: Double,
        to: Double,
        firstDayOfWeek: DayOfWeek,
    ): DateMarks {
        val first = LocalDate.ofEpochDay(ceil(from).toLong())
        val last = LocalDate.ofEpochDay(floor(to).toLong())
        var years = 1
        val strides =
            DATE_STRIDES +
                generateSequence { DateStride(DateUnit.YEAR, years).also { years = nextYears(years) } }.take(MAX_YEAR_STRIDES)
        var marks: DateMarks? = null
        for (stride in strides) {
            val days = marksOf(stride, first, last, firstDayOfWeek)
            marks = DateMarks(stride, days)
            if (days.size <= MAX_DATE_MARKS) break
        }
        return checkNotNull(marks)
    }

    /** 1, 2, 5, 10, 20, 50… years. */
    private fun nextYears(years: Int): Int =
        when (years.toString().first()) {
            '1' -> years * 2
            '2' -> years * 5 / 2
            else -> years * 2
        }

    private fun marksOf(
        stride: DateStride,
        first: LocalDate,
        last: LocalDate,
        firstDayOfWeek: DayOfWeek,
    ): List<LocalDate> {
        if (first > last) return emptyList()
        val n = stride.count
        return when (stride.unit) {
            DateUnit.DAY -> generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.filter { it.toEpochDay() % n == 0L }
            DateUnit.WEEK -> {
                val epochWeek = LocalDate.ofEpochDay(0).with(TemporalAdjusters.nextOrSame(firstDayOfWeek))
                generateSequence(first.with(TemporalAdjusters.nextOrSame(firstDayOfWeek))) { it.plusWeeks(1) }
                    .takeWhile { it <= last }
                    .filter { java.lang.Math.floorMod((it.toEpochDay() - epochWeek.toEpochDay()) / 7, n.toLong()) == 0L }
            }
            DateUnit.MONTH ->
                generateSequence(first.withDayOfMonth(1).let { if (it < first) it.plusMonths(1) else it }) { it.plusMonths(1) }
                    .takeWhile { it <= last }
                    .filter { (it.monthValue - 1) % n == 0 }
            DateUnit.YEAR ->
                generateSequence(first.withDayOfYear(1).let { if (it < first) it.plusYears(1) else it }) { it.plusYears(1) }
                    .takeWhile { it <= last }
                    .filter { java.lang.Math.floorMod(it.year, n) == 0 }
        }.toList()
    }

    private val DATE_STRIDES =
        listOf(
            DateStride(DateUnit.DAY, 1),
            DateStride(DateUnit.DAY, 2),
            DateStride(DateUnit.WEEK, 1),
            DateStride(DateUnit.WEEK, 2),
            DateStride(DateUnit.MONTH, 1),
            DateStride(DateUnit.MONTH, 2),
            DateStride(DateUnit.MONTH, 3),
            DateStride(DateUnit.MONTH, 6),
        )
    private const val MAX_DATE_MARKS = 6
    private const val MAX_YEAR_STRIDES = 12

    private const val TARGET_STEPS = 3.0
    private const val MAX_TICKS = 50L
    private const val MAX_DATE_LABELS = 3
    private val NICE = listOf(1.0, 2.0, 2.5, 5.0, 10.0)
    private const val YEAR = 365L
    private val DAY_STRIDES = listOf(1L, 2L, 7L, 14L, 30L, 61L, 91L, 182L, YEAR)
}
