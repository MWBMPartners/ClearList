package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.RecentMedianPrices
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.TrackedBasketEntity
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.ZoneId

/** The Analytics tab's reads on Room ([RoomAnalyticsStore]) and the price alert's medians over them. */
@RunWith(AndroidJUnit4::class)
class RoomAnalyticsStoreTest : DatabaseTest() {
    private val store get() = RoomAnalyticsStore(db)

    private suspend fun save(receipt: Receipt) = db.receiptDao().save(receipt.toEntity(), receipt.itemEntities())

    private fun line(
        n: Int,
        name: String,
        price: Double,
    ) = ReceiptItem(id = id(500 + n), name = name, normalizedName = name.lowercase(), unitPrice = price, totalPrice = price)

    @Test
    fun `receipts come newest first with their lines, and one receipt goes once deleted`() =
        runTest {
            save(Receipt(id = id(1), storeName = "Aldi", receiptDate = T0, total = 1.0, items = listOf(line(1, "Milk", 1.0))))
            save(Receipt(id = id(2), storeName = "Tesco", receiptDate = T0.plusSeconds(60), total = 2.0))

            assertEquals(listOf(id(2), id(1)), store.receipts().first().map { it.id })
            store.receipt(id(1)).test {
                assertEquals(listOf("Milk"), awaitItem()?.items?.map { it.name })
                store.deleteReceipt(id(1))
                assertNull(awaitItem())
            }
            // Its lines went with it, and deleting it again does nothing.
            assertTrue(db.receiptDao().allItems().isEmpty())
            store.deleteReceipt(id(1))
            assertEquals(listOf(id(2)), store.receiptsBetween(T0, T0.plusSeconds(61)).map { it.id })
        }

    @Test
    fun `cards and the household come oldest first, baskets as a count, check-offs newest first`() =
        runTest {
            val newer = LoyaltyCard(id = id(10), cardName = "Nectar", storeName = "Sainsbury's", createdAt = T0.plusSeconds(10))
            val older = LoyaltyCard(id = id(11), cardName = "Clubcard", storeName = "Tesco", createdAt = T0)
            db.loyaltyCardDao().upsert(newer.toEntity())
            db.loyaltyCardDao().upsert(older.toEntity())
            db.householdMemberDao().upsert(HouseholdMember(id = id(20), name = "Sam", createdAt = T0.plusSeconds(5)).toEntity())
            db.householdMemberDao().upsert(HouseholdMember(id = id(21), name = "You", isCurrentUser = true, createdAt = T0).toEntity())
            db.purchaseHistoryDao().upsert(
                PurchaseRecord(id = id(30), itemName = "milk", quantity = 1.0, unit = "each", purchasedAt = T0).toEntity(),
            )
            db.purchaseHistoryDao().upsert(
                PurchaseRecord(id = id(31), itemName = "bread", quantity = 1.0, unit = "each", purchasedAt = T0.plusSeconds(9)).toEntity(),
            )

            store.loyaltyCards().test { assertEquals(listOf("Clubcard", "Nectar"), awaitItem().map { it.cardName }) }
            store.householdMembers().test { assertEquals(listOf("You", "Sam"), awaitItem().map { it.name }) }
            store.purchaseHistory().test { assertEquals(listOf("bread", "milk"), awaitItem().map { it.itemName }) }
            store.trackedBasketCount().test {
                assertEquals(0, awaitItem())
                db.trackedBasketDao().upsertBasket(TrackedBasketEntity(id = id(40), name = "Weekly Essentials"))
                assertEquals(1, awaitItem())
                db.trackedBasketDao().delete(id(40))
                assertEquals(0, awaitItem())
            }
        }

    /** Port of Cycle2AnalyticsTests `onlySavesOfAnalyticsModelsRefreshTheScreen`: list edits don't recompute analytics. */
    @Test
    fun `only saves of analytics models refresh the screen`() =
        runTest {
            store.receipts().test {
                assertEquals(emptyList<Receipt>(), awaitItem())
                db.clearListDao().upsert(ClearList(id = id(50), name = "Weekly").toEntity())
                save(Receipt(id = id(51), storeName = "Tesco", receiptDate = T0, total = 1.0, items = listOf(line(51, "Milk", 1.0))))
                // The list's save made no emission: the next one is the receipt's.
                assertEquals(listOf(id(51)), awaitItem().map { it.id })
            }
        }

    /** Port of Round2ShoppingTests `mediansForEveryNameComeFromOnePass`. */
    @Test
    fun `medians for every name come from one pass`() =
        runTest {
            val calendar = AnalyticsCalendar(ZoneId.of("Europe/London"), DayOfWeek.MONDAY)
            val now = T0

            fun day(n: Long) = now.minusSeconds(n * 86_400)
            save(
                Receipt(
                    id = id(61),
                    storeName = "A",
                    receiptDate = day(1),
                    total = 3.0,
                    items = listOf(line(61, "Milk", 1.00), line(62, "Bread", 2.00)),
                ),
            )
            save(
                Receipt(
                    id = id(63),
                    storeName = "B",
                    receiptDate = day(2),
                    total = 0.2,
                    items = listOf(line(63, "Milk", 1.20), line(64, "Bread", -1.0)),
                ),
            )
            save(Receipt(id = id(65), storeName = "C", receiptDate = day(3), total = 1.4, items = listOf(line(65, "Milk", 1.40))))
            // Older than six months: ignored.
            save(Receipt(id = id(66), storeName = "D", receiptDate = day(400), total = 9.0, items = listOf(line(66, "Bread", 9.00))))

            val medians = RecentMedianPrices(store, calendar)
            assertEquals(mapOf("milk" to 1.20), medians.medians(setOf("milk", "bread", "eggs"), now))
            assertEquals(1.20, medians.median("milk", now)!!, 0.0)
            assertTrue(medians.medians(emptySet(), now).isEmpty())
        }
}
