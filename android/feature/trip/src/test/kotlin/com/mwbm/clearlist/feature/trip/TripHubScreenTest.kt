package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.tripTravellers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The main flow of each of V2's trip screens (P7-1 to P7-4), on the real repository over an in-memory store. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h1600dp-hdpi")
class TripHubScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) = compose.setContent { TripFrame { content() } }

    private fun showTrip(fixture: HubFixture) =
        show {
            TripScreen(fixture.harness.state, fixture.harness.actions, onBack = {}, hub = fixture.screen)
        }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun type(
        tag: String,
        text: String,
    ) {
        compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun absent(tag: String) = compose.onNodeWithTag(tag).assertDoesNotExist()

    @Test
    fun `without a hub the trip has none of it`() {
        val fixture = HubFixture()
        show { TripScreen(fixture.harness.state, fixture.harness.actions, onBack = {}) }
        absent("trip-hub")
    }

    @Test
    fun `the hub leads the trip, and travellers are edited from it`() {
        val fixture = HubFixture()
        showTrip(fixture)
        compose.onNodeWithTag("trip-hub-next").assertIsDisplayed()
        compose.onNodeWithTag("trip-hub-booking-${HubFixture.MUSEUM}").assertHasClickAction().assertHeightIsAtLeast(48.dp)
        tap("trip-hub-edit-facts")
        compose.onNodeWithTag("trip-travellers").performTextReplacement("0")
        compose.onNodeWithTag("trip-facts-save").performClick()
        compose.waitForIdle()
        assertTrue("a number out of bounds isn't saved", fixture.calls.isEmpty())
        compose.onNodeWithTag("trip-sheet-error").assertExists()
        compose.onNodeWithTag("trip-travellers").performTextReplacement("4")
        compose.onNodeWithTag("trip-facts-save").performClick()
        compose.waitForIdle()
        assertEquals(4, fixture.facts.root.tripTravellers)
        absent("trip-travellers")
    }

    @Test
    fun `a packing list is added with one tap`() {
        val fixture = HubFixture()
        showTrip(fixture)
        tap("trip-hub-add-packing")
        assertTrue(fixture.hasPackingList)
        absent("trip-hub-add-packing")
    }

    @Test
    fun `a trip without stops keeps its days with a packing list, which opens inside the trip`() {
        val fixture = HubFixture(oneStop = true)
        var opened: java.util.UUID? = null
        show {
            TripScreen(
                fixture.harness.state,
                fixture.harness.actions,
                onBack = {},
                hub = fixture.screen,
                checklist = { id, _ -> opened = id },
            )
        }
        compose.onNodeWithTag("trip-hub").assertExists()
        absent("trip-overview")
        tap("trip-hub-add-packing")
        compose.onNodeWithTag("trip-hub").assertExists()
        absent("trip-overview")
        compose.onNodeWithTag("trip-hub-packing-Packing").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(
            fixture.facts.lists
                .first { it.name == "Packing" }
                .id,
            opened,
        )
    }

    @Test
    fun `a view only member sees the hub and can change nothing`() {
        val fixture = HubFixture(viewer = true)
        showTrip(fixture)
        compose.onNodeWithTag("trip-hub").assertExists()
        absent("trip-hub-edit-facts")
        absent("trip-hub-add-packing")
    }

    @Test
    fun `a change is offered, and written only when tapped`() {
        val fixture = HubFixture()
        show { BookingChangeSheet(fixture.museumId, fixture.ui, true, fixture) {} }
        compose.onNodeWithTag("booking-change-cost").assertExists()
        assertEquals(2400L, fixture.plan(fixture.museumId).costMinor)
        tap("booking-accept-cost")
        assertEquals(2600L, fixture.plan(fixture.museumId).costMinor)
        absent("booking-accept-cost")
    }

    @Test
    fun `someone who can't edit is offered nothing to accept`() {
        val fixture = HubFixture()
        show { BookingChangeSheet(fixture.museumId, fixture.ui, false, fixture) {} }
        compose.onNodeWithTag("booking-change-cost").assertExists()
        absent("booking-accept-cost")
    }

    @Test
    fun `a plan shows its cancel-by date and offers the comparison`() {
        val fixture = HubFixture()
        var compared = false
        show { BookingPlanRows(fixture.museumId, fixture.ui, fixture, true) { compared = true } }
        compose.onNodeWithTag("plan-cancel-by").assertExists()
        compose.onNodeWithTag("plan-compare-booking").performClick()
        assertTrue(compared)
    }

    @Test
    fun `a copy is previewed, says what stays behind, and is made once`() {
        val fixture = HubFixture()
        var opened = 0
        show { TripCopySheet(fixture.ui, fixture, { opened++ }) {} }
        compose.onNodeWithTag("trip-copy-left-out").assertExists()
        absent("trip-copy-open")
        tap("trip-copy-go")
        assertEquals(1, fixture.calls.count { it == "copy" })
        tap("trip-copy-open")
        assertEquals(1, opened)
    }

    @Test
    fun `a stay is compared, chosen, reviewed and only then added`() {
        val fixture = HubFixture()
        fixture.holds(fixture.draft())
        show { StaySheet(fixture.ui, true, StayPlaceSearch(), fixture) {} }
        compose.onNodeWithTag("stay-base-Hotel Roma").assertExists()
        tap("stay-compare")
        tap("stay-choose-1")
        tap("stay-review")
        compose.onNodeWithTag("stay-preview").assertExists()
        assertTrue("nothing is added before the tap", "acceptStay" !in fixture.calls)
        tap("stay-add-to-trip")
        compose.onNodeWithTag("stay-added").assertExists()
        val names =
            fixture.facts.lists
                .flatMap(fixture.facts::plans)
                .map { it.name }
        assertTrue("$names", "Check in: Hotel Roma" in names)
    }

    @Test
    fun `typed times, journeys and choices are saved with the draft`() {
        val fixture = HubFixture()
        fixture.holds(fixture.draft())
        show { StaySheet(fixture.ui, true, StayPlaceSearch(), fixture) {} }
        compose.onNodeWithTag("stay-map").assertExists()
        // Half a time isn't kept, and is said to be no time.
        type("stay-checkin-Hotel Roma", "15")
        compose.onNodeWithText("Write it as a 24-hour time, like 15:00.").assertExists()
        type("stay-checkin-Hotel Roma", "15.00")
        type("stay-checkout-Hotel Roma", "11:00")
        tap("stay-minnights-Hotel Roma")
        compose.onNodeWithText("2").performClick()
        tap("stay-mode")
        compose.onNodeWithText("Walking").performClick()
        val plan = stayActivities(fixture.facts.stayTrip()).first()
        type("stay-opens-${plan.name}", "9:00")
        tap("stay-journey-from")
        compose.onAllNodesWithText("Hotel Roma").onLast().performClick()
        tap("stay-journey-to")
        compose.onAllNodesWithText(plan.name).onLast().performClick()
        type("stay-journey-minutes", "25")
        tap("stay-journey-add")
        compose.onNodeWithTag("stay-journey-Hotel Roma-${plan.name}").assertExists()
        tap("stay-save")
        val saved = (StayDraft.read(fixture.facts.root.stayDraftJson) as StayDraft.Reading.Draft).draft
        val base = saved.bases.single()
        assertEquals(listOf("15:00", "11:00", 2), listOf(base.checkIn, base.checkOut, base.minNights))
        assertEquals("walk", saved.mode)
        assertEquals("09:00", saved.activities.first { it.item == plan.id }.opens)
        assertEquals(listOf(StayDraft.Leg("b1", plan.id, 25)), saved.legs)
    }

    @Test
    fun `an option says what nobody typed`() {
        val fixture = HubFixture()
        fixture.holds(fixture.draft())
        show { StaySheet(fixture.ui, true, StayPlaceSearch(), fixture) {} }
        tap("stay-compare")
        compose
            .onNodeWithTag("stay-option-1")
            .assertTextContains("Not checked: opening hours, minimum stays, journey length", substring = true)
    }

    @Test
    fun `a comparison that finishes after the draft changed is dropped`() {
        val fixture = HubFixture()
        fixture.holds(fixture.draft())
        val late = kotlinx.coroutines.CompletableDeferred<Unit>()
        fixture.held = late
        show { StaySheet(fixture.ui, true, StayPlaceSearch(), fixture) {} }
        tap("stay-compare")
        compose.onNodeWithTag("stay-price-Hotel Roma").performScrollTo().performTextReplacement("80")
        compose.waitForIdle()
        fixture.held = null
        compose.runOnIdle { late.complete(Unit) }
        compose.waitForIdle()
        absent("stay-choose-1")
        // And the new draft can still be compared.
        tap("stay-compare")
        compose.onNodeWithTag("stay-choose-1").assertExists()
    }

    @Test
    fun `the preview of another choice of parts is never the one offered`() {
        val fixture = HubFixture()
        show { TripCopySheet(fixture.ui, fixture, {}) {} }
        compose.onNodeWithTag("trip-copy-go").assertExists()
        val late = kotlinx.coroutines.CompletableDeferred<Unit>()
        fixture.held = late
        tap("trip-copy-part-plans")
        absent("trip-copy-go")
        compose.runOnIdle { late.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithTag("trip-copy-go").assertExists()
    }

    @Test
    fun `the facts sheet keeps what was typed across a restart`() {
        val fixture = HubFixture()
        val restoration =
            androidx.compose.ui.test.junit4
                .StateRestorationTester(compose)
        restoration.setContent { TripFrame { TripFactsSheet(fixture.ui, fixture) {} } }
        compose.onNodeWithTag("trip-travellers").performTextReplacement("7")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("trip-travellers").assertTextContains("7")
    }
}
