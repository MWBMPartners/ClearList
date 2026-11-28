package com.mwbm.clearlist.core.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** iOS `Cycle2ListDetailTests.exactIndexAgreesWithTheRankedSearch` (ClearlistTests/Cycle2ListDetailTests.swift:50): the exact-name index never disagrees with the ranked search. */
class ItemCatalogPortTest {
    @Test
    fun exactIndexAgreesWithTheRankedSearch() {
        val queries =
            listOf(
                "pepper",
                "Pepper",
                "oil",
                "pants",
                "Milk",
                "eggs",
                "egg",
                "Chips",
                "crisps",
                "champagne",
                "carrot",
                "bana",
                "chick",
                "toothp",
                "Vacuum",
                "wine",
                "tea",
                "Soft Drinks",
            )
        for (query in queries) {
            val ranked = ItemCatalog.suggestions(query, limit = 1).firstOrNull()
            val best = ItemCatalog.bestMatch(query)
            assertEquals(ranked?.emoji, best?.emoji, query)
            assertEquals(ranked?.category, best?.category, query)
        }
        // Below the prefix threshold only exact matches count.
        assertNull(ItemCatalog.bestMatch("Car"))
        assertTrue(ItemCatalog.suggestions("Car").isNotEmpty())
    }
}
