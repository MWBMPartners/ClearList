package com.mwbm.clearlist.core.model

/** Open Food Facts Nutri-Score grade (iOS `ModelsEnums.swift` NutriScore). */
public enum class NutriScore(
    public val raw: String,
    public val displayName: String,
    public val colorHex: String,
    public val numericValue: Int,
) {
    A("a", "A", "#1E8F4E", 5),
    B("b", "B", "#85BB2F", 4),
    C("c", "C", "#FECB02", 3),
    D("d", "D", "#EE8100", 2),
    E("e", "E", "#E63E11", 1),
    UNKNOWN("unknown", "—", "#8E8E93", 0),
    ;

    /**
     * The grade's letter on [colorHex] (iOS `NutriScore.letterHex`): black on the light grades (white on B, C and D was
     * 2.3, 1.5 and 2.7:1), white on the dark ones, as the official label does.
     */
    public val letterHex: String
        get() =
            when (this) {
                B, C, D -> "#000000"
                else -> "#FFFFFF"
            }

    public companion object {
        /** The API sends grades in either case; anything else is [UNKNOWN]. */
        public fun fromApi(value: String?): NutriScore = entries.firstOrNull { it.raw == value?.lowercase() } ?: UNKNOWN
    }
}

/** Open Food Facts NOVA processing group (iOS NOVAGroup). */
public enum class NovaGroup(
    public val value: Int,
    public val displayName: String,
    public val colorHex: String,
    public val emoji: String,
) {
    GROUP1(1, "NOVA 1", "#1E8F4E", "🥬"),
    GROUP2(2, "NOVA 2", "#85BB2F", "🧂"),
    GROUP3(3, "NOVA 3", "#EE8100", "🥫"),
    GROUP4(4, "NOVA 4", "#E63E11", "🏭"),
    ;

    public companion object {
        public fun fromValue(value: Int?): NovaGroup? = entries.firstOrNull { it.value == value }
    }
}
