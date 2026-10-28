package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS Cycle1ListDetailTests (emoji ranking, custom precedence) and Cycle2ListDetailTests (one catalog). */
class ItemCatalogTest {
    @Test
    fun `the catalog matches iOS in size`() {
        assertEquals(335, ItemCatalog.entries.size)
    }

    @Test
    fun `exact name beats an earlier keyword match`() {
        assertEquals(AisleCategory.SPICES_CONDIMENTS, ItemCatalog.bestMatch("Pepper")?.category)
        assertEquals("🌶️", ItemCatalog.bestMatch("pepper")?.emoji)
        assertEquals("Pepper", ItemCatalog.suggestions("Pepper").first().name)
    }

    @Test
    fun `short fragments do not complete to unrelated items`() {
        listOf("Pan", "Pen", "Tin", "Car").forEach { assertNull(ItemCatalog.bestMatch(it), it) }
    }

    @Test
    fun `short exact words still match`() {
        assertEquals("🍵", ItemCatalog.bestMatch("Tea")?.emoji)
        assertEquals(AisleCategory.DAIRY, ItemCatalog.bestMatch("egg")?.category)
        assertEquals(AisleCategory.MEAT_SEAFOOD, ItemCatalog.bestMatch("Ham")?.category)
    }

    @Test
    fun `prefixes complete once long enough`() {
        assertEquals("🥕", ItemCatalog.bestMatch("carr")?.emoji)
        assertEquals(AisleCategory.PRODUCE, ItemCatalog.bestMatch("Banan")?.category)
        assertEquals(AisleCategory.DAIRY, ItemCatalog.bestMatch("  milk \n")?.category)
        assertNull(ItemCatalog.bestMatch(""))
        assertNull(ItemCatalog.bestMatch("zzzz"))
    }

    @Test
    fun `autocomplete still offers prefixes for short input`() {
        assertTrue("Carrots" in ItemCatalog.suggestions("car").map { it.name })
        assertEquals(listOf("Pepper", "Bell Peppers"), ItemCatalog.suggestions("pepper").map { it.name })
        assertEquals("Pasta", ItemCatalog.suggestions("pa").first().name)
        assertEquals(emptyList(), ItemCatalog.suggestions("milk", limit = -1))
    }

    @Test
    fun `saved emoji beats suggestion and dictionary`() {
        assertEquals("🥛", ItemEmoji.resolve("Milk", custom = null).first)
        assertEquals("🧃", ItemEmoji.resolve("Milk", custom = null, suggested = "🧃").first)
        assertEquals("🐄", ItemEmoji.resolve("milk", custom = "🐄").first)
        assertEquals("🐄", ItemEmoji.resolve("MILK", custom = "🐄", suggested = "🧃").first)
        assertEquals("📦" to AisleCategory.OTHER, ItemEmoji.resolve("zzzz", custom = null))
    }

    @Test
    fun `every bank item comes from the catalog`() {
        ListType.entries.forEach { type ->
            val items = SuggestionBank.items(type) + (1..12).flatMap { SuggestionBank.seasonalItems(type, it) }
            items.forEach { item ->
                val match = ItemCatalog.exactMatch(item.name)
                assertNotNull(match, "${item.name} is missing from the catalog")
                assertEquals(match.emoji to match.category, item.emoji to item.category, item.name)
                assertEquals(item.category, ItemCatalog.bestMatch(item.name)?.category, item.name)
            }
        }
    }

    @Test
    fun `former conflicts resolve to the more specific aisle`() {
        assertEquals(AisleCategory.SPICES_CONDIMENTS, ItemCatalog.bestMatch("Olive Oil")?.category)
        assertEquals(AisleCategory.BEVERAGES, ItemCatalog.bestMatch("Champagne")?.category)
        assertEquals(AisleCategory.HEALTH_PHARMACY, SuggestionBank.items(ListType.PACKING).first { it.name == "Toothpaste" }.category)
        assertEquals(AisleCategory.BEVERAGES, SuggestionBank.items(ListType.GIFT).first { it.name == "Wine" }.category)
        assertEquals(AisleCategory.SNACKS, SuggestionBank.seasonalItems(ListType.GROCERY, 2).first { it.name == "Chocolate Box" }.category)
        assertEquals(AisleCategory.SNACKS, ItemCatalog.bestMatch("chocolate box")?.category)
        assertEquals(AisleCategory.OTHER, ItemCatalog.bestMatch("Chocolates")?.category)
        assertEquals(AisleCategory.BEVERAGES, ItemCatalog.bestMatch("soft drinks")?.category)
        assertEquals("🥧", ItemCatalog.bestMatch("Mince Pies")?.emoji)
    }

    @Test
    fun `only an emoji a person chose is shown`() {
        val remembered = mapOf("milk" to "🥛")
        assertNull(ItemEmoji.shown("", "Milk", emptyMap()))
        assertNull(ItemEmoji.shown("🥛", "Milk", emptyMap()), "the catalog's own emoji is hidden")
        assertNull(ItemEmoji.shown("📦", "Anything", emptyMap()), "the old placeholder is hidden")
        assertEquals("🥛", ItemEmoji.shown("🥛", "Milk", remembered), "unless the person chose it")
        assertEquals("🐄", ItemEmoji.shown("🐄", "Milk", emptyMap()), "a different emoji was a choice")
    }

    @Test
    fun `chips put learned items first, never repeat what's on the list, and stop at the limit`() {
        val learned =
            listOf(
                object : LearnedItem {
                    override val id = "1"
                    override val name = "Oat Biscuits"
                    override val emoji = "🍪"
                    override val category = AisleCategory.SNACKS
                    override val listType = ListType.GROCERY
                    override val useCount = 3
                },
            )
        val chips =
            SuggestionBank.chips(
                ListType.GROCERY,
                onList = setOf("apples"),
                learned = learned,
                frequentNames = listOf("Milk"),
                month = 2,
                limit = 6,
            )
        assertEquals(listOf("Oat Biscuits", "Milk", "Strawberries", "Champagne", "Chocolate Box", "Bananas"), chips.map { it.name })
        assertTrue(chips[2].isSeasonal)
        val more = SuggestionBank.allItems(ListType.GROCERY, learned + learned, month = 5)
        assertEquals("Your Items", more.first().subcategory)
        assertEquals(1, more.first().items.size)
    }
}
