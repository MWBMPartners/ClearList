package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS FlipClockTests (FlipClockTests.swift, commit 82571ef1). `lowFrequencyDropsSeconds` is not ported:
 * Android always shows the seconds in the final day. `liveActivityRunsOnlyInTheFinalHour` is the notification window.
 */
class FlipClockTest {
    private val now = Instant.ofEpochSecond(1_800_000_000)

    private fun face(seconds: Double): FlipClockFace? = FlipClockFace.of(now.plusMillis((seconds * 1000).toLong()), now)

    private fun clock(
        h: Int,
        m: Int,
        s: Int,
    ) = face((h * 3600 + m * 60 + s).toDouble())

    @Test
    fun finalDayShowsHoursMinutesSecondsAndNoDays() {
        val f = clock(7, 0, 5)
        assertEquals(listOf(FlipClockUnit.HOURS, FlipClockUnit.MINUTES, FlipClockUnit.SECONDS), f?.groups?.map { it.unit })
        assertEquals("07:00:05", f?.text)
    }

    @Test
    fun aDayOrMoreShowsDaysHoursMinutes() {
        assertEquals("03:02:30", face((3 * 86_400 + 2 * 3_600 + 30 * 60 + 59).toDouble())?.text)
        assertEquals(listOf(FlipClockUnit.DAYS, FlipClockUnit.HOURS, FlipClockUnit.MINUTES), face(3 * 86_400.0)?.groups?.map { it.unit })
        assertEquals(listOf(1, 2, 0), face(120 * 86_400.0)?.groups?.first()?.digits)
    }

    @Test
    fun zeroAndPastHaveNoFace() {
        assertNull(face(0.0))
        assertNull(face(-30.0))
        assertNull(face(0.4))
        assertEquals("00:00:01", face(1.0)?.text)
    }

    @Test
    fun secondTickFlipsOnlyTheOnesCard() {
        assertEquals(setOf("seconds.0"), clock(12, 34, 18)!!.flippingCards(clock(12, 34, 19)))
    }

    @Test
    fun minuteRolloverFlipsMinutesAndBothSecondsCards() {
        assertEquals(setOf("minutes.0", "seconds.1", "seconds.0"), clock(12, 33, 59)!!.flippingCards(clock(12, 34, 0)))
    }

    @Test
    fun tenSecondsFlipsTwoCards() {
        assertEquals(setOf("seconds.1", "seconds.0"), clock(0, 0, 9)!!.flippingCards(clock(0, 0, 10)))
    }

    @Test
    fun dayBoundaryHidesDaysAndShowsSeconds() {
        val before = face(86_400.0)!!
        assertEquals("01:00:00", before.text)
        assertEquals(listOf(FlipClockUnit.DAYS, FlipClockUnit.HOURS, FlipClockUnit.MINUTES), before.groups.map { it.unit })
        val after = face(86_399.0)!!
        assertEquals("23:59:59", after.text)
        assertEquals(listOf(FlipClockUnit.HOURS, FlipClockUnit.MINUTES, FlipClockUnit.SECONDS), after.groups.map { it.unit })
        // Hours and minutes flip; the seconds are new and the days gone, so neither flips.
        assertEquals(setOf("hours.1", "hours.0", "minutes.1", "minutes.0"), after.flippingCards(before))
    }

    @Test
    fun noPreviousFaceFlipsNothing() {
        assertTrue(clock(1, 2, 3)!!.flippingCards(null).isEmpty())
    }

    @Test
    fun rolloverToZeroEndsTheFace() {
        assertNotNull(clock(0, 0, 1))
        assertNull(face(0.0))
    }

    @Test
    fun cardIdsKeepTheirPlaceWhenTheDayCountGrowsOrShrinks() {
        // 100 -> 99 days: the hundreds card goes, the others keep their ids.
        assertEquals(listOf("days.2", "days.1", "days.0"), face(100 * 86_400.0)!!.cards.take(3).map { it.id })
        assertEquals(listOf("days.1", "days.0"), face(99 * 86_400.0)!!.cards.take(2).map { it.id })
        assertEquals(setOf("days.1", "days.0"), face(99 * 86_400.0)!!.flippingCards(face(100 * 86_400.0)))
    }

    @Test
    fun reduceMotionCrossFades() {
        assertEquals(FlipClockMotion.CROSS_FADE, FlipClockMotion.resolve(reduceMotion = true))
        assertEquals(FlipClockMotion.FLIP, FlipClockMotion.resolve(reduceMotion = false))
        assertEquals(350, FlipClockMotion.FLIP_DURATION_MILLIS)
        assertEquals(250, FlipClockMotion.CROSS_FADE_DURATION_MILLIS)
    }

    @Test
    fun pulsesOnlyThroughTheFinalTenSeconds() {
        assertTrue(FlipClockMotion.pulses(10.0, false))
        assertTrue(FlipClockMotion.pulses(0.5, false))
        assertFalse(FlipClockMotion.pulses(11.0, false))
        assertFalse(FlipClockMotion.pulses(0.0, false))
        assertFalse(FlipClockMotion.pulses(5.0, true))
    }

    @Test
    fun scheduleKeepsItsCadence() {
        val event = now.plusSeconds(2 * 86_400 + 2)
        // Far out: each minute. Final day: each second (iOS CountdownSchedule, ported as EventText.countdownTicks).
        val far =
            EventText
                .countdownTicks(event, now)
                .take(3)
                .map {
                    java.time.Duration
                        .between(now, it)
                        .seconds
                }.toList()
        assertEquals(listOf(0L, 2L, 62L), far)
        val finalDay = event.minusMillis(10_500)
        val seconds =
            EventText
                .countdownTicks(event, finalDay)
                .take(3)
                .map {
                    java.time.Duration
                        .between(it, event)
                        .toMillis()
                }.toList()
        assertEquals(listOf(10_500L, 10_000L, 9_000L), seconds)
    }

    @Test
    fun notificationRunsOnlyInTheFinalHour() {
        assertTrue(EventCountdownWindow.isOpen(now.plusSeconds(3_600), now))
        assertFalse(EventCountdownWindow.isOpen(now.plusSeconds(3_601), now))
        assertFalse(EventCountdownWindow.isOpen(now, now))
        val picked =
            EventCountdownWindow.soonest(
                listOf("far" to now.plusSeconds(7_200), "b" to now.plusSeconds(1_800), "a" to now.plusSeconds(600)),
                now,
            )
        assertEquals("a", picked?.first)
        assertNull(EventCountdownWindow.soonest(listOf("far" to now.plusSeconds(7_200)), now))
    }
}
