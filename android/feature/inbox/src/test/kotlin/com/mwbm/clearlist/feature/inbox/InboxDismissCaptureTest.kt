package com.mwbm.clearlist.feature.inbox

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A capture with nothing to decide on the sheet (iOS `InboxRowView.dismissCapture`): its own Dismiss, 44 points tall and named for
 * TalkBack, asks the store for that capture, and a refusal is said under the row. In every style.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxDismissCaptureTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val row: InboxRow = InboxSamples.nothingFound

    private fun dismissed() = FakeInboxHost(outcome = InboxDecisionOutcome.Dismissed)

    private fun dismiss(
        style: ClearlistStyle,
        host: FakeInboxHost,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    Box(Modifier.fillMaxSize()) {
                        val sheet = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
                        InboxSheet(InboxSamples.state(row), host, InboxOpeners(), onDismiss = {}, sheetState = sheet)
                    }
                }
            }
        }
        compose
            .onNodeWithTag(inboxDismissCaptureTag(row.id))
            .assertContentDescriptionEquals("Dismiss Page.png")
            .assertHeightIsAtLeast(44.dp)
            .performClick()
        compose.waitForIdle()
        assertEquals(listOf(row.id), host.dismissed)
    }

    @Test
    fun `dismiss asks for the capture in native`() = dismiss(ClearlistStyle.NATIVE, dismissed())

    @Test
    fun `dismiss asks for the capture in ledger`() = dismiss(ClearlistStyle.LEDGER, dismissed())

    @Test
    fun `dismiss asks for the capture in tint`() = dismiss(ClearlistStyle.TINT, dismissed())

    @Test
    fun `dismiss asks for the capture in soft`() = dismiss(ClearlistStyle.SOFT, dismissed())

    @Test
    fun `dismiss asks for the capture in compact`() = dismiss(ClearlistStyle.COMPACT, dismissed())

    @Test
    fun `a refusal is said under the row and dismiss stays`() {
        val refused = InboxApiError.Refused(InboxApiError.Hint.INVALID_STATE)
        dismiss(ClearlistStyle.NATIVE, FakeInboxHost(outcome = InboxDecisionOutcome.Failed(refused)))
        compose.onNodeWithTag(inboxNoteTag(row.id)).assertExists()
        compose.onNodeWithTag(inboxDismissCaptureTag(row.id)).assertExists()
    }
}
