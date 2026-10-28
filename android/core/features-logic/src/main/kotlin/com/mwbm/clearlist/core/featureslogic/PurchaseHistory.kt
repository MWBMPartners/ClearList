package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * One purchase (iOS `PurchaseHistory`). Only list check-offs ([listName] set)
 * are read or undone: older iOS builds also wrote a row per receipt line with no
 * list name (raw receipt names, unit "each"), which would skew suggestions, so
 * those rows are ignored, never deleted.
 */
public data class PurchaseRecord(
    val id: UUID = UUID.randomUUID(),
    /** Lowercased and trimmed, for matching. */
    val itemName: String,
    val quantity: Double,
    val unit: String,
    val purchasedAt: Instant,
    val storeName: String? = null,
    val listName: String? = null,
    val emoji: String? = null,
    val category: String? = null,
) {
    public companion object {
        public fun create(
            itemName: String,
            quantity: Double,
            unit: String,
            purchasedAt: Instant,
            listName: String? = null,
            emoji: String? = null,
            category: String? = null,
        ): PurchaseRecord =
            PurchaseRecord(
                itemName = PurchaseHistory.key(itemName),
                quantity = quantity,
                unit = unit,
                purchasedAt = purchasedAt,
                listName = listName,
                emoji = emoji,
                category = category,
            )
    }
}

/** A remembered amount for an item. */
public data class AmountDefault(
    val quantity: Double,
    val unit: String,
)

/**
 * What purchase history suggests (iOS `PurchaseHistoryService`). Pure functions
 * over the stored rows; the repository supplies them.
 */
public object PurchaseHistory {
    /** Largest quantity a suggestion uses; beyond it a record is a typo or corrupt. */
    public const val MAX_QUANTITY: Double = 10_000.0

    /** How long an uncheck can still undo its check-off: check → uncheck → check counts once. */
    public val UNDO_WINDOW: Duration = Duration.ofHours(12)

    private const val EACH = "each"

    /** The matching key for an item name. */
    public fun key(name: String): String = name.lowercase().trim()

    /** The row to save when [item] goes from unchecked to checked on a grocery list. */
    public fun record(
        item: ListItem,
        listName: String,
        now: Instant = Instant.now(),
    ): PurchaseRecord =
        PurchaseRecord.create(
            itemName = item.name,
            quantity = usableQuantity(item.quantity) ?: 1.0,
            unit = item.unit,
            purchasedAt = now,
            listName = listName,
            emoji = item.emoji,
            category = item.category.raw,
        )

    /** The row to delete when [item] is unchecked again: its newest check-off in the last 12 hours, if any. */
    public fun recordToUndo(
        item: ListItem,
        records: List<PurchaseRecord>,
        now: Instant = Instant.now(),
    ): PurchaseRecord? {
        val name = key(item.name)
        val cutoff = now - UNDO_WINDOW
        return records.filter { it.itemName == name && it.purchasedAt >= cutoff && it.listName != null }.maxByOrNull { it.purchasedAt }
    }

    /** The most used unit after a single purchase; null for none or for "each" (the default anyway). */
    public fun suggestedUnit(
        name: String,
        records: List<PurchaseRecord>,
    ): String? = dominantUnit(history(name, records))?.first?.takeIf { it != EACH }

    /** The usual quantity in the usual unit once that unit has 3+ purchases; null when it's just 1 each. */
    public fun suggestedQuantity(
        name: String,
        records: List<PurchaseRecord>,
    ): AmountDefault? {
        val (unit, rows) = dominantUnit(history(name, records)) ?: return null
        if (rows.size < 3) return null
        val quantity = snapped(averageQuantity(rows) ?: return null)
        return AmountDefault(quantity, unit).takeUnless { it.quantity == 1.0 && it.unit == EACH }
    }

    /** Unit (from 1 purchase) and quantity (from 3 in that unit) together, for the quantity suggestion bar. */
    public fun resolvedDefaults(
        name: String,
        records: List<PurchaseRecord>,
    ): AmountDefault? {
        val (unit, rows) = dominantUnit(history(name, records)) ?: return null
        val quantity = if (rows.size >= 3) averageQuantity(rows)?.let(::snapped) ?: 1.0 else 1.0
        return AmountDefault(quantity, unit).takeUnless { it.quantity == 1.0 && it.unit == EACH }
    }

    /** A new item's amount: the remembered one when Smart Quantity Suggestions is on, else 1 each (iOS `defaultAmount`). */
    public fun defaultAmount(
        name: String,
        smartSuggestions: Boolean,
        records: List<PurchaseRecord>,
    ): AmountDefault {
        val remembered = resolvedDefaults(name, records)?.takeIf { smartSuggestions && it.quantity.isFinite() && it.quantity > 0 }
        return remembered?.copy(quantity = ServerBounds.quantity(remembered.quantity)) ?: AmountDefault(1.0, ItemUnit.EACH.raw)
    }

    /** A finite, positive, plausible quantity, else null. */
    public fun usableQuantity(quantity: Double): Double? = quantity.takeIf { it.isFinite() && it > 0 && it <= MAX_QUANTITY }

    /** Mean of the usable quantities: a NaN or huge synced quantity must never become a new item's default. */
    public fun averageQuantity(records: List<PurchaseRecord>): Double? =
        records.mapNotNull { usableQuantity(it.quantity) }.takeIf { it.isNotEmpty() }?.average()

