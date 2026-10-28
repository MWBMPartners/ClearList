package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NovaGroup
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import kotlin.math.abs

/** A chart period (iOS `Calendar.Component` as the Analytics screen uses it). */
public enum class AnalyticsPeriod { DAY, WEEK, MONTH, YEAR }

/**
 * The calendar the Analytics screen groups by: the device's zone and first day
 * of the week (iOS `Calendar.current`).
 */
public data class AnalyticsCalendar(
    val zone: ZoneId = ZoneId.systemDefault(),
    val firstDayOfWeek: DayOfWeek =
        java.time.temporal.WeekFields
            .of(java.util.Locale.getDefault())
            .firstDayOfWeek,
) {
    /** The start of the [period] containing [instant]. */
    public fun start(
        period: AnalyticsPeriod,
        instant: Instant,
    ): Instant {
        val day = instant.atZone(zone).toLocalDate()
        val first =
            when (period) {
                AnalyticsPeriod.DAY -> day
                AnalyticsPeriod.WEEK -> day.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
                AnalyticsPeriod.MONTH -> day.withDayOfMonth(1)
                AnalyticsPeriod.YEAR -> day.withDayOfYear(1)
            }
        return first.atStartOfDay(zone).toInstant()
    }

    internal fun at(instant: Instant): ZonedDateTime = instant.atZone(zone)

    /** Whole calendar days from [from] to [to] (iOS `dateComponents([.day])`). */
    internal fun daysBetween(
        from: Instant,
        to: Instant,
    ): Long = ChronoUnit.DAYS.between(at(from), at(to))

    /** The day's number in the calendar, for "within a day" matching. */
    internal fun dayNumber(instant: Instant): Long = at(instant).toLocalDate().toEpochDay()
}

public data class ItemStats(
    val name: String,
    val emoji: String,
    val averagePrice: Double,
    val minPrice: Double,
    val maxPrice: Double,
    val purchaseCount: Int,
    val totalSpend: Double,
    val averageDaysBetween: Double?,
    val averageQuantity: Double,
    val cheapestStore: String?,
)

public data class SpendingPoint(
    val date: Instant,
    val amount: Double,
    val tripCount: Int,
)

public data class CategorySpend(
    val category: AisleCategory,
    val amount: Double,
    val percentage: Double,
)

public data class StoreSpend(
    val store: String,
    val averageSpend: Double,
    val tripCount: Int,
    val totalSpend: Double,
)

public data class TopItem(
    val name: String,
    val emoji: String,
    val count: Int,
    val totalSpend: Double,
)

public data class PriceChange(
    val name: String,
    val emoji: String,
    val changePercent: Double,
    val oldPrice: Double,
    val newPrice: Double,
)

/**
 * Spending, item, loyalty, household and nutrition figures (iOS
 * `AnalyticsService`). Every function takes a newest-first receipt list so one
 * query feeds the whole screen. Where iOS leaves ties in dictionary order
 * (which changes from run to run), Android breaks them by name so the screen
 * is stable.
 */
public object Analytics {
    /** Receipts dated in the half-open range [start, end): adjacent periods never both count a boundary receipt. */
    public fun receipts(
        receipts: List<Receipt>,
        start: Instant,
        end: Instant,
    ): List<Receipt> = receipts.filter { it.receiptDate >= start && it.receiptDate < end }

    public fun totalSpend(receipts: List<Receipt>): Double = CurrencyFormat.sum(receipts.map { it.total })

    // Overview

    public data class Overview(
        val monthTotal: Double,
        val monthTrips: Int,
        /** Last month up to the same point, so the change compares like with like. */
        val lastMonthToDateTotal: Double,
        /** Calendar months so far this year, including the current one. */
        val monthsThisYear: Int,
        val yearTotal: Double,
        val topMonth: SpendingPoint?,
        val monthlyLoyaltyPoints: Double,
    )

