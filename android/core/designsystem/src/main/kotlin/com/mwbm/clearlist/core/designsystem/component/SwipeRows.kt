package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** One button a row reveals when swiped (SwiftUI `Button` in `.swipeActions` with a `Label` and `.tint`). */
@Immutable
public data class SwipeAction(
    val label: String,
    val symbol: String,
    val tint: Color,
    val onClick: () -> Unit,
)

/**
 * A row with iOS swipe actions (SwiftUI `.swipeActions(edge:allowsFullSwipe:)`, as on items, lists and the archive):
 * drag it sideways to reveal [leading] or [trailing] buttons, each its tint with a white icon (and its label on tall
 * rows, as UIKit does, the button then as wide as its label needs); let go past half of them and they stay open, tap
 * one to run it. Dragging well across the
 * row (a full swipe) stretches the first button over the gap, plays a light haptic and runs it when let go. The
 * first action is the outermost, as on iOS. Tapping an open row closes it.
 *
 * The row is one TalkBack element, like a SwiftUI list row: its [content]'s words, [onClick] (what tapping the row
 * does, such as opening the list, with [onClickLabel]), [onLongClick] (a `.contextMenu`, with [onLongClickLabel])
 * and every swipe action by name, as VoiceOver's actions rotor offers them. Controls inside the content (an item's
 * checkbox) stay their own elements. Presses show a ripple, unless [interactionSource] is given: then the caller
 * draws its own press feedback from it (Home's rows shrink as iOS's `CardPressStyle` does).
 *
 * [extraActions] are further TalkBack actions beside the swipe ones (iOS `accessibilityActions`, such as "Cross Out" and
 * "Open Link"). [onDoubleClick] makes a double tap its own gesture (Compose then holds [onClick] for the 300 ms
 * double-tap window; TalkBack's activate still runs it at once). [stateDescription] is what TalkBack adds after the
 * row's words ("Crossed out", iOS's `accessibilityValue`).
 *
 * Leading is the start side, so the buttons swap sides in right-to-left layouts.
 */
@Composable
public fun SwipeActionsRow(
    modifier: Modifier = Modifier,
    leading: List<SwipeAction> = emptyList(),
    trailing: List<SwipeAction> = emptyList(),
    allowsFullSwipeLeading: Boolean = true,
    allowsFullSwipeTrailing: Boolean = true,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    interactionSource: MutableInteractionSource? = null,
    contentDescription: String? = null,
    extraActions: List<CustomAccessibilityAction> = emptyList(),
    onDoubleClick: (() -> Unit)? = null,
    stateDescription: String? = null,
    content: @Composable () -> Unit,
) {
    SwipeActionsRowLayout(
        modifier,
        leading,
        trailing,
        allowsFullSwipeLeading,
        allowsFullSwipeTrailing,
        0.dp,
        onClick,
        onClickLabel,
        onLongClick,
        onLongClickLabel,
        interactionSource,
        contentDescription,
        extraActions,
        onDoubleClick,
        stateDescription,
        content,
    )
}

