package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.ReceiptSaver
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.network.OffNutriments
import com.mwbm.clearlist.core.network.OffProduct
import com.mwbm.clearlist.core.network.OffSearchResult
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Save Receipt on Room: [RoomReceiptStore] keeps a reviewed receipt with exactly its lines, and [ReceiptSaver] then
 * estimates its calories from its purchase lines' nutrition (iOS `NutritionService.fetchNutritionForReceipt`).
 */
@RunWith(AndroidJUnit4::class)
class RoomReceiptStoreTest : DatabaseTest() {
    private val store get() = RoomReceiptStore(db)

    private val receipt =
        Receipt(
            id = id(1),
            storeName = "Tesco",
            receiptDate = T0,
            total = 4.10,
            items =
                listOf(
                    ReceiptItem(
                        id = id(11),
                        name = "Semi Skimmed Milk",
                        normalizedName = "semi skimmed milk",
                        quantity = 2,
                        unitPrice = 1.45,
                    ),
                    ReceiptItem(id = id(12), name = "Sourdough", normalizedName = "sourdough", unitPrice = 1.40),
                    // A multibuy saving: in the total, but not a purchase to look up.
                    ReceiptItem(id = id(13), name = "Milk saving", normalizedName = "milk saving", unitPrice = -0.20, totalPrice = -0.20),
                ),
        )

    /** Open Food Facts as the test scripts it: kcal per 100 g by search term; every term asked is kept. */
    private class Foods(
        private val kcal: Map<String, Double>,
    ) {
        val asked = mutableListOf<String>()
        var hold: CompletableDeferred<Unit>? = null

        suspend fun search(term: String): OffSearchResult {
            asked += term
            hold?.await()
            val energy = kcal[term] ?: return OffSearchResult.Found(emptyList())
            return OffSearchResult.Found(listOf(OffProduct(productName = term, nutriments = OffNutriments(energyKcal100g = energy))))
        }
    }

    private fun saver(
        foods: Foods,
        scope: kotlinx.coroutines.CoroutineScope,
    ) = ReceiptSaver(store, NutritionRepository(foods::search, RoomNutritionCacheStore(db), InMemoryPreferenceStore()) { T0 }, scope)

    @Test
    fun `a saved receipt keeps exactly its lines, and saving it again replaces them`() =
        runTest {
            store.save(receipt)
            assertTrue(store.contains(receipt.id))
            assertEquals(
                receipt.items.toSet(),
                db
                    .receiptDao()
                    .receipt(receipt.id)
                    ?.toDomain()
                    ?.items
                    ?.toSet(),
            )

            store.save(receipt.copy(items = receipt.items.take(1)))
            assertEquals(
                listOf(id(11)),
                db
                    .receiptDao()
                    .receipt(receipt.id)
                    ?.items
                    ?.map { it.id },
            )
            assertFalse(store.contains(id(2)))
        }

    @Test
    fun `calories are estimated from the purchase lines, 200 g a unit, after the receipt is stored`() =
        runTest {
            val foods = Foods(mapOf("semi skimmed milk" to 50.0, "sourdough" to 250.0))
            val estimate = saver(foods, backgroundScope).save(receipt)
            estimate.join()
            val saved = db.receiptDao().receipt(receipt.id)?.toDomain()
            // Milk: 50 kcal × 2 × 2 units; sourdough: 250 × 2 × 1. The saving line isn't looked up.
            assertEquals(700.0, saved?.estimatedTotalCalories)
            assertEquals(true, saved?.nutritionDataAvailable)
            assertEquals(listOf("semi skimmed milk", "sourdough"), foods.asked)
        }

    @Test
    fun `a receipt with no figures gets none, and one deleted meanwhile is left alone`() =
        runTest {
            saver(Foods(emptyMap()), backgroundScope).save(receipt).join()
            val plain = db.receiptDao().receipt(receipt.id)?.toDomain()
            assertNull(plain?.estimatedTotalCalories)
            assertEquals(false, plain?.nutritionDataAvailable)

            val other = receipt.copy(id = id(2), items = receipt.items.map { it.copy(id = java.util.UUID.randomUUID()) })
            val foods = Foods(mapOf("sourdough" to 250.0)).apply { hold = CompletableDeferred() }
            val estimate = saver(foods, backgroundScope).save(other)
            testScheduler.runCurrent()
            db.receiptDao().delete(other.id)
            foods.hold?.complete(Unit)
            estimate.join()
            assertNull(db.receiptDao().receipt(other.id))
            assertFalse(store.setNutrition(other.id, 1.0))
        }
}
