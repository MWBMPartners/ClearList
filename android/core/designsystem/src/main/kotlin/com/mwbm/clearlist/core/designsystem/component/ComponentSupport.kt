package com.mwbm.clearlist.core.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.TextToken
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign

/**
 * The box a Material Symbol needs to draw as large as an SF Symbol set at [pointSize] (SwiftUI
 * `Image(systemName:).font(.app(size:))`). Material glyphs fill about four fifths of their box; SF glyphs are about
 * the font's size. [scales]: the icon sits in a line of text and grows with the font scale as the text does; false
 * for icons in fixed frames (a checkbox, a tile).
 */
@Composable
@ReadOnlyComposable
internal fun symbolSize(
    pointSize: Float,
    scales: Boolean = true,
): Dp {
    val box = pointSize * SYMBOL_BOX
    return if (scales) with(LocalDensity.current) { box.sp.toDp() } else box.dp
}

/** A Material Symbol's box per point of SF Symbol size. */
internal const val SYMBOL_BOX: Float = 1.25f

/** An SF Symbol at [pointSize] in [tint]; draws nothing for a name the design system doesn't know. */
@Composable
public fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    scales: Boolean = true,
    contentDescription: String? = null,
) {
    val drawable = ClearlistIcons.forSymbol(symbol) ?: return
    DrawableSymbol(drawable, symbolSize(pointSize, scales), tint, modifier, contentDescription)
}

@Composable
internal fun DrawableSymbol(
    @DrawableRes drawable: Int,
    size: Dp,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Image(
        painter = painterResource(drawable),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        colorFilter = ColorFilter.tint(tint),
    )
}

/** A [TextToken] in the current style's typeface (its monospace or tabular digits for numbers), in [color]. */
@Composable
@ReadOnlyComposable
internal fun TextToken.style(color: Color): TextStyle {
    val style = ClearlistTheme.style
    val base = if (number) AppFont.appNumber(style, size, weight) else AppFont.app(style, size, weight)
    return base.copy(color = color, letterSpacing = tracking.sp)
}

/** `Font.app(size:weight:design:)` in [color]. */
@Composable
@ReadOnlyComposable
public fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
    design: FontDesign = FontDesign.DEFAULT,
): TextStyle = AppFont.app(size, weight, design).copy(color = color)

/** `Font.app(_:weight:)`: a SwiftUI text style at the size the current style sets it, in [color]. */
@Composable
@ReadOnlyComposable
public fun appText(
    textStyle: AppTextStyle,
    color: Color,
    weight: FontWeight? = null,
): TextStyle = AppFont.app(textStyle, weight).copy(color = color)
