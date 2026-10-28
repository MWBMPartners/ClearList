package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.AisleCategory

/**
 * The one item catalog: every known item name with its keywords, emoji and
 * aisle. Autocomplete, add paths, suggestion banks and receipts all resolve
 * through it. Port of iOS `EmojiMatchingService` (`ServicesEmojiService.swift`).
 */
public object ItemCatalog {
    public data class Entry(
        val name: String,
        val keywords: List<String>,
        val emoji: String,
        val category: AisleCategory,
    ) {
        /** Lowercased name. */
        val key: String = name.lowercase()
    }

    public data class Match(
        val emoji: String,
        val category: AisleCategory,
    )

    public data class Suggestion(
        val emoji: String,
        val name: String,
        val category: AisleCategory,
    )

    /**
     * Shortest name the best-match lookups complete by prefix. Shorter fragments
     * are usually words of their own ("car", "pan", "tin"), so below this length
     * only exact name or keyword matches count.
     */
    public const val MINIMUM_PREFIX_LENGTH: Int = 4

    public val entries: List<Entry> get() = itemCatalogEntries

    /** Every item name, in catalog order. */
    public val itemNames: List<String> get() = itemCatalogEntries.map { it.name }

    /** The lookup key for an item name (also the key of saved custom emoji). */
    public fun key(name: String): String = name.lowercase().trim()

    /** Up to [limit] autocomplete suggestions for the query, best first. */
    public fun suggestions(
        query: String,
        limit: Int = 5,
    ): List<Suggestion> =
        rankedMatches(key(query), minimumPrefixLength = 1).take(maxOf(0, limit)).map {
            Suggestion(it.emoji, it.name, it.category)
        }

    /**
     * Emoji and aisle of the best match: an exact name or keyword match, else
     * (from [MINIMUM_PREFIX_LENGTH] characters) the best prefix match.
     */
    public fun bestMatch(name: String): Match? {
        val key = key(name)
        val entry = exactIndex[key] ?: rankedMatches(key, MINIMUM_PREFIX_LENGTH).firstOrNull()
        return entry?.let { Match(it.emoji, it.category) }
    }

    /** Emoji and aisle of the entry a name matches exactly (name or keyword). */
    public fun exactMatch(name: String): Match? = exactIndex[key(name)]?.let { Match(it.emoji, it.category) }

    /** Exact name, exact keyword, name prefix, keyword prefix; catalog order breaks ties within a tier. */
    private fun rankedMatches(
        key: String,
        minimumPrefixLength: Int,
    ): List<Entry> {
        if (key.isEmpty()) return emptyList()
        val allowsPrefix = key.graphemeCount() >= minimumPrefixLength
        val tiers = List(4) { mutableListOf<Entry>() }
        for (entry in itemCatalogEntries) {
            when {
                entry.key == key -> tiers[0] += entry
                key in entry.keywords -> tiers[1] += entry
                allowsPrefix && entry.key.startsWith(key) -> tiers[2] += entry
                allowsPrefix && entry.keywords.any { it.startsWith(key) } -> tiers[3] += entry
            }
        }
        return tiers.flatten()
    }

    /** Exact lookups by key: a name beats a keyword, and earlier entries win ties. */
    private val exactIndex: Map<String, Entry> by lazy {
        val index = HashMap<String, Entry>()
        itemCatalogEntries.forEach { index.putIfAbsent(it.key, it) }
        itemCatalogEntries.forEach { entry -> entry.keywords.forEach { index.putIfAbsent(it, entry) } }
        index
    }
}