/** [SwipeActionsRow], starting [initialOffset] open (leading positive), for screenshots. */
@Composable
internal fun SwipeActionsRowLayout(
    modifier: Modifier,
    leading: List<SwipeAction>,
    trailing: List<SwipeAction>,
    allowsFullSwipeLeading: Boolean,
    allowsFullSwipeTrailing: Boolean,
    initialOffset: Dp,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    interactionSource: MutableInteractionSource? = null,
    contentDescription: String? = null,
    extraActions: List<CustomAccessibilityAction> = emptyList(),
    onDoubleClick: (() -> Unit)? = null,
    stateDescription: String? = null,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptics = rememberClearlistHaptics()
    val scope = rememberCoroutineScope()
    var width by remember { mutableIntStateOf(0) }
    var height by remember { mutableIntStateOf(0) }
    // Leading-positive, so the logic reads the same in both layout directions.
    val offset = remember { SwipeOffset(with(density) { initialOffset.toPx() }) }
    var armed by remember { mutableStateOf(false) }
    val tall = with(density) { height.toDp() } >= TITLED_ROW_HEIGHT
    // Each button is at least SWIPE_BUTTON_WIDTH; on a tall row, where its label shows, as wide as the label needs.
    val labelStyle = appText(14f, Color.White, FontWeight.Medium)
    val measurer = rememberTextMeasurer()
    val minButtonWidth = with(density) { SWIPE_BUTTON_WIDTH.toPx() }
    val labelPadding = with(density) { (SWIPE_LABEL_PADDING * 2).toPx() }

    fun naturalWidths(actions: List<SwipeAction>): List<Float> =
        actions.map { action ->
            if (!tall) {
                minButtonWidth
            } else {
                max(minButtonWidth, measurer.measure(action.label, labelStyle, maxLines = 1).size.width + labelPadding)
            }
        }
    val leadingWidths = naturalWidths(leading)
    val trailingWidths = naturalWidths(trailing)
    val geometry =
        SwipeActionsGeometry(
            rowWidth = width.toFloat(),
            leadingWidth = leadingWidths.sum(),
            trailingWidth = trailingWidths.sum(),
            fullSwipeMargin = with(density) { FULL_SWIPE_MARGIN.toPx() },
            allowsFullSwipeLeading = allowsFullSwipeLeading,
            allowsFullSwipeTrailing = allowsFullSwipeTrailing,
        )
    val current by rememberUpdatedState(geometry)
    val currentLeading by rememberUpdatedState(leading)
    val currentTrailing by rememberUpdatedState(trailing)

    fun close() = scope.launch { offset.animateTo(0f, SettleSpring) }

    fun perform(action: SwipeAction) {
        action.onClick()
        close()
    }
    val dragState =
        rememberDraggableState { delta ->
            offset.value = current.clamp(offset.value + if (rtl) -delta else delta)
            val full = current.isFullSwipe(offset.value)
            if (full != armed) {
                armed = full
                if (full) haptics(ClearlistHaptic.LIGHT)
            }
        }
    val actions =
        (leading + trailing).map { action -> CustomAccessibilityAction(action.label) { true.also { action.onClick() } } } + extraActions

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged {
                width = it.width
                height = it.height
            }.then(
                if (onClick != null || onLongClick != null || onDoubleClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = interactionSource,
                        indication = if (interactionSource != null) null else ripple(),
                        onClickLabel = onClickLabel,
                        role = Role.Button,
                        onLongClickLabel = onLongClickLabel,
                        onLongClick = onLongClick,
                        onDoubleClick = onDoubleClick,
                        onClick = onClick ?: {},
                    )
                } else {
                    Modifier
                },
            ).semantics(mergeDescendants = true) {
                customActions = actions
                // What TalkBack reads for the whole row. Compose reads it before the row's words, not in place of them
                // as an iOS label does, so content under a label hides its words (ItemRow's labelledByRow).
                contentDescription?.let { this.contentDescription = it }
                stateDescription?.let { this.stateDescription = it }
            },
    ) {
        val value = offset.value
        if (value > 0f && leading.isNotEmpty()) {
            val widths = geometry.buttonWidths(value, leadingWidths)
            ActionButtons(leading, widths, true, tall, labelStyle, ::perform, Modifier.matchParentSize())
        } else if (value < 0f && trailing.isNotEmpty()) {
            val widths = geometry.buttonWidths(value, trailingWidths)
            ActionButtons(trailing, widths, false, tall, labelStyle, ::perform, Modifier.matchParentSize())
        }
        Box(
            Modifier
                // Leading-positive moves the row towards its end: offset {} mirrors x right to left itself (M14b).
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .draggable(
                    dragState,
                    Orientation.Horizontal,
                    onDragStarted = { offset.stop() },
                    onDragStopped = { velocity ->
                        val v = if (rtl) -velocity else velocity
                        val at = offset.value
                        armed = false
                        if (current.isFullSwipe(at)) {
                            (if (at > 0f) currentLeading else currentTrailing).first().onClick()
                            offset.animateTo(0f, SettleSpring)
                        } else {
                            offset.animateTo(current.restingOffset(at, v), SettleSpring, v)
                        }
                    },
                ).then(if (value != 0f) Modifier.clickable(indication = null, interactionSource = null) { close() } else Modifier),
        ) { content() }
    }
}

