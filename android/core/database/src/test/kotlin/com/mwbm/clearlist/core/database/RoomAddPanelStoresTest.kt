package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The add panel's stores on Room: learning "Your Items", and the receipt lines and receipts it suggests from. */
@RunWith(AndroidJUnit4::class)
class RoomAddPanelStoresTest : DatabaseTest() {
    private val customItems by lazy { RoomUserCustomItemStore(db) }
    private val receipts by lazy { RoomReceiptSuggestionStore(db) }

    @Test
    fun `learning counts repeats per list type, skips bank items, and comes most used first`() =
        runTest {
            customItems.observeForListType(ListType.GROCERY).test {
                assertTrue(awaitItem().isEmpty())
                customItems.learn(" Oat Biscuits ", "🍪", AisleCategory.SNACKS, ListType.GROCERY, T0)
                assertEquals(listOf("Oat Biscuits" to 1), awaitItem().map { it.name to it.useCount })
                customItems.learn("oat biscuits", "", AisleCategory.OTHER, ListType.GROCERY, T0.plusSeconds(60))
                val bumped = awaitItem().single()
                assertEquals("Oat Biscuits" to 2, bumped.name to bumped.useCount)
                assertEquals("🍪", bumped.emoji)
                assertEquals(T0.plusSeconds(60), bumped.lastUsedAt)
                customItems.learn("Kombucha", "", AisleCategory.BEVERAGES, ListType.GROCERY, T0)
                assertEquals(listOf("Oat Biscuits", "Kombucha"), awaitItem().map { it.name })
            }
            // The bank has Milk; another list type keeps its own items.
            customItems.learn("Milk", "", AisleCategory.DAIRY, ListType.GROCERY, T0)
            customItems.learn("Oat Biscuits", "", AisleCategory.SNACKS, ListType.PACKING, T0)
            assertEquals(listOf("Oat Biscuits" to 1), customItems.forListType(ListType.PACKING).map { it.name to it.useCount })
            assertEquals(
                listOf("Oat Biscuits" to 2, "Kombucha" to 1),
                customItems.forListType(ListType.GROCERY).map { it.name to it.useCount },
            )
        }

    @Test
    fun `receipt lines are found by a fragment of their product key, at most as many as asked`() =
        runTest {
            val receipt =
                Receipt(
                    id = id(1),
                    storeName = "Tesco",
                    receiptDate = T0,
                    total = 9.0,
                    items =
                        listOf(
                            ReceiptItem(id = id(2), name = "Lamb Mince 500g", unitPrice = 4.0),
                            ReceiptItem(id = id(3), name = "300g Lamb Leg Steaks", unitPrice = 5.0),
                            ReceiptItem(id = id(4), name = "Milk", unitPrice = 1.0),
                            // `instr` takes the fragment as it is: no LIKE wildcards.
                            ReceiptItem(id = id(5), name = "Lamb", normalizedName = "lamb_%", unitPrice = 1.0),
                        ),
                )
            db.receiptDao().save(receipt.toEntity(), receipt.itemEntities())
            assertEquals(
                setOf("Lamb Mince 500g", "300g Lamb Leg Steaks", "Lamb"),
                receipts.linesContaining("lamb", 60).map { it.name }.toSet(),
            )
            assertEquals(1, receipts.linesContaining("lamb", 1).size)
            assertEquals(listOf("Lamb"), receipts.linesContaining("_%", 60).map { it.name })
            assertTrue(receipts.linesContaining("LAMB", 60).isEmpty())
            assertEquals(listOf(id(1)), receipts.receiptsBetween(T0, T0.plusSeconds(1)).map { it.id })
            assertTrue(receipts.receiptsBetween(T0.plusSeconds(1), T0.plusSeconds(2)).isEmpty())
        }
}
