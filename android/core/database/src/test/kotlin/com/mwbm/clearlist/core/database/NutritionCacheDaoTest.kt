package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NutritionCacheDaoTest : DatabaseTest() {
    private val cache get() = db.nutritionCacheDao()

    private val full =
        NutritionCache(
            id = id(1),
            normalizedItemName = "crème fraîche",
            barcode = "05000112548167",
            caloriesPer100g = 292.0,
            proteinPer100g = 2.4,
            fatPer100g = 30.1,
            saturatedFatPer100g = 20.7,
            carbsPer100g = 3.1,
            sugarsPer100g = Fixtures.AWKWARD_MONEY,
            fiberPer100g = 0.0,
            saltPer100g = 0.08,
            nutriScore = NutriScore.E,
            novaGroup = 3,
            productName = "Crème Fraîche d'Isigny",
            brandName = "Isigny Ste Mère",
            fetchedAt = T0,
            isEmptyResult = false,
        )

    @Test
    fun `a row keeps every field, and an empty result its empty fields`() =
        runTest {
            val empty = NutritionCache(id = id(2), normalizedItemName = "unobtainium", fetchedAt = T0, isEmptyResult = true)
            cache.upsert(full.toEntity())
            cache.upsert(empty.toEntity())

            assertEquals(full, cache.row("crème fraîche")?.toDomain())
            assertEquals(empty, cache.row("unobtainium")?.toDomain())
            assertEquals(NutriScore.UNKNOWN, cache.row("unobtainium")?.toDomain()?.nutriScore)
        }

    @Test
    fun `replacing a key swaps every row it had for the fresh one`() =
        runTest {
            cache.upsert(full.toEntity())
            cache.upsert(full.copy(id = id(2), fetchedAt = T0.plusSeconds(1)).toEntity())
            cache.upsert(full.copy(id = id(3), normalizedItemName = "milk").toEntity())

            cache.replace("crème fraîche", full.copy(id = id(4), fetchedAt = T0.plusSeconds(2)).toEntity())

            assertEquals(listOf(id(4)), cache.rows(listOf("crème fraîche")).map { it.id })
            assertFalse(cache.contains(id(1)))
            assertTrue(cache.contains(id(3)))
        }

    @Test
    fun `several keys are read at once, and the cache can be emptied`() =
        runTest {
            cache.upsert(full.toEntity())
            cache.upsert(full.copy(id = id(2), normalizedItemName = "milk").toEntity())
            cache.upsert(full.copy(id = id(3), normalizedItemName = "bread").toEntity())

            assertEquals(setOf("milk", "bread"), cache.rows(setOf("milk", "bread", "eggs")).map { it.normalizedItemName }.toSet())

            cache.deleteAll()
            assertNull(cache.row("milk"))
        }
}
