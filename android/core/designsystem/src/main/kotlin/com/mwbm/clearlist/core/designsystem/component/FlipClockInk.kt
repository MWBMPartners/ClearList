package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import kotlin.math.pow

/**
 * The flip clock's digit colour (iOS `AccentContrast.readable`, the fixed M3): the list's accent, mixed toward black on
 * a light card (white on a dark one) in 2% steps until it reaches 3:1 against the card and against its 7% darker bottom half (the contrast large text needs).
 * iOS's first version drew Amber (#FFCC00) at about 2.4:1 on white. Ledger passes its theme accent, not a list colour.
 */
internal object FlipClockInk {
    const val MIN_CONTRAST: Double = 3.0

    /** WCAG relative luminance, sRGB-linear with the 0.03928 threshold. */
    fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val v = value.toDouble()
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    fun contrast(
        a: Color,
        b: Color,
    ): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    /** The bottom half of a card is 7% darker than the card (the flap's `Color.Black.copy(alpha = 0.07)`). */
    const val BOTTOM_HALF_DARKNESS: Float = 0.07f

    /** The card's bottom half. */
    fun bottomHalf(card: Color): Color = lerp(card, Color.Black, BOTTOM_HALF_DARKNESS)

    private fun legibleOn(
        ink: Color,
        card: Color,
    ): Boolean = contrast(ink, card) >= MIN_CONTRAST && contrast(ink, bottomHalf(card)) >= MIN_CONTRAST

    fun legible(
        accent: Color,
        card: Color,
    ): Color {
        val opaque = accent.compositeOver(card)
        if (legibleOn(opaque, card)) return opaque
        val toward = if (luminance(card) > 0.5) Color.Black else Color.White
        for (step in 1..50) {
            val candidate = lerp(opaque, toward, step * 0.02f)
            if (legibleOn(candidate, card)) return candidate
        }
        return toward
    }
}
