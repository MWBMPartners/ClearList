package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListMarkerKind
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.TextToken
import com.mwbm.clearlist.core.designsystem.hex
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.model.AccentColors

/**
 * One style's tokens on one card, for screenshot review beside the iOS screens: its name in its own type, every
 * colour token, the card, chips, button, add bar, section title, checkboxes, type ramp and list colours.
 */
@Composable
fun TokenSwatch() {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val metrics = tokens.metrics
    val style = tokens.style
    Column(
        Modifier
            .width(360.dp)
            .background(colors.canvas)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column {
            BasicText(
                stringResource(style.displayName),
                style = AppFont.app(AppTextStyle.TITLE2, FontWeight.Bold).copy(color = colors.text),
            )
            BasicText(
                "${stringResource(style.summary)} · ${if (tokens.darkMode) "dark" else "light"}",
                style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary),
            )
        }
        ColourGrid()
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(width = 120.dp, height = 56.dp)
                    .background(metrics.card.fill, metrics.card.shape)
                    .background(colors.accent.copy(alpha = metrics.card.accentWashAlpha), metrics.card.shape)
                    .then(metrics.card.border?.let { Modifier.border(1.dp, it, metrics.card.shape) } ?: Modifier)
                    .padding(10.dp),
            ) {
                BasicText("Card", style = token(metrics.home.name, colors.text))
            }
            Chip("Milk", selected = false)
            Chip("Eggs", selected = true)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .background(colors.accentFill, metrics.accentButton.shape)
                .padding(vertical = metrics.accentButton.verticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            BasicText("New list", style = token(metrics.accentButton.text, colors.onAccentFill))
        }
        AddBar()
        SectionTitle()
        ItemRows()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText("Lists", style = AppFont.app(AppTextStyle.LARGE_TITLE, FontWeight.Bold).copy(color = colors.text))
            BasicText("Things to do with the LOML", style = AppFont.app(AppTextStyle.HEADLINE).copy(color = colors.text))
            BasicText("13 items to get across 4 lists", style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary))
            BasicText("0123456789 · 51m", style = AppFont.appNumber(19f).copy(color = colors.text))
        }
        ListPalette()
    }
}

@Composable
private fun token(
    token: TextToken,
    color: Color,
): TextStyle {
    val style = ClearlistTheme.style
    val base = if (token.number) AppFont.appNumber(style, token.size, token.weight) else AppFont.app(style, token.size, token.weight)
    return base.copy(color = color, letterSpacing = token.tracking.sp)
}

@Composable
private fun ColourGrid() {
    val c = ClearlistTheme.colors
    val swatches =
        listOf(
            "canvas" to c.canvas,
            "surface" to c.surface,
            "field" to c.field,
            "addBar" to c.addBar,
            "separator" to c.separator,
            "rule" to c.rule,
            "text" to c.text,
            "textSecondary" to c.textSecondary,
            "textTertiary" to c.textTertiary,
            "accent" to c.accent,
            "accentFill" to c.accentFill,
            "onAccentFill" to c.onAccentFill,
            "cta" to c.cta,
            "onCTA" to c.onCta,
            "selection" to c.selection,
            "onSelection" to c.onSelection,
            "track" to c.track,
        )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        swatches.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (name, color) ->
                    Row(Modifier.width(160.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(width = 30.dp, height = 18.dp)
                                .background(color, RoundedCornerShape(4.dp))
                                .border(1.dp, c.separator, RoundedCornerShape(4.dp)),
                        )
                        Spacer(Modifier.width(6.dp))
                        BasicText("$name ${color.hex()}", style = AppFont.appNumber(10f).copy(color = c.textSecondary))
                    }
                }
            }
        }
    }
}

@Composable
private fun Chip(
    label: String,
    selected: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val chip = tokens.metrics.chip
    val fill = if (selected) tokens.colors.accent.copy(alpha = chip.selectedAlpha) else chip.fill
    Box(
        Modifier
            .background(fill, chip.shape)
            .then(if (!selected && chip.border != null) Modifier.border(1.dp, chip.border, chip.shape) else Modifier)
            .padding(horizontal = chip.horizontalPadding, vertical = chip.verticalPadding),
    ) {
        BasicText(label, style = AppFont.app(14f, FontWeight.Medium).copy(color = tokens.colors.text))
    }
}

