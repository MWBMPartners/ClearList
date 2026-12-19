package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.mwbm.clearlist.core.wear.WatchListedItem
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.R

/**
 * Ticks to approve (docs/widgets/DESIGN.md §8.5, §9.2), for an admin of a shared list: each row is the item's emoji and name,
 * "by {name}" and the list's name, with Approve and Reject as 44 dp buttons. A row leaves at once (the session shows the review
 * queued); if the phone refuses, it comes back with an alert showing why. The top row's Approve is the first control on the
 * screen, which the crown and one tap reach (Wear has no double-tap, §3.6).
 */
@Composable
fun WatchApprovalsScreen(
    state: WatchState,
    onReview: (WatchListedItem, WatchReviewAction) -> Unit,
) {
    val look = LocalWatchLook.current
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val approvals = state.chores.approvals
    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.watch_approvals_title), style = MaterialTheme.typography.titleMedium)
                }
            }
            if (approvals.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.watch_nothing_to_approve),
                        Modifier.fillMaxWidth().padding(8.dp).testTag("watch-nothing-to-approve"),
                        color = look.secondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            approvals.forEach { listed ->
                item(key = "${listed.list.id}-${listed.item.id}") {
                    ApprovalRow(listed, onReview, Modifier.transformedHeight(this, spec))
                }
            }
        }
    }
}

@Composable
private fun ApprovalRow(
    listed: WatchListedItem,
    onReview: (WatchListedItem, WatchReviewAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalWatchLook.current
    val item = listed.item
    val approve = stringResource(R.string.watch_approve)
    val reject = stringResource(R.string.watch_reject)
    Column(
        with(look) { modifier.fillMaxWidth().ruled() }.padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.emoji.isNotEmpty()) Text(item.emoji, fontSize = 16.sp)
            Column(Modifier.weight(1f, fill = false)) {
                Text(item.name, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = look.text)
                Text(
                    listOfNotNull(item.pendingBy?.let { stringResource(R.string.watch_by, it) }, listed.list.name).joinToString(" · "),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = look.secondary,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
            FilledIconButton(
                onClick = { onReview(listed, WatchReviewAction.CONFIRM) },
                modifier = Modifier.size(44.dp).testTag("watch-approve").semantics { contentDescription = "$approve ${item.name}" },
                colors =
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = look.ring(listed.list.accentColorHex),
                        contentColor = Color.White,
                    ),
            ) { Icon(painterResource(R.drawable.ic_watch_check), contentDescription = null, modifier = Modifier.size(22.dp)) }
            FilledTonalIconButton(
                onClick = { onReview(listed, WatchReviewAction.REJECT) },
                modifier = Modifier.size(44.dp).testTag("watch-reject").semantics { contentDescription = "$reject ${item.name}" },
                colors = look.iconButtonColors(),
            ) { Icon(painterResource(R.drawable.ic_watch_xmark), contentDescription = null, modifier = Modifier.size(22.dp)) }
        }
    }
}
