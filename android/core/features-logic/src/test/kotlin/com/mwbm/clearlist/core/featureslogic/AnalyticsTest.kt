package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NovaGroup
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS Cycle1AnalyticsServiceTests, Cycle2AnalyticsAggregationTests and
 * Cycle2AnalyticsRefreshTests, the analytics half of ProductNamingReceiptTests,
 * plus the sections those suites don't reach (categories, stores, household,
 * loyalty over time, trends, medians, lookup, suggested budget). The calendar is
 * London's, so British Summer Time is exercised.
 */
class AnalyticsTest {
    private val calendar = AnalyticsCalendar(ZoneId.of("Europe/London"), DayOfWeek.MONDAY)

    private fun date(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 0,
    ): Instant = LocalDateTime.of(year, month, day, hour, 0).atZone(calendar.zone).toInstant()

    private data class Line(
        val name: String,
        val quantity: Int,
        val unitPrice: Double,
    )

    private fun line(
        name: String,
        quantity: Int,
        unitPrice: Double,
    ) = Line(name, quantity, unitPrice)

    /** iOS Cycle1's helper: product keys from [ProductName.canonical]. */
    private fun receipt(
        on: Instant,
        vararg lines: Line,
        store: String = "Tesco",
        card: UUID? = null,
        member: UUID? = null,
        key: (String) -> String = ProductName::canonical,
    ) = Receipt(
        storeName = store,
        receiptDate = on,
        total = lines.sumOf { it.quantity * it.unitPrice },
        loyaltyCardId = card,
        householdMemberId = member,
        items =
            lines.map {
                ReceiptItem.create(
                    it.name,
                    normalizedName = key(it.name),
                    category = if (it.name == "Chicken") AisleCategory.MEAT_SEAFOOD else AisleCategory.PRODUCE,
                    quantity = it.quantity,
                    unitPrice = it.unitPrice,
                )
            },
    )

    /** iOS Cycle2's helper: product keys simply lowercased. */
    private fun lowerReceipt(
        on: Instant,
        vararg lines: Line,
        store: String = "Tesco",
        card: UUID? = null,
    ) = receipt(on, *lines, store = store, card = card) { it.lowercase() }

    private fun newestFirst(vararg receipts: Receipt) = receipts.sortedByDescending { it.receiptDate }

    @Test
    fun `receipt on the first belongs only to its own month`() {
        val all = newestFirst(receipt(date(2026, 3, 1), line("Milk", 1, 10.0)), receipt(date(2026, 2, 14), line("Bread", 1, 5.0)))
        assertEquals(5.0, Analytics.totalSpend(Analytics.receipts(all, date(2026, 2, 1), date(2026, 3, 1))))
        assertEquals(10.0, Analytics.totalSpend(Analytics.receipts(all, date(2026, 3, 1), date(2026, 4, 1))))
    }

    @Test
    fun `in-memory range is half open`() {
        val all =
            newestFirst(
                receipt(date(2026, 3, 1), line("Milk", 1, 1.0)),
                receipt(date(2026, 3, 31, hour = 23), line("Milk", 1, 2.0)),
                receipt(date(2026, 4, 1), line("Milk", 1, 4.0)),
                receipt(date(2026, 2, 28, hour = 23), line("Milk", 1, 8.0)),
            )
        assertEquals(listOf(2.0, 1.0), Analytics.receipts(all, date(2026, 3, 1), date(2026, 4, 1)).map { it.total })
    }

