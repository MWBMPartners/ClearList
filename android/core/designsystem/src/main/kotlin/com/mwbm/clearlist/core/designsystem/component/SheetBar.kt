package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.type.AppFont

// A sheet's navigation bar and its glass buttons, as every sheet with a toolbar draws them (Item Details, Share List,
// Start Shopping, Settings, the list screen's sheets, the receipt scanner's, the share target's).

/**
 * iOS 26's toolbar glass as a flat surface: a soft shadow on light screens, a faint rim on dark ones, where it's
 * [darkFill] (the style's field; the receipt scanner and the share target, drawn in UIKit's colours whatever the
 * style, pass the system's #2C2C2E).
 */
@Composable
public fun Modifier.glass(
    shape: Shape,
    darkFill: Color = ClearlistTheme.colors.field,
): Modifier {
    val tokens = ClearlistTheme.tokens
    return if (tokens.darkMode) {
        background(darkFill, shape).border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
    } else {
        val lifted =
            shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.12f))
                .background(Color.White, shape)
        // On a white page (Ledger, Tint) the shadow alone barely shows the button; iOS's glass still reads there.
        if (tokens.colors.canvas == Color.White) lifted.border(0.5.dp, Color.Black.copy(alpha = 0.08f), shape) else lifted
    }
}

/**
 * A sheet's navigation bar (iOS 26 inline title in a sheet's `NavigationStack`): [leading] and [trailing] (glass
 * buttons, [SheetButton]) 16 in, and the title in [titleStyle] (the bar's 17-point semibold in the style's text colour
 * unless given), centred between them, or from the leading edge when it's too long to centre, as UIKit's inline title
 * does ("All Grocery / Shopping Items" beside Done starts at the leading edge, docs/ios-reference/components/more-*).
 * [centredOnly] keeps it centred, cut short between equal margins, as the receipt scanner's bars do. It's [height]
 * tall, its title and buttons centred [centre] below its top, or in its middle when null: iOS 26's bar sits a little
 * below the middle of the space it takes under the grabber (a Form sheet's is 66 with them 37 down, as Settings
 * measured it).
 */
@Composable
public fun SheetBar(
    title: String,
    height: Dp,
    centre: Dp? = null,
    titleStyle: TextStyle = AppFont.app(17f, FontWeight.SemiBold).copy(color = ClearlistTheme.colors.text),
    centredOnly: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Layout(
        content = {
            Box { leading?.invoke() }
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = titleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box { trailing?.invoke() }
        },
        modifier = Modifier.fillMaxWidth().height(height).padding(horizontal = 16.dp),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[2].measure(loose)
        val gap = 8.dp.roundToPx()
        val leadingEdge = if (start.width > 0) start.width + gap else 0
        val trailingEdge = constraints.maxWidth - if (end.width > 0) end.width + gap else 0
        val margin = maxOf(leadingEdge, constraints.maxWidth - trailingEdge)
        // Centred only, the title is cut short between equal margins; otherwise it may run from the leading edge.
        val room = if (centredOnly) constraints.maxWidth - 2 * margin else trailingEdge - leadingEdge
        val text = measurables[1].measure(loose.copy(maxWidth = room.coerceAtLeast(0)))
        val centred = (constraints.maxWidth - text.width) / 2
        val x = if (centredOnly || text.width <= constraints.maxWidth - 2 * margin) centred else leadingEdge
        layout(constraints.maxWidth, constraints.maxHeight) {
            val middle = centre?.roundToPx() ?: (constraints.maxHeight / 2)
            start.placeRelative(0, middle - start.height / 2)
            // The title first or last among the three, which only decides what draws over what.
            if (!centredOnly) text.placeRelative(x, middle - text.height / 2)
            end.placeRelative(constraints.maxWidth - end.width, middle - end.height / 2)
            if (centredOnly) text.placeRelative(x, middle - text.height / 2)
        }
    }
}

/**
 * A sheet bar's text button on iOS 26's glass capsule ([glass] on [glassDarkFill]), 44 tall, its [text] in [style].
 * Off ([enabled] false, iOS `.disabled`) it does nothing and TalkBack says so; it's drawn in [style] either way, as iOS
 * 26 draws a sheet's disabled confirmation button undimmed (name-*.png: Save with the field empty), so a bar that greys
 * one out gives it a greyed style.
 */
@Composable
public fun SheetButton(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glassDarkFill: Color = ClearlistTheme.colors.field,
    onClick: () -> Unit,
) {
    val shape = StyleMetrics.Capsule
    Box(
        modifier
            .height(44.dp)
            .glass(shape, glassDarkFill)
            .clip(shape)
            .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = style, maxLines = 1) }
}
