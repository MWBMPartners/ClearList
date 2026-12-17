package com.mwbm.clearlist.feature.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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

/** The smart-filing share's words (iOS `SmartInboxSaveView`): saved on the device, no prompt; or why not, and Done. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class InboxShareContentTest {
    @get:Rule
    val compose = createComposeRule()

    private var done = 0

    private var current by mutableStateOf(InboxShareState())
    private var composed = false

    private fun show(state: InboxShareState) {
        current = state
        if (!composed) {
            composed = true
            compose.setContent { ShareFrame(dark = false) { InboxShareContent(current) { done++ } } }
        }
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `saving shows Saving and no button`() {
        show(InboxShareState())
        compose.onNodeWithText("Saving…").assertExists()
        assertEquals(false, shown(INBOX_SHARE_DONE_TAG))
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
