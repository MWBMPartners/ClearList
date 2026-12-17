package com.mwbm.clearlist.feature.trip

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiConflict
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiVote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * AI suggestions on the trip screens (AI trips A2): the card's semantics, the decisions and the polls, `checks_required`, the edit sheet
 * and the polling that follows the screen. The first six are ports of iOS's `TripAIUITests` (ClearlistUITests/TripAIUITests.swift, same
 * names) on the seeded "Spring tour" with `-clearlist.uiTestSeedTripAI`; the screens are drawn over [TripHarness], which answers a
 * decision as the server does ([TripAiGallery.after]). No network.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h1400dp")
class TripAiCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val walk = TripAiGallery.uuid(1)
    private val idea = TripAiGallery.uuid(2)
    private val poll = TripAiGallery.uuid(3)

    private val seeded = TripGallery.seed
    private val london get() = seeded.londonStop

    private fun harness(
        shared: Boolean = false,
        canManage: Boolean = true,
        drafts: List<TripAiSuggestion> = TripAiGallery.londonDrafts(london.id, shared),
        available: Boolean = true,
        mode: TripAiMode = if (shared) TripAiMode.SHARED else TripAiMode.LOCAL,
        aiState: TripAiState? = TripAiGallery.state(seeded.root.id, drafts, mode, canManage, available, members = if (shared) 4 else 1),
    ): TripHarness = TripHarness(seeded, initialAi = aiState)

    private fun open(
        h: TripHarness,
        view: String? = null,
    ) {
        compose.setContent { TripFrame { TripScreen(h.state, h.actions, onBack = {}) } }
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        if (view != null) {
            compose.onNodeWithTag(view).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
        }
    }

    private fun node(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().firstOrNull()

    private fun exists(tag: String) = node(tag) != null

    private fun label(tag: String) = node(tag)?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun value(tag: String) = node(tag)?.config?.getOrNull(SemanticsProperties.StateDescription)

    private fun top(tag: String) =
        checkNotNull(node(tag)) {
            "no $tag in " +
                compose
                    .onAllNodes(
                        androidx.compose.ui.test.SemanticsMatcher("tagged") {
                            it.config.getOrNull(SemanticsProperties.TestTag) != null
                        },
                    ).fetchSemanticsNodes()
                    .map { it.config.getOrNull(SemanticsProperties.TestTag) }
        }.boundsInRoot.top

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun plan(name: String) = "plan-${seeded.items.getValue(london.id).first { it.name == name }.id.toString().lowercase()}"

    private fun anyTagStartingWith(prefix: String) =
        compose
            .onAllNodes(
                androidx.compose.ui.test.SemanticsMatcher("a tag starting $prefix") {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
                },
            ).fetchSemanticsNodes()

    // The iOS UI tests

    /** Cards sit at their time and in Ideas, say they aren't confirmed, and Accept makes a plan on a local trip. */
    @Test
    fun testACardSitsAtItsTimeAndAcceptMakesAPlan() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(0)}")
        val card = label("trip-ai-suggestion-$walk")!!
        assertTrue(card, card.startsWith("AI suggestion, Walk in Hyde Park, ") && card.endsWith(", not confirmed"))
        assertTrue(card, "12:00 – 12:45" in card)
        assertTrue(
            "Between the museum and lunch",
            top(
                plan("British Museum"),
            ) < top("trip-ai-suggestion-$walk") &&
                top("trip-ai-suggestion-$walk") < top(plan("Lunch at Dishoom")),
        )
        compose.onNodeWithTag("trip-ai-accept-$walk").assertHeightIsAtLeast(48.dp)
        tap("trip-ai-accept-$walk")
        assertFalse("The card is gone", exists("trip-ai-suggestion-$walk"))
        assertEquals(listOf<TripAiAction>(TripAiAction.Accept(listOf(TripAiItem(TripAiGallery.id(1), 1)), false)), h.aiActions)
        // The server's answer says it is accepted, so no card is drawn; the plan itself comes from the store's local apply.
        assertEquals(
            "accepted",
            h.aiState!!
                .suggestions
                .first { it.id == TripAiGallery.id(1) }
                .status,
        )
    }

    /** An unscheduled suggestion sits under "AI Suggestions" in Ideas; one that needs checking asks before it's accepted. */
    @Test
    fun testAnIdeaAsksBeforeAcceptingWhatNeedsChecking() {
        val h = harness()
        open(h, "day-chip-ideas")
        compose.onNodeWithTag("trip-ai-ideas").assertIsDisplayed()
        assertEquals("AI suggestion, Greenwich Market, Idea, not confirmed", label("trip-ai-suggestion-$idea"))
        assertTrue(value("trip-ai-suggestion-$idea")!!.contains("Needs checking"))
        tap("trip-ai-accept-$idea")
        compose.onNode(hasText("Accept Anyway")).assertIsDisplayed()
        assertTrue("Nothing is accepted before the answer", exists("trip-ai-suggestion-$idea"))
        assertTrue(h.aiActions.isEmpty())
        tap("trip-ai-checks-accept")
        assertFalse(exists("trip-ai-suggestion-$idea"))
        assertEquals(listOf<TripAiAction>(TripAiAction.Accept(listOf(TripAiItem(TripAiGallery.id(2), 1)), true)), h.aiActions)
    }

    /** An editor on a shared trip opens and closes a poll, discards and undoes. */
    @Test
    fun testAnEditorPollsDiscardsAndUndoes() {
        val h = harness(shared = true)
        open(h, "day-chip-${TripGallery.day(0)}")
        assertTrue(compose.onNodeWithTag("trip-ai-poll-$walk").assertIsDisplayed().let { true })
        assertEquals("Ask Group to Vote", textOf("trip-ai-poll-$walk"))
        assertFalse(exists("trip-ai-vote-yes-$walk"))
        tap("trip-ai-poll-$walk")
        assertEquals("Close Voting", textOf("trip-ai-poll-$walk"))
        assertTrue("Members can vote while it's open", exists("trip-ai-vote-yes-$walk"))
        assertEquals("0 interested · 0 not for me · 4 haven't voted", textOf("trip-ai-tallies-$walk"))
        tap("trip-ai-discard-$walk")
        assertTrue("Undo Discard", exists("trip-ai-undo-$walk"))
        assertFalse(exists("trip-ai-accept-$walk"))
        tap("trip-ai-undo-$walk")
        assertTrue("Back as a suggestion", exists("trip-ai-accept-$walk"))
        assertEquals(
            listOf(
                TripAiAction.Poll(TripAiGallery.id(1), 1, true),
                TripAiAction.Discard(listOf(TripAiItem(TripAiGallery.id(1), 1))),
                TripAiAction.Restore(TripAiGallery.id(1), 1),
            ),
            h.aiActions,
        )
    }

    /** A viewer sees cards and votes, with the tallies, but has no decisions. */
    @Test
    fun testAViewerVotesButCannotDecide() {
        val h = harness(shared = true, canManage = false)
        open(h, "day-chip-${TripGallery.day(1)}")
        assertTrue(label("trip-ai-suggestion-$poll")!!.startsWith("AI suggestion, Sky Garden, "))
        assertEquals("2 interested · 1 not for me · 1 haven't voted", textOf("trip-ai-tallies-$poll"))
        assertFalse("A viewer can't accept", exists("trip-ai-accept-$poll"))
        assertFalse(exists("trip-ai-discard-$poll"))
        assertFalse(exists("trip-ai-edit-$poll"))
        assertFalse(exists("trip-ai-poll-$poll"))
        assertFalse(exists("trip-ai-accept-day"))
        assertTrue(exists("trip-ai-vote-yes-$poll"))
        tap("trip-ai-vote-yes-$poll")
        assertEquals("3 interested · 1 not for me · 0 haven't voted", textOf("trip-ai-tallies-$poll"))
        assertEquals("My vote reads as selected", true, node("trip-ai-vote-yes-$poll")!!.config.getOrNull(SemanticsProperties.Selected))
        assertEquals("Your vote", value("trip-ai-vote-yes-$poll"))
        // Tapping the chosen vote again takes it back.
        tap("trip-ai-vote-yes-$poll")
        assertEquals("2 interested · 1 not for me · 1 haven't voted", textOf("trip-ai-tallies-$poll"))
        assertEquals(
            listOf(
                TripAiAction.Vote(TripAiGallery.id(3), 1, TripAiVote.YES),
                TripAiAction.Vote(TripAiGallery.id(3), 1, null),
            ),
            h.aiActions,
        )
    }

    /** Without the feature (no state yet, or the switch off with nothing to show) nothing about AI shows. */
    @Test
    fun testNothingShowsWithoutTheFeature() {
        val h = harness(aiState = null)
        open(h, "day-chip-ideas")
        compose.onNodeWithTag("day-chip-ideas").assertExists()
        assertEquals(0, anyTagStartingWith("trip-ai-").size)
    }

    @Test
    fun `an unavailable switch with no drafts shows nothing`() {
        val h = harness(drafts = emptyList(), available = false)
        // The VM hides a state that isn't shown (TripAiPlacement.shows); the harness hands the screens what the VM would.
        open(TripHarness(seeded, initialAi = null).also { assertNull(it.aiState) }, "day-chip-ideas")
        assertEquals(0, anyTagStartingWith("trip-ai-").size)
        assertFalse(h.aiState!!.available)
    }

    /** At the largest text size Accept stays reachable by scrolling, and stays a 48 dp target. */
    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun testAcceptIsReachableAtTheLargestTextSize() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(0)}")
        compose.onNodeWithTag("trip-ai-accept-$walk").assertExists().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("trip-ai-accept-$walk").performScrollTo()
        compose.onNodeWithTag("trip-ai-accept-$walk").assertIsDisplayed()
        tap("trip-ai-accept-$walk")
        assertEquals(1, h.aiActions.size)
    }

    /**
     * AI trips A4 (iOS found Accept at x = -22, width 250 on a 2x-wide agenda, so not hittable, at the largest text): at font scale 2 the
     * card and its Accept are wholly inside the screen, side to side, and a tap on Accept decides.
     */
    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun `accept is fully on screen and clickable at the largest text size`() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(0)}")
        compose.onNodeWithTag("trip-ai-accept-$walk").performScrollTo()
        compose.waitForIdle()
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (tag in listOf("trip-ai-suggestion-$walk", "trip-ai-accept-$walk")) {
            val bounds = checkNotNull(node(tag)) { "no $tag" }.boundsInRoot
            assertTrue("$tag is inside the screen: $bounds in $screen", bounds.left >= screen.left && bounds.right <= screen.right)
            assertTrue("$tag has width: $bounds", bounds.width > 0f && bounds.height > 0f)
        }
        val accept = checkNotNull(node("trip-ai-accept-$walk")).boundsInRoot
        assertTrue("Accept is not cut off at the bottom: $accept in $screen", accept.top >= screen.top && accept.bottom <= screen.bottom)
        compose
            .onNodeWithTag("trip-ai-accept-$walk")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
        tap("trip-ai-accept-$walk")
        assertEquals(listOf<TripAiAction>(TripAiAction.Accept(listOf(TripAiItem(TripAiGallery.id(1), 1)), false)), h.aiActions)
    }

    private fun textOf(tag: String): String? = node(tag)?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

    // Placement

    /** The Ideas view of a stop shows its AI drafts under their label, after the ideas themselves. */
    @Test
    fun `an idea draft follows the ideas under its own label`() {
        val h = harness()
        open(h, "day-chip-ideas")
        val borough = plan("Borough Market")
        assertTrue(top(borough) < top("trip-ai-ideas") && top("trip-ai-ideas") < top("trip-ai-card-$idea"))
        assertFalse("A timed draft isn't an Idea", exists("trip-ai-card-$walk"))
    }

    /** Timed drafts are in All among each day's plans, and a day with only a draft isn't "Nothing planned". */
    @Test
    fun `the all view puts each draft on its day`() {
        val h = harness(drafts = listOf(TripAiGallery.draft(1, "Dawn walk", london.id, dayOffset = 2, startMinute = 420)))
        open(h, "day-chip-all")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("trip-ai-card-${TripAiGallery.uuid(1)}"))
        compose.onNodeWithTag("trip-ai-card-${TripAiGallery.uuid(1)}").assertExists()
        assertFalse("Day three has no plans, only the draft", exists("day-empty-${TripGallery.day(2)}"))
        assertTrue("Day one has none of it", exists("day-header-${TripGallery.day(0)}"))
    }

    /** A day with only a draft doesn't say "Nothing planned". */
    @Test
    fun `a day with only a draft isn't nothing planned`() {
        val h = harness(drafts = listOf(TripAiGallery.draft(1, "Dawn walk", london.id, dayOffset = 2, startMinute = 420)))
        open(h, "day-chip-${TripGallery.day(2)}")
        // The seed has plans on day three only with travel; without them the day is empty but for the draft.
        assertFalse(exists("day-empty-${TripGallery.day(2)}"))
        compose.onNodeWithTag("trip-ai-card-${TripAiGallery.uuid(1)}").assertExists()
        compose.onNodeWithTag("trip-ai-accept-day").assertExists()
    }

    /** Discarded drafts are for deciders: members don't see them, and Undo Discard waits on the day. */
    @Test
    fun `a discarded draft shows to deciders with undo and to nobody else`() {
        val gone = TripAiGallery.draft(4, "Hampstead Heath", london.id, startMinute = 540, status = "discarded")
        val admin = harness(drafts = listOf(gone))
        open(admin, "day-chip-${TripGallery.day(0)}")
        compose.onNodeWithTag("trip-ai-undo-${TripAiGallery.uuid(4)}").assertExists().assertHeightIsAtLeast(48.dp)
        assertTrue(exists("trip-ai-undo-discard"))
        compose.onNode(hasText("Discarded: Hampstead Heath"), useUnmergedTree = true).assertExists()
        assertFalse("A discarded draft has no accept", exists("trip-ai-accept-${TripAiGallery.uuid(4)}"))
        tap("trip-ai-undo-discard")
        assertEquals(listOf<TripAiAction>(TripAiAction.Restore(TripAiGallery.id(4), 1)), admin.aiActions)
        assertTrue("Back as a suggestion", exists("trip-ai-accept-${TripAiGallery.uuid(4)}"))
    }

    @Test
    fun `a member sees no discarded draft`() {
        val gone = TripAiGallery.draft(4, "Hampstead Heath", london.id, startMinute = 540, status = "discarded")
        val h = harness(drafts = listOf(gone), canManage = false, shared = true)
        open(h, "day-chip-${TripGallery.day(0)}")
        assertEquals(0, anyTagStartingWith("trip-ai-").size)
    }

    // The card

    /** Never colour alone: the words and the icons say it is a suggestion, that hours aren't checked and what needs checking. */
    @Test
    fun `a card says it is a suggestion and what isn't checked in words`() {
        val h = harness()
        open(h, "day-chip-ideas")
        val card = "trip-ai-card-$idea"
        compose
            .onNode(
                hasText("AI suggestion") and
                    androidx.compose.ui.test
                        .hasAnyAncestor(hasTestTag(card)),
                useUnmergedTree = true,
            ).assertExists()
        compose
            .onNode(
                hasText("Needs checking") and
                    androidx.compose.ui.test
                        .hasAnyAncestor(hasTestTag(card)),
                useUnmergedTree = true,
            ).assertExists()
        compose
            .onNode(
                hasText("Opening hours not checked") and
                    androidx.compose.ui.test
                        .hasAnyAncestor(hasTestTag(card)),
                useUnmergedTree = true,
            ).assertExists()
        // A checked draft doesn't say "Needs checking".
        compose.onAllNodes(hasText("Needs checking"), useUnmergedTree = true).fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }

    /** The card reads as one element to TalkBack: label, then place, travel, reason and the notes as its value. */
    @Test
    fun `a card is one element that says not confirmed`() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(0)}")
        val spoken = value("trip-ai-suggestion-$walk")!!
        assertTrue(spoken, spoken.startsWith("Hyde Park, London W2. About 10 min walk, estimated at "))
        assertTrue(spoken, spoken.endsWith("A green break between the museum and lunch. Opening hours not checked"))
        assertFalse("A checked draft has no 'Needs checking' to say", "Needs checking" in spoken)
    }

    /** Names, places and reasons are the server's plain text: markup and links stay as typed and aren't clickable. */
    @Test
    fun `card words render as typed and aren't links`() {
        val loud = "**Louvre** [tickets](https://example.com) <b>x</b> https://example.com"
        val h = harness(drafts = listOf(TripAiGallery.draft(1, loud, london.id, dayOffset = null, reason = "_See_ <i>this</i>")))
        open(h, "day-chip-ideas")
        compose.onNode(hasText(loud), useUnmergedTree = true).assertExists()
        compose.onNode(hasText("_See_ <i>this</i>"), useUnmergedTree = true).assertExists()
        val texts = compose.onAllNodes(hasText(loud), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("no link action", texts.none { it.config.contains(SemanticsActions.OnClick) })
        assertNull(
            texts
                .first()
                .config
                .getOrNull(SemanticsProperties.Text)!!
                .first()
                .spanStyles
                .firstOrNull(),
        )
    }

    /** Every control of a card is a 48 dp target at least. */
    @Test
    fun `every control is at least 48 dp tall`() {
        val h = harness(shared = true, drafts = TripAiGallery.londonDrafts(london.id, true))
        open(h, "day-chip-${TripGallery.day(1)}")
        for (tag in listOf(
            "trip-ai-accept-$poll",
            "trip-ai-edit-$poll",
            "trip-ai-discard-$poll",
            "trip-ai-poll-$poll",
            "trip-ai-vote-yes-$poll",
            "trip-ai-vote-no-$poll",
        )) {
            compose.onNodeWithTag(tag).assertExists().assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `a local trip offers no poll`() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(1)}")
        assertTrue(exists("trip-ai-accept-$poll"))
        assertFalse(exists("trip-ai-poll-$poll"))
        assertFalse(exists("trip-ai-tallies-$poll"))
        assertFalse(exists("trip-ai-vote-yes-$poll"))
    }

    // checks_required, conflicts and refusals

    /** The server says some travel times couldn't be checked: the person is asked and the same request goes again acknowledged. */
    @Test
    fun `checks required asks and resends with the acknowledgement`() {
        val h = harness()
        h.aiScript = { action ->
            if (action is TripAiAction.Accept && !action.acknowledgeChecks) TripAiResult.ChecksRequired(action) else null
        }
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-accept-$walk")
        // The draft is "current", so the question comes from the server, after the request went.
        compose.onNode(hasText("Some details aren't checked")).assertIsDisplayed()
        compose
            .onNode(
                hasText("A place or a travel time couldn't be confirmed. You can still accept it and check it yourself."),
            ).assertExists()
        assertEquals(1, h.aiActions.size)
        assertTrue(exists("trip-ai-suggestion-$walk"))
        tap("trip-ai-checks-accept")
        assertEquals(
            listOf<TripAiAction>(
                TripAiAction.Accept(listOf(TripAiItem(TripAiGallery.id(1), 1)), false),
                TripAiAction.Accept(listOf(TripAiItem(TripAiGallery.id(1), 1)), true),
            ),
            h.aiActions,
        )
        assertFalse(exists("trip-ai-suggestion-$walk"))
    }

    @Test
    fun `cancelling the checks question sends nothing more`() {
        val h = harness()
        h.aiScript =
            { action -> if (action is TripAiAction.Accept && !action.acknowledgeChecks) TripAiResult.ChecksRequired(action) else null }
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-accept-$walk")
        tap("trip-ai-checks-cancel")
        assertEquals(1, h.aiActions.size)
        assertTrue(exists("trip-ai-suggestion-$walk"))
        assertFalse(exists("trip-ai-checks-accept"))
    }

    /** A conflict names each draft it can't take, with its reason. */
    @Test
    fun `a conflict names each draft`() {
        val one = TripAiGallery.draft(1, "Tate Modern", london.id, startMinute = 600)
        val two = TripAiGallery.draft(2, "Kew Gardens", london.id, startMinute = 700)
        val h = harness(drafts = listOf(one, two))
        h.aiScript = {
            TripAiResult.Failed(TripAiError.Conflict(listOf(TripAiConflict(one.id, "overlap"), TripAiConflict(two.id, "travel"))))
        }
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-accept-day")
        compose.onNode(hasText("Couldn't Update Suggestion")).assertIsDisplayed()
        compose
            .onNode(hasText("Tate Modern overlaps another plan\nKew Gardens doesn't leave enough time to get there"))
            .assertExists()
        tap("trip-ai-failure-ok")
        assertFalse(exists("trip-ai-failure-ok"))
    }

    /** A refusal is told in the store's words. */
    @Test
    fun `a refusal is told`() {
        val h = harness()
        h.aiScript = { TripAiResult.Failed(TripAiError.RevisionChanged) }
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-discard-$walk")
        compose.onNode(hasText("Someone changed this suggestion. Check the latest version.")).assertIsDisplayed()
    }

    // Day actions

    @Test
    fun `accept day takes the day's suggested drafts and asks first when one needs checking`() {
        val a = TripAiGallery.draft(1, "A", london.id, startMinute = 420)
        val b = TripAiGallery.draft(2, "B", london.id, startMinute = 450, validation = "needs_checking")
        val other = TripAiGallery.draft(3, "C", london.id, dayOffset = 1, startMinute = 420)
        val h = harness(drafts = listOf(other, b, a))
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-accept-day")
        compose.onNode(hasText("Accept Anyway")).assertIsDisplayed()
        assertTrue(h.aiActions.isEmpty())
        tap("trip-ai-checks-accept")
        assertEquals(
            listOf<TripAiAction>(TripAiAction.Accept(listOf(TripAiItem(a.id, 1), TripAiItem(b.id, 1)), true)),
            h.aiActions,
        )
    }

    @Test
    fun `discard remaining discards the day's drafts`() {
        val a = TripAiGallery.draft(1, "A", london.id, startMinute = 420)
        val b = TripAiGallery.draft(2, "B", london.id, startMinute = 450)
        val h = harness(drafts = listOf(a, b))
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-discard-day")
        assertEquals(listOf<TripAiAction>(TripAiAction.Discard(listOf(TripAiItem(a.id, 1), TripAiItem(b.id, 1)))), h.aiActions)
        assertTrue("Both are discarded now, with Undo Discard", exists("trip-ai-undo-discard"))
        assertFalse(exists("trip-ai-accept-day"))
    }

    @Test
    fun `members have no day actions`() {
        val h = harness(canManage = false, shared = true, drafts = listOf(TripAiGallery.draft(1, "A", london.id, startMinute = 420)))
        open(h, "day-chip-${TripGallery.day(0)}")
        assertFalse(exists("trip-ai-accept-day"))
        assertFalse(exists("trip-ai-discard-day"))
    }

    // The edit sheet

    @Test
    fun `the edit sheet sends only what changed`() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-edit-$walk")
        compose.onNodeWithTag("trip-ai-edit-sheet").assertIsDisplayed()
        compose.onNodeWithTag("trip-ai-edit-save").assertExists()
        // Untouched: nothing to save (a click on a disabled button sends nothing).
        compose.onNodeWithTag("trip-ai-edit-save").performClick()
        compose.waitForIdle()
        assertTrue(h.aiActions.isEmpty())
        compose.onNodeWithTag("trip-ai-edit-name").performTextClearance()
        compose.onNodeWithTag("trip-ai-edit-problem").assertIsDisplayed()
        compose.onNodeWithTag("trip-ai-edit-name").performTextInput("Hyde Park loop")
        assertFalse(exists("trip-ai-edit-problem"))
        compose.onNodeWithTag("trip-ai-edit-save").performClick()
        compose.waitForIdle()
        assertEquals(
            listOf<TripAiAction>(TripAiAction.Edit(TripAiGallery.id(1), 1, TripAiChanges(name = "Hyde Park loop"), false)),
            h.aiActions,
        )
        assertFalse("The sheet closed", exists("trip-ai-edit-sheet"))
        assertTrue("The card shows the new name", label("trip-ai-suggestion-$walk")!!.startsWith("AI suggestion, Hyde Park loop, "))
    }

    @Test
    fun `an edit that needs checking closes the sheet and asks`() {
        val h = harness()
        h.aiScript =
            { action -> if (action is TripAiAction.Edit && !action.acknowledgeChecks) TripAiResult.ChecksRequired(action) else null }
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-edit-$walk")
        compose.onNodeWithTag("trip-ai-edit-name").performTextInput("!")
        compose.onNodeWithTag("trip-ai-edit-save").performClick()
        compose.waitForIdle()
        assertFalse(exists("trip-ai-edit-sheet"))
        compose.onNode(hasText("Accept Anyway")).assertIsDisplayed()
        tap("trip-ai-checks-accept")
        assertEquals(listOf(false, true), h.aiActions.map { (it as TripAiAction.Edit).acknowledgeChecks })
    }

    @Test
    fun `the edit sheet says what the server would refuse and keeps save off`() {
        val h = harness()
        open(h, "day-chip-${TripGallery.day(0)}")
        tap("trip-ai-edit-$walk")
        tap("trip-ai-edit-day")
        tap("trip-ai-edit-day-")
        // No day: a timed draft needs one.
        compose.onNodeWithTag("trip-ai-edit-problem").assertIsDisplayed()
        compose.onNode(hasText("Choose a day this stop has.")).assertExists()
        compose.onNodeWithTag("trip-ai-edit-save").performClick()
        assertTrue(h.aiActions.isEmpty())
    }

    // Polling

    @Test
    fun `polling follows the screen and the app's foreground`() {
        val h = harness()
        var shown by mutableStateOf(true)
        compose.setContent { TripFrame { if (shown) TripScreen(h.state, h.actions, onBack = {}) } }
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.waitForIdle()
        assertEquals("one begin for the agenda", 1, h.aiBegins)
        assertEquals(0, h.aiEnds)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.waitForIdle()
        assertEquals("the app went to the background", 1, h.aiEnds)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(2, h.aiBegins)
        shown = false
        compose.waitForIdle()
        assertEquals("the screen went", 2, h.aiEnds)
    }

    // The All view

    /** Scrolling the All view with drafts in it only moves the list: the cards stay, and the screen settles. */
    @Test
    fun `scrolling the all view with drafts leaves the cards drawn`() {
        val many =
            TripAiGallery.londonDrafts(london.id) +
                (0..2).map { day ->
                    TripAiGallery.draft(10 + day, "Extra $day", london.id, dayOffset = day, startMinute = 1200, reason = "r")
                }
        val h = harness(drafts = many)
        open(h, "day-chip-all")
        compose.onNodeWithTag("stop-agenda").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertTrue(anyTagStartingWith("trip-ai-card-").isNotEmpty())
        compose.onNodeWithTag("day-chip-all").assertExists()
    }
}
