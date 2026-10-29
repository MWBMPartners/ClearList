package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.Instant

// The Analytics tab's own state (iOS `AnalyticsView`, ViewsAnalyticsView.swift): its eight sections, the periods and
// chart intervals, and what a section shows for a period, worked out from one read of the receipts, loyalty cards,
// household members, check-offs and nutrition cache, as iOS's `refreshSection`, `refreshSeries` and
// `refreshItemLookup` do (:141-241). The figures themselves are `Analytics`'s.

/** The section picker's sections, in its order, with their SF Symbols (iOS `AnalyticsSection`, :1650-1680). */
public enum class AnalyticsSection(
    public val raw: String,
    public val symbol: String,
) {
    OVERVIEW("overview", "chart.bar.fill"),
    SPENDING("spending", "chart.line.uptrend.xyaxis"),
    CATEGORIES("categories", "chart.pie.fill"),
    STORES("stores", "building.2.fill"),
    ITEMS("items", "basket.fill"),
    NUTRITION("nutrition", "leaf.fill"),
    LOYALTY_POINTS("loyaltyPoints", "star.fill"),
    HOUSEHOLD("household", "person.2.fill"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): AnalyticsSection? = entries.firstOrNull { it.raw == raw }
    }
}

/** A half-open range of receipt dates, `[start, end)`. */
public data class AnalyticsRange(
    val start: Instant,
    val end: Instant,
) {
    public companion object {
        /** Every receipt, including any dated after now (iOS `distantPast..<distantFuture`). */
        public val ALL: AnalyticsRange = AnalyticsRange(Instant.MIN, Instant.MAX)
    }
}

/** The period picker (iOS `TimePeriod`, :1682-1715): 1W, 1M, 3M (the default), 6M, 1Y, All. */
public enum class TimePeriod(
    public val raw: String,
) {
    ONE_WEEK("oneWeek"),
    ONE_MONTH("oneMonth"),
    THREE_MONTHS("threeMonths"),
    SIX_MONTHS("sixMonths"),
    ONE_YEAR("oneYear"),
    ALL("all"),
    ;

    /**
     * The half-open range ending at [now], counted back in [calendar]'s wall-clock time as iOS's
     * `Calendar.date(byAdding:)` does (a week back across a clock change is the same time of day); [ALL] is every
     * receipt, also one dated after now (older builds could save a future date).
     */
    public fun range(
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): AnalyticsRange {
        val at = calendar.at(now)
        val start =
            when (this) {
                ONE_WEEK -> at.minusWeeks(1)
                ONE_MONTH -> at.minusMonths(1)
                THREE_MONTHS -> at.minusMonths(3)
                SIX_MONTHS -> at.minusMonths(6)
                ONE_YEAR -> at.minusYears(1)
                ALL -> return AnalyticsRange.ALL
            }
        return AnalyticsRange(start.toInstant(), now)
    }

    public companion object {
        /** iOS `@State selectedPeriod = .threeMonths`. */
        public val DEFAULT: TimePeriod = THREE_MONTHS

        public fun fromRaw(raw: String?): TimePeriod? = entries.firstOrNull { it.raw == raw }
    }
}

/** The bucket the spending, Nutri-Score and points charts share (iOS `TimeInterval_`, :1718-1738). */
public enum class ChartInterval(
    public val raw: String,
    public val period: AnalyticsPeriod,
) {
    DAILY("daily", AnalyticsPeriod.DAY),
    WEEKLY("weekly", AnalyticsPeriod.WEEK),
    MONTHLY("monthly", AnalyticsPeriod.MONTH),
    ;

    public companion object {
        /** iOS `@State selectedInterval = .weekly`. */
        public val DEFAULT: ChartInterval = WEEKLY

        public fun fromRaw(raw: String?): ChartInterval? = entries.firstOrNull { it.raw == raw }
    }
}

/**
 * What the Analytics tab reads, once for all its sections (iOS `AnalyticsView`'s `@Query`s): every receipt, newest
 * first; the loyalty cards and household members, oldest first; how many baskets are tracked; the purchases ticked
 * off on this device.
 */
