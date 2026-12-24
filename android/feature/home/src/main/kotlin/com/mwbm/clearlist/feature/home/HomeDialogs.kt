package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.feature.groups.MoveConfirmKind
import com.mwbm.clearlist.feature.groups.MoveConfirmation
import com.mwbm.clearlist.feature.groups.MoveTarget
import com.mwbm.clearlist.feature.groups.MoveToGroupPicker
import com.mwbm.clearlist.feature.groups.R as GroupsR

// The prompts Home's row actions open (ViewsHomeView.swift:518-574; ViewsComponentsListDeletionUndo.swift:120-127):
// iOS alerts and confirmation dialogs, drawn as Material alert dialogs in the style's colours.

internal const val DIALOG_TAG: String = "home-dialog"
internal const val RENAME_FIELD_TAG: String = "rename-list-name"
internal const val TEMPLATE_NAME_FIELD_TAG: String = "template-start-name"

/**
 * Where Home's prompts are shown: a dialog window in the app. Tests draw them in place instead (Robolectric never
 * lets a text field in a dialog window settle).
 */
internal fun interface PromptWindow {
    @Composable
    fun Show(
        onDismiss: () -> Unit,
        content: @Composable () -> Unit,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
internal val DialogPromptWindow: PromptWindow =
    PromptWindow { onDismiss, content -> BasicAlertDialog(onDismissRequest = onDismiss) { content() } }

internal val LocalPromptWindow: ProvidableCompositionLocal<PromptWindow> = staticCompositionLocalOf { DialogPromptWindow }

/**
 * A Material alert: [title], then [body], then [buttons] at the trailing edge (they wrap when they don't fit), on
 * the dialog surface with its 28 dp corners.
 */
@Composable
private fun Prompt(
    title: String,
    onDismiss: () -> Unit,
    buttons: @Composable () -> Unit,
    body: @Composable () -> Unit,
) {
    LocalPromptWindow.current.Show(onDismiss) {
        Surface(
            Modifier.widthIn(min = 280.dp, max = 560.dp).testTag(DIALOG_TAG).semantics { paneTitle = title },
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = ClearlistTheme.colors.text)
                Column(Modifier.padding(top = 16.dp, bottom = 24.dp)) { body() }
                FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { buttons() }
            }
        }
    }
}

@Composable
private fun Message(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = ClearlistTheme.colors.textSecondary)

@Composable
private fun PromptButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color? = null,
    bold: Boolean = false,
) = TextButton(onClick = onClick, modifier = modifier) {
    Text(text, color = color ?: ClearlistTheme.colors.accent, fontWeight = if (bold) FontWeight.SemiBold else null)
}

/**
 * `Archive “{name}”?` (ViewsHomeView.swift:522-544): a reason from [ClearList.archiveReasons], or none ("Archive"), or
 * Cancel, under "Choose a reason (optional) — helps you organise your archive." iOS shows it as an action sheet.
 */
@Composable
internal fun ArchiveReasonDialog(
    name: String,
    onChoose: (String?) -> Unit,
    onCancel: () -> Unit,
) {
    Prompt(
        stringResource(R.string.home_archive_title, name),
        onCancel,
        buttons = { PromptButton(stringResource(R.string.home_cancel), onCancel, bold = true) },
    ) {
        Message(stringResource(R.string.home_archive_message))
        Column(Modifier.padding(top = 8.dp)) {
            for (reason in ClearList.archiveReasons) PromptButton(reason, { onChoose(reason) }, modifier = Modifier.fillMaxWidth())
            PromptButton(stringResource(R.string.home_archive), { onChoose(null) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * "Rename List" with the name in a "List name" field, Save and Cancel (ViewsHomeView.swift:546-556); for a template,
 * from Templates' menu, "Rename Template" and "Template name".
 */
@Composable
internal fun RenameDialog(
    current: String,
    isTemplate: Boolean,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf(current) }
    Prompt(
        stringResource(if (isTemplate) R.string.home_rename_template_title else R.string.home_rename_title),
        onCancel,
        buttons = {
            PromptButton(stringResource(R.string.home_cancel), onCancel)
            PromptButton(stringResource(R.string.home_save), { onSave(text) }, bold = true)
        },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            placeholder = { Text(stringResource(if (isTemplate) R.string.home_template_name else R.string.home_list_name)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSave(text) }),
            modifier = Modifier.fillMaxWidth().testTag(RENAME_FIELD_TAG),
        )
    }
}

/**
 * "Start List" (iOS `StartFromTemplateAlert`, ViewsHomeView.swift:1584-1612): "Creates a new list with
 * every item from {template}, ready to tick off.", a "List name" field holding the template's name, Cancel and
 * Start. [templateName] is read when the prompt opens, so it still reads right if sync removes the template.
 */
@Composable
internal fun StartFromTemplateDialog(
    templateName: String,
    onStart: (name: String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf(templateName) }
    Prompt(
        stringResource(R.string.home_start_list),
        onCancel,
        buttons = {
            PromptButton(stringResource(R.string.home_cancel), onCancel)
            PromptButton(stringResource(R.string.home_start), { onStart(text) }, bold = true)
        },
    ) {
        Message(stringResource(R.string.home_start_from_template_message, templateName))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.home_list_name)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onStart(text) }),
            modifier = Modifier.padding(top = 16.dp).fillMaxWidth().testTag(TEMPLATE_NAME_FIELD_TAG),
        )
    }
}

