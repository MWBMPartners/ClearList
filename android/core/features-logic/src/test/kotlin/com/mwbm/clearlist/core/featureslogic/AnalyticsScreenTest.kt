package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Analytics tab's own rules (iOS `AnalyticsView`, ViewsAnalyticsView.swift): its sections, periods and intervals,
 * and what each section shows for a period from one read of the inputs. In London, so British Summer Time is crossed.
 */
class AnalyticsScreenTest {
    private val zone = ZoneId.of("Europe/London")
    private val calendar = AnalyticsCalendar(zone, DayOfWeek.MONDAY)

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Instant = LocalDateTime.of(year, month, day, hour, 0).atZone(zone).toInstant()

    private val now = at(2026, 10, 28, 22)

    private fun line(
        name: String,
        price: Double,
        quantity: Int = 1,
        category: AisleCategory = AisleCategory.DAIRY,
    ) = ReceiptItem(
        name = name,
        normalizedName = name.lowercase(),
        category = category,
        quantity = quantity,
        unitPrice = price,
        totalPrice =
            price * quantity,
    )

    private fun receipt(
        on: Instant,
        vararg lines: ReceiptItem,
        store: String = "Tesco",
        card: UUID? = null,
        member: UUID? = null,
    ) = Receipt(
        storeName = store,
        receiptDate = on,
        total =
            lines.sumOf {
                it.totalPrice
            },
        loyaltyCardId = card,
        householdMemberId = member,
        items = lines.toList(),
    )

    @Test
    fun `sections, periods and intervals keep iOS's raw values, order, icons and defaults`() {
        assertEquals(
            listOf("overview", "spending", "categories", "stores", "items", "nutrition", "loyaltyPoints", "household"),
            AnalyticsSection.entries.map { it.raw },
        )
        assertEquals(
            listOf(
                "chart.bar.fill",
                "chart.line.uptrend.xyaxis",
                "chart.pie.fill",
                "building.2.fill",
                "basket.fill",
                "leaf.fill",
                "star.fill",
                "person.2.fill",
            ),
            AnalyticsSection.entries.map { it.symbol },
        )
        assertEquals(listOf("oneWeek", "oneMonth", "threeMonths", "sixMonths", "oneYear", "all"), TimePeriod.entries.map { it.raw })
        assertEquals(TimePeriod.THREE_MONTHS, TimePeriod.DEFAULT)
        assertEquals(listOf("daily", "weekly", "monthly"), ChartInterval.entries.map { it.raw })
        assertEquals(listOf(AnalyticsPeriod.DAY, AnalyticsPeriod.WEEK, AnalyticsPeriod.MONTH), ChartInterval.entries.map { it.period })
        assertEquals(ChartInterval.WEEKLY, ChartInterval.DEFAULT)
        assertEquals(AnalyticsSection.LOYALTY_POINTS, AnalyticsSection.fromRaw("loyaltyPoints"))
        assertNull(TimePeriod.fromRaw("twoWeeks"))
    }

    /** Port of Round2ShoppingTests `allPeriodIncludesFutureDatedReceipts`. */
    @Test
    fun `all period includes future-dated receipts`() {
        val now = Instant.ofEpochSecond(1_800_000_000)
        assertEquals(Instant.MAX, TimePeriod.ALL.range(now, calendar).end)
        assertEquals(now, TimePeriod.ONE_MONTH.range(now, calendar).end)
        val future = receipt(now.plusSeconds(86_400), line("Milk", 1.0))
        val data =
            AnalyticsSnapshot.section(
                AnalyticsSection.STORES,
                TimePeriod.ALL,
                AnalyticsInputs(listOf(future)),
                emptyMap(),
                now,
                calendar,
            )
        assertEquals(1, (data as AnalyticsSectionData.Stores).stores.single().tripCount)
        val month =
            AnalyticsSnapshot.section(
                AnalyticsSection.STORES,
                TimePeriod.ONE_MONTH,
                AnalyticsInputs(listOf(future)),
                emptyMap(),
                now,
                calendar,
            )
        assertTrue((month as AnalyticsSectionData.Stores).stores.isEmpty())
    }

