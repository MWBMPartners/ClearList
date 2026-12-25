package com.mwbm.clearlist.feature.inbox

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale

/** Each state of choosing where an item is saved (iOS ViewsInboxDestination.swift), over a host that stands in for the store. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxDestinationSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val id = DestinationSamples.ACTION

    private fun show(
        state: InboxStoreState,
        host: InboxHost,
    ) {
        compose.setContent {
            ClearlistTheme { InboxSheetContent(state, host, InboxOpeners(), onDone = {}) }
        }
        compose.waitForIdle()
    }

    private fun proposed() = DestinationSamples.state(DestinationSamples.booking())

    @Test
    fun `a suggestion says so, gives one reason and takes one tap`() {
        val host = ChoosingHost()
        show(proposed(), host)
        compose.onNodeWithTag(inboxTypeTag(id)).assertTextEquals("Concert")
        compose.onNodeWithTag(inboxProviderTag(id)).assertTextEquals("Says it is from Ticketmaster. ClearList can't check that.")
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertTextContains("Suggested").assertTextContains("Phone calendar")
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertTextContains("It has a date.")
        compose.onNodeWithTag(inboxSaveToTag(id)).assertContentDescriptionEquals("Save to Phone calendar")
        for (tag in listOf(inboxSaveToTag(id), inboxChangeTag(id), inboxEditTag(id), inboxDismissTag(id))) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithTag(inboxSaveToTag(id)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(Destination(true) to null), host.chosen)
    }

    @Test
    fun `where the place is chosen, the date reads as a person writes it`() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.System.putString(resolver, Settings.System.TIME_12_24, "24")
        show(proposed(), ChoosingHost())
        compose.onNodeWithText("12 Mar 2027, 19:30", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `a date reads in the phone's way, never moved, and V1 keeps its text`() {
        fun read(value: String) = InboxDestinationText.readableStamp(value, "EEE d MMM yyyy", "HH:mm", Locale.UK)
        assertEquals("Fri 12 Mar 2027, 19:30", read("2027-03-12T19:30:00+09:00"))
        assertEquals("Fri 12 Mar 2027, 19:30", read("2027-03-12T19:30"))
        assertEquals("Fri 12 Mar 2027", read("2027-03-12"))
        val twelve = InboxDestinationText.readableStamp("2027-03-12T19:30", "EEE d MMM yyyy", "h:mm a", Locale.UK)
        assertEquals("Fri 12 Mar 2027, 7:30 pm", twelve)
        for (other in listOf("next Friday", "2027-02-30", "2027-03-12T25:00", "")) assertEquals(other, read(other))

        val v1 = InboxSheetModel.fields(DestinationSamples.booking()).first { it.id == "plans.0.when" }
        assertEquals("2027-03-12 19:30", v1.value)
    }

    @Test
    fun `choosing something else saves that instead`() {
        val host = ChoosingHost()
        show(proposed(), host)
        compose.onNodeWithTag(inboxChangeTag(id)).performClick()
        compose.onNodeWithTag(inboxPickerPlaceTag(DestinationSamples.GARDEN)).performClick()
        compose.onNodeWithTag(INBOX_PICKER_SAVE_TAG).performClick()
        compose.waitForIdle()
        assertEquals(listOf(Destination(true, "list", DestinationSamples.GARDEN) to null), host.chosen)
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertTextContains("Your choice")
    }

    @Test
    fun `asked to be asked, nothing is suggested or preselected`() {
        show(
            proposed(),
            ChoosingHost(DestinationSamples.model(DestinationSuggestion(true, reason = "dated"), preselect = false, level = "ask")),
        )
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertDoesNotExist()
        compose.onNodeWithTag(inboxChangeTag(id)).assertTextContains("Choose Where to Save").performClick()
        compose.onNodeWithTag(INBOX_PICKER_SAVE_TAG).assertIsNotEnabled()
    }

    @Test
    fun `a choice handed back says why and asks again`() {
        show(DestinationSamples.state(DestinationSamples.booking(askedAgain = "archived")), ChoosingHost())
        compose.onNodeWithTag(inboxAskedAgainTag(id)).assertTextEquals("The place you chose is archived. Choose again.")
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertTextContains("Suggested")
    }

    @Test
    fun `the calendar alone waits to be added and can be left`() {
        val host = ChoosingHost()
        val action = DestinationSamples.booking("applying", DestinationSamples.chosen(true, null, null))
        show(DestinationSamples.state(action), host)
        compose.onNodeWithTag(inboxSavedToTag(id)).assertTextEquals("Saving to: Phone calendar")
        compose.onNodeWithTag(inboxCalendarStatusTag(id)).assertTextEquals("Not in your calendar yet.")
        compose.onNodeWithTag(inboxAddCalendarTag(id)).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag(inboxNotNowTag(id)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(id), host.resumed)
        assertEquals(listOf(id), host.gaveUp)
    }

    @Test
    fun `the calendar and a list say both, and never that the event was saved`() {
        val action =
            DestinationSamples.booking(
                "applied",
                DestinationSamples.chosen(true, "list", DestinationSamples.DAYS_OUT, "opened"),
                undo = obj("calendar_stays" to flag(true)),
            )
        show(DestinationSamples.state(action), ChoosingHost())
        compose.onNodeWithTag(inboxSavedToTag(id)).assertTextEquals("Saved to: Phone calendar and Days Out")
        compose.onNodeWithTag(inboxCalendarStatusTag(id)).assertTextEquals("Your calendar was opened.")
        compose
            .onNodeWithTag(inboxCalendarStaysTag(id))
            .assertTextEquals("Undo can't remove a calendar entry. You can delete it in Calendar.")
        compose.onNodeWithTag(inboxRulesAlwaysTag(id)).assertDoesNotExist()
    }

    @Test
    fun `another phone's choice is left to it until its claim runs out`() {
        val action = DestinationSamples.booking("applying", DestinationSamples.chosen(false, "list", DestinationSamples.DAYS_OUT))
        show(DestinationSamples.state(action), ChoosingHost(claimedHere = false))
        compose.onNodeWithText("Being added on another device.").assertIsDisplayed()
        compose.onNodeWithTag(inboxFinishHereTag(id)).assertDoesNotExist()
    }

    @Test
    fun `a place that can only be viewed is refused in words`() {
        show(proposed(), ChoosingHost(outcome = InboxChoiceOutcome.Refused(InboxChoiceProblem.AskedAgain("view_only"))))
        compose.onNodeWithTag(inboxSaveToTag(id)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(inboxNoteTag(InboxSamples.id(1401))).assertTextEquals("You can only view the place you chose. Choose again.")
    }

    @Test
    fun `offline, a choice says so and nothing is queued`() {
        val host = ChoosingHost(outcome = InboxChoiceOutcome.Refused(InboxChoiceProblem.Failed(InboxApiError.Offline)))
        show(proposed(), host)
        compose.onNodeWithTag(inboxSaveToTag(id)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(inboxNoteTag(InboxSamples.id(1401))).assertTextEquals("You're offline. Try again when you're connected.")
        assertEquals(1, host.chosen.size)
    }

    private fun nothingFound() = ChoosingHost(DestinationSamples.model(suggestion = null))

    @Test
    fun `with no suggestion, New List makes one list and saves there, and another try uses it`() {
        val host = nothingFound()
        host.outcome = InboxChoiceOutcome.Refused(InboxChoiceProblem.Failed(InboxApiError.Offline))
        show(proposed(), host)
        compose.onNodeWithTag(inboxNewListTag(id)).assertTextContains("New List…").performClick()
        compose.onNodeWithTag(INBOX_PICKER_NEW_LIST_TAG).assertIsSelected()
        compose.onNodeWithTag(INBOX_PICKER_SAVE_TAG).assertTextContains("Make List").assertIsNotEnabled()
        compose.onNodeWithTag(INBOX_PICKER_LIST_NAME_TAG).performTextInput(" Gigs ")
        compose.onNodeWithTag(INBOX_PICKER_SAVE_TAG).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertTextContains("Your choice").assertTextContains("Gigs")
        compose.onNodeWithTag(inboxSaveToTag(id)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Gigs" to false), host.made)
        val saved = Destination(false, "list", DestinationSamples.MADE) to null
        assertEquals(listOf(saved, saved), host.chosen)
    }

    @Test
    fun `while searching, the new list takes the words unless a place has that name`() {
        val many = (1..9).map { DestinationContainer(InboxSamples.id(500 + it), "Shelf $it", "list") }
        val host = ChoosingHost(DestinationSamples.model().copy(containers = many))
        show(proposed(), host)
        compose.onNodeWithTag(inboxChangeTag(id)).performClick()
        compose.onNodeWithTag(INBOX_PICKER_SEARCH_TAG).performTextInput("shelf 1")
        compose.onNodeWithTag(INBOX_PICKER_NEW_LIST_TAG).assertDoesNotExist()
        compose.onNodeWithTag(INBOX_PICKER_SEARCH_TAG).performTextReplacement("Gigs")
        compose.onNodeWithTag(INBOX_PICKER_NEW_LIST_TAG).assertTextContains("New List “Gigs”").performClick()
        compose.onNodeWithTag(INBOX_PICKER_SAVE_TAG).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Gigs" to false), host.made)
    }

    // Rows filed by a rule without asking are listed for a week.
    @Test
    fun onlyRecentAutomaticFilingsAreListed() {
        fun row(
            policy: String,
            updated: String,
        ) = row(
            actions =
                listOf(
                    action("receipt.create", receiptPayload, state = "applied").copy(policy = text(policy), updatedAt = updated),
                ),
        )
        val now = Instant.parse("2027-03-10T12:00:00Z")
        val rows =
            listOf(row("auto", "2027-03-08T12:00:00Z"), row("review", "2027-03-08T12:00:00Z"), row("auto", "2027-02-01T12:00:00Z"))
        assertEquals(listOf(rows[0].id), InboxSheetModel.filedByItself(rows, now).map { it.id })
    }
}
