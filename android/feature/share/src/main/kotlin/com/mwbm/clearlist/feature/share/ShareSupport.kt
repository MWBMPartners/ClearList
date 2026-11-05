package com.mwbm.clearlist.feature.share

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.designsystem.type.AppFont

/*
 * The share sheet's look: iOS 26's Form in a sheet drawn by the system, not the app's style (the extension has none),
 * measured on docs/ios-reference/share/sharetarget-* (the iOS 26.5 simulator, 3×). In a sheet iOS draws the grouped
 * colours raised: #F2F2F7 and white cards, or #1C1C1E and #2C2C2E cards in dark mode, which the app's Native style
 * doesn't, so they're the share sheet's own here; the measures are the design system's Form's.
 */

/** The share sheet's colours (UIKit's elevated grouped backgrounds, labels and the system's blue). */
internal object ShareColors {
    @Composable
    @ReadOnlyComposable
    fun sheet(): Color = if (dark()) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)

    @Composable
    @ReadOnlyComposable
    fun card(): Color = if (dark()) Color(0xFF2C2C2E) else Color.White

    /** A Form's separators: a whole point, #E8E8E8 or #404043. */
    @Composable
    @ReadOnlyComposable
    fun separator(): Color = if (dark()) Color(0xFF404043) else Color(0xFFE8E8E8)

    @Composable
    @ReadOnlyComposable
    fun label(): Color = if (dark()) Color.White else Color.Black

    /** `.secondary`. */
    @Composable
    @ReadOnlyComposable
    fun secondary(): Color = if (dark()) Color(0x99EBEBF5) else Color(0x993C3C43)

    /** A text field's prompt (UIKit `placeholderText`). */
    @Composable
    @ReadOnlyComposable
    fun placeholder(): Color = ClearlistTheme.tokens.system.placeholder

    /** The extension has no accent colour of its own: the system's blue. */
    @Composable
    @ReadOnlyComposable
    fun blue(): Color = ClearlistTheme.tokens.system.blue

    /** UIKit's `tertiarySystemFill` (the compact date picker's capsule): #767680 at 12%, 24% in dark mode. */
    @Composable
    @ReadOnlyComposable
    fun tertiaryFill(): Color = Color(0xFF767680).copy(alpha = if (dark()) 0.24f else 0.12f)

    @Composable
    @ReadOnlyComposable
    private fun dark(): Boolean = ClearlistTheme.tokens.darkMode
}

/** Text in the system font (the extension's), [size] points, with San Francisco's line for the 17-point body. */
@Composable
@ReadOnlyComposable
internal fun systemText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle {
    val style = AppFont.app(ClearlistStyle.NATIVE, size, weight).copy(color = color)
    return if (size == 17f) style.copy(lineHeight = 22.sp) else style
}

/** An SF Symbol at [points], in [tint]. */
@Composable
internal fun Symbol(
    name: String,
    points: Float,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val drawable = ClearlistIcons.forSymbol(name) ?: return
    Image(painterResource(drawable), null, modifier.size((points * 1.25f).dp), colorFilter = ColorFilter.tint(tint))
}

/** iOS 26's toolbar glass as a flat surface: a soft shadow on light screens, a faint rim on dark ones. */
@Composable
internal fun Modifier.glass(shape: Shape): Modifier {
    val tokens = ClearlistTheme.tokens
    return if (tokens.darkMode) {
        background(Color(0xFF2C2C2E), shape).border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
    } else {
        shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.12f))
            .background(Color.White, shape)
    }
}

/**
 * The sheet's bar (iOS's inline navigation title with its toolbar): Cancel and the confirming button on glass, the
 * title centred between them when it fits there, else from the leading edge, cut short as UIKit's is.
 */
@Composable
internal fun SheetBar(
    title: String,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box { leading() }
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = systemText(17f, ShareColors.label(), FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box { trailing() }
        },
        modifier = Modifier.fillMaxWidth().height(SHEET_BAR_HEIGHT).padding(horizontal = 16.dp),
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
 * A bar's text button on iOS 26's glass capsule, 44 tall. Off, it does nothing and TalkBack says so, but it's drawn as
 * it is on: iOS 26 draws a sheet's disabled confirmation button undimmed (sharetarget-nolists' Add).
 */
@Composable
internal fun SheetButton(
    text: String,
    modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal,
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
    ) { BasicText(text, style = systemText(17f, ShareColors.label(), weight), maxLines = 1) }
}

/** A section's header (iOS 26's sentence-case Form headers), the first closer to the bar. */
@Composable
internal fun SectionHeader(
    text: String,
    first: Boolean,
) {
    BasicText(
        text,
        Modifier
            .fillMaxWidth()
            .padding(start = TEXT_INSET, end = TEXT_INSET, top = if (first) FIRST_HEADER_TOP else HEADER_TOP, bottom = HEADER_BOTTOM)
            .semantics { heading() },
        style = systemText(17f, ShareColors.label()),
    )
}

