package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.AppStyle

/** A style's swatch in Settings ▸ Appearance (iOS `style-native` … `style-compact`, inventory §6). */
public fun styleTag(style: AppStyle): String = "style-${style.raw}"

/**
 * Settings ▸ Appearance's five styles as small previews (iOS `StylePicker`, ViewsComponentsStyleKit.swift:408-433),
 * spread evenly across the row: each drawn in its own colours and typeface (in the current Light & Dark), the chosen
 * one ringed in the current style's accent with its name in the accent. Choosing one plays the light haptic and
 * restyles the app at once. TalkBack reads "Native: Clean, familiar lists" and which one is chosen. At a font scale where
 * a name is wider than its share of the row, each swatch takes the widest name's room and the row scrolls sideways,
 * rather than cut a name off (M14a).
 */
@Composable
internal fun StylePicker(
    selection: AppStyle,
    onSelect: (AppStyle) -> Unit,
) {
    val haptics = rememberClearlistHaptics()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth
        val gap = with(LocalDensity.current) { NAME_GAP.roundToPx() }
        Layout(
            content = { StyleChoices(selection, onSelect, haptics) },
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        ) { measurables, constraints ->
            val share = available / measurables.size
            val widest = measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
            val slot = if (widest > share) widest + gap else share
            val placeables = measurables.map { it.measure(Constraints(slot, slot, 0, constraints.maxHeight)) }
            layout(slot * placeables.size, placeables.maxOf { it.height }) {
                placeables.forEachIndexed { index, placeable -> placeable.placeRelative(slot * index, 0) }
            }
        }
    }
}

/** Each style's swatch, chosen with a tap. */
@Composable
private fun StyleChoices(
    selection: AppStyle,
    onSelect: (AppStyle) -> Unit,
    haptics: (ClearlistHaptic) -> Unit,
) {
    for (style in AppStyle.entries) {
        val design = ClearlistStyle.fromRaw(style.raw)
        val name = stringResource(design.displayName)
        val label = stringResource(R.string.settings_style_label, name, stringResource(design.summary))
        val chosen = style == selection
        Box(
            Modifier
                .testTag(styleTag(style))
                .selectable(selected = chosen, interactionSource = null, indication = null, role = Role.Button) {
                    haptics(ClearlistHaptic.LIGHT)
                    onSelect(style)
                }.clearAndSetSemantics {
                    contentDescription = label
                    selected = chosen
                    role = Role.Button
                },
            contentAlignment = Alignment.TopCenter,
        ) { StyleSwatch(design, name, chosen) }
    }
}

