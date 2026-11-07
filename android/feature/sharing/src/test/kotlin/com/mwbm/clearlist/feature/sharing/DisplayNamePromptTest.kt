package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.NetworkErrorText
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * "What should others call you?" (iOS `DisplayNamePromptSheet`) over the real prompter, engine and auth client: iOS's
 * words, the 60-character cap, Save and Cancel both letting the waiting share go ahead, refusals, and how TalkBack
 * reads it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class DisplayNamePromptTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = PromptHarness()
    private var shared = 0

    /** The host, with a share waiting for it. */
    private fun ask() {
        compose.setContent {
            CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow()) {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { DisplayNamePromptHost(app.prompter) }
            }
        }
        compose.runOnUiThread { app.prompter.request { shared++ } }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    @Test
    fun `it reads as iOS's prompt, and Save stays off while the name is blank`() {
        ask()
        compose
            .onNodeWithText("What should others call you?")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose
            .onNodeWithText(
                "People you share lists with see it under the items you add, like “Added 2 min ago by Sam”. You can change it in Settings.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Your name").assertIsDisplayed()
        button("Cancel").assertIsEnabled()
        button("Save").assertIsNotEnabled()
        compose.onNodeWithTag(NAME_FIELD_TAG).performTextInput("   ")
        button("Save").assertIsNotEnabled()
        assertEquals(0, shared)
    }

    @Test
    fun `Save sends the trimmed name, the sheet slides away and the share goes ahead`() {
        ask()
        val gate = CompletableDeferred<Unit>()
        app.backend.setNameGate = gate
        compose.onNodeWithTag(NAME_FIELD_TAG).performTextInput("  Sam Jones ")
        button("Save").performClick()
        compose.waitForIdle()
        // A spinner in Save's place, and nothing can close the sheet meanwhile.
        compose.onNodeWithText("Save").assertDoesNotExist()
        button("Cancel").assertIsNotEnabled()
        compose.runOnUiThread { gate.complete(Unit) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(listOf("Sam Jones"), app.backend.savedNames)
        compose.onNodeWithText("What should others call you?").assertDoesNotExist()
        assertNull(app.prompter.prompt.value)
        assertEquals(1, shared)
    }

    @Test
    fun `Cancel lets the share go ahead without a name`() {
        ask()
        button("Cancel").performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNodeWithText("What should others call you?").assertDoesNotExist()
        assertTrue(app.backend.savedNames.isEmpty())
        assertEquals(1, shared)
    }

    @Test
    fun `the name stops at the server's sixty characters, and Done on the keyboard saves`() {
        ask()
        compose.onNodeWithTag(NAME_FIELD_TAG).performTextReplacement("x".repeat(DisplayNames.MAX_LENGTH + 10))
        compose.onNodeWithTag(NAME_FIELD_TAG).assertTextEquals("x".repeat(DisplayNames.MAX_LENGTH), includeEditableText = true)
        compose.onNodeWithTag(NAME_FIELD_TAG).performImeAction()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(listOf("x".repeat(DisplayNames.MAX_LENGTH)), app.backend.savedNames)
        assertEquals(1, shared)
    }

    @Test
    fun `a failed save shows why in the sheet, and editing clears it`() {
        ask()
        app.backend.failAt = "setName"
        compose.onNodeWithTag(NAME_FIELD_TAG).performTextInput("Sam")
        button("Save").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(NetworkErrorText.CONNECTION_LOST).assertIsDisplayed()
        compose.onNodeWithText("What should others call you?").assertIsDisplayed()
        assertEquals(0, shared)
        compose.onNodeWithTag(NAME_FIELD_TAG).performTextInput("!")
        compose.onNodeWithText(NetworkErrorText.CONNECTION_LOST).assertDoesNotExist()
    }
}