    /** This month, the same span of last month, and this year. */
    public fun overview(
        receipts: List<Receipt>,
        cards: List<LoyaltyCard>,
        now: Instant = Instant.now(),
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): Overview {
        val monthStart = calendar.start(AnalyticsPeriod.MONTH, now)
        val lastMonthStart = calendar.at(monthStart).minusMonths(1).toInstant()
        val lastMonthToDate = minOf(calendar.at(now).minusMonths(1).toInstant(), monthStart)
        val yearStart = calendar.start(AnalyticsPeriod.YEAR, now)
        val thisMonth = receipts(receipts, monthStart, now)
        val thisYear = receipts(receipts, yearStart, now)
        return Overview(
            monthTotal = totalSpend(thisMonth),
            monthTrips = thisMonth.size,
            lastMonthToDateTotal = totalSpend(receipts(receipts, lastMonthStart, lastMonthToDate)),
            monthsThisYear = calendar.at(now).monthValue,
            yearTotal = totalSpend(thisYear),
            topMonth = spendOverTime(thisYear, AnalyticsPeriod.MONTH, calendar).maxByOrNull { it.amount },
            monthlyLoyaltyPoints = loyaltyPointsSummary(thisMonth, cards).sumOf { it.totalPoints },
        )
    }

    // Spending

    public fun spendOverTime(
        receipts: List<Receipt>,
        period: AnalyticsPeriod,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): List<SpendingPoint> =
        receipts
            .groupBy { calendar.start(period, it.receiptDate) }
            .map { (start, group) -> SpendingPoint(start, group.sumOf { amount(it.total) }, group.size) }
            .sortedBy { it.date }

    public fun itemPriceHistory(
        receipts: List<Receipt>,
        normalizedName: String,
    ): List<Pair<Instant, Double>> =
        receipts
            .flatMap { receipt ->
                purchaseLines(receipt).filter { it.normalizedName == normalizedName }.map {
                    receipt.receiptDate to
                        it.unitPrice
                }
            }.sortedBy { it.first }

    /** One product's figures; [normalizedName] must come from [ProductName.canonical]. Null when never bought. */
    public fun itemStats(
        receipts: List<Receipt>,
        normalizedName: String,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): ItemStats? {
        val prices = mutableListOf<Double>()
        val lineTotals = mutableListOf<Double>()
        val quantities = mutableListOf<Double>()
        val dates = mutableListOf<Instant>()
        val storePrices = LinkedHashMap<String, Pair<Double, Int>>()
        var emoji = "📦"
        for (receipt in receipts) {
            for (item in purchaseLines(receipt)) {
                if (item.normalizedName != normalizedName) continue
                prices += item.unitPrice
                lineTotals += item.totalPrice
                quantities += item.safeQuantity.toDouble()
                dates += receipt.receiptDate
                emoji = item.emoji
                storePrices.add(receipt.storeName, item.unitPrice)
            }
        }
        if (prices.isEmpty()) return null
        return ItemStats(
            name = normalizedName,
            emoji = emoji,
            averagePrice = prices.average(),
            minPrice = prices.min(),
            maxPrice = prices.max(),
            purchaseCount = prices.size,
            totalSpend = CurrencyFormat.sum(lineTotals),
            averageDaysBetween = averageDaysBetween(dates.sorted(), calendar),
            averageQuantity = quantities.average(),
            cheapestStore = cheapestStore(storePrices),
        )
    }

    public fun categoryBreakdown(receipts: List<Receipt>): List<CategorySpend> {
        // Summed in pennies: every amount and percentage is finite.
        val totals =
            receipts
                .flatMap(::purchaseLines)
                .groupBy { it.category }
                .mapValues { (_, lines) -> CurrencyFormat.sum(lines.map { it.totalPrice }) }
        val grandTotal = CurrencyFormat.sum(totals.values)
        if (grandTotal <= 0) return emptyList()
        return totals
            .map { (category, amount) -> CategorySpend(category, amount, amount / grandTotal * 100) }
            .sortedWith(compareByDescending<CategorySpend> { it.amount }.thenBy { it.category.raw })
    }

    public fun storeComparison(receipts: List<Receipt>): List<StoreSpend> =
        receipts
            .groupBy { it.storeName }
            .map { (store, group) ->
                val total = group.sumOf { amount(it.total) }
                StoreSpend(store, total / group.size, group.size, total)
            }.sortedWith(compareByDescending<StoreSpend> { it.totalSpend }.thenBy { it.store })

    /** Products by how many receipt lines name them (not by quantity). */
    public fun topItems(
        receipts: List<Receipt>,
        limit: Int = 10,
    ): List<TopItem> {
        val data = LinkedHashMap<String, TopItem>()
        for (item in receipts.flatMap(::purchaseLines)) {
            val existing = data[item.normalizedName] ?: TopItem(item.normalizedName, item.emoji, 0, 0.0)
            data[item.normalizedName] = existing.copy(count = existing.count + 1, totalSpend = existing.totalSpend + item.totalPrice)
        }
        return data.values.sortedWith(compareByDescending<TopItem> { it.count }.thenBy { it.name }).take(limit)
    }

