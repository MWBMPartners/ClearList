package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.LearnedItem
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.UUID

/** An emoji the user chose for an item name (iOS `CustomEmojiMapping`). Keyed by the lowercased, trimmed name. */
public data class CustomEmojiMapping(
    val id: UUID = UUID.randomUUID(),
    val itemName: String,
    val emoji: String,
    val updatedAt: Instant = Instant.now(),
)

/**
 * The user's own emoji per item name (iOS `CustomEmojiService` and
 * `RememberedEmoji`). The app never picks an emoji itself: a new item gets one
 * only when the user chose it for that name before.
 */
public object EmojiMemory {
    public fun key(name: String): String = ItemCatalog.key(name)

    /** Emoji by key from the stored mappings (one row per key; the first wins if a sync left two). */
    public fun remembered(mappings: List<CustomEmojiMapping>): Map<String, String> {
        val byKey = LinkedHashMap<String, String>()
        mappings.forEach { byKey.putIfAbsent(it.itemName, it.emoji) }
        return byKey
    }

    public fun customEmoji(
        name: String,
        remembered: Map<String, String>,
    ): String? = key(name).takeIf { it.isNotEmpty() }?.let(remembered::get)

    /** The mappings after saving [emoji] for [itemName]: the one row for that name updated, else a new one. Unchanged for a blank name. */
    public fun saving(
        mappings: List<CustomEmojiMapping>,
        itemName: String,
        emoji: String,
        now: Instant = Instant.now(),
    ): List<CustomEmojiMapping> {
        val key = key(itemName)
        if (key.isEmpty()) return mappings
        val existing =
            mappings.firstOrNull { it.itemName == key }
                ?: return mappings + CustomEmojiMapping(itemName = key, emoji = emoji, updatedAt = now)
        return mappings.map { if (it.id == existing.id) it.copy(emoji = emoji, updatedAt = now) else it }
    }

    /** The mappings with every row for [itemName] removed (the user cleared the emoji). */
    public fun removing(
        mappings: List<CustomEmojiMapping>,
        itemName: String,
    ): List<CustomEmojiMapping> {
        val key = key(itemName)
        return if (key.isEmpty()) mappings else mappings.filter { it.itemName != key }
    }

    /** A new list item's emoji (only the user's own for the name, else none) and aisle (the caller's, else the catalog's). */
    public fun listItemStyle(
        name: String,
        remembered: Map<String, String>,
        category: AisleCategory? = null,
    ): Pair<String, AisleCategory> = ItemEmoji.listItemStyle(name, customEmoji(name, remembered), category)

    /** Emoji and aisle: the user's emoji, else [suggested], else the catalog's, else 📦. */
    public fun resolve(
        name: String,
        remembered: Map<String, String>,
        suggested: String? = null,
        category: AisleCategory? = null,
    ): Pair<String, AisleCategory> = ItemEmoji.resolve(name, customEmoji(name, remembered), suggested, category)

    /** A recipe ingredient's emoji (only the user's own for its name) and aisle (the recipe's when known, else the catalog's for its generic name). */
    public fun recipeItemStyle(
        name: String,
        normalizedName: String,
        groceryCategory: String?,
        remembered: Map<String, String>,
    ): Pair<String, AisleCategory> {
        val category = AisleCategory.fromRaw(groceryCategory) ?: ItemCatalog.bestMatch(normalizedName)?.category ?: AisleCategory.OTHER
        return customEmoji(name, remembered).orEmpty() to category
    }
}

/** An item the user typed that the suggestion bank doesn't know, learned per list type for "Your Items" (iOS `UserCustomItem`). */
public data class UserCustomItem(
    override val id: String = UUID.randomUUID().toString(),
    override val name: String,
    override val emoji: String = "📦",
    override val category: AisleCategory = AisleCategory.OTHER,
    override val listType: ListType = ListType.GENERAL,
    override val useCount: Int = 1,
    val lastUsedAt: Instant = Instant.now(),
    val createdAt: Instant = Instant.now(),
) : LearnedItem {
    public companion object {
        private fun saturatingIncrement(count: Int): Int = if (count < Int.MAX_VALUE) count + 1 else count

        /** The learned items for [listType], most used first. */
        public fun forListType(
            items: List<UserCustomItem>,
            listType: ListType,
        ): List<UserCustomItem> = items.filter { it.listType == listType }.sortedByDescending { it.useCount }

        /** The learned item with this name, ignoring case, for [listType]. */
        public fun named(
            name: String,
            listType: ListType,
            items: List<UserCustomItem>,
        ): UserCustomItem? = items.firstOrNull { it.listType == listType && it.name.lowercase() == name.lowercase() }

        /**
         * Remembering a typed item so it can come back as a chip: the existing
         * entry bumped (never past `Int.MAX_VALUE`) or a new one. Null when
         * there's nothing to learn: a blank name or one the bank already has.
         */
        public fun learn(
            name: String,
            emoji: String,
            category: AisleCategory,
            listType: ListType,
            items: List<UserCustomItem>,
            now: Instant = Instant.now(),
        ): UserCustomItem? {
            val trimmed = name.trim()
            if (trimmed.isEmpty() || SuggestionBank.contains(trimmed, listType)) return null
            val existing = named(trimmed, listType, items)
            return existing?.copy(
                useCount = saturatingIncrement(existing.useCount),
                lastUsedAt = now,
            )
                ?: UserCustomItem(
                    name = trimmed,
                    emoji = emoji,
                    category = category,
                    listType = listType,
                    lastUsedAt = now,
                    createdAt = now,
                )
        }
    }
}

