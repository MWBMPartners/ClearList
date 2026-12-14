package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.AddBarPaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The add panel under touch and TalkBack: the Quick Add chips giving way to autocomplete, the usual amount and
 * receipt names while the bar is focused, frequently bought together, More with its search, a paste opening Bulk
 * Add, and deleting an item with its Undo toast. The sheets draw in place, as Robolectric never lets a text field
 * in a dialog window settle.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class AddPanelScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions =
        ListDetailActions(
            addItem = { name, category, amount ->
                calls += "add $name ${category?.raw} ${amount?.let { "${it.quantity} ${it.unit}" }}"
                true
            },
            typed = { old, new -> AddBarPaste.items(old, new) },
            addReceiptVariant = {
                calls += "receipt $it"
                true
            },
            addBoughtTogether = {
                calls += "together ${it.name}"
                true
            },
            dismissBoughtTogether = { calls += "dismiss together" },
            quickAdd = { calls += "chip ${it.name}" },
            addFromBank = { calls += "bank ${it.name}" },
            addBulk = { calls += "bulk $it" },
            onDeleteItem = {
                calls += "delete ${it.name}"
                true
            },
            undoDelete = { calls += "undo" },
        )

    private var state by mutableStateOf(Gallery.state(Gallery.groceries, Gallery.groceryItems))
    private var panel by mutableStateOf(Gallery.panel(Gallery.groceries, Gallery.groceryItems))

    private fun show(style: ClearlistStyle = ClearlistStyle.NATIVE) {
        compose.setContent {
            ClearlistTheme(style = style, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(state, actions, panel = panel)
                }
            }
        }
    }

    private val bar get() = compose.onNodeWithTag("add-item")

    private fun hasEditableText(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    private fun gone(text: String) = assertTrue("$text still shows", compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())

    private fun inMore(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(MORE_LIST_TAG)))

    /** The Quick Add strip scrolled to its More chip, which starts past the right edge. */
    private fun openMore() {
        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("Pumpkin"))).performScrollToNode(hasText("More"))
        compose.onNodeWithText("More").performClick()
    }

    private fun SemanticsNode.actionLabels(): List<String> = config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    @Test
    fun `the chips give way to autocomplete, the usual amount and receipt names while the bar is focused`() {
        show()
        compose.onNodeWithText("Pumpkin").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        assertEquals(listOf("chip Pumpkin"), calls)

        bar.performTextInput("Bana")
        panel = Gallery.typingPanel()
        compose.waitForIdle()
        gone("Pumpkin")
        compose.onNodeWithText("You usually buy 6 — tap to use").assertIsDisplayed()
        compose.onNodeWithText("From receipts:").assertIsDisplayed()

        // An autocomplete name keeps its aisle; the bar clears for the next item.
        compose.onNodeWithText("Bananas").performClick()
        bar.assert(hasEditableText(""))
        bar.performTextInput("Bana")
        compose.onNodeWithText("You usually buy 6 — tap to use").performClick()
        bar.performTextInput("Bana")
        compose.onNodeWithText("Fairtrade Bananas 5pk").performClick()
        bar.assert(hasEditableText(""))
        assertEquals(
            listOf("chip Pumpkin", "add Bananas produce null", "add Bana null 6.0 each", "receipt Fairtrade Bananas 5pk"),
            calls,
        )
    }

    @Test
    fun `frequently bought together offers its items until the next one is typed, and closes with its cross`() {
        panel = Gallery.boughtTogetherPanel()
        show()
        compose.onNodeWithText("Often with Pasta:").assertIsDisplayed()
        compose.onNodeWithText("Basil").performClick()
        compose.onNodeWithContentDescription("Dismiss suggestions").performClick()
        assertEquals(listOf("together Basil", "dismiss together"), calls)

        bar.performTextInput("B")
        compose.waitForIdle()
        gone("Often with Pasta:")
    }

    @Test
    fun `More lists the bank to search, adds each row once, and Done closes it`() {
        show()
        openMore()
        compose.onNodeWithText("All Grocery / Shopping Items").assertIsDisplayed()
        compose.onNode(hasText("Seasonal") and isHeading() and hasAnyAncestor(hasTestTag(MORE_LIST_TAG))).assertIsDisplayed()
        inMore("Pumpkin").assertIsDisplayed()
        inMore("Apples").performClick()
        inMore("Apples").performClick()
        assertEquals(listOf("bank Apples"), calls)

        compose.onNodeWithTag(SEARCH_TAG).performTextInput("toff")
        inMore("Toffee Apples").assertIsDisplayed()
        assertTrue(compose.onAllNodes(hasText("Bananas") and hasAnyAncestor(hasTestTag(MORE_LIST_TAG))).fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        gone("All Grocery / Shopping Items")
    }

    @Test
    fun `a pasted list opens Bulk Add, whose circles read each name, and Add adds the ones still chosen`() {
        show()
        // Typed key by key, a comma list stays in the bar.
        for (character in "Bread, milk, c") bar.performTextInput(character.toString())
        bar.assert(hasEditableText("Bread, milk, c"))
        gone("Bulk Add")

        bar.performTextReplacement("")
        bar.performTextInput("chopped tomatoes, Basil, mozzarella")
        compose.onNodeWithText("Bulk Add").assertIsDisplayed()
        compose.onNodeWithText("DETECTED ITEMS").assertIsDisplayed()
        bar.assert(hasEditableText(""))

        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.onNodeWithContentDescription("mozzarella").assert(selected).performClick()
        compose.onNodeWithContentDescription("mozzarella").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        compose.onNodeWithText("Add 2").performClick()
        compose.waitForIdle()
        assertEquals(listOf("bulk [chopped tomatoes, Basil]"), calls)
        gone("Bulk Add")
    }

    @Test
    fun `Bulk Add with nothing chosen can't add, and Cancel closes it`() {
        show()
        bar.performTextInput("Oats, Tahini, Za'atar")
        for (name in listOf("Oats", "Tahini", "Za'atar")) compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText("Add 0").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        gone("Bulk Add")
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `an item swiped left or deleted from its menu goes, and the toast's Undo brings it back`() {
        show()
        assertEquals(listOf("Collect", "Delete", "Cross Out"), compose.onNodeWithText("Milk").fetchSemanticsNode().actionLabels())
        compose.onNodeWithText("Milk").performTouchInput { swipeLeft(startX = right - 10f, endX = right - 10f - 300.dp.toPx()) }
        compose.waitForIdle()
        assertEquals(listOf("delete Milk"), calls)

        state = Gallery.state(Gallery.groceries, Gallery.groceryItems.drop(1), pendingDelete = Gallery.groceryItems.first())
        compose.waitForIdle()
        gone("Milk")
        compose.onNodeWithText("Deleted “Milk”").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        assertEquals(listOf("delete Milk", "undo"), calls)

        state = Gallery.state(Gallery.groceries, Gallery.groceryItems)
        compose.waitForIdle()
        gone("Deleted “Milk”")
        compose.onNodeWithText("Milk").performTouchInput { longClick() }
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("delete Milk", "undo", "delete Milk"), calls)
    }

    @Test
    fun `Ledger writes the chips as words, and a view-only copy has no chips`() {
        state = Gallery.state(Gallery.loml, Gallery.lomlItems)
        panel = Gallery.panel(Gallery.loml, Gallery.lomlItems)
        show(ClearlistStyle.LEDGER)
        compose.onNodeWithText("Suggested: ").assertIsDisplayed()
        compose.onNodeWithText("Vacuum").performClick()
        compose.onNodeWithText("More…").performScrollTo().performClick()
        compose.onNodeWithText("All To-Do Items").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertEquals(listOf("chip Vacuum"), calls)

        state = Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers)
        compose.waitForIdle()
        gone("Vacuum")
        assertTrue(compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isEmpty())
    }
}
