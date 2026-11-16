package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NutritionCache
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The Export sheet's CSV files (iOS `ExportService`). Byte-for-byte the same columns and number formats as iOS. */
public object CsvExport {
    /** Excel needs the UTF-8 byte-order mark to read accents and emoji. */
    private const val BOM = "\uFEFF"

    public const val RECEIPTS_FILE: String = "clearlist_receipts.csv"
    public const val SUMMARY_FILE: String = "clearlist_summary.csv"
    public const val PRICES_FILE: String = "clearlist_prices.csv"

    /** Quotes a field holding a comma, quote or line break, doubling its quotes. */
    public fun csvEscape(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + field.replace("\"", "\"\"") + "\"" else field

    /** `yyyy-MM-dd` on the user's calendar day. */
    public fun csvDate(
        date: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = DateTimeFormatter.ISO_LOCAL_DATE.format(date.atZone(zone).toLocalDate())

    /** From the start of [startDay] to the start of the day after [endDay], whatever times the date pickers hold. */
    public fun dayRange(
        startDay: Instant,
        endDay: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Pair<Instant, Instant> {
        val start =
            startDay
                .atZone(zone)
                .toLocalDate()
                .atStartOfDay(zone)
                .toInstant()
        val end =
            endDay
                .atZone(zone)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(zone)
                .toInstant()
        return start to end
    }

    /** The receipts on the days [startDay] through [endDay], newest first. */
    public fun receiptsInDays(
        receipts: List<Receipt>,
        startDay: Instant,
        endDay: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Receipt> {
        val (start, end) = dayRange(startDay, endDay, zone)
        return Analytics.receipts(receipts, start, end).sortedByDescending { it.receiptDate }
    }

    /** One row per receipt line, receipt-level fields repeated on each. [receipts] newest first. */
    public fun allReceipts(
        receipts: List<Receipt>,
        cards: List<LoyaltyCard>,
        members: List<HouseholdMember>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val csv = StringBuilder(BOM)
        csv.append(
            "Receipt Date,Store,Payment Method,Shopped By,Item Name,Category,Quantity,Unit Price,Total Price,Receipt Total,Loyalty Card,Estimated Points\n",
        )
        for (receipt in receipts) {
            val card = receipt.loyaltyCardId?.let { id -> cards.firstOrNull { it.id == id } }
            val member =
                receipt.householdMemberId
                    ?.let { id -> members.firstOrNull { it.id == id } }
                    ?.name
                    .orEmpty()
            val prefix = "${csvDate(
                receipt.receiptDate,
                zone,
            )},${csvEscape(receipt.storeName)},${csvEscape(receipt.paymentMethod.orEmpty())},${csvEscape(member)},"
            val suffix = "${printf(receipt.total, 2)},${csvEscape(card?.cardName.orEmpty())},${printf(
                card?.estimatedPoints(receipt.total) ?: 0.0,
                0,
            )}\n"
            for (item in receipt.items) {
                csv.append(prefix)
                csv.append("${csvEscape(item.name)},${csvEscape(item.category.displayName)},")
                csv.append("${item.quantity},${printf(item.unitPrice, 2)},${printf(item.totalPrice, 2)},")
                csv.append(suffix)
            }
        }
        return csv.toString()
    }

