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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.wear.compose.material3.FilledTonalIconButton
import com.mwbm.clearlist.core.model.AppStyle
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
    onShop: (WatchListSnapshot) -> Unit = {},
    onAdd: (WatchListSnapshot, String) -> Unit = { _, _ -> },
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
            // W35 and §8.1: "Tick Next" for the first item a tap would tick, and Shop and Add Item (v2 lists only; a snapshot from
            // before v2 offers none of them).
            val next = list.nextTickable.takeIf { enabled && list.items.any { it.tick != null } }
            if (next != null) {
                item(key = "tick-next") {
                    WatchTickNext(next, Modifier.transformedHeight(this, spec), SurfaceTransformation(spec)) { onToggle(list, next) }
                }
            }
            val canShop = enabled && list.listType == "grocery" && list.items.any { it.isTickable }
            val canAdd = state.isReadyForChanges && list.canAdd == true
            if (canShop || canAdd) {
                item(key = "list-actions") {
                    WatchListActions(canShop, canAdd, { onShop(list) }, { text -> onAdd(list, text) }, Modifier.transformedHeight(this, spec))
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
    val look = LocalWatchLook.current
    Row(
        modifier =
            with(look) {
                modifier
                    .fillMaxWidth()
                    .background(look.rowFill(list.accentColorHex), look.progressShape())
                    .ruled()
                    .padding(horizontal = 14.dp, vertical = 14.dp)
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.watch_progress, list.checkedCount, list.totalCount),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (look.monoDigits) FontFamily.Monospace else null,
            color = look.onRowSecondary,
        )
        Spacer(Modifier.weight(1f))
        val accent = look.ring(list.accentColorHex)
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
    val look = LocalWatchLook.current
    // W10, W12 and W16: a tick waiting for approval shows a clock, one the rules refuse a bullet, and neither has a tap target.
    // A snapshot from before v2 says nothing (tick is null) and keeps offering the tap.
    val waiting = item.isPending && !item.isChecked
    val refused = !waiting && item.tick == WatchItemSnapshot.TICK_REFUSED
    val tappable = enabled && !waiting && !refused
    val dim = !enabled && !waiting && !refused
    FilledTonalButton(
        onClick = onToggle,
        enabled = tappable,
        transformation = transformation,
        shape = look.shape(),
        modifier =
            with(look) {
                modifier.fillMaxWidth().ruled()
            }.semantics {
                if (waiting) {
                    stateDescription = WAITING
                } else {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(item.isChecked)
                }
            },
        colors = look.buttonColors(accentHex),
    ) {
        // iOS dims a disabled row's content.
        Row(
            modifier = Modifier.alpha(if (dim) DISABLED_ALPHA else 1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(
                    when {
                        waiting -> R.drawable.ic_watch_clock
                        refused -> R.drawable.ic_watch_bullet
                        item.isChecked -> R.drawable.ic_watch_checkmark_circle
                        else -> R.drawable.ic_watch_circle
                    },
                ),
                contentDescription = null,
                tint =
                    when {
                        waiting || refused -> look.onRowSecondary
                        item.isChecked -> if (look.style == AppStyle.NATIVE) WatchColors.green else look.ring(accentHex)
                        else -> look.ring(accentHex)
                    },
                modifier = Modifier.size(if (refused) 8.dp else 20.dp),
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
                    color = if (item.isChecked) look.onRowSecondary else look.onRow,
                )
                val quantity = item.quantityText()
                if (quantity.isNotEmpty()) Text(quantity, fontSize = 11.sp, color = look.onRowSecondary)
            }
        }
    }
}

/** What a screen reader hears of a tick waiting for approval (W12). */
private const val WAITING = "Waiting for approval"

/** "Tick Next" (W35): the first item a tap would tick, in snapshot order. The first control on the screen, so the crown and one tap reach it. */
@Composable
fun WatchTickNext(
    item: WatchItemSnapshot,
    modifier: Modifier = Modifier,
    transformation: SurfaceTransformation? = null,
    onClick: () -> Unit,
) {
    val look = LocalWatchLook.current
    FilledTonalButton(
        onClick = onClick,
        modifier = with(look) { modifier.fillMaxWidth().testTag("watch-tick-next") },
        transformation = transformation,
        shape = look.shape(),
        colors = look.buttonColors(),
        icon = { Icon(painterResource(R.drawable.ic_watch_check), contentDescription = null, modifier = Modifier.size(20.dp)) },
        label = { Text(stringResource(R.string.watch_tick_next)) },
        secondaryLabel = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

/** Shop (a grocery list with items left) and Add Item (where the rules offer it), side by side (§8.1's toolbar). */
@Composable
fun WatchListActions(
    canShop: Boolean,
    canAdd: Boolean,
    onShop: () -> Unit,
    onAdd: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalWatchLook.current
    val askForText = rememberWatchTextInput(stringResource(R.string.watch_add_prompt), onAdd)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        if (canShop) {
            FilledTonalIconButton(
                onClick = onShop,
                modifier = Modifier.testTag("watch-shop").semantics { contentDescription = SHOP },
                colors = look.iconButtonColors(),
            ) { Icon(painterResource(R.drawable.ic_watch_cart), contentDescription = null, modifier = Modifier.size(20.dp)) }
        }
        if (canAdd) WatchAddItemButton(askForText, Modifier.testTag("watch-add"))
    }
}

private const val SHOP = "Shop"

/** How far iOS dims a disabled row (SwiftUI's disabled buttons, measured on the simulator). */
private const val DISABLED_ALPHA = 0.4f
