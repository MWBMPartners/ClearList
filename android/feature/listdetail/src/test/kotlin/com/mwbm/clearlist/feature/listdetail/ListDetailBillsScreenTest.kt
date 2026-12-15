package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Bills on the list screen as a tap reaches them (holiday plan M7 §5.2, §8.3; iOS ViewsListDetailView.swift:1203-1218, :1324-1356):
 * More's Scan Bill and Bills (n) (`list-scan-bill`, `list-bills`) and the pick banner (`bill-pick-banner`) with Pick and Dismiss.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ListDetailBillsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val pick = BillPick(UUID.fromString("00000000-0000-4000-8000-000000000099"), "Dishoom")
    private val actions =
        ListDetailActions(
            onScanBill = { calls += "scan" },
            onOpenBills = { calls += "bills" },
            onAddExpense = { calls += "expense" },
            onOpenBalances = { calls += "balances" },
            onPickBill = { calls += "pick $it" },
            dismissBillPick = { calls += "dismiss $it" },
        )

    private fun show(
        bills: ListBills,
        menuOpen: Boolean = false,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) {
                    ListDetailScreen(
                        Gallery.state(Gallery.groceries, Gallery.groceryItems),
                        actions,
                        bills = bills,
                        initialMenuOpen = menuOpen,
                    )
                }
            }
        }
    }

    @Test
    fun `more offers scan bill and bills with their identifiers`() {
        show(ListBills(count = 3, offersScan = true), menuOpen = true)
        compose.onNodeWithTag("list-scan-bill").assertIsDisplayed()
        compose.onNodeWithText("Bills (3)").assertIsDisplayed()
        compose.onNodeWithTag("list-bills").assertIsDisplayed()
        compose.onNodeWithTag("list-scan-bill").performClick()
        assertEquals(listOf("scan"), calls)
    }

    /** M8 §9.2: Add Expense after Scan Bill, Balances after Bills (n) (iOS ViewsListDetailView.swift:1203-1230). */
    @Test
    fun `more offers add expense and balances with their identifiers`() {
        show(ListBills(count = 3, offersScan = true, offersExpense = true), menuOpen = true)
        compose.onNodeWithText("Add Expense…").assertIsDisplayed()
        compose.onNodeWithTag("list-add-expense").assertIsDisplayed()
        compose.onNodeWithText("Balances").assertIsDisplayed()
        compose.onNodeWithTag("list-balances").assertIsDisplayed()
        compose.onNodeWithTag("list-add-expense").performClick()
        assertEquals(listOf("expense"), calls)
    }

    @Test
    fun `balances is worth opening with payments and no bill left`() {
        show(ListBills(count = 0, offersScan = false, hasSettlements = true), menuOpen = true)
        compose.onNodeWithTag("list-balances").assertIsDisplayed()
        compose.onAllNodesWithTagCount("list-bills", 0)
        compose.onAllNodesWithTagCount("list-add-expense", 0)
    }

    @Test
    fun `add expense waits for the server's balances and for somewhere to make one`() {
        show(ListBills(count = 3, offersScan = true, offersExpense = false), menuOpen = true)
        compose.onAllNodesWithTagCount("list-add-expense", 0)
        compose.onNodeWithTag("list-balances").assertIsDisplayed()
    }

    @Test
    fun `bills is left out with none and scan bill with nowhere to make one`() {
        show(ListBills(count = 0, offersScan = false), menuOpen = true)
        compose.onAllNodesWithTagCount("list-scan-bill", 0)
        compose.onAllNodesWithTagCount("list-bills", 0)
    }

    @Test
    fun `the pick banner names the place and offers pick and dismiss`() {
        show(ListBills(pick = pick))
        compose.onNodeWithTag("bill-pick-banner").assertIsDisplayed()
        compose.onNodeWithText("Pick what you had at Dishoom").assertIsDisplayed()
        compose.onNodeWithText("Pick").performClick()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        assertEquals(listOf("pick ${pick.id}", "dismiss ${pick.id}"), calls)
    }

    @Test
    fun `with no merchant the banner says only pick what you had`() {
        show(ListBills(pick = BillPick(pick.id, null)))
        compose.onNodeWithText("Pick what you had").assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(
        tag: String,
        count: Int,
    ) {
        assertEquals(
            count,
            onAllNodes(
                androidx.compose.ui.test
                    .hasTestTag(tag),
            ).fetchSemanticsNodes().size,
        )
    }
}
