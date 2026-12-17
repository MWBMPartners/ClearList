package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An AI suggestion's card (AI trips A2; iOS `TripAIDraftCard`) in four states, on the Native style, light and dark:
 * src/test/screenshots/trip-ai-card/<state>-<mode>.png. `check` compares them pixel for pixel. The card is drawn alone on the canvas,
 * 402 dp wide (the iPhone 17 Pro's width), as the agenda draws it between plans.
 *
 * SUGGESTED a timed draft with its place, travel estimate and reason, with Accept, Edit, Discard and Ask Group to Vote;
 * NEEDS_CHECKING an Idea whose place and route aren't confirmed ("Needs checking" with its warning icon);
 * POLL_OPEN a shared draft with its poll open: Interested (this account's vote) and Not for me, the tallies, and Close Voting;
 * DISCARDED the draft struck out with Undo Discard.
 */
private enum class AiShot(
    val raw: String,
) {
    SUGGESTED("suggested"),
    NEEDS_CHECKING("needs-checking"),
    POLL_OPEN("poll-open"),
    DISCARDED("discarded"),
}

private fun darkCases(): List<Array<Any>> = listOf(false, true).map { arrayOf<Any>(it) }

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripAiCardScreenshotTest(
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun suggested() = compose.captureAi(AiShot.SUGGESTED, dark)

    @Test
    fun needsChecking() = compose.captureAi(AiShot.NEEDS_CHECKING, dark)

    @Test
    fun pollOpen() = compose.captureAi(AiShot.POLL_OPEN, dark)

    @Test
    fun discarded() = compose.captureAi(AiShot.DISCARDED, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun cases(): List<Array<Any>> = darkCases()
    }
}

/** The same at font scale 2.0: the buttons wrap onto lines of their own and every line grows with the text. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class TripAiCardLargeTextScreenshotTest(
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun suggestedAtFontScale2() = compose.captureAi(AiShot.SUGGESTED, dark, "-font-2")

    @Test
    fun needsCheckingAtFontScale2() = compose.captureAi(AiShot.NEEDS_CHECKING, dark, "-font-2")

    @Test
    fun pollOpenAtFontScale2() = compose.captureAi(AiShot.POLL_OPEN, dark, "-font-2")

    @Test
    fun discardedAtFontScale2() = compose.captureAi(AiShot.DISCARDED, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun cases(): List<Array<Any>> = darkCases()
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.captureAi(
    shot: AiShot,
    dark: Boolean,
    suffix: String = "",
) {
    val stop = TripGallery.seed.londonStop
    val trip = TripGallery.seed.root.id
    val drafts = TripAiGallery.londonDrafts(stop.id, shared = true)
    val (draft, state) =
        when (shot) {
            AiShot.SUGGESTED -> drafts[0] to TripAiGallery.state(trip, drafts, TripAiMode.SHARED)
            AiShot.NEEDS_CHECKING -> {
                val idea = drafts[1].copy(place = null)
                idea to TripAiGallery.state(trip, listOf(idea), TripAiMode.SHARED)
            }
            AiShot.POLL_OPEN -> {
                val polled = drafts[0].copy(pollOpen = true, interested = 3, notInterested = 1, myVote = "yes")
                polled to TripAiGallery.state(trip, listOf(polled), TripAiMode.SHARED)
            }
            AiShot.DISCARDED -> {
                val gone = drafts[0].copy(status = "discarded")
                gone to TripAiGallery.state(trip, listOf(gone), TripAiMode.SHARED)
            }
        }
    setContentForCapture {
        ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
            Column(Modifier.background(ClearlistTheme.colors.canvas).padding(16.dp)) { Card(draft, state, stop.accentColorHex) }
        }
    }
    captureRoot("src/test/screenshots/trip-ai-card/${shot.raw}$suffix-${if (dark) "dark" else "light"}.png")
}

@Composable
private fun Card(
    draft: com.mwbm.clearlist.core.network.TripAiSuggestion,
    state: com.mwbm.clearlist.core.network.TripAiState,
    accentHex: String,
) {
    TripAiDraftCard(
        draft,
        state,
        TripGallery.LONDON,
        ClearlistTheme.tokens.listBaseColor(accentHex),
        busy = false,
        onAccept = {},
        onEdit = {},
        onDiscard = {},
        onPoll = {},
        onVote = {},
        onUndo = {},
    )
}
