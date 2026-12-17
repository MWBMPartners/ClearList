package com.mwbm.clearlist.feature.trip

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.network.TripAiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The stop agenda's All view with AI drafts at the largest font (AI trips A3; iOS IOS_RECOMMENDED_CHANGES 1.47, `da66b2d5`): on iOS a
 * draft card changing height (Discard, Undo) or sitting at a pinned day header put the continuous agenda into a layout loop. Here the
 * drafts are placed once per change of their inputs and nothing reads the list's scroll state, so Discard, Undo and scrolling must all
 * settle: `waitForIdle` returns (a loop would never be idle) and the cards, the discarded row and the day chips are where they were.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
class TripAiAllViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val seeded = TripGallery.seed
    private val london get() = seeded.londonStop

    private val walk = TripAiGallery.uuid(1)
    private val idea = TripAiGallery.uuid(2)
    private val poll = TripAiGallery.uuid(3)

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun open(): TripHarness {
        // The seed's drafts and one a day more, so each day has a card of a different height under its pinned header.
        val drafts =
            TripAiGallery.londonDrafts(london.id, shared = true) +
                (0..2).map { day ->
                    TripAiGallery.draft(
                        10 + day,
                        "Evening walk $day",
                        london.id,
                        dayOffset = day,
                        startMinute = 1_140,
                        reason = "A long reason that wraps",
                    )
                }
        val h = TripHarness(seeded, initialAi = TripAiGallery.state(seeded.root.id, drafts, TripAiMode.SHARED, members = 4))
        compose.setContent { TripFrame { TripScreen(h.state, h.actions, onBack = {}) } }
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        compose.onNodeWithTag("day-chip-all").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        return h
    }

    private fun scrollTo(tag: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
        settle()
    }

    @Test
    fun `Discard and Undo in the all view at the largest font settle`() {
        val h = open()
        scrollTo("trip-ai-discard-$walk")
        compose.onNodeWithTag("trip-ai-discard-$walk").performClick()
        settle()
        // The card became a struck-out row with Undo Discard: a different height under the same pinned header.
        assertTrue(h.aiActions.last() is TripAiAction.Discard)
        assertTrue(exists("trip-ai-undo-$walk"))
        assertTrue(compose.onAllNodes(hasText("Discarded: Walk in Hyde Park"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        // Scrolling the other way and back with the row in place.
        compose.onNodeWithTag("stop-agenda").performTouchInput { swipeUp() }
        settle()
        compose.onNodeWithTag("stop-agenda").performTouchInput { swipeDown() }
        settle()
        scrollTo("trip-ai-undo-$walk")
        compose.onNodeWithTag("trip-ai-undo-$walk").performClick()
        settle()
        assertTrue(h.aiActions.last() is TripAiAction.Restore)
        scrollTo("trip-ai-card-$walk")
        assertTrue(exists("trip-ai-card-$walk"))
        assertEquals(listOf("Discard", "Restore"), h.aiActions.map { it::class.simpleName })
    }

    @Test
    fun `scrolling the all view end to end at the largest font keeps every card and the chips`() {
        open()
        repeat(6) {
            compose.onNodeWithTag("stop-agenda").performTouchInput { swipeUp() }
            settle()
        }
        repeat(6) {
            compose.onNodeWithTag("stop-agenda").performTouchInput { swipeDown() }
            settle()
        }
        // Each draft has a card somewhere in the list, and the day chips are still there.
        for (n in listOf(1, 2, 3, 10, 11, 12)) {
            scrollTo("trip-ai-card-${TripAiGallery.uuid(n)}")
            assertTrue("card $n", exists("trip-ai-card-${TripAiGallery.uuid(n)}"))
        }
        compose.onNodeWithTag("day-chip-all").assertExists()
        // A card at the top of a day sits under the pinned header: its own buttons are still reachable.
        scrollTo("trip-ai-accept-$poll")
        assertTrue(exists("trip-ai-accept-$poll"))
        assertTrue(compose.onAllNodes(hasTestTag("trip-ai-card-$idea")).fetchSemanticsNodes().size <= 1)
        assertEquals(
            null,
            compose
                .onAllNodes(
                    hasTestTag("trip-ai-card-$idea"),
                ).fetchSemanticsNodes()
                .firstOrNull()
                ?.config
                ?.getOrNull(SemanticsProperties.Disabled),
        )
    }

    @Test
    fun `Discard Remaining and Undo Discard on a day in the all view settle`() {
        val h = open()
        scrollTo("trip-ai-discard-day")
        compose.onNodeWithTag("trip-ai-discard-day").performClick()
        settle()
        assertTrue(h.aiActions.last() is TripAiAction.Discard)
        scrollTo("trip-ai-undo-discard")
        compose.onNodeWithTag("trip-ai-undo-discard").performClick()
        settle()
        assertTrue(h.aiActions.any { it is TripAiAction.Restore })
        compose.onNodeWithTag("day-chip-all").assertExists()
    }
}
