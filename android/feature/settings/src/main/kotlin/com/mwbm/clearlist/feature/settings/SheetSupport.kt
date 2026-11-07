package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.glass
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.FontDesign

/**
 * A sheet bar's text button's label ([com.mwbm.clearlist.core.designsystem.component.SheetButton], "Done"): the
 * bar's 17 points in the style's text colour, on and off alike, as iOS 26 draws a sheet's disabled confirmation button
 * undimmed (loyalty-add-*'s Save with no card name).
 */
@Composable
@ReadOnlyComposable
internal fun sheetButtonText(): TextStyle = appText(17f, ClearlistTheme.colors.text)

/** A sheet bar's image button (a toolbar `Image(systemName:)` with an accessibility label): [symbol] in a 44-point glass circle. */
@Composable
internal fun SheetIconButton(
    symbol: String,
    label: String,
    onClick: () -> Unit,
) {
    val shape = StyleMetrics.Capsule
    Box(
        Modifier
            .size(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, ICON_BUTTON_POINTS, ClearlistTheme.colors.text) }
}

/** UIKit's (elevated) `systemBackground`, which a sheet shows where no Form or List draws the style's canvas: white, or #1C1C1E in dark. */
@Composable
@ReadOnlyComposable
internal fun systemSheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1C1C1E) else Color.White

/** A toolbar symbol's size: the bar's 17-point text style, a little larger as UIKit draws bar images (loyalty-*'s +). */
private const val ICON_BUTTON_POINTS = 19f

/** A pushed screen's back button: UIKit's `chevron.backward` in a 44-point glass circle (as Archive's). */
@Composable
internal fun SheetBackButton(
    label: String,
    onClick: () -> Unit,
) {
    val shape = StyleMetrics.Capsule
    Box(
        Modifier
            .size(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.ic_settings_back),
            contentDescription = null,
            modifier = Modifier.size(32.dp),
            colorFilter = ColorFilter.tint(ClearlistTheme.colors.text),
        )
    }
}

/**
 * An SF Symbol at [pointSize] in [tint] (SwiftUI `Image(systemName:).font(.app(size:))`): Material glyphs fill about
 * four fifths of their box, so the box is 1.25 × the point size, as the design system draws them; it follows the
 * font scale as the text beside it does.
 */
@Composable
internal fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val size: Dp = with(LocalDensity.current) { (pointSize * SYMBOL_BOX).sp.toDp() }
    SymbolIcon(symbol, contentDescription, tint, modifier, size)
}

private const val SYMBOL_BOX = 1.25f

/** `Font.app(size:weight:design:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
    design: FontDesign = FontDesign.DEFAULT,
): TextStyle = AppFont.app(size, weight, design).copy(color = color)

/**
 * iOS 26's bar ([com.mwbm.clearlist.core.designsystem.component.SheetBar]): content 66 below the sheet's top, the
 * title and Done 37 down (settings-*.png, as share-*.png).
 */
internal val BAR_HEIGHT = 66.dp
internal val BAR_CENTRE = 37.dp
