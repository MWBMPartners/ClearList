package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.AisleCategory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.util.UUID

/** A product found by barcode (iOS `BarcodeProductResult`). */
public data class BarcodeProduct(
    val name: String,
    val emoji: String,
    val category: AisleCategory,
)

/** Why a barcode gave no product (iOS `BarcodeScanError`), with the wording shown. */
public enum class BarcodeScanError(
    public val message: String,
) {
    PRODUCT_NOT_FOUND("Product not found. Try adding it by name instead."),
    NETWORK_ERROR("Network error. Check your connection and try again."),
}

/** Reading an Open Food Facts product reply (iOS `BarcodeScannerService`). Fields are type-checked: the reply is outside data. */
public object BarcodeProducts {
    /** The product, or [BarcodeScanError.PRODUCT_NOT_FOUND] for anything that isn't a found product with a name. */
    public fun fromResponse(body: String): Result<BarcodeProduct> {
        val notFound = Result.failure<BarcodeProduct>(BarcodeLookupException(BarcodeScanError.PRODUCT_NOT_FOUND))
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return notFound
        if (!isOne(root["status"])) return notFound
        val product = root["product"] as? JsonObject ?: return notFound

        fun name(key: String) =
            (product[key] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.ifEmpty { null }
        // English first; Open Food Facts often sends an empty English name beside a real generic one.
        val rawName = name("product_name_en") ?: name("product_name") ?: return notFound
        val tags =
            (product["categories_tags"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)
                    ?.takeIf { p ->
                        p.isString
                    }?.content
            }
        // Open Food Facts' category wins; the catalog fills in the emoji and any missing aisle.
        val (emoji, category) = ItemEmoji.resolve(rawName, null, null, categoryFromOffTags(tags))
        return Result.success(BarcodeProduct(rawName, emoji, category))
    }

    /** iOS reads `status` as an `NSNumber`'s `intValue`: any number that truncates to 1, or `true`. */
    private fun isOne(element: kotlinx.serialization.json.JsonElement?): Boolean {
        val primitive = element as? JsonPrimitive ?: return false
        if (primitive.isString) return false
        primitive.booleanOrNull?.let { return it }
        val number = primitive.doubleOrNull ?: return false
        return number.isFinite() && number.toLong() == 1L
    }

    /** The aisle Open Food Facts' `categories_tags` suggest (e.g. "en:dairy-products"); null when none is recognised. */
    public fun categoryFromOffTags(tags: List<String>): AisleCategory? {
        val flat = tags.joinToString(" ").lowercase()

        fun any(vararg words: String) = words.any { it in flat }
        return when {
            any("vegetable", "fresh-produce", "fruit") -> AisleCategory.PRODUCE
            any("meat", "fish", "seafood", "poultry") -> AisleCategory.MEAT_SEAFOOD
            any("dairy", "milk", "cheese", "yogurt", "butter") -> AisleCategory.DAIRY
            any("bread", "bakery", "pastry", "cake") -> AisleCategory.BAKERY
            any("frozen") -> AisleCategory.FROZEN
            any("beverage", "drink", "water", "juice", "soft-drink") -> AisleCategory.BEVERAGES
            any("snack", "chip", "biscuit", "chocolate", "crisp") -> AisleCategory.SNACKS
            any("canned", "pasta", "rice", "sauce", "condiment", "spice") -> AisleCategory.CANNED_PANTRY
            any("household", "cleaning", "laundry") -> AisleCategory.CLEANING
            any("health", "supplement", "pharmacy", "vitamin") -> AisleCategory.HEALTH_PHARMACY
            else -> null
        }
    }
}

/** A failed barcode lookup. */
public class BarcodeLookupException(
    public val reason: BarcodeScanError,
) : Exception(reason.message),
    LocalizedError

/** Splitting spoken or shared text into item names (iOS `ItemNameSplitting`, used by voice input and shares). */
public object ItemNameSplitting {
    private val joiners = icu("""\s+(?:and|also)\s+""", ignoreCase = true)
    private val separators = Regex("[,;\n\r]")

