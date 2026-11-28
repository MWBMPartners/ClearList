package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private enum class TravelShot(
    val screen: String,
    val dayOffset: Int,
    /** Open the menu of the gap to this plan before capturing. */
    val menuOf: String? = null,
) {
    GAPS("travel-day", 0),
    LATE("travel-late", 1),
    MENU("travel-menu", 0, menuOf = "walking to Tower of London"),
}

/**
 * The travel gap rows (holiday plan M6) in each style, light and dark, at the time of iOS's captures (Day screen with gap rows,
 * Late warning, Gap menu in docs/plans/m6-shots): src/test/screenshots/<screen>/<style>-<mode>.png. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TravelScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayWithGapRows() = compose.captureTravel(TravelShot.GAPS, style, dark)

    @Test
    fun lateWarning() = compose.captureTravel(TravelShot.LATE, style, dark)

    @Test
    fun modeMenu() = compose.captureTravel(TravelShot.MENU, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** The same at font scale 2.0: the row grows with the text. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class TravelLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayWithGapRowsAtFontScale2() = compose.captureTravel(TravelShot.GAPS, style, dark, "-font-2")

    @Test
    fun lateWarningAtFontScale2() = compose.captureTravel(TravelShot.LATE, style, dark, "-font-2")

    @Test
    fun modeMenuAtFontScale2() = compose.captureTravel(TravelShot.MENU, style, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = TravelScreenshotTest.cases()
    }
}

/** Right to left: the gap row starts from the right edge beside the rail; the digits keep their order. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TravelRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayWithGapRowsRightToLeft() = compose.captureTravel(TravelShot.GAPS, style, dark, "-rtl", rtl = true)

    @Test
    fun lateWarningRightToLeft() = compose.captureTravel(TravelShot.LATE, style, dark, "-rtl", rtl = true)

    @Test
    fun modeMenuRightToLeft() = compose.captureTravel(TravelShot.MENU, style, dark, "-rtl", rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = TravelScreenshotTest.cases()
    }
}

private fun ComposeContentTestRule.captureTravel(
    shot: TravelShot,
    style: ClearlistStyle,
    dark: Boolean,
    suffix: String = "",
    rtl: Boolean = false,
) {
    val harness = TripHarness(TripGallery.travelSeed, withTravel = true)
    val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
    val routes = listOf(TripRoute.Day(london.id, TripGallery.day(shot.dayOffset)))
    val menuOf = shot.menuOf
    // The plan the menu's gap starts from (the gap to [menuOf]): its menu opens with the screen.
    val menuFrom =
        menuOf?.let { name ->
            val plans = harness.items.getValue(london.id).filter { it.dayDate == TripGallery.day(shot.dayOffset) && !it.isCrossedOut }
            val next = plans.first { it.name == name.removePrefix("walking to ") }
            plans[plans.indexOf(next) - 1].id.toString().lowercase()
        }
    mainClock.autoAdvance = false
    setContentForCapture {
        androidx.compose.runtime.CompositionLocalProvider(LocalTravelMenuOpen provides menuFrom) {
            TripFrame(style, dark, rtl) { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) }
        }
    }
    mainClock.advanceTimeBy(TRAVEL_CAPTURE_MILLIS)
    val path = "src/test/screenshots/${shot.screen}$suffix/${style.raw}-${if (dark) "dark" else "light"}.png"
    if (menuOf == null) captureRoot(path) else captureScreen(path)
}

private const val TRAVEL_CAPTURE_MILLIS = 2_000L