/** Where a section without a header starts. */
@Composable
internal fun SectionGap(first: Boolean) {
    Box(Modifier.height(if (first) FIRST_SECTION_TOP else SECTION_GAP))
}

/** A row's place in its section's card: which corners it rounds, and whether a separator follows. */
internal enum class RowPosition {
    ONLY,
    FIRST,
    MIDDLE,
    LAST,
    ;

    fun shape(): Shape =
        when (this) {
            ONLY -> RoundedCornerShape(CARD_RADIUS)
            FIRST -> RoundedCornerShape(topStart = CARD_RADIUS, topEnd = CARD_RADIUS)
            MIDDLE -> RectangleShape
            LAST -> RoundedCornerShape(bottomStart = CARD_RADIUS, bottomEnd = CARD_RADIUS)
        }

    val hasRowBelow: Boolean get() = this == FIRST || this == MIDDLE

    companion object {
        fun of(
            index: Int,
            count: Int,
        ): RowPosition =
            when {
                count <= 1 -> ONLY
                index == 0 -> FIRST
                index == count - 1 -> LAST
                else -> MIDDLE
            }
    }
}

/** A row on a section's card: at least 52 tall, its content 16 in, a point's separator below unless it's the last. */
@Composable
internal fun FormRow(
    position: RowPosition,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = position.shape()
    val separator = ShareColors.separator()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = CARD_INSET)
            .clip(shape)
            .background(ShareColors.card(), shape)
            .then(modifier)
            .drawBehind {
                if (position.hasRowBelow) {
                    val line = SEPARATOR.toPx()
                    val from = CARD_PADDING.toPx()
                    drawRect(separator, Offset(from, size.height - line), size.copy(width = size.width - from * 2, height = line))
                }
            }.heightIn(min = ROW_MIN_HEIGHT)
            .padding(horizontal = CARD_PADDING, vertical = ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * iOS 26's menu `Picker` in a row: its [title], then [value] and ⌃⌄ in the system's blue (after [leadingSymbol], drawn
 * in the label's colour); a tap opens every option, the chosen one ticked.
 */
@Composable
internal fun PickerRow(
    position: RowPosition,
    title: String,
    value: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    leadingSymbol: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    val blue = ShareColors.blue()
    // The whole row opens the menu: a touch target as tall as the row, where iOS's is the value alone.
    FormRow(position, modifier.clickable(interactionSource = null, indication = ripple(), role = Role.DropdownList) { open = true }) {
        BasicText(title, Modifier.weight(1f), style = systemText(17f, ShareColors.label()))
        Box {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                leadingSymbol?.let { Symbol(it, 17f, ShareColors.label()) }
                BasicText(
                    value,
                    Modifier.widthIn(max = 220.dp),
                    style = systemText(17f, blue),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Symbol("chevron.up.chevron.down", 13f, blue)
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                shape = RoundedCornerShape(14.dp),
                containerColor = ShareColors.card(),
            ) {
                options.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                    if (index == selectedIndex) Symbol("checkmark", 14f, ShareColors.label())
                                }
                                BasicText(option, style = systemText(17f, ShareColors.label()), maxLines = 1)
                            }
                        },
                        onClick = {
                            open = false
                            if (index != selectedIndex) onSelect(index)
                        },
                        trailingIcon = leadingSymbol?.let { symbol -> { Symbol(symbol, 17f, ShareColors.label()) } },
                        modifier = Modifier.semantics { selected = index == selectedIndex },
                    )
                }
            }
        }
    }
}

/** A column of rows as one card section. */
@Composable
internal fun Section(
    header: String?,
    first: Boolean,
    rows: List<@Composable (RowPosition) -> Unit>,
) {
    Column(Modifier.fillMaxWidth()) {
        if (header != null) SectionHeader(header, first) else SectionGap(first)
        rows.forEachIndexed { index, row -> row(RowPosition.of(index, rows.size)) }
    }
}

// iOS 26's Form, as the design system's Form measured it (core/designsystem component/Form.kt).
private val CARD_INSET = 16.dp
internal val CARD_PADDING: Dp = 16.dp
private val CARD_RADIUS = 26.dp
private val TEXT_INSET = 32.dp
private val FIRST_HEADER_TOP = 14.dp
private val HEADER_TOP = 28.dp
private val HEADER_BOTTOM = 10.5.dp
private val SECTION_GAP = 35.dp
private val ROW_VERTICAL_PADDING = 14.5.dp
private val ROW_MIN_HEIGHT = 52.dp
private val SEPARATOR = 1.dp

/** iOS 26's bar: the content 66 below the sheet's top, the title and buttons 37 down (sharetarget-*, as settings-*). */
private val SHEET_BAR_HEIGHT = 66.dp
private val BAR_CENTRE = 37.dp

/** A first section without a header: its card 106 below the sheet's top (sharetarget-nolists, sharetarget-travel). */
private val FIRST_SECTION_TOP = 40.dp