public data class AnalyticsInputs(
    val receipts: List<Receipt> = emptyList(),
    val cards: List<LoyaltyCard> = emptyList(),
    val members: List<HouseholdMember> = emptyList(),
    val trackedBaskets: Int = 0,
    val history: List<PurchaseRecord> = emptyList(),
)

/** One section's figures for one period (iOS `AnalyticsSnapshot`'s per-section results, :1629-1645). */
public sealed interface AnalyticsSectionData {
    /** This month and this year, whatever the period (the overview has no period picker). */
    public data class Overview(
        val overview: Analytics.Overview,
    ) : AnalyticsSectionData

    /** The five largest price moves of the period (its chart is a [AnalyticsSeries.Spending]). */
    public data class Spending(
        val priceChanges: List<PriceChange>,
    ) : AnalyticsSectionData

    public data class Categories(
        val breakdown: List<CategorySpend>,
    ) : AnalyticsSectionData

    public data class Stores(
        val stores: List<StoreSpend>,
    ) : AnalyticsSectionData

    /** The ten most bought products and the ten most ticked-off items. */
    public data class Items(
        val topItems: List<TopItem>,
        val frequency: List<Analytics.CheckOffFrequencyItem>,
    ) : AnalyticsSectionData

    /** Null when the period has no receipts (iOS `NutritionData.report`). */
    public data class Nutrition(
        val report: Analytics.NutritionReport?,
    ) : AnalyticsSectionData

    public data class LoyaltyPoints(
        val summary: List<Analytics.LoyaltyPointsSummary>,
    ) : AnalyticsSectionData {
        val totalPoints: Double get() = summary.sumOf { it.totalPoints }

        /** iOS `summary.map(\.totalValue).moneySum`. */
        val totalValue: Double get() = CurrencyFormat.sum(summary.map { it.totalValue })
    }

    public data class Household(
        val breakdown: List<Analytics.MemberSpend>,
    ) : AnalyticsSectionData {
        /** iOS `breakdown.map(\.totalSpend).moneySum`. */
        val total: Double get() = CurrencyFormat.sum(breakdown.map { it.totalSpend })
    }
}

/** The bucketed series a section charts at the chosen interval (iOS `spendSeries`, `nutriScoreTrend`, `loyaltySeries`). */
public sealed interface AnalyticsSeries {
    public data class Spending(
        val points: List<SpendingPoint>,
    ) : AnalyticsSeries

    public data class NutriScoreTrend(
        val points: List<Analytics.NutriScorePoint>,
    ) : AnalyticsSeries

    public data class LoyaltyPoints(
        val points: List<SpendingPoint>,
    ) : AnalyticsSeries
}

/** iOS `refreshSection` and `refreshSeries`: every figure from the one read in [AnalyticsInputs], none fetched again. */
public object AnalyticsSnapshot {
    /** [section]'s figures for [period] ending at [now]; [nutrition] holds the cache rows [nutritionKeys] named. */
    public fun section(
        section: AnalyticsSection,
        period: TimePeriod,
        inputs: AnalyticsInputs,
        nutrition: Map<String, NutritionCache>,
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): AnalyticsSectionData {
        val range = period.range(now, calendar)
        val receipts = Analytics.receipts(inputs.receipts, range.start, range.end)
        return when (section) {
            AnalyticsSection.OVERVIEW -> AnalyticsSectionData.Overview(Analytics.overview(inputs.receipts, inputs.cards, now, calendar))
            AnalyticsSection.SPENDING -> AnalyticsSectionData.Spending(Analytics.priceChanges(receipts).take(PRICE_CHANGES))
            AnalyticsSection.CATEGORIES -> AnalyticsSectionData.Categories(Analytics.categoryBreakdown(receipts))
            AnalyticsSection.STORES -> AnalyticsSectionData.Stores(Analytics.storeComparison(receipts))
            AnalyticsSection.ITEMS ->
                AnalyticsSectionData.Items(
                    topItems = Analytics.topItems(receipts, TOP_ITEMS),
                    frequency = Analytics.checkOffFrequency(receipts, inputs.history, range.start, range.end, TOP_ITEMS, calendar),
                )
            AnalyticsSection.NUTRITION -> AnalyticsSectionData.Nutrition(Analytics.nutritionReport(receipts, nutrition))
            AnalyticsSection.LOYALTY_POINTS -> AnalyticsSectionData.LoyaltyPoints(Analytics.loyaltyPointsSummary(receipts, inputs.cards))
            AnalyticsSection.HOUSEHOLD -> AnalyticsSectionData.Household(Analytics.householdBreakdown(receipts, inputs.members))
        }
    }

