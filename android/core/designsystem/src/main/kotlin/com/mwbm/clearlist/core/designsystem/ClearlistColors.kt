package com.mwbm.clearlist.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * One style's colours in one mode (iOS `Theme`'s colour tokens, UtilitiesStyle.swift:150-178). Every screen
 * draws with these; none of the styles uses gradients or Dynamic Color.
 */
@Immutable
public data class ClearlistColors(
    /** Behind every screen. */
    public val canvas: Color,
    /** Cards, grouped rows, sheets of content. */
    public val surface: Color,
    /** Text fields, chips and wells on top of [surface]. */
    public val field: Color,
    /** The add bar's fill at the foot of a list. */
    public val addBar: Color,
    /** Hairlines between rows. */
    public val separator: Color,
    /** The strong line under a section title (Ledger's black rules). */
    public val rule: Color,
    public val text: Color,
    public val textSecondary: Color,
    public val textTertiary: Color,
    /** Tappable text and icons, toggles. */
    public val accent: Color,
    /** A filled accent control (Compact's amber mic) and what goes on it. */
    public val accentFill: Color,
    public val onAccentFill: Color,
    /** The primary button ("New list"). */
    public val cta: Color,
    public val onCta: Color,
    /** A selected tab or segment. */
    public val selection: Color,
    public val onSelection: Color,
    /** A progress bar's track. */
    public val track: Color,
) {
    public companion object {
        /** The style's colours, light or dark (iOS `Theme.native` … `Theme.compact`, UtilitiesStyle.swift:408-531). */
        public fun of(
            style: ClearlistStyle,
            darkMode: Boolean,
        ): ClearlistColors {
            fun c(
                light: Long,
                dark: Long,
            ) = Color(0xFF000000 or if (darkMode) dark else light)
            return when (style) {
                // UtilitiesStyle.swift:409-432
                ClearlistStyle.NATIVE ->
                    ClearlistColors(
                        canvas = c(0xF2F2F7, 0x000000),
                        surface = c(0xFFFFFF, 0x1C1C1E),
                        field = c(0xF2F2F7, 0x2C2C2E),
                        addBar = c(0xF2F2F7, 0x1C1C1E),
                        separator = c(0xE5E5EA, 0x38383A),
                        rule = c(0xE5E5EA, 0x38383A),
                        text = c(0x000000, 0xFFFFFF),
                        textSecondary = c(0x6C6C70, 0x8E8E93),
                        // 4.5:1 on the canvas, 5.1:1 on a card (light); 4.9:1 on a card (dark).
                        textTertiary = c(0x6E6E73, 0x8A8A8E),
                        accent = c(0x5856D6, 0x8C8CFF),
                        accentFill = c(0x5856D6, 0x8C8CFF),
                        onAccentFill = c(0xFFFFFF, 0x000000),
                        cta = c(0x5856D6, 0x8C8CFF),
                        onCta = c(0xFFFFFF, 0x000000),
                        selection = c(0x5856D6, 0x8C8CFF),
                        onSelection = c(0xFFFFFF, 0x000000),
                        track = c(0xE5E5EA, 0x38383A),
                    )
                // UtilitiesStyle.swift:434-456
                ClearlistStyle.LEDGER ->
                    ClearlistColors(
                        canvas = c(0xFFFFFF, 0x111111),
                        surface = c(0xFFFFFF, 0x111111),
                        field = c(0xF2F2F0, 0x1E1E1E),
                        addBar = c(0xFFFFFF, 0x111111),
                        separator = c(0xE4E4E2, 0x2A2A2A),
                        rule = c(0x111111, 0xEDEDED),
                        text = c(0x111111, 0xEDEDED),
                        textSecondary = c(0x5E5E5E, 0xA3A3A3),
                        textTertiary = c(0x767674, 0x7C7C7C),
                        accent = c(0x111111, 0xEDEDED),
                        accentFill = c(0x111111, 0xEDEDED),
                        onAccentFill = c(0xFFFFFF, 0x111111),
                        cta = c(0x111111, 0xEDEDED),
                        onCta = c(0xFFFFFF, 0x111111),
                        selection = c(0x111111, 0xEDEDED),
                        onSelection = c(0xFFFFFF, 0x111111),
                        track = c(0xE4E4E2, 0x2A2A2A),
                    )
                // UtilitiesStyle.swift:458-480
                ClearlistStyle.TINT ->
                    ClearlistColors(
                        canvas = c(0xFFFFFF, 0x121216),
                        surface = c(0xFFFFFF, 0x18181D),
                        field = c(0xF4F4F6, 0x232329),
                        addBar = c(0xF4F4F6, 0x232329),
                        separator = c(0xF0F0F3, 0x26262C),
                        rule = c(0xF0F0F3, 0x26262C),
                        text = c(0x17171C, 0xF2F2F5),
                        textSecondary = c(0x62626C, 0xA6A6B0),
                        textTertiary = c(0x6E6E78, 0x868690),
                        accent = c(0x17171C, 0xF2F2F5),
                        accentFill = c(0x17171C, 0xF2F2F5),
                        onAccentFill = c(0xFFFFFF, 0x121216),
                        cta = c(0x17171C, 0xF2F2F5),
                        onCta = c(0xFFFFFF, 0x121216),
                        selection = c(0x17171C, 0xF2F2F5),
                        onSelection = c(0xFFFFFF, 0x121216),
                        track = c(0xF0F0F3, 0x26262C),
                    )
                // UtilitiesStyle.swift:482-505
                ClearlistStyle.SOFT ->
                    ClearlistColors(
                        canvas = c(0xF4F3F0, 0x18181B),
                        surface = c(0xFFFFFF, 0x232327),
                        field = c(0xF4F3F0, 0x2E2E33),
                        addBar = c(0xFFFFFF, 0x232327),
                        separator = c(0xEDEBE6, 0x2E2E33),
                        rule = c(0xEDEBE6, 0x2E2E33),
                        text = c(0x1E1E24, 0xEFEFF2),
                        textSecondary = c(0x6B6A70, 0xA1A0A8),
                        // 4.6:1 on the canvas (light); 4.8:1 on a card (dark).
                        textTertiary = c(0x6E6D73, 0x8E8D95),
                        accent = c(0x5050D0, 0x9C9CF5),
                        accentFill = c(0x5050D0, 0x9C9CF5),
                        onAccentFill = c(0xFFFFFF, 0x15152A),
                        cta = c(0x5050D0, 0x9C9CF5),
                        onCta = c(0xFFFFFF, 0x15152A),
                        selection = c(0xEEEEFB, 0x2F2F4C),
                        onSelection = c(0x3E3EA8, 0xCFCFFF),
                        track = c(0xEDEBE6, 0x333338),
                    )
                // UtilitiesStyle.swift:507-530
                ClearlistStyle.COMPACT ->
                    ClearlistColors(
                        canvas = c(0xFAFAFB, 0x121214),
                        surface = c(0xFFFFFF, 0x1A1A1E),
                        field = c(0xECECF0, 0x1C1C20),
                        addBar = c(0xFFFFFF, 0x1C1C20),
                        separator = c(0xE2E2E7, 0x2A2A30),
                        rule = c(0xE2E2E7, 0x2A2A30),
                        text = c(0x16161A, 0xECECEF),
                        textSecondary = c(0x55555E, 0xA0A0A8),
                        textTertiary = c(0x6A6A74, 0x8C8C96),
                        // Links and toolbar text: 5.1:1 on white, 4.9:1 on the canvas. The mic keeps the brighter amber accentFill.
                        accent = c(0x9A6100, 0xF5B544),
                        accentFill = c(0xF2B13C, 0xF5B544),
                        onAccentFill = c(0x16161A, 0x121214),
                        cta = c(0x16161A, 0xECECEF),
                        onCta = c(0xFFFFFF, 0x121214),
                        selection = c(0xFFFFFF, 0x2A2A30),
                        onSelection = c(0x16161A, 0xECECEF),
                        track = c(0xE6E6EB, 0x24242A),
                    )
            }
        }
    }
}
