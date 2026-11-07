package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType

/** A bank item; emoji and aisle come from the catalog (iOS `SuggestionBankItem`). */
public data class SuggestionBankItem(
    /** Unique within a section: the item name, or the learned item's id for "Your Items". */
    val id: String,
    val name: String,
    val emoji: String,
    val category: AisleCategory,
    val subcategory: String,
    val isSeasonal: Boolean = false,
) {
    public companion object {
        public fun fromCatalog(
            name: String,
            subcategory: String,
            isSeasonal: Boolean = false,
        ): SuggestionBankItem {
            val match = ItemCatalog.exactMatch(name)
            return SuggestionBankItem(name, name, match?.emoji ?: "📦", match?.category ?: AisleCategory.OTHER, subcategory, isSeasonal)
        }
    }
}

/** A Quick Add chip (iOS `QuickAddChip`). */
public data class QuickAddChip(
    val emoji: String,
    val name: String,
    val category: AisleCategory = AisleCategory.OTHER,
    val isSeasonal: Boolean = false,
)

/** An item the user typed that isn't in the bank, learned per list type (iOS `UserCustomItem`). */
public interface LearnedItem {
    public val id: String
    public val name: String
    public val emoji: String
    public val category: AisleCategory
    public val listType: ListType
    public val useCount: Int
}

/** Curated item banks per list type, seasonal suggestions and chip selection (iOS `SuggestionBankService`). */
public object SuggestionBank {
    /** The More sheet's group for a forecast's override (iOS `PackingWeather.subcategory`, ServicesPackingWeather.swift:16). */
    public const val WEATHER_SUBCATEGORY: String = "For the Weather"

    public data class Section(
        val subcategory: String,
        val items: List<SuggestionBankItem>,
    )

    /**
     * Prioritised chips: learned items (useCount ≥ 2), then purchase-history
     * favourites, then this month's seasonal items, then the bank. [onList] holds
     * lowercased names already on the list. [month] is 1…12. A non-null
     * [seasonalOverride] (a packing list's forecast, `PackingWeather.suggestions`)
     * replaces the month's seasonal items (ServicesSuggestionBankService.swift:65-104).
     */
    public fun chips(
        listType: ListType,
        onList: Set<String>,
        learned: List<LearnedItem>,
        frequentNames: List<String> = emptyList(),
        month: Int,
        limit: Int = 20,
        seasonalOverride: List<SuggestionBankItem>? = null,
    ): List<QuickAddChip> {
        val result = mutableListOf<QuickAddChip>()
        val seen = onList.toMutableSet()

        fun add(chip: QuickAddChip): Boolean {
            if (!seen.add(chip.name.lowercase())) return false
            result += chip
            return result.size >= limit
        }
        learned.filter { it.useCount >= 2 && it.listType == listType }.sortedByDescending { it.useCount }.forEach {
            if (add(QuickAddChip(it.emoji, it.name, it.category))) return result
        }
        frequentNames.forEach { name ->
            val match = ItemCatalog.bestMatch(name)
            if (add(QuickAddChip(match?.emoji ?: "📦", name, match?.category ?: AisleCategory.OTHER))) return result
        }
        (seasonalOverride ?: seasonalItems(listType, month)).forEach {
            if (add(QuickAddChip(it.emoji, it.name, it.category, isSeasonal = true))) return result
        }
        items(listType).forEach {
            if (add(QuickAddChip(it.emoji, it.name, it.category))) return result
        }
        return result
    }