    /** One row per month: total, trips, average per trip, top store and top category. */
    public fun summary(
        receipts: List<Receipt>,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
        locale: Locale = Locale.getDefault(),
        monthLabel: (Instant) -> String = { DateTimeFormatter.ofPattern("MMM yyyy", locale).withZone(calendar.zone).format(it) },
    ): String {
        val csv = StringBuilder(BOM)
        csv.append("Month,Total Spend,Trip Count,Average Per Trip,Top Store,Top Category\n")
        for ((month, group) in receipts.groupBy { calendar.start(AnalyticsPeriod.MONTH, it.receiptDate) }.toSortedMap()) {
            val total = CurrencyFormat.sum(group.map { it.total })
            val average = if (group.isNotEmpty()) total / group.size else 0.0
            val topStore =
                group
                    .groupBy { it.storeName }
                    .mapValues { (_, receipts) -> receipts.sumOf { ReceiptAmount.sanitized(it.total) ?: 0.0 } }
                    .topKey()
                    .orEmpty()
            val topCategory =
                group
                    .flatMap { receipt -> receipt.items.filter { it.isPurchaseLine } }
                    .groupBy { it.category }
                    .mapValues { (_, lines) -> lines.sumOf { it.totalPrice } }
                    .entries
                    .sortedWith(compareByDescending<Map.Entry<AisleCategory, Double>> { it.value }.thenBy { it.key.raw })
                    .firstOrNull()
                    ?.key
                    ?.displayName
                    .orEmpty()
            csv.append("${csvEscape(monthLabel(month))},${printf(total, 2)},${group.size},")
            csv.append("${printf(average, 2)},${csvEscape(topStore)},${csvEscape(topCategory)}\n")
        }
        return csv.toString()
    }

    /** One row per receipt line: name, day, store, unit price and quantity. [receipts] newest first. */
    public fun itemPrices(
        receipts: List<Receipt>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val csv = StringBuilder(BOM)
        csv.append("Item Name,Date,Store,Unit Price,Quantity\n")
        for (receipt in receipts) {
            for (item in receipt.items) {
                csv.append("${csvEscape(item.name)},${csvDate(receipt.receiptDate, zone)},${csvEscape(receipt.storeName)},")
                csv.append("${printf(item.unitPrice, 2)},${item.quantity}\n")
            }
        }
        return csv.toString()
    }

    /**
     * C's `printf("%.*f")`, as Swift's `String(format:)` uses: the exact binary
     * value rounded half to even, so 1.005 (really 1.00499…) prints "1.00" as on
     * iOS, where Java's `%.2f` would print "1.01".
     */
    public fun printf(
        value: Double,
        digits: Int,
    ): String {
        if (value.isNaN()) return "nan"
        if (value.isInfinite()) return if (value > 0) "inf" else "-inf"
        val text = BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()
        val negativeZero = (value < 0 || (value == 0.0 && 1.0 / value < 0)) && !text.startsWith("-")
        return if (negativeZero) "-$text" else text
    }

    private fun Map<String, Double>.topKey(): String? =
        entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Double>> {
                    it.value
                }.thenBy { it.key },
            ).firstOrNull()
            ?.key
}

/**
 * Settings → Export Lists: every list as plain text (iOS `SettingsView.exportText(of:)`, ViewsSettingsView.swift:960-980):
 * each list's items to get (☐) in list order with crossed-out ones in place (✗), then what's collected (☑).
 */
public object ListsTextExport {
    /** [lists] with their items; newest-updated list first. */
    public fun text(
        lists: List<Pair<ClearList, List<ListItem>>>,
        locale: Locale = Locale.getDefault(),
    ): String {
        val lines = mutableListOf("Clearlist Export", "")
        for ((list, items) in lists.sortedByDescending { it.first.updatedAt }) {
            lines += "${list.emoji} ${list.name}"
            lines += "─".repeat(minOf(list.name.graphemeCount() + 4, 40))
            for (item in items.filter { !it.isChecked }.sortedBy { it.sortOrder }) {
                val quantity = QuantityFormat.text(item.quantity, item.unit, locale)
                val box = if (item.isCrossedOut) "✗" else "☐"
                lines += "$box ${item.emoji} ${item.name}" + if (quantity.isEmpty()) "" else " ($quantity)"
            }
            for (item in items.filter { it.isChecked }.sortedByDescending { it.checkedAt ?: Instant.MIN }) {
                lines += "☑ ${item.emoji} ${item.name}"
            }
            lines += ""
        }
        return lines.joinToString("\n")
    }
}

