package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Today's Day screen with the "Know when to leave" card above Now and next (holiday plan M9a §2.6; iOS `NowNextUITests`' capture "Know when
 * to leave card"), in each style, light and dark, on the seeded "Spring tour" in progress (its first day is today, the clock at 05:21):
 * src/test/screenshots/leave-prompt/<style>-<mode>.png. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class NowNextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun leavePromptCard() {
        val harness = TripHarness(TripSeed.build(TripGallery.TODAY, TripGallery.NOW, firstDayOffset = TripSeed.TODAY_OFFSET))
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val routes = listOf(TripRoute.Day(london.id, TripSeed.day(TripGallery.TODAY, 0, TripSeed.TODAY_OFFSET)))
        // The flip clock counts on for ever, so the capture stops the clock once the screen has drawn.
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture {
            TripFrame(style, dark) {
                CompositionLocalProvider(LocalLeavePrompt provides { LeavePromptCard(onTurnOn = {}, onNotNow = {}) }) {
                    TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes)
                }
            }
        }
        compose.mainClock.advanceTimeBy(CAPTURE_MILLIS)
        compose.captureRoot("src/test/screenshots/leave-prompt/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        private const val CAPTURE_MILLIS = 500L

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}
