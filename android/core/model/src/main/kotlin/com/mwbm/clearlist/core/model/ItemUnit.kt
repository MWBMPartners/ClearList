package com.mwbm.clearlist.core.model

/**
 * The units the app offers (iOS `ModelsEnums.swift` ItemUnit). `list_items.unit`
 * is free text: other strings (including "") arrive from receipts or the web and
 * must be kept as they are, so items store the raw string and use [fromRaw] only
 * to label it.
 */
public enum class ItemUnit(
    public val raw: String,
    public val displayName: String,
) {
    EACH("each", "Each"),
    KG("kg", "Kilogram"),
    LB("lb", "Pound"),
    G("g", "Gram"),
    OZ("oz", "Ounce"),
    L("L", "Liter"),
    ML("ml", "Milliliter"),
    PACK("pack", "Pack"),
    BUNCH("bunch", "Bunch"),
    DOZEN("dozen", "Dozen"),
    ;

    public companion object {
        /** Case-sensitive, as on iOS: "L" is litres, "l" is unknown. */
        public fun fromRaw(raw: String?): ItemUnit? = entries.firstOrNull { it.raw == raw }
    }
}
