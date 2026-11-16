package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NovaGroup
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.text.Normalizer
import java.time.Instant
import java.util.UUID

/** The Receipts screen's sort menu, with its SF Symbols (iOS `ReceiptSort`, ViewsReceiptsHistoryView.swift:303-327). */
public enum class ReceiptSort(
    public val raw: String,
    public val symbol: String,
) {
    DATE_NEWEST("dateNewest", "calendar.badge.clock"),
    DATE_OLDEST("dateOldest", "calendar"),
    TOTAL_HIGHEST("totalHighest", "arrow.up"),
    TOTAL_LOWEST("totalLowest", "arrow.down"),
    ;

    public companion object {
        public val DEFAULT: ReceiptSort = DATE_NEWEST
    }
}

/** The Receipts screen (iOS `ReceiptsHistoryView`): the receipts a search finds, in the chosen order, and this month's summary. */
public object ReceiptsHistory {
    /**
     * iOS `filteredReceipts` (:27-44): with a query, the receipts whose store or any line's name contains it,
     * ignoring case (the query as typed, lower-cased); then sorted. A total that isn't finite sorts as zero.
     */
    public fun filtered(
        receipts: List<Receipt>,
        query: String,
        sort: ReceiptSort,
    ): List<Receipt> {
        val found =
            if (query.isEmpty()) {
                receipts
            } else {
                val q = AnalyticsText.fold(query)
                receipts.filter { receipt ->
                    AnalyticsText.containsFolded(receipt.storeName, q) ||
                        receipt.uniqueItems.any { AnalyticsText.containsFolded(it.name, q) }
                }
            }
        return when (sort) {
            ReceiptSort.DATE_NEWEST -> found.sortedByDescending { it.receiptDate }
            ReceiptSort.DATE_OLDEST -> found.sortedBy { it.receiptDate }
            ReceiptSort.TOTAL_HIGHEST -> found.sortedByDescending(Receipt::sortAmount)
            ReceiptSort.TOTAL_LOWEST -> found.sortedBy(Receipt::sortAmount)
        }
    }

    /** "This Month": its receipts' total and count; [average] is per trip, null without any (:128-166). */
    public data class MonthSummary(
        val total: Double,
        val count: Int,
    ) {
        val average: Double? get() = if (count > 0) total / count else null
    }

    /** Receipts dated from the start of [now]'s month on (also any dated after now, as iOS counts them). */
    public fun monthSummary(
        receipts: List<Receipt>,
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): MonthSummary {
        val monthStart = calendar.start(AnalyticsPeriod.MONTH, now)
        val month = receipts.filter { it.receiptDate >= monthStart }
        return MonthSummary(CurrencyFormat.sum(month.map { it.total }), month.size)
    }
}

/** A receipt opened from the list (iOS `ReceiptDetailView`, ViewsReceiptDetailView.swift), read-only. */
public object ReceiptDetail {
    /** One aisle's lines on the receipt. */
    public data class Section(
        val category: AisleCategory,
        val items: List<ReceiptItem>,
    )

    /**
     * iOS `groupedItems` (:49-55): each line once, grouped by aisle in the aisles' declared order, each aisle's lines
     * by name (Swift's `<`: Unicode scalar order of the composed names).
     */
    public fun sections(receipt: Receipt): List<Section> {
        val grouped = receipt.uniqueItems.groupBy { it.category }
        return AisleCategory.entries.mapNotNull { category ->
            grouped[category]?.takeIf { it.isNotEmpty() }?.let { items -> Section(category, items.sortedWith(SWIFT_ORDER)) }
        }
    }

    /** Swift's `String <`: composed, then by Unicode scalar. */
    private val SWIFT_ORDER: Comparator<ReceiptItem> =
        Comparator { a, b ->
            val x = Normalizer.normalize(a.name, Normalizer.Form.NFC)
            val y = Normalizer.normalize(b.name, Normalizer.Form.NFC)
            val xs = x.codePoints().toArray()
            val ys = y.codePoints().toArray()
            for (i in 0 until minOf(xs.size, ys.size)) {
                if (xs[i] != ys[i]) return@Comparator xs[i].compareTo(ys[i])
            }
            xs.size.compareTo(ys.size)
        }