    /** "milk and eggs, bread; also butter" → milk, eggs, bread, butter. */
    public fun names(text: String): List<String> =
        joiners
            .replace(text, ",")
            .split(separators)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}

/** Telling a paste from typing in the add bar (iOS `AddBarPaste`). */
public object AddBarPaste {
    private val newlines = Regex("[\n\u000B\u000C\r\u0085\u2028\u2029]")

    /**
     * A whole https link pasted into an empty add bar (it grew by more than one character), else null (iOS
     * `AddBarPaste.link`, UtilitiesLinkURL.swift:241-248). Checked before [items], so a URL with commas is never split
     * into a bulk paste.
     */
    public fun link(
        old: String,
        new: String,
    ): String? {
        if (LinkUrl.trimmed(old).isNotEmpty() || new.graphemeCount() - old.graphemeCount() <= 1) return null
        return LinkUrl.pastedLink(new)
    }

    /**
     * The pasted item names (two or more lines, else three or more
     * comma-separated parts), or null when the change from [old] to [new]
     * looks like typing: one character at a time, or a predicted word.
     */
    public fun items(
        old: String,
        new: String,
    ): List<String>? {
        if (new.graphemeCount() - old.graphemeCount() <= 1) return null
        val trimmed = SwiftText.trimmedOfSpaces(new)
        val lines = parts(trimmed, newlines)
        if (lines.size >= 2) return if (lineBreaks(new) > lineBreaks(old)) lines else null
        val commaParts = parts(trimmed, Regex(","))
        if (commaParts.size < 3 || new.count { it == ',' } <= old.count { it == ',' }) return null
        return commaParts
    }

    private fun parts(
        text: String,
        separator: Regex,
    ) = text.split(separator).map { it.trim() }.filter { it.isNotEmpty() }

    private fun lineBreaks(text: String) = newlines.findAll(text).count()
}

/** A basket of items whose combined price is tracked over time (iOS `TrackedBasket`). */
public data class TrackedBasket(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    val emoji: String = DEFAULT_EMOJI,
    val createdAt: Instant = Instant.now(),
    val items: List<TrackedBasketItem> = emptyList(),
) {
    public companion object {
        /** A new basket's emoji (iOS `emoji: String = "🛒"`). */
        public const val DEFAULT_EMOJI: String = "🛒"

        /** The name the Weekly Essentials template gives a basket (iOS `loadWeeklyEssentials`). */
        public const val WEEKLY_ESSENTIALS_NAME: String = "Weekly Essentials"

        /** The "Weekly Essentials" starter basket. */
        public val weeklyEssentials: List<Pair<String, String>> =
            listOf(
                "milk" to "🥛",
                "bread" to "🍞",
                "eggs" to "🥚",
                "butter" to "🧈",
                "chicken" to "🍗",
                "rice" to "🍚",
                "pasta" to "🍝",
                "bananas" to "🍌",
                "onions" to "🧅",
                "potatoes" to "🥔",
            )
    }
}

/** One product in a tracked basket, by product key (iOS `TrackedBasketItem`). */
public data class TrackedBasketItem(
    val id: UUID = UUID.randomUUID(),
    val normalizedItemName: String,
    val displayName: String,
    val emoji: String = "📦",
)

/** The basket tracker screen's figures (iOS `BasketTrackerView`). */
public object BasketTracker {
    /** [items] plus [name] keyed by product, unless that product is already in. */
    public fun adding(
        items: List<TrackedBasketItem>,
        name: String,
        emoji: String,
    ): List<TrackedBasketItem> {
        val key = ProductName.canonical(name)
        return if (items.any { it.normalizedItemName == key }) {
            items
        } else {
            items +
                TrackedBasketItem(normalizedItemName = key, displayName = name, emoji = emoji)
        }
    }

