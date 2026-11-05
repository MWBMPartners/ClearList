package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.FontDesign

/**
 * A sheet's navigation bar (iOS 26 inline title in a sheet's `NavigationStack`), as the other sheets draw it
 * (`:feature:sharing` SheetSupport.kt): glass buttons 16 in, the title centred between them, or from the leading edge
 * when it's too long to centre. It's [BAR_HEIGHT] tall, its title and buttons centred [BAR_CENTRE] below its top.
 */
@Composable
internal fun SheetBar(
    title: String,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    Layout(
        content = {
            Box { leading?.invoke() }
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = appText(17f, colors.text, FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box { trailing?.invoke() }
        },
        modifier = Modifier.fillMaxWidth().height(BAR_HEIGHT).padding(horizontal = 16.dp),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[2].measure(loose)
        val gap = 8.dp.roundToPx()
        val leadingEdge = if (start.width > 0) start.width + gap else 0
        val trailingEdge = constraints.maxWidth - if (end.width > 0) end.width + gap else 0
        val text = measurables[1].measure(loose.copy(maxWidth = (trailingEdge - leadingEdge).coerceAtLeast(0)))
        val margin = maxOf(leadingEdge, constraints.maxWidth - trailingEdge)
        val centred = (constraints.maxWidth - text.width) / 2
        val x = if (text.width <= constraints.maxWidth - 2 * margin) centred else leadingEdge
        layout(constraints.maxWidth, constraints.maxHeight) {
            val middle = BAR_CENTRE.roundToPx()
            start.placeRelative(0, middle - start.height / 2)
            text.placeRelative(x, middle - text.height / 2)
            end.placeRelative(constraints.maxWidth - end.width, middle - end.height / 2)
        }
    }
}

/**
 * A sheet bar's text button on iOS 26's glass capsule, 44 tall ("Done"). Off ([enabled] false, iOS `.disabled`) it
 * does nothing and TalkBack says so, but it's drawn as it is on: iOS 26 draws a sheet's disabled confirmation button
 * undimmed (loyalty-add-*'s Save with no card name).
 */
@Composable
internal fun SheetButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = StyleMetrics.Capsule
    Box(
        modifier
            .height(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = appText(17f, ClearlistTheme.colors.text), maxLines = 1) }
}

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

/** iOS 26's toolbar glass as a flat surface: a soft shadow on light screens, a faint rim on dark ones. */
@Composable
internal fun Modifier.glass(shape: Shape): Modifier {
    val tokens = ClearlistTheme.tokens
    return if (tokens.darkMode) {
        background(tokens.colors.field, shape).border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
    } else {
        shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.12f))
            .background(Color.White, shape)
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

/** iOS 26's bar: content 66 below the sheet's top, the title and Done 37 down (settings-*.png, as share-*.png). */
internal val BAR_HEIGHT = 66.dp
internal val BAR_CENTRE = 37.dp
