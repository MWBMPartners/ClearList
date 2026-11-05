package com.mwbm.clearlist.feature.settings

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.LabelValueRow
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

// iOS 26's inset-grouped Form as Settings draws it (`styledList` and `styledRow`, UtilitiesStyle.swift:492-517), as the
// share sheet's lists (`:feature:sharing` GroupedList.kt), measured against docs/ios-reference/settings/settings-*.

/** A row's place in its section's card (iOS `RowPosition`): which corners it rounds, and whether a separator follows. */
internal enum class RowPosition {
    ONLY,
    FIRST,
    MIDDLE,
    LAST,
    ;

    fun shape(radius: Dp): Shape =
        when (this) {
            ONLY -> RoundedCornerShape(radius)
            FIRST -> RoundedCornerShape(topStart = radius, topEnd = radius)
            MIDDLE -> RectangleShape
            LAST -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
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

/** One section of the form: its header (with an icon, as iOS's `Label` headers), its rows, and its footer. */
@Immutable
internal class FormSection(
    val header: String?,
    val rows: List<@Composable (RowPosition) -> Unit>,
    val headerSymbol: String? = null,
    val footer: String? = null,
)

/** The sections one after another, spaced as iOS spaces them (closer after a footer, which already leaves room). */
@Composable
internal fun FormSections(sections: List<FormSection>) {
    sections.forEachIndexed { index, section ->
        if (section.rows.isNotEmpty()) {
            Section(section, first = index == 0, afterFooter = index > 0 && sections[index - 1].footer != null)
        }
    }
}

@Composable
private fun Section(
    section: FormSection,
    first: Boolean,
    afterFooter: Boolean,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth()) {
        val top =
            when {
                first -> FIRST_HEADER_TOP
                afterFooter -> HEADER_TOP_AFTER_FOOTER
                else -> HEADER_TOP
            }
        if (section.header != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = TEXT_INSET, end = TEXT_INSET, top = top, bottom = HEADER_BOTTOM)
                    .semantics(mergeDescendants = true) { heading() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                section.headerSymbol?.let { symbol ->
                    Box(Modifier.width(HEADER_ICON_WIDTH), contentAlignment = Alignment.CenterStart) { Symbol(symbol, 17f, colors.text) }
                }
                BasicText(section.header, style = body(colors.text))
            }
        } else {
            Spacer(
                Modifier.height(
                    if (first) {
                        FIRST_HEADER_TOP
                    } else if (afterFooter) {
                        SECTION_GAP_AFTER_FOOTER
                    } else {
                        SECTION_GAP
                    },
                ),
            )
        }
        section.rows.forEachIndexed { index, row -> row(RowPosition.of(index, section.rows.size)) }
        if (section.footer != null) {
            BasicText(
                section.footer,
                Modifier.fillMaxWidth().padding(start = TEXT_INSET, end = TEXT_INSET, top = FOOTER_TOP),
                style = body(colors.text),
            )
        }
    }
}

/**
 * A row on a section's card: at least 52 tall, its content 16 in and padded [vertical] above and below, a hairline
 * below unless it's the last, starting [separatorStart] in from the card's edge (where the row's text starts, as iOS
 * aligns it) and stopping 16 short of the far edge.
 */
@Composable
internal fun FormRow(
    position: RowPosition,
    modifier: Modifier = Modifier,
    separatorStart: Dp = CARD_PADDING,
    vertical: Dp = ROW_VERTICAL_PADDING,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = position.shape(CARD_RADIUS)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = CARD_INSET)
            .clip(shape)
            .background(cardColor(), shape)
            .then(modifier)
            .separator(position, separatorStart)
            .heightIn(min = ROW_MIN_HEIGHT)
            .padding(horizontal = CARD_PADDING, vertical = vertical),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * A row with iOS swipe actions in a Form (SwiftUI `.swipeActions(edge: .trailing, allowsFullSwipe: false)` on a
 * section's row, or [allowsFullSwipe] for `.onDelete`'s, where a full swipe deletes): the row slides inside its card, which clips it and the [trailing] buttons it reveals to its rounded
 * corners; TalkBack offers each button as an action of the row ([SwipeActionsRow]).
 */
