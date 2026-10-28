package com.mwbm.clearlist.feature.home

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ClearList

/** The tag of a row's menu, for tests. */
internal const val ROW_MENU_TAG: String = "home-row-menu"

/**
 * A list's long-press menu (iOS `HomeView.listMenu`, ViewsHomeView.swift:1101-1165): Rename (not on a view-only
 * copy), Pin or Unpin, Make or Remove Permanent (not view-only), Clear Collected (n) when something is collected on
 * a list that can be changed; then the template entries (M7g; shown flat when only one applies); then, unless the
 * list is permanent, Archive and Delete. Destructive entries are red, as iOS draws them.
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
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag(ROW_MENU_TAG)) {
        fun run(action: () -> Unit) {
            onDismiss()
            action()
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
        if (collected > 0 && !list.isSharedViewer) {
            MenuEntry(stringResource(R.string.home_clear_collected_menu, collected), "checkmark.circle.badge.xmark", red) {
                run { requests.clearCollected(list) }
            }
        }
        // Copy (the list stays) or convert (the list becomes the template), each only where it applies (M7g).
        val copy = actions.onSaveCopyAsTemplate?.takeIf { state.content.stats(list).totalCount > 0 }
        val move = actions.onMoveToTemplates?.takeIf { !list.isSharedRemotely }
        if (copy != null || move != null) {
            HorizontalDivider()
            copy?.let { MenuEntry(stringResource(R.string.home_save_copy_as_template), "doc.on.doc") { run { it(list) } } }
            move?.let { MenuEntry(stringResource(R.string.home_move_to_templates), "rectangle.stack.badge.plus") { run { it(list) } } }
        }
        if (!list.isPermanent) {
            HorizontalDivider()
            MenuEntry(stringResource(R.string.home_archive), "archivebox") { run { requests.archive(list) } }
            MenuEntry(stringResource(R.string.home_delete), "trash", red) { run { actions.onDelete(list) } }
        }
    }
}

/**
 * A template's long-press menu (ViewsHomeView.swift:1213-1243): Start List (M7g), Edit Template (opens it), Rename,
 * Move to Lists (M7g), then Delete Template.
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
        actions.onStartFromTemplate?.let { start ->
            MenuEntry(stringResource(R.string.home_start_list), "plus.square.on.square") { run { start(template) } }
        }
        MenuEntry(stringResource(R.string.home_edit_template), "pencil") { run { actions.onOpenList(template) } }
        MenuEntry(stringResource(R.string.home_rename), "character.cursor.ibeam") { run { requests.rename(template) } }
        actions.onMoveToLists?.let { move ->
            MenuEntry(stringResource(R.string.home_move_to_lists), "arrow.uturn.backward") { run { move(template) } }
        }
        HorizontalDivider()
        MenuEntry(stringResource(R.string.home_delete_template), "trash", red) { run { actions.onDelete(template) } }
    }
}

@Composable
private fun MenuEntry(
    title: String,
    symbol: String,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val color = tint ?: ClearlistTheme.colors.text
    DropdownMenuItem(
        text = { Text(title, color = color) },
        onClick = onClick,
        trailingIcon = { Symbol(symbol, 17f, color) },
    )
}
