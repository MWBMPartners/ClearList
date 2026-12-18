package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.catalog.SuggestionBankItem
import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.catalog.graphemePrefix
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The list screen's add panel and Quick Add strip (iOS `AddItemPanel`, `ListDetailView.visibleChips` and the chip
 * pool its `.task` builds, ViewsListDetailView.swift:268-281, 463-484, 2104-2299): what typing shows, the chips, the
 * receipt names, frequently bought together and Bulk Add's rows.
 */
public object AddPanel {
    /** The chips the screen loads once, best first (iOS `limit: 20`). */
    public const val CHIP_POOL_SIZE: Int = 20

    /** How many of them the strip shows at once (iOS `visibleChips`' `prefix(8)`). */
    public const val VISIBLE_CHIPS: Int = 8

    /** Purchase-history favourites read for the pool (iOS `frequentItems(limit: 20)`). */
    public const val FREQUENT_ITEMS: Int = 20

    /** A tapped chip shows its tick this long, then retires for the rest of the screen's life. */
    public val CHIP_RETIRE_DELAY: Duration = 750.milliseconds

    /** Typing pauses this long before the stores are asked for a usual amount. */
    public val LOOKUP_DELAY: Duration = 300.milliseconds

    /** Then this much longer before receipt names are looked up. */
    public val RECEIPT_VARIANTS_DELAY: Duration = 100.milliseconds

    /** Receipt names are offered from this many characters, on grocery lists. */
    public const val RECEIPT_VARIANTS_MIN_LENGTH: Int = 3

    /** Receipt lines read per lookup (iOS `fetchLimit = 60`). */
    public const val RECEIPT_VARIANTS_FETCH_LIMIT: Int = 60

    /** Receipt names offered at most. */
    public const val RECEIPT_VARIANTS: Int = 5

    /** How far back frequently bought together looks (iOS `lookbackDays: 365`). */
    public const val BOUGHT_TOGETHER_LOOKBACK_DAYS: Long = 365

    /** Swift's `trimmingCharacters(in: .whitespaces)`: spaces and tabs, but not line breaks. */
    public fun trimmedWhitespace(text: String): String = SwiftText.trimmedOfSpaces(text)

    /** The lowercased names on a list, which no chip repeats. */
    public fun namesOnList(items: List<ListItem>): Set<String> = items.mapTo(HashSet()) { it.name.lowercase() }

    /**
     * The chip pool (iOS `SuggestionBankService.chips` as the screen's `.task` calls it): items learned twice or
     * more, then on grocery lists the most bought names not on the list, then this [month]'s seasonal items, then
     * the bank, none of them on the list, at most [CHIP_POOL_SIZE]. A packing list's forecast items ([seasonalOverride],
     * `PackingWeather.suggestions`) stand in for the month's seasonal ones (ViewsListDetailView.swift:`rebuildChips(override:)`).
     */
    public fun chipPool(
        listType: ListType,
        items: List<ListItem>,
        learned: List<UserCustomItem>,
        history: List<PurchaseRecord>,
        month: Int,
        seasonalOverride: List<SuggestionBankItem>? = null,
    ): List<QuickAddChip> {
        val onList = namesOnList(items)
        val frequent =
            if (listType == ListType.GROCERY) {
                PurchaseHistory.frequentItems(history, FREQUENT_ITEMS).filter { it !in onList }
            } else {
                emptyList()
            }
        return SuggestionBank.chips(listType, onList, learned, frequent, month, CHIP_POOL_SIZE, seasonalOverride)
    }

    /**
     * The chips the strip shows (iOS `visibleChips`): the first [VISIBLE_CHIPS] of [pool] whose name isn't on the
     * list now nor retired on this screen ([used], lowercased), so it follows items added any way.
     */
    public fun visibleChips(
        pool: List<QuickAddChip>,
        items: List<ListItem>,
        used: Set<String>,
    ): List<QuickAddChip> {
        val onList = namesOnList(items)
        return pool
            .filter {
                val name = it.name.lowercase()
                name !in onList && name !in used
            }.take(VISIBLE_CHIPS)
    }

    /** What the panel shows for the text typed so far (iOS `textChanged`), before any store is asked. */
    public data class Typing(
        /** The text without its leading and trailing spaces: what lookups use. */
        val term: String,
        /** Autocomplete: up to five catalog items, best first. */
        val suggestions: List<ItemCatalog.Suggestion>,
        /** The emoji the person chose for this name before, else "": it replaces the bar's plus. */
        val liveEmoji: String,
        /** Receipt names are looked up after the pause: grocery lists, three characters or more. */
        val wantsReceiptVariants: Boolean,
    )

