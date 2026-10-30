package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.R

/**
 * The watch's first screen (iOS `WatchHomeView`): "Clearlist", the grocery list featured first, then "Other Lists";
 * each row the list's emoji, its name and how many items are still to get. With no lists, the phone's "Open Clearlist
 * on your phone to sync".
 */
@Composable
fun WatchHomeScreen(
    state: WatchState,
    onOpenList: (String) -> Unit,
) {
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = scroll) { padding ->
        if (state.lists.isEmpty()) {
            WatchEmptyState(Modifier.fillMaxSize().padding(padding))
            return@ScreenScaffold
        }
        val grocery = state.groceryList
        val others = state.lists.filter { it.id != grocery?.id }
        TransformingLazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.watch_title), style = MaterialTheme.typography.titleLarge)
                }
            }
            grocery?.let { list ->
                item(key = list.id) {
                    WatchListRow(list, Modifier.transformedHeight(this, spec), SurfaceTransformation(spec)) { onOpenList(list.id) }
                }
            }
            if (others.isNotEmpty()) {
                item {
                    ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                        Text(stringResource(R.string.watch_other_lists), style = MaterialTheme.typography.titleSmall)
                    }
                }
                others.forEach { list ->
                    item(key = list.id) {
                        WatchListRow(list, Modifier.transformedHeight(this, spec), SurfaceTransformation(spec)) { onOpenList(list.id) }
                    }
                }
            }
        }
    }
}

/** A list's row (iOS `WatchListRow`): its emoji, its name on one line, "{n} remaining". */
@Composable
fun WatchListRow(
    list: WatchListSnapshot,
    modifier: Modifier = Modifier,
    transformation: SurfaceTransformation? = null,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        transformation = transformation,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = WatchColors.row, secondaryContentColor = WatchColors.secondary),
        icon = { Text(list.emoji, fontSize = 20.sp) },
        label = { Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = { Text(stringResource(R.string.watch_remaining, list.uncheckedCount)) },
    )
}

/** iOS's empty state: `iphone.and.arrow.forward`, 32 pt, and the words under it, both secondary. */
@Composable
fun WatchEmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.ic_watch_phone),
            contentDescription = null,
            tint = WatchColors.secondary,
            modifier = Modifier.size(32.dp),
        )
        Text(
            stringResource(R.string.watch_empty),
            style = MaterialTheme.typography.bodySmall,
            color = WatchColors.secondary,
            textAlign = TextAlign.Center,
        )
    }
}
