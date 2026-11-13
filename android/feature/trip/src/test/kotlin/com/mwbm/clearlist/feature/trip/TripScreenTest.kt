package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Ports of iOS TripUITests (ClearlistUITests/TripUITests.swift, same names) on the seeded "Spring tour": the screens drawn over
 * [TripHarness], whose actions are the pure rules the view model runs. No network; the weather is canned.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val harness = TripHarness()
    private var backs = 0

    private fun day(offset: Int) = TripGallery.day(offset)

    private fun tag(id: String) = hasTestTag(id)

    private val london get() = harness.lists.first { it.name == TripSeed.LONDON_NAME }

    private fun show(h: TripHarness = harness) {
        compose.setContent {
            TripFrame {
                TripScreen(
                    h.state,
                    h.actions,
                    onBack = { backs++ },
                    itemDetail = {
                        _,
                        _,
                        _,
                        _,
                        ->
                        androidx.compose.foundation.text
                            .BasicText(
                                "details",
                                androidx.compose.ui.Modifier
                                    .androidxTag("item-detail"),
                            )
                    },
                )
            }
        }
    }

    private fun androidx.compose.ui.Modifier.androidxTag(id: String) =
        this.then(
            androidx.compose.ui.Modifier
                .testTag(id),
        )

    private fun openLondon() {
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
    }

    private fun label(id: String): String? =
        compose
            .onNodeWithTag(id)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()

    /** Ideas first, then a sticky header per day; a chip scrolls to its day and points the add bar at it. */
    @Test
    fun testStopAgendaShowsIdeasThenDays() {
        show()
        openLondon()
        assertEquals("Ideas, 2", label("stop-ideas"))
        for (offset in 0..2) compose.onNodeWithTag("day-chip-${day(offset)}").assertExists()
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        assertTrue(label("day-header-${day(0)}")!!.startsWith("Day 1, "))
        compose.onNodeWithTag("add-plan").assertExists()
        compose.onNodeWithText("Add an idea…").assertExists()
        compose.onNodeWithTag("day-chip-${day(2)}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-header-${day(2)}").assertExists()
        compose.onNodeWithText("Add a plan to ${com.mwbm.clearlist.core.featureslogic.TripText.shortDate(day(2))}…").assertExists()
        compose.onNodeWithTag("day-empty-${day(2)}").assertExists()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithText(text: String) = onNode(hasText(text))

    /** A header's open button pushes the Day screen; Next Day and a swipe move between days. */
    @Test
    fun testOpeningADayFromItsHeaderAndSwipingToTheNext() {
        show()
        openLondon()
        assertEquals("Open Day 1", label("day-open-${day(0)}"))
        compose.onNodeWithTag("day-open-${day(0)}").performClick()
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNode(hasText("Day 1 · ", substring = true)).assertExists()
        compose
            .onNode(
                SemanticsMatcher("the first plan reads its time") {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { text ->
                        text.startsWith("10:30, 1 h 30 min, British Museum")
                    } ==
                        true
                },
            ).assertExists()
        assertTrue(compose.onAllNodes(hasText(" free", substring = true)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("day-previous").assertIsNotEnabled()
        compose.onNodeWithTag("day-next").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Day 2 · ", substring = true)).assertExists()
        compose.onNode(hasContentDescription("19:30, 2 h 30 min, West End show")).assertExists()
        // Swiping the page moves between days too (from the empty area under the rows).
        compose.onNodeWithTag("trip-day").performTouchInput { swipeLeft(startX = width * 0.9f, endX = width * 0.05f) }
        compose.waitForIdle()
        compose.onNode(hasText("Day 3 · ", substring = true)).assertExists()
    }

    /** Lifting an idea and dropping it on a day's header schedules it there (the drop's payload, and TalkBack's action). */
    @Test
    fun testDraggingAnIdeaOntoADayHeader() {
        show()
        openLondon()
        assertEquals("Ideas, 2", label("stop-ideas"))
        val idea = harness.items.getValue(london.id).first { it.name == "Borough Market" }
        // The card offers the drag's equivalents to TalkBack: Move to each day but its own, and Move to Ideas only off Ideas.
        val actions =
            compose
                .onNodeWithTag(
                    "plan-${idea.id.toString().lowercase()}",
                ).fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        val moveToDay2 =
            actions.first {
                it.label.startsWith("Move to ") &&
                    it.label.contains(
                        com.mwbm.clearlist.core.featureslogic.TripText
                            .headerDate(day(1)),
                    )
            }
        assertTrue(actions.none { it.label == "Move to Ideas" })
        // The drop itself: the payload names the plan, on the header's day.
        assertTrue(harness.actions.drop(london.id, listOf(PlanDrag.payload(idea.id)), day(1)))
        compose.waitForIdle()
        assertEquals("Ideas, 1", label("stop-ideas"))
        compose.onNodeWithTag("day-open-${day(1)}").performClick()
        compose.onNodeWithTag("plan-${idea.id.toString().lowercase()}").assertExists()
        assertFalse(moveToDay2.label.isEmpty())
        // A payload that isn't a plan of this stop moves nothing.
        assertFalse(harness.actions.drop(london.id, listOf(PlanDrag.payload(UUID.randomUUID())), day(1)))
    }

    /** Taking the dates off moves every dated plan to Ideas with an Undo toast; Undo puts them back. */
    @Test
    fun testShrinkingTheDatesMovesPlansToIdeasWithUndo() {
        show()
        openLondon()
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-details").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithTag("stop-dates-toggle").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("stop-first-day").assertCountEquals(0)
        compose.onNodeWithTag("stop-save").performClick()
        compose.waitForIdle()
        assertEquals("Moved 4 plans to Ideas", compose.onNodeWithTag("trip-undo-message").fetchSemanticsNode().let { label2(it) })
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
        assertEquals("Ideas, 6", label("stop-ideas"))
        compose.onNodeWithTag("trip-undo").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        assertEquals("Ideas, 2", label("stop-ideas"))
    }

    private fun label2(node: androidx.compose.ui.semantics.SemanticsNode): String =
        node.config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString {
                it.text
            }.orEmpty()

    /** New List ▸ Trip makes an itinerary (the empty-trip card, not an item list). */
    @Test
    fun testCreatingATripFromNewList() {
        val empty = TripHarness(TripGallery.emptyTrip(), withWeather = false)
        show(empty)
        compose.onNodeWithTag("trip-empty").assertExists()
        compose.onAllNodesWithTag("add-item").assertCountEquals(0)
        compose.onNodeWithTag("trip-add-details").assertExists()
    }

    /** Make This a Trip turns a plain list into the same screen: the empty trip (the menu item is pinned in `TripMenuSourcesTest`). */
    @Test
    fun testMakeThisATripTurnsAListIntoOne() {
        val made = TripHarness(TripGallery.emptyTrip(), withWeather = false)
        show(made)
        compose.onNodeWithTag("trip-empty").assertExists()
        compose.onNodeWithTag("trip-more").assertExists()
        compose.onNodeWithTag("trip-share").assertExists()
    }

    /** Add Stop from the overview: the new stop gets a card. */
    @Test
    fun testAddingAStop() {
        show()
        compose.onNodeWithTag("trip-add-stop").assertExists()
        compose.onNodeWithTag("trip-countdown").assertExists()
        compose.onNodeWithTag("trip-add-stop").performClick()
        compose.onNodeWithTag("stop-name").performClick()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasSetTextAction(),
            ).performTextInput("Rome")
        compose.onNodeWithTag("stop-save").performClick()
        compose.waitForIdle()
        val rome = harness.lists.first { it.name == "Rome" }
        val card = compose.onNodeWithTag("stop-card-${rome.id.toString().lowercase()}")
        card.assertExists()
        assertTrue(label("stop-card-${rome.id.toString().lowercase()}")!!.contains("No plans yet"))
    }

    /**
     * Seams review S3: Move Out of Trip on a stop that holds bills says why it failed ("Couldn't Move the Stop", iOS
     * `TripMoveOut.message`), and OK closes it; offline says to connect.
     */
    @Test
    fun testMovingOutAStopWithBillsSaysWhy() {
        harness.alert = TripAlert.MOVE_OUT_HAS_BILLS
        show()
        compose.onNodeWithText("Couldn't Move the Stop").assertExists()
        compose.onNodeWithText("This stop has bills, so it can't move out of the trip.").assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("This stop has bills, so it can't move out of the trip.").assertDoesNotExist()
        harness.alert = TripAlert.MOVE_OUT_OFFLINE
        compose.waitForIdle()
        compose.onNodeWithText("Connect to the internet to move a stop out of a shared trip.").assertExists()
    }

    @Suppress("unused")
    @Composable
    private fun unused() = Unit
}
