package com.mwbm.clearlist.core.model

/** List accent colours (iOS `AppTheme.presetColors`, `UtilitiesTheme.swift`). */
public object AccentColors {
    public data class Preset(
        val hex: String,
        val label: String,
    )

    /** The colour picker, in order. Any `#RRGGBB` is valid on the server; these are what the app offers. */
    public val presets: List<Preset> =
        listOf(
            Preset("#2DD4BF", "Teal"),
            Preset("#FF6B6B", "Coral"),
            Preset("#34C759", "Emerald"),
            Preset("#007AFF", "Blue"),
            Preset("#5856D6", "Indigo"),
            Preset("#FFCC00", "Amber"),
            Preset("#FF2D55", "Rose"),
            Preset("#AF52DE", "Violet"),
            Preset("#FF9500", "Orange"),
            Preset("#636366", "Slate"),
        )

    /** A list's model default when nothing else is chosen (iOS `ClearList` init). */
    public const val LIST_DEFAULT: String = "#007AFF"
}