    /**
     * Average unit price in the older vs newer half of the receipts (moves of 5%
     * or more). The split is the midpoint of the receipts' own dates, so an
     * open-ended period still has two halves.
     */
    public fun priceChanges(receipts: List<Receipt>): List<PriceChange> {
        val newest = receipts.firstOrNull()?.receiptDate ?: return emptyList()
        val oldest = receipts.last().receiptDate
        val midpoint =
            oldest.plusNanos(
                java.time.Duration
                    .between(oldest, newest)
                    .toNanos() / 2,
            )
        val older = LinkedHashMap<String, Pair<String, MutableList<Double>>>()
        val newer = LinkedHashMap<String, Pair<String, MutableList<Double>>>()
        for (receipt in receipts) {
            val half = if (receipt.receiptDate < midpoint) older else newer
            for (item in purchaseLines(receipt)) {
                half.getOrPut(item.normalizedName) { item.emoji to mutableListOf() }.second +=
                    item.unitPrice
            }
        }
        return newer
            .mapNotNull { (name, newData) ->
                val oldPrices = older[name]?.second ?: return@mapNotNull null
                val oldAverage = oldPrices.average()
                val newAverage = newData.second.average()
                if (oldAverage <= 0) return@mapNotNull null
                val change = (newAverage - oldAverage) / oldAverage * 100
                PriceChange(name, newData.first, change, oldAverage, newAverage).takeIf { abs(change) >= 5 }
            }.sortedWith(compareByDescending<PriceChange> { abs(it.changePercent) }.thenBy { it.name })
    }

    // Loyalty

    public data class LoyaltyPointsSummary(
        val cardId: UUID,
        val cardName: String,
        val emoji: String,
        val accentHex: String,
        val pointsName: String,
        val totalPoints: Double,
        val totalValue: Double,
    )

    /** Points and their value per card, for the cards spent on; in [cards] order. */
    public fun loyaltyPointsSummary(
        receipts: List<Receipt>,
        cards: List<LoyaltyCard>,
    ): List<LoyaltyPointsSummary> {
        val spendByCard = HashMap<UUID, Double>()
        for (receipt in receipts) {
            val card = receipt.loyaltyCardId ?: continue
            spendByCard[card] = (spendByCard[card] ?: 0.0) + amount(receipt.total)
        }
        return cards.mapNotNull { card ->
            val spend = spendByCard[card.id]?.takeIf { it > 0 } ?: return@mapNotNull null
            LoyaltyPointsSummary(
                card.id,
                card.cardName,
                card.emoji,
                card.accentColorHex,
                card.pointsName,
                card.estimatedPoints(spend),
                card.estimatedValue(spend),
            )
        }
    }

    public fun loyaltyPointsOverTime(
        receipts: List<Receipt>,
        period: AnalyticsPeriod,
        cards: List<LoyaltyCard>,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): List<SpendingPoint> {
        val byId = cards.distinctBy { it.id }.associateBy { it.id }
        val grouped = LinkedHashMap<Instant, Double>()
        for (receipt in receipts) {
            val card = receipt.loyaltyCardId?.let(byId::get) ?: continue
            val start = calendar.start(period, receipt.receiptDate)
            grouped[start] = (grouped[start] ?: 0.0) + card.estimatedPoints(amount(receipt.total))
        }
        return grouped.map { (date, points) -> SpendingPoint(date, points, 0) }.sortedBy { it.date }
    }

    // Household

    public data class MemberSpend(
        val memberId: UUID,
        val memberName: String,
        val emoji: String,
        val colorHex: String,
        val totalSpend: Double,
        val tripCount: Int,
        val favouriteStore: String?,
    )

    /** Spend per household member who shopped; a receipt credited to a removed member is left out. */
    public fun householdBreakdown(
        receipts: List<Receipt>,
        members: List<HouseholdMember>,
    ): List<MemberSpend> {
        val byId = members.distinctBy { it.id }.associateBy { it.id }
        return receipts
            .filter { it.householdMemberId != null }
            .groupBy { it.householdMemberId!! }
            .mapNotNull { (id, group) ->
                val member = byId[id] ?: return@mapNotNull null
                val favourite =
                    group
                        .groupingBy { it.storeName }
                        .eachCount()
                        .entries
                        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                        .firstOrNull()
                        ?.key
                MemberSpend(id, member.name, member.emoji, member.colorHex, group.sumOf { amount(it.total) }, group.size, favourite)
            }.sortedWith(compareByDescending<MemberSpend> { it.totalSpend }.thenBy { it.memberName })
    }

