package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * Ports of iOS `TripSetupUITests` (ClearlistUITests/TripSetupUITests.swift, same names; F5 §3-4, F6 §5) on the seeded "Spring
 * tour": Add Stay writes a check-in and a check-out in one sheet, a stay finds its leg from the hotel, and the add bar keeps the
 * keyboard for the next plan. New List's several places, iOS's first test there, is `NewListSheetTest` and
 * `NewListViewModelTest` in feature/newlist.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripSetupScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val harness = TripHarness()

    private fun show() {
        compose.setContent { TripFrame { TripScreen(harness.state, harness.actions, onBack = {}) } }
    }

    private fun has(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun text(tag: String) =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString { it.text }
            .orEmpty()

    private fun stopState() =
        compose
            .onNodeWithTag("stay-stop")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.StateDescription)

    private val london get() = harness.lists.first { it.name == TripSeed.LONDON_NAME }
    private val paris get() = harness.lists.first { it.name == TripSeed.PARIS_NAME }

    private fun openLondon() {
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-agenda").assertExists()
    }

    private fun plan(name: String) = harness.items.getValue(london.id).first { it.name == name }

    private fun fieldText(tag: String): String? =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.EditableText)
            ?.text

    /**
     * F5 §3: London's More menu offers Add Stay (a stop of three days with no sub-stops). The sheet proposes the stop's whole
     * stay, first day to last (no stay checks out there yet), so typing the hotel is all Add needs; it writes "Check in" at
     * 15:00 on the first day and "Check out" at 11:00 on the last, in London's zone. iOS picks the hotel from its place search;
     * here Find a Place is off (the harness has no places client), so the name is typed.
     */
    @Test
    fun testAddStayWritesACheckInAndACheckOut() {
        show()
        openLondon()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-details-sheet").assertExists()
        compose.onNodeWithTag("stay-note").assertExists()
        assertFalse("The proposed nights are the stop's own", has("stay-outside"))
        compose.onNodeWithTag("stop-save").assertIsNotEnabled()

        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("stop-name"))).performTextInput("Hotel A")
        compose.onNodeWithTag("stop-save").assertIsEnabled().performClick()
        compose.waitForIdle()

        val first = TripGallery.day(0)
        val last = TripGallery.day(2)
        assertTrue(harness.calls.toString(), "addStay Hotel A $first $last" in harness.calls)
        val checkIn = plan(TripStay.checkInName("Hotel A"))
        val checkOut = plan(TripStay.checkOutName("Hotel A"))
        assertEquals(first, checkIn.dayDate)
        assertEquals(TripTime.instant(first, TripStay.CHECK_IN_MINUTE, TripGallery.LONDON), checkIn.startAt)
        assertEquals(last, checkOut.dayDate)
        assertEquals(TripTime.instant(last, TripStay.CHECK_OUT_MINUTE, TripGallery.LONDON), checkOut.startAt)
        assertFalse("The sheet closes", has("stop-details-sheet"))
        // The stop is still on its first day, which now shows the check-in.
        compose.onNodeWithTag("plan-${checkIn.id.toString().lowercase()}").assertExists()
    }

    /**
     * F7 §4 (docs/plans/designs/F7-suggest-dont-decide.md): after a stay fills London's nights, a toast offers Add Next Stay.
     * It opens Add Stay on the trip, which suggests the next stop with nights left (Paris), greyed as any suggestion.
     */
    @Test
    fun testAddNextStaySuggestsTheNextStop() {
        show()
        openLondon()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("stop-name"))).performTextInput("Hotel A")
        compose.onNodeWithTag("stop-save").assertIsEnabled().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("trip-next-stay").assertExists()
        val message = text("trip-undo-message")
        assertTrue("It says where the next stay would go: $message", "Next: ${TripSeed.PARIS_NAME}" in message)
        compose.onNodeWithTag("trip-next-stay").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-details-sheet").assertExists()
        compose.onNodeWithTag("stay-stop").assert(hasText(TripSeed.PARIS_NAME, substring = true))
        assertEquals("Paris, the next stop, is a suggestion", "Suggested", stopState())
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("stop-name"))).performTextInput("Hotel B")
        compose.onNodeWithTag("stop-save").assertIsNotEnabled()
    }

    /**
     * F6 §2 (docs/plans/designs/F6-stay-finds-its-leg.md): the trip's own More menu offers Add Stay too, suggesting its first
     * leg with nights left (London). A Paris hotel picked in Find a Place suggests Paris instead: the Stop row shows it greyed and
     * the footer says how to confirm it, and Add waits. A tap on the suggestion confirms it; Paris's two days are proposed, and
     * Add writes the check-in on Paris's first day and the check-out on its last, in Paris's zone, and nothing in London.
     */
    @Test
    fun testAHotelSuggestsItsStopAndATapConfirmsIt() {
        harness.canFindPlace = true
        harness.places = listOf(PLAZA_ATHENEE)
        show()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("place-search-field").performTextInput("Plaza")
        compose.waitForIdle()
        // F7 §3: Find a Place looks near the stop suggested on opening (London: the first with nights left) first.
        assertEquals(
            "The hotel search looks near the suggested stop",
            TravelPoint(TripSeed.london.latitude, TripSeed.london.longitude),
            harness.placeNear,
        )
        compose.onNodeWithTag("place-result-0").performClick()
        compose.waitForIdle()

        val name = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("stop-name")))
        val config = name.fetchSemanticsNode().config
        assertEquals("The result names the stay", PLAZA_ATHENEE.name, config.getOrNull(SemanticsProperties.EditableText)?.text)
        compose.onNodeWithTag("stay-stop").assert(hasText(TripSeed.PARIS_NAME, substring = true))
        compose.onNodeWithTag("stay-stop-suggested").assertExists()
        // F7 §2: and why: the Plaza Athénée is 3.6 km from the seeded Paris (`TripSeed.paris`).
        val why = text("stay-stop-suggested")
        assertTrue(
            "The suggestion says how far the hotel is from Paris: $why",
            "from ${TripSeed.PARIS_NAME}" in why && ("4 km" in why || "2 mi" in why),
        )
        assertTrue("Another stop is one tap away, in plain sight", has("stay-stop-other"))
        assertEquals("Not by grey alone: TalkBack says it's a suggestion", "Suggested", stopState())
        assertFalse("The hotel is in Paris", has("stay-far"))
        assertFalse("The proposed nights are Paris's own", has("stay-outside"))
        compose.onNodeWithTag("stop-save").assertIsNotEnabled()

        compose.onNodeWithTag("stay-stop").performClick()
        compose.waitForIdle()
        assertFalse("Confirmed: nothing left to confirm", has("stay-stop-suggested"))
        assertFalse("Confirmed: the Stop row is a plain menu again", has("stay-stop-other"))
        assertEquals("No longer a suggestion", null, stopState())
        compose.onNodeWithTag("stay-stop").assert(hasText(TripSeed.PARIS_NAME, substring = true))
        compose.onNodeWithTag("stop-save").assertIsEnabled().performClick()
        compose.waitForIdle()

        val first = TripGallery.day(TripSeed.LONDON_DAYS)
        val last = TripGallery.day(TripSeed.LONDON_DAYS + 1)
        assertTrue(harness.calls.toString(), "addStay ${PLAZA_ATHENEE.name} $first $last" in harness.calls)
        val plans = harness.items[paris.id].orEmpty()
        val checkIn = plans.first { it.name == TripStay.checkInName(PLAZA_ATHENEE.name) }
        val checkOut = plans.first { it.name == TripStay.checkOutName(PLAZA_ATHENEE.name) }
        val parisZone = ZoneId.of("Europe/Paris")
        assertEquals(first, checkIn.dayDate)
        assertEquals(TripTime.instant(first, TripStay.CHECK_IN_MINUTE, parisZone), checkIn.startAt)
        assertEquals(last, checkOut.dayDate)
        assertEquals(TripTime.instant(last, TripStay.CHECK_OUT_MINUTE, parisZone), checkOut.startAt)
        assertTrue("Nothing in London", harness.items[london.id].orEmpty().none { it.name.startsWith("Check ") })
        assertFalse("The sheet closes", has("stop-details-sheet"))
    }

    /**
     * F8 §4 (docs/plans/designs/F8-suggestions-you-can-trust.md): a confirmed suggestion can be taken back for 5 s: "Paris
     * confirmed." with Undo, which brings the greyed suggestion back (and Add waits again); confirmed again, Undo goes by
     * itself and the confirmation stays. F8 §3: what Add carries to be counted is the last answer, not the undone one.
     */
    @Test
    fun testAConfirmedStopCanBeUndone() {
        harness.canFindPlace = true
        harness.places = listOf(PLAZA_ATHENEE)
        show()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("place-search-field").performTextInput("Plaza")
        compose.waitForIdle()
        compose.onNodeWithTag("place-result-0").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("stay-stop").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-save").assertIsEnabled()
        assertTrue("Undo is offered under the confirmation", has("stay-stop-undo"))
        assertEquals("${TripSeed.PARIS_NAME} confirmed.", text("stay-stop-confirmed"))
        val undoHint =
            compose
                .onNodeWithTag("stay-stop-undo")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
        assertEquals("TalkBack: Double-tap to make the stop a suggestion again", "make the stop a suggestion again", undoHint)

        compose.onNodeWithTag("stay-stop-undo").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("The suggestion is back", has("stay-stop-suggested"))
        assertEquals("Suggested", stopState())
        compose.onNodeWithTag("stop-save").assertIsNotEnabled()
        assertFalse(has("stay-stop-undo"))
        assertFalse(has("stay-stop-confirmed"))

        // Confirmed again, Undo goes by itself after 5 s.
        compose.onNodeWithTag("stay-stop").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("stop-save").assertIsEnabled()
        assertTrue(has("stay-stop-undo"))
        compose.mainClock.advanceTimeBy(6_000)
        compose.waitForIdle()
        assertFalse("Undo lasts 5 s", has("stay-stop-undo"))
        assertFalse(has("stay-stop-confirmed"))
        compose.onNodeWithTag("stop-save").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(
            "One suggestion, by the hotel, kept: the undone confirmation isn't counted",
            listOf(listOf(SuggestionTally.Kind.HOTEL_STOP to true)),
            harness.staySuggestions,
        )
    }

    /**
     * F8 §1: a hotel near a stay the user already has in a stop with nights left says so: "from Canary Riverside Hotel, your
     * stay in London". London's first night is booked at Canary Wharf, 7 km from London's own point; a hotel 400 m from it is
     * suggested from that stay, not from the city.
     */
    @Test
    fun testTheSuggestionNamesTheStayItIsNear() {
        val drafts = TripStay.drafts(CANARY.name, CANARY, TripGallery.day(0), TripGallery.day(1), TripGallery.LONDON, london.id.toString())
        val londonPlans = harness.items.getValue(london.id)
        val stay =
            drafts.mapIndexed { index, draft ->
                ListItem(
                    name = draft.name,
                    emoji = "",
                    sortOrder = londonPlans.size + index,
                    dayDate = draft.dayDate,
                    startAt = draft.start?.let(Instant::ofEpochSecond),
                    place = draft.place,
                    createdAt = TripGallery.NOW,
                )
            }
        harness.items = harness.items + (london.id to londonPlans + stay)
        harness.canFindPlace = true
        harness.places = listOf(DOCKSIDE)
        show()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("place-search-field").performTextInput("Dockside")
        compose.waitForIdle()
        compose.onNodeWithTag("place-result-0").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("stay-stop").assert(hasText(TripSeed.LONDON_NAME, substring = true))
        val why = text("stay-stop-suggested")
        assertTrue(
            "The suggestion names the stay it is near: $why",
            "from ${CANARY.name}, your stay in ${TripSeed.LONDON_NAME}. Tap it to confirm." in why,
        )
    }

    /**
     * F6 §2: the suggestion is never forced. Touch and hold on it lists the trip's stops; picking London puts the Paris hotel
     * in London, with London's nights, and nothing in Paris.
     */
    @Test
    fun testHoldingTheSuggestedStopPicksAnother() {
        harness.canFindPlace = true
        harness.places = listOf(PLAZA_ATHENEE)
        show()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("place-search-field").performTextInput("Plaza")
        compose.waitForIdle()
        compose.onNodeWithTag("place-result-0").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("stay-stop").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNode(hasText("${TripSeed.LONDON_NAME} · ", substring = true)).performClick()
        compose.waitForIdle()
        assertFalse("Picked: nothing left to confirm", has("stay-stop-suggested"))
        compose.onNodeWithTag("stop-save").assertIsEnabled().performClick()
        compose.waitForIdle()

        val plans = harness.items[london.id].orEmpty()
        assertEquals(TripGallery.day(0), plans.first { it.name == TripStay.checkInName(PLAZA_ATHENEE.name) }.dayDate)
        assertTrue("Nothing in Paris", harness.items[paris.id].orEmpty().none { it.name.startsWith("Check ") })
    }

    /**
     * F7 §2: another stop is in plain sight too: Pick Another Stop… under the suggestion lists the others (not the suggested
     * one: a tap on it confirms that), and picking London chooses it with London's nights.
     */
    @Test
    fun testPickAnotherStopIsInPlainSight() {
        harness.canFindPlace = true
        harness.places = listOf(PLAZA_ATHENEE)
        show()
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-add-stay").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("place-search-field").performTextInput("Plaza")
        compose.waitForIdle()
        compose.onNodeWithTag("place-result-0").performClick()
        compose.waitForIdle()

        val parisRows = { compose.onAllNodes(hasText("${TripSeed.PARIS_NAME} · ", substring = true)).fetchSemanticsNodes().size }
        val parisBefore = parisRows()
        compose.onNodeWithTag("stay-stop-other").assertExists().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("${TripSeed.LONDON_NAME} · ", substring = true)).assertExists()
        assertEquals("Not the suggested one: a tap on the suggestion confirms that", parisBefore, parisRows())
        compose.onNode(hasText("${TripSeed.LONDON_NAME} · ", substring = true)).performClick()
        compose.waitForIdle()
        assertFalse("Picked: nothing left to confirm", has("stay-stop-suggested"))
        assertFalse(has("stay-stop-other"))
        compose.onNodeWithTag("stop-save").assertIsEnabled().performClick()
        compose.waitForIdle()

        val plans = harness.items[london.id].orEmpty()
        assertEquals(TripGallery.day(0), plans.first { it.name == TripStay.checkInName(PLAZA_ATHENEE.name) }.dayDate)
    }

    /**
     * F5 §4: Done on a plan adds it and leaves the field focused and empty, so the next one is typed straight away; Done on an
     * empty field adds nothing and lets go of the field (and so of the keyboard), as iOS's Return ends editing.
     */
    @Test
    fun testTheAddBarKeepsTheKeyboardForTheNextPlan() {
        show()
        openLondon()
        val day = TripGallery.day(2)
        compose.onNodeWithTag("day-chip-$day").performClick()
        compose.waitForIdle()
        val before = harness.items.getValue(london.id).size

        compose.onNodeWithTag("add-plan").performTextInput("Supper 19:30")
        compose.onNodeWithTag("add-plan").performImeAction()
        compose.waitForIdle()
        val supper = plan("Supper")
        assertEquals(day, supper.dayDate)
        assertEquals(TripTime.instant(day, 19 * 60 + 30, TripGallery.LONDON), supper.startAt)
        compose.onNodeWithTag("plan-${supper.id.toString().lowercase()}").assertExists()
        compose.onNodeWithTag("add-plan").assertIsFocused()
        assertEquals("", fieldText("add-plan"))

        compose.onNodeWithTag("add-plan").performTextInput("Night walk 21:00")
        compose.onNodeWithTag("add-plan").performImeAction()
        compose.waitForIdle()
        val walk = plan("Night walk")
        assertEquals(day, walk.dayDate)
        assertEquals(TripTime.instant(day, 21 * 60, TripGallery.LONDON), walk.startAt)
        compose.onNodeWithTag("add-plan").assertIsFocused()

        compose.onNodeWithTag("add-plan").performImeAction()
        compose.waitForIdle()
        assertEquals("Two plans, and nothing for the empty Done", before + 2, harness.items.getValue(london.id).size)
        compose.onNodeWithTag("add-plan").assertIsNotFocused()
    }

    private companion object {
        /** iOS `UITestPlaceSeed`'s Paris hotel (UtilitiesUITestSeeds.swift). */
        val PLAZA_ATHENEE =
            Place("Hôtel Plaza Athénée", "25 Avenue Montaigne, 75008 Paris, France", 48.8662, 2.3046, null, "Europe/Paris")

        /** F8 §1: a stay at Canary Wharf, 7 km east of the seeded London's point, and a hotel 400 m from it. */
        val CANARY = Place("Canary Riverside Hotel", "Canary Wharf, London E14, United Kingdom", 51.5054, -0.0235, null, "Europe/London")
        val DOCKSIDE = Place("Dockside Suites", "Canary Wharf, London E14, United Kingdom", 51.5030, -0.0190, null, "Europe/London")
    }
}