    @Test
    fun `item stats sum line totals and rank stores by unit price`() {
        // Tesco: 3 × £1.00 (line £3.00). Aldi: 1 × £1.20 (line £1.20).
        val all =
            newestFirst(
                receipt(date(2026, 1, 5), line("Semi Skimmed Milk 2pt", 3, 1.00), store = "Tesco"),
                receipt(date(2026, 1, 12), line("Semi Skimmed Milk", 1, 1.20), store = "Aldi"),
            )
        val stats = assertNotNull(Analytics.itemStats(all, ProductName.canonical("semi skimmed milk 2pt"), calendar))
        assertTrue(abs(stats.totalSpend - 4.20) < 0.0001)
        assertEquals(2, stats.purchaseCount)
        assertEquals("Tesco", stats.cheapestStore)
        assertEquals(1.10, stats.averagePrice, 1e-9)
        assertEquals(1.0, stats.minPrice)
        assertEquals(1.2, stats.maxPrice)
        assertEquals(2.0, stats.averageQuantity)
        assertEquals(7.0, stats.averageDaysBetween)
        assertNull(Analytics.itemStats(all, "oat milk", calendar))
        // The cheapest store is by average unit price, not by money spent there.
        val twice =
            newestFirst(
                receipt(date(2026, 1, 1), line("Milk", 1, 1.0), store = "Tesco"),
                receipt(date(2026, 1, 2), line("Milk", 1, 1.0), store = "Tesco"),
                receipt(date(2026, 1, 3), line("Milk", 1, 1.5), store = "Aldi"),
            )
        assertEquals("Tesco", Analytics.itemStats(twice, "milk", calendar)?.cheapestStore)
    }

    @Test
    fun `the same mango in every store has one set of stats`() {
        val all =
            newestFirst(
                receipt(date(2026, 1, 1), line("TESCO PERFECTLY RIPE MANGO", 1, 1.25), store = "Tesco"),
                receipt(date(2026, 1, 2), line("Sainsbury's Mango Each", 1, 1.10), store = "Sainsbury's"),
                receipt(date(2026, 1, 3), line("ASDA Mango", 1, 0.99), store = "Asda"),
                receipt(date(2026, 1, 4), line("Mango Chutney 340G", 1, 1.80), store = "Asda"),
            )
        val stats = assertNotNull(Analytics.itemStats(all, ProductName.canonical("Mango"), calendar))
        assertEquals(3, stats.purchaseCount)
        assertEquals("Asda", stats.cheapestStore)
    }

    @Test
    fun `all-time price changes split at the receipts midpoint`() {
        val all =
            newestFirst(
                receipt(date(2025, 1, 10), line("Butter", 1, 2.00), line("Eggs", 1, 3.00)),
                receipt(date(2025, 6, 10), line("Butter", 1, 2.50), line("Eggs", 1, 3.05)),
            )
        val changes = Analytics.priceChanges(all)
        assertEquals(listOf("butter"), changes.map { it.name })
        assertTrue(abs(changes.first().changePercent - 25) < 0.0001)
        assertEquals(2.0, changes.first().oldPrice)
        assertEquals(2.5, changes.first().newPrice)
    }

    @Test
    fun `a receipt exactly at the midpoint counts as newer`() {
        val all =
            newestFirst(
                receipt(date(2026, 1, 1), line("Butter", 1, 2.0)),
                receipt(date(2026, 1, 11), line("Butter", 1, 3.0)),
                receipt(date(2026, 1, 21), line("Butter", 1, 3.0)),
            )
        assertEquals(50.0, Analytics.priceChanges(all).single().changePercent, 1e-9)
    }

    @Test
    fun `price changes need two distinct dates`() {
        val all = newestFirst(receipt(date(2025, 3, 3), line("Butter", 1, 2.00)), receipt(date(2025, 3, 3), line("Butter", 1, 3.00)))
        assertTrue(Analytics.priceChanges(all).isEmpty())
        assertTrue(Analytics.priceChanges(emptyList()).isEmpty())
    }

    @Test
    fun `top items count receipt occurrences not quantities`() {
        val all =
            newestFirst(
                receipt(date(2026, 1, 3), line("Bananas", 6, 0.20), line("Milk", 1, 1.10)),
                receipt(date(2026, 1, 10), line("Milk", 1, 1.10)),
            )
        val top = Analytics.topItems(all)
        assertEquals(listOf("milk", "bananas"), top.map { it.name })
        assertEquals(listOf(2, 1), top.map { it.count })
        assertTrue(abs(top.last().totalSpend - 1.20) < 0.0001)
    }

    private fun checkOff(
        name: String,
        on: Instant,
        list: String? = "Weekly",
        emoji: String? = null,
    ) = PurchaseRecord.create(name, 1.0, "each", on, listName = list, emoji = emoji)