/** The list screen's add rules (iOS `ListDetailView.insertItem`, `addItem`, `addOrIncrement`, `incrementTarget`). */
public object ListAdd {
    /** The item a chip or More tap bumps instead of adding a duplicate: one still to get with the same name. A collected one is left alone. */
    public fun incrementTarget(
        name: String,
        items: List<ListItem>,
    ): ListItem? {
        val key = name.trim().lowercase()
        return items.firstOrNull { !it.isChecked && it.name.trim().lowercase() == key }
    }

    /** [existing] with one more, within the server's bounds. */
    public fun bumped(existing: ListItem): ListItem = existing.copy(quantity = ServerBounds.quantity(existing.quantity + 1))

    /** Ticking records purchases on everyday grocery lists only (ticking a template's item is editing it, not shopping). */
    public fun recordsPurchases(list: ClearList): Boolean = list.listType == ListType.GROCERY && !list.isTemplate

    /**
     * A new item for [list], or null when the name is blank or the list is
     * view-only: the user's own emoji for the name, the given aisle else the
     * catalog's, the given amount else the remembered one (with Smart Quantity
     * Suggestions on), placed last, and given to [person] when the list is
     * filtered to them.
     */
    public fun newItem(
        rawName: String,
        list: ClearList,
        items: List<ListItem>,
        remembered: Map<String, String>,
        history: List<PurchaseRecord>,
        smartSuggestions: Boolean,
        category: AisleCategory? = null,
        amount: AmountDefault? = null,
        person: AssignablePerson? = null,
        now: Instant = Instant.now(),
    ): ListItem? {
        val name = rawName.trim()
        if (name.isEmpty() || list.isSharedViewer) return null
        val (emoji, aisle) = EmojiMemory.listItemStyle(name, remembered, category)
        val quantity = amount ?: PurchaseHistory.defaultAmount(name, smartSuggestions, history)
        val item =
            ListItem(
                name = name,
                emoji = emoji,
                quantity = quantity.quantity,
                unit = quantity.unit,
                category = aisle,
                sortOrder = ListDetail.nextSortOrder(items),
                createdAt = now,
            )
        return if (person != null) item.assigned(person) else item
    }
}

/** Lines read from a photo of a handwritten or printed list (iOS `OCRScanSheet.parseItems`). */
public object ScannedListLines {
    public data class Line(
        val name: String,
        val emoji: String,
    )

    private val bullets = setOf("-", "•", "–", "—", "*", "✓", "☑", "☐", "□", "✗", "·", "◦", "▪")

    /** Each line once (ignoring case), bullets and numbering removed, first letter capitalised; headers ("PRODUCE") and odd lengths skipped. */
    public fun parse(
        lines: List<String>,
        remembered: Map<String, String>,
    ): List<Line> {
        val seen = HashSet<String>()
        return lines.mapNotNull { raw ->
            val cleaned = clean(raw)
            val length = cleaned.graphemeCount()
            if (length !in 2..80) return@mapNotNull null
            if (cleaned.count { it.isLetter() } > 1 && cleaned == cleaned.uppercase() && length <= 20) return@mapNotNull null
            if (!seen.add(cleaned.lowercase())) return@mapNotNull null
            Line(cleaned, EmojiMemory.customEmoji(cleaned, remembered).orEmpty())
        }
    }

    private fun clean(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return s
        val first = s.substring(0, s.offsetByCodePoints(0, 1))
        if (first in bullets) {
            s = s.substring(first.length).trim()
        } else if (s[0].isDigit()) {
            // "1. ", "2) ", "3: " numbering.
            val afterDigits = s.dropWhile { it.isDigit() }
            if (afterDigits.isNotEmpty() && afterDigits[0] in ".):") s = afterDigits.drop(1).trim()
        }
        if (s.isEmpty()) return s
        return s.substring(0, s.offsetByCodePoints(0, 1)).uppercase() + s.substring(s.offsetByCodePoints(0, 1))
    }
}
