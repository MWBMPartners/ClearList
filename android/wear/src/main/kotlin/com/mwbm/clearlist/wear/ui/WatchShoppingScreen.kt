package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.R

/**
 * Shopping mode on the watch (docs/widgets/DESIGN.md §8.4, §9.2): the ring with what is left, the next item (emoji, name,
 * amount), a 64 dp tick button that is the first control on the screen (Wear has no double-tap, so the crown and one tap reach
 * it, §3.6), "Skip", and the rest below. Haptics through `View.performHapticFeedback` ([WatchHaptics]):
 *
 * | Event | Feedback |
 * |---|---|
 * | Own tick queued | CONFIRM |
 * | The list becomes done | CONFIRM, and the completion view |
 * | A tick from someone else arrives while the screen is open | a selection click |
 * | The phone rejects a queued tick | REJECT |
 *
 * A tick that waits for approval moves to the end with a clock and doesn't count as left. Skip moves to the next item on this
 * watch only.
 */
@Composable
fun WatchShoppingScreen(
    state: WatchState,
    listId: String,
    onToggle: (list: WatchListSnapshot, item: WatchItemSnapshot) -> Unit,
    animate: Boolean = true,
) {
    val look = LocalWatchLook.current
    val haptics = rememberWatchHaptics()
    val list = state.list(listId)
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    var skipped by remember { mutableStateOf(emptyList<String>()) }
    // What was left when the last change arrived, and the ids this watch ticked itself, to tell its own ticks from another's.
    var knownLeft by remember { mutableStateOf<Set<String>?>(null) }
    var ownTicks by remember { mutableStateOf(emptySet<String>()) }

    val left = list?.items.orEmpty().filter { !it.isChecked && !it.isPending && it.tick != WatchItemSnapshot.TICK_REFUSED }
    val leftIds = left.map { it.id }.toSet()
    LaunchedEffect(leftIds) {
        val before = knownLeft
        knownLeft = leftIds
        if (before == null) return@LaunchedEffect
        val gone = before - leftIds
        val others = gone - ownTicks
        ownTicks = ownTicks - gone
        // Another person's tick; if it was the last one the list is done as well (one's own was confirmed when it was asked for).
        if (others.isNotEmpty()) {
            haptics.selection()
            if (leftIds.isEmpty()) haptics.confirm()
        }
    }
    LaunchedEffect(state.syncError) { if (state.syncError != null) haptics.reject() }

    // Skipped ones go after the rest; waiting ones, with their clock, at the very end.
    val ordered = left.filter { it.id !in skipped } + left.filter { it.id in skipped }
    val tickable = ordered.filter { it.canTick }
    val current = tickable.firstOrNull()
    val waiting = list?.items.orEmpty().filter { it.isPending && !it.isChecked }
    val enabled = state.isReadyForChanges && list?.allowsChanges == true

    fun tick(item: WatchItemSnapshot) {
        if (list == null) return
        ownTicks = ownTicks + item.id
        // Queued at once, so the feedback is for the ask, not for the phone's answer.
        haptics.confirm()
        onToggle(list, item)
    }

    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(
                        list?.name ?: stringResource(R.string.watch_list_fallback_title),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (list == null) {
                item { Text(stringResource(R.string.watch_list_not_found), color = look.secondary) }
                return@TransformingLazyColumn
            }
            if (left.isEmpty() && waiting.isEmpty() && list.items.isNotEmpty()) {
                item {
                    WatchCompletionView(
                        list.name,
                        list.emoji,
                        Modifier.transformedHeight(this, spec).padding(vertical = 8.dp),
                        animate = animate,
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
                    WatchRing(
                        done = list.checkedCount,
                        waiting = waiting.size,
                        total = list.totalCount,
                        left = left.size,
                        color = look.ring(list.accentColorHex),
                        style = look.style,
                        textColor = look.text,
                        modifier = Modifier.testTag("watch-shopping-ring"),
                    )
                    Text(
                        stringResource(R.string.watch_left_caption),
                        style = MaterialTheme.typography.bodySmall,
                        color = look.secondary,
                    )
                }
            }
            if (current != null) {
                item(key = "current") {
                    Column(
                        Modifier.fillMaxWidth().transformedHeight(this, spec).testTag("watch-shopping-current"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (current.emoji.isNotEmpty()) Text(current.emoji, fontSize = 40.sp)
                        Text(
                            current.name,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = look.text,
                        )
                        val quantity = current.quantityText()
                        if (quantity.isNotEmpty()) Text(quantity, fontSize = 13.sp, color = look.secondary)
                    }
                }
                item(key = "tick") {
                    val label = stringResource(R.string.watch_tick_next)
                    Row(Modifier.fillMaxWidth().transformedHeight(this, spec), horizontalArrangement = Arrangement.Center) {
                        FilledIconButton(
                            onClick = { tick(current) },
                            enabled = enabled,
                            modifier = Modifier.size(64.dp).testTag("watch-shopping-tick").semantics { contentDescription = label },
                            colors =
                                IconButtonDefaults.filledIconButtonColors(
                                    containerColor = look.ring(list.accentColorHex),
                                    contentColor =
                                        if (look.style ==
                                            AppStyle.LEDGER
                                        ) {
                                            androidx.compose.ui.graphics.Color.Black
                                        } else {
                                            androidx.compose.ui.graphics.Color.White
                                        },
                                ),
                        ) { Icon(painterResource(R.drawable.ic_watch_check), contentDescription = null, modifier = Modifier.size(32.dp)) }
                    }
                }
                if (tickable.size > 1) {
                    item(key = "skip") {
                        Row(Modifier.fillMaxWidth().transformedHeight(this, spec), horizontalArrangement = Arrangement.Center) {
                            TextButton(onClick = { skipped = skipped + current.id }, modifier = Modifier.testTag("watch-shopping-skip")) {
                                Text(stringResource(R.string.watch_skip))
                            }
                        }
                    }
                }
            }
            val rest = tickable.drop(1) + waiting
            items(rest.size, key = { rest[it].id }) { index ->
                val row = rest[index]
                WatchItemRow(
                    row,
                    list.accentColorHex,
                    enabled,
                    Modifier.transformedHeight(this, spec),
                    SurfaceTransformation(spec),
                ) { tick(row) }
            }
        }
    }
}