@Composable
internal fun SwipeFormRow(
    position: RowPosition,
    trailing: List<SwipeAction>,
    modifier: Modifier = Modifier,
    separatorStart: Dp = CARD_PADDING,
    vertical: Dp = ROW_VERTICAL_PADDING,
    allowsFullSwipe: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = position.shape(CARD_RADIUS)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = CARD_INSET)
            .clip(shape),
    ) {
        SwipeActionsRow(modifier, trailing = trailing, allowsFullSwipeTrailing = allowsFullSwipe) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(cardColor())
                    .separator(position, separatorStart)
                    .heightIn(min = ROW_MIN_HEIGHT)
                    .padding(horizontal = CARD_PADDING, vertical = vertical),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/** A row's title: iOS `Label(title, systemImage:)`, its icon in a 40-point column, or plain text. */
@Composable
internal fun RowScope.RowTitle(
    title: String,
    symbol: String?,
    color: Color = ClearlistTheme.colors.text,
    style: TextStyle = body(color),
) {
    if (symbol != null) {
        Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) { Symbol(symbol, 17f, color) }
    }
    BasicText(title, Modifier.weight(1f), style = style)
}

/**
 * A switch's row (iOS `Toggle` in a Form): the title, with an icon or a caption below it, and the switch at the
 * trailing edge. The whole row toggles, as Android's settings rows do, and TalkBack reads it as one switch. iOS draws a
 * `Label` inside a `VStack` with its icon above the title ("Find Receipts in Photos"), so [iconAbove] does too. Off
 * ([enabled] false, iOS `.disabled`), it can't be changed and draws at half strength.
 */
@Composable
internal fun ToggleRow(
    position: RowPosition,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    symbol: String? = null,
    caption: String? = null,
    iconAbove: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val inline = symbol != null && !iconAbove
    val vertical = if (caption != null) CAPTION_ROW_PADDING else SWITCH_ROW_PADDING
    FormRow(
        position,
        modifier
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .then(if (enabled) Modifier else Modifier.alpha(DISABLED_ALPHA)),
        separatorStart = if (inline) CARD_PADDING + LABEL_ICON_WIDTH else CARD_PADDING,
        vertical = vertical,
    ) {
        // The switch goes under the title when the title's longest word won't fit beside it (the largest font and
        // display size split "Automation" there).
        LabelValueRow(
            // As tall as the row inside its padding, so the icon centres on the row as it did in a Row.
            Modifier.weight(1f).heightIn(min = ROW_MIN_HEIGHT - vertical * 2),
            gap = SWITCH_GAP,
            label = {
                if (caption != null || iconAbove) {
                    Column(verticalArrangement = Arrangement.spacedBy(CAPTION_SPACING)) {
                        if (iconAbove && symbol != null) Symbol(symbol, 17f, colors.text)
                        BasicText(title, style = body(colors.text))
                        caption?.let { BasicText(it, style = textStyle(AppTextStyle.CAPTION, secondaryText())) }
                    }
                } else {
                    RowTitle(title, symbol.takeIf { inline })
                }
            },
        ) { Switch(checked) }
    }
}

/**
 * iOS 26's switch, drawn: a 63 × 28 capsule in the style's accent when on (iOS's `.tint(theme.accent)`) and grey when
 * off, with a 37 × 24 white thumb that slides across (measured on settings-1-*). It's only a picture: its row is the
 * control.
 */
@Composable
internal fun Switch(checked: Boolean) {
    val tokens = ClearlistTheme.tokens
    // Off, UIKit's grey whatever the style (settings-1-*: #C5C5C7 light, #5A5A5E dark); the thumb white in both.
    val track =
        if (checked) {
            tokens.colors.accent
        } else if (tokens.darkMode) {
            Color(0xFF5A5A5E)
        } else {
            Color(0xFFC5C5C7)
        }
    val thumbX by animateDpAsState(
        if (checked) SWITCH_WIDTH - THUMB_WIDTH - THUMB_INSET else THUMB_INSET,
        tween(SWITCH_MILLIS),
        label = "switch",
    )
    Box(
        Modifier
            .size(SWITCH_WIDTH, SWITCH_HEIGHT)
            .background(track, StyleMetrics.Capsule),
    ) {
        Box(
            Modifier
                .offset { IntOffset(thumbX.roundToPx(), THUMB_INSET.roundToPx()) }
                .size(THUMB_WIDTH, SWITCH_HEIGHT - THUMB_INSET * 2)
                .shadow(
                    1.5.dp,
                    StyleMetrics.Capsule,
                    ambientColor = Color.Black.copy(alpha = 0.12f),
                    spotColor = Color.Black.copy(alpha = 0.12f),
                ).background(Color.White, StyleMetrics.Capsule),
        )
    }
}