    @Test
    fun `shopping frequency ignores receipt-derived history`() {
        val history =
            listOf(2, 9).map { checkOff("Milk", date(2026, 1, it), list = "Weekly Shop") } +
                listOf(2, 9, 16).map { checkOff("Milk", date(2026, 1, it), list = null) }
        val receipts = listOf(receipt(date(2026, 1, 2), line("Milk", 2, 1.10), store = "Tesco"))
        val frequency = Analytics.checkOffFrequency(receipts, history, Instant.EPOCH, date(2027, 1, 1), calendar = calendar)
        val milk = frequency.single()
        assertEquals(2, milk.checkOffCount)
        assertEquals(7.0, milk.averageDaysBetween)
        assertEquals(1.10, milk.averagePrice)
        assertEquals(2.0, milk.averageQuantity)
        assertEquals("Tesco", milk.cheapestStore)
        assertEquals(date(2026, 1, 9), milk.lastCheckedOff)
        assertEquals(2, Analytics.checkOffItemDetail("milk", receipts, history, calendar)?.checkOffCount)
        assertNull(Analytics.checkOffItemDetail("bread", receipts, history, calendar))
    }

    @Test
    fun `check-off frequency ranks before cross-referencing`() {
        val history =
            listOf("milk" to 3, "eggs" to 2, "bread" to 1).flatMap { (name, count) ->
                (0 until count).map { checkOff(name, date(2026, 1, 1 + it * 7), emoji = if (name == "milk" && it == 2) "🥛" else null) }
            }
        val receipts =
            newestFirst(
                lowerReceipt(date(2026, 1, 8), line("Milk", 1, 0.90), line("Eggs", 1, 2.0), store = "Aldi"),
                lowerReceipt(date(2026, 1, 15), line("Milk", 1, 1.20), store = "Tesco"),
            )
        val top = Analytics.checkOffFrequency(receipts, history, Instant.EPOCH, date(2027, 1, 1), limit = 2, calendar = calendar)
        assertEquals(listOf("milk", "eggs"), top.map { it.name })
        assertEquals(3, top[0].checkOffCount)
        assertTrue(abs((top[0].averagePrice ?: 0.0) - 1.05) < 0.0001)
        assertEquals("Aldi", top[0].cheapestStore)
        assertEquals(2.0, top[1].averagePrice)
        assertEquals("🥛", top[0].emoji)
        assertEquals("📦", top[1].emoji)
    }

    @Test
    fun `a receipt the day before or after a check-off still prices it`() {
        val history = listOf(checkOff("milk", date(2026, 3, 29, hour = 0)))
        // 28 March 23:30 and 30 March are a calendar day either side, across the clocks going forward.
        val receipts =
            newestFirst(
                lowerReceipt(date(2026, 3, 30, hour = 12), line("Milk", 1, 1.0)),
                lowerReceipt(date(2026, 3, 28, hour = 23), line("Milk", 1, 2.0)),
                lowerReceipt(date(2026, 3, 31, hour = 1), line("Milk", 1, 9.0)),
            )
        assertEquals(1.5, Analytics.checkOffItemDetail("milk", receipts, history, calendar)?.averagePrice)
    }

    @Test
    fun `loyalty value is already in pounds`() {
        val card = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco", pointsPerPound = 1.0, pointValue = 1.0)
        assertEquals(100.0, card.estimatedPoints(100.0))
        assertEquals(1.0, card.estimatedValue(100.0))
        assertEquals(0.0, card.copy(pointsPerPound = Double.NaN).estimatedPoints(100.0))
        assertEquals(0.0, card.copy(pointsPerPound = 20_000.0).estimatedPoints(100.0))
        assertEquals(0.0, card.estimatedPoints(Double.POSITIVE_INFINITY))
        assertEquals(0.0, card.copy(pointValue = -1.0).estimatedValue(100.0))
        assertEquals(5, LoyaltyCard.ukTemplates.size)
    }

