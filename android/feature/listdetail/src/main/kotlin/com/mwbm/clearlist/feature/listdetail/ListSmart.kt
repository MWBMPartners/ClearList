package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.data.WhenWhere
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.data.suggestedPurpose
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.launch

/** "What this list is for": written, or a suggestion accepted; where it came from shows, and it can be taken away. */
@Composable
internal fun PurposeSheet(
    list: ClearList,
    items: List<ListItem>,
    extras: ListExtras,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    var text by remember { mutableStateOf(list.purpose.orEmpty()) }
    var suggested by remember { mutableStateOf(extras.purposeWasSuggested(list)) }
    val suggestion = remember(items) { suggestedPurpose(items) }
    val title = stringResource(R.string.purpose_title)
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                title,
                60.dp,
                leading = { SheetButton(stringResource(R.string.purpose_cancel), appText(17f, colors.accent), onClick = close) },
                trailing = {
                    SheetButton(
                        stringResource(R.string.purpose_save),
                        appText(17f, colors.accent),
                        onClick = {
                            scope.launch { extras.setPurpose(list, text, suggested) }
                            close()
                        },
                    )
                },
            )
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BasicTextField(
                    text,
                    {
                        text = it.take(280)
                        suggested = false
                    },
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MinTouch)
                        .background(colors.field, RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius))
                        .testTag("list-purpose")
                        .semantics { contentDescription = title }
                        .padding(12.dp),
                    textStyle = appText(17f, colors.text),
                    cursorBrush = SolidColor(colors.accent),
                )
                if (text.isNotEmpty()) {
                    BasicText(
                        stringResource(if (suggested) R.string.purpose_from_contents else R.string.purpose_from_you),
                        style = appText(13f, colors.textSecondary),
                    )
                    PillChip(stringResource(R.string.purpose_remove), {
                        text = ""
                        suggested = false
                    }, Modifier.heightIn(min = MinTouch))
                } else if (suggestion != null) {
                    BasicText(stringResource(R.string.purpose_suggestion), style = appText(13f, colors.textSecondary))
                    PillChip(suggestion, {
                        text = suggestion
                        suggested = true
                    }, Modifier.heightIn(min = MinTouch))
                }
                BasicText(stringResource(R.string.purpose_note), style = appText(13f, colors.textSecondary))
            }
        }
    }
}

/** On "Kept for later": one suggestion of a list for things that belong together, with what would move, and Undo. */
@Composable
internal fun ClusterCard(
    kept: ClearList,
    items: List<ListItem>,
    extras: ListExtras,
) {
    val colors = ClearlistTheme.colors
    val scope = rememberCoroutineScope()
    var cluster by remember { mutableStateOf<ListExtras.Cluster?>(null) }
    var made by remember { mutableStateOf<ClearList?>(null) }
    LaunchedEffect(kept.id, items) { cluster = extras.cluster(kept) }
    val done = made
    val found = cluster
    if (done == null && found == null) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).styledCard().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (done != null) {
            BasicText(stringResource(R.string.cluster_made, done.name), style = appText(15f, colors.text))
            PillChip(stringResource(R.string.cluster_undo), {
                scope.launch {
                    extras.undoList(kept, done)
                    made = null
                }
            }, Modifier.heightIn(min = MinTouch))
        } else if (found != null) {
            BasicText(stringResource(R.string.cluster_offer, found.shared), style = appText(15f, colors.text))
            found.items.forEach { BasicText(it.name, style = appText(13f, colors.textSecondary)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillChip(stringResource(R.string.cluster_make), {
                    scope.launch {
                        made = extras.makeList(kept, found)
                        cluster = null
                    }
                }, Modifier.heightIn(min = MinTouch))
                PillChip(stringResource(R.string.cluster_no), {
                    extras.dismiss(found)
                    cluster = null
                }, Modifier.heightIn(min = MinTouch))
            }
        }
    }
}

/** Given by the screen that has a view model, only while V2 is on. */
internal class ListSmartEntry(
    val extras: ListExtras,
    val whenWhere: WhenWhere,
    val editReminders: () -> Unit,
    val editPurpose: () -> Unit,
)

internal val LocalListSmart = staticCompositionLocalOf<ListSmartEntry?> { null }
