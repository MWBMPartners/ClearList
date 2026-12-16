package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ListMarker
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListHeaderText
import com.mwbm.clearlist.core.model.Collaborator

/**
 * The top of a list in each style (iOS `ListDetailHeader`, ViewsListDetailView.swift:2355-2502): Native's title in
 * the list's colour, Ledger's quiet title, Tint's tile and title on the wash, Soft's progress line and title,
 * Compact's people and progress bar (its title is in the bar). Who it's shared with opens Share List ([onShare]).
 */
@Composable
internal fun ListDetailHeader(
    content: ListDetailContent,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val metrics = tokens.metrics.listDetail
    val list = content.list
    val listColors = tokens.listColors(list.accentColorHex)
    // Crossed-out items aren't counted (design §7, the header line).
    val total = content.stats.countedCount
    val checked = content.stats.checkedCount
    val others = content.otherNames
    val participants = content.participants
    val padded =
        modifier
            .fillMaxWidth()
            .padding(
                start = metrics.headerHorizontalPadding,
                end = metrics.headerHorizontalPadding,
                top = metrics.headerTopPadding,
                bottom = metrics.headerBottomPadding,
            )
    when (tokens.style) {
        ClearlistStyle.NATIVE ->
            Column(padded, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Title(list.name, listColors.title)
                BasicText(ListHeaderText.nativeLine(total, checked, others), style = appText(15f, colors.textSecondary))
            }
        ClearlistStyle.LEDGER ->
            Column(padded, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Title(list.name, colors.text)
                if (others != null) {
                    SharedButton(onShare) {
                        CollaboratorAvatars(participants, 24.dp)
                        BasicText(
                            stringResource(R.string.header_with, ListHeaderText.others(others)),
                            style = appText(14f, colors.textSecondary),
                        )
                    }
                }
            }
        ClearlistStyle.TINT ->
            Column(padded) {
                ListMarker(list.accentColorHex, list.emoji, list.listType, size = 48.dp)
                Title(list.name, colors.text, Modifier.padding(top = 14.dp))
                BasicText(
                    ListHeaderText.tintLine(total, checked, list.listType, others),
                    Modifier.padding(top = 6.dp),
                    style = appText(14f, listColors.ink),
                )
            }
        ClearlistStyle.SOFT ->
            Column(padded, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ListMarker(list.accentColorHex, list.emoji, list.listType)
                    BasicText(stringResource(R.string.header_done_of, checked, total), style = appText(13f, colors.textSecondary))
                }
                Title(list.name, colors.text)
                if (others != null) {
                    // The pill is drawn 36 tall, inside a 48 dp target (FL2-L10).
                    SharedButton(onShare, Modifier.heightIn(min = MinTouch)) {
                        Row(
                            Modifier.height(36.dp).background(colors.surface, StyleMetrics.Capsule).padding(start = 4.dp, end = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CollaboratorAvatars(participants, 28.dp)
                            BasicText(
                                stringResource(R.string.header_shared_with, ListHeaderText.others(others)),
                                style = appText(14f, colors.textSecondary),
                            )
                        }
                    }
                }
            }
        ClearlistStyle.COMPACT ->
            Column(padded, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (others != null) {
                        SharedButton(onShare) {
                            CollaboratorAvatars(participants, 22.dp)
                            BasicText(
                                stringResource(R.string.header_you_and, ListHeaderText.others(others)),
                                style = appText(13f, colors.textSecondary),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    BasicText(
                        stringResource(R.string.header_progress, checked, total),
                        style = AppFont.appNumber(12f).copy(color = colors.textSecondary),
                    )
                }
                StyleProgressBar(if (total > 0) checked.toFloat() / total else 0f, listColors.base, height = 3.dp)
            }
    }
}

/** The list's name in the style's title type, up to three lines, read as a heading. */
@Composable
private fun Title(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val title = ClearlistTheme.metrics.listDetail.title ?: return
    BasicText(
        name,
        modifier.semantics { heading() },
        style = title.textStyle(color),
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Who it's shared with: a button that opens Share List. */
@Composable
private fun SharedButton(
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
    label: @Composable () -> Unit,
) {
    val hint = stringResource(R.string.header_share_hint)
    Row(
        modifier
            .then(if (onShare != null) Modifier.clickable(role = Role.Button, onClickLabel = hint, onClick = onShare) else Modifier)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { label() }
}

/**
 * Overlapping avatars of a shared list's members, up to three then "+N" (iOS `CollaboratorAvatarsView`,
 * ViewsComponentsCollaboratorAvatars.swift): each member's initial on their colour, ringed in the surface colour,
 * each over the next by 30% of its size. Decorative: the names are beside it.
 */
@Composable
internal fun CollaboratorAvatars(
    participants: List<Collaborator>,
    size: Dp,
    modifier: Modifier = Modifier,
    maxVisible: Int = 3,
) {
    val colors = ClearlistTheme.colors
    // take() throws on a negative count, as Swift's prefix(_:) traps.
    val visible = participants.take(maxOf(0, maxVisible))
    val overflow = participants.size - visible.size
    Layout(
        content = {
            visible.forEach { person ->
                AvatarCircle(Rgb.fromHex(person.avatarColorHex).toColor(), size) {
                    BasicText(
                        person.name.take(1).uppercase(),
                        style = appText(size.value * 0.4f, Color.White, FontWeight.Bold),
                        maxLines = 1,
                    )
                }
            }
            if (overflow > 0) {
                AvatarCircle(colors.field, size) {
                    BasicText("+$overflow", style = appText(size.value * 0.32f, colors.textSecondary, FontWeight.Bold), maxLines = 1)
                }
            }
        },
        modifier = modifier.clearAndSetSemantics {},
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val step = (size * 0.7f).roundToPx()
        val width = if (placeables.isEmpty()) 0 else step * (placeables.size - 1) + placeables.last().width
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            // Earlier avatars sit on top, as iOS's zIndex orders them.
            placeables.forEachIndexed { index, placeable -> placeable.placeRelative(step * index, 0, (placeables.size - index).toFloat()) }
        }
    }
}

@Composable
private fun AvatarCircle(
    fill: Color,
    size: Dp,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(size)
            .background(fill, CircleShape)
            .border(1.5.dp, ClearlistTheme.colors.surface, CircleShape),
        contentAlignment = Alignment.Center,
    ) { content() }
}