    @Test
    fun `overview slices one list into month, last month to date and year`() {
        val card = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco", pointsPerPound = 2.0)
        val all =
            newestFirst(
                lowerReceipt(date(2026, 3, 2), line("Milk", 1, 10.0), card = card.id), // this month
                lowerReceipt(date(2026, 3, 20), line("Milk", 1, 99.0)), // after "now"
                lowerReceipt(date(2026, 2, 3), line("Milk", 1, 4.0)), // last month, to date
                lowerReceipt(date(2026, 2, 20), line("Milk", 1, 7.0)), // last month, later
                lowerReceipt(date(2026, 1, 15), line("Milk", 1, 30.0)), // this year
                lowerReceipt(date(2025, 12, 31), line("Milk", 1, 50.0)), // last year
            )
        val overview = Analytics.overview(all, listOf(card), date(2026, 3, 10, hour = 12), calendar)
        assertEquals(10.0, overview.monthTotal)
        assertEquals(1, overview.monthTrips)
        assertEquals(4.0, overview.lastMonthToDateTotal)
        assertEquals(51.0, overview.yearTotal)
        assertEquals(3, overview.monthsThisYear)
        assertEquals(30.0, overview.topMonth?.amount)
        assertEquals(20.0, overview.monthlyLoyaltyPoints)
    }

    @Test
    fun `last month to date stops at the month's end on the 31st`() {
        // 31 March: "the same point last month" is 28 February, never past the start of March.
        val all =
            newestFirst(
                lowerReceipt(date(2026, 2, 28, hour = 10), line("Milk", 1, 3.0)),
                lowerReceipt(date(2026, 2, 27), line("Milk", 1, 4.0)),
            )
        assertEquals(4.0, Analytics.overview(all, emptyList(), date(2026, 3, 31, hour = 9), calendar).lastMonthToDateTotal)
    }

    @Test
    fun `spending groups by local month and week`() {
        val all =
            newestFirst(
                lowerReceipt(date(2026, 3, 31, hour = 23), line("Milk", 1, 2.0)),
                lowerReceipt(date(2026, 3, 30), line("Milk", 1, 1.0)),
                lowerReceipt(date(2026, 4, 1), line("Milk", 1, 4.0)),
                Receipt(storeName = "Bad", receiptDate = date(2026, 4, 2), total = Double.NaN),
            )
        val months = Analytics.spendOverTime(all, AnalyticsPeriod.MONTH, calendar)
        assertEquals(listOf(date(2026, 3, 1), date(2026, 4, 1)), months.map { it.date })
        assertEquals(listOf(3.0, 4.0), months.map { it.amount })
        assertEquals(listOf(2, 2), months.map { it.tripCount })
        // Monday 30 March to Sunday 5 April is one week.
        val weeks = Analytics.spendOverTime(all, AnalyticsPeriod.WEEK, calendar)
        assertEquals(listOf(date(2026, 3, 30)), weeks.map { it.date })
        assertEquals(7.0, weeks.single().amount)
        assertEquals(
            listOf(
                date(2026, 3, 30),
                date(2026, 3, 31),
                date(2026, 4, 1),
                date(2026, 4, 2),
            ),
            Analytics.spendOverTime(all, AnalyticsPeriod.DAY, calendar).map {
                it.date
            },
        )
        assertEquals(listOf(date(2026, 1, 1)), Analytics.spendOverTime(all, AnalyticsPeriod.YEAR, calendar).map { it.date })
    }

    @Test
    fun `categories and stores rank by spend with purchase lines only`() {
        val all =
            newestFirst(
                lowerReceipt(date(2026, 1, 1), line("Chicken", 1, 6.0), line("Apples", 2, 1.0), line("Saving", 1, -1.0), store = "Aldi"),
                lowerReceipt(date(2026, 1, 2), line("Apples", 1, 1.0), store = "Tesco"),
                lowerReceipt(date(2026, 1, 3), line("Pears", 1, 1.0), store = "Tesco"),
            )
        val categories = Analytics.categoryBreakdown(all)
        assertEquals(listOf(AisleCategory.MEAT_SEAFOOD, AisleCategory.PRODUCE), categories.map { it.category })
        assertEquals(listOf(6.0, 4.0), categories.map { it.amount })
        assertEquals(listOf(60.0, 40.0), categories.map { it.percentage })
        assertTrue(Analytics.categoryBreakdown(emptyList()).isEmpty())

        val stores = Analytics.storeComparison(all)
        assertEquals(listOf("Aldi", "Tesco"), stores.map { it.store })
        assertEquals(listOf(7.0, 2.0), stores.map { it.totalSpend })
        assertEquals(listOf(1, 2), stores.map { it.tripCount })
        assertEquals(1.0, stores[1].averageSpend)
    }

