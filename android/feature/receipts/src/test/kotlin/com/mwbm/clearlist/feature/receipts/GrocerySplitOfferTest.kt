package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.GrocerySplitFlow
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewForm
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * The grocery split's offer after Save Receipt (holiday plan M9.9; iOS `continueAfterCheckOff`, ViewsReceiptReviewView.swift, and the
 * alerts of ViewsGrocerySplitSheet.swift): save, then the check-off alert if anything matches, then the offer is decided: none closes, an
 * offer asks "Split This Shop?", a list that already has the split says so. The server's rules are scripted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GrocerySplitOfferTest : ReviewTestBase() {
    private suspend fun TestScope.sharedReview(): Review {
        serverHas(shared)
        return review(targetListId = shared.id) { it.insertList(shared, sharedItems) }
    }

    /** The receipts the review saved. */
    private suspend fun Review.saved(): List<Receipt> = db.receiptDao().newestReceipts(50).map { it.toDomain() }

    private suspend fun Review.reviewed(): Receipt = saved().single()

    private suspend fun TestScope.saveAndSettle(review: Review) {
        review.vm.save()
        runCurrent()
    }

    @Test
    fun `with no offer the review closes at once after saving, as before`() =
        runTest {
            val review = review()
            saveAndSettle(review)
            assertTrue(review.state.isFinished)
            assertNull(review.state.split)
            // The offer was asked once, for the saved receipt on no list at all (nothing to check off: no grocery list here).
            assertEquals(1, splits.asked.size)
            assertNull(splits.asked.single().second)
        }

    @Test
    fun `the offer asks Split This Shop and Split Receipt opens the sheet with the saved receipt in its saved order`() =
        runTest {
            splits.answer = { _, _ -> GrocerySplitFlow.Offer.Ask }
            val review = sharedReview()
            saveAndSettle(review)
            // Sourdough Bread is on the list and the receipt, so check-off asks first; the offer waits for its answer.
            assertEquals(CheckOffPrompt(1, "Flat"), review.state.checkOff)
            assertNull(review.state.split)
            assertTrue(splits.asked.isEmpty())
            review.vm.skipCheckOff()
            runCurrent()
            assertEquals(SplitStage.Offer, review.state.split)
            assertFalse(review.state.isFinished)
            // The target is the list check-off targets, and the receipt is the one saved, lines in the order they were saved.
            val (asked, target) = splits.asked.single()
            assertEquals(shared.id, target?.id)
            val saved = review.reviewed()
            assertEquals(saved.id, asked.id)
            assertEquals(ReviewSamples.tesco.items.map { it.name }, asked.items.map { it.name })
            assertEquals(saved.items.map { it.id }.toSet(), asked.items.map { it.id }.toSet())

            review.vm.beginSplit()

            runCurrent()
            val request = checkNotNull(review.state.splitRequest)
            assertNull(review.state.split)
            assertEquals(shared.id, request.target.id)
            assertEquals(asked, (request.kind as GrocerySplitRequest.Kind.Split).receipt)
            assertFalse("the review stays under the sheet", review.state.isFinished)
            // The sheet closing, however it closes, closes the review: the receipt is saved already.
            review.vm.splitClosed()
            runCurrent()
            assertTrue(review.state.isFinished)
            assertNull(review.state.splitRequest)
            assertNotNull(review.reviewed())
        }

    @Test
    fun `check-off ticks the items before the offer is decided`() =
        runTest {
            var tickedWhenAsked: List<Boolean>? = null
            lateinit var review: Review
            splits.answer = { _, _ ->
                tickedWhenAsked =
                    review.store
                        .items(shared.key)
                        .filter { it.name == "Sourdough Bread" }
                        .map { it.isChecked }
                GrocerySplitFlow.Offer.Ask
            }
            review = sharedReview()
            saveAndSettle(review)
            review.vm.checkOff()
            runCurrent()
            assertEquals("the bread was ticked by the time the offer was decided", listOf(true), tickedWhenAsked)
            assertEquals(SplitStage.Offer, review.state.split)
            assertEquals(1, splits.asked.size)
        }

    @Test
    fun `with no matching items the offer follows the save`() =
        runTest {
            splits.answer = { _, _ -> GrocerySplitFlow.Offer.Ask }
            serverHas(shared)
            val review = review(targetListId = shared.id) { it.insertList(shared, emptyList()) }
            saveAndSettle(review)
            assertNull(review.state.checkOff)
            assertEquals(SplitStage.Offer, review.state.split)
        }

    @Test
    fun `Not Now closes the review with the receipt saved`() =
        runTest {
            splits.answer = { _, _ -> GrocerySplitFlow.Offer.Ask }
            val review = sharedReview()
            saveAndSettle(review)
            review.vm.skipCheckOff()
            runCurrent()
            review.vm.declineSplit()
            runCurrent()
            assertTrue(review.state.isFinished)
            assertNull(review.state.split)
            assertNull(review.state.splitRequest)
            assertNotNull(review.reviewed())
        }

    @Test
    fun `a receipt already split says so, Open Split opens the bill there and OK closes`() =
        runTest {
            val bill = BillSnapshot(id = UUID.randomUUID(), currency = "GBP", receiptId = UUID.randomUUID())
            splits.answer = { _, _ -> GrocerySplitFlow.Offer.AlreadySplit(bill) }
            val review = sharedReview()
            saveAndSettle(review)
            review.vm.skipCheckOff()
            runCurrent()
            assertEquals(SplitStage.AlreadySplit(bill.id), review.state.split)
            review.vm.openSplit()
            runCurrent()
            assertEquals(GrocerySplitRequest.Kind.Open(bill.id), review.state.splitRequest?.kind)
            assertEquals(
                shared.id,
                review.state.splitRequest
                    ?.target
                    ?.id,
            )
            assertFalse(review.state.isFinished)
            review.vm.splitClosed()
            runCurrent()
            assertTrue(review.state.isFinished)

            val ok = sharedReview()
            saveAndSettle(ok)
            ok.vm.skipCheckOff()
            runCurrent()
            ok.vm.declineSplit()
            runCurrent()
            assertTrue(ok.state.isFinished)
            assertNull(ok.state.splitRequest)
        }

    @Test
    fun `the split buttons do nothing out of turn`() =
        runTest {
            val review = review()
            review.vm.beginSplit()
            runCurrent()
            review.vm.openSplit()
            runCurrent()
            review.vm.declineSplit()
            runCurrent()
            assertNull(review.state.splitRequest)
            assertFalse(review.state.isFinished)
        }
}

