package com.mwbm.clearlist.core.featureslogic

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** The analytics charts' axes, as the iOS references show Swift Charts choosing them. */
class ChartScaleTest {
    @Test
    fun `the value axis runs from zero to a round number in about three steps`() {
        // Spending Over Time and Store Comparison for the UI-test receipts: £0, £20, £40, £60.
        assertEquals(ChartScale.Ticks(0.0, 60.0, 20.0), ChartScale.valueTicks(0.0, 42.17))
        assertEquals(listOf(0.0, 20.0, 40.0, 60.0), ChartScale.valueTicks(0.0, 42.17).values)
        // Calories by Category's 67%: 0%, 25%, 50%, 75%.
        assertEquals(ChartScale.Ticks(0.0, 75.0, 25.0), ChartScale.valueTicks(0.0, 66.7))
        assertEquals(ChartScale.Ticks(0.0, 4.0, 2.0), ChartScale.valueTicks(0.0, 3.2))
        val pence = ChartScale.valueTicks(0.0, 0.42)
        assertEquals(0.2, pence.step, 1e-12)
        assertEquals(0.6, pence.max, 1e-12)
        assertEquals(4, pence.values.size)
        // Zero is always on it, even when every value is above or below.
        assertEquals(ChartScale.Ticks(0.0, 150.0, 50.0), ChartScale.valueTicks(90.0, 130.0))
        assertEquals(ChartScale.Ticks(-20.0, 40.0, 20.0), ChartScale.valueTicks(-5.0, 30.0))
        // Nothing, or nothing usable, still draws an axis.
        assertEquals(ChartScale.Ticks(0.0, 1.0, 1.0), ChartScale.valueTicks(0.0, 0.0))
        assertEquals(ChartScale.Ticks(0.0, 1.0, 1.0), ChartScale.valueTicks(Double.NaN, Double.NaN))
    }

    @Test
    fun `steps are 1, 2, 2,5 or 5 times a power of ten`() {
        assertEquals(20.0, ChartScale.niceStep(14.06))
        assertEquals(25.0, ChartScale.niceStep(22.2))
        assertEquals(1.0, ChartScale.niceStep(1.0))
        assertEquals(10.0, ChartScale.niceStep(7.0))
        assertEquals(0.5, ChartScale.niceStep(0.3), 1e-12)
        assertEquals(2_500.0, ChartScale.niceStep(2_100.0))
    }

    @Test
    fun `date labels are at most three, evenly spread and centred`() {
        fun day(
            month: Int,
            day: Int,
        ) = LocalDate.of(2026, month, day).toEpochDay()
        // The weekly spending chart from 14 Sep to 26 Oct: 21 Sep, 5 Oct, 19 Oct, as iOS labels it.
        assertEquals(listOf(day(9, 21), day(10, 5), day(10, 19)), ChartScale.dayTicks(day(9, 14), day(10, 26)))
        assertEquals(listOf(day(10, 26)), ChartScale.dayTicks(day(10, 26), day(10, 26)))
        assertEquals(listOf(day(10, 1), day(10, 2)), ChartScale.dayTicks(day(10, 1), day(10, 3)))
        // 17 days: a week apart, centred.
        assertEquals(listOf(day(10, 6), day(10, 13)), ChartScale.dayTicks(day(10, 1), day(10, 18)))
        // Three years of months: a label a year; thirty years: one every ten.
        assertEquals(3, ChartScale.dayTicks(day(1, 1), day(1, 1) + 3 * 365).size)
        assertEquals(listOf(1_825L, 5_475L, 9_125L), ChartScale.dayTicks(0, 30 * 365))
    }
}
