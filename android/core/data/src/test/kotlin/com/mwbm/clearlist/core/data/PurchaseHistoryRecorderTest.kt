package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ticking records a purchase and unticking takes it back (iOS `PurchaseHistoryService.record`/`unrecord`, as the
 * list screen calls them), over a store: iOS ShoppingTripTests `checkUncheckCheckRecordsOnePurchase` at the store
 * level, the 12-hour window, and receipt rows never undone.
 */
class PurchaseHistoryRecorderTest {
    private class MemoryStore : PurchaseHistoryStore {
        val rows = mutableListOf<PurchaseRecord>()

        override suspend fun records(itemName: String) = rows.filter { it.itemName == itemName }.sortedByDescending { it.purchasedAt }

        override suspend fun all() = rows.sortedByDescending { it.purchasedAt }

        override suspend fun save(record: PurchaseRecord) {
            rows.removeAll { it.id == record.id }
            rows += record
        }

        override suspend fun delete(record: PurchaseRecord) {
            rows.removeAll { it.id == record.id }
        }

        override fun checkOffCount() = flowOf(rows.count { it.listName != null })

        override suspend fun clear() = rows.clear()
    }

    private var now = Instant.parse("2026-10-28T09:00:00Z")
    private val store = MemoryStore()
    private val recorder = PurchaseHistoryRecorder(store) { now }
    private val weekly = ClearList(name = "Weekly", listType = ListType.GROCERY)
    private val milk = ListItem(name = " Milk ", quantity = 2.0, unit = "L", category = AisleCategory.DAIRY)

    private fun ticked(item: ListItem) = item.withChecked(true, null, now)

    private fun unticked(item: ListItem) = item.withChecked(false, null, now)

    @Test
    fun `a tick records the item as bought from the list, and tick untick tick counts once`() =
        runTest {
            recorder.toggled(weekly, ticked(milk))
            val row = store.rows.single()
            assertEquals("milk", row.itemName)
            assertEquals(2.0, row.quantity)
            assertEquals("L", row.unit)
            assertEquals("Weekly", row.listName)
            assertEquals("dairy", row.category)
            assertEquals(now, row.purchasedAt)

            now += Duration.ofMinutes(1)
            recorder.toggled(weekly, unticked(milk))
            assertTrue(store.rows.isEmpty())
            recorder.toggled(weekly, ticked(milk))
            assertEquals(1, store.rows.size)
        }

    @Test
    fun `unticking takes back only the newest check-off of the last 12 hours, never a receipt row`() =
        runTest {
            val old = PurchaseRecord.create("Milk", 1.0, "L", now - Duration.ofHours(13), listName = "Weekly")
            val receipt = PurchaseRecord.create("Milk", 4.0, "each", now - Duration.ofHours(1))
            store.save(old)
            store.save(receipt)
            recorder.toggled(weekly, unticked(milk))
            assertEquals(setOf(old, receipt), store.rows.toSet())

            recorder.toggled(weekly, ticked(milk))
            now += Duration.ofHours(2)
            recorder.toggled(weekly, ticked(milk))
            now += Duration.ofMinutes(1)
            recorder.toggled(weekly, unticked(milk))
            // The newer of the two check-offs went; the earlier one and the older rows stay.
            assertEquals(4 - 1, store.rows.size)
            assertEquals(
                now - Duration.ofHours(2) - Duration.ofMinutes(1),
                store.rows.filter { it.listName != null }.maxOf { it.purchasedAt },
            )
        }
}