/** The offer's alerts and the sheet slot as a tap reaches them. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class GrocerySplitOfferScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ReceiptReviewState(ReceiptReviewForm.of(ReviewSamples.tesco, ReviewSamples.now)))
    private val target =
        com.mwbm.clearlist.core.model
            .ClearList(name = "Flat", isSharedRemotely = true)

    private val actions =
        ReceiptReviewActions(
            beginSplit = { calls += "split" },
            openSplit = { calls += "open" },
            declineSplit = { calls += "decline" },
            splitClosed = { calls += "closed" },
        )

    private fun show(host: GrocerySplitHost? = null) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalGrocerySplitHost provides host) { ReceiptReviewScreen(state, actions) }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `Split This Shop has its message, Split Receipt and Not Now`() {
        state = state.copy(split = SplitStage.Offer)
        show()
        compose.onNodeWithText("Split This Shop?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Items go to whoever they're assigned to, or whoever added them. You can check before saving.",
            ).assertIsDisplayed()
        compose.onNodeWithTag("receipt-split").performClick()
        compose.onNodeWithTag("receipt-split-skip").assertIsDisplayed()
        assertEquals(listOf("split"), calls)
    }

    @Test
    fun `Not Now declines`() {
        state = state.copy(split = SplitStage.Offer)
        show()
        compose.onNodeWithTag("receipt-split-skip").performClick()
        assertEquals(listOf("decline"), calls)
    }

    @Test
    fun `already split has Open Split and OK`() {
        state = state.copy(split = SplitStage.AlreadySplit(UUID.randomUUID()))
        show()
        compose.onNodeWithText("Receipt Already Split").assertIsDisplayed()
        compose.onNodeWithText("This receipt has a split on this list. Open it to see who had what.").assertIsDisplayed()
        compose.onNodeWithTag("receipt-open-split").performClick()
        compose.onNodeWithText("OK").performClick()
        assertEquals(listOf("open", "decline"), calls)
    }

    @Test
    fun `the split sheet is the app's, and its closing is told to the review`() {
        state = state.copy(splitRequest = GrocerySplitRequest(target, GrocerySplitRequest.Kind.Open(UUID.randomUUID())))
        val host =
            GrocerySplitHost { request, onClosed ->
                Box {
                    BasicText(
                        "sheet for ${request.target.name}",
                        androidx.compose.ui.Modifier
                            .clickable(onClick = onClosed),
                    )
                }
            }
        show(host)
        compose.onNodeWithText("sheet for Flat").assertIsDisplayed()
        compose.onNodeWithText("sheet for Flat").performClick()
        assertEquals(listOf("closed"), calls)
    }

    @Test
    fun `with no sheet to show the review closes rather than hang`() {
        state = state.copy(splitRequest = GrocerySplitRequest(target, GrocerySplitRequest.Kind.Open(UUID.randomUUID())))
        show(null)
        compose.waitForIdle()
        assertEquals(listOf("closed"), calls)
    }
}