    @Test
    fun `periods count back in wall-clock time, across the clock change and month ends`() {
        // 28 Oct is GMT; a week, a month and three months back are BST: the same 10 o'clock on the clock.
        val gmt = at(2026, 10, 28, 10)
        assertEquals(at(2026, 10, 21, 10), TimePeriod.ONE_WEEK.range(gmt, calendar).start)
        assertEquals(at(2026, 9, 28, 10), TimePeriod.ONE_MONTH.range(gmt, calendar).start)
        assertEquals(at(2026, 7, 28, 10), TimePeriod.THREE_MONTHS.range(gmt, calendar).start)
        assertEquals(at(2026, 4, 28, 10), TimePeriod.SIX_MONTHS.range(gmt, calendar).start)
        assertEquals(at(2025, 10, 28, 10), TimePeriod.ONE_YEAR.range(gmt, calendar).start)
        // A month before 31 March is the last day of February, as Calendar.date(byAdding:) clamps.
        assertEquals(at(2026, 2, 28, 10), TimePeriod.ONE_MONTH.range(at(2026, 3, 31, 10), calendar).start)
        // In another zone the same instant counts back from its own clock.
        val tokyo = AnalyticsCalendar(ZoneId.of("Asia/Tokyo"), DayOfWeek.MONDAY)
        assertEquals(gmt.minusSeconds(7 * 86_400), TimePeriod.ONE_WEEK.range(gmt, tokyo).start)
    }

