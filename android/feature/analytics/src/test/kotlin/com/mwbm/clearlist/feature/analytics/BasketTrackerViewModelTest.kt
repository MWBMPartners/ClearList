package com.mwbm.clearlist.feature.analytics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.RoomTrackedBasketStore
import com.mwbm.clearlist.core.featureslogic.BasketGallery
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The Basket Tracker's view models over Room (iOS `BasketTrackerView`, `CreateBasketSheet`, `BasketDetailView`), with
 * tools/ios_gallery_basket.patch's receipts and baskets, at the moment iOS's references were taken.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BasketTrackerViewModelTest : AnalyticsTestBase() {
    private val baskets get() = RoomTrackedBasketStore(db)

    private suspend fun TestScope.gallery(withBaskets: Boolean = true) {
        database(BasketGallery.receipts)
        if (withBaskets) BasketGallery.baskets.forEach { baskets.save(it) }
        runCurrent()
    }

    private fun TestScope.tracker() = viewModel { BasketTrackerViewModel(baskets, store, settings) }

    private fun TestScope.create() = viewModel { CreateBasketViewModel(baskets, store, clock(BasketSamples.now)) }

    private fun TestScope.detail(basket: TrackedBasket = BasketGallery.weeklyEssentials) =
        viewModel { BasketDetailViewModel(basket.id, baskets, store, settings, clock(BasketSamples.now)) }

    @Test
    fun `the tracker lists the baskets newest first, costed at the newest prices, in Settings' currency`() =
        runTest {
            gallery()
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            val vm = tracker()
            runCurrent()
            val state = vm.state.value
            assertTrue(state.loaded)
            assertFalse(state.isEmpty)
            assertEquals(listOf("Weekly Essentials", "Party"), state.cards.map { it.basket.name })
            assertEquals(listOf(17.79, null), state.cards.map { it.latestCost })
            assertEquals("EUR", state.currencyCode)
            assertEquals("Party", state.basket(BasketGallery.party.id)?.name)
        }

    @Test
    fun `without baskets the tracker is empty, and a deleted basket goes with its items`() =
        runTest {
            gallery()
            val vm = tracker()
            runCurrent()
            vm.delete(BasketGallery.weeklyEssentials.id)
            runCurrent()
            assertEquals(
                listOf("Party"),
                vm.state.value.cards
                    .map { it.basket.name },
            )
            assertNull(vm.state.value.basket(BasketGallery.weeklyEssentials.id))
            vm.delete(BasketGallery.party.id)
            runCurrent()
            assertTrue(vm.state.value.isEmpty)
            assertTrue(db.trackedBasketDao().allItems().isEmpty())
            // Receipts aren't touched.
            assertEquals(4, store.receipts().first().size)
        }

    @Test
    fun `a new basket shows on the tracker at once`() =
        runTest {
            gallery(withBaskets = false)
            val list = tracker()
            runCurrent()
            assertTrue(list.state.value.isEmpty)
            val sheet = create()
            runCurrent()
            sheet.useWeeklyEssentials()
            runCurrent()
            assertTrue(sheet.save())
            runCurrent()
            val card =
                list.state.value.cards
                    .single()
            assertEquals("Weekly Essentials", card.basket.name)
            assertEquals(BasketSamples.now, card.basket.createdAt)
            assertEquals(17.79, card.latestCost)
        }

    @Test
    fun `Create Basket searches the receipts' products read as it opened, and stores what the form says`() =
        runTest {
            gallery(withBaskets = false)
            val vm = create()
            runCurrent()
            assertFalse(vm.state.value.form.canSave)
            assertFalse(vm.save())
            vm.setSearchText("mi")
            runCurrent()
            assertEquals(listOf("milk" to "🥛"), vm.state.value.matches)
            vm.pick(
                vm.state.value.matches
                    .single(),
            )
            runCurrent()
            assertEquals("", vm.state.value.form.searchText)
            assertEquals(emptyList<Pair<String, String>>(), vm.state.value.matches)
            vm.setSearchText("bread")
            runCurrent()
            vm.pick(
                vm.state.value.matches
                    .single(),
            )
            vm.setName("Breakfast")
            vm.setEmoji("🥐")
            runCurrent()
            val picked = vm.state.value.form.selectedItems
            assertEquals(listOf("milk", "bread"), picked.map { it.displayName })
            vm.remove(picked.first().id)
            runCurrent()
            assertEquals(
                listOf("bread"),
                vm.state.value.form.selectedItems
                    .map { it.displayName },
            )
            assertTrue(vm.save())
            runCurrent()
            val stored = baskets.baskets().first().single()
            assertEquals("Breakfast", stored.name)
            assertEquals("🥐", stored.emoji)
            assertEquals(listOf("bread"), stored.items.map { it.normalizedItemName })
        }

    @Test
    fun `the search reads the products once, so a receipt saved later isn't offered until the sheet opens again`() =
        runTest {
            gallery(withBaskets = false)
            val vm = create()
            runCurrent()
            val tesco = BasketGallery.receipts.first()
            save(
                tesco.copy(
                    id = UUID.randomUUID(),
                    items = listOf(tesco.items.first().copy(id = UUID.randomUUID(), name = "Mints", normalizedName = "mints")),
                ),
            )
            runCurrent()
            vm.setSearchText("min")
            runCurrent()
            assertEquals(emptyList<Pair<String, String>>(), vm.state.value.matches)
            val again = create()
            runCurrent()
            again.setSearchText("min")
            runCurrent()
            assertEquals(
                listOf("mints"),
                again.state.value.matches
                    .map { it.first },
            )
        }

    @Test
    fun `a basket's detail works out its period's figures, again for another period`() =
        runTest {
            gallery()
            val vm = detail()
            runCurrent()
            val state = vm.state.value
            assertTrue(state.loaded)
            assertEquals("Weekly Essentials", state.basket?.name)
            assertEquals(TimePeriod.THREE_MONTHS, state.period)
            assertEquals(listOf(10.24, 10.79, 11.14, 11.20), state.figures?.points?.map { it.cost })
            assertEquals("milk", state.figures?.biggestIncrease?.name)
            vm.selectPeriod(TimePeriod.ONE_WEEK)
            runCurrent()
            assertEquals(TimePeriod.ONE_WEEK, vm.state.value.period)
            assertFalse(
                vm.state.value.figures!!
                    .hasTrend,
            )
            assertFalse(
                vm.state.value.figures!!
                    .hasHighlights,
            )
        }

    @Test
    fun `the detail follows new receipts, and goes once its basket is deleted`() =
        runTest {
            gallery()
            val vm = detail()
            runCurrent()
            // An hour ago, everything at £1: the like-for-like basket (Aldi's seven products) costs £7.
            val tesco = BasketGallery.receipts.first()
            val pound =
                tesco.copy(
                    id = UUID.randomUUID(),
                    receiptDate = BasketSamples.now.minusSeconds(3_600),
                    items = tesco.items.map { it.copy(id = UUID.randomUUID(), unitPrice = 1.0, totalPrice = it.quantity * 1.0) },
                )
            save(pound)
            runCurrent()
            assertEquals(
                5,
                vm.state.value.figures
                    ?.points
                    ?.size,
            )
            assertEquals(
                7.0,
                vm.state.value.figures
                    ?.points
                    ?.last()
                    ?.cost,
            )
            baskets.delete(BasketGallery.weeklyEssentials.id)
            runCurrent()
            assertTrue(vm.state.value.isGone)
            assertNull(vm.state.value.basket)
            assertNull(vm.state.value.figures)
        }
}
