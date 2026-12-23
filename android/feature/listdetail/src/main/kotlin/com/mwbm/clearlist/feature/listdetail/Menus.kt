package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics

/**
 * A long press opens a menu (iOS `.contextMenu`), with a medium haptic, without taking taps, swipes or scrolling
 * from the row; TalkBack offers it as the row's long-press action.
 */
@Composable
public fun Modifier.longPressMenu(
    enabled: Boolean,
    onLongPress: () -> Unit,
): Modifier {
    if (!enabled) return this
    val haptics = rememberClearlistHaptics()
    val open by rememberUpdatedState(onLongPress)
    return semantics { onLongClick { true.also { open() } } }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val lifted =
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitLiftOrMove(down, viewConfiguration.touchSlop) }
                if (lifted == null) {
                    haptics(ClearlistHaptic.MEDIUM)
                    open()
                    // The press that opened the menu isn't also a tap on the row or its checkbox.
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
        }
}

/** Returns once the pointer lifts, moves past [slop], or something else takes it; never on its own. */
private suspend fun AwaitPointerEventScope.awaitLiftOrMove(
    down: PointerInputChange,
    slop: Float,
) {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return
        if (!change.pressed || change.isConsumed || (change.position - down.position).getDistance() > slop) return
    }
}
