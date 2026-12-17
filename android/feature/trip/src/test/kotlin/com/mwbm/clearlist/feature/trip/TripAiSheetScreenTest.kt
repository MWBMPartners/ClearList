package com.mwbm.clearlist.feature.trip

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.network.TripAiConsent
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiRun
import com.mwbm.clearlist.core.network.TripAiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * The Suggest Itinerary sparkle and sheet on the trip's screens (AI trips A3). The first two are ports of iOS's `TripAISheetUITests`
 * (ClearlistUITests/TripAISheetUITests.swift, same names) on the seeded "Spring tour"; the rest cover what a person meets on the way:
 * the scope's problems and the wait for unsent changes, another admin's run, a failed run and Try Again, closing during the questions,
 * Replace Unaccepted Suggestions and 48 dp targets. The screens are drawn over [TripHarness], whose AI source answers as the server
 * does ([TripAiGallery.after]). No network.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h1400dp")
class TripAiSheetScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val seeded = TripGallery.seed
    private val trip get() = seeded.root.id

    private fun state(
        drafts: List<com.mwbm.clearlist.core.network.TripAiSuggestion> = emptyList(),
        mode: TripAiMode = TripAiMode.SHARED,
        canManage: Boolean = true,
        available: Boolean = true,
        always: Boolean = false,
        run: TripAiRun? = null,
    ): TripAiState =
        TripAiGallery
            .state(trip, drafts, mode, canManage, available)
            .copy(consent = TripAiConsent(always, if (always) TripAiGallery.SERVER_TIME else null), run = run)

    private fun open(h: TripHarness) {
        compose.setContent { TripFrame { TripScreen(h.state, h.actions, onBack = {}) } }
        compose.waitForIdle()
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun tap(tag: String) {
        // A row in the sheet's scrolling form is brought into view; a bar's button has no scroll above it.
        runCatching { compose.onNodeWithTag(tag).performScrollTo() }
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun shows(text: String) =
        compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun stage(tag: String) =
        compose
            .onAllNodes(hasTestTag(tag))
            .fetchSemanticsNodes()
            .first()
            .config
            .getOrNull(SemanticsProperties.StateDescription)

    // The iOS UI tests

    /** Sparkle, scope, consent, questions, Generate, the progress stages, then the ready run and Done. */
    @Test
    fun testTheSheetWalksFromScopeThroughConsentAndQuestionsToDone() {
        val h = TripHarness(seeded, initialAi = state())
        open(h)
        assertTrue(exists("trip-ai-generate"))
        tap("trip-ai-generate")
        assertTrue(exists("trip-ai-sheet"))
        assertTrue(exists("trip-ai-scope-wholeTrip"))
        // "This Stop" is only offered from a stop.
        assertFalse(exists("trip-ai-scope-thisStop"))
        tap("trip-ai-next")
        // The consent comes first, in words; nothing has been sent.
        assertTrue(shows("Share This Trip With AI?"))
        assertTrue(shows("Everyone on the trip can see the suggestions and vote."))
        assertTrue(h.aiSource.performed.isEmpty())
        tap("trip-ai-allow-once")
        assertEquals(TripAiAction.Consent(com.mwbm.clearlist.core.network.TripAiConsentMode.ONCE), h.aiSource.performed.first())
        // The server's interests, in its order; Generate waits for at least one.
        assertTrue(exists("trip-ai-interest-culture"))
        runCatching { compose.onNodeWithTag("trip-ai-start").performScrollTo() }
        compose.onNodeWithTag("trip-ai-start").assert(isEnabled().not())
        tap("trip-ai-interest-food")
        compose.onNodeWithTag("trip-ai-start").assert(isEnabled())
        tap("trip-ai-start")
        // Progress: the stages, a stage a second (the seed's pace).
        assertTrue(exists("trip-ai-stage-model"))
        assertEquals("In progress", stage("trip-ai-stage-model"))
        assertEquals("Waiting", stage("trip-ai-stage-publish"))
        compose.mainClock.advanceTimeBy(1_100)
        compose.waitForIdle()
        assertEquals("Done", stage("trip-ai-stage-model"))
        assertEquals("In progress", stage("trip-ai-stage-places"))
        repeat(4) {
            compose.mainClock.advanceTimeBy(1_100)
            compose.waitForIdle()
        }
        assertTrue(exists("trip-ai-result"))
        assertTrue(shows("2 suggestions are ready"))
        tap("trip-ai-done")
        assertFalse(exists("trip-ai-sheet"))
    }

    /** Cancel closes the sheet; without the feature (or for someone who can't manage) there is no sparkle at all. */
    @Test
    fun testCancelClosesAndWithoutTheFeatureThereIsNoSparkle() {
        val h = TripHarness(seeded, initialAi = state())
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-cancel")
        assertFalse(exists("trip-ai-sheet"))
        // Nothing was started, so nothing is cancelled.
        assertTrue(h.aiSource.performed.isEmpty())
    }

    /**
     * The whole path on the seeded trip, with no server (iOS `testSuggestItineraryEndToEndFromSparkleToAPlan`): the sparkle on the stop,
     * This Stop, the consent, the questions, a generate that moves a stage a read until it is ready, the new card in the stop's Ideas,
     * Accept, and the plan row on the scope's first day. The fake transport is [FakeTripAi]'s canned run.
     */
    @Test
    fun testSuggestItineraryEndToEndFromSparkleToAPlan() {
        val h = TripHarness(seeded, initialAi = state(mode = TripAiMode.LOCAL)).also { it.aiApplies = true }
        val london = seeded.londonStop
        compose.setContent { TripFrame { TripScreen(h.state, h.actions, onBack = {}) } }
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        compose.onNodeWithTag("day-chip-ideas").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        assertTrue("The sparkle is on the stop too", exists("trip-ai-generate"))
        tap("trip-ai-generate")
        assertTrue(exists("trip-ai-next"))
        assertTrue("Opened from a stop it offers This Stop", exists("trip-ai-scope-thisStop"))
        tap("trip-ai-scope-thisStop")
        tap("trip-ai-next")
        assertTrue("Consent comes before the questions", exists("trip-ai-allow-once"))
        tap("trip-ai-allow-once")
        assertTrue(exists("trip-ai-interest-culture"))
        tap("trip-ai-interest-culture")
        compose.onNodeWithTag("trip-ai-start").assert(isEnabled())
        tap("trip-ai-start")
        assertTrue("The run is going", exists("trip-ai-cancel-generation"))
        repeat(6) {
            compose.mainClock.advanceTimeBy(1_100)
            compose.waitForIdle()
        }
        assertTrue("The run finishes", exists("trip-ai-result"))
        assertTrue(shows("2 suggestions are ready"))
        tap("trip-ai-done")
        assertFalse("The sheet closes", exists("trip-ai-sheet"))

        assertTrue(exists("trip-ai-ideas"))
        val tate = TripAiGallery.uuid(91)
        val card =
            checkNotNull(compose.onAllNodes(hasTestTag("trip-ai-suggestion-$tate")).fetchSemanticsNodes().firstOrNull()) { "no card" }
        val words = card.config.getOrNull(SemanticsProperties.ContentDescription)!!.first()
        assertTrue(words, words.startsWith("AI suggestion, Tate Modern") && words.endsWith(", not confirmed"))
        val accepted = UUID.nameUUIDFromBytes("accepted/${TripAiGallery.id(91)}".toByteArray())
        assertFalse("A draft is not a plan", h.items.values.any { all -> all.any { it.name == "Tate Modern" } })
        tap("trip-ai-accept-$tate")
        assertFalse("The card is gone", exists("trip-ai-suggestion-$tate"))
        // The run gave it the first day of the scope, so the accepted plan sits on that day (an Idea has no day).
        val plan = h.items.getValue(london.id).first { it.id == accepted }
        assertEquals("Tate Modern", plan.name)
        val day = checkNotNull(plan.dayDate)
        compose.onNodeWithTag("day-chip-$day").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        assertTrue("An ordinary plan row took its place on the day", exists("plan-$accepted"))
    }

    private fun assertNoSparkle(h: TripHarness) {
        open(h)
        assertFalse(exists("trip-ai-generate"))
    }

    @Test
    fun `there is no sparkle on a server without the feature`() = assertNoSparkle(TripHarness(seeded))

    @Test
    fun `there is no sparkle while the switch is off for this person`() =
        assertNoSparkle(TripHarness(seeded, initialAi = state(available = false)))

    @Test
    fun `there is no sparkle for an editor or a viewer`() = assertNoSparkle(TripHarness(seeded, initialAi = state(canManage = false)))

    @Test
    fun `there is no sparkle signed out`() = assertNoSparkle(TripHarness(seeded, initialAi = state()).also { it.aiSignedIn = false })

    @Test
    fun `there is no sparkle before the probe has answered`() =
        assertNoSparkle(
            TripHarness(seeded, initialAi = state()).also {
                it.aiAvailable =
                    null
            },
        )

    @Test
    fun `there is no sparkle on a read-only trip`() = assertNoSparkle(TripHarness(seeded, initialAi = state()).also { it.readOnly = true })

    // What a person meets on the way

    @Test
    fun `a stop without dates is named with Edit Details and blocks Next`() {
        val bare =
            seeded.lists
                .first {
                    it.parentListId != null
                }.copy(id = UUID.randomUUID(), name = "Lisbon", eventDate = null, eventEndDate = null)
        val h = TripHarness(seeded, initialAi = state())
        h.lists = h.lists + bare
        open(h)
        tap("trip-ai-generate")
        assertTrue(exists("trip-ai-fix-stop"))
        assertTrue(shows("Some stops need dates or a place"))
        assertTrue(shows("Lisbon"))
        compose.onNodeWithTag("trip-ai-next").assert(isEnabled().not())
        // The label a screen reader hears names the stop.
        val label =
            compose
                .onAllNodes(
                    hasTestTag("trip-ai-fix-stop"),
                ).fetchSemanticsNodes()
                .first()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(listOf("Edit Details, Lisbon"), label)
    }

    @Test
    fun `unsent changes hold Next with Waiting for your changes to sync until they are sent`() {
        val h = TripHarness(seeded, initialAi = state()).also { it.aiUnsent = true }
        open(h)
        tap("trip-ai-generate")
        assertTrue(exists("trip-ai-waiting"))
        assertTrue(shows("Waiting for your changes to sync"))
        compose.onNodeWithTag("trip-ai-next").assert(isEnabled().not())
        h.aiUnsent = false
        // Looked at again every two seconds.
        compose.mainClock.advanceTimeBy(2_100)
        compose.waitForIdle()
        assertFalse(exists("trip-ai-waiting"))
        compose.onNodeWithTag("trip-ai-next").assert(isEnabled())
    }

    @Test
    fun `another admin's run shows who is generating, with no Generate, and Cancel Generation works`() {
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
        val h = TripHarness(seeded, initialAi = state(run = other)).also { it.aiNames[sam] = "Sam" }
        open(h)
        tap("trip-ai-generate")
        assertTrue(shows("Sam is generating suggestions"))
        assertTrue(exists("trip-ai-other-run"))
        assertFalse(exists("trip-ai-start"))
        assertFalse(exists("trip-ai-next"))
        tap("trip-ai-cancel-generation")
        assertEquals(listOf<TripAiAction>(TripAiAction.Cancel(other.id)), h.aiSource.performed)
        // Their run has ended: the sheet is free again, on the scope.
        assertTrue(exists("trip-ai-scope-wholeTrip"))
    }

    @Test
    fun `a failed run says why and Try Again sends the same answers`() {
        val h = TripHarness(seeded, initialAi = state(always = true))
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-next")
        // Always Allow skips the consent step.
        assertTrue(exists("trip-ai-interest-food"))
        tap("trip-ai-interest-food")
        tap("trip-ai-start")
        // The server says it failed.
        val held =
            h.aiSource.held.value
                .getValue(trip)
        h.aiSource.advancesRuns = false
        h.aiSource.held.value =
            mapOf(
                trip to
                    held.copy(
                        run = held.run!!.copy(status = "failed", error = "no_candidates"),
                        serverTime = held.serverTime.plusSeconds(5),
                    ),
            )
        compose.mainClock.advanceTimeBy(1_100)
        compose.waitForIdle()
        assertTrue(shows("No suggestions fit this trip. Try different interests or days."))
        val before = h.aiSource.performed.count { it is TripAiAction.Generate }
        tap("trip-ai-try-again")
        assertEquals(before + 1, h.aiSource.performed.count { it is TripAiAction.Generate })
        assertTrue(exists("trip-ai-stage-model"))
        val sent = h.aiSource.performed.filterIsInstance<TripAiAction.Generate>()
        assertEquals(sent[0].preferences, sent[1].preferences)
    }

    @Test
    fun `closing during the questions cancels the questionnaire`() {
        val h = TripHarness(seeded, initialAi = state())
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-next")
        tap("trip-ai-allow-once")
        assertTrue(exists("trip-ai-interest-food"))
        tap("trip-ai-cancel")
        assertFalse(exists("trip-ai-sheet"))
        assertTrue(h.aiSource.performed.last() is TripAiAction.Cancel)
    }

    @Test
    fun `closing during progress leaves the run going`() {
        val h = TripHarness(seeded, initialAi = state(always = true))
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-next")
        tap("trip-ai-interest-food")
        tap("trip-ai-start")
        tap("trip-ai-done")
        assertFalse(exists("trip-ai-sheet"))
        assertTrue(h.aiSource.performed.none { it is TripAiAction.Cancel })
    }

    @Test
    fun `Replace Unaccepted Suggestions lists the drafts it would replace`() {
        val london = seeded.londonStop
        val drafts = TripAiGallery.londonDrafts(london.id, shared = true)
        val h = TripHarness(seeded, initialAi = state(drafts = drafts, always = true))
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-next")
        assertTrue(exists("trip-ai-replace"))
        assertFalse(shows("Walk in Hyde Park"))
        tap("trip-ai-replace")
        assertTrue(shows("Walk in Hyde Park"))
        assertTrue(shows("Greenwich Market"))
        assertTrue(shows("These suggestions will be replaced when the new ones are ready."))
        tap("trip-ai-interest-food")
        tap("trip-ai-start")
        val generate =
            h.aiSource.performed
                .filterIsInstance<TripAiAction.Generate>()
                .single()
        assertEquals(drafts.map { it.id }.toSet(), generate.replaceIds.toSet())
    }

    @Test
    fun `every control of the sheet is a 48 dp target`() {
        val h = TripHarness(seeded, initialAi = state())
        open(h)
        tap("trip-ai-generate")
        for (tag in listOf("trip-ai-scope-wholeTrip", "trip-ai-next", "trip-ai-cancel")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        tap("trip-ai-next")
        for (tag in listOf("trip-ai-view-data", "trip-ai-allow-once", "trip-ai-allow-always")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        tap("trip-ai-allow-once")
        for (tag in listOf(
            "trip-ai-interest-food",
            "trip-ai-transport-walk",
            "trip-ai-start-hour-plus",
            "trip-ai-walking-minus",
            "trip-ai-start",
        )) {
            runCatching { compose.onNodeWithTag(tag).performScrollTo() }
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `View Data Being Shared lists what is sent and goes back`() {
        val h = TripHarness(seeded, initialAi = state())
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-next")
        tap("trip-ai-view-data")
        assertTrue(exists("trip-ai-preview"))
        assertTrue(shows("Only this is sent."))
        assertTrue(shows("London"))
        tap("trip-ai-preview-back")
        assertTrue(exists("trip-ai-allow-once"))
        assertNotNull(h)
    }

    @Test
    fun `the form keeps the hours and the walk inside the server's bounds`() {
        val h = TripHarness(seeded, initialAi = state(always = true))
        open(h)
        tap("trip-ai-generate")
        tap("trip-ai-next")
        repeat(20) { tap("trip-ai-start-hour-plus") }
        assertTrue(shows("20:00"))
        // The end can't be before two hours after the start.
        compose.onNodeWithTag("trip-ai-end-hour-minus").assert(isEnabled().not())
        repeat(30) { tap("trip-ai-walking-plus") }
        assertTrue(shows("240 min"))
        compose.onNodeWithTag("trip-ai-walking-plus").assert(isEnabled().not())
        repeat(20) { tap("trip-ai-walking-minus") }
        assertTrue(shows("No walking"))
    }
}