    // Nutrition

    public data class NutritionSummary(
        val avgCaloriesPerShop: Double,
        val totalProtein: Double,
        val totalCarbs: Double,
        val totalFat: Double,
        val nutriScoreDistribution: Map<NutriScore, Int>,
        val novaDistribution: Map<NovaGroup, Int>,
        val receiptCount: Int,
    )

    public data class CategoryNutrition(
        val category: AisleCategory,
        val calories: Double,
        val caloriePercentage: Double,
    )

    public data class ItemNutrition(
        val name: String,
        val emoji: String,
        val nutriScore: NutriScore,
        val purchaseCount: Int,
    )

    public data class NutritionReport(
        val summary: NutritionSummary,
        val categoryNutrition: List<CategoryNutrition>,
        val best: List<ItemNutrition>,
        val watch: List<ItemNutrition>,
    )

    /** Grams assumed per unit bought. */
    private const val SERVING_GRAMS = 200.0

    /** The product keys whose cache rows [nutritionReport] needs. */
    public fun nutritionKeys(receipts: List<Receipt>): Set<String> = receipts.flatMap(::purchaseLines).map { it.normalizedName }.toSet()

    /**
     * Summary, calories by category and the best/watch leaderboards in one pass,
     * from the cache rows for these receipts' products ([cache] by product key).
     * Assumes a 200 g serving per unit bought. Null without receipts.
     */
    public fun nutritionReport(
        receipts: List<Receipt>,
        cache: Map<String, NutritionCache>,
    ): NutritionReport? {
        if (receipts.isEmpty()) return null
        var calories = 0.0
        var protein = 0.0
        var carbs = 0.0
        var fat = 0.0
        val scores = LinkedHashMap<NutriScore, Int>()
        val nova = LinkedHashMap<NovaGroup, Int>()
        val byCategory = LinkedHashMap<AisleCategory, Double>()
        val scored = LinkedHashMap<String, ItemNutrition>()
        for (receipt in receipts) {
            for (item in purchaseLines(receipt)) {
                val entry = cache[item.normalizedName]?.takeUnless { it.isEmptyResult } ?: continue
                // Per-100 g figures are bounded and quantities clamped, so every total stays finite.
                val multiplier = SERVING_GRAMS / 100 * item.safeQuantity
                val itemCalories = entry.plausibleCalories * multiplier
                calories += itemCalories
                protein += entry.plausibleProtein * multiplier
                carbs += entry.plausibleCarbs * multiplier
                fat += entry.plausibleFat * multiplier
                byCategory[item.category] = (byCategory[item.category] ?: 0.0) + itemCalories
                entry.nova?.let { nova[it] = (nova[it] ?: 0) + 1 }
                if (entry.nutriScore == NutriScore.UNKNOWN) continue
                scores[entry.nutriScore] = (scores[entry.nutriScore] ?: 0) + 1
                val existing = scored[item.normalizedName] ?: ItemNutrition(item.normalizedName, item.emoji, entry.nutriScore, 0)
                scored[item.normalizedName] = existing.copy(purchaseCount = existing.purchaseCount + item.safeQuantity)
            }
        }
        val categories =
            if (calories > 0) {
                byCategory
                    .map { (category, value) -> CategoryNutrition(category, value, value / calories * 100) }
                    .sortedWith(compareByDescending<CategoryNutrition> { it.calories }.thenBy { it.category.raw })
            } else {
                emptyList()
            }
        val ranked = scored.values.sortedWith(compareByDescending<ItemNutrition> { it.purchaseCount }.thenBy { it.name })
        return NutritionReport(
            summary =
                NutritionSummary(
                    avgCaloriesPerShop = bounded(calories / receipts.size),
                    totalProtein = bounded(protein),
                    totalCarbs = bounded(carbs),
                    totalFat = bounded(fat),
                    nutriScoreDistribution = scores,
                    novaDistribution = nova,
                    receiptCount = receipts.size,
                ),
            categoryNutrition = categories,
            best = ranked.filter { it.nutriScore == NutriScore.A || it.nutriScore == NutriScore.B }.take(10),
            watch = ranked.filter { it.nutriScore == NutriScore.D || it.nutriScore == NutriScore.E }.take(10),
        )
    }