/** `Clear Collected Items from “{name}”?` → "Clear {n} Collected" (destructive) or Cancel (ViewsHomeView.swift:558-573). */
@Composable
internal fun ClearCollectedDialog(
    name: String,
    count: Int,
    onClear: () -> Unit,
    onCancel: () -> Unit,
    isProject: Boolean = false,
) {
    Prompt(
        stringResource(R.string.home_clear_collected_title, name),
        onCancel,
        buttons = {
            PromptButton(stringResource(R.string.home_cancel), onCancel, bold = true)
            PromptButton(stringResource(R.string.home_clear_collected_button, count), onClear, color = ClearlistTheme.tokens.system.red)
        },
    ) {
        Message(
            stringResource(if (isProject) R.string.home_clear_collected_message_project else R.string.home_clear_collected_message),
        )
    }
}

/** "Couldn't Delete List" with the engine's reason and OK, when a shared list's delete was refused (it is back). */
@Composable
internal fun CouldntDeleteDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    Prompt(
        stringResource(R.string.home_couldnt_delete),
        onDismiss,
        buttons = { PromptButton(stringResource(R.string.home_ok), onDismiss, bold = true) },
    ) { Message(message) }
}

/**
 * Delete a group (docs/groups/DESIGN.md D17, §5.3 1): "Delete group, keep its lists" (they stay as ordinary lists), "Delete group and
 * its N lists" (destructive, each list deleted first), or Cancel. OWNER REVIEW copy.
 */
@Composable
internal fun DeleteGroupDialog(
    name: String,
    listCount: Int,
    onChoose: (keepLists: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    Prompt(
        stringResource(GroupsR.string.groups_delete_title, name),
        onCancel,
        buttons = {
            PromptButton(stringResource(R.string.home_cancel), onCancel, bold = true)
            PromptButton(
                stringResource(GroupsR.string.groups_delete_keep),
                { onChoose(true) },
                modifier = Modifier.testTag(DELETE_GROUP_KEEP_TAG),
            )
            if (listCount > 0) {
                PromptButton(
                    pluralStringResource(GroupsR.plurals.groups_delete_with_lists, listCount, listCount),
                    { onChoose(false) },
                    color = ClearlistTheme.tokens.system.red,
                    modifier = Modifier.testTag(DELETE_GROUP_ALL_TAG),
                )
            }
        },
    ) { Message(stringResource(GroupsR.string.groups_delete_message)) }
}

internal const val DELETE_GROUP_KEEP_TAG: String = "delete-group-keep"
internal const val DELETE_GROUP_ALL_TAG: String = "delete-group-all"

/**
 * Move to Folder… (docs/groups/DESIGN.md §5.3 4, D46): the folders the list can go into, then what the move says first: who
 * loses access on leaving a shared folder (D14), and who will see it in a shared one. The picker is a page over the screen; the
 * confirmations are prompts over it. [current] is the folder the list is in now.
 */
@Composable
internal fun MoveToGroupDialogs(
    list: ClearList,
    current: ClearList?,
    groups: List<ClearList>,
    canManage: (ClearList) -> Boolean,
    onMove: (ClearList) -> Unit,
    onCancel: () -> Unit,
) {
    var chosen by remember { mutableStateOf<ClearList?>(null) }
    var left by remember { mutableStateOf(false) }
    MoveToGroupPicker(
        targets = groups.filter { it.id != current?.id }.map { MoveTarget(it.id, it.name, it.emoji, it.accentColorHex) },
        onPick = { target ->
            chosen = groups.firstOrNull { it.id == target.id }
            left = false
        },
        onCancel = onCancel,
    )
    chosen?.let { group ->
        val leaving = current?.takeIf { !left && it.isSharedRemotely && list.groupId == it.id }
        when {
            leaving != null ->
                MoveConfirmation(MoveConfirmKind.LEAVE, leaving.name, null, onConfirm = { left = true }, onDismiss = { chosen = null })
            group.isSharedRemotely && GroupLogic.usesGroupId(list, group, canManage(group)) ->
                MoveConfirmation(
                    if (list.isSharedRemotely) MoveConfirmKind.JOIN_OWNER_CHANGES else MoveConfirmKind.JOIN,
                    group.name,
                    null,
                    onConfirm = { onMove(group) },
                    onDismiss = { chosen = null },
                )
            else ->
                LaunchedEffect(group.id) {
                    chosen = null
                    onMove(group)
                }
        }
    }
}
