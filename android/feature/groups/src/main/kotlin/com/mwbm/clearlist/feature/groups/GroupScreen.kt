package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.featureslogic.GroupActionRules
import com.mwbm.clearlist.core.model.RulesPreset
import java.util.UUID

/** Which of the group's own screens is showing over the group page. */
private enum class GroupStep { PAGE, ADD_LISTS, RULES, PEOPLE }

/**
 * The group's screens (docs/groups/DESIGN.md §5.3 3, 5, 6, 7): the page, Add Lists, List Rules and the people, one over the other.
 * Opening a list, "New list in this group" and sharing are the host's ([onOpenList], [onNewList], [onShare]); a group that has gone
 * closes the screen ([onClose]).
 */
@Composable
public fun GroupScreen(
    groupId: UUID,
    onClose: () -> Unit,
    onNewList: () -> Unit,
    onShare: (UUID) -> Unit,
    modifier: Modifier = Modifier,
    /** The Folders tab's view model: the folder's menu and its prompts are the row's. */
    folders: GroupsHomeViewModel = hiltViewModel(),
    listRows: @Composable (List<UUID>) -> Unit = {},
    onNewProject: (() -> Unit)? = null,
    /** The feed over the group page (feature/sharing's, which this module can't depend on): its entries and close. */
    activitySheet: @Composable (List<ActivityEntry>, () -> Unit) -> Unit = { _, _ -> },
) {
    val viewModel = hiltViewModel<GroupViewModel, GroupViewModel.Factory>(key = "group/$groupId") { it.create(groupId) }
    val state by viewModel.state.collectAsState()
    var step by remember { mutableStateOf(GroupStep.PAGE) }
    var showingActivity by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<UUID>()) }
    val tab by folders.state.collectAsState()
    val prompt by folders.prompt.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }
    val shown = state
    // A folder just archived, left or deleted has no state to draw.
    if (shown == null) return
    val row = tab.groups.firstOrNull { it.id == groupId }
    when (step) {
        GroupStep.PAGE ->
            GroupPage(
                shown.page,
                onDone = onClose,
                onNewList = onNewList,
                onAddLists = { step = GroupStep.ADD_LISTS },
                onPeople = { step = GroupStep.PEOPLE },
                onRules = { step = GroupStep.RULES },
                onShare = { onShare(groupId) },
                modifier = modifier,
                onNewProject = onNewProject,
                onActivity = { showingActivity = true },
                menu =
                    row?.takeIf { it.actions.isNotEmpty() }?.let {
                        {
                            Box {
                                val more = stringResource(R.string.groups_action_more, it.name)
                                BarButton(
                                    "…",
                                    { menuOpen = true },
                                    Modifier.testTag("group-more").semantics { contentDescription = more },
                                )
                                GroupActionMenu(menuOpen, { menuOpen = false }, it) { action ->
                                    if (action == GroupActionRules.Action.PEOPLE) onShare(groupId) else folders.start(groupId, action)
                                }
                            }
                        }
                    },
                listRows = listRows,
            )
        GroupStep.ADD_LISTS ->
            AddListsPicker(
                shown.eligible,
                picked,
                onToggle = { id -> picked = if (id in picked) picked - id else picked + id },
                onAdd = {
                    viewModel.addLists(picked)
                    picked = emptySet()
                    step = GroupStep.PAGE
                },
                onSkip = {
                    picked = emptySet()
                    step = GroupStep.PAGE
                },
                modifier = modifier,
            )
        GroupStep.RULES ->
            ListRulesPage(
                shown.rules,
                onDone = { step = GroupStep.PAGE },
                onPreset = { preset: RulesPreset -> viewModel.setPreset(preset) },
                onToggle = { toggle, on -> viewModel.setRules(toggle.set(shown.rules.rules, on)) },
                onCustomise = {},
                onReset = {},
                modifier = modifier,
            )
        GroupStep.PEOPLE ->
            GroupsPage(
                title = stringResource(R.string.groups_page_people),
                modifier = modifier,
                trailing = { BarButton(stringResource(R.string.groups_done), { step = GroupStep.PAGE }, bold = true) },
            ) { GroupPeopleSection(shown.people, shown.group.name) }
    }
    GroupActionPrompts(prompt, folders, onGoing = onClose)
    if (showingActivity) {
        val entries by viewModel.activity.collectAsState()
        activitySheet(entries) { showingActivity = false }
    }
}