/**
 * A tappable row (iOS `Button` or `NavigationLink` in a Form): the title with its icon, then [value] (a
 * `LabeledContent`'s, which iOS 26 sets in the text colour, as settings-0's "£ GBP") and, for a push, the chevron. Off,
 * it greys out, as iOS dims a disabled button. Its separator starts under its title, or at [separatorStart] (iOS 26
 * starts the one above a row whose text starts further out there: settings-1's Store Locations over Find Receipts).
 */
@Composable
internal fun ActionRow(
    position: RowPosition,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: String? = null,
    value: String? = null,
    chevron: Boolean = false,
    enabled: Boolean = true,
    titleStyle: TextStyle? = null,
    role: Role = Role.Button,
    valueStyle: TextStyle? = null,
    separatorStart: Dp = if (symbol != null) CARD_PADDING + LABEL_ICON_WIDTH else CARD_PADDING,
) {
    val colors = ClearlistTheme.colors
    val color = if (enabled) colors.text else secondaryText()
    FormRow(
        position,
        modifier.clickable(enabled = enabled, role = role, onClick = onClick),
        separatorStart = separatorStart,
    ) {
        RowTitle(title, symbol, color, titleStyle?.copy(color = color) ?: body(color))
        value?.let {
            Spacer(Modifier.width(8.dp))
            // A disabled button dims its whole label, a secondary value with it (settings-4's "Empty").
            val style = valueStyle ?: body(colors.text)
            BasicText(
                it,
                style = if (enabled) style else style.copy(color = style.color.copy(alpha = style.color.alpha * DISABLED_ALPHA)),
                maxLines = 1,
            )
        }
        if (chevron) {
            Spacer(Modifier.width(CHEVRON_GAP))
            Symbol("chevron.right", 17f, tertiaryLabel())
        }
    }
}

/** A row showing a value it doesn't change (iOS `HStack { Text; Spacer; Text }`: Version). */
@Composable
internal fun ValueRow(
    position: RowPosition,
    title: String,
    value: String,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, Modifier.semantics(mergeDescendants = true) {}) {
        BasicText(title, Modifier.weight(1f), style = body(colors.text))
        // SwiftUI's Spacer keeps 8 points: at the largest font size "Version" ran into "1.0 (1)".
        Spacer(Modifier.width(8.dp))
        BasicText(value, style = body(secondaryText()), maxLines = 1)
    }
}

/**
 * iOS's `.secondary` in a Form row: the style's text colour at half strength over the card (settings-*: #7F7F7F in
 * Native light, #888888 in Ledger, #8E8E8F in Native dark), also how a disabled button greys out.
 */
@Composable
@ReadOnlyComposable
internal fun secondaryText(): Color = ClearlistTheme.colors.text.copy(alpha = 0.5f)

/** UIKit's `tertiaryLabel`, a navigation row's chevron: the same in every style. */
@Composable
@ReadOnlyComposable
internal fun tertiaryLabel(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x4DEBEBF5) else Color(0x4D3C3C43)

/** The card's fill: the style's surface, Tint's field grey (its canvas is white; UtilitiesStyle.swift:513-514). */
@Composable
@ReadOnlyComposable
internal fun cardColor(): Color {
    val tokens = ClearlistTheme.tokens
    return if (tokens.style == ClearlistStyle.TINT) tokens.colors.field else tokens.colors.surface
}

