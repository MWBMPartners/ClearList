package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.UNICODE_NAME
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import com.mwbm.clearlist.core.featureslogic.TrackedBasketItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackedBasketDaoTest : DatabaseTest() {
    private val baskets get() = db.trackedBasketDao()

    private fun basket(
        n: Int,
        vararg items: TrackedBasketItem,
    ) = TrackedBasket(id = id(n), name = "$UNICODE_NAME $n", emoji = "🧺", createdAt = T0.plusSeconds(n.toLong()), items = items.toList())

    private fun item(n: Int) = TrackedBasketItem(id = id(100 + n), normalizedItemName = "item $n", displayName = "Item ✨ $n", emoji = "🥚")

    private suspend fun save(basket: TrackedBasket) = baskets.save(basket.toEntity(), basket.itemEntities())

    @Test
    fun `a basket keeps every field and its items`() =
        runTest {
            val basket = basket(1, item(1), item(2))
            save(basket)

            val stored = baskets.basket(basket.id)?.toDomain()
            assertEquals(basket.copy(items = emptyList()), stored?.copy(items = emptyList()))
            assertEquals(basket.items.toSet(), stored?.items?.toSet())
        }

    @Test
    fun `saving a basket again leaves exactly the new items, and deleting it deletes them`() =
        runTest {
            save(basket(1, item(1), item(2)))
            save(basket(1, item(2), item(3)))

            assertEquals(
                setOf(id(102), id(103)),
                baskets
                    .basket(id(1))
                    ?.items
                    ?.map { it.id }
                    ?.toSet(),
            )

            assertEquals(1, baskets.delete(id(1)))
            assertNull(baskets.basket(id(1)))
            assertEquals(0, baskets.deleteItem(id(102)))
        }

    @Test
    fun `baskets come newest first and emit when an item goes`() =
        runTest {
            save(basket(1, item(1)))
            save(basket(2))

            baskets.observeBaskets().test {
                assertEquals(listOf(id(2), id(1)), awaitItem().map { it.basket.id })
                baskets.deleteItem(id(101))
                assertEquals(listOf(0, 0), awaitItem().map { it.items.size })
            }
        }
}
