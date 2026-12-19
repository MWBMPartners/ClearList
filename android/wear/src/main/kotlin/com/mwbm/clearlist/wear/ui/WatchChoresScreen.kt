package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.R

/**
 * A child's chores (docs/widgets/DESIGN.md §8.5, §9.2): a two-segment ring (ticked, and waiting for approval at 0.45), "N chores
 * left", then the chores to tick. A tick is queued like any other; the phone's rules make it wait for an admin, and the watch shows
 * its clock at once. The first chore's button is the first control on the screen (Wear has no double-tap, §3.6).
 */
@Composable
fun WatchChoresScreen(
    state: WatchState,
    onToggle: (list: WatchListSnapshot, item: WatchItemSnapshot) -> Unit,
) {
    val look = LocalWatchLook.current
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val chores = state.chores
    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.watch_chores_title), style = MaterialTheme.typography.titleMedium)
                }
            }
            if (chores.total == 0) {
                item {
                    Text(
                        stringResource(R.string.watch_no_chores),
                        Modifier.fillMaxWidth().padding(8.dp).testTag("watch-no-chores"),
                        color = look.secondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                return@TransformingLazyColumn
            }
            item(key = "ring") {
                Row(
                    Modifier.fillMaxWidth().transformedHeight(this, spec),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val hex =
                        chores.mine
                            .firstOrNull()
                            ?.list
                            ?.accentColorHex ?: "#34C759"
                    WatchRing(
                        done = chores.done,
                        waiting = chores.waiting,
                        total = chores.total,
                        left = chores.left,
                        color = look.ring(hex),
                        style = look.style,
                        textColor = look.text,
                        modifier = Modifier.testTag("watch-chores-ring"),
                    )
                    Text(
                        if (chores.left == 0 && chores.waiting == 0) {
                            stringResource(R.string.tile_all_chores_done)
                        } else {
                            stringResource(R.string.watch_chores_left, chores.left)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = look.secondary,
                    )
                }
            }
            chores.mine.forEach { listed ->
                item(key = "${listed.list.id}-${listed.item.id}") {
                    val enabled = state.isReadyForChanges && listed.list.allowsChanges
                    WatchItemRow(
                        listed.item,
                        listed.list.accentColorHex,
                        enabled,
                        Modifier.transformedHeight(this, spec),
                        SurfaceTransformation(spec),
                    ) { onToggle(listed.list, listed.item) }
                }
            }
        }
    }
}