/** The form's text: the style's body (17, Compact's 15), as `appStyled` sets it for every row, header and footer. */
@Composable
@ReadOnlyComposable
internal fun body(
    color: Color,
    weight: FontWeight? = null,
): TextStyle = textStyle(AppTextStyle.BODY, color, weight)

/**
 * A text style in the style's typeface (iOS `.app(_:)`). Native's is the system font's text style, whose lines carry
 * Apple's leading (22 points for the 17-point body, 20 for the 15-point subheadline, 18 for the 13-point footnote, 16
 * for the 12-point caption), which Roboto's own metrics don't; the bundled typefaces' lines come from the font files on
 * both platforms.
 */
@Composable
@ReadOnlyComposable
internal fun textStyle(
    textStyle: AppTextStyle,
    color: Color,
    weight: FontWeight? = null,
): TextStyle {
    val style = AppFont.app(textStyle, weight).copy(color = color)
    if (ClearlistTheme.style != ClearlistStyle.NATIVE) return style
    val leading =
        when (textStyle) {
            AppTextStyle.BODY -> 22f / 17f
            AppTextStyle.SUBHEADLINE -> 20f / 15f
            AppTextStyle.FOOTNOTE -> 18f / 13f
            AppTextStyle.CAPTION -> 16f / 12f
            else -> return style
        }
    return style.copy(lineHeight = (style.fontSize.value * leading).sp)
}

/** The hairline under a row with another below it. */
@Composable
internal fun Modifier.separator(
    position: RowPosition,
    start: Dp,
): Modifier {
    if (!position.hasRowBelow) return this
    val separator = ClearlistTheme.colors.separator
    return drawBehind {
        val hairline = SEPARATOR.toPx()
        val from = start.toPx()
        val to = size.width - CARD_PADDING.toPx()
        drawRect(separator, Offset(from, size.height - hairline), size.copy(width = (to - from).coerceAtLeast(0f), height = hairline))
    }
}

/** A row tagged for tests and UI Automator (inventory §6's identifiers). */
internal fun Modifier.tagged(tag: String?): Modifier = if (tag == null) this else testTag(tag)

/** The card's inset from the sheet's sides. */
internal val CARD_INSET = 16.dp

/** A row's content inset inside the card. */
internal val CARD_PADDING = 16.dp
internal val CARD_RADIUS = 26.dp

/** A `Label`'s icon column in a row: the title starts this far in (settings-1: the text at 72, the card at 16). */
internal val LABEL_ICON_WIDTH = 40.dp

/** A header `Label`'s icon column: its title starts 36 in from the header's own start. */
private val HEADER_ICON_WIDTH = 36.dp

// Measured on settings-0-native-light (iPhone 17 Pro, 3×): the first card 110 below the sheet's top, the sign-in row 52
// tall, cards 59 apart with a header between them (Roboto's 17-point line is 2 shorter than SF Pro's 22).
private val TEXT_INSET = 32.dp
private val FIRST_HEADER_TOP = 14.dp
private val HEADER_TOP = 28.dp
private val HEADER_BOTTOM = 10.5.dp
private val HEADER_TOP_AFTER_FOOTER = 17.5.dp
private val FOOTER_TOP = 12.dp
private val SECTION_GAP = 35.dp
private val SECTION_GAP_AFTER_FOOTER = 22.dp
internal val ROW_VERTICAL_PADDING = 14.5.dp
private val ROW_MIN_HEIGHT = 52.dp
private val CAPTION_ROW_PADDING = 12.dp

/** A switch's row is 52 tall like the others: the 28-point switch with 12 above and below (settings-1-*). */
private val SWITCH_ROW_PADDING = 12.dp
private val CAPTION_SPACING = 4.dp

/** iOS 26's Form separators are a whole point (three pixels of `theme.separator` on the 3× captures). */
private val SEPARATOR = 1.dp
private val CHEVRON_GAP = 10.dp

private val SWITCH_WIDTH = 63.dp
private val SWITCH_HEIGHT = 28.dp
private val THUMB_WIDTH = 37.dp
private val THUMB_INSET = 2.dp
private val SWITCH_GAP = 12.dp
private const val SWITCH_MILLIS = 200

/** iOS draws a disabled control at about half strength. */
private const val DISABLED_ALPHA = 0.5f
