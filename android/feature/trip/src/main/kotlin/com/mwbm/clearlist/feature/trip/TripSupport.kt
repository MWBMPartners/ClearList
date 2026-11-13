package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import java.time.Instant

/**
 * An SF Symbol at [pointSize] in [tint] (SwiftUI `Image(systemName:).font(.app(size:))`): Material glyphs fill about four
 * fifths of their box, so the box is 1.25 x the point size, as the design system draws them. [scales]: it follows the font scale.
 */
@Composable
internal fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    scales: Boolean = true,
    contentDescription: String? = null,
) {
    val box = pointSize * SYMBOL_BOX
    val size: Dp = if (scales) with(LocalDensity.current) { box.sp.toDp() } else Dp(box)
    SymbolIcon(symbol, contentDescription, tint, modifier, size)
}

private const val SYMBOL_BOX = 1.25f

/** `Font.app(size:weight:)` in [color]: sizes in sp, so the text follows the system font scale (iOS `.appFont`, which scales with Dynamic Type). */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** Digits that keep their width (iOS `.monospacedDigit()`). */
@Composable
@ReadOnlyComposable
internal fun appNumber(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.appNumber(size, weight).copy(color = color)

/**
 * The "Know when to leave" card's place on today's Day page (iOS `DayPage`, ViewsTripDayView.swift:154-160), given whether a timed plan is
 * still to come. [TripRoot] puts the real card ([LeavePromptHost]) here; tests and screenshots supply their own, and nothing is shown
 * otherwise.
 */
internal val LocalLeavePrompt = compositionLocalOf<@Composable (hasUpcomingTimedPlan: Boolean) -> Unit> { {} }

/** The moment the screens read as now, replaceable so a screenshot or test shows a fixed time. */
internal val LocalTripNow = compositionLocalOf<() -> Instant> { { Instant.now() } }

/**
 * A weather symbol's colour on a card: iOS draws them multicolor (a yellow sun, grey clouds, blue rain); on the white and
 * grey cards the yellow and the light grey would vanish, so the sun and moon take the system orange and the clouds a grey that
 * reads on both appearances.
 */
@Composable
internal fun weatherTint(symbol: String): Color {
    val system = ClearlistTheme.tokens.system
    return when {
        symbol.contains("bolt") || symbol.contains("rain") || symbol.contains("drizzle") -> system.blue
        symbol.contains("snow") || symbol.contains("sleet") || symbol.contains("hail") || symbol.startsWith("wind") -> system.teal
        symbol.startsWith("thermometer.sun") || symbol.startsWith("sun") || symbol == "cloud.sun.fill" || symbol.startsWith("moon") ->
            system.orange
        else -> system.gray
    }
}
