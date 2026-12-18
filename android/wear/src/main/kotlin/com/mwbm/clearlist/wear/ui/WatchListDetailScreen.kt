package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.R

/**
 * A list on the watch (iOS `WatchListDetailView`): its name, then "2 of 5" with a bar in the list's colour, or, once
 * every item is ticked, the completion view; "To Get" and "Collected (n)" with large rows to tick. Ticking needs the phone
 * link up and a list this account can change; otherwise the rows show but can't be tapped. "List not found" for a list
 * the phone no longer sends.
 */
@Composable
fun WatchListDetailScreen(
    state: WatchState,
    listId: String,
    onToggle: (list: WatchListSnapshot, item: WatchItemSnapshot) -> Unit,
    animate: Boolean = true,
) {
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val list = state.list(listId)
    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(
                        list?.name ?: stringResource(R.string.watch_list_fallback_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (list == null) {
                item { Text(stringResource(R.string.watch_list_not_found), color = WatchColors.secondary) }
                return@TransformingLazyColumn
            }
            val unchecked = list.items.filter { !it.isChecked }
            val checked = list.items.filter { it.isChecked }
            val enabled = state.isReadyForChanges && list.allowsChanges
            // Rows that can't be tapped say why, rather than only dimming (iOS `unavailableNote`).
            if (!enabled) {
                item {
                    Text(
                        stringResource(if (!list.allowsChanges) R.string.watch_view_only else R.string.watch_waiting_for_phone),
                        Modifier.fillMaxWidth().transformedHeight(this, spec).testTag("watch-list-unavailable"),
                        style = MaterialTheme.typography.bodySmall,
                        color = WatchColors.secondary,
                    )
                }
            }
            when {
                unchecked.isEmpty() && list.items.isNotEmpty() ->
                    item {
                        WatchCompletionView(
                            list.name,
                            list.emoji,
                            Modifier.transformedHeight(this, spec).padding(vertical = 8.dp),
                            animate = animate,
                        )
                    }
                list.items.isNotEmpty() -> item { WatchProgressRow(list, Modifier.transformedHeight(this, spec)) }
            }
            section(R.string.watch_to_get, null, unchecked, list, enabled, spec, onToggle)
            section(R.string.watch_done, checked.size, checked, list, enabled, spec, onToggle)
        }
    }
}

private fun TransformingLazyColumnScope.section(
    title: Int,
    count: Int?,
    items: List<WatchItemSnapshot>,
    list: WatchListSnapshot,
    enabled: Boolean,
    spec: TransformationSpec,
    onToggle: (WatchListSnapshot, WatchItemSnapshot) -> Unit,
) {
    if (items.isEmpty()) return
    item {
        ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
            Text(if (count == null) stringResource(title) else stringResource(title, count), style = MaterialTheme.typography.titleSmall)
        }
    }
    items.forEach { row ->
        item(key = row.id) {
            WatchItemRow(row, list.accentColorHex, enabled, Modifier.transformedHeight(this, spec), SurfaceTransformation(spec)) {
                onToggle(list, row)
            }
        }
    }
}

/** "2 of 5" and a 60 pt bar in the list's colour, on a row of its own (iOS's progress section). */
@Composable
fun WatchProgressRow(
    list: WatchListSnapshot,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(WatchColors.row, RoundedCornerShape(26.dp))
                .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.watch_progress, list.checkedCount, list.totalCount),
            style = MaterialTheme.typography.bodySmall,
            color = WatchColors.secondary,
        )
        Spacer(Modifier.weight(1f))
        val accent = WatchColors.list(list.accentColorHex)
        LinearProgressIndicator(
            progress = { list.progress.toFloat() },
            modifier = Modifier.width(60.dp),
            colors = ProgressIndicatorDefaults.colors(indicatorColor = accent, trackColor = accent.copy(alpha = 0.3f)),
        )
    }
}

/**
 * An item's row (iOS `WatchItemRow`): `circle` in the list's colour, or a green `checkmark.circle.fill` once ticked;
 * the emoji, the name (struck through and secondary once ticked) and the amount. The whole row ticks it.
 */
@Composable
fun WatchItemRow(
    item: WatchItemSnapshot,
    accentHex: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    transformation: SurfaceTransformation? = null,
    onToggle: () -> Unit,
) {
    FilledTonalButton(
        onClick = onToggle,
        enabled = enabled,
        transformation = transformation,
        modifier =
            modifier.fillMaxWidth().semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(item.isChecked)
            },
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = WatchColors.row,
                contentColor = Color.White,
                disabledContainerColor = WatchColors.row,
                disabledContentColor = Color.White,
            ),
    ) {
        // iOS dims a disabled row's content.
        Row(
            modifier = Modifier.alpha(if (enabled) 1f else DISABLED_ALPHA),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(if (item.isChecked) R.drawable.ic_watch_checkmark_circle else R.drawable.ic_watch_circle),
                contentDescription = null,
                tint = if (item.isChecked) WatchColors.green else WatchColors.list(accentHex),
                modifier = Modifier.size(20.dp),
            )
            if (item.emoji.isNotEmpty()) Text(item.emoji, fontSize = 14.sp)
            Column(Modifier.weight(1f)) {
                Text(
                    item.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (item.isChecked) TextDecoration.LineThrough else null,
                    color = if (item.isChecked) WatchColors.secondary else Color.White,
                )
                val quantity = item.quantityText()
                if (quantity.isNotEmpty()) Text(quantity, fontSize = 11.sp, color = WatchColors.secondary)
            }
        }
    }
}

/** How far iOS dims a disabled row (SwiftUI's disabled buttons, measured on the simulator). */
private const val DISABLED_ALPHA = 0.4f