/**
 * The structured data the assistant shortcuts read (iOS `AIExportService` and
 * the `AIExportBlob` JSON in the App Group). Field names match iOS, and dates
 * are seconds since 2001-01-01 (Swift `JSONEncoder`'s default), so one prompt
 * reads both apps' exports.
 */
public object AiExport {
    public data class SpendingSummary(
        val thisMonthTotal: Double,
        val lastMonthTotal: Double,
        val thisWeekTotal: Double,
        val thisMonthTripCount: Int,
        val currency: String,
        val syncedAt: Instant,
    )

    public data class PricePoint(
        val date: Instant,
        val price: Double,
    )

    public data class Purchase(
        val date: Instant,
        val store: String,
        val total: Double,
        val itemCount: Int,
    )

    public data class ReceiptSections(
        val summary: SpendingSummary,
        val categoryBreakdown: List<CategorySpend>,
        val storeBreakdown: List<StoreSpend>,
        val nutrition: Analytics.NutritionSummary?,
        val recentPurchases: List<Purchase>,
        val itemPriceHistories: Map<String, List<PricePoint>>,
    )

    /** Siri-style totals: this month, last month, this week and this month's trips. [receipts] newest first. */
    public fun spendingSummary(
        receipts: List<Receipt>,
        currency: String,
        now: Instant = Instant.now(),
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): SpendingSummary {
        val monthStart = calendar.start(AnalyticsPeriod.MONTH, now)
        val lastMonthStart = calendar.at(monthStart).minusMonths(1).toInstant()
        val weekStart = calendar.start(AnalyticsPeriod.WEEK, now)

        fun total(
            start: Instant,
            end: Instant,
        ) = Analytics.totalSpend(Analytics.receipts(receipts, start, end))
        return SpendingSummary(
            thisMonthTotal = total(monthStart, now),
            lastMonthTotal = total(lastMonthStart, monthStart),
            thisWeekTotal = total(weekStart, now),
            thisMonthTripCount = Analytics.receipts(receipts, monthStart, now).size,
            currency = currency,
            syncedAt = now,
        )
    }

    /**
     * The receipt sections: the last three months' categories, stores and
     * nutrition, the 20 latest receipts and the price history of the 20 most
     * bought products. [receipts] newest first, all of them; [cache] the
     * nutrition rows for the quarter's products.
     */
    public fun receiptSections(
        receipts: List<Receipt>,
        cache: Map<String, NutritionCache>,
        currency: String,
        now: Instant = Instant.now(),
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): ReceiptSections {
        val quarter = Analytics.receipts(receipts, calendar.at(now).minusMonths(3).toInstant(), now)
        return ReceiptSections(
            summary = spendingSummary(receipts, currency, now, calendar),
            categoryBreakdown = Analytics.categoryBreakdown(quarter),
            storeBreakdown = Analytics.storeComparison(quarter),
            nutrition = Analytics.nutritionReport(quarter, cache)?.summary,
            recentPurchases = receipts.take(20).map { Purchase(it.receiptDate, it.storeName, it.total, it.items.size) },
            itemPriceHistories = topItemPriceHistories(quarter),
        )
    }

    /** Price history of the 20 most bought products, by lowercased key, oldest first. */
    public fun topItemPriceHistories(receipts: List<Receipt>): Map<String, List<PricePoint>> {
        val top = Analytics.topItems(receipts, 20).map { it.name }
        val points = top.associateWith { mutableListOf<PricePoint>() }
        for (receipt in receipts) {
            for (item in receipt.items) points[item.normalizedName]?.add(PricePoint(receipt.receiptDate, item.unitPrice))
        }
        return top.associate { name -> name.lowercase() to points.getValue(name).sortedBy { it.date } }
    }

    /** Swift's reference date for `Date` in JSON. */
    private val REFERENCE_DATE: Instant = Instant.parse("2001-01-01T00:00:00Z")

