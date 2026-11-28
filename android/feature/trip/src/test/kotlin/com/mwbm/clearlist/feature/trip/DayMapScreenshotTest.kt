package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeContentTestRule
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
 * The Day map sheet (holiday plan M9a §3.4; iOS `DayMapUITests`' capture "Day map") on the seeded "Spring tour" with places on more plans,
 * in each style, light and dark: src/test/screenshots/day-map/<style>-<mode>.png. The map is [RouteSchematic] (no tile is loaded); the
 * real MapLibre map is device-only. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class DayMapScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayMap() = compose.captureDayMap(style, dark, "")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** The same at font scale 2.0: the card stacks its button under the text and the map shrinks to 35%. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class DayMapLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayMapAtFontScale2() = compose.captureDayMap(style, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = DayMapScreenshotTest.cases()
    }
}

/** Right to left: the card's button, the rows' badges and the attribution start from the right edge; the route keeps its geography. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class DayMapRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayMapRightToLeft() = compose.captureDayMap(style, dark, "-rtl", rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = DayMapScreenshotTest.cases()
    }
}

private fun ComposeContentTestRule.captureDayMap(
    style: ClearlistStyle,
    dark: Boolean,
    suffix: String,
    rtl: Boolean = false,
) {
    val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
    val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
    val routes = listOf(TripRoute.Day(london.id, TripGallery.day(0)))
    mainClock.autoAdvance = false
    setContentForCapture {
        TripFrame(style, dark, rtl) {
            CompositionLocalProvider(LocalDayMapOpen provides true) {
                TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes)
            }
        }
    }
    // The sheet slides up, then rests.
    mainClock.advanceTimeBy(DAY_MAP_CAPTURE_MILLIS)
    captureRoot("src/test/screenshots/day-map$suffix/${style.raw}-${if (dark) "dark" else "light"}.png")
}

private const val DAY_MAP_CAPTURE_MILLIS = 1_000L
