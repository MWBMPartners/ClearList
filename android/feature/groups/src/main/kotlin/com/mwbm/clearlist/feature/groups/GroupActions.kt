package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ListColourSwatches
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.PromptTextField
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.featureslogic.GroupActionRules

// The Groups tab's actions on a group (ClearList V2 G7; iOS ViewsGroupActions.swift): colour, rename, people (where ownership
// is handed over), archive and leave. Archive and leave ask first.

/** The menu behind a row's "more" button and long press. */
@Composable
internal fun GroupActionMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    row: GroupsHomeRow,
    onAction: (GroupActionRules.Action) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val red = ClearlistTheme.tokens.system.red
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        for (action in row.actions) {
            val destructive = action == GroupActionRules.Action.LEAVE || action == GroupActionRules.Action.DELETE
            val tint = if (destructive) red else colors.text
            val (title, symbol) =
                when (action) {
                    GroupActionRules.Action.COLOUR -> R.string.groups_action_colour to "paintpalette"
                    GroupActionRules.Action.RENAME -> R.string.groups_action_rename to "pencil"
                    GroupActionRules.Action.PEOPLE ->
                        (if (row.isShared) R.string.groups_action_people else R.string.groups_action_share) to "person.2"
                    GroupActionRules.Action.ARCHIVE -> R.string.groups_action_archive to "archivebox"
                    GroupActionRules.Action.LEAVE -> R.string.groups_action_leave to "rectangle.portrait.and.arrow.right"
                    GroupActionRules.Action.DELETE -> R.string.groups_action_delete to "trash"
                }
            DropdownMenuItem(
                text = { Text(stringResource(title), color = tint) },
                onClick = {
                    onDismiss()
                    onAction(action)
                },
                trailingIcon = { Symbol(symbol, 17f, tint) },
                modifier = Modifier.testTag("group-action-${action.name.lowercase()}"),
            )
        }
    }
}

/** The prompts and sheet behind the chosen action. */
@Composable
internal fun GroupActionPrompts(
    prompt: GroupPrompt?,
    viewModel: GroupsHomeViewModel,
    /** The folder is about to go (archived, left or deleted): its page closes first. */
    onGoing: () -> Unit = {},
) {
    val dismiss = viewModel::dismissPrompt
    val cancel: @Composable () -> Unit = {
        PromptButton(stringResource(R.string.groups_cancel), dismiss, bold = true)
    }
    val red = ClearlistTheme.tokens.system.red
    when (prompt) {
        null -> Unit
        is GroupPrompt.Rename -> {
            var name by rememberSaveable(prompt.id) { mutableStateOf(prompt.name) }
            val save = { viewModel.rename(prompt.id, name) }
            Prompt(
                stringResource(R.string.groups_action_rename_title),
                dismiss,
                buttons = {
                    cancel()
                    PromptButton(stringResource(R.string.groups_action_save), save, enabled = name.isNotBlank())
                },
            ) { PromptTextField(name, { name = it }, stringResource(R.string.groups_new_name), onDone = save) }
        }
        is GroupPrompt.Colour -> {
            var hex by rememberSaveable(prompt.id) { mutableStateOf(prompt.accentColorHex) }
            ClearlistBottomSheet(onDismissRequest = dismiss) {
                GroupsPage(
                    title = stringResource(R.string.groups_new_accent),
                    leading = { BarButton(stringResource(R.string.groups_cancel), dismiss) },
                    trailing = {
                        BarButton(
                            stringResource(R.string.groups_done),
                            { viewModel.setColour(prompt.id, hex) },
                            Modifier.testTag("group-colour-done"),
                            bold = true,
                        )
                    },
                ) {
                    Column(Modifier.padding(16.dp)) { ListColourSwatches(hex, { hex = it }) }
                }
            }
        }
        is GroupPrompt.Archive ->
            Prompt(
                stringResource(R.string.groups_action_archive_title, prompt.name),
                dismiss,
                buttons = {
                    cancel()
                    PromptButton(
                        stringResource(R.string.groups_action_archive_confirm),
                        {
                            onGoing()
                            viewModel.archive(prompt.id)
                        },
                        Modifier.testTag("group-archive-confirm"),
                    )
                },
            ) { PromptMessage(GroupActionRules.archiveMessage(prompt.isShared)) }
        is GroupPrompt.Leave ->
            Prompt(
                stringResource(R.string.groups_action_leave_title, prompt.name),
                dismiss,
                buttons = {
                    cancel()
                    PromptButton(
                        stringResource(R.string.groups_action_leave_confirm),
                        {
                            onGoing()
                            viewModel.leave(prompt.id)
                        },
                        Modifier.testTag("group-leave-confirm"),
                        color = red,
                    )
                },
            ) { PromptMessage(prompt.message) }
        is GroupPrompt.Delete -> {
            val delete = { keepLists: Boolean ->
                onGoing()
                viewModel.delete(prompt.id, keepLists)
            }
            Prompt(
                stringResource(R.string.groups_delete_title, prompt.name),
                dismiss,
                buttons = {
                    cancel()
                    PromptButton(
                        stringResource(if (prompt.count == 0) R.string.groups_delete_folder else R.string.groups_delete_keep),
                        { delete(true) },
                        Modifier.testTag("delete-group-keep"),
                        color = if (prompt.count == 0) red else Color.Unspecified,
                    )
                    if (prompt.count > 0) {
                        PromptButton(
                            pluralStringResource(R.plurals.groups_delete_with_lists, prompt.count, prompt.count),
                            { delete(false) },
                            Modifier.testTag("delete-group-all"),
                            color = red,
                        )
                    }
                },
            ) { PromptMessage(prompt.message) }
        }
        is GroupPrompt.Failed ->
            Prompt(
                stringResource(R.string.groups_action_failed_title),
                dismiss,
                buttons = { PromptButton(stringResource(R.string.groups_action_ok), dismiss, bold = true) },
            ) { PromptMessage(prompt.message) }
    }
}
