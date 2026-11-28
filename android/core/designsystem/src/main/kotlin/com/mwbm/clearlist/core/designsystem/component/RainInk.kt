package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.designsystem.SystemColors

/**
 * The rain chance's colour (iOS `RainInk`, UtilitiesWeather.swift; M3/M4 review item 14): system blue, darkened (lifted in
 * dark mode) in 2% steps until it reaches 4.5:1 against a day chip's 10% list-colour fill on any of the app's backgrounds,
 * whatever the list colour. Blue on that fill was about 4:1.
 */
public object RainInk {
    public const val MINIMUM_CONTRAST: Double = 4.5

    private val lightBackgrounds = listOf(Color(0xFFFFFFFF), Color(0xFFF2F2F7))
    private val darkBackgrounds = listOf(Color(0xFF000000), Color(0xFF1C1C1E), Color(0xFF232327), Color(0xFF2C2C2E))

    /** The screens a chip sits on in this appearance: iOS's, and every style's canvas and surface here. */
    public fun backgrounds(dark: Boolean): List<Color> =
        (if (dark) darkBackgrounds else lightBackgrounds) +
            ClearlistStyle.entries.flatMap { style ->
                val colors = ClearlistTokens.of(style, dark).colors
                listOf(colors.canvas, colors.surface)
            }

    /** Every fill a chip can have: 10% of the lightest or darkest list colour over each background. */
    public fun fills(dark: Boolean): List<Color> =
        backgrounds(dark).flatMap { background ->
            listOf(Color.White, Color.Black).map { it.copy(alpha = 0.10f).compositeOver(background) }
        }

    private val lightInk: Color by lazy(LazyThreadSafetyMode.NONE) { readable(SystemColors.of(false).blue, fills(false), Color.Black) }
    private val darkInk: Color by lazy(LazyThreadSafetyMode.NONE) { readable(SystemColors.of(true).blue, fills(true), Color.White) }

    /** The rain chance's text and drop colour in this appearance. */
    public fun color(dark: Boolean): Color = if (dark) darkInk else lightInk

    internal fun readable(
        ink: Color,
        fills: List<Color>,
        toward: Color,
    ): Color {
        fun passes(candidate: Color) = fills.all { FlipClockInk.contrast(candidate, it) >= MINIMUM_CONTRAST }
        if (passes(ink)) return ink
        for (step in 1..50) {
            val candidate = lerp(ink, toward, step * 0.02f)
            if (passes(candidate)) return candidate
        }
        return toward
    }
}
