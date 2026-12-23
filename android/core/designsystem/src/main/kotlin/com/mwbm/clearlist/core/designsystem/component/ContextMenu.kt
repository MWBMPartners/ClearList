package com.mwbm.clearlist.core.designsystem.component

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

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

private val MENU_RADIUS = 14.dp
