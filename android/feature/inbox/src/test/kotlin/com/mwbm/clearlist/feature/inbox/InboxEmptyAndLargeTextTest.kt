package com.mwbm.clearlist.feature.inbox

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class InboxEmptyAndLargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    private var host = FakeInboxHost()

    private fun show(
        state: InboxStoreState,
        fontScale: Float = 1f,
        style: ClearlistStyle = ClearlistStyle.NATIVE,
    ) = compose.setContent {
        ClearlistTheme(style = style, darkMode = false) {
            Scaled(fontScale) { InboxSheetContent(state, host, InboxOpeners(), onDone = {}) }
        }
    }

    @Composable
    private fun Scaled(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) = CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale), content = content)

    /** Nothing cached and the server out of reach is not "nothing to review" and no more. */
    @Test
    fun `an empty inbox that couldn't be read says so`() {
        show(InboxStoreState(lastError = InboxApiError.Offline))
        compose.onNodeWithTag(INBOX_REFRESH_ERROR_TAG).assertIsDisplayed()
        compose.onNodeWithTag(INBOX_EMPTY_TAG).assertIsDisplayed()
    }

    @Test
    fun `an empty inbox can be pulled down to look again`() {
        show(InboxStoreState())
        compose.waitForIdle()
        val before = host.refreshes
        compose.onNodeWithTag(INBOX_EMPTY_TAG).performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(before + 1, host.refreshes)
        compose.onNodeWithTag(INBOX_REFRESH_ERROR_TAG).assertDoesNotExist()
    }

    @Test
    fun `at the largest text a capture's whole name shows`() {
        val row = InboxSamples.nothingFound
        val long = "Confirmation of your booking for the guided walk along the old town walls and the harbour"
        show(InboxSamples.state(row.copy(title = long)), fontScale = 2f, style = ClearlistStyle.COMPACT)
        val laid = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(long, useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!(laid)
        assertFalse(laid.single().hasVisualOverflow)
    }

    /** Open, Always Do This and Undo sat in one row whatever the text size, each squeezed. */
    @Test
    fun `at the largest text a filed item's buttons are whole, one under another`() {
        val action = InboxSamples.organised.actions.single()
        val id = action.id.lowercase()
        val mugs = InboxApplier.Destination.ListOrTrip(UUID.randomUUID())
        host = FakeInboxHost(destinations = mapOf(action.id to mugs), supportsRules = true)
        show(InboxSamples.state(InboxSamples.organised), fontScale = 2f, style = ClearlistStyle.COMPACT)
        compose.onNodeWithTag(inboxUndoTag(id)).performScrollTo().assertIsDisplayed()
        for (tag in listOf(inboxOpenTag(id), inboxRulesAlwaysTag(id), inboxUndoTag(id))) {
            val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            val label = (listOf(node) + node.children).first { SemanticsActions.GetTextLayoutResult in it.config }
            val laid = mutableListOf<TextLayoutResult>()
            label.config[SemanticsActions.GetTextLayoutResult].action!!(laid)
            val text = laid.single()
            assertEquals("${text.layoutInput.text}: one line", 1, text.lineCount)
            // Not `hasVisualOverflow`: centred text always claims the whole width it was offered.
            val word = text.getLineRight(0) - text.getLineLeft(0)
            assertTrue("${text.layoutInput.text}: $word wide in ${text.size.width}", word <= text.size.width + 1)
        }
    }
}
