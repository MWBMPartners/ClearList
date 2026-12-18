package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.EventForm
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * The event under touch and TalkBack (iOS ViewsListEventSheet.swift; ViewsListDetailView.swift:1005-1016): More's
 * Add Event Details / Event Details, the card read as one button with its countdown, the sheet's switch, Starts
 * capsules, place and Open in Maps, Done and Remove Event Details, Who's Coming and Your Reply with its failure, and a
 * view-only copy that can reply but not change the event. In British English, as the iOS references.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class EventScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val saved = mutableListOf<EventForm>()

    private val actions =
        ListDetailActions(
            eventShown = { calls += "shown" },
            saveEvent = {
                saved += it
                calls += "save"
            },
            replyToEvent = { calls += "reply ${it?.raw}" },
            openMaps = { calls += "maps $it" },
        )

    private var state: ListDetailState by mutableStateOf(Gallery.state(Gallery.loml, Gallery.lomlItems))

    private val shared: ListDetailState
        get() =
            Gallery
                .state(Gallery.eventShared, Gallery.sharedLomlItems, members = Gallery.eventMembers)
                .copy(eventReplies = Gallery.eventReplies)

    private fun show(initial: ListDetailState) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalNow provides { Gallery.NOW },
                    LocalZone provides { Gallery.ZONE },
                    LocalSheetWindow provides inPlaceSheetWindow(),
                ) { ListDetailScreen(state, actions) }
            }
        }
    }

    private fun menuEntry(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(isPopup()))

    private fun noMenuEntry(title: String) =
        assertTrue(compose.onAllNodes(hasText(title) and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun openFromMenu(title: String) {
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry(title).performClick()
        compose.waitUntil(5_000) { shows("When") }
    }

    private val dateSwitch get() =
        compose.onNode(
            hasText("Date & Time") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState),
        )

    private val placeField
        get() =
            compose.onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText) and hasContentDescription("Place or address"),
            )

    @Test
    fun `More offers Add Event Details, Event Details once there is one, never on a template or a view-only copy`() {
        show(Gallery.state(Gallery.loml, Gallery.lomlItems))
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Add Event Details…").assertIsDisplayed()
        noMenuEntry("Event Details…")
        compose.onNodeWithContentDescription("More options").performClick()

        state = Gallery.state(Gallery.eventLoml, Gallery.lomlItems)
        compose.onNodeWithContentDescription("More options").performClick()
        menuEntry("Event Details…").assertIsDisplayed()
        noMenuEntry("Add Event Details…")
        compose.onNodeWithContentDescription("More options").performClick()

        for (list in listOf(Gallery.eventLoml.copy(isTemplate = true), Gallery.eventShared.copy(shareRole = ShareRole.VIEWER))) {
            state = Gallery.state(list, Gallery.lomlItems)
            compose.onNodeWithContentDescription("More options").performClick()
            noMenuEntry("Event Details…")
            noMenuEntry("Add Event Details…")
            compose.onNodeWithContentDescription("More options").performClick()
        }
    }

    @Test
    fun `the card reads as one button with its countdown, when, where and who's coming, and opens the sheet`() {
        show(shared)
        val card = compose.onNodeWithTag("event-card", useUnmergedTree = false)
        card.assert(role(Role.Button)).assert(hasClickAction())
        val node = card.fetchSemanticsNode()
        // iOS's hint "Shows the event details", after TalkBack's own "Double-tap to".
        assertEquals("show the event details", node.config.getOrNull(SemanticsActions.OnClick)?.label)
        val read =
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .map { it.text }
        assertEquals(
            listOf("Countdown: 4 days, 9 hours, 19 minutes", "Sun 1 Nov at 19:00", "Southbank Centre, London", "2 going · 1 maybe"),
            read,
        )
        card.performClick()
        compose.waitUntil(5_000) { shows("Who's Coming") }
        assertEquals(listOf("shown"), calls)
    }

    @Test
    fun `a new event's switch shows Starts at 7 pm, the place shows Open in Maps, and Done saves the form`() {
        show(Gallery.state(Gallery.loml, Gallery.lomlItems))
        openFromMenu("Add Event Details…")
        assertEquals(listOf("shown"), calls)
        dateSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)).assert(role(Role.Switch))
        assertTrue(!shows("Starts"))
        assertTrue(!shows("Open in Maps"))
        // No event yet: nothing to remove.
        assertTrue(!shows("Remove Event Details"))

        dateSwitch.performClick()
        dateSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithText("Starts").assertIsDisplayed()
        // 7 pm today in London, in the compact picker's capsules.
        compose.onNodeWithText("28 Oct 2026").assert(role(Role.Button))
        compose.onNodeWithText("19:00").assert(role(Role.Button))

        placeField.performTextReplacement("Southbank Centre")
        // Find on Map (M4) pushes Open in Maps below the medium detent: scrolled to, as a finger would.
        compose.onNodeWithText("Open in Maps").performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf("shown", "maps Southbank Centre", "save"), calls)
        // The end waits at three hours after the start, off.
        assertEquals(
            EventForm(true, Instant.parse("2026-10-28T19:00:00Z"), "Southbank Centre", end = Instant.parse("2026-10-28T22:00:00Z")),
            saved.single(),
        )
        compose.waitUntil(5_000) { !shows("When") }
    }

    @Test
    fun `Remove Event Details saves no date and no place and closes the sheet`() {
        show(Gallery.state(Gallery.eventLoml, Gallery.lomlItems))
        openFromMenu("Event Details…")
        dateSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithText("1 Nov 2026").assertIsDisplayed()
        compose
            .onNodeWithText("Remove Event Details")
            .performScrollTo()
            .assert(role(Role.Button))
            .performClick()
        assertEquals(EventForm(false, Gallery.EVENT, "", end = Gallery.EVENT.plusSeconds(3 * 3_600)), saved.single())
        compose.waitUntil(5_000) { !shows("When") }
    }

    @Test
    fun `Who's Coming reads each member's reply, and Your Reply offers iOS's choices`() {
        show(shared)
        compose.onNodeWithTag("event-card").performClick()
        compose.waitUntil(5_000) { shows("Who's Coming") }
        compose.onNodeWithText("Who's Coming").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        for ((name, reply) in listOf("You" to "Going", "Aleesha" to "Going", "Jo" to "No Reply", "Sam" to "Maybe")) {
            compose.onNode(hasText(name) and hasText(reply)).performScrollTo().assertIsDisplayed()
        }
        val picker = compose.onNode(hasText("Your Reply") and hasClickAction())
        picker.performScrollTo().assert(role(Role.DropdownList)).assert(hasText("Going"))
        picker.performClick()
        for (choice in listOf("No Reply", "Going", "Maybe", "Can't Go")) menuEntry(choice).assertIsDisplayed()
        menuEntry("Maybe").performClick()
        // The same choice again changes nothing, as iOS's picker doesn't call its binding.
        picker.performClick()
        menuEntry("Going").performClick()
        picker.performClick()
        menuEntry("No Reply").performClick()
        assertEquals(listOf("shown", "reply maybe", "reply null"), calls)

        state = state.copy(eventReplyFailed = true)
        compose.onNodeWithText("Couldn't save your reply. Check your connection.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a view-only copy's member can reply but not change the date or place, nor remove them`() {
        val viewer = Gallery.eventShared.copy(shareRole = ShareRole.VIEWER)
        show(Gallery.state(viewer, Gallery.sharedLomlItems, members = Gallery.eventMembers).copy(eventReplies = Gallery.eventReplies))
        compose.onNodeWithTag("event-card").performClick()
        compose.waitUntil(5_000) { shows("Who's Coming") }
        dateSwitch.assertIsNotEnabled()
        placeField.assertIsNotEnabled()
        compose.onNodeWithText("1 Nov 2026").assertIsNotEnabled()
        assertTrue(!shows("Remove Event Details"))
        // Open in Maps still works, as on iOS.
        compose.onNodeWithText("Open in Maps").performScrollTo().performClick()
        compose.onNode(hasText("Your Reply") and hasClickAction()).performScrollTo().performClick()
        menuEntry("Can't Go").performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf("shown", "maps Southbank Centre, London", "reply not_going"), calls)
        assertTrue(saved.isEmpty())
    }
}
