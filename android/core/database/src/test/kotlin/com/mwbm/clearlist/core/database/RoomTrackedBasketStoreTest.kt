package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.featureslogic.BasketGallery
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import com.mwbm.clearlist.core.featureslogic.TrackedBasketItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Basket Tracker's baskets over Room: newest first with their items in the order they were picked, one basket
 * followed until it goes, and a deleted basket's items gone with it.
 */
@RunWith(AndroidJUnit4::class)
class RoomTrackedBasketStoreTest : DatabaseTest() {
    private val store by lazy { RoomTrackedBasketStore(db) }

    @Test
    fun `baskets come newest first, each with its items in the order they were added`() =
        runTest {
            store.save(BasketGallery.party)
            store.save(BasketGallery.weeklyEssentials)
            store.baskets().test {
                val baskets = awaitItem()
                assertEquals(BasketGallery.baskets, baskets)
                assertEquals(
                    listOf("milk", "bread", "eggs", "butter", "chicken", "rice", "pasta", "bananas", "onions", "potatoes"),
                    baskets.first().items.map { it.displayName },
                )
            }
        }

    @Test
    fun `items keep the order they were picked in, whatever their ids`() =
        runTest {
            val items = listOf("zucchini", "apples", "milk").map { TrackedBasketItem(normalizedItemName = it, displayName = it) }
            val basket = TrackedBasket(name = "Order", items = items.sortedByDescending { it.id.toString() })
            store.save(basket)
            store.basket(basket.id).test { assertEquals(basket.items, awaitItem()?.items) }
        }

    @Test
    fun `a basket is followed until it's deleted, and its items go with it`() =
        runTest {
            store.save(BasketGallery.weeklyEssentials)
            store.basket(BasketGallery.weeklyEssentials.id).test {
                assertEquals(BasketGallery.weeklyEssentials, awaitItem())
                store.delete(BasketGallery.weeklyEssentials.id)
                assertNull(awaitItem())
            }
            assertTrue(db.trackedBasketDao().allItems().isEmpty())
            // Deleting it again is nothing.
            store.delete(BasketGallery.weeklyEssentials.id)
            store.baskets().test { assertEquals(emptyList<TrackedBasket>(), awaitItem()) }
        }
}