/** A thumbnail of one style's Lists screen: its canvas, title and three rows (iOS `StyleSwatch`, :382-445). */
@Composable
private fun StyleSwatch(
    style: ClearlistStyle,
    name: String,
    isSelected: Boolean,
) {
    val current = ClearlistTheme.tokens
    val theme = ClearlistTokens.of(style, current.darkMode)
    val shape = RoundedCornerShape(SWATCH_RADIUS)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .size(SWATCH_WIDTH, SWATCH_HEIGHT)
                .background(theme.colors.canvas, shape)
                .border(
                    if (isSelected) 2.5.dp else 1.dp,
                    if (isSelected) current.colors.accent else current.colors.separator,
                    shape,
                ).padding(6.dp),
        ) {
            SwatchStack {
                Box(
                    Modifier
                        .padding(bottom = 2.dp)
                        .size(20.dp, 4.dp)
                        .background(theme.colors.text, RoundedCornerShape(2.dp)),
                )
                for ((hex, width) in SAMPLE) RowSample(theme, hex, width)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .alpha(if (style == ClearlistStyle.NATIVE || style == ClearlistStyle.COMPACT) 0f else 1f)
                        .background(theme.colors.cta, StyleMetrics.Capsule),
                )
            }
        }
        BasicText(
            name,
            style = swatchLabel(style).copy(color = if (isSelected) current.colors.accent else current.colors.text),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * The swatch's `VStack(alignment: .leading, spacing: 4)`: the title bar and rows from the top, then a `Spacer` and the
 * button bar at the foot. Taller than the swatch (Tint's washed rows are), SwiftUI lets it overflow evenly above and
 * below rather than squeezing the last child, so this does too.
 */
@Composable
private fun SwatchStack(content: @Composable () -> Unit) {
    Layout(content) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        val gap = 4.dp.roundToPx()
        // One gap more than between the children: the Spacer before the button bar is a child of its own.
        val fixed = placeables.sumOf { it.height } + gap * placeables.size
        val height = constraints.maxHeight
        val spacer = (height - fixed).coerceAtLeast(0)
        layout(constraints.maxWidth, height) {
            var y = ((height - fixed) / 2).coerceAtMost(0)
            placeables.forEachIndexed { index, placeable ->
                if (index == placeables.lastIndex) y += spacer + gap
                placeable.placeRelative(0, y)
                y += placeable.height + gap
            }
        }
    }
}

/** One list row in a swatch, as that style draws its rows. */
@Composable
private fun RowSample(
    theme: ClearlistTokens,
    hex: String,
    width: Float,
) {
    val colors = theme.listColors(hex)
    val text = theme.colors.text
    val bar = @Composable {
        Box(Modifier.size(28.dp * width, 3.dp).background(text.copy(alpha = 0.75f), RoundedCornerShape(1.5.dp)))
    }
    when (theme.style) {
        ClearlistStyle.NATIVE ->
            SampleRow(Modifier.background(theme.colors.surface, RoundedCornerShape(3.dp)).padding(4.dp)) {
                Box(Modifier.size(7.dp).background(colors.tile, RoundedCornerShape(2.dp)))
                bar()
            }
        ClearlistStyle.LEDGER ->
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                bar()
                Box(Modifier.fillMaxWidth().height(1.dp).background(theme.colors.separator))
            }
        ClearlistStyle.TINT ->
            SampleRow(Modifier.background(colors.wash, RoundedCornerShape(4.dp)).padding(4.dp)) {
                Box(Modifier.size(8.dp).background(colors.tile, RoundedCornerShape(2.dp)))
                bar()
            }
        ClearlistStyle.SOFT ->
            SampleRow(Modifier.background(theme.colors.surface, RoundedCornerShape(5.dp)).padding(5.dp)) {
                Box(Modifier.size(5.dp).background(colors.base, CircleShape))
                bar()
            }
        ClearlistStyle.COMPACT ->
            SampleRow(Modifier.padding(vertical = 1.dp)) {
                Box(Modifier.size(4.dp).background(colors.base, RoundedCornerShape(1.dp)))
                bar()
            }
    }
}

@Composable
private fun SampleRow(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        content()
    }
}

/**
 * The swatch's name in that style's typeface, semibold 12 (iOS names the semibold face directly, so Ledger's isn't
 * set a step lighter as its other text is); the system font for Native.
 */
private fun swatchLabel(style: ClearlistStyle): TextStyle {
    val sans = AppFont.sans(style) ?: return TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
    val face = sans.semibold
    return TextStyle(fontFamily = face.fontFamily, fontWeight = face.weight, fontSynthesis = FontSynthesis.None, fontSize = 12.sp)
}

/** The three sample rows' colours and bar widths (green, pink, blue). */
private val SAMPLE: List<Pair<String, Float>> = listOf("#34C759" to 0.7f, "#FF2D55" to 0.85f, "#007AFF" to 0.55f)

private val SWATCH_WIDTH: Dp = 56.dp

/** Between two names when they take more than their share of the row. */
private val NAME_GAP: Dp = 12.dp
private val SWATCH_HEIGHT: Dp = 84.dp
private val SWATCH_RADIUS: Dp = 12.dp
