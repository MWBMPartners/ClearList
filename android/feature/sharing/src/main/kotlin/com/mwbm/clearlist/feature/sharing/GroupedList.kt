package com.mwbm.clearlist.feature.sharing

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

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

/**
 * A section of an inset-grouped list (iOS 26 `List` with `styledList` and `styledRow`): the header, then its rows on
 * one card 16 in from the sides with 26 corners on the style's surface (Tint's field grey), then the footer. The app's
 * `appStyled` environment sets section headers and footers in the body font and the text colour, as the share sheet
 * shows them (share-*.png).
 */
@Composable
internal fun GroupedSection(
    header: String?,
    first: Boolean,
    rows: List<@Composable (RowPosition) -> Unit>,
    footer: String? = null,
    /** The section above ends with a footer, which already spaces the two apart. */
    afterFooter: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth()) {
        if (header != null) {
            BasicText(
                header,
                Modifier
                    .fillMaxWidth()
                    .padding(start = TEXT_INSET, end = TEXT_INSET, top = headerTop(first, afterFooter), bottom = 9.dp)
                    .semantics { heading() },
                style = appText(17f, colors.text),
            )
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
        rows.forEachIndexed { index, row -> row(RowPosition.of(index, rows.size)) }
        if (footer != null) {
            BasicText(
                footer,
                Modifier.fillMaxWidth().padding(start = TEXT_INSET, end = TEXT_INSET, top = FOOTER_TOP),
                style = appText(17f, colors.text),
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
internal fun GroupedRow(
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
            .heightIn(min = 52.dp)
            .padding(horizontal = CARD_PADDING, vertical = vertical),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** The card's fill: the style's surface, Tint's field grey (its canvas is white). */
@Composable
internal fun cardColor(): Color {
    val tokens = ClearlistTheme.tokens
    return if (tokens.style == ClearlistStyle.TINT) tokens.colors.field else tokens.colors.surface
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
        val hairline = (1f / 3f).dp.toPx()
        val from = start.toPx()
        val to = size.width - CARD_PADDING.toPx()
        drawRect(separator, Offset(from, size.height - hairline), size.copy(width = (to - from).coerceAtLeast(0f), height = hairline))
    }
}

/** The card's inset from the sheet's sides. */
internal val CARD_INSET = 16.dp

/** A row's content inset inside the card. */
internal val CARD_PADDING = 16.dp
internal val CARD_RADIUS = 26.dp

private fun headerTop(
    first: Boolean,
    afterFooter: Boolean,
): Dp =
    when {
        first -> FIRST_HEADER_TOP
        afterFooter -> HEADER_TOP_AFTER_FOOTER
        else -> HEADER_TOP
    }

// Measured on the iOS references (share-owner-large-*.png): a two-line row with the 44-pt send button is 73 tall.
private val TEXT_INSET = 32.dp
private val FIRST_HEADER_TOP = 12.dp
private val HEADER_TOP = 27.dp
private val HEADER_TOP_AFTER_FOOTER = 16.5.dp
private val FOOTER_TOP = 12.dp
private val SECTION_GAP = 35.dp
private val SECTION_GAP_AFTER_FOOTER = 22.dp
private val ROW_VERTICAL_PADDING = 14.5.dp
