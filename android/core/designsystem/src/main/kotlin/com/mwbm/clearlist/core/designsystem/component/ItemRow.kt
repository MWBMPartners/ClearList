package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.AssignablePerson

/**
 * One item on a list (iOS `ItemRow`, ViewsComponentsItemRow.swift:16-230): the [CheckboxButton] first, then the
 * picture ([ItemPicture]), the name (struck through once collected, up to two lines) and at most one
 * [secondLine], then Compact's meta, the quantity pill and [assignControl]. Sizes and the checkbox's shape follow
 * the style. The user's own items carry a wash and a bar in the list's colour; an item a collaborator just
 * changed glows for a second.
 *
 * The row draws only; the list screen makes it open the item ("{item}, details") and adds the swipe actions.
 *
 * @param listColorHex the list's `accentColorHex` (iOS uses "#8E8E93" for an item without a list).
 * @param emoji `ItemEmoji.shown(…)`: null unless a person chose one.
 * @param drawing the picture for its name (`ItemIconLibrary.drawing`), shown where there is no [emoji].
 * @param quantityText "2 kg"; empty for one of something.
 * @param secondLine [ItemSecondLine.of].
 * @param detail a further line under it, wrapped (iOS `detailLine`): where else the item shows.
 * @param compactMeta [ItemRowText.compactMeta]; drawn in Compact only.
 * @param isMine the item is assigned to the user and still to get.
 * @param isCrossedOut the item is crossed out (iOS `ItemRow`, ViewsComponentsItemRow.swift:35-38, :54-100): the name is
 *   struck through in the text colour and everything but the checkbox and [assignControl] fades to [CrossOutFade] (they
 *   are live controls), bar "Crossed out by …", which stays readable; it is never "mine".
 * @param link the item's link as a [LinkChip] before the quantity pill (iOS `onOpenLink` and `item.link`,
 *   ViewsComponentsItemRow.swift:90-95); none hides it. Like the checkbox it stays apart from the row's label.
 * @param labelledByRow the row around it has a label of its own ("Milk, details", iOS's `accessibilityLabel`), which
 *   TalkBack would read before the row's words rather than in place of them (Compose reads a merged element's
 *   description first, then its children's): the words are hidden from TalkBack, as iOS's label replaces them, and
 *   the checkbox and [assignControl] stay apart. Tests still find them.
 */
