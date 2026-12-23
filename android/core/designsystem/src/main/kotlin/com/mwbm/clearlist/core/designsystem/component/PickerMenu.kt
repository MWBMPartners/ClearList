package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

/** The menu of a menu picker (iOS 26's `Picker` in a row): every option, the chosen one ticked. */
@Composable
public fun PickerMenu(
    open: Boolean,
    onClose: () -> Unit,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = ClearlistTheme.tokens.colors
    DropdownMenu(expanded = open, onDismissRequest = onClose, shape = RoundedCornerShape(14.dp), containerColor = colors.surface) {
        options.forEachIndexed { index, option ->
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            if (index == selectedIndex) Symbol("checkmark", 14f, colors.text)
                        }
                        BasicText(option, style = systemText(colors.text), maxLines = 1)
                    }
                },
                onClick = {
                    onClose()
                    if (index != selectedIndex) onSelect(index)
                },
                modifier = Modifier.semantics { selected = index == selectedIndex },
            )
        }
    }
}
