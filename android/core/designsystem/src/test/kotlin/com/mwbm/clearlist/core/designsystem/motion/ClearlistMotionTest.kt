package com.mwbm.clearlist.core.designsystem.motion

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** SwiftUI springs as Compose springs (PLAN.md §2.4, inventory §3.13). */
class ClearlistMotionTest {
    @Test
    fun `stiffness is (2π over the response) squared`() {
        for (response in listOf(0.25, 0.3, 0.42, 1.0)) {
            assertEquals((2 * PI / response) * (2 * PI / response), ClearlistMotion.stiffness(response).toDouble(), 1e-3)
        }
    }

    @Test
    fun `presets keep iOS response and damping`() {
        // (spring, response, damping, stiffness from inventory §3.13).
        val presets =
            listOf(
                Triple(ClearlistMotion.standard<Float>(), 0.42 to 0.78, 224f),
                Triple(ClearlistMotion.snappy<Float>(), 0.3 to 0.72, 439f),
                Triple(ClearlistMotion.bouncy<Float>(), 0.34 to 0.58, 342f),
                Triple(ClearlistMotion.rowEntrance<Float>(), 0.45 to 0.75, 195f),
                Triple(ClearlistMotion.itemAdd<Float>(), 0.38 to 0.7, 273f),
                Triple(ClearlistMotion.checkboxBounce<Float>(), 0.28 to 0.45, 504f),
                Triple(ClearlistMotion.checkboxFill<Float>(), 0.3 to 0.6, 439f),
                Triple(ClearlistMotion.chipTap<Float>(), 0.3 to 0.55, 439f),
            )
        for ((spec, swift, rounded) in presets) {
            val (response, damping) = swift
            assertEquals(damping.toFloat(), spec.dampingRatio, 0f)
            assertEquals(ClearlistMotion.stiffness(response), spec.stiffness, 0f)
            assertEquals(rounded, spec.stiffness, 0.6f)
        }
    }

    /**
     * SwiftUI's spring is a mass-1 damped oscillator whose undamped period is the response, so an underdamped
     * spring crosses its target after half a damped period. The Compose spring must move the same way.
     */
    @Test
    fun `the compose spring moves like the swiftui spring`() {
        val response = 0.3
        val damping = 0.6
        val spec: SpringSpec<Float> = ClearlistMotion.iosSpring(response, damping)
        val animation = spec.vectorize(Float.VectorConverter)
        val start = AnimationVector1D(0f)
        val target = AnimationVector1D(1f)
        val velocity = AnimationVector1D(0f)
        val omega = 2 * PI / response
        val omegaD = omega * sqrt(1 - damping * damping)
        for (ms in listOf(20L, 60L, 120L, 200L, 300L)) {
            val t = ms / 1000.0
            // x(t) = 1 - e^(-ζωt) (cos ωd t + ζω/ωd sin ωd t), from rest at 0 towards 1.
            val expected =
                1 - exp(-damping * omega * t) * (kotlin.math.cos(omegaD * t) + damping * omega / omegaD * kotlin.math.sin(omegaD * t))
            val actual = animation.getValueFromNanos(ms * 1_000_000, start, target, velocity).value
            assertTrue("at $ms ms: $actual vs $expected", abs(actual - expected) < 0.01)
        }
    }

    @Test
    fun `swiftui timing curves`() {
        assertEquals(0.5f, ClearlistEasing.EaseInOut.transform(0.5f), 1e-4f)
        assertTrue(ClearlistEasing.EaseOut.transform(0.25f) > 0.25f)
        assertTrue(ClearlistEasing.EaseIn.transform(0.25f) < 0.25f)
    }

    @Test
    fun `durations from the iOS components`() {
        assertEquals(
            listOf(140, 380, 450, 200, 1000, 150, 350, 250, 120, 55, 6, 1000, 1100, 600, 150),
            with(ClearlistDurations) {
                listOf(
                    CHECKBOX_BOUNCE,
                    CONFETTI_TRAVEL,
                    CONFETTI_REMOVE,
                    ITEM_CHECKED_FADE,
                    COLLABORATOR_GLOW,
                    COLLABORATOR_GLOW_DELAY,
                    PROGRESS,
                    STYLE_PICK,
                    ROW_PRESS,
                    ROW_ENTRANCE_STAGGER,
                    ROW_ENTRANCE_MAX_STEPS,
                    EMPTY_HOME_BOB,
                    EMPTY_LIST_BOB,
                    MIC_PULSE,
                    ADD_BAR_EMOJI,
                )
            },
        )
        assertEquals(
            listOf(1.2f, 0.97f, 0.96f, 0.9f),
            with(ClearlistDurations) {
                listOf(CHECKBOX_BOUNCE_SCALE, ROW_PRESS_SCALE, TACTILE_PRESS_SCALE, TACTILE_PRESS_OPACITY)
            },
        )
    }
}
