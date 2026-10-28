package com.mwbm.clearlist.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.util.Locale

/**
 * sRGB channels 0…1, for mixing list colours (iOS `RGB`, UtilitiesStyle.swift:295-323). Mixed shades are
 * rounded to whole bytes, as iOS rounds them through `hex`, so both platforms draw the same pixels.
 */
public data class Rgb(
    public val r: Double,
    public val g: Double,
    public val b: Double,
) {
    /** [amount] of the way from this colour to [other]. */
    public fun mixed(
        other: Rgb,
        amount: Double,
    ): Rgb = Rgb(r + (other.r - r) * amount, g + (other.g - g) * amount, b + (other.b - b) * amount)

    /** "#RRGGBB", each channel clamped and rounded half away from zero (Swift `rounded()`). */
    public val hex: String get() = "#%02X%02X%02X".format(Locale.ROOT, byte(r), byte(g), byte(b))

    /** The colour at its [hex] bytes. */
    public fun toColor(): Color = Color(red = byte(r), green = byte(g), blue = byte(b))

    public companion object {
        public val BLACK: Rgb = Rgb(0.0, 0.0, 0.0)
        public val WHITE: Rgb = Rgb(1.0, 1.0, 1.0)
        private val GREY = Rgb(0.5, 0.5, 0.5)

        /** "#RRGGBB" or "RRGGBB"; anything else is mid grey (UtilitiesStyle.swift:304-312). */
        public fun fromHex(hex: String): Rgb {
            val digits = hex.trim { !it.isLetterOrDigit() }
            // ASCII hex only, as Swift's UInt32(_:radix:) reads it.
            if (digits.length != 6 || digits.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return GREY
            val value = digits.toInt(16)
            return Rgb((value shr 16 and 0xFF) / 255.0, (value shr 8 and 0xFF) / 255.0, (value and 0xFF) / 255.0)
        }

        private fun byte(value: Double): Int = Math.round(value.coerceIn(0.0, 1.0) * 255).toInt()
    }
}

/**
 * The shades a list's colour takes in a style and mode (iOS `ListColors`, UtilitiesStyle.swift:230-293).
 * Ledger draws every list in its own ink, so a list-coloured button takes Ledger's button colours.
 */
@Immutable
public data class ListColors(
    /** Checkboxes, dots, progress. */
    public val base: Color,
    /** The icon tile (Native, Tint). */
    public val tile: Color,
    /** A tinted card or screen (Tint). */
    public val wash: Color,
    /** Text and icons on [wash]. */
    public val ink: Color,
    /** A list title set in its colour (Native). */
    public val title: Color,
    /** What goes on [tile]: white, or the tile's darkest shade in Tint's dark mode. */
    public val onTile: Color,
) {
    public companion object {
        public fun of(
            hex: String,
            style: ClearlistStyle,
            darkMode: Boolean,
        ): ListColors {
            val rgb = Rgb.fromHex(hex)

            fun mix(
                light: Pair<Rgb, Double>,
                dark: Pair<Rgb, Double>,
            ): Color = (if (darkMode) dark else light).let { (other, amount) -> rgb.mixed(other, amount).toColor() }

            fun fixed(
                light: Long,
                dark: Long,
            ) = Color(0xFF000000 or if (darkMode) dark else light)
            val base = baseColor(hex, style, darkMode)
            val onTile = onTile(hex, style, darkMode)
            val black = Rgb.BLACK
            val white = Rgb.WHITE
            return when (style) {
                // UtilitiesStyle.swift:247-251
                ClearlistStyle.NATIVE ->
                    ListColors(
                        base = base,
                        tile = mix(black to 0.22, black to 0.18),
                        wash = mix(white to 0.88, Rgb.fromHex("#1C1C1E") to 0.8),
                        ink = mix(black to 0.45, white to 0.5),
                        title = mix(black to 0.3, white to 0.2),
                        onTile = onTile,
                    )
                // UtilitiesStyle.swift:252-257: the theme's own accent.
                ClearlistStyle.LEDGER -> {
                    val text = ClearlistColors.of(ClearlistStyle.LEDGER, darkMode).accent
                    ListColors(base = base, tile = text, wash = fixed(0xF2F2F0, 0x1C1C1C), ink = text, title = text, onTile = onTile)
                }
                // UtilitiesStyle.swift:258-263
                ClearlistStyle.TINT ->
                    ListColors(
                        base = base,
                        tile = base,
                        wash = mix(white to 0.9, Rgb.fromHex("#121216") to 0.84),
                        ink = mix(Rgb.fromHex("#2A2A2E") to 0.6, white to 0.6),
                        title = fixed(0x17171C, 0xF2F2F5),
                        onTile = onTile,
                    )
                // UtilitiesStyle.swift:264-268
                ClearlistStyle.SOFT ->
                    ListColors(
                        base = base,
                        tile = base,
                        wash = mix(white to 0.88, Rgb.fromHex("#232327") to 0.75),
                        ink = mix(black to 0.5, white to 0.55),
                        title = fixed(0x1E1E24, 0xEFEFF2),
                        onTile = onTile,
                    )
                // UtilitiesStyle.swift:269-273
                ClearlistStyle.COMPACT ->
                    ListColors(
                        base = base,
                        tile = base,
                        wash = mix(white to 0.88, Rgb.fromHex("#121214") to 0.8),
                        ink = mix(black to 0.5, white to 0.5),
                        title = fixed(0x16161A, 0xECECEF),
                        onTile = onTile,
                    )
            }
        }

        /** The base shade alone, for rows that need only it (iOS `ListColors.baseColor`, UtilitiesStyle.swift:279-287). */
        public fun baseColor(
            hex: String,
            style: ClearlistStyle,
            darkMode: Boolean,
        ): Color {
            val rgb = Rgb.fromHex(hex)

            fun mix(
                light: Pair<Rgb, Double>,
                dark: Pair<Rgb, Double>,
            ): Color = (if (darkMode) dark else light).let { (other, amount) -> rgb.mixed(other, amount).toColor() }
            return when (style) {
                ClearlistStyle.NATIVE -> mix(Rgb.BLACK to 0.22, Rgb.WHITE to 0.15)
                ClearlistStyle.LEDGER -> ClearlistColors.of(ClearlistStyle.LEDGER, darkMode).accent
                ClearlistStyle.TINT -> mix(Rgb.BLACK to 0.28, Rgb.WHITE to 0.18)
                ClearlistStyle.SOFT -> mix(Rgb.BLACK to 0.2, Rgb.WHITE to 0.3)
                ClearlistStyle.COMPACT -> mix(Rgb.BLACK to 0.2, Rgb.WHITE to 0.2)
            }
        }

        /** iOS `ListColors.onTile`, UtilitiesStyle.swift:290-292. */
        public fun onTile(
            hex: String,
            style: ClearlistStyle,
            darkMode: Boolean,
        ): Color = if (style == ClearlistStyle.TINT && darkMode) Rgb.fromHex(hex).mixed(Rgb.BLACK, 0.85).toColor() else Color.White
    }
}
