package com.mwbm.clearlist.feature.listdetail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import java.util.UUID

/**
 * Where a row dragged from [from] lands, given each row's height in the order shown and how far it has moved: past
 * the middle of a neighbour, it takes that neighbour's place. Returns the new position, [from] when it hasn't moved
 * far enough.
 */
internal fun reorderTarget(
    heights: List<Int>,
    from: Int,
    offset: Float,
): Int {
    if (from !in heights.indices) return from
    val tops = heights.runningFold(0) { top, height -> top + height }
    val center = tops[from] + heights[from] / 2f + offset
    var target = from
    for (position in heights.indices) {
        val middle = tops[position] + heights[position] / 2f
        if (position < from && center < middle) target = minOf(target, position)
        if (position > from && center > middle) target = maxOf(target, position)
    }
    return target
}

/** iOS `.onMove`'s destination for a row moved from [from] to [target]: the index it goes before, counted before the move. */
internal fun moveDestination(
    from: Int,
    target: Int,
): Int = if (target > from) target + 1 else target

/**
 * Rows that drag among themselves (a list section in edit mode): [row] draws the row for `ids[index]` at a position
 * and is given the grip to put at its trailing edge. A row follows the finger while the others make room; dropping it reports
 * [onMove] with the ids as they were shown and iOS's `onMove` indices, and shows the new order at once.
 */
@Composable
internal fun ReorderColumn(
    ids: List<UUID>,
    onMove: (shown: List<UUID>, from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
    row: @Composable (index: Int, position: Int, handle: @Composable (name: String) -> Unit) -> Unit,
) {
    // The order shown: the stored one, or the one just dropped until the store catches up.
    var shown by remember(ids) { mutableStateOf(ids) }
    val measured = remember(ids) { HashMap<UUID, Int>() }
    var dragged by remember { mutableStateOf<Int?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val move by rememberUpdatedState(onMove)

    fun heights() = shown.map { measured[it] ?: 0 }

    fun commit() {
        val from = dragged ?: return
        val target = reorderTarget(heights(), from, offset)
        dragged = null
        offset = 0f
        if (target == from) return
        val before = shown
        shown = before.toMutableList().apply { add(target, removeAt(from)) }
        move(before, from, moveDestination(from, target))
    }

    fun moveBy(
        position: Int,
        step: Int,
    ) {
        val target = position + step
        if (target !in shown.indices) return
        val before = shown
        shown = before.toMutableList().apply { add(target, removeAt(position)) }
        move(before, position, moveDestination(position, target))
    }

    Column(modifier) {
        shown.forEachIndexed { position, id ->
            key(id) {
                val index = ids.indexOf(id)
                val from = dragged
                val heights = heights()
                val target = from?.let { reorderTarget(heights, it, offset) }
                val shift =
                    when {
                        from == null || target == null || position == from -> 0f
                        from < target && position in (from + 1)..target -> -heights[from].toFloat()
                        target < from && position in target until from -> heights[from].toFloat()
                        else -> 0f
                    }
                val animatedShift by animateFloatAsState(shift, ClearlistMotion.snappy(), label = "make room")
                val isDragged = position == from
                Box(
                    Modifier
                        .zIndex(if (isDragged) 1f else 0f)
                        .onSizeChanged { measured[id] = it.height }
                        .graphicsLayer {
                            translationY = if (isDragged) offset else animatedShift
                            if (isDragged) shadowElevation = 6.dp.toPx()
                        },
                ) {
                    if (index >= 0) {
                        row(index, position) { name ->
                            Grip(
                                name,
                                canMoveUp = position > 0,
                                canMoveDown = position < shown.size - 1,
                                onDragStart = {
                                    dragged = position
                                    offset = 0f
                                },
                                onDrag = { offset += it },
                                onDragEnd = ::commit,
                                onMoveUp = { moveBy(position, -1) },
                                onMoveDown = { moveBy(position, 1) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The reorder grip (UIKit's three lines at a row's trailing edge, "Reorder" and the row's name), 44 × 44. TalkBack
 * can't drag, so it also offers Move Up and Move Down.
 */
@Composable
private fun Grip(
    name: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val color = ClearlistTheme.colors.textTertiary
    val label = stringResource(R.string.reorder_item, name)
    val up = stringResource(R.string.reorder_up)
    val down = stringResource(R.string.reorder_down)
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    Box(
        Modifier
            .size(44.dp)
            .semantics {
                contentDescription = label
                customActions =
                    listOfNotNull(
                        CustomAccessibilityAction(up) { true.also { onMoveUp() } }.takeIf { canMoveUp },
                        CustomAccessibilityAction(down) { true.also { onMoveDown() } }.takeIf { canMoveDown },
                    )
            }.pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { start() },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                ) { change, amount ->
                    change.consume()
                    drag(amount)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp, 12.dp)) {
            val line = 2.dp.toPx()
            for (index in 0..2) {
                val y = index * (size.height - line) / 2
                drawRoundRect(color, Offset(0f, y), Size(size.width, line), CornerRadius(line / 2))
            }
        }
    }
}
