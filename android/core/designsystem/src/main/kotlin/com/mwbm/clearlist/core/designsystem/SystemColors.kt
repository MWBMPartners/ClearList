package com.mwbm.clearlist.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * The UIKit system colours the app draws outside its styles: SwiftUI's `.blue`, `.green`, `.orange`, `.red`,
 * `.teal`, `.gray` and `.yellow` (swipe actions, Undo, overdue dates, the seasonal dot, the AI hint's sparkles),
 * `systemGray3` (the empty person button's dashed ring), `systemGray4` (a disabled button),
 * `systemFill` and `placeholderText` (a text field's prompt). Measured from UIKit on the iOS 26.2 simulator, light and dark
 * (tools/print_ios_system_colors.swift); iOS 26 made several brighter than earlier releases.
 */
@Immutable
public data class SystemColors(
    public val blue: Color,
    public val green: Color,
    public val orange: Color,
    public val red: Color,
    public val teal: Color,
    public val gray: Color,
    public val yellow: Color,
    public val gray3: Color,
    public val gray4: Color,
    public val fill: Color,
    public val placeholder: Color,
) {
    public companion object {
        private val light =
            SystemColors(
                blue = Color(0xFF0088FF),
                green = Color(0xFF34C759),
                orange = Color(0xFFFF8D28),
                red = Color(0xFFFF383C),
                teal = Color(0xFF00C3D0),
                gray = Color(0xFF8E8E93),
                yellow = Color(0xFFFFCC00),
                gray3 = Color(0xFFC7C7CC),
                gray4 = Color(0xFFD1D1D6),
                fill = Color(0x33787880),
                placeholder = Color(0x4C3C3C43),
            )
        private val dark =
            SystemColors(
                blue = Color(0xFF0091FF),
                green = Color(0xFF30D158),
                orange = Color(0xFFFF9230),
                red = Color(0xFFFF4245),
                teal = Color(0xFF00D2E0),
                gray = Color(0xFF8E8E93),
                yellow = Color(0xFFFFD600),
                gray3 = Color(0xFF48484A),
                gray4 = Color(0xFF3A3A3C),
                fill = Color(0x5C787880),
                placeholder = Color(0x4CEBEBF5),
            )

        public fun of(darkMode: Boolean): SystemColors = if (darkMode) dark else light
    }
}