    @Test
    fun `loyalty points summarise per card and over time`() {
        val clubcard = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco", pointsPerPound = 1.0, pointValue = 1.0)
        val nectar = LoyaltyCard(cardName = "Nectar", storeName = "Sainsbury's", pointsPerPound = 2.0, pointValue = 0.5)
        val unused = LoyaltyCard(cardName = "More", storeName = "Morrisons")
        val all =
            newestFirst(
                lowerReceipt(date(2026, 1, 5), line("Milk", 1, 10.0), card = clubcard.id),
                lowerReceipt(date(2026, 2, 5), line("Milk", 1, 20.0), card = clubcard.id),
                lowerReceipt(date(2026, 2, 6), line("Milk", 1, 50.0), card = nectar.id),
                lowerReceipt(date(2026, 2, 7), line("Milk", 1, 5.0), card = UUID.randomUUID()),
                // A malformed total earns nothing, so the card isn't listed.
                Receipt(storeName = "Morrisons", receiptDate = date(2026, 2, 8), total = Double.NaN, loyaltyCardId = unused.id),
            )
        val summary = Analytics.loyaltyPointsSummary(all, listOf(nectar, unused, clubcard))
        assertEquals(listOf("Nectar", "Clubcard"), summary.map { it.cardName })
        assertEquals(listOf(100.0, 30.0), summary.map { it.totalPoints })
        assertEquals(listOf(0.5, 0.3), summary.map { it.totalValue })
        val overTime = Analytics.loyaltyPointsOverTime(all, AnalyticsPeriod.MONTH, listOf(clubcard, nectar), calendar)
        assertEquals(listOf(10.0, 120.0), overTime.map { it.amount })
    }

    @Test
    fun `household spend credits each member and their favourite store`() {
        val mum = HouseholdMember(name = "Mum", emoji = "👩", colorHex = "#FF6B6B")
        val lily = HouseholdMember(name = "Lily")
        val all =
            newestFirst(
                lowerReceipt(date(2026, 1, 1), line("Milk", 1, 10.0), store = "Tesco").copy(householdMemberId = mum.id),
                lowerReceipt(date(2026, 1, 2), line("Milk", 1, 10.0), store = "Aldi").copy(householdMemberId = mum.id),
                lowerReceipt(date(2026, 1, 3), line("Milk", 1, 5.0), store = "Aldi").copy(householdMemberId = mum.id),
                lowerReceipt(date(2026, 1, 4), line("Milk", 1, 3.0), store = "Lidl").copy(householdMemberId = lily.id),
                lowerReceipt(date(2026, 1, 5), line("Milk", 1, 99.0)).copy(householdMemberId = UUID.randomUUID()),
                lowerReceipt(date(2026, 1, 6), line("Milk", 1, 99.0)),
            )
        val spend = Analytics.householdBreakdown(all, listOf(mum, lily))
        assertEquals(listOf("Mum", "Lily"), spend.map { it.memberName })
        assertEquals(listOf(25.0, 3.0), spend.map { it.totalSpend })
        assertEquals(listOf(3, 1), spend.map { it.tripCount })
        assertEquals(listOf("Aldi", "Lidl"), spend.map { it.favouriteStore })
        assertEquals("👩", spend[0].emoji)
    }

