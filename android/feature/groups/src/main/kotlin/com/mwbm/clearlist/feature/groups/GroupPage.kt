package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormRowTitle
import com.mwbm.clearlist.core.designsystem.component.LabelValueRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.model.ClearList
import java.util.UUID

/** What the group page shows (§5.3 3). */
public data class GroupPageState(
    val group: ClearList,
    /** The lists in the folder, in Lists' order. */
    val lists: List<UUID>,
    /** The lists a shared folder can't hold: only this person sees them here (D46). */
    val own: List<UUID> = emptyList(),
    /** Members' names when the group is shared (the People row says how many). */
    val memberNames: List<String> = emptyList(),
    val isShared: Boolean = false,
    /** The person may add and remove lists, and share: the owner or an admin (D13). */
    val canManage: Boolean = true,
    /** Items on the group root itself (D4): shown only when there are some. */
    val otherItems: List<String> = emptyList(),
    val rulesPresetName: String,
    /** Why the last list couldn't be added or taken out (iOS `errorText`, ViewsGroupPage.swift). */
    val problem: String? = null,
)

/**
 * The group page (§5.3 3): its lists with "New list in this group", People (when shared), List Rules and Share, then "Other items"
 * only when there are some. Opening a list, a list's menu and the group feed are the host's.
 */
@Composable
public fun GroupPage(
    state: GroupPageState,
    onDone: () -> Unit,
    onNewList: () -> Unit,
    onAddLists: () -> Unit,
    onPeople: () -> Unit,
    onRules: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    /** "New project in this group", with the V2 shell on (null otherwise). */
    onNewProject: (() -> Unit)? = null,
    /** The group's feed, once it is shared. */
    onActivity: () -> Unit = {},
    /** The folder's menu, the same as its row's on the Folders tab. */
    menu: (@Composable () -> Unit)? = null,
    /** The rows Lists has, for these lists: the host's (feature/home's, which this module can't depend on). */
    listRows: @Composable (List<UUID>) -> Unit = {},
) {
    val colors = ClearlistTheme.colors
    GroupsPage(
        title = state.group.name,
        modifier = modifier.testTag("group-page"),
        leading = menu,
        trailing = { BarButton(stringResource(R.string.groups_done), onDone, bold = true) },
    ) {
        state.problem?.let {
            Column(Modifier.padding(top = 24.dp)) {
                FormRow(FormRowPosition.of(0, 1), Modifier.testTag("group-problem").semantics { liveRegion = LiveRegionMode.Polite }) {
                    BasicText(it, style = appText(13f, WarningText.color()))
                }
            }
        }
        SectionLabel(stringResource(R.string.groups_page_lists))
        if (state.lists.isEmpty()) Footnote(stringResource(R.string.groups_empty_card))
        listRows(state.lists)
        if (state.canManage) {
            Column(Modifier.padding(top = 12.dp)) {
                val rows = if (onNewProject == null) 2 else 3
                FormActionRow(
                    FormRowPosition.of(0, rows),
                    stringResource(R.string.groups_page_new_list),
                    onNewList,
                    Modifier.testTag("group-new-list"),
                    symbol = "plus",
                )
                onNewProject?.let {
                    FormActionRow(
                        FormRowPosition.of(1, rows),
                        stringResource(R.string.groups_home_new_project),
                        it,
                        Modifier.testTag("group-new-project"),
                        symbol = "checklist",
                    )
                }
                FormActionRow(
                    FormRowPosition.of(rows - 1, rows),
                    stringResource(R.string.groups_page_add_lists),
                    onAddLists,
                    Modifier.testTag("group-add-lists"),
                    symbol = "folder.badge.plus",
                )
            }
        }
        if (state.own.isNotEmpty()) {
            SectionLabel(stringResource(R.string.groups_page_only_you), Modifier.testTag("group-own-lists"))
            listRows(state.own)
            Footnote(stringResource(R.string.groups_page_only_you_footer))
        }

        Column(Modifier.padding(top = 24.dp)) {
            val rows = 1 + (if (state.isShared) 2 else 0) + (if (state.canManage) 1 else 0)
            var index = 0
            ValueRow(
                FormRowPosition.of(index++, rows),
                stringResource(R.string.groups_page_rules),
                "slider.horizontal.3",
                state.rulesPresetName,
                onRules,
                Modifier.testTag("group-rules"),
            )
            if (state.isShared) {
                ValueRow(
                    FormRowPosition.of(index++, rows),
                    stringResource(R.string.groups_page_people),
                    "person.2",
                    state.memberNames.size.toString(),
                    onPeople,
                    Modifier.testTag("group-people"),
                )
            }
            if (state.canManage) {
                FormActionRow(
                    FormRowPosition.of(index++, rows),
                    stringResource(R.string.groups_page_share),
                    onShare,
                    Modifier.testTag("group-share"),
                    symbol = "square.and.arrow.up",
                )
            }
            if (state.isShared) {
                FormActionRow(
                    FormRowPosition.of(index, rows),
                    stringResource(R.string.groups_page_activity),
                    onActivity,
                    Modifier.testTag("group-activity"),
                    symbol = "list.bullet.rectangle",
                )
            }
        }
        if (state.otherItems.isNotEmpty()) {
            SectionLabel(stringResource(R.string.groups_page_other_items))
            Column {
                state.otherItems.forEachIndexed { index, name ->
                    FormRow(FormRowPosition.of(index, state.otherItems.size)) {
                        BasicText(name, Modifier.weight(1f), style = formBody(colors.text), maxLines = 1)
                    }
                }
            }
            Footnote(stringResource(R.string.groups_page_other_items_footer))
        }
        Footnote(
            groupCountText(state.lists.size + state.own.size),
            Modifier.padding(top = 8.dp),
        )
    }
}

/** A row that opens a page, with its [value]; at large text the value goes under the title, so neither splits a word. */
@Composable
private fun ValueRow(
    position: FormRowPosition,
    title: String,
    symbol: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, modifier.clickable(role = Role.Button, onClick = onClick), separatorStart = 16.dp + 40.dp) {
        LabelValueRow(Modifier.weight(1f), label = { FormRowTitle(title, symbol) }) {
            BasicText(value, style = formBody(colors.text))
        }
        Box(Modifier.padding(start = 10.dp)) { Symbol("chevron.right", 17f, formTertiaryLabel()) }
    }
}

/** A list's count line under the cards: exposed so Home and the group page say it the same way. */
@Composable
public fun groupCountText(count: Int): String = pluralStringResource(R.plurals.groups_list_count, count, count)

@Composable
internal fun MemberInitials(
    names: List<String>,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
        names.take(3).forEach { Initials(it, Modifier.size(22.dp), 22.dp) }
    }
}
