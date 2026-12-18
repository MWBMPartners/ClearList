package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.model.NutritionCache
import com.mwbm.clearlist.core.network.OffNutriments
import com.mwbm.clearlist.core.network.OffProduct
import com.mwbm.clearlist.core.network.OffSearchResult
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS Cycle1NutritionServiceTests (cache purge, receipt estimate), plus the cache and offline rules. */
class NutritionRepositoryTest {
    private class InMemoryNutritionStore : NutritionCacheStore {
        val rows = mutableListOf<NutritionCache>()

        override suspend fun row(name: String) = rows.firstOrNull { it.normalizedItemName == name }

        override suspend fun rows(names: Set<String>) = rows.filter { it.normalizedItemName in names }.associateBy { it.normalizedItemName }

        override suspend fun replace(
            name: String,
            fresh: NutritionCache,
        ) {
            rows.removeAll { it.normalizedItemName == name }
            rows += fresh
        }

        override suspend fun contains(id: UUID) = rows.any { it.id == id }

        override suspend fun deleteAll() = rows.clear()
    }

    private var now = Instant.parse("2026-10-27T12:00:00Z")
    private val store = InMemoryNutritionStore()
    private val prefs = InMemoryPreferenceStore().apply { putString(NutritionRepository.CACHE_VERSION_KEY, "2") }
    private val searches = mutableListOf<String>()
    private var reply: OffSearchResult = OffSearchResult.Failed

    private val repository =
        NutritionRepository({
            searches += it
            reply
        }, store, prefs) { now }

    private fun found(kcal: Double?) =
        OffSearchResult.Found(listOf(OffProduct(productName = "x", nutriments = OffNutriments(energyKcal100g = kcal))))

    @Test
    fun `stale poisoned cache is purged once`() =
        runBlocking<Unit> {
            val fresh = InMemoryPreferenceStore()
            val repo = NutritionRepository({ OffSearchResult.Failed }, store, fresh) { now }
            store.rows += NutritionCache(normalizedItemName = "banana", caloriesPer100g = 271.0, productName = "White Ciabattin")
            store.rows += NutritionCache(normalizedItemName = "chicken", caloriesPer100g = 271.0, productName = "White Ciabattin")
            repo.purgeStaleCacheIfNeeded()
            assertTrue(store.rows.isEmpty())
            assertEquals("2", fresh.getString(NutritionRepository.CACHE_VERSION_KEY))
            store.rows += NutritionCache(normalizedItemName = "banana", caloriesPer100g = 89.0, productName = "Bananas")
            repo.purgeStaleCacheIfNeeded()
            assertEquals(1, store.rows.size)
        }

    @Test
    fun `receipt nutrition comes from the cache`() =
        runBlocking<Unit> {
            store.rows += NutritionCache(normalizedItemName = "bananas", caloriesPer100g = 90.0, fetchedAt = now)
            store.rows += NutritionCache(normalizedItemName = "milk", isEmptyResult = true, fetchedAt = now)
            // 90 kcal/100 g × 200 g × 2.
            assertEquals(360.0, repository.receiptCalories(listOf("bananas" to 2, "milk" to 1, "" to 3)))
            assertTrue(searches.isEmpty())
            assertNull(repository.receiptCalories(listOf("milk" to 1)))
            // A row without a calorie figure isn't data for the estimate.
            store.rows += NutritionCache(normalizedItemName = "water", proteinPer100g = 0.0, fetchedAt = now)
            assertNull(repository.receiptCalories(listOf("water" to 1)))
        }

    @Test
    fun `a fresh row is used and an empty result isn't searched again`() =
        runBlocking<Unit> {
            store.rows += NutritionCache(normalizedItemName = "milk", isEmptyResult = true, fetchedAt = now.minus(Duration.ofDays(29)))
            assertNull(repository.nutrition(" MILK "))
            assertTrue(searches.isEmpty())
            assertNull(repository.nutrition("   "))
        }

    @Test
    fun `a miss is searched and cached, with or without figures`() =
        runBlocking<Unit> {
            reply = found(89.0)
            assertEquals(89.0, repository.nutrition("Bananas")?.caloriesPer100g)
            assertEquals(listOf("bananas"), searches)
            assertEquals(89.0, repository.nutrition("bananas")?.caloriesPer100g)
            assertEquals(1, searches.size)

            reply = found(null)
            assertNull(repository.nutrition("rocks"))
            assertTrue(store.rows.single { it.normalizedItemName == "rocks" }.isEmptyResult)
        }

    @Test
    fun `Open Food Facts gets the generic product name, not the printed line`() =
        runBlocking<Unit> {
            reply = found(46.0)
            val printed = "TESCO FINEST Semi Skimmed Milk 2L"
            assertEquals(46.0, repository.nutrition(printed)?.caloriesPer100g)
            val sent = searches.single()
            assertEquals(ProductName.canonical(printed.lowercase().trim()), sent)
            assertTrue("tesco" !in sent && "finest" !in sent && "2l" !in sent, sent)
            // The row is still kept under the item's own name, so the next lookup is served from the cache.
            assertTrue(store.rows.any { it.normalizedItemName == printed.lowercase() })
            repository.nutrition(printed)
            assertEquals(1, searches.size)
        }

    @Test
    fun `offline, an expired row is better than none`() =
        runBlocking<Unit> {
            store.rows += NutritionCache(normalizedItemName = "eggs", caloriesPer100g = 143.0, fetchedAt = now.minus(Duration.ofDays(31)))
            reply = OffSearchResult.Failed
            assertEquals(143.0, repository.nutrition("eggs")?.caloriesPer100g)
            assertEquals(listOf("eggs"), searches)
            // A failure isn't cached as "no data": the row is untouched.
            assertEquals(143.0, store.rows.single().caloriesPer100g)
            // Once back online the row is replaced.
            reply = found(150.0)
            assertEquals(150.0, repository.nutrition("eggs")?.caloriesPer100g)
            assertEquals(1, store.rows.size)
            assertEquals(now, store.rows.single().fetchedAt)
        }

    @Test
    fun `an expired empty result offline is still nothing`() =
        runBlocking<Unit> {
            store.rows += NutritionCache(normalizedItemName = "rocks", isEmptyResult = true, fetchedAt = now.minus(Duration.ofDays(31)))
            assertNull(repository.nutrition("rocks"))
            assertEquals(listOf("rocks"), searches)
            assertNull(NutritionRepository({ OffSearchResult.Failed }, InMemoryNutritionStore(), prefs) { now }.nutrition("eggs"))
        }

    @Test
    fun `an expired row deleted during the search isn't returned`() =
        runBlocking<Unit> {
            val stale = NutritionCache(normalizedItemName = "eggs", caloriesPer100g = 143.0, fetchedAt = now.minus(Duration.ofDays(31)))
            store.rows += stale
            val repo =
                NutritionRepository({
                    store.rows.clear()
                    OffSearchResult.Failed
                }, store, prefs) { now }
            assertNull(repo.nutrition("eggs"))
        }

    @Test
    fun `analytics reads cached rows by name`() =
        runBlocking<Unit> {
            store.rows += NutritionCache(normalizedItemName = "apples", caloriesPer100g = 50.0)
            store.rows += NutritionCache(normalizedItemName = "crisps", isEmptyResult = true)
            assertEquals(setOf("apples", "crisps"), repository.cachedEntries(setOf("apples", "crisps", "missing")).keys)
            assertEquals(emptyMap(), repository.cachedEntries(emptySet()))
        }
}