    /** What [text] shows: null when it's blank (the strips and the emoji go). */
    public fun typing(
        text: String,
        listType: ListType,
        remembered: Map<String, String>,
    ): Typing? {
        val term = trimmedWhitespace(text)
        if (term.isEmpty()) return null
        // The emoji of the name without a typed amount: "2 milk" shows milk's (iOS `typedName`, F3 §1).
        val typedName = if (TypedAmount.applies(listType)) TypedAmount.parse(term)?.name else null
        return Typing(
            term = term,
            suggestions = ItemCatalog.suggestions(term),
            liveEmoji = EmojiMemory.customEmoji(typedName ?: term, remembered).orEmpty(),
            wantsReceiptVariants = listType == ListType.GROCERY && term.graphemeCount() >= RECEIPT_VARIANTS_MIN_LENGTH,
        )
    }

    /** The lowercased fragment receipt lines' product keys must contain (iOS `normalizedName.contains`). */
    public fun receiptVariantKey(term: String): String = trimmedWhitespace(term.lowercase())

    /**
     * Receipt names for [term] (iOS `fetchReceiptVariants`): from [lines], the receipt lines whose product key
     * contains it, each printed name once ignoring case, not the text typed itself, at most [RECEIPT_VARIANTS].
     * "lamb" offers "Lamb Mince 500g" and "300g Lamb Leg Steaks".
     */
    public fun receiptVariants(
        term: String,
        lines: List<ReceiptItem>,
    ): List<String> {
        val key = receiptVariantKey(term)
        if (key.graphemeCount() < RECEIPT_VARIANTS_MIN_LENGTH) return emptyList()
        val typed = term.lowercase()
        val seen = HashSet<String>()
        val result = mutableListOf<String>()
        for (line in lines) {
            if (key !in line.normalizedName) continue
            val display = trimmedWhitespace(line.name)
            val lower = display.lowercase()
            if (lower == typed || !seen.add(lower)) continue
            result += display
            if (result.size == RECEIPT_VARIANTS) break
        }
        return result
    }

    /** The usual amount as "You usually buy …" words it: "2 kg", or just "2" for each. */
    public fun quantityText(
        amount: AmountDefault,
        locale: Locale = Locale.getDefault(),
    ): String {
        val number = QuantityFormat.number(amount.quantity, locale)
        return if (amount.unit == ItemUnit.EACH.raw) number else "$number ${amount.unit}"
    }

    /** The More sheet's sections for [search] (iOS `filteredSections`): items whose name contains it, empty sections dropped. */
    public fun filteredSections(
        sections: List<SuggestionBank.Section>,
        search: String,
    ): List<SuggestionBank.Section> {
        val query = trimmedWhitespace(search.lowercase())
        if (query.isEmpty()) return sections
        return sections.mapNotNull { section ->
            section.items
                .filter { query in it.name.lowercase() }
                .takeIf { it.isNotEmpty() }
                ?.let { section.copy(items = it) }
        }
    }

    /** Items often bought with the one just added, offered above the add bar until the next is typed. */
    public data class BoughtTogetherOffer(
        /** The item they go with: "Often with Pasta:". */
        val sourceName: String,
        val items: List<BoughtTogether.Suggestion>,
    )

    /** After an add: the new item's suggestions when it has some, else the offer already showing (iOS keeps it). */
    public fun offerAfterAdding(
        current: BoughtTogetherOffer?,
        addedName: String,
        suggestions: List<BoughtTogether.Suggestion>,
    ): BoughtTogetherOffer? = if (suggestions.isEmpty()) current else BoughtTogetherOffer(addedName, suggestions)

    /** A chip from the offer was added: it leaves the offer, which goes once it's empty. */
    public fun offerWithout(
        current: BoughtTogetherOffer?,
        chosen: BoughtTogether.Suggestion,
    ): BoughtTogetherOffer? {
        val offer = current ?: return null
        val rest = offer.items.filter { it.normalizedName != chosen.normalizedName }
        return if (rest.isEmpty()) null else offer.copy(items = rest)
    }

    /** A Bulk Add row as the sheet prints it: the first letter capitalised (it adds the name as pasted). */
    public fun bulkDisplayName(name: String): String {
        val first = name.graphemePrefix(1)
        return first.uppercase() + name.substring(first.length)
    }
}
