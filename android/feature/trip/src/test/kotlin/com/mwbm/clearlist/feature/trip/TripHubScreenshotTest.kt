package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val HUB_QUALIFIERS = "en-rGB-w402dp-h1500dp-hdpi"

private fun hubStyles(): List<Array<Any>> =
    listOf(ClearlistStyle.NATIVE, ClearlistStyle.SOFT).flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }

private enum class HubShot(
    val screen: String,
) {
    HUB("trip-hub"),
    FACTS("trip-hub-facts"),
    CHANGE("trip-booking-change"),
    COPY("trip-copy"),
    STAY("trip-stay"),

    /** The hub at the top of the trip's own screens: over the stops, and over the days of a trip without any. */
    OVERVIEW("trip-hub-overview"),
    AGENDA("trip-hub-agenda"),
}

private fun ComposeContentTestRule.capture(
    shot: HubShot,
    style: ClearlistStyle,
    dark: Boolean,
    suffix: String = "",
    rtl: Boolean = false,
) {
    val fixture = HubFixture(oneStop = shot == HubShot.AGENDA)
    // With something typed, so that the fields, the journey and the map are in the picture.
    if (shot == HubShot.STAY) {
        val draft = fixture.draft()
        fixture.holds(
            draft.copy(
                bases = draft.bases.map { it.copy(checkIn = "15:00", checkOut = "11:00", minNights = 1) },
                legs = listOfNotNull(draft.activities.firstOrNull()?.let { StayDraft.Leg("b1", it.item, 25) }),
                mode = "walk",
                longest = 20,
            ),
        )
    }
    val content: @Composable () -> Unit = {
        when (shot) {
            HubShot.HUB ->
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TripHubCards(fixture.ui, fixture.harness.state.access, TripHubTaps(), Modifier)
                }
            HubShot.FACTS -> TripFactsSheet(fixture.ui, fixture) {}
            HubShot.CHANGE -> BookingChangeSheet(fixture.museumId, fixture.ui, true, fixture) {}
            HubShot.COPY -> TripCopySheet(fixture.ui, fixture, {}) {}
            HubShot.STAY -> StaySheet(fixture.ui, true, StayPlaceSearch(), fixture) {}
            HubShot.OVERVIEW, HubShot.AGENDA ->
                TripScreen(fixture.harness.state, fixture.harness.actions, onBack = {}, hub = fixture.screen)
        }
    }
    // The trip's flip clock counts on for ever, so the capture stops the clock once the screen has drawn.
    val running = shot == HubShot.OVERVIEW || shot == HubShot.AGENDA
    if (running) mainClock.autoAdvance = false
    setContentForCapture { TripFrame(style, dark, rtl) { content() } }
    if (running) mainClock.advanceTimeBy(500)
    val taps =
        when (shot) {
            HubShot.STAY -> listOf("stay-compare", "stay-review")
            else -> emptyList()
        }
    for (tag in taps) {
        // The action without a touch: a ripple caught part way differs from run to run.
        onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }
    captureRoot("src/test/screenshots/${shot.screen}$suffix/${style.raw}-${if (dark) "dark" else "light"}.png")
}

/** V2's trip screens in Native and Soft, light and dark: src/test/screenshots/trip-hub*, trip-booking-change, trip-copy, trip-stay. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HUB_QUALIFIERS)
class TripHubScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hub() = compose.capture(HubShot.HUB, style, dark)

    @Test
    fun facts() = compose.capture(HubShot.FACTS, style, dark)

    @Test
    fun change() = compose.capture(HubShot.CHANGE, style, dark)

    @Test
    fun copy() = compose.capture(HubShot.COPY, style, dark)

    @Test
    fun overview() = compose.capture(HubShot.OVERVIEW, style, dark)

    @Test
    fun agenda() = compose.capture(HubShot.AGENDA, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = hubStyles()
    }
}

/** Where to stay in all five styles, on a screen tall enough to hold its inputs, map, options and preview. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h3600dp-hdpi")
class TripStayScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun stay() = compose.capture(HubShot.STAY, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** The same at font scale 2.0 and right to left. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HUB_QUALIFIERS, fontScale = 2.0f)
class TripHubLargeTextScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hub() = compose.capture(HubShot.HUB, style, false, "-font-2")

    @Test
    fun facts() = compose.capture(HubShot.FACTS, style, false, "-font-2")

    @Test
    fun change() = compose.capture(HubShot.CHANGE, style, false, "-font-2")

    @Test
    fun copy() = compose.capture(HubShot.COPY, style, false, "-font-2")

    @Test
    fun stay() = compose.capture(HubShot.STAY, style, false, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = listOf(arrayOf<Any>(ClearlistStyle.NATIVE), arrayOf<Any>(ClearlistStyle.SOFT))
    }
}

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HUB_QUALIFIERS)
class TripHubRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hub() = compose.capture(HubShot.HUB, style, false, "-rtl", rtl = true)

    @Test
    fun facts() = compose.capture(HubShot.FACTS, style, false, "-rtl", rtl = true)

    @Test
    fun change() = compose.capture(HubShot.CHANGE, style, false, "-rtl", rtl = true)

    @Test
    fun copy() = compose.capture(HubShot.COPY, style, false, "-rtl", rtl = true)

    @Test
    fun stay() = compose.capture(HubShot.STAY, style, false, "-rtl", rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = listOf(arrayOf<Any>(ClearlistStyle.NATIVE), arrayOf<Any>(ClearlistStyle.SOFT))
    }
}

/** The narrowest phone, at font scale 2.0 too: what would clip shows here first. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w320dp-h1500dp-hdpi", fontScale = 2.0f)
class TripHubNarrowScreenshotTest(
    private val shot: String,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrow() = compose.capture(HubShot.valueOf(shot), ClearlistStyle.NATIVE, false, "-320")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = HubShot.entries.map { arrayOf<Any>(it.name) }
    }
}