    @Test
    fun `nutrition report matches the per-figure rules`() {
        val cache =
            listOf(
                NutritionCache(
                    normalizedItemName = "apples",
                    caloriesPer100g = 50.0,
                    proteinPer100g = 1.0,
                    fatPer100g = 0.0,
                    carbsPer100g = 12.0,
                    nutriScore = NutriScore.A,
                    novaGroup = 1,
                ),
                NutritionCache(
                    normalizedItemName = "chicken",
                    caloriesPer100g = 200.0,
                    proteinPer100g = 25.0,
                    fatPer100g = 10.0,
                    carbsPer100g = 0.0,
                    nutriScore = NutriScore.D,
                ),
                NutritionCache(normalizedItemName = "crisps", isEmptyResult = true),
                NutritionCache(normalizedItemName = "unrelated", caloriesPer100g = 999.0, nutriScore = NutriScore.E),
            ).associateBy { it.normalizedItemName }
        val all =
            newestFirst(
                lowerReceipt(date(2026, 1, 1), line("Apples", 2, 1.0), line("Chicken", 1, 4.0), line("Crisps", 1, 1.0)),
                lowerReceipt(date(2026, 1, 8), line("Apples", 1, 1.0)),
            )
        assertEquals(setOf("apples", "chicken", "crisps"), Analytics.nutritionKeys(all))
        val report = assertNotNull(Analytics.nutritionReport(all, cache))
        // Apples 3 units × 200 g × 50 kcal/100g = 300; chicken 1 × 200 g × 200 = 400.
        assertEquals(350.0, report.summary.avgCaloriesPerShop)
        assertEquals(3.0 * 2 + 50, report.summary.totalProtein)
        assertEquals(mapOf(NutriScore.A to 2, NutriScore.D to 1), report.summary.nutriScoreDistribution)
        assertEquals(mapOf(NovaGroup.GROUP1 to 2), report.summary.novaDistribution)
        assertEquals(listOf(AisleCategory.MEAT_SEAFOOD, AisleCategory.PRODUCE), report.categoryNutrition.map { it.category })
        assertTrue(abs(report.categoryNutrition.first().caloriePercentage - 400.0 / 7) < 0.0001)
        assertEquals(listOf("apples"), report.best.map { it.name })
        assertEquals(3, report.best.first().purchaseCount)
        assertEquals(listOf("chicken"), report.watch.map { it.name })
        assertNull(Analytics.nutritionReport(emptyList(), cache))

        val trend = Analytics.nutriScoreTrend(all, AnalyticsPeriod.WEEK, cache, calendar)
        // Week of 29 Dec: apples (5) and chicken (2); week of 5 Jan: apples (5).
        assertEquals(listOf(3.5, 5.0), trend.map { it.averageScore })
    }

    @Test
    fun `implausible nutrition figures count as nothing`() {
        val bad =
            NutritionCache(
                normalizedItemName = "x",
                caloriesPer100g = 5_000.0,
                proteinPer100g = -1.0,
                fatPer100g = Double.NaN,
                carbsPer100g = 100.0,
            )
        assertEquals(
            listOf(0.0, 0.0, 0.0, 100.0),
            listOf(bad.plausibleCalories, bad.plausibleProtein, bad.plausibleFat, bad.plausibleCarbs),
        )
        val fetched = Instant.parse("2026-01-01T00:00:00Z")
        assertTrue(bad.copy(fetchedAt = fetched).isExpired(fetched.plusSeconds(30L * 86_400 + 1)))
        assertTrue(!bad.copy(fetchedAt = fetched).isExpired(fetched.plusSeconds(30L * 86_400)))
    }

    @Test
    fun `medians need two prices`() {
        val all =
            newestFirst(
                lowerReceipt(date(2026, 1, 1), line("Milk", 1, 1.0), line("Eggs", 1, 2.0)),
                lowerReceipt(date(2026, 1, 2), line("Milk", 1, 3.0)),
                lowerReceipt(date(2026, 1, 3), line("Milk", 1, 1.5), line("Bread", 1, 1.0)),
                lowerReceipt(date(2026, 1, 4), line("Bread", 1, 2.0)),
            )
        assertEquals(mapOf("milk" to 1.5, "bread" to 1.5), Analytics.medianUnitPrices(all, setOf("milk", "eggs", "bread")))
        assertEquals(date(2025, 9, 15, hour = 12), Analytics.medianWindowStart(date(2026, 3, 15, hour = 12), calendar))
    }

