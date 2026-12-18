package com.mwbm.clearlist.feature.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText

/** One entry of a menu: iOS's `Label(title, systemImage:)` in a `Menu`, a `Picker`'s option or a `.contextMenu`. */
@Immutable
internal data class MenuEntry(
    val title: String,
    val symbol: String?,
    /** iOS `role: .destructive`: red. */
    val destructive: Boolean = false,
    /** A separator above it (iOS `Divider()`). */
    val divided: Boolean = false,
    /** A tick at the leading edge (a picker's chosen option). */
    val checked: Boolean = false,
    /** The test tag of the entry (the iOS accessibility identifier), when it has one. */
    val tag: String? = null,
    val onClick: () -> Unit,
)

/**
 * A menu in the style's colours (iOS `Menu`, a menu `Picker` and `.contextMenu`), as the list screen's menus draw it:
 * each entry's title with its icon at the trailing edge, destructive ones in red, divided sections. Picking an entry
 * closes it.
 */
@Composable
internal fun ContextMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    entries: List<MenuEntry>,
    modifier: Modifier = Modifier,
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
            val color = if (entry.destructive) tokens.system.red else colors.text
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
                        }
                    }
                },
                onClick = {
                    entry.onClick()
                    onDismiss()
                },
                trailingIcon = entry.symbol?.let { { Symbol(it, 17f, color) } },
                modifier = if (entry.tag != null) Modifier.testTag(entry.tag) else Modifier,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
            )
        }
    }
}

private val MENU_RADIUS = 14.dp