    /**
     * The More sheet: learned items, then this month's seasonal items, then the bank in aisle order. A non-null
     * [seasonalOverride] replaces the seasonal group with "For the Weather" (ServicesSuggestionBankService.swift:126-161).
     */
    public fun allItems(
        listType: ListType,
        learned: List<LearnedItem> = emptyList(),
        month: Int,
        seasonalOverride: List<SuggestionBankItem>? = null,
    ): List<Section> {
        // One row per name and never a repeated id (two devices can each learn the same item).
        val seenIds = HashSet<String>()
        val seenNames = HashSet<String>()
        val custom = learned.filter { it.listType == listType && seenIds.add(it.id) && seenNames.add(it.name.lowercase()) }
        val groups = mutableListOf<Section>()
        if (custom.isNotEmpty()) {
            groups += Section("Your Items", custom.map { SuggestionBankItem(it.id, it.name, it.emoji, it.category, "Your Items") })
        }
        if (seasonalOverride != null) {
            if (seasonalOverride.isNotEmpty()) groups += Section(WEATHER_SUBCATEGORY, seasonalOverride)
        } else {
            seasonalItems(listType, month).takeIf { it.isNotEmpty() }?.let { groups += Section("Seasonal", it) }
        }
        return groups + sections(listType)
    }

    /** Whether a name is in the bank for the list type. */
    public fun contains(
        name: String,
        listType: ListType,
    ): Boolean = items(listType).any { it.name.equals(name, ignoreCase = false) || it.name.lowercase() == name.lowercase() }

    public fun items(listType: ListType): List<SuggestionBankItem> = sections(listType).flatMap { it.items }

    public fun sections(listType: ListType): List<Section> = banks.getValue(listType)

    /** This month's seasonal suggestions (month 1…12), as in iOS. */
    public fun seasonalItems(
        listType: ListType,
        month: Int,
    ): List<SuggestionBankItem> =
        seasonal(
            when (listType) {
                ListType.GROCERY ->
                    when (month) {
                        12, 1 -> listOf("Turkey", "Cranberry Sauce", "Mince Pies", "Christmas Pudding", "Mulled Wine", "Selection Boxes")
                        2 -> listOf("Strawberries", "Champagne", "Chocolate Box")
                        3, 4 -> listOf("Easter Eggs", "Hot Cross Buns", "Lamb", "Allergy Tablets")
                        6, 7, 8 -> listOf("BBQ Charcoal", "Burgers", "Hot Dog Buns", "Ice Lollies", "Watermelon", "Lemonade")
                        10 -> listOf("Pumpkin", "Sweets", "Toffee Apples")
                        11 -> listOf("Turkey", "Sweet Potatoes", "Pumpkin Pie")
                        else -> emptyList()
                    }
                ListType.PACKING ->
                    when (month) {
                        6, 7, 8 -> listOf("Extra Sunscreen", "Mosquito Net", "Cooling Towel")
                        12, 1, 2 -> listOf("Ski Goggles", "Thick Socks", "Hot Water Bottle")
                        else -> emptyList()
                    }
                ListType.GIFT ->
                    when (month) {
                        12, 1 -> listOf("Advent Calendar", "Christmas Hamper", "Stocking Fillers", "Personalised Ornament")
                        2 -> listOf("Valentine's Card", "Heart Chocolates", "Red Roses")
                        5 -> listOf("Pamper Set", "Bouquet")
                        6 -> listOf("BBQ Set", "Whisky")
                        else -> emptyList()
                    }
                ListType.TODO ->
                    when (month) {
                        3, 4 -> listOf("Spring Clean", "Garden Prep", "Declutter")
                        1 -> listOf("Set Goals", "Review Budget", "Gym Membership")
                        9 -> listOf("School Supplies", "Label Uniform")
                        else -> emptyList()
                    }
                ListType.GENERAL -> emptyList()
            },
        )

    private fun seasonal(names: List<String>) = names.map { SuggestionBankItem.fromCatalog(it, "Seasonal", isSeasonal = true) }

    private val banks: Map<ListType, List<Section>> by lazy {
        suggestionBankGroups.mapValues { (_, groups) ->
            groups.map { (subcategory, names) -> Section(subcategory, names.map { SuggestionBankItem.fromCatalog(it, subcategory) }) }
        }
    }
}
