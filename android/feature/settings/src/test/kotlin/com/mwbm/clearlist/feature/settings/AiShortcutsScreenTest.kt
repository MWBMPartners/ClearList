package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI & Automation ▸ AI Shortcuts Pack as a tap and TalkBack meet it (iOS `AIShortcutsPackView`): the row only while AI &
 * Automation is on, pushing the page; the six cards in iOS's order, each a heading with its tags; How to set up opening
 * and closing its numbered steps (TalkBack hears Expanded or Collapsed); and each card's button doing its card's thing.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class AiShortcutsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val actions = mutableListOf<ShortcutAction>()

    private fun show(state: SettingsState = SettingsSamples.aiOn(ClearlistStyle.NATIVE, dark = false)) =
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(state, subpages = SettingsSubpages(aiShortcuts = { onBack -> AiShortcutsPage(onBack, { actions += it }) }))
        }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    /** The page's list (every card has How to set up). */
    private fun cards() = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("How to set up")))

    @Test
    fun `AI & Automation offers the pack only while it's on`() {
        show(SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false))
        assertEquals(0, compose.onAllNodesWithText("AI Shortcuts Pack").fetchSemanticsNodes().size)
    }

    @Test
    fun `the row pushes the six cards in iOS's order, each with its tags`() {
        show()
        button("AI Shortcuts Pack").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("AI Shortcuts Pack") and isHeading()).assertIsDisplayed()
        val names =
            listOf("AI Meal Planner", "AI Spending Analyst", "AI Nutrition Review", "AI Trip Packer", "Quick Weekly Shop", "Budget Check")
        for (name in names) {
            cards().performScrollToNode(hasText(name))
            compose.onNode(hasText(name) and isHeading()).assertIsDisplayed()
        }
        cards().performScrollToNode(hasText("Get Spending Data"))
        compose.onNodeWithText("Grocery Spending").assertIsDisplayed()
        // iOS's back button takes it back to Settings.
        compose
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Back")) and hasClickAction(),
            ).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `How to set up opens and closes the steps, and the buttons do their cards' things`() {
        show()
        button("AI Shortcuts Pack").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Open ChatGPT, Claude or Gemini").fetchSemanticsNodes().size)
        val howTo = compose.onAllNodes(hasText("How to set up") and hasClickAction())[0]
        howTo.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed")).performClick()
        compose.onNodeWithText("Open ChatGPT, Claude or Gemini").assertIsDisplayed()
        compose
            .onNodeWithText("Prompt: 'Plan 7 dinners for the week. Reply with only the ingredients, as one comma-separated list'")
            .assertIsDisplayed()
        compose
            .onAllNodes(hasText("How to set up") and hasClickAction())[0]
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
            .performClick()
        assertEquals(0, compose.onAllNodesWithText("Open ChatGPT, Claude or Gemini").fetchSemanticsNodes().size)

        compose.onAllNodes(hasText("Open Assistant") and hasClickAction())[0].performClick()
        cards().performScrollToNode(hasText("Share Data for AI"))
        compose.onAllNodes(hasText("Share Data for AI") and hasClickAction())[0].performClick()
        assertEquals(listOf(ShortcutAction.OPEN_ASSISTANT, ShortcutAction.SHARE_DATA), actions)
    }
}