    /** The SF Symbol beside the payment method (iOS `paymentIcon(for:)`, :605-614). */
    public fun paymentSymbol(method: String): String {
        val lower = method.lowercase()
        return when {
            "apple" in lower -> "apple.logo"
            "cash" in lower -> "banknote"
            "card" in lower || "visa" in lower || "mastercard" in lower -> "creditcard"
            "contactless" in lower -> "wave.3.right"
            else -> "creditcard"
        }
    }

    /** The card the receipt earned points on, if it still exists (iOS `loyaltyCard`). */
    public fun loyaltyCard(
        receipt: Receipt,
        cards: List<LoyaltyCard>,
    ): LoyaltyCard? = receipt.loyaltyCardId?.let { id -> cards.firstOrNull { it.id == id } }

    /** Who shopped, if they're still in the household (iOS `shoppedBy`). */
    public fun shopper(
        receipt: Receipt,
        members: List<HouseholdMember>,
    ): HouseholdMember? = receipt.householdMemberId?.let { id -> members.firstOrNull { it.id == id } }

    /** One line's nutrition, copied out of its cache row (iOS `ReceiptItemNutrition`, :627-650). */
    public data class ItemNutrition(
        val id: UUID,
        val name: String,
        val emoji: String,
        val quantity: Int,
        val protein: Double,
        val carbs: Double,
        val fat: Double,
        val nutriScore: NutriScore,
        val nova: NovaGroup?,
    )

    /** The product keys whose cache rows [nutrition] needs: the receipt's purchase lines. */
    public fun nutritionKeys(receipt: Receipt): Set<String> =
        receipt.uniqueItems
            .filter { it.isPurchaseLine }
            .map { it.normalizedName }
            .toSet()

    /** iOS `loadNutritionData` (:584-592): each purchase line with a cache row that found something. */
    public fun nutrition(
        receipt: Receipt,
        cache: Map<String, NutritionCache>,
    ): List<ItemNutrition> =
        receipt.uniqueItems.filter { it.isPurchaseLine }.mapNotNull { item ->
            val entry = cache[item.normalizedName]?.takeUnless { it.isEmptyResult } ?: return@mapNotNull null
            ItemNutrition(
                item.id,
                item.name,
                item.emoji,
                item.safeQuantity,
                entry.plausibleProtein,
                entry.plausibleCarbs,
                entry.plausibleFat,
                entry.nutriScore,
                entry.nova,
            )
        }

    /** Grams of protein, carbs and fat bought. */
    public data class Macros(
        val protein: Double,
        val carbs: Double,
        val fat: Double,
    ) {
        val total: Double get() = protein + carbs + fat
    }

    /** iOS `aggregateMacros` (:594-603): 200 g a unit bought. */
    public fun macros(items: List<ItemNutrition>): Macros {
        var protein = 0.0
        var carbs = 0.0
        var fat = 0.0
        for (item in items) {
            val multiplier = 2.0 * item.quantity
            protein += item.protein * multiplier
            carbs += item.carbs * multiplier
            fat += item.fat * multiplier
        }
        return Macros(protein, carbs, fat)
    }

    /** iOS `nutriScoreDistribution` (:605-614): how many lines scored A to E, unknown left out. */
    public fun nutriScoreDistribution(items: List<ItemNutrition>): List<Pair<NutriScore, Int>> {
        val counts = items.filter { it.nutriScore != NutriScore.UNKNOWN }.groupingBy { it.nutriScore }.eachCount()
        return listOf(NutriScore.A, NutriScore.B, NutriScore.C, NutriScore.D, NutriScore.E).mapNotNull { score ->
            counts[score]?.let { score to it }
        }
    }

    /** iOS `novaDistribution` (:616-625): how many lines are in each NOVA group. */
    public fun novaDistribution(items: List<ItemNutrition>): List<Pair<NovaGroup, Int>> {
        val counts = items.mapNotNull { it.nova }.groupingBy { it }.eachCount()
        return NovaGroup.entries.mapNotNull { group -> counts[group]?.let { group to it } }
    }
}