    /**
     * Up to [limit] most purchased names; none until there are 5 check-offs
     * (not enough history for personal chips). Ties go to the name first in
     * alphabetical order (iOS leaves them in dictionary order).
     */
    public fun frequentItems(
        records: List<PurchaseRecord>,
        limit: Int = 8,
    ): List<String> {
        val checkOffs = records.filter { it.listName != null }
        if (checkOffs.size < 5) return emptyList()
        return mostCommon(checkOffs).take(limit).map { it.first }
    }

    /**
     * "You usually buy…": names checked off at least twice in the last
     * [lookbackDays] days that aren't in [currentItems]; at most five.
     */
    public fun suggestedItems(
        currentItems: Set<String>,
        records: List<PurchaseRecord>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        lookbackDays: Long = 56,
    ): List<String> {
        val cutoff = now.atZone(zone).minusDays(lookbackDays).toInstant()
        val current = currentItems.map(::key).toSet()
        return mostCommon(records.filter { it.purchasedAt >= cutoff && it.listName != null })
            .filter { (name, count) -> count >= 2 && name !in current }
            .take(5)
            .map { it.first }
    }

    /** iOS `ShakeSuggestion.commonlyForgotten`: the shake sheet's list without purchase history. */
    public val commonlyForgotten: List<Triple<String, String, AisleCategory>> by lazy {
        listOf("Butter", "Salt", "Toilet Paper", "Sponges", "Bin Bags", "Olive Oil", "Garlic", "Onions", "Eggs", "Milk").map { name ->
            val match = ItemCatalog.exactMatch(name)
            Triple(name, match?.emoji ?: "📦", match?.category ?: AisleCategory.OTHER)
        }
    }

    /** A name as a suggestion chip shows it: first letter capitalised. */
    public fun displayName(key: String): String = key.replaceFirstChar { it.uppercase() }

    private fun history(
        name: String,
        records: List<PurchaseRecord>,
    ): List<PurchaseRecord> {
        val normalized = key(name)
        if (normalized.isEmpty()) return emptyList()
        return records.filter { it.itemName == normalized && it.listName != null }
    }

    /** Snap to the nearest half, never below a half. */
    private fun snapped(average: Double): Double = maxOf(Math.round(average * 2) / 2.0, 0.5)

    /**
     * The unit used most, with its rows (quantities only mean something within a
     * unit). Ties go to the most recently used unit, then the unit name, so every
     * caller picks the same one.
     */
    private fun dominantUnit(records: List<PurchaseRecord>): Pair<String, List<PurchaseRecord>>? =
        records
            .groupBy { it.unit }
            .entries
            .sortedWith(
                compareByDescending<Map.Entry<String, List<PurchaseRecord>>> { it.value.size }
                    .thenByDescending { group -> group.value.maxOf { it.purchasedAt } }
                    .thenBy { it.key },
            ).firstOrNull()
            ?.let { it.key to it.value }

    private fun mostCommon(records: List<PurchaseRecord>): List<Pair<String, Int>> =
        records
            .groupingBy { it.itemName }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }
}

/** Items often on the same receipt as another (iOS `AnalyticsService.frequentlyBoughtTogether`). */
public object BoughtTogether {
    public data class Suggestion(
        val name: String,
        val normalizedName: String,
        val emoji: String,
        val count: Int,
        /** Share of the receipts with the target that also have this item (0–1). */
        val rate: Double,
    )

    /**
     * Items most often bought with [targetKey] on receipts from the last
     * [lookbackDays] days, seen together at least [minCoOccurrences] times; the
     * first-seen printed name and emoji represent each product. Ties go to the
     * product key in alphabetical order. Only purchase lines count.
     */
    public fun suggestions(
        targetKey: String,
        receipts: List<Receipt>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        limit: Int = 8,
        lookbackDays: Long = 365,
        minCoOccurrences: Int = 2,
    ): List<Suggestion> {
        val start = now.atZone(zone).minusDays(lookbackDays).toInstant()
        val baskets =
            receipts
                .filter { it.receiptDate >= start && it.receiptDate < now }
                .sortedByDescending { it.receiptDate }
                .map { receipt -> receipt.items.filter { it.isPurchaseLine } }
                .filter { lines -> lines.any { it.normalizedName == targetKey } }
        if (baskets.isEmpty()) return emptyList()

        val seen = LinkedHashMap<String, Triple<String, String, Int>>()
        for (lines in baskets) {
            for (item in lines) {
                if (item.normalizedName == targetKey) continue
                val (name, emoji, count) = seen[item.normalizedName] ?: Triple(item.name, item.emoji, 0)
                seen[item.normalizedName] = Triple(name, emoji, count + 1)
            }
        }
        return seen.entries
            .filter { it.value.third >= minCoOccurrences }
            .sortedWith(compareByDescending<Map.Entry<String, Triple<String, String, Int>>> { it.value.third }.thenBy { it.key })
            .take(limit)
            .map { (key, value) -> Suggestion(value.first, key, value.second, value.third, value.third.toDouble() / baskets.size) }
    }

    /** The list screen's offer after adding [itemName]: grocery lists only, nothing already on the list, at most five. */
    public fun afterAdding(
        itemName: String,
        listNames: List<String>,
        receipts: List<Receipt>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Suggestion> {
        val onList = listNames.map(ProductName::canonical).toSet()
        return suggestions(ProductName.canonical(itemName), receipts, now, zone, limit = 5).filter { it.normalizedName !in onList }
    }
}
