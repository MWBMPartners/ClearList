package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS PurchaseHistorySuggestionTests and the two purchase-history
 * ShoppingTripTests (Cycle1ShoppingReceiptTests), plus the chip, shake and
 * frequently-bought-together rules from ListDetailView and AnalyticsService.
 */
class PurchaseHistoryTest {
    private val now = Instant.ofEpochSecond(1_800_000_000)
    private val utc = ZoneOffset.UTC
    private val day = Duration.ofDays(1)

    private fun milk(entries: List<Triple<Double, String, Long>>) =
        entries.map { (quantity, unit, time) ->
            PurchaseRecord.create("Milk", quantity, unit, Instant.ofEpochSecond(time), listName = "Weekly")
        }

    @Test
    fun `incompatible units do not create an enormous quantity`() {
        val records = milk(listOf(Triple(1.0, "L", 1), Triple(1.0, "L", 2), Triple(1000.0, "mL", 3)))
        assertEquals(AmountDefault(1.0, "L"), PurchaseHistory.resolvedDefaults("Milk", records))
        assertNull(PurchaseHistory.suggestedQuantity("Milk", records))
    }

    @Test
    fun `averages only the dominant unit once it has three purchases`() {
        val records = milk(listOf(Triple(1.0, "L", 1), Triple(2.0, "L", 2), Triple(3.0, "L", 3), Triple(1000.0, "mL", 4)))
        assertEquals(AmountDefault(2.0, "L"), PurchaseHistory.suggestedQuantity("Milk", records))
    }

    @Test
    fun `tied unit counts prefer most recent use consistently`() {
        val records = milk(listOf(Triple(1.0, "L", 1), Triple(1000.0, "mL", 2)))
        assertEquals("mL", PurchaseHistory.suggestedUnit("Milk", records))
        assertEquals("mL", PurchaseHistory.resolvedDefaults("Milk", records)?.unit)
        // Same count and same time: the unit name decides, so every caller agrees.
        val sameTime = milk(listOf(Triple(1.0, "mL", 5), Triple(1.0, "L", 5)))
        assertEquals("L", PurchaseHistory.suggestedUnit("Milk", sameTime))
    }

    @Test
    fun `quantities snap to halves and bad values never become a default`() {
        val records =
            milk(
                listOf(Triple(1.0, "kg", 1), Triple(1.5, "kg", 2), Triple(1.5, "kg", 3), Triple(Double.NaN, "kg", 4), Triple(1e9, "kg", 5)),
            )
        // Mean of the usable 1, 1.5, 1.5 is 1.33…, which snaps to 1.5.
        assertEquals(AmountDefault(1.5, "kg"), PurchaseHistory.resolvedDefaults("milk ", records))
        val tiny = milk(listOf(Triple(0.1, "kg", 1), Triple(0.1, "kg", 2), Triple(0.1, "kg", 3)))
        assertEquals(0.5, PurchaseHistory.suggestedQuantity("Milk", tiny)?.quantity)
        // Two purchases remember the unit but not yet the quantity.
        val twice = milk(listOf(Triple(2.0, "L", 1), Triple(2.0, "L", 2)))
        assertEquals(AmountDefault(1.0, "L"), PurchaseHistory.resolvedDefaults("Milk", twice))
        // Plain "1 each" is the default anyway: nothing to suggest.
        val plain = milk(listOf(Triple(1.0, "each", 1), Triple(1.0, "each", 2), Triple(1.0, "each", 3)))
        assertNull(PurchaseHistory.resolvedDefaults("Milk", plain))
        assertNull(PurchaseHistory.suggestedUnit("Milk", plain))
        assertNull(PurchaseHistory.resolvedDefaults("   ", plain))
    }

    @Test
    fun `new items take the remembered amount only when smart suggestions are on`() {
        val records = milk(listOf(Triple(2.0, "L", 1), Triple(2.0, "L", 2), Triple(2.0, "L", 3)))
        assertEquals(AmountDefault(2.0, "L"), PurchaseHistory.defaultAmount("Milk", smartSuggestions = true, records = records))
        assertEquals(AmountDefault(1.0, "each"), PurchaseHistory.defaultAmount("Milk", smartSuggestions = false, records = records))
        assertEquals(AmountDefault(1.0, "each"), PurchaseHistory.defaultAmount("Bread", smartSuggestions = true, records = records))
    }

    @Test
    fun `check uncheck check records one purchase`() {
        val item = ListItem(name = "Milk", quantity = 2.0, unit = "L", emoji = "🥛", category = AisleCategory.DAIRY)
        val records = mutableListOf(PurchaseHistory.record(item, "Weekly", now))
        PurchaseHistory.recordToUndo(item, records, now.plusSeconds(60))?.let { records.remove(it) }
        records += PurchaseHistory.record(item, "Weekly", now.plusSeconds(120))
        assertEquals(1, records.size)
        val row = records.single()
        assertEquals(listOf("milk", "Weekly", "L", "dairy", "🥛"), listOf(row.itemName, row.listName, row.unit, row.category, row.emoji))
        assertEquals(2.0, row.quantity)
        // An unusable quantity is recorded as 1.
        assertEquals(1.0, PurchaseHistory.record(item.copy(quantity = Double.NaN), "Weekly", now).quantity)
        // Past the 12-hour window an uncheck leaves the purchase.
        assertNull(PurchaseHistory.recordToUndo(item, records, now.plusSeconds(120) + Duration.ofHours(13)))
    }