    /** [section]'s chart at [interval], for the sections with one (Spending, Nutrition, Points); null for the rest. */
    public fun series(
        section: AnalyticsSection,
        period: TimePeriod,
        interval: ChartInterval,
        inputs: AnalyticsInputs,
        nutrition: Map<String, NutritionCache>,
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): AnalyticsSeries? {
        val range = period.range(now, calendar)
        val receipts = Analytics.receipts(inputs.receipts, range.start, range.end)
        return when (section) {
            AnalyticsSection.SPENDING -> AnalyticsSeries.Spending(Analytics.spendOverTime(receipts, interval.period, calendar))
            AnalyticsSection.NUTRITION ->
                AnalyticsSeries.NutriScoreTrend(Analytics.nutriScoreTrend(receipts, interval.period, nutrition, calendar))
            AnalyticsSection.LOYALTY_POINTS ->
                AnalyticsSeries.LoyaltyPoints(Analytics.loyaltyPointsOverTime(receipts, interval.period, inputs.cards, calendar))
            else -> null
        }
    }

    /** The nutrition cache rows [section] reads for [period]: the period's product keys for Nutrition, none otherwise. */
    public fun nutritionKeys(
        section: AnalyticsSection,
        period: TimePeriod,
        inputs: AnalyticsInputs,
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): Set<String> {
        if (section != AnalyticsSection.NUTRITION) return emptySet()
        val range = period.range(now, calendar)
        return Analytics.nutritionKeys(Analytics.receipts(inputs.receipts, range.start, range.end))
    }

    /** iOS `Array(priceChanges(receipts).prefix(5))`. */
    public const val PRICE_CHANGES: Int = 5

    /** Most Purchased and Shopping Frequency each list ten. */
    public const val TOP_ITEMS: Int = 10
}

/**
 * Item Lookup's answer for a typed query (iOS `ItemLookup` and `refreshItemLookup`, :204-241): "milk" finds "semi
 * skimmed milk", separately among receipt lines and among check-offs. The receipt figures cover every receipt, the
 * price history only [TimePeriod]'s; check-offs are this device's.
 */
public data class ItemLookup(
    val receiptStats: ItemStats?,
    /** Each purchase's unit price, oldest first (charted from two up). */
    val priceHistory: List<Pair<Instant, Double>>,
    val checkOffStats: Analytics.CheckOffFrequencyItem?,
) {
    /** Neither receipts nor check-offs know it: "No purchase data found for …". */
    val isEmpty: Boolean get() = receiptStats == null && checkOffStats == null

    public companion object {
        /** iOS waits this long after a keystroke before looking up. */
        public const val DEBOUNCE_MILLIS: Long = 250

        /** The lookup for [text] as typed; null for an empty field (iOS clears the result). */
        public fun of(
            text: String,
            period: TimePeriod,
            inputs: AnalyticsInputs,
            now: Instant,
            calendar: AnalyticsCalendar = AnalyticsCalendar(),
        ): ItemLookup? {
            if (text.isEmpty()) return null
            val historyQuery = text.lowercase().trim()
            val receiptKey = Analytics.bestNameMatch(ProductName.canonical(text), Analytics.receiptNameCounts(inputs.receipts))
            val historyKey = Analytics.bestNameMatch(historyQuery, Analytics.checkOffNameCounts(historyQuery, inputs.history))
            val receiptStats = receiptKey?.let { Analytics.itemStats(inputs.receipts, it, calendar) }
            val priceHistory =
                receiptStats?.let { stats ->
                    val range = period.range(now, calendar)
                    Analytics.itemPriceHistory(Analytics.receipts(inputs.receipts, range.start, range.end), stats.name)
                } ?: emptyList()
            val checkOffStats = historyKey?.let { Analytics.checkOffItemDetail(it, inputs.receipts, inputs.history, calendar) }
            return ItemLookup(receiptStats, priceHistory, checkOffStats)
        }
    }
}
