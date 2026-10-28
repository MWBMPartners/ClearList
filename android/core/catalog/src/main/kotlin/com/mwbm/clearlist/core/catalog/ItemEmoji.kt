package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import java.util.concurrent.ConcurrentHashMap

/**
 * Which emoji an item shows: only one a person chose. Items no longer get an
 * emoji by themselves; those the app used to add (from its catalog, a
 * suggestion chip, or its 📦 placeholder) are hidden rather than rewritten, so
 * nothing changes in anyone's synced data. Port of iOS `ItemEmoji` and the pure
 * parts of `CustomEmojiService` (`ServicesCustomEmojiService.swift`).
 */
public object ItemEmoji {
    private val automaticCache = ConcurrentHashMap<String, Set<String>>()

    /**
     * The emoji to draw for an item, or null. [remembered] maps lowercased item
     * names to the emoji the user chose (iOS `RememberedEmoji`).
     */
    public fun shown(
        emoji: String,
        name: String,
        remembered: Map<String, String>,
    ): String? {
        if (emoji.isEmpty()) return null
        val key = ItemCatalog.key(name)
        if (remembered[key] == emoji) return emoji
        return if (emoji in automatic(key)) null else emoji
    }

    /** The emoji the app would once have given an item called [key] by itself. */
    public fun automatic(key: String): Set<String> =
        automaticCache.getOrPut(key) {
            buildSet {
                add("📦")
                add("📝")
                ItemCatalog.bestMatch(key)?.let { add(it.emoji) }
                ItemCatalog.exactMatch(key)?.let { add(it.emoji) }
                suggestionEmoji[key]?.let { add(it) }
            }
        }

    /**
     * Emoji and aisle for a new list item: only an emoji the user chose for this
     * name before ([custom]; "" otherwise), and the caller's aisle else the catalog's.
     */
    public fun listItemStyle(
        name: String,
        custom: String?,
        category: AisleCategory? = null,
    ): Pair<String, AisleCategory> = (custom ?: "") to (category ?: ItemCatalog.bestMatch(name)?.category ?: AisleCategory.OTHER)

    /**
     * Emoji and aisle for an item name. Emoji precedence: the user's saved choice
     * ([custom]), then the caller's [suggested] emoji, then the catalog, then 📦.
     */
    public fun resolve(
        name: String,
        custom: String?,
        suggested: String? = null,
        category: AisleCategory? = null,
    ): Pair<String, AisleCategory> {
        val chosen = custom ?: suggested
        if (chosen != null && category != null) return chosen to category
        val match = ItemCatalog.bestMatch(name)
        return (chosen ?: match?.emoji ?: "📦") to (category ?: match?.category ?: AisleCategory.OTHER)
    }

    /** Every suggestion chip's emoji, by lowercased name. */
    private val suggestionEmoji: Map<String, String> by lazy {
        buildMap { ListType.entries.forEach { type -> SuggestionBank.items(type).forEach { put(ItemCatalog.key(it.name), it.emoji) } } }
    }
}
