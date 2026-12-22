package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.FileByHandActions
import com.mwbm.clearlist.core.data.inbox.FileByHandDraft
import com.mwbm.clearlist.core.data.inbox.FileByHandOutcome
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import kotlinx.coroutines.launch
import java.util.UUID

public fun inboxByHandTag(id: String): String = "inbox-by-hand-$id"

public const val BY_HAND_NAME_TAG: String = "file-by-hand-name"
public const val BY_HAND_LIST_TAG: String = "file-by-hand-list"
public const val BY_HAND_SAVE_TAG: String = "file-by-hand-save"
public const val BY_HAND_CANCEL_TAG: String = "file-by-hand-cancel"
public const val BY_HAND_NOTE_TAG: String = "file-by-hand-note"

public fun byHandListTag(id: UUID): String = "file-by-hand-list-$id"

/** A waiting capture that never reached the server can be made an item by hand (iOS `InboxRowView`, ViewsInboxRow.swift:136). */
@Composable
internal fun FileByHandButton(
    row: InboxRow,
    actions: FileByHandActions?,
) {
    if (actions == null || !row.isLocalOnly) return
    val itemId = remember(row.outboxItemId) { row.outboxItemId?.let { runCatching { UUID.fromString(it) }.getOrNull() } } ?: return
    var open by remember(row.id) { mutableStateOf(false) }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { open = true }
            .testTag(inboxByHandTag(row.id)),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(stringResource(R.string.by_hand_button), style = appText(17f, ClearlistTheme.colors.accent))
    }
    if (open) {
        val sheet = rememberClearlistSheetState(InboxDetents)
        ClearlistBottomSheet(
            onDismissRequest = { open = false },
            state = sheet,
            containerColor = ClearlistTheme.colors.canvas,
        ) {
            FileByHandContent(itemId, actions) { open = false }
        }
    }
}

/** iOS `FileByHandSheet` (ViewsSmartCapture.swift:340): a name, the list, and Save. */
@Composable
internal fun FileByHandContent(
    itemId: UUID,
    actions: FileByHandActions,
    close: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<FileByHandDraft?>(null) }
    var name by remember { mutableStateOf("") }
    var listId by remember { mutableStateOf<UUID?>(null) }
    var picking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(itemId) {
        val found = actions.draft(itemId)
        draft = found
        name = found?.name.orEmpty()
        listId = found?.listId
        if (found == null) problem = R.string.by_hand_gone
    }
    val ready = !saving && draft != null && name.isNotBlank() && listId != null
    Column(Modifier.fillMaxSize().imePadding()) {
        SheetBar(
            title = stringResource(R.string.by_hand_title),
            height = 64.dp,
            leading = {
                SheetButton(
                    stringResource(R.string.by_hand_cancel),
                    appText(17f, colors.text),
                    Modifier.heightIn(min = 48.dp).testTag(BY_HAND_CANCEL_TAG),
                    enabled = !saving,
                    onClick = close,
                )
            },
            trailing = {
                SheetButton(
                    stringResource(R.string.by_hand_save),
                    appText(17f, if (ready) colors.text else colors.textSecondary, FontWeight.SemiBold),
                    Modifier.heightIn(min = 48.dp).testTag(BY_HAND_SAVE_TAG),
                    enabled = ready,
                    onClick = {
                        // Set here, not in the coroutine: a second tap in the same frame finds it.
                        if (!saving) {
                            saving = true
                            problem = null
                            scope.launch {
                                when (actions.save(itemId, name, listId)) {
                                    FileByHandOutcome.SAVED -> close()
                                    FileByHandOutcome.GONE -> problem = R.string.by_hand_gone
                                    FileByHandOutcome.PHOTO_UNREADABLE -> problem = R.string.by_hand_photo_unreadable
                                    FileByHandOutcome.REFUSED -> Unit
                                }
                                saving = false
                            }
                        }
                    },
                )
            },
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            val lists = draft?.lists.orEmpty()
            val note = draft?.fileIsDropped == true
            val open = if (picking) lists.size else 0
            val count = 2 + open + if (note) 1 else 0
            val label = stringResource(R.string.by_hand_name)
            FormRow(FormRowPosition.of(0, count)) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    textStyle = appText(17f, colors.text),
                    cursorBrush = SolidColor(colors.accent),
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 24.dp)
                            .semantics { contentDescription = label }
                            .testTag(BY_HAND_NAME_TAG),
                    decorationBox = { field ->
                        Box {
                            if (name.isEmpty()) BasicText(label, style = appText(17f, colors.textSecondary))
                            field()
                        }
                    },
                )
            }
            FormActionRow(
                FormRowPosition.of(1, count),
                stringResource(R.string.by_hand_list),
                onClick = { picking = !picking },
                modifier = Modifier.testTag(BY_HAND_LIST_TAG),
                value = lists.firstOrNull { it.id == listId }?.name,
                chevron = true,
            )
            if (picking) {
                lists.forEachIndexed { index, list ->
                    FormRow(
                        FormRowPosition.of(2 + index, count),
                        Modifier
                            .selectable(list.id == listId, role = Role.RadioButton) {
                                listId = list.id
                                picking = false
                            }.testTag(byHandListTag(list.id)),
                    ) {
                        BasicText(list.name, Modifier.weight(1f).padding(start = 16.dp), style = appText(17f, colors.text))
                        if (list.id == listId) Symbol("checkmark", 17f, colors.accent)
                    }
                }
            }
            if (note) {
                FormRow(FormRowPosition.of(count - 1, count)) {
                    BasicText(
                        stringResource(if (draft?.hasWords == false) R.string.by_hand_name_only else R.string.by_hand_words_only),
                        Modifier.weight(1f),
                        style = appText(13f, colors.textSecondary),
                    )
                }
            }
            problem?.let {
                BasicText(
                    stringResource(it),
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(BY_HAND_NOTE_TAG),
                    style = appText(13f, WarningText.color()),
                )
            }
        }
    }
}
