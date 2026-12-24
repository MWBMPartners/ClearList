package com.mwbm.clearlist.feature.home

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.ListTemplates
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.feature.groups.R as GroupsR

/** The tag of a row's menu, for tests. */
internal const val ROW_MENU_TAG: String = "home-row-menu"

/**
 * A list's long-press menu (iOS `HomeView.listMenu`, ViewsHomeView.swift:1209-1279): Rename… (not on a view-only
 * copy), Pin or Unpin, Make or Remove Permanent (not view-only); then Save Copy as Template (a list with items) and
 * Move to Templates (not a shared list), under "Template" when both apply; then Archive unless the list is
 * permanent; then, last and on their own, Clear Collected (n) when something is collected on a list that can be
 * changed and Delete unless the list is permanent. Destructive entries are red, as iOS draws them. "…" marks the
 * entries that ask for more before they act (a name); one that only confirms has none.
 */
@Composable
internal fun ListMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    list: ClearList,
    state: HomeState,
    actions: HomeActions,
    requests: HomeRequests,
) {
    val red = ClearlistTheme.tokens.system.red
    val collected = state.content.stats(list).checkedCount
    // The "Template" submenu, open in place of the menu (as SwiftUI opens a nested Menu).
    var showingTemplates by remember(expanded) { mutableStateOf(false) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag(ROW_MENU_TAG)) {
        fun run(action: () -> Unit) {
            onDismiss()
            action()
        }
        if (showingTemplates) {
            MenuEntry(stringResource(R.string.home_template_menu), "chevron.up") { showingTemplates = false }
            HorizontalDivider()
            actions.onSaveCopyAsTemplate?.let { copy -> SaveCopyEntry { run { copy(list) } } }
            actions.onMoveToTemplates?.let { move -> MoveToTemplatesEntry { run { move(list) } } }
            return@DropdownMenu
        }
        if (!list.isSharedViewer) {
            MenuEntry(stringResource(R.string.home_rename), "pencil") { run { requests.rename(list) } }
        }
        MenuEntry(
            stringResource(if (list.isPinned) R.string.home_unpin else R.string.home_pin),
            if (list.isPinned) "pin.slash.fill" else "pin.fill",
        ) { run { actions.onTogglePin(list) } }
        if (!list.isSharedViewer) {
            MenuEntry(
                stringResource(if (list.isPermanent) R.string.home_remove_permanent else R.string.home_make_permanent),
                if (list.isPermanent) "lock.open.fill" else "lock.fill",
            ) { run { actions.onTogglePermanent(list) } }
        }
        // Copy (the list stays) or convert (the list becomes the template), each only where it applies; grouped
        // under "Template" only when both do, so a lone action stays one tap.
        val copy = actions.onSaveCopyAsTemplate?.takeIf { state.content.stats(list).totalCount > 0 }
        val toTemplates = actions.onMoveToTemplates?.takeIf { ListTemplates.canMoveToTemplates(list) }
        if (copy != null || toTemplates != null) {
            HorizontalDivider()
            when {
                copy != null && toTemplates != null ->
                    MenuEntry(stringResource(R.string.home_template_menu), "square.on.square", trailingSymbol = "chevron.right") {
                        showingTemplates = true
                    }
                copy != null -> SaveCopyEntry { run { copy(list) } }
                toTemplates != null -> MoveToTemplatesEntry { run { toTemplates(list) } }
            }
        }
        // Folders (docs/groups/DESIGN.md §5.3 4, D46): any top-level list moves, but out of a shared folder's `group_id` only
        // when the person manages that folder.
        val folder =
            state.content.groups
                .firstOrNull { section -> section.lists.any { it.id == list.id } }
                ?.group
        val held =
            folder != null &&
                list.groupId == folder.id &&
                folder.isSharedRemotely &&
                list.shareRole != ShareRole.OWNER &&
                !actions.canManage(folder)
        val movable = GroupLogic.canFile(list) && !actions.isKept(list) && !held
        val remove = actions.onRemoveFromGroup?.takeIf { movable && folder != null }
        val move =
            actions.onMoveToGroup?.takeIf {
                movable && GroupLogic.movableTargets(state.content.groups.map { it.group }).any { it.id != folder?.id }
            }
        if (remove != null || move != null) HorizontalDivider()
        if (move != null) {
            MenuEntry(stringResource(GroupsR.string.groups_move_title) + "…", "folder.badge.plus") { run { requests.moveToGroup(list) } }
        }
        if (remove != null) {
            MenuEntry(stringResource(GroupsR.string.groups_page_remove_list), "rectangle.badge.minus") {
                run { requests.removeFromGroup(list) }
            }
        }
        if (!list.isPermanent) {
            HorizontalDivider()
            MenuEntry(stringResource(R.string.home_archive), "archivebox") { run { requests.archive(list) } }
        }
        // The destructive ones, last and on their own.
        val canClear = collected > 0 && !list.isSharedViewer
        if (canClear || !list.isPermanent) {
            HorizontalDivider()
            if (canClear) {
                MenuEntry(stringResource(R.string.home_clear_collected_menu, collected), "checkmark.circle.badge.xmark", red) {
                    run { requests.clearCollected(list) }
                }
            }
            if (!list.isPermanent) {
                MenuEntry(stringResource(R.string.home_delete), "trash", red) { run { actions.onDelete(list) } }
            }
        }
    }
}

/**
 * A template's long-press menu (ViewsHomeView.swift:1329-1360): Start List… (the "Start List" prompt), Edit Template
 * (opens it), Rename…, Move to Lists, then Delete Template.
 */
@Composable
internal fun TemplateMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    template: ClearList,
    actions: HomeActions,
    requests: HomeRequests,
) {
    val red = ClearlistTheme.tokens.system.red
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag(ROW_MENU_TAG)) {
        fun run(action: () -> Unit) {
            onDismiss()
            action()
        }
        if (actions.onStartFromTemplate != null) {
            MenuEntry(stringResource(R.string.home_start_list_menu), "plus.square.on.square") {
                run { requests.startFromTemplate(template) }
            }
        }
        MenuEntry(stringResource(R.string.home_edit_template), "pencil") { run { actions.onOpenList(template) } }
        MenuEntry(stringResource(R.string.home_rename), "pencil") { run { requests.rename(template) } }
        actions.onMoveToLists?.let { move ->
            MenuEntry(stringResource(R.string.home_move_to_lists), "arrow.uturn.backward") { run { move(template) } }
        }
        HorizontalDivider()
        MenuEntry(stringResource(R.string.home_delete_template), "trash", red) { run { actions.onDelete(template) } }
    }
}

@Composable
private fun SaveCopyEntry(onClick: () -> Unit) =
    MenuEntry(stringResource(R.string.home_save_copy_as_template), "doc.on.doc", onClick = onClick)

@Composable
private fun MoveToTemplatesEntry(onClick: () -> Unit) =
    MenuEntry(stringResource(R.string.home_move_to_templates), "rectangle.stack.badge.plus", onClick = onClick)

/** An entry with its icon at the trailing edge, as iOS draws menus; a submenu's shows a chevron there instead. */
@Composable
private fun MenuEntry(
    title: String,
    symbol: String,
    tint: Color? = null,
    trailingSymbol: String? = null,
    onClick: () -> Unit,
) {
    val color = tint ?: ClearlistTheme.colors.text
    DropdownMenuItem(
        text = { Text(title, color = color) },
        onClick = onClick,
        trailingIcon = {
            if (trailingSymbol != null) Symbol(trailingSymbol, 13f, ClearlistTheme.colors.textSecondary) else Symbol(symbol, 17f, color)
        },
    )
}
