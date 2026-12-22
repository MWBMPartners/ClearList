package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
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
 * on your phone to sync" under the same title.
 */
@Composable
fun WatchHomeScreen(
    state: WatchState,
    onOpenList: (String) -> Unit,
    onOpenApprovals: () -> Unit = {},
    onOpenChores: () -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onUseWithoutPhone: (() -> Unit)? = null,
) {
    if (state.lists.isEmpty() && state.cooking == null) {
        WatchEmptyHome(onUseWithoutPhone, onOpenSettings)
        return
    }
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = scroll) { padding ->
        val grocery = state.groceryList
        val others = state.lists.filter { it.id != grocery?.id }
        TransformingLazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                }
            }
            state.cooking?.let { cooking ->
                item(key = "cooking") {
                    WatchCookingRow(cooking, Modifier.transformedHeight(this, spec).testTag("watch-cooking"), SurfaceTransformation(spec))
                }
            }
            // §8.1: "To Approve (n)" when approvals exist, then "My Chores (n left)", then the featured list, "Next", other lists.
            val chores = state.chores
            chores.approvals.firstOrNull()?.let { top ->
                item(key = "approvals") {
                    WatchSectionRow(
                        stringResource(R.string.watch_to_approve, chores.approvals.size),
                        listOfNotNull(top.item.name, top.item.pendingBy?.let { stringResource(R.string.watch_by, it) }).joinToString(" · "),
                        Modifier.transformedHeight(this, spec).testTag("watch-home-approvals"),
                        SurfaceTransformation(spec),
                        onOpenApprovals,
                    )
                }
            }
            if (chores.mine.isNotEmpty()) {
                item(key = "chores") {
                    WatchSectionRow(
                        stringResource(R.string.watch_my_chores, chores.left),
                        chores.mine
                            .first()
                            .item.name,
                        Modifier.transformedHeight(this, spec).testTag("watch-home-chores"),
                        SurfaceTransformation(spec),
                        onOpenChores,
                    )
                }
            }
            grocery?.let { list ->
                item(key = list.id) {
                    WatchListRow(list, Modifier.transformedHeight(this, spec), SurfaceTransformation(spec)) { onOpenList(list.id) }
                }
            }
            state.nowNext.firstOrNull()?.let { next ->
                item(key = "next-stop") {
                    WatchSectionRow(
                        stringResource(R.string.watch_next_stop),
                        "${next.planName} · ${next.startText}",
                        Modifier.transformedHeight(this, spec).testTag("watch-home-next"),
                        SurfaceTransformation(spec),
                        null,
                    )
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
            // A standalone watch's "Settings" row at the foot: Join with a Code, Sign Out (§8.6).
            onOpenSettings?.let { open ->
                item(key = "settings") {
                    WatchSectionRow(
                        stringResource(R.string.standalone_settings),
                        "",
                        Modifier.transformedHeight(this, spec).testTag("watch-home-settings"),
                        SurfaceTransformation(spec),
                        open,
                    )
                }
            }
        }
    }
}

/**
 * Home with no lists. iOS's `.navigationTitle("Clearlist")` covers the empty state too (WatchHomeView.swift:23, :66-76):
 * the title where Home's list puts it, and the empty state centred in the height left. Text too large for the screen
 * scrolls rather than being cut off, by touch or the crown (as Home's list does, which takes the crown while it's the
 * screen showing).
 */
@Composable
private fun WatchEmptyHome(
    onUseWithoutPhone: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
) {
    val scroll = rememberScrollState()
    val crown = remember { FocusRequester() }
    ScreenScaffold(scrollState = scroll) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val screen = constraints.maxHeight
            Layout(
                content = {
                    ListHeader(Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                    }
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WatchEmptyState(Modifier.fillMaxWidth())
                        // With the standalone switch on and no phone, the way out of "Open ClearList on your phone" (W42).
                        onUseWithoutPhone?.let { use ->
                            FilledTonalButton(
                                onClick = use,
                                modifier = Modifier.testTag("use-without-phone"),
                                colors = LocalWatchLook.current.buttonColors(),
                                label = { Text(stringResource(R.string.standalone_use_without_phone)) },
                            )
                        }
                        onOpenSettings?.let { open ->
                            FilledTonalButton(
                                onClick = open,
                                colors = LocalWatchLook.current.buttonColors(),
                                label = { Text(stringResource(R.string.standalone_settings)) },
                            )
                        }
                    }
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .requestFocusOnHierarchyActive()
                        .rotaryScrollable(RotaryScrollableDefaults.behavior(scroll), crown)
                        .verticalScroll(scroll)
                        .padding(padding),
            ) { measurables, constraints ->
                val loose = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                val (title, empty) = measurables.map { it.measure(loose) }
                val inside = screen - padding.calculateTopPadding().roundToPx() - padding.calculateBottomPadding().roundToPx()
                val height = maxOf(inside, title.height + empty.height)
                layout(constraints.maxWidth, height) {
                    title.placeRelative(0, 0)
                    empty.placeRelative(0, title.height + (height - title.height - empty.height) / 2)
                }
            }
        }
    }
}

/** A list's row (iOS `WatchListRow`): its emoji, its name on up to two lines, "{n} remaining". */
@Composable
fun WatchListRow(
    list: WatchListSnapshot,
    modifier: Modifier = Modifier,
    transformation: SurfaceTransformation? = null,
    onClick: () -> Unit,
) {
    val look = LocalWatchLook.current
    FilledTonalButton(
        onClick = onClick,
        modifier = with(look) { modifier.fillMaxWidth().ruled() },
        transformation = transformation,
        shape = look.shape(),
        colors = look.buttonColors(list.accentColorHex),
        icon = { Text(list.emoji, fontSize = 20.sp) },
        label = { Text(list.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        // iOS's `WatchCopy.left`: "N left", or "Done" when nothing is.
        secondaryLabel = {
            Text(
                if (list.uncheckedCount > 0) {
                    stringResource(R.string.watch_left, list.uncheckedCount)
                } else {
                    stringResource(R.string.complication_done)
                },
            )
        },
    )
}

/** A Home row that isn't a list: a section's title over what is first in it. Without [onClick] it is only read ("Next"). */
@Composable
fun WatchSectionRow(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    transformation: SurfaceTransformation? = null,
    onClick: (() -> Unit)?,
) {
    val look = LocalWatchLook.current
    FilledTonalButton(
        onClick = onClick ?: {},
        enabled = onClick != null,
        modifier = with(look) { modifier.fillMaxWidth().ruled() },
        transformation = transformation,
        shape = look.shape(),
        colors = look.buttonColors(),
        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = { Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis) },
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
