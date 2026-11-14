package com.mwbm.clearlist.feature.trip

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
 * The Optimise Day sheet (holiday plan M9a §4.6, §5.3; iOS `OptimiseUITests`' captures "Optimise Day" and "Optimise Day applied") on the
 * travel seed's third day, in each style, light and dark: src/test/screenshots/optimise/<style>-<mode>.png, the result with the times the
 * stub service gave. Then at font scale 2.0 (the buttons stack), right to left, and, in the native style only, the loading state, "already
 * in the quickest order", the estimates footnote and the toast after "Use This Order". `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class OptimiseScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun optimiseResult() = compose.captureOptimise(style, dark, "optimise", OptimiseShot.RESULT)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }

        /** The native style, light and dark: the states that look the same in every style. */
        @JvmStatic
        fun nativeCases(): List<Array<Any>> = listOf(arrayOf<Any>(ClearlistStyle.NATIVE, false), arrayOf<Any>(ClearlistStyle.NATIVE, true))
    }
}

/** The same at font scale 2.0: "Use This Order" and "Keep Current Order" stack full width. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class OptimiseLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun optimiseAtFontScale2() = compose.captureOptimise(style, dark, "optimise-font-2", OptimiseShot.RESULT)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = OptimiseScreenshotTest.cases()
    }
}

/** Right to left: Cancel at the right edge, Use This Order first (right-most), the arrows at the left end of each moved row. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class OptimiseRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun optimiseRightToLeft() = compose.captureOptimise(style, dark, "optimise-rtl", OptimiseShot.RESULT, rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = OptimiseScreenshotTest.cases()
    }
}

/** The loading, "already in the quickest order", estimates and toast states, in the native style. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class OptimiseStatesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun optimiseLoading() = compose.captureOptimise(style, dark, "optimise-loading", OptimiseShot.LOADING)

    @Test
    fun optimiseAlready() = compose.captureOptimise(style, dark, "optimise-already", OptimiseShot.ALREADY)

    @Test
    fun optimiseEstimates() = compose.captureOptimise(style, dark, "optimise-estimates", OptimiseShot.ESTIMATES)

    @Test
    fun optimiseToast() = compose.captureOptimise(style, dark, "optimise-toast", OptimiseShot.TOAST)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = OptimiseScreenshotTest.nativeCases()
    }
}

private enum class OptimiseShot { RESULT, LOADING, ALREADY, ESTIMATES, TOAST }

private fun ComposeContentTestRule.captureOptimise(
    style: ClearlistStyle,
    dark: Boolean,
    directory: String,
    shot: OptimiseShot,
    rtl: Boolean = false,
) {
    val harness =
        TripHarness(
            TripGallery.travelSeed,
            withTravel = true,
            optimiseEstimatesOnly = shot == OptimiseShot.ESTIMATES,
            optimiseLoads = shot == OptimiseShot.LOADING,
        )
    val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
    val day = TripGallery.day(2)
    val routes = listOf(TripRoute.Day(london.id, day))
    // The sheet is open (or the order applied) before the screen draws, so no tap's ripple is caught mid-fade.
    harness.actions.optimise(london.id, day)
    if (shot == OptimiseShot.ALREADY || shot == OptimiseShot.TOAST) harness.actions.applyOptimised()
    if (shot == OptimiseShot.ALREADY) {
        harness.optimiseUndo = null
        harness.actions.optimise(london.id, day)
    }
    mainClock.autoAdvance = false
    setContentForCapture {
        TripFrame(style, dark, rtl) { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) }
    }
    // The sheet slides up, then rests.
    mainClock.advanceTimeBy(OPTIMISE_CAPTURE_MILLIS)
    captureRoot("src/test/screenshots/$directory/${style.raw}-${if (dark) "dark" else "light"}.png")
}

private const val OPTIMISE_CAPTURE_MILLIS = 1_000L