    private fun date(instant: Instant): JsonPrimitive = JsonPrimitive(Duration.between(REFERENCE_DATE, instant).toNanos() / 1e9)

    /** The JSON blob; a section left out (its AI permission off) is omitted, as Swift omits nil fields. */
    public fun blob(
        lists: List<Pair<ClearList, List<ListItem>>>?,
        sections: ReceiptSections?,
        exportedAt: Instant,
    ): JsonObject =
        buildJsonObject {
            lists?.let { put("lists", JsonArray(it.map { (list, items) -> list(list, items) })) }
            sections?.let { put("spending", spending(it)) }
            sections?.nutrition?.let { put("nutrition", nutrition(it)) }
            sections?.let { s ->
                put(
                    "recentPurchases",
                    JsonArray(
                        s.recentPurchases.map {
                            buildJsonObject {
                                put("date", date(it.date))
                                put("store", it.store)
                                put("total", it.total)
                                put("itemCount", it.itemCount)
                            }
                        },
                    ),
                )
                put(
                    "itemPriceHistories",
                    JsonObject(
                        s.itemPriceHistories.mapValues { (_, points) ->
                            JsonArray(
                                points.map {
                                    buildJsonObject {
                                        put("date", date(it.date))
                                        put("price", it.price)
                                    }
                                },
                            )
                        },
                    ),
                )
            }
            put("exportedAt", date(exportedAt))
        }

    /** What AI reads of a list: crossed-out items are left out, as from every other companion (ServicesAIExportService.swift:108-120, D3). */
    private fun list(
        list: ClearList,
        allItems: List<ListItem>,
    ): JsonElement =
        buildJsonObject {
            val items = allItems.filter { !it.isCrossedOut }
            put("id", list.id.toString().uppercase())
            put("name", list.name)
            put("emoji", list.emoji)
            put("type", list.listType.raw)
            put("totalItems", items.size)
            put("checkedItems", items.count { it.isChecked })
            put(
                "items",
                JsonArray(
                    items.map {
                        buildJsonObject {
                            put("name", it.name)
                            put("emoji", it.emoji)
                            put("quantity", it.quantity)
                            put("unit", it.unit)
                            put("isChecked", it.isChecked)
                            put("category", it.category.raw)
                        }
                    },
                ),
            )
        }

    private fun spending(sections: ReceiptSections): JsonElement =
        buildJsonObject {
            val summary = sections.summary
            put("thisMonthTotal", summary.thisMonthTotal)
            put("lastMonthTotal", summary.lastMonthTotal)
            put("thisWeekTotal", summary.thisWeekTotal)
            put("tripCount", summary.thisMonthTripCount)
            put("currency", summary.currency)
            put(
                "categoryBreakdown",
                JsonArray(
                    sections.categoryBreakdown.map {
                        buildJsonObject {
                            put("category", it.category.displayName)
                            put("amount", it.amount)
                            put("percentage", it.percentage)
                        }
                    },
                ),
            )
            put(
                "storeBreakdown",
                JsonArray(
                    sections.storeBreakdown.map {
                        buildJsonObject {
                            put("store", it.store)
                            put("totalSpend", it.totalSpend)
                            put("tripCount", it.tripCount)
                            put("averageSpend", it.averageSpend)
                        }
                    },
                ),
            )
        }

    private fun nutrition(summary: Analytics.NutritionSummary): JsonElement =
        buildJsonObject {
            put("avgCaloriesPerShop", summary.avgCaloriesPerShop)
            put("totalProtein", summary.totalProtein)
            put("totalCarbs", summary.totalCarbs)
            put("totalFat", summary.totalFat)
            put(
                "nutriScoreDistribution",
                JsonObject(
                    summary.nutriScoreDistribution.entries.associate {
                        it.key.raw to
                            JsonPrimitive(it.value)
                    },
                ),
            )
            put("receiptCount", summary.receiptCount)
        }
}