@Composable
public fun ItemRow(
    name: String,
    isChecked: Boolean,
    listColorHex: String,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    emoji: String? = null,
    quantityText: String = "",
    hasPhoto: Boolean = false,
    secondLine: ItemSecondLine? = null,
    compactMeta: String? = null,
    isMine: Boolean = false,
    isCrossedOut: Boolean = false,
    isNewFromCollaborator: Boolean = false,
    labelledByRow: Boolean = false,
    link: ItemLinkChip? = null,
    isPending: Boolean = false,
    assignControl: @Composable RowScope.() -> Unit = {},
    detail: String? = null,
    drawing: String? = null,
) {
    val words = if (labelledByRow) Modifier.semantics { hideFromAccessibility() } else Modifier
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val row = tokens.metrics.itemRow
    val compact = tokens.style == ClearlistStyle.COMPACT
    val base = tokens.listBaseColor(listColorHex)
    // The list's colour as text, for "Yours" (`ListColors.ink`).
    val ink = tokens.listColors(listColorHex).ink
    val checkedFade = tween<Color>(ClearlistDurations.ITEM_CHECKED_FADE, easing = ClearlistEasing.EaseInOut)
    val nameColor by animateColorAsState(if (isChecked) colors.textSecondary else colors.text, checkedFade, label = "item name")
    // A crossed-out row fades (0.45, or 0.7 under the system's high-contrast text); the strike carries the meaning.
    val highContrast = rememberHighContrastText()
    val fade by animateFloatAsState(
        CrossOutFade.alpha(isCrossedOut, highContrast),
        tween(CROSS_OUT_ANIMATION_MILLIS, easing = ClearlistEasing.EaseInOut),
        label = "item crossed out",
    )
    val pictureAlpha by animateFloatAsState(
        if (isChecked) 0.45f else fade,
        tween(ClearlistDurations.ITEM_CHECKED_FADE, easing = ClearlistEasing.EaseInOut),
        label = "item picture",
    )
    // A collaborator's change: the list colour at 22%, fading out over a second after 0.15 s.
    val glow = remember { Animatable(if (isNewFromCollaborator) COLLABORATOR_GLOW_ALPHA else 0f) }
    LaunchedEffect(Unit) {
        if (isNewFromCollaborator) {
            glow.animateTo(
                0f,
                tween(
                    ClearlistDurations.COLLABORATOR_GLOW,
                    delayMillis = ClearlistDurations.COLLABORATOR_GLOW_DELAY,
                    easing = ClearlistEasing.EaseOut,
                ),
            )
        }
    }
    val mine = isMine && !isChecked && !isCrossedOut
    // At the largest text the amount goes under the name, which needs the row's width.
    val large = isLargeText()
    val quantity = @Composable {
        if (quantityText.isNotEmpty()) {
            BasicText(
                quantityText,
                words
                    .alpha(fade)
                    .background(colors.field, StyleMetrics.Capsule)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                style = row.quantity.style(colors.textSecondary),
                maxLines = 1,
            )
        }
    }

    Row(
        modifier
            .drawBehind {
                // Both washes reach 8 dp past the row's sides, radius 10.
                val inset = HIGHLIGHT_OUTSET.toPx()
                val radius = CornerRadius(HIGHLIGHT_RADIUS.toPx())
                val topLeft = Offset(-inset, 0f)
                val size = Size(size.width + 2 * inset, size.height)
                if (mine) drawRoundRect(base.copy(alpha = 0.1f), topLeft, size, radius)
                if (glow.value > 0f) drawRoundRect(base.copy(alpha = glow.value), topLeft, size, radius)
                if (mine) {
                    val bar = MINE_BAR_WIDTH.toPx()
                    val inset6 = 6.dp.toPx()
                    drawRoundRect(
                        base,
                        Offset(-inset, inset6),
                        Size(bar, size.height - 2 * inset6),
                        CornerRadius(bar / 2),
                    )
                }
            }.padding(vertical = row.verticalPadding)
            .heightIn(min = row.minHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(row.spacing),
    ) {
        CheckboxButton(name, isChecked, base, onToggle, Modifier.testTag("item-toggle-$name"), isPending = isPending)
        if (emoji != null || drawing != null) ItemPicture(emoji, drawing, row.pictureSize, Modifier.alpha(pictureAlpha))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    name,
                    Modifier.weight(1f, fill = false).alpha(fade).then(words),
                    style =
                        row.name
                            .style(nameColor)
                            .copy(textDecoration = if (isChecked || isCrossedOut) TextDecoration.LineThrough else null),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasPhoto) {
                    Symbol(
                        "camera.fill",
                        11f,
                        colors.textTertiary,
                        Modifier.alpha(fade).then(words),
                        contentDescription = stringResource(R.string.item_has_photo),
                    )
                }
            }
            // The name carries the fade; "Crossed out by Sam" stays readable (faded, it was 1.7:1).
            secondLine?.let { Box(Modifier.alpha(if (it is ItemSecondLine.CrossedOutBy) 1f else fade)) { SecondLine(it, ink, words) } }
            detail?.let { BasicText(it, Modifier.alpha(fade).then(words), style = appText(12f, colors.textSecondary, FontWeight.Medium)) }
            if (large) quantity()
        }
        // SwiftUI's Spacer(minLength: 6) between the text and what follows.
        Spacer(Modifier.width(6.dp))
        if (compact && compactMeta != null) {
            BasicText(
                compactMeta,
                Modifier.alpha(fade).then(words),
                style = AppFont.appNumber(12f).copy(color = colors.textTertiary),
                maxLines = 1,
            )
        }
        if (link != null) LinkChip(name, link, isChecked, Modifier.alpha(fade))
        if (!large) quantity()
        assignControl()
    }
}

