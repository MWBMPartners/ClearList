package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS Round2ShoppingTests' finite-value guards (malformed synced prices, quantities and rates), the basket
 * and monthly-summary rounding of TrackedBasketPriceTests and ExportServiceTests, and SyncMergeAndMoneyTests'
 * moneySum cases. Test names follow the iOS cases so the port map finds them.
 */
class MoneyGuardsPortTest {
    private val zone = ZoneId.of("Europe/London")
    private val calendar = AnalyticsCalendar(zone, DayOfWeek.MONDAY)
    private val now = Instant.ofEpochSecond(1_800_000_000)

    private fun line(
        name: String,
        quantity: Int,
        unitPrice: Double,
        totalPrice: Double,
    ) = ReceiptItem.create(
        name,
        normalizedName = name.lowercase(),
        category = AisleCategory.DAIRY,
        quantity = quantity,
        unitPrice = unitPrice,
        totalPrice = totalPrice,
    )

    private fun record(
        quantity: Double,
        unit: String = "pints",
        name: String = "milk",
    ) = PurchaseRecord.create(name, quantity, unit, now, listName = "Weekly")

    @Test
    fun `loyalty rates reject non-finite values`() {
        val card = LoyaltyCard(cardName = "Card", storeName = "Shop", pointsPerPound = Double.NaN, pointValue = Double.POSITIVE_INFINITY)
        assertEquals(0.0, card.estimatedPoints(10.0))
        assertEquals(0.0, card.estimatedValue(10.0))
        val normal = LoyaltyCard(cardName = "Card", storeName = "Shop", pointsPerPound = 2.0, pointValue = 0.5)
        assertEquals(20.0, normal.estimatedPoints(10.0))
        assertEquals(0.1, normal.estimatedValue(10.0))
        assertEquals(0.0, normal.estimatedPoints(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `malformed synced values stay finite everywhere`() {
        val receipt =
            Receipt(
                storeName = "Tesco",
                receiptDate = now,
                total = Double.POSITIVE_INFINITY,
                items =
                    listOf(
                        line("Milk", Int.MAX_VALUE, 1.00, 2.00),
                        line("Bread", 1, Double.POSITIVE_INFINITY, 1.00),
                        line("Eggs", 1, 2.00, Double.POSITIVE_INFINITY),
                    ),
            )
        val receipts = listOf(receipt)
        assertTrue(Analytics.spendOverTime(receipts, AnalyticsPeriod.DAY, calendar).all { it.amount.isFinite() })
        assertTrue(Analytics.storeComparison(receipts).all { it.totalSpend.isFinite() })
        assertTrue(Analytics.categoryBreakdown(receipts).all { it.percentage.isFinite() && it.amount.isFinite() })
        val milk = assertNotNull(Analytics.itemStats(receipts, "milk", calendar))
        assertEquals(ReceiptQuantity.range.last.toDouble(), milk.averageQuantity)
    }

    @Test
    fun `nan quantities never reach a suggestion`() {
        val records = listOf(Double.NaN, Double.NaN, 3.0, Double.NEGATIVE_INFINITY).map { record(it) }
        assertEquals(3.0, PurchaseHistory.averageQuantity(records))
        assertNull(PurchaseHistory.averageQuantity(records.take(2)))
    }

    @Test
    fun `purchase history ignores broken quantities`() {
        val records = listOf(2.0, Double.POSITIVE_INFINITY, 1e300, 2.0, 2.0).map { record(it) }
        val defaults = assertNotNull(PurchaseHistory.resolvedDefaults("Milk", records))
        assertEquals(2.0, defaults.quantity)
        assertEquals("pints", defaults.unit)
        assertNull(PurchaseHistory.usableQuantity(Double.NaN))
        assertNull(PurchaseHistory.usableQuantity(-1.0))
    }

    @Test
    fun `resolved defaults are finite when every quantity is NaN`() {
        val records = List(4) { record(Double.NaN, unit = "box", name = "eggs") }
        val defaults = assertNotNull(PurchaseHistory.resolvedDefaults("Eggs", records))
        // No quantity is learned from NaNs: it stays the default 1.
        assertEquals(1.0, defaults.quantity)
        assertEquals("box", defaults.unit)
    }

    @Test
    fun `nutrition totals stay Int convertible with poisoned rows`() {
        // Rows written before decode-time bounds existed.
        val cache =
            mapOf(
                "milk" to
                    NutritionCache(
                        normalizedItemName = "milk",
                        caloriesPer100g = 1e308,
                        proteinPer100g = Double.POSITIVE_INFINITY,
                        fatPer100g = 3.0,
                        carbsPer100g = Double.NEGATIVE_INFINITY,
                        nutriScore = NutriScore.B,
                    ),
            )
        val receipt = Receipt(storeName = "Tesco", receiptDate = now, total = 2.0, items = listOf(line("Milk", Int.MAX_VALUE, 1.00, 2.00)))
        val report = assertNotNull(Analytics.nutritionReport(listOf(receipt), cache))
        val summary = report.summary
        for (value in listOf(summary.avgCaloriesPerShop, summary.totalProtein, summary.totalCarbs, summary.totalFat)) {
            assertTrue(value.isFinite())
            assertTrue(abs(value.let(Math::rint)) < Long.MAX_VALUE.toDouble(), "$value fits a 64-bit Int")
        }
        assertEquals(3.0 * 2 * ReceiptQuantity.range.last, summary.totalFat)
        assertTrue(report.categoryNutrition.all { it.caloriePercentage.isFinite() })
        assertNull(NutritionCache.plausible(Double.NaN, 100.0))
        assertEquals(50.0, NutritionCache.plausible(50.0, 100.0))
    }

    @Test
    fun `basket cost rounds each price to the penny`() {
        val start = Instant.ofEpochSecond(0)
        // A 3-for-£1 offer's unit price is a third of a pound each: each counts as 33p, so the basket is 99p, not £1.00.
        val third = 1.00 / 3
        val offer =
            BasketCost.series(
                listOf(BasketCost.Observation(start, listOf("a" to third, "b" to third, "c" to third))),
                setOf("a", "b", "c"),
            )
        assertEquals(listOf(0.99), offer.map { it.cost })
        // Half a penny rounds up, on each price: two at 12.5p are 26p.
        val halves = BasketCost.series(listOf(BasketCost.Observation(start, listOf("a" to 0.125, "b" to 0.125))), setOf("a", "b"))
        assertEquals(listOf(0.26), halves.map { it.cost })
    }

    @Test
    fun `a basket of one or none and untracked prices`() {
        val start = Instant.ofEpochSecond(1_790_000_000)
        val day = Duration.ofDays(1)
        // One tracked item: its first price is a point (1 / 2 rounds down, and at least one is needed).
        val one =
            BasketCost.series(
                listOf(
                    BasketCost.Observation(start, listOf("milk" to 1.05)),
                    BasketCost.Observation(start + day, listOf("milk" to 1.15)),
                ),
                setOf("milk"),
            )
        assertEquals(listOf(1.05, 1.15), one.map { it.cost })
        // Nothing tracked, or only untracked prices: no points.
        assertTrue(BasketCost.series(listOf(BasketCost.Observation(start, listOf("milk" to 1.05))), emptySet()).isEmpty())
        assertTrue(
            BasketCost
                .series(
                    listOf(BasketCost.Observation(start, listOf("crisps" to 0.80)), BasketCost.Observation(start + day, emptyList())),
                    setOf("milk"),
                ).isEmpty(),
        )
        // A later price of the same item replaces the earlier one in that point.
        val twice = BasketCost.series(listOf(BasketCost.Observation(start, listOf("milk" to 1.05, "milk" to 0.99))), setOf("milk"))
        assertEquals(listOf(0.99), twice.map { it.cost })
    }

    @Test
    fun `summary rounds each total to the penny first`() {
        fun local(day: Int) = LocalDateTime.of(2026, 3, day, 0, 0).atZone(zone).toInstant()
        // Each total is rounded to the penny before it's added (moneySum, half a penny up): two receipts of 12.5p are
        // 26p, not 25p, and their average is 13p.
        val receipts =
            listOf(
                Receipt(storeName = "Tesco", receiptDate = local(3), total = 0.125),
                Receipt(storeName = "Tesco", receiptDate = local(2), total = 0.125),
            )
        val rows =
            CsvExport
                .summary(receipts, calendar, Locale.UK)
                .split("\n")
                .drop(1)
                .filter { it.isNotEmpty() }
        assertEquals(listOf("Mar 2026,0.26,2,0.13,Tesco,"), rows)
    }

    @Test
    fun `empty sum is zero`() {
        assertEquals(0.0, CurrencyFormat.sum(emptyList()))
    }

    @Test
    fun `rounds to cents`() {
        // Each amount in a sum is rounded to the nearest penny first.
        assertEquals(2.5, CurrencyFormat.sum(listOf(2.499)))
        assertEquals(CurrencyFormat.sum(listOf(3.14)), CurrencyFormat.sum(listOf(3.14159)))
    }

    @Test
    fun `as currency uses the active code`() {
        val uk = Locale.UK
        assertEquals(CurrencyFormat.string(1.5, 2, "GBP", uk), CurrencyFormat.asCurrency(1.5, "GBP", uk))
        assertEquals(CurrencyFormat.string(42.0, 0, "GBP", uk), CurrencyFormat.asCurrencyWhole(42.0, "GBP", uk))
        // Another active code changes the symbol and the digits the same way.
        assertEquals(CurrencyFormat.string(1.5, 2, "EUR", uk), CurrencyFormat.asCurrency(1.5, "EUR", uk))
        assertEquals(CurrencyFormat.string(150.0, 0, "JPY", uk), CurrencyFormat.asCurrency(150.0, "JPY", uk))
    }

    @Test
    fun `negative values format`() {
        // Discounts and refunds can be negative: they must still render.
        val text = CurrencyFormat.string(-3.20, 2, "GBP", Locale.UK)
        assertTrue(text.contains("3"))
        assertTrue(text.contains("£"))
    }
}