    @Test
    fun `each section's figures come from the period's receipts, the overview from all of them`() {
        val old = receipt(at(2026, 6, 1), line("Milk", 1.0), store = "Aldi")
        val recent = receipt(at(2026, 10, 20), line("Milk", 1.2), line("Bread", 2.0, category = AisleCategory.BAKERY))
        val inputs = AnalyticsInputs(listOf(recent, old))

        val overview = AnalyticsSnapshot.section(AnalyticsSection.OVERVIEW, TimePeriod.ONE_WEEK, inputs, emptyMap(), now, calendar)
        assertEquals(3.2, (overview as AnalyticsSectionData.Overview).overview.monthTotal, 1e-9)
        assertEquals(4.2, overview.overview.yearTotal, 1e-9)

        val stores = AnalyticsSnapshot.section(AnalyticsSection.STORES, TimePeriod.THREE_MONTHS, inputs, emptyMap(), now, calendar)
        assertEquals(listOf("Tesco"), (stores as AnalyticsSectionData.Stores).stores.map { it.store })
        val allStores = AnalyticsSnapshot.section(AnalyticsSection.STORES, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        assertEquals(listOf("Tesco", "Aldi"), (allStores as AnalyticsSectionData.Stores).stores.map { it.store })

        val categories = AnalyticsSnapshot.section(AnalyticsSection.CATEGORIES, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        assertEquals(
            listOf(AisleCategory.DAIRY, AisleCategory.BAKERY),
            (categories as AnalyticsSectionData.Categories).breakdown.map {
                it.category
            },
        )

        val spending = AnalyticsSnapshot.section(AnalyticsSection.SPENDING, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        assertEquals(listOf("milk"), (spending as AnalyticsSectionData.Spending).priceChanges.map { it.name })
        assertEquals(20.0, spending.priceChanges.single().changePercent, 1e-9)
    }

    @Test
    fun `price changes stop at five and each section has its own chart`() {
        val names = (1..7).map { "item $it" }
        val before = receipt(at(2026, 9, 1), *names.map { line(it, 1.0) }.toTypedArray())
        val after = receipt(at(2026, 10, 20), *names.mapIndexed { index, name -> line(name, 1.5 + index) }.toTypedArray())
        val inputs = AnalyticsInputs(listOf(after, before))
        val spending = AnalyticsSnapshot.section(AnalyticsSection.SPENDING, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        assertEquals(5, (spending as AnalyticsSectionData.Spending).priceChanges.size)
        assertEquals("item 7", spending.priceChanges.first().name)

        val weekly =
            AnalyticsSnapshot.series(
                AnalyticsSection.SPENDING,
                TimePeriod.ALL,
                ChartInterval.WEEKLY,
                inputs,
                emptyMap(),
                now,
                calendar,
            )
        assertEquals(listOf(at(2026, 8, 31, 0), at(2026, 10, 19, 0)), (weekly as AnalyticsSeries.Spending).points.map { it.date })
        val monthly =
            AnalyticsSnapshot.series(
                AnalyticsSection.SPENDING,
                TimePeriod.ALL,
                ChartInterval.MONTHLY,
                inputs,
                emptyMap(),
                now,
                calendar,
            )
        assertEquals(listOf(at(2026, 9, 1, 0), at(2026, 10, 1, 0)), (monthly as AnalyticsSeries.Spending).points.map { it.date })
        for (section in listOf(
            AnalyticsSection.OVERVIEW,
            AnalyticsSection.CATEGORIES,
            AnalyticsSection.STORES,
            AnalyticsSection.ITEMS,
            AnalyticsSection.HOUSEHOLD,
        )) {
            assertNull(
                AnalyticsSnapshot.series(section, TimePeriod.ALL, ChartInterval.DAILY, inputs, emptyMap(), now, calendar),
                "$section",
            )
        }
        assertIs<AnalyticsSeries.NutriScoreTrend>(
            AnalyticsSnapshot.series(AnalyticsSection.NUTRITION, TimePeriod.ALL, ChartInterval.DAILY, inputs, emptyMap(), now, calendar),
        )
        assertIs<AnalyticsSeries.LoyaltyPoints>(
            AnalyticsSnapshot.series(
                AnalyticsSection.LOYALTY_POINTS,
                TimePeriod.ALL,
                ChartInterval.DAILY,
                inputs,
                emptyMap(),
                now,
                calendar,
            ),
        )
    }

    @Test
    fun `only Nutrition reads the cache, and only for the period's products`() {
        val old = receipt(at(2026, 1, 5), line("Butter", 2.0))
        val recent = receipt(at(2026, 10, 20), line("Milk", 1.0), line("Saving", -0.5))
        val inputs = AnalyticsInputs(listOf(recent, old))
        assertEquals(
            setOf("milk"),
            AnalyticsSnapshot.nutritionKeys(AnalyticsSection.NUTRITION, TimePeriod.THREE_MONTHS, inputs, now, calendar),
        )
        assertEquals(
            setOf("milk", "butter"),
            AnalyticsSnapshot.nutritionKeys(AnalyticsSection.NUTRITION, TimePeriod.ALL, inputs, now, calendar),
        )
        assertTrue(AnalyticsSnapshot.nutritionKeys(AnalyticsSection.ITEMS, TimePeriod.ALL, inputs, now, calendar).isEmpty())

        val milk =
            NutritionCache(
                normalizedItemName = "milk",
                caloriesPer100g = 50.0,
                proteinPer100g = 3.0,
                nutriScore = NutriScore.B,
                novaGroup = 1,
            )
        val nutrition =
            AnalyticsSnapshot.section(
                AnalyticsSection.NUTRITION,
                TimePeriod.THREE_MONTHS,
                inputs,
                mapOf("milk" to milk),
                now,
                calendar,
            )
        val report = assertNotNull((nutrition as AnalyticsSectionData.Nutrition).report)
        assertEquals(100.0, report.summary.avgCaloriesPerShop, 1e-9)
        // A period without receipts has no report (iOS "No nutrition data yet").
        val empty = AnalyticsSnapshot.section(AnalyticsSection.NUTRITION, TimePeriod.ONE_WEEK, inputs, emptyMap(), now, calendar)
        assertNull((empty as AnalyticsSectionData.Nutrition).report)
    }

    @Test
    fun `items rank purchases and the period's check-offs, priced from receipts`() {
        val milk = line("Semi Skimmed Milk", 1.10)
        val receipts = listOf(receipt(at(2026, 10, 20), milk, line("Bread", 1.5)), receipt(at(2026, 10, 10), milk))

        fun tick(
            name: String,
            on: Instant,
            listName: String? = "Groceries",
        ) = PurchaseRecord(itemName = name, quantity = 1.0, unit = "each", purchasedAt = on, listName = listName)
        val history =
            listOf(
                tick("semi skimmed milk", at(2026, 10, 20, 18)),
                tick("semi skimmed milk", at(2026, 10, 10, 9)),
                tick("semi skimmed milk", at(2026, 5, 1)),
                tick("bread", at(2026, 10, 21)),
                // Older builds also wrote one per receipt line: never counted.
                tick("bread", at(2026, 10, 20), listName = null),
            )
        val inputs = AnalyticsInputs(receipts, history = history)
        val items = AnalyticsSnapshot.section(AnalyticsSection.ITEMS, TimePeriod.ONE_MONTH, inputs, emptyMap(), now, calendar)
        items as AnalyticsSectionData.Items
        assertEquals(listOf("semi skimmed milk" to 2, "bread" to 1), items.topItems.map { it.name to it.count })
        assertEquals(listOf("semi skimmed milk" to 2, "bread" to 1), items.frequency.map { it.name to it.checkOffCount })
        assertEquals(1.10, items.frequency.first().averagePrice!!, 1e-9)
        assertEquals(10.0, items.frequency.first().averageDaysBetween!!, 1e-9)
        val all = AnalyticsSnapshot.section(AnalyticsSection.ITEMS, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        assertEquals(3, (all as AnalyticsSectionData.Items).frequency.first().checkOffCount)
    }

    @Test
    fun `points and household credit the cards and members still there, totals in pennies`() {
        val card = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco", pointsPerPound = 1.0, pointValue = 1.0)
        val you = HouseholdMember(name = "You", isCurrentUser = true)
        val sam = HouseholdMember(name = "Sam")
        val receipts =
            listOf(
                receipt(at(2026, 10, 20), line("Milk", 10.10), card = card.id, member = you.id),
                receipt(at(2026, 10, 18), line("Bread", 20.20), card = card.id, member = sam.id),
                receipt(at(2026, 10, 17), line("Eggs", 3.0), card = UUID.randomUUID(), member = UUID.randomUUID()),
            )
        val inputs = AnalyticsInputs(receipts, listOf(card), listOf(you, sam))
        val points = AnalyticsSnapshot.section(AnalyticsSection.LOYALTY_POINTS, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        points as AnalyticsSectionData.LoyaltyPoints
        assertEquals(30.3, points.totalPoints, 1e-9)
        assertEquals(0.3, points.totalValue, 1e-12)
        val household = AnalyticsSnapshot.section(AnalyticsSection.HOUSEHOLD, TimePeriod.ALL, inputs, emptyMap(), now, calendar)
        household as AnalyticsSectionData.Household
        assertEquals(listOf("Sam", "You"), household.breakdown.map { it.memberName })
        assertEquals(30.30, household.total, 1e-9)
    }

    @Test
    fun `item lookup finds the best name in receipts and in check-offs`() {
        val receipts =
            listOf(
                receipt(at(2026, 10, 20), line("Semi Skimmed Milk 4 Pints", 1.45, quantity = 3)),
                receipt(at(2026, 9, 18), line("Whole Milk 1 Pint", 0.85, quantity = 2), store = "Corner Shop"),
                receipt(at(2026, 1, 3), line("Whole Milk 1 Pint", 0.75), store = "Aldi"),
            )
        val history =
            listOf(PurchaseRecord(itemName = "oat milk", quantity = 1.0, unit = "each", purchasedAt = at(2026, 10, 1), listName = "Weekly"))
        val inputs = AnalyticsInputs(receipts, history = history)

        assertNull(ItemLookup.of("", TimePeriod.ALL, inputs, now, calendar))
        val milk = assertNotNull(ItemLookup.of("Milk ", TimePeriod.THREE_MONTHS, inputs, now, calendar))
        // The receipt name bought most often wins ties on rank; then the shorter.
        assertEquals("whole milk 1 pint", milk.receiptStats?.name)
        assertEquals(2, milk.receiptStats?.purchaseCount)
        assertEquals("Aldi", milk.receiptStats?.cheapestStore)
        // Stats cover every receipt; the price history only the period.
        assertEquals(listOf(at(2026, 9, 18) to 0.85), milk.priceHistory)
        assertEquals("oat milk", milk.checkOffStats?.name)

        val nothing = assertNotNull(ItemLookup.of("tofu", TimePeriod.ALL, inputs, now, calendar))
        assertTrue(nothing.isEmpty)
        assertEquals(250L, ItemLookup.DEBOUNCE_MILLIS)
    }
}
