package com.mwbm.clearlist.core.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS `EmojiBestMatchTests` (ViewsRuntimeTests.swift, IOS-E10): `bestMatch` for every tier of the ranking. */
class ItemCatalogRankingPortTest {
    private fun best(name: String): String? = ItemCatalog.bestMatch(name)?.let { "${it.emoji} ${it.category.raw}" }

    @Test
    fun eachTierAnswersAsItDid() {
        // Tier 0 and 1: an exact name, or an exact keyword, whatever the case and the spaces.
        assertEquals("🍎 produce", best("Apples"))
        assertEquals("🍎 produce", best("  APPLE "))
        // A name beats another entry's keyword of the same text, wherever the entries stand.
        assertEquals("🌶️ spicesCondiments", best("pepper"))
        assertEquals("🍗 meatSeafood", best("chicken breast"))
        assertEquals("🥛 dairy", best("sour cream"))
        // Tier 2: the first name prefix in the database's order (from four letters).
        assertEquals("🍎 produce", best("appl"))
        assertEquals("🍗 meatSeafood", best("chic"))
        assertEquals("🥛 dairy", best("crea"))
        assertEquals("🍋 produce", best("lemo"))
        // Tier 3: the first keyword prefix, when no name starts with it.
        assertEquals("🌽 produce", best("sweetc"))
        assertEquals("🫑 produce", best("caps"))
        assertEquals("🍤 meatSeafood", best("praw"))
        assertEquals("🧀 dairy", best("ched"))
        assertEquals("🥭 produce", best("mangoe"))
        // Nothing: too short to complete, empty, or unknown.
        for (none in listOf("app", "ap", "tin", "pan", "", "   ", "zzzzzz")) assertNull(best(none), none)
    }

    /**
     * Every name, keyword-free prefix and spelling of the catalog answers as the ranking written out (`suggestions` puts the
     * same entries in the same order; `exactMatch` is the exact tiers' lookup).
     */
    @Test
    fun everyPrefixOfEveryNameAnswersAsTheRankingSays() {
        var asked = 0
        for (name in ItemCatalog.itemNames) {
            val lowered = name.lowercase()
            for (length in 1..lowered.length) {
                for (query in listOf(lowered.take(length), name.take(length).uppercase(), " ${lowered.take(length)} ")) {
                    val key = ItemCatalog.key(query)
                    val expected =
                        ItemCatalog.exactMatch(query)
                            ?: if (key.length >= ItemCatalog.MINIMUM_PREFIX_LENGTH) {
                                ItemCatalog.suggestions(query, limit = 1).firstOrNull()?.let { ItemCatalog.Match(it.emoji, it.category) }
                            } else {
                                null
                            }
                    val found = ItemCatalog.bestMatch(query)
                    assertEquals(expected?.emoji, found?.emoji, query)
                    assertEquals(expected?.category, found?.category, query)
                    asked++
                }
            }
        }
        assertTrue(asked > 3_000)
    }
}