/** One side's buttons filling the revealed gap; [start] side's first button is outermost (at the start edge). */
@Composable
private fun ActionButtons(
    actions: List<SwipeAction>,
    widths: List<Float>,
    start: Boolean,
    tall: Boolean,
    labelStyle: TextStyle,
    onClick: (SwipeAction) -> Unit,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    // Outermost first: on the start side the row reads in order; on the end side it's reversed.
    val ordered = if (start) actions.zip(widths) else actions.zip(widths).reversed()
    Row(modifier, horizontalArrangement = if (start) Arrangement.Start else Arrangement.End) {
        ordered.forEach { (action, px) ->
            if (px <= 0f) return@forEach
            Column(
                Modifier
                    .width(with(density) { px.toDp() })
                    .fillMaxHeight()
                    .background(action.tint)
                    .clickable(role = Role.Button) { onClick(action) }
                    // A short row shows the symbol alone: TalkBack reads the action's name (M14a).
                    .semantics(mergeDescendants = true) { contentDescription = action.label },
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Symbol(action.symbol, SWIPE_ICON_POINTS, Color.White, scales = false)
                if (tall) BasicText(action.label, style = labelStyle, maxLines = 1)
            }
        }
    }
}

/**
 * Shopping Mode's row (iOS `SwipeableShoppingRow`, ViewsComponentsSwipeableRow.swift): swipe right 80 dp to collect
 * the item (green, "Collect"), left to put a collected one back (orange, "Uncollect"); a shorter swipe springs back. A
 * confirmed swipe plays a medium haptic, slides the row away, reports [onSwipeConfirm] and resets. Taps never
 * collect, so nothing is bought by accident. TalkBack offers "Collect" or "Uncollect" as an action and
 * reads collected rows as selected, as VoiceOver does. [isEnabled] false leaves the row still (a viewer's copy).
 */
@Composable
public fun SwipeToConfirmRow(
    isChecked: Boolean,
    onSwipeConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    SwipeToConfirmRowLayout(isChecked, onSwipeConfirm, modifier, isEnabled, 0.dp, content)
}

/** [SwipeToConfirmRow], starting [initialOffset] across, for screenshots. */
@Composable
internal fun SwipeToConfirmRowLayout(
    isChecked: Boolean,
    onSwipeConfirm: () -> Unit,
    modifier: Modifier,
    isEnabled: Boolean,
    initialOffset: Dp,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptics = rememberClearlistHaptics()
    val scope = rememberCoroutineScope()
    // Right to left the row collects towards its end, the left, and puts back towards its start (M14b).
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // In dp, as the iOS thresholds are; positive is towards the row's end (offset {} mirrors it right to left).
    val offset = remember { SwipeOffset(initialOffset.value) }
    var confirming by remember { mutableStateOf(false) }
    val confirm by rememberUpdatedState(onSwipeConfirm)
    val checked by rememberUpdatedState(isChecked)
    val actionLabel = stringResource(if (isChecked) R.string.shopping_uncollect else R.string.shopping_collect)

    Box(
        modifier
            .clipToBounds()
            .semantics(mergeDescendants = true) {
                // iOS adds .isSelected to a collected row only; TalkBack says "Not selected" for false (M14a device check).
                if (isChecked) selected = true
                customActions = listOf(CustomAccessibilityAction(actionLabel) { true.also { if (isEnabled) confirm() } })
            },
    ) {
        RevealedBackground(isChecked, offset.value, COLLECT_GREEN, UNCOLLECT_ORANGE, Modifier.matchParentSize())
        Box(
            Modifier
                .offset { IntOffset(offset.value.dp.roundToPx(), 0) }
                .then(
                    if (!isEnabled) {
                        Modifier
                    } else {
                        Modifier.pointerInput(rtl) {
                            val minDistance = SwipeToConfirm.MIN_DISTANCE.dp.toPx()
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (confirming) return@awaitEachGesture
                                // SwiftUI's minimumDistance: nothing moves until the finger has gone 20 dp sideways;
                                // a vertical move that far first is the list scrolling.
                                var started = false
                                while (!started) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                                    val moved = change.position - down.position
                                    if (abs(moved.y) >= minDistance && abs(moved.y) > abs(moved.x)) return@awaitEachGesture
                                    started = abs(moved.x) >= minDistance
                                }
                                val ended =
                                    horizontalDrag(down.id) { change ->
                                        val across = (change.position.x - down.position.x).toDp().value
                                        offset.value = SwipeToConfirm.offset(checked, if (rtl) -across else across)
                                        change.consume()
                                    }
                                val at = offset.value
                                // A cancelled gesture (the list took it) springs back like a short swipe.
                                val outcome = if (ended) SwipeToConfirm.outcome(checked, at) else SwipeToConfirm.Outcome.CANCEL
                                if (outcome == SwipeToConfirm.Outcome.CANCEL) {
                                    scope.launch { offset.animateTo(0f, ClearlistMotion.iosSpring(0.3, 0.7)) }
                                    return@awaitEachGesture
                                }
                                confirming = true
                                haptics(ClearlistHaptic.MEDIUM)
                                val direction = if (at > 0f) 1 else -1
                                scope.launch {
                                    offset.animateTo(
                                        direction * SwipeToConfirm.SLIDE_OUT,
                                        ClearlistMotion.iosSpring(0.35, 0.8),
                                    )
                                }
                                scope.launch {
                                    delay(SwipeToConfirm.CONFIRM_MILLIS)
                                    confirm()
                                    delay(SwipeToConfirm.RESET_MILLIS - SwipeToConfirm.CONFIRM_MILLIS)
                                    offset.stop()
                                    offset.value = 0f
                                    confirming = false
                                }
                            }
                        }
                    },
                ),
        ) { content() }
    }
}

