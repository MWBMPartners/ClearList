package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.launch

// `Split With` (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.1): which of several shared lists to split a
// receipt on. iOS: ViewsGrocerySplitSheet.swift:354-386.

/** The sheet listing [lists] (emoji and name rows, newest first); picking one closes it and [onPick]s, Cancel just closes ([onDismiss]). */
@Composable
internal fun SplitWithSheet(
    lists: List<ClearList>,
    onPick: (ClearList) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val picked by rememberUpdatedState(onPick)
    var closed by remember { mutableStateOf(false) }
    val close: (ClearList?) -> Unit = { list ->
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                if (list != null) picked(list) else dismissed()
            }
        }
    }
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.receipt_split_with)
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                title,
                66.dp,
                37.dp,
                leading = {
                    SheetButton(
                        stringResource(R.string.cancel),
                        AppFont.app(17f, FontWeight.Normal).copy(color = colors.text),
                        onClick = { close(null) },
                    )
                },
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                for (list in lists) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .testTag(AnalyticsTags.splitList(list.name))
                            .clickable(role = Role.Button) { close(list) }
                            .padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(list.emoji, style = AppFont.app(17f, FontWeight.Normal))
                        BasicText(
                            list.name,
                            Modifier.weight(1f),
                            style = AppFont.app(17f, FontWeight.Normal).copy(color = colors.text),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}
