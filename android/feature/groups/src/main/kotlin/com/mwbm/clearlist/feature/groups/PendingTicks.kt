package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.NamedItemPicture
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import java.util.UUID

/**
 * A tick waiting for an admin (docs/groups/DESIGN.md D33): the item, who ticked it, and whether it is this person's own (they can
 * withdraw it).
 */
public data class PendingTickRowState(
    val id: UUID,
    val name: String,
    val emoji: String,
    val tickerName: String?,
    val isMine: Boolean = false,
)

/**
 * The tick of a pending item (§5.3 8): a dashed ring with a clock in place of the checkbox, so it reads as not yet done and not
 * as ticked.
 */
@Composable
public fun PendingTickMark(modifier: Modifier = Modifier) {
    val colors = ClearlistTheme.colors
    val stroke = colors.accent
    Box(modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(24.dp)) {
            drawCircle(
                color = stroke,
                radius = size.minDimension / 2 - 1.5.dp.toPx(),
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
            )
        }
        Symbol("clock", 11f, stroke)
    }
}

/**
 * A pending item's line: the ring, the name, and "Waiting for approval · {name}" beneath it (§5.6). It sits where the item's row
 * does, in whichever of the five styles the list shows; Native's is a grouped row, the others a card.
 */
@Composable
public fun PendingTickRow(
    state: PendingTickRowState,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val waiting =
        state.tickerName?.let { stringResource(R.string.pending_waiting_by, it) } ?: stringResource(R.string.pending_waiting)
    Row(
        modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "${state.name}. $waiting" }
            .testTag("pending-row-${state.id}")
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PendingTickMark()
        NamedItemPicture(state.name, 26f, emoji = state.emoji)
        Column(Modifier.weight(1f)) {
            BasicText(
                state.name,
                style = formBody(colors.text),
                maxLines = 1,
            )
            BasicText(waiting, style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()), maxLines = 1)
        }
    }
}

/** "{n} ticks to approve" with Review, above the list for admins (§5.3 8). */
@Composable
public fun PendingTicksBanner(
    count: Int,
    onReview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .styledCard()
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
            .testTag("pending-banner"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // iOS `Image(systemName: "clock.badge.checkmark")` in the accent colour, not the item's dashed ring.
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Symbol("clock.badge.checkmark", 22f, colors.accent) }
        BasicText(
            pluralStringResource(R.plurals.pending_banner, count, count),
            Modifier.weight(1f),
            style = appText(AppTextStyle.SUBHEADLINE, colors.text, FontWeight.Medium),
        )
        Box(
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onReview)
                .testTag("pending-review"),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(stringResource(R.string.pending_review), style = appText(AppTextStyle.SUBHEADLINE, colors.accent, FontWeight.Bold))
        }
    }
}

/**
 * The review sheet (§5.3 8): each waiting tick with Approve and Reject (admins), or Withdraw for the person's own, and Approve all.
 * [canReview] is true for admins; others see only their own to withdraw.
 */
@Composable
public fun PendingTicksSheet(
    rows: List<PendingTickRowState>,
    canReview: Boolean,
    onApprove: (UUID) -> Unit,
    onReject: (UUID) -> Unit,
    onWithdraw: (UUID) -> Unit,
    onApproveAll: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GroupsPage(
        title = stringResource(R.string.pending_sheet_title),
        modifier = modifier.testTag("pending-sheet"),
        leading =
            if (canReview && rows.size > 1) {
                { BarButton(stringResource(R.string.pending_approve_all), onApproveAll) }
            } else {
                null
            },
        trailing = { BarButton(stringResource(R.string.groups_done), onDone, bold = true) },
    ) {
        if (rows.isEmpty()) {
            Footnote(stringResource(R.string.pending_sheet_empty))
        } else {
            Column(Modifier.padding(top = 12.dp)) {
                rows.forEachIndexed { index, row ->
                    FormRow(FormRowPosition.of(index, rows.size), vertical = 8.dp) {
                        PendingTickMark()
                        NamedItemPicture(row.name, 26f, Modifier.padding(start = 12.dp), emoji = row.emoji)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            BasicText(
                                row.name,
                                style = formBody(ClearlistTheme.colors.text),
                                maxLines = 1,
                            )
                            row.tickerName?.let {
                                BasicText(
                                    stringResource(R.string.pending_ticked_by, it),
                                    style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                                    maxLines = 1,
                                )
                            }
                        }
                        if (canReview) {
                            ReviewButton(
                                stringResource(R.string.pending_reject),
                                "pending-reject-${row.id}",
                                ClearlistTheme.tokens.system.red,
                            ) { onReject(row.id) }
                            ReviewButton(
                                stringResource(R.string.pending_approve),
                                "pending-approve-${row.id}",
                                ClearlistTheme.colors.accent,
                                bold = true,
                            ) {
                                onApprove(row.id)
                            }
                        } else if (row.isMine) {
                            ReviewButton(
                                stringResource(R.string.pending_withdraw),
                                "pending-withdraw-${row.id}",
                                ClearlistTheme.colors.accent,
                            ) {
                                onWithdraw(row.id)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewButton(
    text: String,
    tag: String,
    color: Color,
    bold: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text,
            Modifier.padding(horizontal = 6.dp),
            style = appText(AppTextStyle.SUBHEADLINE, color, if (bold) FontWeight.Bold else FontWeight.Medium),
        )
    }
}
