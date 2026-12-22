package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.TabHeader
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.GroupActionRules
import java.util.UUID

/**
 * V2's Groups tab (iOS `GroupsHomeView`): each group with its people, lists and what is left, and New Group. A group
 * opens its existing page ([onOpenGroup]). [tabBar] is the style's own bar, drawn below the content.
 */
@Composable
public fun GroupsHomeScreen(
    viewModel: GroupsHomeViewModel,
    onOpenGroup: (UUID) -> Unit,
    tabBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onOpenProject: (UUID) -> Unit = {},
    onNewProject: (() -> Unit)? = null,
    /** "People" on a group: its sharing sheet, which the shell owns. */
    onShare: (UUID) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val prompt by viewModel.prompt.collectAsStateWithLifecycle()
    // The New Group sheet, then Add Lists for the group it made (as its id), as §5.3 2 has it.
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var emoji by rememberSaveable { mutableStateOf(NEW_GROUP_EMOJI) }
    var accent by rememberSaveable { mutableStateOf(NEW_GROUP_ACCENT) }
    var filling by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }

    GroupsHomeFrame(
        state = state,
        onOpenGroup = onOpenGroup,
        onNewGroup = {
            name = ""
            emoji = NEW_GROUP_EMOJI
            accent = NEW_GROUP_ACCENT
            creating = true
        },
        tabBar = tabBar,
        modifier = modifier,
        onOpenProject = onOpenProject,
        onNewProject = onNewProject,
        invitations = invitationsSlot(hiltViewModel<InvitationsViewModel>(), onShare),
        onAction = { id, action ->
            if (action == GroupActionRules.Action.PEOPLE) onShare(id) else viewModel.start(id, action)
        },
    )
    GroupActionPrompts(prompt, viewModel)
    if (creating) {
        ClearlistBottomSheet(onDismissRequest = { creating = false }) {
            NewGroupSheet(
                NewGroupState(name, emoji, accent),
                onNameChange = { name = it },
                onEmoji = { emoji = it },
                onAccent = { accent = it },
                onCreate = {
                    viewModel.create(NewGroupState(name, emoji, accent)) { id ->
                        creating = false
                        chosen = emptyList()
                        if (state.eligible.isEmpty()) onOpenGroup(id) else filling = id.toString()
                    }
                },
                onCancel = { creating = false },
            )
        }
    }
    filling?.let { group ->
        val id = UUID.fromString(group)
        val done = {
            filling = null
            onOpenGroup(id)
        }
        ClearlistBottomSheet(onDismissRequest = done) {
            AddListsPicker(
                state.eligible,
                selected = chosen.map(UUID::fromString).toSet(),
                onToggle = { list ->
                    val key = list.toString()
                    chosen = if (key in chosen) chosen - key else chosen + key
                },
                onAdd = {
                    viewModel.addLists(id, chosen.map(UUID::fromString).toSet())
                    done()
                },
                onSkip = done,
            )
        }
    }
}

private const val LARGE_TEXT = 1.5f
private const val NEW_GROUP_EMOJI = "📁"
private const val NEW_GROUP_ACCENT = "#007AFF"

