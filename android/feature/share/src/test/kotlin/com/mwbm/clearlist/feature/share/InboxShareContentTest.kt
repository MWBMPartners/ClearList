package com.mwbm.clearlist.feature.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxShareReport
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** The smart-filing share's words: confirm first, then saved on the device; or why not, and Done. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class InboxShareContentTest {
    @get:Rule
    val compose = createComposeRule()

    private var done = 0
    private var confirmed = 0
    private var cancelled = 0

    private var current by mutableStateOf(InboxShareState())
    private var composed = false

    private fun show(state: InboxShareState) {
        current = state
        if (!composed) {
            composed = true
            compose.setContent {
                ShareFrame(dark = false) {
                    InboxShareContent(current, onDone = { done++ }, onConfirm = { confirmed++ }, onCancel = { cancelled++ })
                }
            }
        }
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `confirm names Smart Inbox, the count and a sanitised preview, with Save and Cancel`() {
        show(InboxShareState(InboxSharePhase.CONFIRM, itemCount = 2, preview = "Milk Eggs", offerId = 1))
        compose.onNodeWithTag(INBOX_SHARE_CONFIRM_TAG).assertExists()
        compose.onNodeWithText("2 items").assertExists()
        assertEquals(2, compose.onAllNodesWithText("Save to Smart Inbox").fetchSemanticsNodes().size)
        compose.onNodeWithTag(INBOX_SHARE_PREVIEW_TAG).assertExists()
        compose.onNodeWithText("Milk Eggs").assertExists()
        compose.onNodeWithText("Cancel").assertExists()
        compose.onNodeWithTag(INBOX_SHARE_CONFIRM_TAG).performClick()
        assertEquals(1, confirmed)
        compose.onNodeWithTag(INBOX_SHARE_CANCEL_TAG).performClick()
        assertEquals(1, cancelled)
        assertEquals(false, shown(INBOX_SHARE_DONE_TAG))
    }

    @Test
    fun `one item uses the singular count`() {
        show(InboxShareState(InboxSharePhase.CONFIRM, itemCount = 1, preview = "Screenshot", offerId = 1))
        compose.onNodeWithText("1 item").assertExists()
        compose.onNodeWithTag(INBOX_SHARE_CONFIRM_TAG).assertExists()
    }

    @Test
    fun `saving shows Saving and no button`() {
        show(InboxShareState(InboxSharePhase.SAVING))
        compose.onNodeWithText("Saving…").assertExists()
        assertEquals(false, shown(INBOX_SHARE_DONE_TAG))
        assertEquals(false, shown(INBOX_SHARE_CONFIRM_TAG))
    }

    @Test
    fun `saved says Saved on Device with no prompt`() {
        show(InboxShareState(InboxSharePhase.SAVED, report = InboxShareReport(saved = listOf(UUID.randomUUID()))))
        compose.onNodeWithTag(INBOX_SHARE_SAVED_TAG).assertExists()
        compose.onNodeWithText("Saved on Device").assertExists()
        compose.onNodeWithText("ClearList sends it when it can.").assertExists()
        assertEquals(false, shown(INBOX_SHARE_DONE_TAG))
        assertEquals(true, shown(INBOX_SHARE_STATUS_TAG))
    }

    @Test
    fun `a problem names what was left out and waits for Done`() {
        show(
            InboxShareState(
                InboxSharePhase.SAVED_WITH_PROBLEMS,
                report = InboxShareReport(saved = listOf(UUID.randomUUID()), tooLarge = 1, unsupported = 2, skipped = 1, failed = 1),
            ),
        )
        compose.onNodeWithText("Saved on Device").assertExists()
        compose.onNodeWithText("1 too large, 2 not supported, 2 not saved.").assertExists()
        compose.onNodeWithTag(INBOX_SHARE_DONE_TAG).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `smart filing off is one notice with Done`() {
        show(InboxShareState(InboxSharePhase.OFF))
        compose.onNodeWithText("Smart Filing Is Off").assertExists()
        compose.onNodeWithText("Turn it on in ClearList Settings to save images and screenshots.").assertExists()
        compose.onNodeWithTag(INBOX_SHARE_DONE_TAG).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `nothing saved says why`() {
        listOf(
            InboxShareFailure.TOO_LARGE to "That file is too large. The limit is 10 MB.",
            InboxShareFailure.UNSUPPORTED to "ClearList can't read this type of file yet.",
            InboxShareFailure.GENERIC to "ClearList couldn't save this. Try again.",
        ).forEach { (failure, text) ->
            show(InboxShareState(InboxSharePhase.FAILED, failure))
            compose.onNodeWithText("Couldn't Save").assertExists()
            compose.onNodeWithText(text).assertExists()
        }
    }
}