@Composable
private fun SecondLine(
    line: ItemSecondLine,
    ink: Color,
    words: Modifier,
) {
    val colors = ClearlistTheme.colors
    // Overdue: orange as text (the system red was 3.6:1 on a card in light mode).
    val overdue = WarningText.color()
    when (line) {
        is ItemSecondLine.Assignee -> {
            val me = line.person.isMe
            val color = if (me) ink else colors.textSecondary
            val style = appText(12f, color, if (me) FontWeight.SemiBold else FontWeight.Normal)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                PersonAvatar(line.person, 14.dp)
                BasicText(
                    if (me) stringResource(R.string.item_yours) else line.person.name,
                    Modifier.weight(1f, fill = false).then(words),
                    style = style,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                line.dueText?.let {
                    BasicText(
                        stringResource(R.string.item_due_beside_person, it),
                        words,
                        style = style.copy(color = if (line.isOverdue) overdue else colors.textSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        is ItemSecondLine.DueAndNote ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                line.dueText?.let { LabelText(it, "clock", if (line.isOverdue) overdue else colors.textSecondary, words) }
                if (line.note.isNotEmpty()) {
                    BasicText(
                        stringResource(if (line.dueText == null) R.string.item_note else R.string.item_note_beside_due, line.note),
                        words,
                        style = appText(12f, colors.textSecondary),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        is ItemSecondLine.Waiting -> LabelText(line.text, "clock", colors.textSecondary, words)
        is ItemSecondLine.Recipe -> LabelText(line.name, "fork.knife", colors.textSecondary, words)
        is ItemSecondLine.CollectedBy ->
            BasicText(
                stringResource(R.string.item_collected_by, line.name),
                words,
                style = appText(12f, colors.textTertiary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        is ItemSecondLine.CrossedOutBy ->
            BasicText(
                stringResource(R.string.item_crossed_out_by, line.name),
                words,
                style = appText(12f, colors.textSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        is ItemSecondLine.Added ->
            BasicText(line.text, words, style = appText(12f, colors.textTertiary), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * SwiftUI `Label(text, systemImage:)` at 12 pt in a list row, in one colour: as a `List` lays a label out, the icon is
 * drawn larger (about 15.5 pt for `clock`) centred in a column of its own, and the text starts well after it
 * (due-*.png: the icon 4 pt in, the text 39.5 pt in).
 */
@Composable
private fun LabelText(
    text: String,
    symbol: String,
    color: Color,
    words: Modifier,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(LABEL_SPACING), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(LABEL_ICON_COLUMN), contentAlignment = Alignment.Center) { Symbol(symbol, LABEL_ICON_SIZE, color) }
        BasicText(text, words, style = appText(12f, color), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A person's colour with their initial, or a person glyph for the user (iOS `PersonAvatar`,
 * ViewsShareOutSheet.swift:248-267). Decorative: their name is always beside it.
 */
@Composable
public fun PersonAvatar(
    person: AssignablePerson,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(size)
            .background(Rgb.fromHex(person.colorHex).toColor(), CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (person.isMe) {
            Symbol("person.fill", size.value * 0.48f, Color.White, scales = false)
        } else {
            BasicText(
                person.initial,
                style = AppFont.app(size.value * 0.46f, FontWeight.Bold, FontDesign.ROUNDED).copy(color = Color.White),
                maxLines = 1,
            )
        }
    }
}

private val HIGHLIGHT_OUTSET = 8.dp
private val HIGHLIGHT_RADIUS = 10.dp
private val MINE_BAR_WIDTH = 3.dp

/** A list row label's icon column, its icon's size, and the space before its text (due-*.png). */
internal val LABEL_ICON_COLUMN = 23.dp
internal const val LABEL_ICON_SIZE: Float = 14.5f
internal val LABEL_SPACING = 16.5.dp
internal const val COLLABORATOR_GLOW_ALPHA = 0.22f

/** iOS `.animation(.easeInOut(duration: 0.2), value: item.isCrossedOut)` (ViewsComponentsItemRow.swift:129). */
internal const val CROSS_OUT_ANIMATION_MILLIS = 200