/** The tab for [state]. */
@Composable
internal fun GroupsHomeFrame(
    state: GroupsHomeState,
    onOpenGroup: (UUID) -> Unit,
    onNewGroup: () -> Unit,
    tabBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onOpenProject: (UUID) -> Unit = {},
    onNewProject: (() -> Unit)? = null,
    onAction: (UUID, GroupActionRules.Action) -> Unit = { _, _ -> },
    /** The tab's Invitations, scrolling above the groups; null with none. */
    invitations: (@Composable () -> Unit)? = null,
) {
    val tokens = ClearlistTheme.tokens
    val newGroup = stringResource(R.string.groups_home_new)
    Column(modifier.fillMaxSize().background(tokens.colors.canvas).testTag("groups-home")) {
        TabHeader(stringResource(R.string.groups_home_title)) {
            StyleIconButton("plus", newGroup, onNewGroup, Modifier.testTag("groups-new"))
            onNewProject?.let {
                StyleIconButton("checklist", stringResource(R.string.groups_home_new_project), it, Modifier.testTag("groups-new-project"))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val empty = state.groups.isEmpty() && state.projects.isEmpty()
            if (empty && invitations == null) {
                if (state.loaded) NoGroups(onNewGroup, onNewProject)
            } else {
                val list = rememberLazyListState()
                // The invitations arrive after the groups, and a list keeps the row it showed first: from the top, show them.
                LaunchedEffect(invitations != null) {
                    if (invitations != null && list.firstVisibleItemIndex <= 1 && list.firstVisibleItemScrollOffset == 0) {
                        list.scrollToItem(0)
                    }
                }
                LazyColumn(
                    Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("groups-home-list"),
                    state = list,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    invitations?.let { item(key = "invitations") { it() } }
                    items(state.groups, key = { it.id }) { row -> GroupCardRow(row, onOpenGroup) { onAction(row.id, it) } }
                    if (state.projects.isNotEmpty()) {
                        item(key = "projects") { StyleSectionTitle(stringResource(R.string.groups_home_projects)) }
                        items(state.projects, key = { it.id }) { ProjectCardRow(it, onOpenProject) }
                    }
                    if (empty && state.loaded) {
                        item(key = "empty") { NoGroups(onNewGroup, onNewProject, Modifier.fillMaxWidth().padding(vertical = 24.dp)) }
                    }
                }
            }
        }
        if (!tokens.metrics.usesSystemTabBar) tabBar()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupCardRow(
    row: GroupsHomeRow,
    onOpen: (UUID) -> Unit,
    onAction: (GroupActionRules.Action) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    // At large text the names take the lines they need.
    val large = LocalDensity.current.fontScale >= LARGE_TEXT
    var menu by remember { mutableStateOf(false) }
    val open =
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                role = Role.Button,
                onLongClick = { menu = true }.takeIf { row.actions.isNotEmpty() },
            ) { onOpen(row.id) }
            .semantics(mergeDescendants = true) {}
            .testTag("groups-row-${row.name}")
            .heightIn(min = 48.dp)
            .padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = if (row.actions.isEmpty()) 14.dp else 0.dp)
    val emoji: @Composable () -> Unit = {
        BasicText(row.emoji, Modifier.clearAndSetSemantics {}, style = appText(26f, colors.text))
    }
    val words: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(tokens.listBaseColor(row.accentColorHex), CircleShape))
            BasicText(
                row.name,
                style = appText(17f, colors.text, FontWeight.SemiBold),
                maxLines = if (large) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicText(
            stringResource(R.string.groups_home_summary, groupCountText(row.listCount), row.left),
            style = appText(13f, colors.textSecondary),
        )
        if (row.listNames.isNotEmpty()) {
            BasicText(
                row.listNames.joinToString(", "),
                style = appText(13f, colors.textTertiary),
                maxLines = if (large) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val people: @Composable () -> Unit = {
        row.people?.let { count ->
            val spoken = pluralStringResource(R.plurals.groups_home_people, count, count)
            Row(
                Modifier.clearAndSetSemantics { contentDescription = spoken },
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("person.2", 13f, colors.textSecondary)
                BasicText(count.toString(), style = appText(13f, colors.textSecondary))
            }
        }
    }
    val more: @Composable () -> Unit = {
        if (row.actions.isNotEmpty()) {
            val spoken = stringResource(R.string.groups_action_more, row.name)
            Box {
                Box(
                    Modifier
                        .clickable(role = Role.Button) { menu = true }
                        .semantics(mergeDescendants = true) { contentDescription = spoken }
                        .testTag("groups-menu-${row.name}")
                        .size(48.dp),
                    contentAlignment = Alignment.Center,
                ) { Symbol("ellipsis", 15f, colors.textTertiary) }
                GroupActionMenu(menu, { menu = false }, row, onAction)
            }
        }
    }
    if (large) {
        // The names take the whole width, under the group's emoji, people and "more".
        Box(Modifier.fillMaxWidth().styledCard(), contentAlignment = Alignment.TopEnd) {
            Column(open, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    emoji()
                    people()
                }
                words()
            }
            more()
        }
    } else {
        Row(Modifier.fillMaxWidth().styledCard(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).then(open),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                emoji()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) { words() }
                people()
            }
            more()
        }
    }
}

@Composable
private fun ProjectCardRow(
    project: GroupsHomeProject,
    onOpen: (UUID) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val large = LocalDensity.current.fontScale >= LARGE_TEXT
    val card =
        Modifier
            .fillMaxWidth()
            .styledCard()
            .clickable(role = Role.Button) { onOpen(project.id) }
            .semantics(mergeDescendants = true) {}
            .testTag("groups-project-${project.name}")
            .heightIn(min = 48.dp)
            .padding(14.dp)
    val emoji: @Composable () -> Unit = {
        BasicText(project.emoji, Modifier.clearAndSetSemantics {}, style = appText(26f, colors.text))
    }
    val words: @Composable () -> Unit = {
        BasicText(
            project.name,
            style = appText(17f, colors.text, FontWeight.SemiBold),
            maxLines = if (large) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        BasicText(
            stringResource(R.string.groups_home_project_summary, project.type, project.done, project.total),
            style = appText(13f, colors.textSecondary),
        )
    }
    val chevron: @Composable () -> Unit = { Symbol("chevron.right", 12f, colors.textTertiary) }
    if (large) {
        // As a group's card: the words take the whole width.
        Column(card, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                emoji()
                Spacer(Modifier.weight(1f))
                chevron()
            }
            words()
        }
    } else {
        Row(card, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            emoji()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) { words() }
            chevron()
        }
    }
}

@Composable
private fun NoGroups(
    onNewGroup: () -> Unit,
    onNewProject: (() -> Unit)?,
    modifier: Modifier = Modifier.fillMaxSize(),
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(
        modifier.padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("person.2", 36f, colors.textTertiary)
        BasicText(
            stringResource(R.string.groups_home_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        BasicText(
            stringResource(R.string.groups_home_empty_text),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(2.dp))
        Box(
            Modifier
                .clip(CircleShape)
                .background(colors.cta)
                .clickable(role = Role.Button, onClick = onNewGroup)
                .heightIn(min = 48.dp)
                .padding(horizontal = 28.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(stringResource(R.string.groups_home_new), style = appText(16f, colors.onCta, FontWeight.SemiBold))
        }
        onNewProject?.let {
            Box(
                Modifier.clickable(role = Role.Button, onClick = it).heightIn(min = 48.dp).testTag("groups-empty-new-project"),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(stringResource(R.string.groups_home_new_project), style = appText(15f, colors.accent, FontWeight.Medium))
            }
        }
    }
}
