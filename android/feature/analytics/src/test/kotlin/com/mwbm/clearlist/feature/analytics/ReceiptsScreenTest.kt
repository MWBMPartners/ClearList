package com.mwbm.clearlist.feature.analytics

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.ReceiptSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Receipts screen and a receipt's screen: search, sort, opening, deleting, sharing, and what TalkBack reads. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class ReceiptsScreenTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private val asked = mutableListOf<Any>()

    private fun showList(
        state: ReceiptsState = AnalyticsSamples.receiptsState(),
        onScanReceipt: (() -> Unit)? = null,
        onSplitBill: (() -> Unit)? = null,
        onOpenBills: (() -> Unit)? = null,
    ) {
        val actions =
            ReceiptsActions(
                onBack = { asked += "back" },
                onSearch = { asked += "search:$it" },
                onSort = { asked += it },
                onOpenReceipt = { asked += it },
                onScanReceipt = onScanReceipt,
                onSplitBill = onSplitBill,
                onOpenBills = onOpenBills,
            )
        compose.setContent { ClearlistTheme(style = ClearlistStyle.LEDGER, darkMode = false) { ReceiptsFrame(state, actions) } }
    }

    private fun showDetail(
        state: ReceiptDetailState = ReceiptSamples.detail(),
        onBuyAgain: ((Receipt) -> Unit)? = null,
    ) {
        val actions =
            ReceiptDetailActions(
                onBack = { asked += "back" },
                onShare = { asked += "share:$it" },
                onDelete = { asked += "delete" },
                onBuyAgain = onBuyAgain,
            )
        compose.setContent { ClearlistTheme(style = ClearlistStyle.SOFT, darkMode = true) { ReceiptDetailFrame(state, actions) } }
    }

    @Test
    fun `each receipt reads as one card and opens with one tap`() {
        showList()
        compose.onNodeWithContentDescription("This Month").assertIsDisplayed()
        compose.onNodeWithText("2 shops, £21.08 on average").assertIsDisplayed()
        val card = compose.onNodeWithTag(AnalyticsTags.receipt("UI Test Superstore"))
        // FL2-S7: one line in the order a person says it, not the emoji, a dot and the pieces.
        val config = card.fetchSemanticsNode().config
        assertEquals(emptyList<Any>(), config.getOrNull(SemanticsProperties.Text).orEmpty())
        assertEquals(
            listOf("UI Test Superstore, 27 October 2026, 16 items, £42.17"),
            config[SemanticsProperties.ContentDescription].map { it.removeSuffix(", verified") },
        )
        card.performClick()
        assertEquals(listOf<Any>(AnalyticsSamples.superstore.id), asked)
    }

    /** FL2-S6: a search nothing matches says so, as Home's does; as on iOS, nothing else stays. */
    @Test
    fun `a search with no match says so instead of showing nothing`() {
        showList(AnalyticsSamples.receiptsState().copy(query = "zzzqqq", shown = emptyList(), billCount = 2), onOpenBills = {})
        compose.onNodeWithText("No Results for “zzzqqq”").assertIsDisplayed()
        compose.onNodeWithText("Try a different store or item.").assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.BILLS).assertDoesNotExist()
        compose.onNodeWithContentDescription("This Month").assertDoesNotExist()
    }

    @Test
    fun `split a bill sits in the bar before scan receipt`() {
        showList(onScanReceipt = { asked += "scan" }, onSplitBill = { asked += "split" })
        compose.onNodeWithTag(AnalyticsTags.SPLIT_BILL).assertIsDisplayed()
        compose.onNodeWithContentDescription("Split a Bill").performClick()
        assertEquals(listOf<Any>("split"), asked)
    }

    @Test
    fun `the bills row shows while there are personal bills, first, with their count`() {
        showList(AnalyticsSamples.receiptsState().copy(billCount = 3), onOpenBills = { asked += "bills" })
        val row = compose.onNodeWithTag(AnalyticsTags.BILLS)
        row.assertIsDisplayed()
        row.assertContentDescriptionEquals("Bills, 3")
        row.performClick()
        assertEquals(listOf<Any>("bills"), asked)
    }

    @Test
    fun `the bills row is read once, by its label and not again by its words`() {
        showList(AnalyticsSamples.receiptsState().copy(billCount = 3), onOpenBills = { asked += "bills" })
        val config = compose.onNodeWithTag(AnalyticsTags.BILLS).fetchSemanticsNode().config
        assertEquals("Bills, 3", config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertTrue(
            "TalkBack would read these words after the label (iOS: children .ignore): ${config.getOrNull(SemanticsProperties.Text)}",
            config.getOrNull(SemanticsProperties.Text).isNullOrEmpty(),
        )
    }

    @Test
    fun `without personal bills there is no bills row`() {
        showList(onOpenBills = { asked += "bills" })
        assertEquals(0, compose.onAllNodes(hasTestTag(AnalyticsTags.BILLS)).fetchSemanticsNodes().size)
    }

    @Test
    fun `search, sort and back`() {
        showList()
        compose.onNodeWithTag(AnalyticsTags.RECEIPTS_SEARCH).performTextInput("eggs")
        compose.onNodeWithContentDescription("Sort Receipts").performClick()
        compose.onNodeWithText("Sort").assertIsDisplayed()
        compose.onNode(hasText("Newest First")).assertIsSelected()
        compose.onNodeWithText("Highest Total").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf<Any>("search:eggs", ReceiptSort.TOTAL_HIGHEST, "back"), asked)
        // Picking closes the menu.
        compose.onNodeWithText("Lowest Total").assertDoesNotExist()
    }

    @Test
    fun `without receipts the screen says so, and Scan Receipt shows once scanning exists`() {
        showList(AnalyticsSamples.receiptsState(emptyList()))
        compose.onNodeWithContentDescription("No receipts yet").assertIsDisplayed()
        compose
            .onNodeWithText("ClearList keeps what a receipt says: the shop, the date, each item and its price. It doesn’t keep the photo.")
            .assertIsDisplayed()
        compose.onNodeWithText("Scan Receipt…").assertDoesNotExist()
        compose.onNodeWithContentDescription("Scan Receipt").assertDoesNotExist()
    }

    @Test
    fun `scan receipt shows on the empty screen and in the toolbar with the scanner`() {
        var scans = 0
        showList(AnalyticsSamples.receiptsState(emptyList()), onScanReceipt = { scans++ })
        compose.onNodeWithText("Scan Receipt…").performClick()
        compose.onNodeWithContentDescription("Scan Receipt").performClick()
        assertEquals(2, scans)
    }

    @Test
    fun `a receipt shows its store, lines by aisle, totals and nutrition, and each line reads as one`() {
        showDetail()
        compose.onNodeWithText("Tuesday, 27 October 2026").assertIsDisplayed()
        compose.onNodeWithText("Apple Pay").assertIsDisplayed()
        compose.onNodeWithText("1 High Street, London").assertIsDisplayed()
        compose.onNodeWithContentDescription("Items").assertIsDisplayed()
        compose.onNodeWithText("16 items").assertIsDisplayed()
        compose
            .onNode(
                hasText("Semi Skimmed Milk 4 Pints") and hasText("3 × £1.45") and hasText("£4.35"),
            ).performScrollTo()
            .assertIsDisplayed()
        compose.onNode(hasText("Subtotal") and hasText("£35.14")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Total") and hasText("£42.17")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4,820").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.chart("receipt-macros")).performScrollTo()
        compose.onNodeWithText("Protein 59g").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Seeded for UI tests").performScrollTo().assertIsDisplayed()
        // Buy Again comes with its sheet.
        compose.onNodeWithText("Buy Again…").assertDoesNotExist()
    }

    @Test
    fun `buy again and delete are at the foot of a receipt`() {
        var bought: Receipt? = null
        showDetail(onBuyAgain = { bought = it })
        compose.onNodeWithText("Buy Again…").performScrollTo().performClick()
        assertEquals(AnalyticsSamples.superstore.id, bought?.id)
        compose.onNodeWithText("Delete Receipt").performScrollTo().assertIsDisplayed()
    }

    /** Lines from the Smart Inbox have no pictures or shelves: no lone "Other" heading. */
    @Test
    fun `a receipt with no shelves has no heading, and one with no lines says so`() {
        val plain = AnalyticsSamples.superstore.copy(items = listOf(ReceiptItem(name = "Oat Milk", unitPrice = 1.5)))
        showDetail(ReceiptSamples.detail(plain))
        compose.onNodeWithText("Oat Milk", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Other", substring = true).assertDoesNotExist()
        compose.onNodeWithText("📦").assertDoesNotExist()
    }

    @Test
    fun `the card and the shopper show on the receipt`() {
        showDetail(ReceiptSamples.detail(card = AnalyticsSamples.clubcard, shopper = AnalyticsSamples.sam))
        compose.onNode(hasText("Shopped by") and hasText("Sam")).assertIsDisplayed()
        compose.onNodeWithText("~42 Clubcard Points (~£0.42)").assertIsDisplayed()
    }

    @Test
    fun `delete asks first, and only Delete deletes`() {
        showDetail()
        compose.onNodeWithText("Delete Receipt").performScrollTo().performClick()
        compose.onNodeWithText("Delete Receipt?").assertIsDisplayed()
        compose.onNodeWithText("This will permanently remove this receipt and all its items.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(asked.isEmpty())
        compose.onNodeWithText("Delete Receipt").performScrollTo().performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf<Any>("delete"), asked)
    }

    @Test
    fun `share sends the receipt as text`() {
        showDetail()
        compose.onNodeWithContentDescription("Share").performClick()
        val shared = asked.single() as String
        assertTrue(shared, shared.startsWith("share:🧾 UI Test Superstore\n27 Oct 2026\n"))
        assertTrue(shared, shared.endsWith("Subtotal: £35.14\nTax: £7.03\nTotal: £42.17"))
    }

    @Test
    fun `buy again shows with its sheet and passes the receipt`() {
        var bought: Receipt? = null
        showDetail(onBuyAgain = { bought = it })
        compose.onNodeWithText("Buy Again…").performScrollTo().performClick()
        assertEquals(AnalyticsSamples.superstore.id, bought?.id)
    }

    @Test
    fun `a receipt that has gone closes its screen`() {
        showDetail(ReceiptDetailState(loaded = true, receipt = null, isGone = true))
        compose.waitForIdle()
        assertEquals(listOf<Any>("back"), asked)
    }
}
