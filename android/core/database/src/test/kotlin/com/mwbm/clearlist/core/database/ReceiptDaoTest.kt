package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.AWKWARD_MONEY
import com.mwbm.clearlist.core.database.Fixtures.LARGE_MONEY
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.UNICODE_NAME
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ReceiptEntity
import com.mwbm.clearlist.core.database.entity.ReceiptWithItems
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReceiptDaoTest : DatabaseTest() {
    private val receipts get() = db.receiptDao()

    private fun line(
        n: Int,
        totalPrice: Double = 1.5,
    ) = ReceiptItem(id = id(100 + n), name = "Line $n", unitPrice = totalPrice, totalPrice = totalPrice)

    /** A receipt with every field set; [lines] off when several receipts are saved (line ids are fixed). */
    private fun fullReceipt(
        id: java.util.UUID = id(1),
        date: java.time.Instant = T0,
        lines: Boolean = true,
    ) = Receipt(
        id = id,
        storeName = "Sainsbury's Local — Café 🏪",
        storeAddress = "1 Rue de l'Église\nMontréal",
        receiptDate = date,
        subtotal = LARGE_MONEY,
        tax = AWKWARD_MONEY,
        total = -10_000_000.0,
        currency = "EUR",
        paymentMethod = "Apple Pay",
        isFullyVerified = true,
        notes = UNICODE_NAME,
        loyaltyCardId = id(7),
        householdMemberId = id(8),
        createdAt = T0.plusNanos(3),
        estimatedTotalCalories = 12_345.678,
        nutritionDataAvailable = true,
        items =
            if (!lines) {
                emptyList()
            } else {
                listOf(
                    ReceiptItem(
                        id = id(101),
                        name = "Jalapeño 🌶️ crisps",
                        normalizedName = "jalapeno crisps",
                        emoji = "🍟",
                        category = AisleCategory.SNACKS,
                        quantity = 999,
                        unitPrice = AWKWARD_MONEY,
                        totalPrice = LARGE_MONEY,
                        confidence = 0.42,
                        needsReview = true,
                        isVerified = true,
                    ),
                    ReceiptItem(id = id(102), name = "Coupon", unitPrice = -0.5, totalPrice = -0.5),
                )
            },
    )

    private suspend fun save(receipt: Receipt) = receipts.save(receipt.toEntity(), receipt.itemEntities())

    /** Lines come back in no promised order, as on iOS. */
    private fun Receipt.sortedLines() = copy(items = items.sortedBy { it.id })

    @Test
    fun `a receipt keeps every field and every line`() =
        runTest {
            val receipt = fullReceipt()
            save(receipt)

            assertEquals(receipt.sortedLines(), receipts.receipt(receipt.id)?.toDomain()?.sortedLines())
        }

    @Test
    fun `a receipt keeps its empty fields`() =
        runTest {
            val receipt = Receipt(id = id(1), storeName = "", total = 0.0, receiptDate = T0, createdAt = T0)
            save(receipt)

            assertEquals(receipt, receipts.receipt(receipt.id)?.toDomain())
        }

    @Test
    fun `saving a receipt again leaves exactly the new lines`() =
        runTest {
            save(fullReceipt().copy(items = listOf(line(1), line(2))))

            save(fullReceipt().copy(items = listOf(line(2, totalPrice = 9.99), line(3))))

            val lines =
                receipts
                    .receipt(id(1))
                    ?.items
                    .orEmpty()
                    .sortedBy { it.id }
            assertEquals(listOf(id(102) to 9.99, id(103) to 1.5), lines.map { it.id to it.totalPrice })
        }

    @Test
    fun `deleting a receipt deletes its lines`() =
        runTest {
            save(fullReceipt())

            assertEquals(1, receipts.delete(id(1)))

            assertNull(receipts.receipt(id(1)))
            assertEquals(0, receipts.deleteItem(id(101)))
        }

    @Test
    fun `receipts come newest first and emit when a line changes`() =
        runTest {
            save(fullReceipt(id(1), T0).copy(items = listOf(line(1))))
            save(fullReceipt(id(2), T0.plusSeconds(60), lines = false))

            receipts.observeReceipts().test {
                assertEquals(listOf(id(2), id(1)), awaitItem().map { it.receipt.id })
                receipts.deleteItem(id(101))
                assertEquals(listOf(emptyList<Any>(), emptyList<Any>()), awaitItem().map(ReceiptWithItems::items))
            }
        }

    @Test
    fun `a period's receipts are those dated from its start up to its end`() =
        runTest {
            save(fullReceipt(id(1), T0.minusNanos(1), lines = false))
            save(fullReceipt(id(2), T0, lines = false))
            save(fullReceipt(id(3), T0.plusSeconds(59), lines = false))
            save(fullReceipt(id(4), T0.plusSeconds(60), lines = false))

            assertEquals(listOf(id(3), id(2)), receipts.receiptsBetween(T0, T0.plusSeconds(60)).map { it.receipt.id })
        }

    @Test
    fun `a duplicate household member's receipts move to the survivor`() =
        runTest {
            save(fullReceipt(id(1), lines = false).copy(householdMemberId = id(8)))
            save(fullReceipt(id(2), lines = false).copy(householdMemberId = id(9)))

            assertEquals(1, receipts.reassignHouseholdMember(from = id(8), to = id(9)))

            assertEquals(id(9), receipts.receipt(id(1))?.receipt?.householdMemberId)
        }

    /** iOS Cycle2HomeTests `buyAgainFetchesOnlyTheNewestReceipt`: Home reads one receipt, the newest, however many there are. */
    @Test
    fun `buy again fetches only the newest receipt`() =
        runTest {
            for (day in 0 until 200) {
                receipts.save(
                    ReceiptEntity(
                        id = id(1_000 + day),
                        storeName = "Store $day",
                        receiptDate = T0.minusSeconds(day * 86_400L),
                        total = 10.0,
                    ),
                    emptyList(),
                )
            }
            receipts.observeLatestReceipt().test {
                assertEquals("Store 0", awaitItem()?.receipt?.storeName)
                receipts.save(ReceiptEntity(id = id(999), storeName = "Newer", receiptDate = T0.plusSeconds(60), total = 1.0), emptyList())
                assertEquals("Newer", awaitItem()?.receipt?.storeName)
                cancelAndIgnoreRemainingEvents()
            }
        }
}
