package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.network.TripAiConsent
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiRun
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * The Suggest Itinerary sheet's steps (AI trips A3; iOS `TripAISheet`) over the seeded trip, Native style, light:
 * src/test/screenshots/trip-ai-sheet/<step>.png, each reached by the taps a person makes. `check` compares them pixel for pixel.
 *
 * SCOPE "What should we plan?" with Whole Trip chosen; FIX a stop without dates named with Edit Details and Next off; CONSENT the words
 * and the data link; QUESTIONS the form (two interests chosen); PROGRESS the stages, the second one running; OTHER another admin's run;
 * READY "2 suggestions are ready"; FAILED the run's own words with Try Again; PREVIEW "View Data Being Shared".
 */
private enum class SheetShot(
    val raw: String,
) {
    SCOPE("scope"),
    FIX("scope-fix-stop"),
    CONSENT("consent"),
    PREVIEW("data-preview"),
    QUESTIONS("questions"),
    QUESTIONS_END("questions-end"),
    PROGRESS("progress"),
    OTHER("other-run"),
    READY("done-ready"),
    FAILED("done-failed"),
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripAiSheetScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun scope() = compose.captureSheet(SheetShot.SCOPE)

    @Test
    fun fixStop() = compose.captureSheet(SheetShot.FIX)

    @Test
    fun consent() = compose.captureSheet(SheetShot.CONSENT)

    @Test
    fun dataPreview() = compose.captureSheet(SheetShot.PREVIEW)

    @Test
    fun questions() = compose.captureSheet(SheetShot.QUESTIONS)

    @Test
    fun questionsEnd() = compose.captureSheet(SheetShot.QUESTIONS_END)

    @Test
    fun progress() = compose.captureSheet(SheetShot.PROGRESS)

    @Test
    fun otherRun() = compose.captureSheet(SheetShot.OTHER)

    @Test
    fun doneReady() = compose.captureSheet(SheetShot.READY)

    @Test
    fun doneFailed() = compose.captureSheet(SheetShot.FAILED)
}

/** The same at font scale 2.0: rows wrap, Generate Suggestions stays under the form, the bar's buttons keep their words. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class TripAiSheetLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun scopeAtFontScale2() = compose.captureSheet(SheetShot.SCOPE, "-font-2")

    @Test
    fun fixStopAtFontScale2() = compose.captureSheet(SheetShot.FIX, "-font-2")

    @Test
    fun consentAtFontScale2() = compose.captureSheet(SheetShot.CONSENT, "-font-2")

    @Test
    fun dataPreviewAtFontScale2() = compose.captureSheet(SheetShot.PREVIEW, "-font-2")

    @Test
    fun questionsAtFontScale2() = compose.captureSheet(SheetShot.QUESTIONS, "-font-2")

    @Test
    fun questionsEndAtFontScale2() = compose.captureSheet(SheetShot.QUESTIONS_END, "-font-2")

    @Test
    fun progressAtFontScale2() = compose.captureSheet(SheetShot.PROGRESS, "-font-2")

    @Test
    fun otherRunAtFontScale2() = compose.captureSheet(SheetShot.OTHER, "-font-2")

    @Test
    fun doneReadyAtFontScale2() = compose.captureSheet(SheetShot.READY, "-font-2")

    @Test
    fun doneFailedAtFontScale2() = compose.captureSheet(SheetShot.FAILED, "-font-2")
}

/** [captureSheet]'s suffix for the per-style set, which keeps Native light out of the existing Native-only folder. */
private const val STYLED = "-styled"

/**
 * The sheet's steps in each of the five styles, light and dark (src/test/screenshots/trip-ai-sheet-styles/<step>-<style>-<mode>.png):
 * the scope, the consent words, the questions and the ready screen (docs/STYLE_COVERAGE.md).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripAiSheetStylesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun scope() = compose.captureSheet(SheetShot.SCOPE, STYLED, style, dark)

    @Test
    fun consent() = compose.captureSheet(SheetShot.CONSENT, STYLED, style, dark)

    @Test
    fun dataPreview() = compose.captureSheet(SheetShot.PREVIEW, STYLED, style, dark)

    @Test
    fun questions() = compose.captureSheet(SheetShot.QUESTIONS, STYLED, style, dark)

    @Test
    fun progress() = compose.captureSheet(SheetShot.PROGRESS, STYLED, style, dark)

    @Test
    fun doneReady() = compose.captureSheet(SheetShot.READY, STYLED, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * The Edit Suggestion sheet (a draft's Edit button; iOS `TripAIDraftEditSheet`) in each of the five styles, light and dark
 * (src/test/screenshots/trip-ai-sheet-styles/edit-<style>-<mode>.png): the Hyde Park walk's draft over the London stop's first day.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripAiEditSheetStylesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun editSuggestion() {
        val seeded = TripGallery.seed
        val stop = seeded.londonStop
        val drafts = TripAiGallery.londonDrafts(stop.id, shared = false)
        val h = TripHarness(seeded, initialAi = TripAiGallery.state(seeded.root.id, drafts, TripAiMode.LOCAL))
        compose.setContentForCapture { TripFrame(style, dark) { TripScreen(h.state, h.actions, onBack = {}) } }
        compose.onNodeWithTag("stop-card-${stop.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        compose.tap("day-chip-${TripGallery.day(0)}")
        compose.tap("trip-ai-edit-${TripAiGallery.uuid(1)}")
        compose.onNodeWithTag("trip-ai-edit-sheet").assertExists()
        compose.mainClock.advanceTimeBy(500)
        compose.captureRoot("src/test/screenshots/trip-ai-sheet-styles/edit-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/** Taps by the control's own action, so no press ripple is left fading in the capture. */
