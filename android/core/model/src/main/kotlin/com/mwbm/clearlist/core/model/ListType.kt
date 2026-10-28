package com.mwbm.clearlist.core.model

/**
 * A list's type, stored raw in `grocery_lists.list_type`. The server has no
 * CHECK on it, so an unknown value reads as [GENERAL]
 * (iOS `ModelsEnums.swift` ListType).
 */
public enum class ListType(
    public val raw: String,
    public val displayName: String,
    public val defaultEmoji: String,
) {
    GROCERY("grocery", "Grocery / Shopping", "🛒"),
    TODO("todo", "To-Do", "✅"),
    PACKING("packing", "Packing", "🧳"),
    GIFT("gift", "Gift Ideas", "🎁"),
    GENERAL("general", "General", "📝"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): ListType = entries.firstOrNull { it.raw == raw } ?: GENERAL
    }
}