    @Test
    fun `receipt-derived history feeds no suggestions and is never undone`() {
        // Older iOS builds wrote one row per receipt line: no list name, unit "each".
        val receiptRows = (0L until 6).map { PurchaseRecord.create("Milk", 4.0, "each", now - day.multipliedBy(it)) }
        val checkOff = PurchaseRecord.create("Milk", 2.0, "L", now.minusSeconds(3_600), listName = "Weekly")
        val records = receiptRows + checkOff
        val defaults = PurchaseHistory.resolvedDefaults("Milk", records)
        assertEquals(AmountDefault(1.0, "L"), defaults)
        assertTrue(PurchaseHistory.suggestedItems(emptySet(), records, now, utc).isEmpty())
        assertTrue(PurchaseHistory.frequentItems(records).isEmpty())
        // Unchecking removes the list check-off, not a newer receipt row.
        assertEquals(checkOff, PurchaseHistory.recordToUndo(ListItem(name = "Milk"), records, now))
        assertNull(PurchaseHistory.recordToUndo(ListItem(name = "Milk"), receiptRows, now))
    }

    private fun bought(
        name: String,
        times: Int,
        daysAgo: Long = 1,
    ) = (0 until times).map { PurchaseRecord.create(name, 1.0, "each", now - day.multipliedBy(daysAgo), listName = "Weekly") }

    @Test
    fun `frequent chips need five check-offs and rank by count`() {
        assertTrue(PurchaseHistory.frequentItems(bought("Milk", 4)).isEmpty())
        val records = bought("Milk", 3) + bought("Eggs", 1) + bought("Bread", 3) + bought("Apples", 2)
        assertEquals(listOf("bread", "milk", "apples", "eggs"), PurchaseHistory.frequentItems(records))
        assertEquals(listOf("bread", "milk"), PurchaseHistory.frequentItems(records, limit = 2))
    }

    @Test
    fun `you usually buy needs two recent purchases not on the list`() {
        val records =
            bought("Milk", 3) + bought("Eggs", 2) + bought("Bread", 1) + bought("Cheese", 4, daysAgo = 57) +
                bought("Butter", 2, daysAgo = 55) + bought("Jam", 2) + bought("Tea", 2) + bought("Rice", 2)
        val suggested = PurchaseHistory.suggestedItems(setOf(" EGGS "), records, now, utc)
        // Eggs are on the list, bread was bought once, cheese is outside the 8 weeks; five at most.
        assertEquals(listOf("milk", "butter", "jam", "rice", "tea"), suggested)
        assertEquals("Milk", PurchaseHistory.displayName("milk"))
    }

    @Test
    fun `commonly forgotten items carry their catalog emoji`() {
        val forgotten = PurchaseHistory.commonlyForgotten
        assertEquals(10, forgotten.size)
        assertEquals(Triple("Eggs", "🥚", AisleCategory.DAIRY), forgotten.first { it.first == "Eggs" })
    }

    // Frequently bought together

    private fun receipt(
        daysAgo: Long,
        vararg names: String,
    ) = Receipt(
        storeName = "Tesco",
        receiptDate = now - day.multipliedBy(daysAgo),
        total = 1.0,
        items = names.map { ReceiptItem.create(it, unitPrice = if (it.startsWith("Saving")) -0.5 else 1.0) },
    )

    @Test
    fun `bought together counts receipts with the target and keeps strong pairs`() {
        val receipts =
            listOf(
                receipt(1, "Pasta", "Pasta Sauce", "Parmesan"),
                receipt(2, "Pasta", "Pasta Sauce", "Saving Pasta Sauce"),
                receipt(3, "Pasta", "Parmesan", "Pasta Sauce"),
                receipt(4, "Bread", "Parmesan", "Pasta Sauce"),
                // Older than a year: ignored.
                receipt(400, "Pasta", "Garlic Bread", "Garlic Bread"),
            )
        val suggestions = BoughtTogether.suggestions("pasta", receipts, now, utc)
        assertEquals(listOf("pasta sauce", "parmesan"), suggestions.map { it.normalizedName })
        assertEquals(listOf(3, 2), suggestions.map { it.count })
        assertEquals(listOf(1.0, 2.0 / 3), suggestions.map { it.rate })
        assertEquals("Pasta Sauce", suggestions.first().name)
        assertTrue(BoughtTogether.suggestions("caviar", receipts, now, utc).isEmpty())
        // Already on the list: not offered again.
        assertEquals(
            listOf("parmesan"),
            BoughtTogether.afterAdding("Pasta", listOf("pasta sauce"), receipts, now, utc).map { it.normalizedName },
        )
    }
}
