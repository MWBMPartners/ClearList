package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ports of iOS Cycle2ListDetailTests `moreSheetSectionsKeepAisleOrderAndUniqueIDs` and Round2ListDetailTests
 * `bankSectionsAndItemIDsAreUniqueEveryMonth` and `negativeSuggestionLimitIsEmptyNotATrap`: the Quick Add More
 * sheet's sections and the autocomplete limit.
 */
class SuggestionBankTest {
    private class Learned(
        override val name: String,
        override val id: String = name,
        override val listType: ListType = ListType.GROCERY,
    ) : LearnedItem {
        override val emoji = "📦"
        override val category = AisleCategory.OTHER
        override val useCount = 1
    }

    @Test
    fun `more sheet sections keep aisle order and unique ids`() {
        val twins = listOf(Learned("milk", id = "a"), Learned("Milk", id = "b"))
        for (month in 1..12) {
            val sections = SuggestionBank.allItems(ListType.GROCERY, twins, month)
            assertEquals("Your Items", sections.first().subcategory)
            for (section in sections) {
                assertEquals(
                    section.items.size,
                    section.items
                        .map { it.id }
                        .toSet()
                        .size,
                    section.subcategory,
                )
            }
            val bank = sections.map { it.subcategory }.filter { it != "Your Items" && it != "Seasonal" }
            assertEquals(
                listOf(
                    "Produce",
                    "Dairy & Eggs",
                    "Meat & Seafood",
                    "Bakery",
                    "Canned & Pantry",
                    "Frozen",
                    "Beverages",
                    "Snacks",
                    "Spices & Condiments",
                    "Household",
                    "Cleaning",
                ),
                bank,
            )
        }
        assertEquals(listOf("General"), SuggestionBank.allItems(ListType.GENERAL, month = 10).map { it.subcategory })
        assertTrue(SuggestionBank.contains("MILK", ListType.GROCERY))
        assertFalse(SuggestionBank.contains("Vacuum", ListType.GROCERY))
    }

    @Test
    fun `bank sections and item ids are unique every month`() {
        for (type in ListType.entries) {
            for (month in 1..12) {
                val sections = SuggestionBank.allItems(type, month = month)
                assertEquals(sections.size, sections.map { it.subcategory }.toSet().size, "$type month $month")
                for (section in sections) {
                    assertEquals(
                        section.items.size,
                        section.items
                            .map { it.id }
                            .toSet()
                            .size,
                        "$type ${section.subcategory}",
                    )
                }
                val seasonal = SuggestionBank.seasonalItems(type, month)
                assertEquals(seasonal.size, seasonal.map { it.id }.toSet().size, "$type month $month")
            }
        }
    }

    @Test
    fun `a negative suggestion limit is empty, not a trap`() {
        assertTrue(ItemCatalog.suggestions("mil", limit = -1).isEmpty())
        assertTrue(ItemCatalog.suggestions("mil", limit = 2).size <= 2)
    }

    /**
     * The seasonal override (holiday plan M4, design §4.6; the Android half of iOS
     * `WeatherTests.packingChipsUseTheForecastWhenThereIsOne`): a packing list's forecast items replace the month's
     * seasonal chips and the More sheet's Seasonal group, as "For the Weather"; without one, nothing changes.
     */
    @Test
    fun `a seasonal override replaces the month's items`() {
        val override = listOf("Sunscreen", "Umbrella").map { SuggestionBankItem.fromCatalog(it, "For the Weather", isSeasonal = true) }
        // December's grocery seasonals give way: the chips' seasonal ones are exactly the override.
        val chips = SuggestionBank.chips(ListType.GROCERY, emptySet(), emptyList(), month = 12, seasonalOverride = override)
        assertEquals(listOf("Sunscreen", "Umbrella"), chips.filter { it.isSeasonal }.map { it.name })
        assertFalse(chips.any { it.name == "Mince Pies" })
        val plain = SuggestionBank.chips(ListType.GROCERY, emptySet(), emptyList(), month = 12)
        assertTrue(plain.any { it.name == "Mince Pies" && it.isSeasonal })
        // The More sheet: "For the Weather" in Seasonal's place; an empty override leaves no group at all.
        val sections = SuggestionBank.allItems(ListType.GROCERY, month = 12, seasonalOverride = override)
        assertEquals(SuggestionBank.WEATHER_SUBCATEGORY, sections.first().subcategory)
        assertFalse(sections.any { it.subcategory == "Seasonal" })
        val empty = SuggestionBank.allItems(ListType.GROCERY, month = 12, seasonalOverride = emptyList())
        assertFalse(empty.any { it.subcategory == "Seasonal" || it.subcategory == SuggestionBank.WEATHER_SUBCATEGORY })
        assertEquals("Seasonal", SuggestionBank.allItems(ListType.GROCERY, month = 12).first().subcategory)
    }
}
