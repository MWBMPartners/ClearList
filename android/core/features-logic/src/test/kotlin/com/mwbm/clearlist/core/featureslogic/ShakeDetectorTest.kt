package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shake that opens "Forgotten something?" (iOS `UIEvent.EventSubtype.motionShake`, UtilitiesExtensions.swift:
 * 179-197), from Android's accelerometer readings ([ShakeTraces], 20 ms apart, gravity included): two swings past
 * ≈2.7 g within a second are a shake; a phone lying still, carried while walking, or set down hard isn't one; a shake
 * kept up counts again only after half a second.
 */
class ShakeDetectorTest {
    /** The times (ms from the trace's start) at which [trace] is taken for a shake. */
    private fun shakes(trace: String): List<Long> {
        val detector = ShakeDetector()
        return ShakeTraces.readings(trace).mapNotNull { (time, xyz) ->
            time.takeIf { detector.reading(time, xyz[0], xyz[1], xyz[2]) }
        }
    }

    @Test
    fun `a phone lying still or carried while walking never shakes`() {
        assertEquals(emptyList(), shakes(ShakeTraces.RESTING))
        assertEquals(emptyList(), shakes(ShakeTraces.WALKING))
    }

    @Test
    fun `shaking it side to side is a shake within a fifth of a second of starting`() {
        val shakes = shakes(ShakeTraces.SHAKE)
        // The shake starts 300 ms in; its first two swings past 2.7 g come 62 and 187 ms later (sampled every 20 ms).
        assertEquals(480L, shakes.first())
        assertTrue(shakes.size in 1..2, "$shakes")
    }

    @Test
    fun `a shake kept up counts again only after half a second`() {
        val shakes = shakes(ShakeTraces.LONG_SHAKE)
        assertEquals(listOf(380L, 1_000L, 1_620L, 2_260L), shakes)
        assertTrue(shakes.zipWithNext().all { (a, b) -> b - a >= ShakeDetector.SLOP_MILLIS })
    }

    @Test
    fun `a phone set down hard jolts past 2_7 g once, which isn't a shake`() {
        assertEquals(emptyList(), shakes(ShakeTraces.KNOCK))
    }

    @Test
    fun `the threshold is 2_7 g of the whole acceleration, gravity included, in any direction`() {
        val g = ShakeDetector.STANDARD_GRAVITY.toFloat()
        // Just under, twice: nothing. Just over, twice within a second, along any axis: a shake.
        val under = ShakeDetector()
        assertEquals(false, under.reading(0, 2.69f * g, 0f, 0f))
        assertEquals(false, under.reading(20, 0f, 0f, 0f))
        assertEquals(false, under.reading(40, 0f, 2.69f * g, 0f))
        val over = ShakeDetector()
        assertEquals(false, over.reading(0, 0f, 0f, 2.71f * g))
        assertEquals(false, over.reading(20, 0f, 0f, g))
        assertEquals(true, over.reading(1_000, -1.6f * g, 0f, -2.2f * g))
        // Two swings more than a second apart: each starts again.
        val slow = ShakeDetector()
        slow.reading(0, 3f * g, 0f, 0f)
        slow.reading(20, 0f, g, 0f)
        assertEquals(false, slow.reading(1_001, 3f * g, 0f, 0f))
        slow.reading(1_021, 0f, g, 0f)
        assertEquals(true, slow.reading(1_100, 3f * g, 0f, 0f))
    }
}