private fun ComposeContentTestRule.tap(tag: String) {
    runCatching { onNodeWithTag(tag).performScrollTo() }
    onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    waitForIdle()
}

private fun ComposeContentTestRule.captureSheet(
    shot: SheetShot,
    suffix: String = "",
    style: ClearlistStyle = ClearlistStyle.NATIVE,
    dark: Boolean = false,
) {
    val seeded = TripGallery.seed
    val trip = seeded.root.id
    val sam = UUID.fromString("00000000-0000-4000-8000-0000000000bb")
    val other =
        TripAiRun(
            id = TripAiGallery.id(95),
            status = "generating",
            stage = "places",
            mine = false,
            requestedBy = sam,
            createdAt = TripAiGallery.SERVER_TIME,
            updatedAt = TripAiGallery.SERVER_TIME,
        )
    val always = shot == SheetShot.READY || shot == SheetShot.FAILED
    val base: TripAiState =
        TripAiGallery
            .state(trip, emptyList(), TripAiMode.SHARED)
            .copy(
                consent = TripAiConsent(always, if (always) TripAiGallery.SERVER_TIME else null),
                run =
                    if (shot ==
                        SheetShot.OTHER
                    ) {
                        other
                    } else {
                        null
                    },
            )
    val h = TripHarness(seeded, initialAi = base)
    h.aiNames[sam] = "Sam"
    // Another admin's run stays where it is; a run of this person's moves a stage a second.
    if (shot == SheetShot.OTHER) h.aiSource.advancesRuns = false
    if (shot == SheetShot.FIX) {
        val bare =
            seeded.lists
                .first {
                    it.parentListId != null
                }.copy(id = UUID.randomUUID(), name = "Lisbon", eventDate = null, eventEndDate = null)
        h.lists = h.lists + bare
    }
    setContentForCapture { TripFrame(style, dark) { TripScreen(h.state, h.actions, onBack = {}) } }
    tap("trip-ai-generate")
    when (shot) {
        SheetShot.SCOPE, SheetShot.FIX, SheetShot.OTHER -> Unit
        SheetShot.CONSENT, SheetShot.PREVIEW -> {
            tap("trip-ai-next")
            if (shot == SheetShot.PREVIEW) tap("trip-ai-view-data")
        }
        else -> {
            tap("trip-ai-next")
            if (!always) tap("trip-ai-allow-once")
            tap("trip-ai-interest-culture")
            tap("trip-ai-interest-food")
            if (shot == SheetShot.QUESTIONS_END) {
                // To the very end of the form, under the Generate Suggestions button.
                repeat(6) {
                    onNodeWithTag("trip-ai-sheet").performTouchInput { swipeUp() }
                    waitForIdle()
                }
            }
            if (shot != SheetShot.QUESTIONS && shot != SheetShot.QUESTIONS_END) {
                tap("trip-ai-start")
                mainClock.advanceTimeBy(1_100)
                waitForIdle()
            }
            if (shot == SheetShot.READY) {
                repeat(4) {
                    mainClock.advanceTimeBy(1_100)
                    waitForIdle()
                }
            }
            if (shot == SheetShot.FAILED) {
                val held =
                    h.aiSource.held.value
                        .getValue(trip)
                h.aiSource.advancesRuns = false
                h.aiSource.held.value =
                    mapOf(
                        trip to
                            held.copy(
                                run = held.run!!.copy(status = "failed", error = "provider_unavailable"),
                                serverTime = held.serverTime.plusSeconds(9),
                            ),
                    )
                mainClock.advanceTimeBy(1_100)
                waitForIdle()
            }
        }
    }
    // The sheet has settled by now; the progress steps keep the stage they show.
    if (shot != SheetShot.PROGRESS) mainClock.advanceTimeBy(500)
    val file =
        if (style == ClearlistStyle.NATIVE && !dark && suffix != STYLED) {
            "trip-ai-sheet/${shot.raw}$suffix-light.png"
        } else {
            "trip-ai-sheet-styles/${shot.raw}-${style.raw}-${if (dark) "dark" else "light"}.png"
        }
    captureRoot("src/test/screenshots/$file")
}