@Composable
private fun AddBar() {
    val tokens = ClearlistTheme.tokens
    val bar = tokens.metrics.addBar
    val listBase = tokens.listBaseColor("#FF2D55")
    Row(
        Modifier
            .fillMaxWidth()
            .height(bar.height)
            .then(bar.fill?.let { Modifier.background(it, bar.shape) } ?: Modifier)
            .then(bar.border?.let { Modifier.border(1.dp, it, bar.shape) } ?: Modifier)
            .then(
                bar.topRule?.let { Modifier.background(it, RectangleShape).padding(top = 1.dp).background(tokens.colors.canvas) }
                    ?: Modifier,
            ).padding(start = bar.innerLeadingPadding, end = bar.innerTrailingPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SymbolIcon("plus", null, if (tokens.style == ClearlistStyle.LEDGER) tokens.colors.textSecondary else listBase, size = 20.dp)
        Spacer(Modifier.width(8.dp))
        BasicText(
            if (tokens.style == ClearlistStyle.TINT) "Add something…" else "Add an item…",
            style = token(bar.text, tokens.colors.textTertiary),
            modifier = Modifier.weight(1f),
        )
        SymbolIcon("camera", null, tokens.colors.textSecondary, Modifier.padding(horizontal = 7.dp), size = 22.dp)
        val micFill = if (bar.micFillIsListColor) listBase else tokens.colors.accentFill
        Box(
            Modifier
                .size(bar.micSize)
                .then(if (bar.micFilled) Modifier.background(micFill, bar.micShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            val glyph =
                when {
                    !bar.micFilled -> tokens.colors.textSecondary
                    bar.micFillIsListColor -> tokens.listColors("#FF2D55").onTile
                    else -> tokens.colors.onAccentFill
                }
            SymbolIcon("mic", null, glyph, size = 20.dp)
        }
    }
}

@Composable
private fun SectionTitle() {
    val tokens = ClearlistTheme.tokens
    val title = tokens.metrics.sectionTitle
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                if (title.uppercase) "PINNED" else "Pinned",
                style = token(title.text, tokens.colors.textSecondary),
                modifier = Modifier.weight(1f),
            )
            BasicText("13 open", style = token(title.detail, tokens.colors.textSecondary))
        }
        title.rule?.let {
            Spacer(Modifier.height(title.ruleGap))
            Box(Modifier.fillMaxWidth().height(1.dp).background(it))
        }
    }
}

@Composable
private fun ItemRows() {
    val tokens = ClearlistTheme.tokens
    val row = tokens.metrics.itemRow
    val box = tokens.metrics.checkbox
    val base = tokens.listBaseColor("#34C759")
    val shape = box.cornerRadius?.let { RoundedCornerShape(it) } ?: CircleShape
    Column {
        listOf("Milk" to false, "Sourdough" to true).forEach { (name, checked) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = row.minHeight).padding(vertical = row.verticalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(row.spacing),
            ) {
                Box(
                    Modifier
                        .size(box.size)
                        .then(
                            if (checked) {
                                Modifier.background(base, shape)
                            } else {
                                Modifier.border(box.strokeWidth, tokens.colors.textTertiary.copy(alpha = box.uncheckedStrokeAlpha), shape)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) SymbolIcon("checkmark", null, box.checkmark, size = box.size * 0.6f)
                }
                BasicText(
                    name,
                    style =
                        token(row.name, if (checked) tokens.colors.textSecondary else tokens.colors.text)
                            .copy(textDecoration = if (checked) TextDecoration.LineThrough else null),
                    modifier = Modifier.weight(1f),
                )
                if (!checked) {
                    Box(Modifier.background(tokens.colors.field, StyleMetrics.Capsule).padding(horizontal = 8.dp, vertical = 3.dp)) {
                        BasicText("2 kg", style = token(row.quantity, tokens.colors.textSecondary))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.separator))
        }
    }
}

@Composable
private fun ListPalette() {
    val tokens = ClearlistTheme.tokens
    val marker = tokens.metrics.listMarker
    val kinds = ListKind.all.distinctBy { it.colorHex }.take(10)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Native and Tint mark a list with its icon on a tile; the others' lists show their colour as ink on a wash.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            kinds.forEach { kind ->
                val colors = tokens.listColors(kind.colorHex)
                val size = 30.dp
                val tile = marker.kind == ListMarkerKind.TILE
                Box(
                    Modifier
                        .size(size)
                        .background(if (tile) colors.tile else colors.wash, RoundedCornerShape(size * marker.tileCornerFactor)),
                    contentAlignment = Alignment.Center,
                ) {
                    SymbolIcon(kind.symbol, null, if (tile) colors.onTile else colors.ink, size = size * marker.iconScale)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            tokens.let { t ->
                AccentColors.presets.forEach { preset ->
                    val colors = t.listColors(preset.hex)
                    Box(
                        Modifier.size(width = 30.dp, height = 22.dp).background(colors.wash, RoundedCornerShape(6.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (marker.kind) {
                            ListMarkerKind.SQUARE ->
                                Box(
                                    Modifier.size(marker.squareSize).background(colors.base, RoundedCornerShape(marker.squareRadius)),
                                )
                            else -> Box(Modifier.size(marker.dotSize).background(colors.base, CircleShape))
                        }
                    }
                }
            }
        }
    }
}
