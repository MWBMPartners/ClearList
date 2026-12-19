package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * WCAG 2 contrast, and the text that reads on a fill (iOS `RGB.luminance`, `RGB.contrast(with:)`, `RGB.textOnFill` and
 * `Color.textOnFill(in:)`, UtilitiesStyle.swift:376-404).
 */
public object Contrast {
    /** WCAG AA for text under 18 pt (14 pt bold). */
    public const val AA_TEXT: Double = 4.5

    /** WCAG 2 relative luminance of an opaque sRGB colour: 0 for black, 1 for white. */
    public fun luminance(color: Color): Double {
        fun linear(value: Float): Double = value.toDouble().let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    }

    /** WCAG 2 contrast ratio of [a] and [b], 1…21. */
    public fun ratio(
        a: Color,
        b: Color,
    ): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /**
     * Text on [fill]: white where it reads at [AA_TEXT], else black, which then reads at 4.6:1 or more (the two cross at
     * 4.58:1).
     */
    public fun textOn(fill: Color): Color = if (1.05 / (luminance(fill) + 0.05) >= AA_TEXT) Color.White else Color.Black

    /**
     * [color], or the nearest mix toward black (a light [background]) or white (a dark one), in 2% steps, that reaches
     * [minimum] against [background] (iOS `AccentContrast.readable`, ModelsShoppingActivity.swift). Each step is rounded to
     * whole bytes, as iOS's `hex` rounds it, so both platforms land on the same shade.
     */
    public fun readable(
        color: Rgb,
        background: Rgb,
        minimum: Double,
    ): Rgb {
        fun ratio(candidate: Rgb) = ratio(candidate.toColor(), background.toColor())
        if (ratio(color) >= minimum) return color
        val target = if (luminance(background.toColor()) > 0.5) Rgb.BLACK else Rgb.WHITE
        for (step in 1..50) {
            val candidate = Rgb.fromHex(color.mixed(target, step * 0.02).hex)
            if (ratio(candidate) >= minimum) return candidate
        }
        return target
    }
}
