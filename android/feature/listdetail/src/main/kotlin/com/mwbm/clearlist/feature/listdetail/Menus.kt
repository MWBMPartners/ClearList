package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics

/** One entry of a menu: iOS's `Label(title, systemImage:)` in a `Menu` or `.contextMenu`. */
@Immutable
public data class MenuEntry(
    val title: String,
    val symbol: String?,
    /** iOS `role: .destructive`: red. */
    val destructive: Boolean = false,
    /** A separator above it (iOS `Divider()` or a new `Section`). */
    val divided: Boolean = false,
    val enabled: Boolean = true,
    /** A second, quieter line (a picker's current value). */
    val subtitle: String? = null,
    /** A tick at the leading edge (a picker's chosen option). */
    val checked: Boolean = false,
    /** A section's title (iOS `Section("Give To")`): small, grey, not a button. */
    val header: Boolean = false,
    /** The row's test tag: iOS's `accessibilityIdentifier` on the button. */
    val tag: String? = null,
    val onClick: () -> Unit = {},
)

/**
 * A menu in the style's colours (iOS `Menu` and `.contextMenu`): each entry's title with its icon at the trailing
 * edge, as iOS lays them out, destructive ones in red, sections divided by a wider gap. Picking an entry closes it.
 */
@Composable
public fun ContextMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    entries: List<MenuEntry>,
    modifier: Modifier = Modifier,
    closesOnPick: (MenuEntry) -> Boolean = { true },
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    DropdownMenu(
        expanded = expanded && entries.isNotEmpty(),
        onDismissRequest = onDismiss,
        modifier = modifier.widthIn(min = 250.dp),
        shape = RoundedCornerShape(MENU_RADIUS),
        containerColor = colors.surface,
    ) {
        entries.forEachIndexed { index, entry ->
            if (entry.divided && index > 0) Spacer(Modifier.fillMaxWidth().height(8.dp))
            if (entry.header) {
                BasicText(
                    entry.title,
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp).semantics { heading() },
                    style = appText(13f, colors.textSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                return@forEachIndexed
            }
            val color =
                when {
                    !entry.enabled -> colors.textTertiary
                    entry.destructive -> tokens.system.red
                    else -> colors.text
                }
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entries.any { it.checked }) {
                            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                if (entry.checked) Symbol("checkmark", 14f, color)
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            BasicText(entry.title, style = appText(17f, color), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            entry.subtitle?.let { BasicText(it, style = appText(13f, colors.textSecondary), maxLines = 1) }
                        }
                    }
                },
                modifier = if (entry.tag != null) Modifier.testTag(entry.tag) else Modifier,
                onClick = {
                    entry.onClick()
                    if (closesOnPick(entry)) onDismiss()
                },
                enabled = entry.enabled,
                trailingIcon = entry.symbol?.let { { Symbol(it, 17f, color) } },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
            )
        }
    }
}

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

private val MENU_RADIUS = 14.dp