    /** The basket at today's prices: the newest price of each product that has one; null when none has. */
    public fun latestCost(
        basket: TrackedBasket,
        latestPrices: Map<String, BasketCost.LatestPrice>,
    ): Double? =
        basket.items
            .map {
                it.normalizedItemName
            }.toSet()
            .mapNotNull { latestPrices[it]?.price }
            .takeIf { it.isNotEmpty() }
            ?.let(CurrencyFormat::sum)

    /** Product keys bought before, each once with the first emoji seen, for the "add from receipts" search. */
    public fun receiptItemNames(receipts: List<Receipt>): List<Pair<String, String>> {
        val seen = HashSet<String>()
        return receipts.flatMap { it.items }.filter { seen.add(it.normalizedName) }.map { it.normalizedName to it.emoji }
    }

    public fun searchReceiptItems(
        query: String,
        names: List<Pair<String, String>>,
    ): List<Pair<String, String>> {
        val lowered = query.lowercase()
        return names.filter { lowered in it.first }
    }

    /** The basket's cost over time from receipts oldest first, like for like (see [BasketCost.series]). */
    public fun costOverTime(
        basket: TrackedBasket,
        receiptsOldestFirst: List<Receipt>,
    ): List<BasketCost.Point> {
        val names = basket.items.map { it.normalizedItemName }.toSet()
        if (names.isEmpty()) return emptyList()
        val observations =
            receiptsOldestFirst.map { receipt ->
                BasketCost.Observation(
                    receipt.receiptDate,
                    receipt.items.filter { it.isPurchaseLine }.map {
                        it.normalizedName to
                            it.unitPrice
                    },
                )
            }
        return BasketCost.series(observations, names)
    }

    public data class ItemChange(
        val name: String,
        val emoji: String,
        val change: Double,
    )

    /** Each basket product's average price change between the older and newer half of [receiptsOldestFirst]. */
    public fun itemPriceChanges(
        basket: TrackedBasket,
        receiptsOldestFirst: List<Receipt>,
    ): List<ItemChange> {
        val oldest = receiptsOldestFirst.firstOrNull()?.receiptDate ?: return emptyList()
        val newest = receiptsOldestFirst.last().receiptDate
        val midpoint =
            oldest.plusNanos(
                java.time.Duration
                    .between(oldest, newest)
                    .toNanos() / 2,
            )
        val names = basket.items.map { it.normalizedItemName }.toSet()
        val emojis = basket.items.reversed().associate { it.normalizedItemName to it.emoji }
        val older = HashMap<String, MutableList<Double>>()
        val newer = HashMap<String, MutableList<Double>>()
        for (receipt in receiptsOldestFirst) {
            val half = if (receipt.receiptDate < midpoint) older else newer
            receipt.items.filter { it.isPurchaseLine && it.normalizedName in names }.forEach {
                half.getOrPut(it.normalizedName) { mutableListOf() } +=
                    it.unitPrice
            }
        }
        return names.sorted().mapNotNull { name ->
            val old = older[name]?.average() ?: return@mapNotNull null
            val new = newer[name]?.average() ?: return@mapNotNull null
            if (old <= 0) null else ItemChange(name, emojis[name] ?: "📦", (new - old) / old * 100)
        }
    }

    /** The highlights card: the biggest rise and the best saving, each only when there is one. */
    public fun highlights(changes: List<ItemChange>): Pair<ItemChange?, ItemChange?> {
        val biggest = changes.maxByOrNull { it.change }?.takeIf { it.change > 0 }
        val best = changes.minByOrNull { it.change }?.takeIf { it.change < 0 }
        return biggest to best
    }

    /** "+12%" or "-8%", as the highlights card prints a change. */
    public fun percentText(change: Double): String = (if (change > 0) "+" else "") + CsvExport.printf(change, 0) + "%"
}
