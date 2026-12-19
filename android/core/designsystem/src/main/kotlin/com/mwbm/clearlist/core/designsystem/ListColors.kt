package com.mwbm.clearlist.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.util.Locale

/**
 * sRGB channels 0…1, for mixing list colours (iOS `RGB`, UtilitiesStyle.swift:347-394). Mixed shades are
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

        /** "#RRGGBB" or "RRGGBB"; anything else is mid grey (UtilitiesStyle.swift:356-364). */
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
 * The shades a list's colour takes in a style and mode (iOS `ListColors`, UtilitiesStyle.swift:257-345).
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
    /**
     * Text and icons on [base] (a filled button or chip in the list's colour): white where it reads at 4.5:1, else black
     * ([Contrast.textOn]); Ledger's inverse ink. White on teal, green, orange, amber or coral is 2.4–4.4:1 in light mode,
     * and on every lightened dark-mode base under 4.5:1.
     */
    public val onBase: Color,
    /**
     * Tint's widget wash, the container of a Tint widget: a colour white text reads on at 6:1 (no other shade of the list's
     * colour carries white; DESIGN W6). Style-free.
     */
    public val widgetFill: Color,
    /** Soft's widget ring and "+" fill: the list's colour washed toward white. Decoration only (DESIGN W6). Style-free. */
    public val pastel: Color,
) {
    public companion object {
        /** White text on [widgetFill] reads at this ratio in light mode (DESIGN W6). */
        private const val WIDGET_FILL_CONTRAST = 6.0

        /** The dark canvas of Tint, which [widgetFill] takes in dark mode. */
        private val TINT_DARK_CANVAS = Rgb.fromHex("#121216")

        /** Tint's wash for white text (iOS `WidgetColorMaths.widgetFill`, DESIGN W6): light, or 30% toward Tint's dark canvas. */
        public fun widgetFill(
            hex: String,
            darkMode: Boolean,
        ): Color {
            val rgb = Rgb.fromHex(hex)
            val light = Contrast.readable(Rgb.fromHex(rgb.mixed(Rgb.BLACK, 0.28).hex), Rgb.WHITE, WIDGET_FILL_CONTRAST)
            return if (darkMode) light.mixed(TINT_DARK_CANVAS, 0.3).toColor() else light.toColor()
        }

        /** Soft's pastel (iOS `WidgetColorMaths.pastel`, DESIGN W6): 40% toward white, or 30% in dark mode. */
        public fun pastel(
            hex: String,
            darkMode: Boolean,
        ): Color = Rgb.fromHex(hex).mixed(Rgb.WHITE, if (darkMode) 0.3 else 0.4).toColor()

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
            val onBase = onBase(hex, style, darkMode)
            val widgetFill = widgetFill(hex, darkMode)
            val pastel = pastel(hex, darkMode)
            val black = Rgb.BLACK
            val white = Rgb.WHITE
            return when (style) {
                // UtilitiesStyle.swift:291-295
                ClearlistStyle.NATIVE ->
                    ListColors(
                        base = base,
                        tile = mix(black to 0.22, black to 0.18),
                        wash = mix(white to 0.88, Rgb.fromHex("#1C1C1E") to 0.8),
                        ink = mix(black to 0.45, white to 0.5),
                        title = mix(black to 0.3, white to 0.2),
                        onTile = onTile,
                        onBase = onBase,
                        widgetFill = widgetFill,
                        pastel = pastel,
                    )
                // UtilitiesStyle.swift:296-301: the theme's own accent.
                ClearlistStyle.LEDGER -> {
                    val text = ClearlistColors.of(ClearlistStyle.LEDGER, darkMode).accent
                    ListColors(
                        base = base,
                        tile = text,
                        wash = fixed(0xF2F2F0, 0x1C1C1C),
                        ink = text,
                        title = text,
                        onTile = onTile,
                        onBase = onBase,
                        widgetFill = widgetFill,
                        pastel = pastel,
                    )
                }
                // UtilitiesStyle.swift:302-307
                ClearlistStyle.TINT ->
                    ListColors(
                        base = base,
                        tile = base,
                        wash = mix(white to 0.9, Rgb.fromHex("#121216") to 0.84),
                        ink = mix(Rgb.fromHex("#2A2A2E") to 0.6, white to 0.6),
                        title = fixed(0x17171C, 0xF2F2F5),
                        onTile = onTile,
                        onBase = onBase,
                        widgetFill = widgetFill,
                        pastel = pastel,
                    )
                // UtilitiesStyle.swift:308-312
                ClearlistStyle.SOFT ->
                    ListColors(
                        base = base,
                        tile = base,
                        wash = mix(white to 0.88, Rgb.fromHex("#232327") to 0.75),
                        ink = mix(black to 0.5, white to 0.55),
                        title = fixed(0x1E1E24, 0xEFEFF2),
                        onTile = onTile,
                        onBase = onBase,
                        widgetFill = widgetFill,
                        pastel = pastel,
                    )
                // UtilitiesStyle.swift:313-317
                ClearlistStyle.COMPACT ->
                    ListColors(
                        base = base,
                        tile = base,
                        wash = mix(white to 0.88, Rgb.fromHex("#121214") to 0.8),
                        ink = mix(black to 0.5, white to 0.5),
                        title = fixed(0x16161A, 0xECECEF),
                        onTile = onTile,
                        onBase = onBase,
                        widgetFill = widgetFill,
                        pastel = pastel,
                    )
            }
        }

        /** The base shade alone, for rows that need only it (iOS `ListColors.baseColor`, UtilitiesStyle.swift). */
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

        /** iOS `ListColors.onBase` (UtilitiesStyle.swift:340-344): [Contrast.textOn] the base shade, or Ledger's inverse ink. */
        public fun onBase(
            hex: String,
            style: ClearlistStyle,
            darkMode: Boolean,
        ): Color =
            if (style == ClearlistStyle.LEDGER) {
                ClearlistColors.of(ClearlistStyle.LEDGER, darkMode).onCta
            } else {
                Contrast.textOn(baseColor(hex, style, darkMode))
            }

        /** iOS `ListColors.onTile`, UtilitiesStyle.swift:295-297. */
        public fun onTile(
            hex: String,
            style: ClearlistStyle,
            darkMode: Boolean,
        ): Color = if (style == ClearlistStyle.TINT && darkMode) Rgb.fromHex(hex).mixed(Rgb.BLACK, 0.85).toColor() else Color.White
    }
}
