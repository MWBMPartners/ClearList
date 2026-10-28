package com.mwbm.clearlist.core.model

/**
 * The aisle an item lives in, stored raw (camelCase) in `list_items.category`
 * (iOS `ModelsEnums.swift` AisleCategory). An unknown remote value keeps the
 * local category (SYNC_SPEC §4.2), so [fromRaw] returns null rather than guessing.
 */
public enum class AisleCategory(
    public val raw: String,
    public val displayName: String,
    public val emoji: String,
    public val colorHex: String,
) {
    PRODUCE("produce", "Produce", "🥬", "#34C759"),
    MEAT_SEAFOOD("meatSeafood", "Meat & Seafood", "🍗", "#FF3B30"),
    DAIRY("dairy", "Dairy & Eggs", "🥛", "#007AFF"),
    BAKERY("bakery", "Bakery", "🍞", "#FF9500"),
    CANNED_PANTRY("cannedPantry", "Canned & Pantry", "🥫", "#A2845E"),
    FROZEN("frozen", "Frozen", "🧊", "#32ADE6"),
    BEVERAGES("beverages", "Beverages", "🥤", "#AF52DE"),
    SNACKS("snacks", "Snacks", "🍿", "#FFCC00"),
    SPICES_CONDIMENTS("spicesCondiments", "Spices & Condiments", "🧂", "#FF2D55"),
    HOUSEHOLD("household", "Household", "🏠", "#8E8E93"),
    CLEANING("cleaning", "Cleaning", "🧹", "#00C7BE"),
    HEALTH_PHARMACY("healthPharmacy", "Health & Pharmacy", "💊", "#30B0C7"),
    OTHER("other", "Other", "📦", "#8E8E93"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): AisleCategory? = entries.firstOrNull { it.raw == raw }

        /** The store walk with no saved or learned layout (iOS `ModelsCategory.swift` StoreLayout default). */
        public val defaultAisleOrder: List<AisleCategory> =
            listOf(
                PRODUCE,
                BAKERY,
                MEAT_SEAFOOD,
                DAIRY,
                FROZEN,
                CANNED_PANTRY,
                SPICES_CONDIMENTS,
                SNACKS,
                BEVERAGES,
                HOUSEHOLD,
                CLEANING,
                HEALTH_PHARMACY,
                OTHER,
            )
    }
}