    public data class NutriScorePoint(
        val date: Instant,
        val averageScore: Double,
    )

    /** The average Nutri-Score (A = 5 … E = 1) of what was bought, per period. */
    public fun nutriScoreTrend(
        receipts: List<Receipt>,
        period: AnalyticsPeriod,
        cache: Map<String, NutritionCache>,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): List<NutriScorePoint> {
        val grouped = LinkedHashMap<Instant, Pair<Double, Int>>()
        for (receipt in receipts) {
            val start = calendar.start(period, receipt.receiptDate)
            for (item in purchaseLines(receipt)) {
                val entry = cache[item.normalizedName] ?: continue
                if (entry.isEmptyResult || entry.nutriScore == NutriScore.UNKNOWN) continue
                val (total, count) = grouped[start] ?: (0.0 to 0)
                grouped[start] = (total + entry.nutriScore.numericValue) to (count + 1)
            }
        }
        return grouped.map { (date, data) -> NutriScorePoint(date, data.first / maxOf(data.second, 1)) }.sortedBy { it.date }
    }

    // Check-off frequency

    public data class CheckOffFrequencyItem(
        val name: String,
        val emoji: String,
        val checkOffCount: Int,
        val averageDaysBetween: Double?,
        val lastCheckedOff: Instant?,
        val averagePrice: Double?,
        val averageQuantity: Double?,
        val cheapestStore: String?,
    )

