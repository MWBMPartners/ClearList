package com.mwbm.clearlist.feature.analytics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.ReceiptSort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** The Receipts screen's and a receipt's view models over Room, with iOS's UI-test receipts. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ReceiptsViewModelTest : AnalyticsTestBase() {
    private fun names(state: ReceiptsState) = state.shown.map { it.storeName }

    @Test
    fun `receipts come newest first under this month's total, and search and sort them`() =
        runTest {
            database()
            val vm = viewModel { ReceiptsViewModel(store, settings, clock(), PersonalBillCount { kotlinx.coroutines.flow.flowOf(0) }) }
            val state = vm.state.value
            assertTrue(state.loaded)
            assertFalse(state.isEmpty)
            assertEquals(listOf("UI Test Superstore", "UI Test Empty Receipt", "UI Test Corner Shop 🛒"), names(state))
            assertEquals(2, state.month.count)
            assertEquals(42.17, state.month.total, 1e-9)
            assertEquals(21.085, state.month.average!!, 1e-9)
            // A line the mirror held twice is one line (ReceiptHistoryTests `mirroredAndDeletedLinesAreShownOnce`).
            assertEquals(16, state.shown.first().itemCount)

            vm.search("BANANAS")
            runCurrent()
            assertEquals(listOf("UI Test Superstore"), names(vm.state.value))
            vm.search("corner")
            runCurrent()
            assertEquals(listOf("UI Test Corner Shop 🛒"), names(vm.state.value))
            vm.search("")
            vm.sortBy(ReceiptSort.TOTAL_HIGHEST)
            runCurrent()
            assertEquals(listOf("UI Test Superstore", "UI Test Corner Shop 🛒", "UI Test Empty Receipt"), names(vm.state.value))
            vm.sortBy(ReceiptSort.DATE_OLDEST)
            runCurrent()
            assertEquals(ReceiptSort.DATE_OLDEST, vm.state.value.sort)
            assertEquals("UI Test Corner Shop 🛒", names(vm.state.value).first())
            // The month's summary never follows the search.
            vm.search("corner")
            runCurrent()
            assertEquals(2, vm.state.value.month.count)
        }

    @Test
    fun `the bills row follows the count of personal bills`() =
        runTest {
            database()
            val count = kotlinx.coroutines.flow.MutableStateFlow(0)
            val vm = viewModel { ReceiptsViewModel(store, settings, clock(), PersonalBillCount { count }) }
            assertEquals(0, vm.state.value.billCount)
            count.value = 2
            runCurrent()
            assertEquals(2, vm.state.value.billCount)
        }

    @Test
    fun `without receipts the screen is empty`() =
        runTest {
            database(emptyList())
            val vm = viewModel { ReceiptsViewModel(store, settings, clock(), PersonalBillCount { kotlinx.coroutines.flow.flowOf(0) }) }
            assertTrue(vm.state.value.isEmpty)
            assertNull(vm.state.value.month.average)
        }

    @Test
    fun `a receipt shows with its card, its shopper and its lines' nutrition, in Settings' currency`() =
        runTest {
            database(
                listOf(
                    AnalyticsSamples.superstore.copy(
                        loyaltyCardId = AnalyticsSamples.clubcard.id,
                        householdMemberId = AnalyticsSamples.sam.id,
                    ),
                    AnalyticsSamples.cornerShop,
                ),
            )
            cacheNutrition()
            db.loyaltyCardDao().upsert(AnalyticsSamples.clubcard.toEntity())
            db.householdMemberDao().upsert(AnalyticsSamples.sam.toEntity())
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            val vm =
                viewModel {
                    ReceiptDetailViewModel(
                        AnalyticsSamples.superstore.id,
                        store,
                        nutrition(clock()),
                        settings,
                        ScriptedSplitting(),
                    )
                }
            val state = vm.state.value
            assertTrue(state.loaded)
            assertFalse(state.isGone)
            assertEquals("UI Test Superstore", state.receipt?.storeName)
            assertEquals("Tesco Clubcard", state.card?.cardName)
            assertEquals("Sam", state.shopper?.name)
            assertEquals(listOf("Semi Skimmed Milk 4 Pints", "Wholemeal Bread 800g", "Salted Butter 250g"), state.nutrition.map { it.name })
            assertEquals("EUR", state.currencyCode)

            // A receipt without lines that have figures has no nutrition, and no card or shopper of its own.
            val corner =
                viewModel {
                    ReceiptDetailViewModel(
                        AnalyticsSamples.cornerShop.id,
                        store,
                        nutrition(clock()),
                        settings,
                        ScriptedSplitting(),
                    )
                }
            assertTrue(
                corner.state.value.nutrition
                    .isEmpty(),
            )
            assertNull(corner.state.value.card)
            assertNull(corner.state.value.shopper)
        }

    @Test
    fun `deleting a receipt removes it with its lines, and its screen closes`() =
        runTest {
            database()
            val vm =
                viewModel {
                    ReceiptDetailViewModel(
                        AnalyticsSamples.superstore.id,
                        store,
                        nutrition(clock()),
                        settings,
                        ScriptedSplitting(),
                    )
                }
            val list = viewModel { ReceiptsViewModel(store, settings, clock(), PersonalBillCount { kotlinx.coroutines.flow.flowOf(0) }) }
            assertFalse(vm.state.value.isGone)
            vm.delete()
            runCurrent()
            assertTrue(vm.state.value.isGone)
            assertNull(vm.state.value.receipt)
            assertNull(db.receiptDao().receipt(AnalyticsSamples.superstore.id))
            assertTrue(db.receiptDao().allItems().none { item -> AnalyticsSamples.superstore.items.any { it.id == item.id } })
            assertEquals(listOf("UI Test Empty Receipt", "UI Test Corner Shop 🛒"), names(list.state.value))
        }

    @Test
    fun `a receipt that isn't there closes at once`() =
        runTest {
            database()
            val vm = viewModel { ReceiptDetailViewModel(UUID.randomUUID(), store, nutrition(clock()), settings, ScriptedSplitting()) }
            assertTrue(vm.state.value.loaded)
            assertTrue(vm.state.value.isGone)
        }
}
