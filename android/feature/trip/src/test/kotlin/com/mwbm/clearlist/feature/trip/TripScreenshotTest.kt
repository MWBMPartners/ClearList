package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The iPhone 17 Pro the iOS references were captured on, 402 x 874 pt, at 1.5x, in British English (the dates read "Sun 15 Nov"). */
const val TRIP_SCREENSHOT_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

private fun styleCases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }

private enum class Shot(
    val screen: String,
) {
    OVERVIEW("trip-overview"),

    /** The stop opens day by day (F1 §1): Day 1 of the seeded stop. */
    AGENDA("stop-agenda"),

    /** The Ideas chip's view and the All chip's continuous agenda (F1 §1.2). */
    IDEAS("stop-agenda-ideas"),
    ALL("stop-agenda-all"),
    DAY("trip-day"),
    EMPTY("trip-empty"),

    /** The London stop made a shared trip with votes (iOS `-clearlist.uiTestSeedVotes`, M9c §A6), this account's own vote on one idea. */
    VOTES("stop-agenda-votes"),
}

/**
 * The trip screens in each style, light and dark, on the seeded "Spring tour" at the time of iOS's captures (Trip overview, Stop
 * agenda Ideas at the top, Day screen, Empty trip in docs/plans/m5-shots), for review beside them:
 * src/test/screenshots/<screen>/<style>-<mode>.png. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun overview() = compose.capture(Shot.OVERVIEW, style, dark)

    @Test
    fun agenda() = compose.capture(Shot.AGENDA, style, dark)

    @Test
    fun agendaIdeas() = compose.capture(Shot.IDEAS, style, dark)

    @Test
    fun agendaAll() = compose.capture(Shot.ALL, style, dark)

    @Test
    fun day() = compose.capture(Shot.DAY, style, dark)

    @Test
    fun emptyTrip() = compose.capture(Shot.EMPTY, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = styleCases()
    }
}

/** The same screens at font scale 2.0: the chips, rail and cards grow with the text; a header's weather drops to a second line. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class TripLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun overviewAtFontScale2() = compose.capture(Shot.OVERVIEW, style, dark, "-font-2")

    @Test
    fun agendaAtFontScale2() = compose.capture(Shot.AGENDA, style, dark, "-font-2")

    @Test
    fun agendaIdeasAtFontScale2() = compose.capture(Shot.IDEAS, style, dark, "-font-2")

    @Test
    fun agendaAllAtFontScale2() = compose.capture(Shot.ALL, style, dark, "-font-2")

    @Test
    fun dayAtFontScale2() = compose.capture(Shot.DAY, style, dark, "-font-2")

    @Test
    fun emptyTripAtFontScale2() = compose.capture(Shot.EMPTY, style, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = styleCases()
    }
}

/**
 * The ideas board with votes (M9c §A6) in each style, light and dark: Borough Market with three votes of which this account's is
 * one (the accent pill, "3"), Camden Market with two of other people's, the Thames walk with none, and the crossed-out idea with no
 * button, under the "Most votes first" header. New images only: src/test/screenshots/stop-agenda-votes/.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripVotesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun stopAgendaWithVotes() = compose.capture(Shot.VOTES, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = styleCases()
    }
}

/** The same at font scale 2.0: the vote button goes under each idea's text. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class TripVotesLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun stopAgendaWithVotesAtFontScale2() = compose.capture(Shot.VOTES, style, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = styleCases()
    }
}

/** The overview and the agenda right to left: the timeline and the chips start from the right edge; the digits keep their order. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun overviewRightToLeft() = compose.capture(Shot.OVERVIEW, style, dark, "-rtl", rtl = true)

    @Test
    fun agendaRightToLeft() = compose.capture(Shot.AGENDA, style, dark, "-rtl", rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = styleCases()
    }
}

private fun ComposeContentTestRule.capture(
    shot: Shot,
    style: ClearlistStyle,
    dark: Boolean,
    suffix: String = "",
    rtl: Boolean = false,
) {
    val harness =
        when (shot) {
            Shot.EMPTY -> TripHarness(TripGallery.emptyTrip(), withWeather = false)
            Shot.VOTES -> TripGallery.votesSeed().let { TripHarness(it.seeded, initialVotes = it.withMyVote("Borough Market", others = 2)) }
            else -> TripHarness()
        }
    val london = harness.lists.firstOrNull { it.name == TripSeed.LONDON_NAME }
    val routes =
        when (shot) {
            Shot.AGENDA, Shot.IDEAS, Shot.ALL, Shot.VOTES -> listOf(TripRoute.Node(checkNotNull(london).id))
            Shot.DAY -> listOf(TripRoute.Day(checkNotNull(london).id, TripGallery.day(0)))
            else -> emptyList()
        }
    // The flip clock counts on for ever, so the capture stops the clock once the screen has drawn.
    mainClock.autoAdvance = false
    setContentForCapture {
        TripFrame(style, dark, rtl) { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) }
    }
    mainClock.advanceTimeBy(CAPTURE_MILLIS)
    // The stop opens on a day; the Ideas and All views (and the votes board, which is the Ideas) are one chip tap away.
    val chip =
        when (shot) {
            Shot.IDEAS, Shot.VOTES -> "day-chip-ideas"
            Shot.ALL -> "day-chip-all"
            else -> null
        }
    if (chip != null) {
        // The chip's click action, not a touch: a touch leaves a ripple that differs from run to run. The action's state write
        // reaches the recomposer only once the snapshot's changes are sent, which advancing the stopped clock never does (a
        // touch's injection does), so waitForIdle comes first; without it the capture keeps the day the stop opened on.
        onNodeWithTag(chip).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        mainClock.advanceTimeBy(CAPTURE_MILLIS)
        // The capture shows the view it is named for, or fails.
        onNodeWithTag(chip).assertIsSelected()
    }
    captureRoot("src/test/screenshots/${shot.screen}$suffix/${style.raw}-${if (dark) "dark" else "light"}.png")
}

private const val CAPTURE_MILLIS = 500L