/** Under "Collect": a deeper green than the system's, so the white label reads (4.4:1, large bold text; 2.2:1 before). */
private val COLLECT_GREEN = Color(0xFF248A3D)

/** Under "Uncollect": a deeper orange than the system's, so the white label reads (5.1:1; 2.2:1 before). */
private val UNCOLLECT_ORANGE = Color(0xFFB35300)

/** What's under a row being swiped: green "Collect" with a tick, or orange "Uncollect" with an arrow, once far enough. */
@Composable
private fun RevealedBackground(
    isChecked: Boolean,
    offset: Float,
    green: Color,
    orange: Color,
    modifier: Modifier,
) {
    val labelStyle = appText(17f, Color.White, FontWeight.Bold)
    when {
        !isChecked && offset > 0f ->
            Row(
                modifier.background(green).padding(start = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("checkmark.circle.fill", 28f, Color.White)
                if (SwipeToConfirm.showsLabel(false, offset)) BasicText(stringResource(R.string.shopping_collect), style = labelStyle)
            }
        isChecked && offset < 0f ->
            Row(
                modifier.background(orange).padding(end = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (SwipeToConfirm.showsLabel(true, offset)) BasicText(stringResource(R.string.shopping_uncollect), style = labelStyle)
                Symbol("arrow.uturn.backward.circle.fill", 28f, Color.White)
            }
        else -> Spacer(modifier)
    }
}

/** A swiped row's offset: set directly while dragging, animated when let go (a new drag stops the animation). */
@Stable
private class SwipeOffset(
    initial: Float,
) {
    var value by mutableFloatStateOf(initial)
    private val mutex = MutatorMutex()

    suspend fun animateTo(
        target: Float,
        spec: AnimationSpec<Float>,
        velocity: Float = 0f,
    ) = mutex.mutate {
        animate(value, target, velocity, spec) { v, _ -> value = v }
        value = target
    }

    suspend fun stop() = mutex.mutate(MutatePriority.UserInput) {}
}

/** How swipe actions open and close. UIKit doesn't publish its spring; chosen, with barely any bounce. */
private val SettleSpring = ClearlistMotion.iosSpring<Float>(0.3, 0.86)

/** Each swipe button's least width when open. UIKit doesn't publish its own; chosen, not measured. */
private val SWIPE_BUTTON_WIDTH = 74.dp

/** Room each side of a shown label, so a long one ("Remove Permanent") isn't cut. */
private val SWIPE_LABEL_PADDING = 12.dp
private val FULL_SWIPE_MARGIN = 60.dp

/** UIKit adds a button's title under its icon only on tall rows; this cut-off is chosen, not published. */
private val TITLED_ROW_HEIGHT = 91.dp
private const val SWIPE_ICON_POINTS = 19f
