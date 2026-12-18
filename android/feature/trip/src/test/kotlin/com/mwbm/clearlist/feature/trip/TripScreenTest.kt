package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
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

    private fun planTag(name: String) = "plan-${harness.items.getValue(london.id).first { it.name == name }.id.toString().lowercase()}"

    private fun selected(id: String): Boolean? =
        compose
            .onNodeWithTag(id)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Selected)

    private fun placeholder(): String = "Add a plan to ${com.mwbm.clearlist.core.featureslogic.TripText.shortDate(day(0))}…"

    private fun showAll() {
        compose.onNodeWithTag("day-chip-all").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-ideas").assertExists()
    }

    private fun showIdeas() {
        compose.onNodeWithTag("day-chip-ideas").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-ideas").assertExists()
    }

    /**
     * The stop opens day by day, on its first day (the seed's days are in the future): that day's plans only, no Ideas and no other
     * day, with the strip's Ideas, day and All chips; a day chip shows its day and points the add bar at it.
     */
    @Test
    fun testStopOpensOnItsFirstDayShowingOnlyThatDay() {
        show()
        openLondon()
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        assertTrue(label("day-header-${day(0)}")!!.startsWith("Day 1, "))
        for (offset in 0..2) compose.onNodeWithTag("day-chip-${day(offset)}").assertExists()
        assertEquals(true, selected("day-chip-${day(0)}"))
        assertEquals(false, selected("day-chip-ideas"))
        assertEquals(false, selected("day-chip-all"))
        assertEquals("Ideas, 2", label("day-chip-ideas"))
        assertEquals("All Days", label("day-chip-all"))
        compose.onNodeWithTag(planTag("British Museum")).assertExists()
        compose.onAllNodesWithTag("day-header-${day(1)}").assertCountEquals(0)
        compose.onAllNodesWithTag(planTag("West End show")).assertCountEquals(0)
        compose.onAllNodesWithTag("stop-ideas").assertCountEquals(0)
        compose.onAllNodesWithTag(planTag("Borough Market")).assertCountEquals(0)
        compose.onNodeWithTag("add-plan").assertExists()
        compose.onNodeWithText(placeholder()).assertExists()

        compose.onNodeWithTag("day-chip-${day(2)}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-header-${day(2)}").assertExists()
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
        compose.onNodeWithText("Add a plan to ${com.mwbm.clearlist.core.featureslogic.TripText.shortDate(day(2))}…").assertExists()
        compose.onNodeWithTag("day-empty-${day(2)}").assertExists()
    }

    /** The Ideas chip shows only the ideas, and the add bar adds an idea. */
    @Test
    fun testIdeasChipShowsOnlyTheIdeas() {
        show()
        openLondon()
        showIdeas()
        assertEquals(true, selected("day-chip-ideas"))
        assertEquals("Ideas, 2", label("stop-ideas"))
        compose.onNodeWithTag(planTag("Borough Market")).assertExists()
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
        compose.onAllNodesWithTag(planTag("British Museum")).assertCountEquals(0)
        compose.onNodeWithText("Add an idea…").assertExists()
    }

    /** All is the continuous agenda: Ideas first, then every day, and the add bar follows the scrolling. */
    @Test
    fun testAllChipShowsTheContinuousAgenda() {
        show()
        openLondon()
        showAll()
        assertEquals(true, selected("day-chip-all"))
        assertEquals("Ideas, 2", label("stop-ideas"))
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        assertTrue(label("day-header-${day(0)}")!!.startsWith("Day 1, "))
        compose.onNodeWithText("Add an idea…").assertExists()
        compose.onNodeWithTag("day-chip-${day(2)}").performClick()
        compose.waitForIdle()
        // A day chip leaves All for that one day.
        compose.onNodeWithTag("day-header-${day(2)}").assertExists()
        compose.onNodeWithTag("day-empty-${day(2)}").assertExists()
    }

    /**
     * In All, scrolling by hand moves the add bar to the day under the header, and All stays selected. The text is large so the
     * agenda is longer than the screen.
     */
    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun testScrollingAllMovesTheAddBarButNotTheChip() {
        show()
        openLondon()
        showAll()
        compose.onNodeWithText("Add an idea…").assertExists()
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        list.performScrollToNode(hasTestTag("day-header-${day(2)}"))
        compose.waitForIdle()
        assertTrue(
            compose
                .onAllNodes(hasText("Add a plan to ", substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        assertEquals(true, selected("day-chip-all"))
        list.performScrollToNode(hasTestTag("stop-ideas"))
        compose.waitForIdle()
        compose.onNodeWithText("Add an idea…").assertExists()
        assertEquals(true, selected("day-chip-all"))
    }

    /**
     * An idea lifted from the Ideas view and dropped on a day's chip lands on that day, and the screen stays on Ideas. The platform
     * drag can't be driven in Robolectric: the drop is the chip's `actions.drop` with the plan's payload, as the header test does.
     */
    @Test
    fun testDraggingAnIdeaOntoADayChip() {
        show()
        openLondon()
        showIdeas()
        val idea = harness.items.getValue(london.id).first { it.name == "Borough Market" }
        assertTrue(harness.actions.drop(london.id, listOf(PlanDrag.payload(idea.id)), day(1)))
        compose.waitForIdle()
        assertEquals("Ideas, 1", label("stop-ideas"))
        assertEquals(true, selected("day-chip-ideas"))
        assertEquals("Ideas, 1", label("day-chip-ideas"))
        compose.onNodeWithTag("day-chip-${day(1)}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("plan-${idea.id.toString().lowercase()}").assertExists()
    }

    /** A plan lifted from a day and dropped on the Ideas chip becomes an idea, and the day stays on screen (drop as above). */
    @Test
    fun testDraggingAPlanOntoTheIdeasChip() {
        show()
        openLondon()
        val museum = harness.items.getValue(london.id).first { it.name == "British Museum" }
        assertTrue(harness.actions.drop(london.id, listOf(PlanDrag.payload(museum.id)), null))
        compose.waitForIdle()
        assertEquals("Ideas, 3", label("day-chip-ideas"))
        assertEquals(true, selected("day-chip-${day(0)}"))
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        compose.onAllNodesWithTag("plan-${museum.id.toString().lowercase()}").assertCountEquals(0)
        showIdeas()
        compose.onNodeWithTag("plan-${museum.id.toString().lowercase()}").assertExists()
    }

    /**
     * TalkBack's double tap is each chip's click action, not a touch (F1 §1.6): Ideas, a day and All each show their view and take
     * the selected state.
     */
    @Test
    fun testEachChipsClickActionShowsItsView() {
        show()
        openLondon()
        compose.onNodeWithTag("day-chip-ideas").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(true, selected("day-chip-ideas"))
        assertEquals(false, selected("day-chip-${day(0)}"))
        compose.onNodeWithTag("stop-ideas").assertExists()
        compose.onNodeWithTag(planTag("Borough Market")).assertExists()
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
        compose.onNodeWithText("Add an idea…").assertExists()

        compose.onNodeWithTag("day-chip-all").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(true, selected("day-chip-all"))
        assertEquals(false, selected("day-chip-ideas"))
        compose.onNodeWithTag("stop-ideas").assertExists()
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()

        compose.onNodeWithTag("day-chip-${day(1)}").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(true, selected("day-chip-${day(1)}"))
        assertEquals(false, selected("day-chip-all"))
        compose.onNodeWithTag("day-header-${day(1)}").assertExists()
        compose.onNodeWithTag(planTag("West End show")).assertExists()
        compose.onAllNodesWithTag("stop-ideas").assertCountEquals(0)
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
        compose.onNodeWithText("Add a plan to ${com.mwbm.clearlist.core.featureslogic.TripText.shortDate(day(1))}…").assertExists()
    }

    /** Pushing a day's timeline and coming back keeps the view (F1 §1.3): All, and then a day other than the opening one. */
    @Test
    fun testTheViewIsKeptAcrossAPushedDay() {
        show()
        openLondon()
        showAll()
        compose.onNodeWithTag("day-open-${day(0)}").performClick()
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").assertExists()
        assertEquals(true, selected("day-chip-all"))
        compose.onNodeWithTag("stop-ideas").assertExists()

        compose.onNodeWithTag("day-chip-${day(2)}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-open-${day(2)}").performClick()
        compose.onNodeWithTag("trip-day").assertExists()
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        assertEquals(true, selected("day-chip-${day(2)}"))
        compose.onNodeWithTag("day-header-${day(2)}").assertExists()
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
    }

    /** Each visit to a stop opens day by day (F1 §1.3): leaving the stop on All and coming back opens on its first day. */
    @Test
    fun testTheViewIsNotKeptBetweenVisits() {
        show()
        openLondon()
        showAll()
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("trip-overview").assertExists()
        openLondon()
        compose.waitForIdle()
        assertEquals(true, selected("day-chip-${day(0)}"))
        assertEquals(false, selected("day-chip-all"))
        compose.onAllNodesWithTag("stop-ideas").assertCountEquals(0)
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
        showAll()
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
        compose.onAllNodesWithTag("range-calendar").assertCountEquals(0)
        compose.onNodeWithTag("stop-save").performClick()
        compose.waitForIdle()
        assertEquals("Moved 4 plans to Ideas", compose.onNodeWithTag("trip-undo-message").fetchSemanticsNode().let { label2(it) })
        compose.onAllNodesWithTag("day-header-${day(0)}").assertCountEquals(0)
        assertEquals("Ideas, 6", label("stop-ideas"))
        compose.onNodeWithTag("trip-undo").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-header-${day(0)}").assertExists()
        assertEquals("Ideas, 2", label("day-chip-ideas"))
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
     * F2 §2.2-2.3 (iOS NowNextUITests' `openLondonDay(duringTrip:)`): opened during the trip, the trip goes straight to today's
     * stop. Back shows the overview, which doesn't push again, and whose "Day 1 of n" leads back to the stop in one tap.
     */
    @Test
    fun testDuringTheTripItOpensOnTodaysStop() {
        val during = java.time.Instant.parse("${day(0)}T12:00:00Z")
        compose.setContent {
            TripFrame {
                androidx.compose.runtime.CompositionLocalProvider(LocalTripNow provides { during }) {
                    TripScreen(harness.state, harness.actions, onBack = { backs++ })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").assertExists()
        compose.onNodeWithTag("trip-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("trip-header").assertExists()
        compose.onAllNodesWithTag("stop-agenda").assertCountEquals(0)
        compose.onAllNodesWithTag("trip-progress").assertCountEquals(0)
        val row = compose.onNodeWithTag("trip-today")
        assertTrue(label("trip-today")!!.endsWith(", Today in ${london.name}"))
        row.performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").assertExists()
        assertEquals(0, backs)
    }

    /**
     * F2 §2.2: the choice is made once, as the trip loads. A stop that appears later (a first stop proposed on today, or one that
     * syncs in) is never pushed over the overview the person is using.
     */
    @Test
    fun testAStopAddedDuringTheTripIsNotOpened() {
        val during = java.time.Instant.parse("${day(0)}T12:00:00Z")
        val seeded = harness.lists
        harness.lists = seeded.filter { it.id == harness.state.rootId }
        compose.setContent {
            TripFrame {
                androidx.compose.runtime.CompositionLocalProvider(LocalTripNow provides { during }) {
                    TripScreen(harness.state, harness.actions, onBack = { backs++ })
                }
            }
        }
        compose.waitForIdle()
        // A trip without stops is its own agenda (iOS `TripNodeView` shows `StopAgendaView` for a node without children).
        compose.onAllNodesWithTag("stop-agenda").assertCountEquals(1)
        harness.lists = seeded
        compose.waitForIdle()
        // Still the overview, now with the stops: London (today's) is a card, not a pushed screen.
        compose.onAllNodesWithTag("stop-agenda").assertCountEquals(0)
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").assertExists()
    }

    /** Before the trip there is no stop on today: the trip opens on its overview, with the countdown. */
    @Test
    fun testBeforeTheTripItOpensOnTheOverview() {
        show()
        compose.onNodeWithTag("trip-countdown").assertExists()
        compose.onAllNodesWithTag("stop-agenda").assertCountEquals(0)
        compose.onAllNodesWithTag("trip-today").assertCountEquals(0)
    }

    /**
     * F2 §4.2 (iOS TripUITests.testAddingAStop): with place search on, Add Stop opens on Find a Place, so the first result
     * is one tap away; its way back, named for the form, leaves the form and its range calendar to fill by hand.
     */
    @Test
    fun testAddStopOpensOnFindAPlace() {
        harness.canFindPlace = true
        show()
        compose.onNodeWithTag("trip-add-stop").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("place-search-field").assertExists()
        compose.onAllNodesWithTag("stop-name").assertCountEquals(0)
        compose
            .onNode(
                hasText("Add Stop") and hasClickAction() and hasAnyAncestor(hasTestTag("stop-details-sheet")),
            ).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-name").assertExists()
        compose.onNodeWithTag("range-calendar").assertExists()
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
