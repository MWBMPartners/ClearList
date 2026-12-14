package com.mwbm.clearlist.feature.analytics

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.GrocerySplitFlow
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

private val flat = ClearList(name = "Flat", emoji = "🏠", isSharedRemotely = true, sharedAccountScope = "scope")
private val trip = ClearList(name = "Weekend", emoji = "🏕️", isSharedRemotely = true, sharedAccountScope = "scope")

/**
 * Receipt details' Split This Receipt (holiday plan M9.9; iOS `ReceiptDetailView`, ViewsReceiptDetailView.swift:138-192): the button where a
 * shared list can take the split, one list going straight to the split and several to `Split With`, "already split" opening the bill there,
 * and the receipt read as a split reads it (sorted by name). The server's rules are scripted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ReceiptSplitViewModelTest : AnalyticsTestBase() {
    private val receiptId get() = AnalyticsSamples.superstore.id

    private fun TestScope2.detail(splits: ScriptedSplitting) =
        viewModel { ReceiptDetailViewModel(receiptId, store, nutrition(clock()), settings, splits) }

    @Test
    fun `the split button is there only where a shared list can take the receipt`() =
        runTest {
            database()
            val none = detail(ScriptedSplitting())
            assertTrue(
                none.state.value.splitLists
                    .isEmpty(),
            )
            val splits = ScriptedSplitting(listOf(flat))
            val vm = detail(splits)
            assertEquals(listOf(flat), vm.state.value.splitLists)
            // The receipt is read as a split reads it: its lines sorted by name, then id.
            val names =
                splits.asked
                    .last()
                    .items
                    .map { it.name }
            assertEquals(names.sorted(), names)
            assertEquals(receiptId, splits.asked.last().id)
            // The server's extras answer arriving asks again.
            splits.lists = listOf(flat, trip)
            splits.extras.value = false
            runCurrent()
            assertEquals(listOf(flat, trip), vm.state.value.splitLists)
        }

    @Test
    fun `one list goes straight to the split sheet and several ask Split With`() =
        runTest {
            database()
            val one = ScriptedSplitting(listOf(flat))
            val vm = detail(one)
            vm.startSplit()
            runCurrent()
            assertFalse(vm.state.value.choosingList)
            assertEquals(listOf(flat), one.routed)
            val request = checkNotNull(vm.state.value.splitRequest)
            assertEquals(flat, request.target)
            assertEquals(receiptId, (request.kind as GrocerySplitRequest.Kind.Split).receipt.id)
            vm.requestHandled()
            runCurrent()
            assertNull(vm.state.value.splitRequest)

            val two = ScriptedSplitting(listOf(flat, trip))
            val several = detail(two)
            several.startSplit()
            runCurrent()
            assertTrue("Split With opens first", several.state.value.choosingList)
            assertTrue(two.routed.isEmpty())
            several.cancelChoosing()
            runCurrent()
            assertFalse(several.state.value.choosingList)
            assertNull(several.state.value.splitRequest)
            several.startSplit()
            several.pick(trip)
            runCurrent()
            assertFalse(several.state.value.choosingList)
            assertEquals(listOf(trip), two.routed)
            assertEquals(
                trip,
                several.state.value.splitRequest
                    ?.target,
            )
        }

    @Test
    fun `a receipt already split says so and Open Split opens the bill there`() =
        runTest {
            database()
            val billId = UUID.randomUUID()
            val splits =
                ScriptedSplitting(listOf(flat)) { _, _ ->
                    GrocerySplitFlow.Offer.AlreadySplit(
                        com.mwbm.clearlist.core.featureslogic
                            .BillSnapshot(id = billId, currency = "GBP"),
                    )
                }
            val vm = detail(splits)
            vm.startSplit()
            runCurrent()
            val alert = checkNotNull(vm.state.value.alreadySplit)
            assertEquals(GrocerySplitRequest.Kind.Open(billId), alert.kind)
            assertNull("no sheet before Open Split", vm.state.value.splitRequest)
            vm.openExistingSplit()
            runCurrent()
            assertNull(vm.state.value.alreadySplit)
            assertEquals(
                GrocerySplitRequest.Kind.Open(billId),
                vm.state.value.splitRequest
                    ?.kind,
            )
            // OK just closes the alert.
            vm.requestHandled()
            runCurrent()
            vm.startSplit()
            runCurrent()
            vm.dismissAlreadySplit()
            runCurrent()
            assertNull(vm.state.value.alreadySplit)
            assertNull(vm.state.value.splitRequest)
        }

    @Test
    fun `a receipt with nothing to owe offers no sheet`() =
        runTest {
            database()
            val splits = ScriptedSplitting(listOf(flat)) { _, _ -> GrocerySplitFlow.Offer.None }
            val vm = detail(splits)
            vm.startSplit()
            runCurrent()
            assertNull(vm.state.value.splitRequest)
            assertNull(vm.state.value.alreadySplit)
        }
}

private typealias TestScope2 = kotlinx.coroutines.test.TestScope

/** The same screens: the button between Buy Again and Delete, `Split With`, and "already split". */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class ReceiptSplitScreenTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private val asked = mutableListOf<Any>()

    private fun show(state: ReceiptDetailState) {
        val actions =
            ReceiptDetailActions(
                onBack = { asked += "back" },
                onBuyAgain = { asked += "buy" },
                startSplit = { asked += "split" },
                pickSplitList = { asked += it.name },
                cancelPickingList = { asked += "cancel" },
                openExistingSplit = { asked += "open" },
                dismissAlreadySplit = { asked += "ok" },
                onSplit = { asked += it },
                requestHandled = { asked += "handled" },
            )
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.SOFT, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(62.dp)) { ReceiptDetailFrame(state, actions) }
            }
        }
    }

    @Test
    fun `Split This Receipt shows between Buy Again and Delete when a list can take it, and tapping starts the split`() {
        show(ReceiptSamples.detail().copy(splitLists = listOf(flat)))
        compose.onNodeWithTag(AnalyticsTags.DETAIL_SPLIT).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Split This Receipt…").assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.DETAIL_SPLIT).performClick()
        assertEquals(listOf<Any>("split"), asked)
        val buy =
            compose
                .onNodeWithText("Buy Again…")
                .fetchSemanticsNode()
                .positionInRoot.y
        val split =
            compose
                .onNodeWithTag(AnalyticsTags.DETAIL_SPLIT)
                .fetchSemanticsNode()
                .positionInRoot.y
        val delete =
            compose
                .onNodeWithText("Delete Receipt…")
                .fetchSemanticsNode()
                .positionInRoot.y
        assertTrue("Buy Again, then Split, then Delete: $buy $split $delete", buy < split && split < delete)
    }

    @Test
    fun `without a list that can take it there is no split button`() {
        show(ReceiptSamples.detail())
        assertEquals(0, compose.onAllNodes(hasTestTag(AnalyticsTags.DETAIL_SPLIT)).fetchSemanticsNodes().size)
    }

    @Test
    fun `Split With lists the lists by name, newest first, and choosing one picks it`() {
        show(ReceiptSamples.detail().copy(splitLists = listOf(flat, trip), choosingList = true))
        compose.onNodeWithText("Split With").assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.splitList("Flat")).assertIsDisplayed()
        compose.onNodeWithTag(AnalyticsTags.splitList("Weekend")).assertIsDisplayed()
        val flatY =
            compose
                .onNodeWithTag(AnalyticsTags.splitList("Flat"))
                .fetchSemanticsNode()
                .positionInRoot.y
        val tripY =
            compose
                .onNodeWithTag(AnalyticsTags.splitList("Weekend"))
                .fetchSemanticsNode()
                .positionInRoot.y
        assertTrue(flatY < tripY)
        compose.onNodeWithTag(AnalyticsTags.splitList("Weekend")).performClick()
        compose.waitForIdle()
        assertEquals(listOf<Any>("Weekend"), asked)
    }

    @Test
    fun `already split offers Open Split and OK`() {
        val request = GrocerySplitRequest(flat, GrocerySplitRequest.Kind.Open(UUID.randomUUID()))
        show(ReceiptSamples.detail().copy(alreadySplit = request))
        compose.onNodeWithText("Receipt Already Split").assertIsDisplayed()
        compose.onNodeWithText("This receipt has a split on this list. Open it to see who had what.").assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithTag(AnalyticsTags.OPEN_SPLIT).performClick()
        assertEquals(listOf<Any>("ok", "open"), asked)
    }

    @Test
    fun `a split request is handed to the app once and then taken`() {
        val request = GrocerySplitRequest(flat, GrocerySplitRequest.Kind.Open(UUID.randomUUID()))
        show(ReceiptSamples.detail().copy(splitRequest = request))
        compose.waitForIdle()
        assertEquals(listOf<Any>(request, "handled"), asked)
    }
}
