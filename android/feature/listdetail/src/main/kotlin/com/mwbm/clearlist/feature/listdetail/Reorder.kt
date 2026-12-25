package com.mwbm.clearlist.feature.listdetail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import kotlinx.coroutines.flow.first
import java.util.UUID

/**
 * Where a row dragged from [from] lands, given each row's height in the order shown and how far it has moved: at or
 * past the middle of a neighbour, it takes that neighbour's place (so a row held at the first or last place takes it).
 * Returns the new position, [from] when it hasn't moved far enough.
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
        if (position < from && center <= middle) target = minOf(target, position)
        if (position > from && center >= middle) target = maxOf(target, position)
    }
    return target
}

/** iOS `.onMove`'s destination for a row moved from [from] to [target]: the index it goes before, counted before the move. */
internal fun moveDestination(
    from: Int,
    target: Int,
): Int = if (target > from) target + 1 else target

/**
 * How far into a list's edge band a dragged row is, which sets how fast the list scrolls: 0 when it's [edge] or more
 * from the edge, rising to 1 at the edge and past it. [distance] is from the row's near side to the edge, negative
 * once the row is past it.
 */
internal fun edgeNearness(
    distance: Float,
    edge: Float,
): Float = ((edge - distance) / edge).coerceIn(0f, 1f)

/** The lazy list an aisle in edit mode is the item [key] of, which a drag scrolls ([ReorderColumn]). */
internal class ReorderViewport(
    val list: LazyListState,
    val key: Any,
)

/**
 * Rows that drag among themselves (a list section in edit mode): [row] draws the row for `ids[index]` at a position
 * and is given the grip to put at its trailing edge. A row follows the finger while the others make room, and stops
 * at the first and last places; dropping it reports [onMove] with the ids as they were shown and iOS's `onMove`
 * indices, and shows the new order at once. In a [viewport], the list scrolls while the row is near its top or bottom
 * edge, as iOS's `List` does while a row is dragged (ViewsListDetailView.swift:877-879), the row staying under the
 * finger.
 */
@Composable
internal fun ReorderColumn(
    ids: List<UUID>,
    onMove: (shown: List<UUID>, from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
    viewport: ReorderViewport? = null,
    gripSize: Dp = 44.dp,
    row: @Composable (index: Int, position: Int, handle: @Composable (name: String) -> Unit) -> Unit,
) {
    // The order shown: the stored one, or the one just dropped until the store catches up.
    var shown by remember(ids) { mutableStateOf(ids) }
    val measured = remember(ids) { HashMap<UUID, Int>() }
    var dragged by remember { mutableStateOf<Int?>(null) }
    // How far the finger has taken the dragged row, the list's scrolling under it included.
    var pull by remember { mutableFloatStateOf(0f) }
    val move by rememberUpdatedState(onMove)

    fun heights() = shown.map { measured[it] ?: 0 }

    /** How far the dragged row can go up (negative) and down: to the first place and the last. */
    fun reach(): ClosedFloatingPointRange<Float> {
        val from = dragged ?: return 0f..0f
        val heights = heights()
        return -heights.take(from).sum().toFloat()..heights.drop(from + 1).sum().toFloat()
    }

    /** The dragged row's offset from its place: the pull, within the aisle. */
    fun offset(): Float = pull.coerceIn(reach())

    fun commit() {
        val from = dragged ?: return
        val target = reorderTarget(heights(), from, offset())
        dragged = null
        pull = 0f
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

    if (viewport != null) {
        val density = LocalDensity.current
        val dragging = dragged != null
        LaunchedEffect(viewport, dragging, density) {
            if (!dragging) return@LaunchedEffect
            val list = viewport.list
            val edge = with(density) { AUTO_SCROLL_EDGE.toPx() }
            val fastest = with(density) { AUTO_SCROLL_SPEED.toPx() } / 1_000f

            /** How near the dragged row, [offset] from its place, is to the list's top and bottom edges (0 to 1, [edgeNearness]). */
            fun nearness(offset: Float = offset()): Pair<Float, Float> {
                val from = dragged ?: return 0f to 0f
                val info = list.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.key == viewport.key } ?: return 0f to 0f
                val heights = heights()
                val top = item.offset + heights.take(from).sum() + offset
                val bottom = top + heights[from]
                return edgeNearness(top - info.viewportStartOffset, edge) to edgeNearness(info.viewportEndOffset - bottom, edge)
            }
            // An edge the row was picked up near doesn't scroll until the row has left it, so the row can be taken away
            // from it. (The finger may have moved on by the time this starts.)
            var (upArmed, downArmed) = nearness(offset = 0f).let { (up, down) -> (up == 0f) to (down == 0f) }

            /** How fast to scroll now, in pixels a millisecond (negative up): 0 once the row is at the aisle's end that way. */
            fun pace(): Float {
                val (up, down) = nearness()
                if (up == 0f) upArmed = true
                if (down == 0f) downArmed = true
                val reach = reach()
                val offset = offset()
                val pace = (if (downArmed) down else 0f) - (if (upArmed) up else 0f)
                return when {
                    pace > 0f && offset < reach.endInclusive && list.canScrollForward -> pace * fastest
                    pace < 0f && offset > reach.start && list.canScrollBackward -> pace * fastest
                    else -> 0f
                }
            }
            while (true) {
                // Idle until the row is near an edge it can scroll towards.
                snapshotFlow { pace() }.first { it != 0f }
                var last = withFrameNanos { it }
                while (true) {
                    val pace = pace()
                    if (pace == 0f) break
                    val now = withFrameNanos { it }
                    val millis = ((now - last) / 1_000_000f).coerceAtMost(AUTO_SCROLL_LONGEST_FRAME_MS)
                    last = now
                    // No further than the aisle's end, then the row stays under the finger by the scrolled distance.
                    val reach = reach()
                    val wanted = (pace * millis).coerceIn(reach.start - offset(), reach.endInclusive - offset())
                    pull += list.scrollBy(wanted)
                }
            }
        }
    }

    Column(modifier) {
        shown.forEachIndexed { position, id ->
            key(id) {
                val index = ids.indexOf(id)
                val from = dragged
                val heights = heights()
                val target = from?.let { reorderTarget(heights, it, offset()) }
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
                            translationY = if (isDragged) offset() else animatedShift
                            if (isDragged) shadowElevation = 6.dp.toPx()
                        },
                ) {
                    if (index >= 0) {
                        row(index, position) { name ->
                            Grip(
                                name,
                                side = gripSize,
                                canMoveUp = position > 0,
                                canMoveDown = position < shown.size - 1,
                                onDragStart = {
                                    dragged = position
                                    pull = 0f
                                },
                                onDrag = { pull += it },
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
 * The reorder grip (UIKit's three lines at a row's trailing edge, "Reorder" and the row's name), 44 × 44 unless said. TalkBack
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
    side: Dp,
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
            .size(side)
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

/** How near a list's top or bottom edge a dragged row starts it scrolling. */
private val AUTO_SCROLL_EDGE = 48.dp

/** How far the list scrolls a second with the row at its edge; slower further in. */
private val AUTO_SCROLL_SPEED = 1_200.dp

/** The longest frame a scroll step counts, so a stall doesn't jump the list. */
private const val AUTO_SCROLL_LONGEST_FRAME_MS = 50f