    /**
     * The most checked-off items in [start, end), priced from receipts dated
     * within a day of a check-off. Only list check-offs count: older iOS builds
     * also wrote a history row per receipt line, which would double count.
     */
    public fun checkOffFrequency(
        receipts: List<Receipt>,
        history: List<PurchaseRecord>,
        start: Instant,
        end: Instant,
        limit: Int = 10,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): List<CheckOffFrequencyItem> =
        history
            .filter { it.purchasedAt >= start && it.purchasedAt < end && it.listName != null }
            .groupBy { it.itemName }
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, List<PurchaseRecord>>> { it.value.size }.thenBy { it.key })
            .take(limit)
            .map { (name, records) -> checkOffItem(name, emojiOf(records), records.map { it.purchasedAt }, receipts, calendar) }

    /** One item's check-off figures; [name] is a [PurchaseRecord.itemName] key. */
    public fun checkOffItemDetail(
        name: String,
        receipts: List<Receipt>,
        history: List<PurchaseRecord>,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): CheckOffFrequencyItem? {
        val records = history.filter { it.itemName == name && it.listName != null }.ifEmpty { return null }
        return checkOffItem(name, emojiOf(records), records.map { it.purchasedAt }, receipts, calendar)
    }

    /** The newest check-off's emoji. */
    private fun emojiOf(records: List<PurchaseRecord>): String =
        records.filter { it.emoji != null }.maxByOrNull { it.purchasedAt }?.emoji ?: "📦"

    private fun checkOffItem(
        name: String,
        emoji: String,
        dates: List<Instant>,
        receipts: List<Receipt>,
        calendar: AnalyticsCalendar,
    ): CheckOffFrequencyItem {
        val sorted = dates.sorted()
        val matchDays = sorted.flatMap { calendar.dayNumber(it).let { day -> listOf(day - 1, day, day + 1) } }.toSet()
        val key = ProductName.canonical(name)
        val prices = mutableListOf<Double>()
        val quantities = mutableListOf<Double>()
        val storePrices = LinkedHashMap<String, Pair<Double, Int>>()
        for (receipt in receipts) {
            if (calendar.dayNumber(receipt.receiptDate) !in matchDays) continue
            for (item in purchaseLines(receipt)) {
                if (item.normalizedName != key) continue
                prices += item.unitPrice
                quantities += item.safeQuantity.toDouble()
                storePrices.add(receipt.storeName, item.unitPrice)
            }
        }
        return CheckOffFrequencyItem(
            name = name,
            emoji = emoji,
            checkOffCount = dates.size,
            averageDaysBetween = averageDaysBetween(sorted, calendar),
            lastCheckedOff = sorted.lastOrNull(),
            averagePrice = prices.takeIf { it.isNotEmpty() }?.average(),
            averageQuantity = quantities.takeIf { it.isNotEmpty() }?.average(),
            cheapestStore = cheapestStore(storePrices),
        )
    }

    // Price alert

    /** Median unit price per product with at least two prices (the review screen's price alert uses the last 6 months). */
    public fun medianUnitPrices(
        receipts: List<Receipt>,
        names: Set<String>,
    ): Map<String, Double> =
        receipts
            .flatMap(::purchaseLines)
            .filter { it.normalizedName in names }
            .groupBy({ it.normalizedName }, { it.unitPrice })
            .mapNotNull { (name, prices) -> median(prices)?.let { name to it } }
            .toMap()

    /** The start of the price alert's window: six calendar months before [now]. */
    public fun medianWindowStart(
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): Instant = calendar.at(now).minusMonths(6).toInstant()

    private fun median(values: List<Double>): Double? {
        if (values.size < 2) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }

    // Item lookup

    /**
     * The known name a typed query means: an exact match, else the best name
     * containing it (a whole-word prefix first, then the most bought, then the
     * shortest). [names] maps each known name to how often it was bought.
     */
    public fun bestNameMatch(
        query: String,
        names: Map<String, Int>,
    ): String? {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return null
        if (q in names) return q

        fun rank(name: String) =
            when {
                name.startsWith(q) -> 0
                " $q" in name -> 1
                else -> 2
            }
        return names.entries
            .filter { q in it.key }
            .minWithOrNull(
                compareBy<Map.Entry<String, Int>> { rank(it.key) }
                    .thenByDescending { it.value }
                    .thenBy { it.key.graphemeCount() }
                    .thenBy { it.key },
            )?.key
    }

    /** Product keys on [receipts] with how many purchase lines name each. */
    public fun receiptNameCounts(receipts: List<Receipt>): Map<String, Int> =
        receipts
            .flatMap(::purchaseLines)
            .map { it.normalizedName }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()

    /** Check-off names containing [query], with how often each was checked off. */
    public fun checkOffNameCounts(
        query: String,
        history: List<PurchaseRecord>,
    ): Map<String, Int> {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return emptyMap()
        return history.filter { it.listName != null && q in it.itemName }.groupingBy { it.itemName }.eachCount()
    }

    // Suggested budget

    /**
     * A new list's budget from the newest [sampleCount] receipts' average total,
     * rounded to the nearest 5 (at least 5). Null with fewer than two receipts.
     * [receipts] must be newest first.
     */
    public fun suggestedBudget(
        receipts: List<Receipt>,
        sampleCount: Int = 5,
    ): Double? {
        val recent = receipts.take(sampleCount)
        if (recent.size < 2) return null
        // Malformed synced totals are skipped, so the suggestion is always a finite amount.
        val totals = recent.mapNotNull { ReceiptAmount.sanitized(it.total) }.ifEmpty { return null }
        val average = CurrencyFormat.sum(totals) / totals.size
        if (!average.isFinite() || average <= 0) return null
        return maxOf(5.0, Math.round(average / 5.0) * 5.0)
    }

    // Helpers

    private fun purchaseLines(receipt: Receipt): List<ReceiptItem> = receipt.items.filter { it.isPurchaseLine }

    /** A receipt total usable in a sum: malformed or absurd synced values count as 0. */
    private fun amount(value: Double): Double = ReceiptAmount.sanitized(value) ?: 0.0

    /** Keeps a derived total finite and well inside Long range. */
    private fun bounded(value: Double): Double = if (value.isFinite()) value.coerceIn(0.0, 1e12) else 0.0

    private fun averageDaysBetween(
        sorted: List<Instant>,
        calendar: AnalyticsCalendar,
    ): Double? {
        if (sorted.size < 2) return null
        return calendar.daysBetween(sorted.first(), sorted.last()).toDouble() / (sorted.size - 1)
    }

    private fun LinkedHashMap<String, Pair<Double, Int>>.add(
        store: String,
        price: Double,
    ) {
        val (total, count) = this[store] ?: (0.0 to 0)
        this[store] = (total + price) to (count + 1)
    }

    /** The store with the lowest average unit price; ties alphabetical. */
    private fun cheapestStore(storePrices: Map<String, Pair<Double, Int>>): String? =
        storePrices.entries
            .minWithOrNull(
                compareBy<Map.Entry<String, Pair<Double, Int>>> {
                    it.value.first / it.value.second
                }.thenBy { it.key },
            )?.key
}