    @Test
    fun `typed queries find the name they mean`() {
        val names = mapOf("milk" to 2, "oat milk" to 9, "milkshake" to 1, "buttermilk" to 20, "milk chocolate" to 1)
        assertEquals("milk", Analytics.bestNameMatch(" MILK ", names))
        // A prefix beats a whole word, which beats a word part; then most bought, then shortest.
        assertEquals("milkshake", Analytics.bestNameMatch("milks", names))
        assertEquals("milkshake", Analytics.bestNameMatch("mil", mapOf("milkshake" to 1, "milk chocolate" to 1, "oat milk" to 9)))
        assertEquals("oat milk", Analytics.bestNameMatch("ilk", mapOf("oat milk" to 9, "buttermilk" to 20).mapValues { 1 }))
        // Same rank: the more bought wins over the shorter.
        assertEquals("milk chocolate", Analytics.bestNameMatch("mil", mapOf("milkshake" to 1, "milk chocolate" to 5)))
        assertNull(Analytics.bestNameMatch("tea", names))
        assertNull(Analytics.bestNameMatch("  ", names))

        val all =
            newestFirst(
                lowerReceipt(date(2026, 1, 1), line("Milk", 1, 1.0), line("Saving", 1, -1.0)),
                lowerReceipt(date(2026, 1, 2), line("Milk", 1, 1.0)),
            )
        assertEquals(mapOf("milk" to 2), Analytics.receiptNameCounts(all))
        val history =
            listOf(
                checkOff("Oat Milk", date(2026, 1, 1)),
                checkOff("Milk", date(2026, 1, 1), list = null),
                checkOff("milk", date(2026, 1, 2)),
            )
        assertEquals(mapOf("oat milk" to 1, "milk" to 1), Analytics.checkOffNameCounts("MILK", history))
    }

    @Test
    fun `suggested budget rounds the recent average to fives`() {
        fun receipts(vararg totals: Double) =
            totals.mapIndexed { index, total ->
                Receipt(
                    storeName = "S",
                    receiptDate =
                        date(
                            2026,
                            1,
                            20 - index,
                        ),
                    total = total,
                )
            }
        assertEquals(45.0, Analytics.suggestedBudget(receipts(40.0, 50.0, 46.0, 41.0, 48.0, 500.0)))
        assertEquals(5.0, Analytics.suggestedBudget(receipts(1.0, 2.0)))
        // 47.60 rounds to the nearest five, up to 50.
        assertEquals(50.0, Analytics.suggestedBudget(receipts(47.0, 48.2)))
        assertNull(Analytics.suggestedBudget(receipts(40.0)))
        assertNull(Analytics.suggestedBudget(receipts(Double.NaN, Double.POSITIVE_INFINITY)))
        assertEquals(40.0, Analytics.suggestedBudget(receipts(Double.NaN, 40.0)))
    }

    @Test
    fun `sections from one receipt list agree`() {
        val names = (0 until 300).map { "item $it" }
        val card = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco")
        val today = date(2026, 6, 1)
        val all =
            (0 until 120)
                .map { r ->
                    val items =
                        (0 until 10).map { i ->
                            val name = names[(r * 7 + i * 13) % names.size]
                            ReceiptItem.create(name, normalizedName = name, quantity = 1 + i % 3, unitPrice = (50 + (r + i) % 200) / 100.0)
                        }
                    Receipt(
                        storeName = listOf("Tesco", "Aldi", "Lidl")[r % 3],
                        receiptDate = calendar.at(today).minusDays((r % 400).toLong()).toInstant(),
                        total = CurrencyFormat.sum(items.map { it.totalPrice }),
                        loyaltyCardId = if (r % 3 == 0) card.id else null,
                        items = items,
                    )
                }.sortedByDescending { it.receiptDate }
        val history = (0 until 400).map { i -> checkOff(names[i % 200], calendar.at(today).minusDays((i % 400).toLong()).toInstant()) }
        val yearAgo = calendar.at(today).minusYears(1).toInstant()
        val year = Analytics.receipts(all, yearAgo, today)

        assertEquals(120, all.size)
        assertEquals(CurrencyFormat.sum(year.map { it.total }), Analytics.totalSpend(year))
        assertTrue(Analytics.overview(all, listOf(card), today, calendar).monthTotal >= 0)
        val top = Analytics.topItems(year, 10)
        assertEquals(10, top.size)
        assertTrue(top.zipWithNext().all { (a, b) -> a.count >= b.count })
        val cache =
            names
                .mapIndexed { i, name ->
                    NutritionCache(
                        normalizedItemName = name,
                        caloriesPer100g = (i % 400).toDouble(),
                        nutriScore =
                            NutriScore.entries[
                                i %
                                    5,
                            ],
                    )
                }.associateBy { it.normalizedItemName }
        assertNotNull(Analytics.nutritionReport(year, cache))
        assertTrue(Analytics.checkOffFrequency(year, history, yearAgo, today, calendar = calendar).isNotEmpty())
        assertNotNull(Analytics.itemStats(all, names[5], calendar))
    }
}
