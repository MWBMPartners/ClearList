package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.entity.NutritionCacheEntity
import com.mwbm.clearlist.core.model.NutritionCache
import com.mwbm.clearlist.core.network.OffSearchResult
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomNutritionCacheStoreTest : DatabaseTest() {
    private val store by lazy { RoomNutritionCacheStore(db) }

    private fun row(
        name: String,
        calories: Double,
        ageDays: Long = 0,
    ) = NutritionCache(normalizedItemName = name, caloriesPer100g = calories, fetchedAt = T0.minusSeconds(ageDays * 86_400))

    @Test
    fun `a replaced row is the only one left for its name`() =
        runTest {
            val old = row("oat milk", 40.0, ageDays = 40)
            store.replace("oat milk", old)
            val fresh = row("oat milk", 46.0)
            store.replace("oat milk", fresh)
            assertEquals(fresh, store.row("oat milk"))
            assertFalse(store.contains(old.id))
            assertTrue(store.contains(fresh.id))
            store.deleteAll()
            assertNull(store.row("oat milk"))
        }

    @Test
    fun `more names than SQLite takes in one query are read in batches`() =
        runTest {
            // More than any SQLite build allows in one statement (999 before 3.32, as on API 26–29; 32,766 since).
            val names = (0 until 40_000).map { "item $it" }
            listOf(0, 998, 999, 39_999).forEach { store.replace(names[it], row(names[it], it.toDouble())) }
            val found = store.rows(names.toSet())
            assertEquals(setOf("item 0", "item 998", "item 999", "item 39999"), found.keys)
            assertEquals(39_999.0, found.getValue("item 39999").caloriesPer100g)
        }

    @Test
    fun `the newest row wins when a name has two`() =
        runTest {
            // Two lookups racing can each write a row before either replaces the other's.
            db.nutritionCacheDao().upsert(NutritionCacheEntity(normalizedItemName = "tea", caloriesPer100g = 1.0, fetchedAt = T0))
            db.nutritionCacheDao().upsert(
                NutritionCacheEntity(normalizedItemName = "tea", caloriesPer100g = 2.0, fetchedAt = T0.plusSeconds(1)),
            )
            assertEquals(2.0, store.rows(setOf("tea")).getValue("tea").caloriesPer100g)
            assertEquals(2.0, store.row("tea")?.caloriesPer100g)
        }

    @Test
    fun `the nutrition repository caches through Room`() =
        runTest {
            var searches = 0
            val prefs = InMemoryPreferenceStore()
            val repository =
                NutritionRepository({
                    searches++
                    OffSearchResult.Failed
                }, store, prefs) { T0 }
            store.replace("bread", row("bread", 250.0, ageDays = 1))
            assertNull(repository.nutrition("Bread"))
            // The first lookup purged the cache of an older cache version, so it searched.
            assertEquals(1, searches)
            store.replace("bread", row("bread", 250.0, ageDays = 1))
            assertEquals(250.0, repository.nutrition(" bread ")?.caloriesPer100g)
            assertEquals(1, searches)
        }
}
