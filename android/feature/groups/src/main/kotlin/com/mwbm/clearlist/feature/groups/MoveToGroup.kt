package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.ListMarker
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.component.listMarkerWidth
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/** A group the Move to Group picker offers (those where the person is the owner or an admin, §5.3 4). */
public data class MoveTarget(
    val id: UUID,
    val name: String,
    val emoji: String,
    val accentColorHex: String,
)

/** Move to Group (§5.3 4): the groups the list can go into. */
@Composable
public fun MoveToGroupPicker(
    listName: String,
    onNewFolder: () -> Unit,
    targets: List<MoveTarget>,
    onPick: (MoveTarget) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GroupsPage(
        title = stringResource(R.string.groups_move_title),
        modifier = modifier.testTag("move-to-group"),
        leading = { BarButton(stringResource(R.string.groups_cancel), onCancel) },
    ) {
        SectionLabel(stringResource(R.string.groups_move_header, listName))
        Column {
            val rows = targets.size + 1
            targets.forEachIndexed { index, target ->
                FormRow(
                    FormRowPosition.of(index, rows),
                    Modifier.clickable(role = Role.Button) { onPick(target) }.testTag("move-target-${target.id}"),
                    separatorStart = 16.dp + listMarkerWidth(30.dp) + 12.dp,
                ) {
                    ListMarker(target.accentColorHex, target.emoji, ListType.GENERAL, size = 30.dp)
                    BasicText(
                        target.name,
                        Modifier.weight(1f).padding(start = 12.dp),
                        style = formBody(ClearlistTheme.colors.text),
                        maxLines = 1,
                    )
                    Symbol("chevron.right", 17f, formTertiaryLabel())
                }
            }
            FormActionRow(
                FormRowPosition.of(targets.size, rows),
                stringResource(R.string.groups_move_new_folder),
                onNewFolder,
                Modifier.testTag("move-new-folder"),
                symbol = "folder.badge.plus",
            )
        }
    }
}

/** What a move asks first. */
public enum class MoveConfirmKind {
    /** Moving a list into a group: everyone in it will see and edit the list. */
    JOIN,

    /** An admin who isn't the owner moves their own list in: the group's owner will own it. */
    JOIN_OWNER_CHANGES,

    /** Taking a list out: people who are only in the group lose access. */
    LEAVE,

    /** A list the server can't hold in a shared folder: only this person sees it there (D46). */
    PERSONAL,
}

/** The confirmations of a move (§5.3 4); the owner-change line comes after the visibility line when it applies. */
@Composable
public fun MoveConfirmation(
    kind: MoveConfirmKind,
    groupName: String,
    ownerName: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Prompt(
        title = stringResource(if (kind == MoveConfirmKind.LEAVE) R.string.groups_page_remove_list else R.string.groups_move_title),
        onDismiss = onDismiss,
        buttons = {
            PromptButton(stringResource(R.string.groups_cancel), onDismiss, bold = true)
            PromptButton(
                stringResource(if (kind == MoveConfirmKind.LEAVE) R.string.groups_remove_button else R.string.groups_move_button),
                onConfirm,
            )
        },
    ) {
        when (kind) {
            MoveConfirmKind.JOIN -> PromptMessage(stringResource(R.string.groups_move_confirm_visible, groupName))
            MoveConfirmKind.JOIN_OWNER_CHANGES ->
                PromptMessage(
                    stringResource(R.string.groups_move_confirm_visible, groupName) + "\n\n" +
                        stringResource(R.string.groups_move_confirm_owner, ownerName ?: stringResource(R.string.history_someone)),
                )
            MoveConfirmKind.LEAVE -> PromptMessage(stringResource(R.string.groups_move_confirm_remove, groupName))
            MoveConfirmKind.PERSONAL -> PromptMessage(stringResource(R.string.groups_move_confirm_unseen, groupName))
        }
    }
}
