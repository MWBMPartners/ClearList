package com.mwbm.clearlist.feature.receipts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.BuyAgainForm
import com.mwbm.clearlist.core.featureslogic.Receipt
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Buy Again as TalkBack and a tap reach it (iOS `BuyAgainSheet`), over an iPhone-sized screen: the title, the receipt
 * picker's cards and the chosen one, each line as a checkbox with its amount, Add with its count and when it's off,
 * "N items added", the empty states, "No List to Add To", and the sheet closing. Its choices run through
 * [BuyAgainForm] here, as the view model runs them.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class BuyAgainSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val names = BuyAgainSamples.groceryItems.map { it.name }
    private val receipts = listOf(BuyAgainSamples.tesco, BuyAgainSamples.sainsburys, BuyAgainSamples.cornerShop)
    private var state by mutableStateOf(
        BuyAgainState(loaded = true, form = BuyAgainForm.of(receipts, null, names).appeared(), target = BuyAgainSamples.groceries),
    )
    private val calls = mutableListOf<String>()
    private var dismissed = 0

    private val actions =
        BuyAgainActions(
            choose = { receipt: Receipt -> state = state.copy(form = state.form.choosing(receipt.id)) },
            toggle = { item -> state = state.copy(form = state.form.toggling(item)) },
            add = { calls += "add" },
        )

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone { BuyAgainSheet(state, actions, onDismiss = { dismissed++ }) }
            }
        }
        compose.waitForIdle()
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun `the sheet is titled Buy Again, with Cancel`() {
        show()
        compose.onNode(hasText("Buy Again") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Cancel").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun `the picker's cards are buttons, the chosen one selected, and a tap chooses another`() {
        show()
        compose.onNodeWithTag(BuyAgainTags.receipt("Tesco")).assert(hasRole(Role.Button)).assertIsSelected()
        compose.onNodeWithTag(BuyAgainTags.receipt("Sainsbury's")).assertIsNotSelected().assert(hasText("21 Oct 2026"))
        compose.onNodeWithTag(BuyAgainTags.receipt("Sainsbury's")).performClick()
        compose.onNodeWithTag(BuyAgainTags.receipt("Sainsbury's")).assertIsSelected()
        compose.onNodeWithText("Whole Milk").assertIsDisplayed()
        compose.onNodeWithText("Add 3 Items to List").assertIsDisplayed()
    }

    @Test
    fun `each line is a checkbox with its name and amount, ticked as it opens, and a tap unticks it`() {
        show()
        val eggs = compose.onNodeWithTag(BuyAgainTags.item("Free Range Eggs"))
        eggs.assert(hasRole(Role.Checkbox)).assertIsOn()
        eggs.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        eggs.assert(hasText("Free Range Eggs")).assert(hasText("Quantity: 2"))
        // One of each says no amount.
        compose.onNodeWithTag(BuyAgainTags.item("Semi Skimmed Milk")).assert(hasText("Semi Skimmed Milk"))
        compose.onNodeWithText("Quantity: 1").assertDoesNotExist()
        eggs.performClick()
        eggs.assertIsOff()
        compose.onNodeWithText("Add 4 Items to List").assertIsDisplayed()
    }

    @Test
    fun `Add says how many and adds, and with nothing ticked it's off`() {
        show()
        compose
            .onNodeWithTag(BuyAgainTags.ADD)
            .assert(hasText("Add 5 Items to List"))
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf("add"), calls)
        state = state.copy(form = state.form.availableItems.fold(state.form) { form, item -> form.toggling(item) })
        compose.waitForIdle()
        compose.onNodeWithTag(BuyAgainTags.ADD).assert(hasText("Add 0 Items to List")).assertIsNotEnabled()
        state = state.copy(form = state.form.toggling(state.form.availableItems.first()))
        compose.onNodeWithTag(BuyAgainTags.ADD).assert(hasText("Add 1 Item to List")).assertIsEnabled()
    }

    @Test
    fun `after adding it says how many were added, and closes once the view model says so`() {
        show()
        state = state.copy(form = state.form.added(1), isAdded = true)
        compose.waitForIdle()
        compose.onNodeWithText("1 item added").assertIsDisplayed()
        state = state.copy(form = state.form.added(5))
        compose.onNodeWithText("5 items added").assertIsDisplayed()
        assertEquals(0, dismissed)
        state = state.copy(isFinished = true)
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun `opened on one receipt it has no picker`() {
        state = state.copy(form = BuyAgainForm.of(receipts, BuyAgainSamples.tesco.id, names).appeared(), accentAsStored = true)
        show()
        compose.onNodeWithTag(BuyAgainTags.PICKER).assertDoesNotExist()
        compose.onNodeWithText("Semi Skimmed Milk").assertIsDisplayed()
    }

    @Test
    fun `with no receipts it says so, with no lines or Add`() {
        state = state.copy(form = BuyAgainForm.of(emptyList(), null, names).appeared())
        show()
        compose.onNode(hasText("No Receipts Yet") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Scan a receipt to start building your Buy Again suggestions.").assertIsDisplayed()
        compose.onNodeWithTag(BuyAgainTags.ADD).assertDoesNotExist()
        compose.onNodeWithTag(BuyAgainTags.PICKER).assertDoesNotExist()
    }

    @Test
    fun `with every line on the list it says so, with no Add`() {
        state = state.copy(form = BuyAgainForm.of(listOf(BuyAgainSamples.coop), null, names).appeared())
        show()
        compose.onNode(hasText("Nothing New to Add") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Everything on this receipt is already on the list.").assertIsDisplayed()
        compose.onNodeWithTag(BuyAgainTags.ADD).assertDoesNotExist()
        compose.onNodeWithTag(BuyAgainTags.ITEMS).assertDoesNotExist()
    }

    @Test
    fun `from a receipt with no list to add to it says so, and Done closes it`() {
        state = BuyAgainState(loaded = true, accentAsStored = true)
        show()
        compose.onNode(hasText("No List to Add To") and isHeading()).assertIsDisplayed()
        compose
            .onNodeWithText("Create a shopping list first, then use Buy Again to add this receipt's items to it.")
            .assertIsDisplayed()
        compose.onNodeWithText("Done").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun `nothing shows until the receipts and the list have been read`() {
        state = BuyAgainState()
        show()
        compose.onNodeWithText("Buy Again").assertDoesNotExist()
        compose.onNodeWithText("No Receipts Yet").assertDoesNotExist()
    }
}
