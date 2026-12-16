package com.mwbm.clearlist.core.model

/**
 * The five looks people pick in Settings ▸ Appearance ▸ Style (iOS `AppStyle`,
 * `UtilitiesStyle.swift:20-51`). [raw] is what iOS saves under
 * `clearlist.appStyle` (`UtilitiesStyle.swift:58-63`). The design system draws
 * each one; this is only the choice.
 */
public enum class AppStyle(
    public val raw: String,
    public val displayName: String,
    public val summary: String,
) {
    NATIVE("native", "Native", "Clean, familiar lists"),
    LEDGER("ledger", "Ledger", "Black and white, editorial"),
    TINT("tint", "Tint", "Every list in its own colour"),
    SOFT("soft", "Soft", "Warm, rounded cards"),
    COMPACT("compact", "Compact", "Dense, more on screen"),
    ;

    public companion object {
        /** A saved style, or null when it names none (iOS then uses Native, `UtilitiesStyle.swift:95`). */
        public fun fromRaw(raw: String?): AppStyle? = entries.firstOrNull { it.raw == raw }
    }
}

/**
 * Settings ▸ Appearance ▸ "Light & Dark" (iOS `clearlist.colorScheme`,
 * `ClearlistApp.swift:110` and `:85-91`): follow the system, or always light or dark.
 */
public enum class AppColorScheme(
    public val raw: String,
) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    public companion object {
        /** A saved choice, or null when it names none (iOS then follows the system). */
        public fun fromRaw(raw: String?): AppColorScheme? = entries.firstOrNull { it.raw == raw }
    }
}
