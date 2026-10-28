package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.LearnedStoreLayoutEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AisleMemory
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ShoppingPath
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AisleMemoryDaoTest : DatabaseTest() {
    private val memory get() = db.aisleMemoryDao()

    private fun path(minutes: Long) =
        ShoppingPath(
            storeName = "tesco extra",
            categorySequence = listOf("produce", "bakery", "dairy"),
            itemCount = 12,
            recordedAt =
                T0.plusSeconds(
                    minutes * 60,
                ),
        )

    @Test
    fun `a trip keeps its aisle sequence and a learned route its order`() =
        runTest {
            val layout =
                LearnedStoreLayout(
                    "tesco extra",
                    listOf("dairy", "produce", "frozen"),
                    confidence = 0.8333333333333334,
                    tripCount = 7,
                    lastUpdatedAt = T0,
                )
            memory.upsertPath(path(0).toEntity(id(1)))
            memory.upsertPath(ShoppingPath("aldi", emptyList(), 0, T0).toEntity(id(2)))
            memory.upsertLayout(layout.toEntity(id(3)))

            assertEquals(listOf(path(0)), memory.paths("tesco extra").map { it.toDomain() })
            assertEquals(emptyList<String>(), memory.paths("aldi").single().categorySequence)
            assertEquals(layout, memory.layout("tesco extra")?.toDomain())
        }

    @Test
    fun `a store keeps only its newest trips`() =
        runTest {
            (0 until AisleMemory.TRIPS_KEPT + 3).forEach { memory.upsertPath(path(it.toLong()).toEntity(id(100 + it))) }
            memory.upsertPath(path(0).copy(storeName = "aldi").toEntity(id(1)))

            assertEquals(3, memory.prunePaths("tesco extra", keep = AisleMemory.TRIPS_KEPT))

            val kept = memory.paths("tesco extra")
            assertEquals(AisleMemory.TRIPS_KEPT, kept.size)
            assertEquals(path(AisleMemory.TRIPS_KEPT + 2L).recordedAt, kept.first().recordedAt)
            assertEquals(path(3).recordedAt, kept.last().recordedAt)
            assertEquals(1, memory.paths("aldi").size)
        }

    @Test
    fun `learned routes come most recently updated first, and a store's route can be forgotten`() =
        runTest {
            memory.upsertLayout(LearnedStoreLayoutEntity(id(1), "aldi", listOf("produce"), 0.7, 3, T0))
            memory.upsertLayout(LearnedStoreLayoutEntity(id(2), "lidl", listOf("dairy"), 0.9, 4, T0.plusSeconds(1)))
            memory.upsertPath(path(0).copy(storeName = "aldi").toEntity(id(3)))

            memory.observeLayouts().test {
                assertEquals(listOf("lidl", "aldi"), awaitItem().map { it.storeName })
                memory.deleteLayout("aldi")
                assertEquals(listOf("lidl"), awaitItem().map { it.storeName })
            }
            memory.deletePaths("aldi")
            assertNull(memory.layout("aldi"))
            assertEquals(emptyList<Any>(), memory.paths("aldi"))
        }
}
