package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.model.AppStyle
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A list's colours on the wrist, in the app's style (docs/widgets/DESIGN.md §3.3 "Watch, on the wrist" and "Wear tiles", W6).
 * The wrist is always dark, so only the dark shades are here. A port of the dark half of `ListColors` (`:core:designsystem`, which
 * the watch app can't carry: its fonts and Material 3 for phones are 3 MB), pinned by `WatchStyleColorsTest` to §3.5's table so
 * the two can't drift. Colours are `0xAARRGGBB` ints.
 */
public object WatchStyleColors {
    /** The dark `surface` of a style (`ClearlistColors`), which Soft's and Compact's rows and chips are filled with. */
    public fun surface(style: AppStyle): Int =
        when (style) {
            AppStyle.NATIVE -> 0xFF222223.toInt() // watchOS's own platter (the watch's Native row)
            AppStyle.LEDGER -> 0xFF111111.toInt()
            AppStyle.TINT -> 0xFF18181D.toInt()
            AppStyle.SOFT -> 0xFF232327.toInt()
            AppStyle.COMPACT -> 0xFF1A1A1E.toInt()
        }

    /** The dark `separator` token: Ledger's 0.5 dp rules between rows. */
    public fun separator(style: AppStyle): Int =
        when (style) {
            AppStyle.NATIVE -> 0xFF38383A.toInt()
            AppStyle.LEDGER -> 0xFF2A2A2A.toInt()
            AppStyle.TINT -> 0xFF26262C.toInt()
            AppStyle.SOFT -> 0xFF2E2E33.toInt()
            AppStyle.COMPACT -> 0xFF2A2A30.toInt()
        }

    /** The dark `text` token. */
    public fun text(style: AppStyle): Int =
        when (style) {
            AppStyle.NATIVE -> 0xFFFFFFFF.toInt()
            AppStyle.LEDGER -> 0xFFEDEDED.toInt()
            AppStyle.TINT -> 0xFFF2F2F5.toInt()
            AppStyle.SOFT -> 0xFFEFEFF2.toInt()
            AppStyle.COMPACT -> 0xFFECECEF.toInt()
        }

    /** The dark `textSecondary` token (Native keeps watchOS's `.secondary`, #8E8E93). */
    public fun secondary(style: AppStyle): Int =
        when (style) {
            AppStyle.NATIVE -> 0xFF8E8E93.toInt()
            AppStyle.LEDGER -> 0xFFA3A3A3.toInt()
            AppStyle.TINT -> 0xFFA6A6B0.toInt()
            AppStyle.SOFT -> 0xFFA1A0A8.toInt()
            AppStyle.COMPACT -> 0xFFA0A0A8.toInt()
        }

    /** Tint's row: the list's `widgetFill` in dark mode, white text on it at 6:1 or better (W6). */
    public fun widgetFill(hex: String): Int {
        val rgb = Rgb.of(hex)
        val light = readable(Rgb.of(rgb.mixed(Rgb.BLACK, 0.28).hex()), Rgb.WHITE, WIDGET_FILL_CONTRAST)
        return light.mixed(TINT_DARK_CANVAS, 0.3).argb()
    }

    /** Soft's pastel in dark mode: 30% toward white (W6). */
    public fun pastel(hex: String): Int = Rgb.of(hex).mixed(Rgb.WHITE, 0.3).argb()

    /** `ListColors.base` in dark mode: checkboxes, rings and dots (Ledger draws white). */
    public fun base(
        hex: String,
        style: AppStyle,
    ): Int {
        val rgb = Rgb.of(hex)
        return when (style) {
            AppStyle.NATIVE -> rgb.mixed(Rgb.WHITE, 0.15)
            AppStyle.LEDGER -> return 0xFFEDEDED.toInt()
            AppStyle.TINT -> rgb.mixed(Rgb.WHITE, 0.18)
            AppStyle.SOFT -> rgb.mixed(Rgb.WHITE, 0.3)
            AppStyle.COMPACT -> rgb.mixed(Rgb.WHITE, 0.2)
        }.argb()
    }

    /**
     * The colour of a ring, arc or tick on the wrist: `base` (white for Ledger, §3.3), Soft's pastel, and for Native the list's own
     * colour, as the watch has always drawn it.
     */
    public fun ring(
        hex: String,
        style: AppStyle,
    ): Int =
        when (style) {
            AppStyle.NATIVE -> HexColor.argb(hex).toInt()
            AppStyle.LEDGER -> 0xFFFFFFFF.toInt()
            AppStyle.SOFT -> pastel(hex)
            else -> base(hex, style)
        }

    private const val WIDGET_FILL_CONTRAST = 6.0
    private val TINT_DARK_CANVAS = Rgb.of("#121216")

    private class Rgb(
        val r: Double,
        val g: Double,
        val b: Double,
    ) {
        fun mixed(
            other: Rgb,
            amount: Double,
        ) = Rgb(r + (other.r - r) * amount, g + (other.g - g) * amount, b + (other.b - b) * amount)

        private fun byte(v: Double) = Math.round(v.coerceIn(0.0, 1.0) * 255).toInt()

        fun hex(): String = "#%02X%02X%02X".format(byte(r), byte(g), byte(b))

        fun argb(): Int = 0xFF shl 24 or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)

        companion object {
            val BLACK = Rgb(0.0, 0.0, 0.0)
            val WHITE = Rgb(1.0, 1.0, 1.0)

            /** "#RRGGBB"; anything else is mid grey (as `Rgb.fromHex`). */
            fun of(hex: String): Rgb {
                val digits = hex.trim { !it.isLetterOrDigit() }
                if (digits.length != 6 || digits.any { Character.digit(it, 16) < 0 || it.code > 0x7F }) return Rgb(0.5, 0.5, 0.5)
                val v = digits.toInt(16)
                return Rgb((v shr 16 and 0xFF) / 255.0, (v shr 8 and 0xFF) / 255.0, (v and 0xFF) / 255.0)
            }
        }
    }

    private fun luminance(c: Rgb): Double {
        fun lin(v: Double) = if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

        // The colour as bytes, as the designsystem measures it.
        fun q(v: Double) = (v.coerceIn(0.0, 1.0) * 255).roundToInt() / 255.0
        return 0.2126 * lin(q(c.r)) + 0.7152 * lin(q(c.g)) + 0.0722 * lin(q(c.b))
    }

    private fun ratio(
        a: Rgb,
        b: Rgb,
    ): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    private fun readable(
        color: Rgb,
        background: Rgb,
        minimum: Double,
    ): Rgb {
        if (ratio(color, background) >= minimum) return color
        val target = if (luminance(background) > 0.5) Rgb.BLACK else Rgb.WHITE
        for (step in 1..50) {
            val candidate = Rgb.of(color.mixed(target, step * 0.02).hex())
            if (ratio(candidate, background) >= minimum) return candidate
        }
        return target
    }
}
