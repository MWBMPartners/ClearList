package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.GroupSection
import java.util.UUID
import com.mwbm.clearlist.feature.groups.R as GroupsR

/** Tint and Compact draw rows without a surface of their own, so a group's lists sit in a step to read as its own; the others share one card. */
@Composable
private fun isFlatStyle(): Boolean = ClearlistTheme.style == ClearlistStyle.TINT || ClearlistTheme.style == ClearlistStyle.COMPACT

/** How far a group's lists sit in from its header. */
private val GROUP_INDENT = 14.dp

/** The group card's tag, by name, for tests. */
internal fun groupTag(name: String): String = "group-$name"

/**
 * Each group as one card on Home (docs/groups/DESIGN.md §5.3 1): a header row with the emoji, the name, how many lists it holds and
 * a chevron that expands and collapses it (kept per device), then, expanded, its lists as the ordinary list rows. Native, Ledger,
 * Tint, Soft and Compact draw the header's chrome as they draw a list row's, so a group reads as the style's own card.
 */
internal fun LazyListScope.groupSections(
    state: HomeState,
    actions: HomeActions,
    appeared: SnapshotStateMap<UUID, Boolean>,
    requests: HomeRequests,
    highlighted: UUID?,
    positionOffset: Int,
) {
    state.content.groups.forEachIndexed { position, section ->
        item(key = "group-${section.group.key}", contentType = "group") {
            val open = section.group.id !in state.collapsedGroups
            Column {
                GroupHeader(section, open, 0, if (open) section.lists.size + 1 else 1, state, actions, requests)
                if (open) {
                    // The group's lists sit a step in from its header, so the card reads as one.
                    Column(Modifier.padding(start = if (isFlatStyle()) GROUP_INDENT else 0.dp)) {
                        section.lists.forEachIndexed { index, list ->
                            ListRow(
                                list,
                                index + 1,
                                section.lists.size + 1,
                                positionOffset + position + index + 1,
                                state,
                                actions,
                                appeared,
                                requests,
                                list.id == highlighted,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A group's header row: emoji, name, "n lists" and the chevron; a long press opens its menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupHeader(
    section: GroupSection,
    open: Boolean,
    index: Int,
    count: Int,
    state: HomeState,
    actions: HomeActions,
    requests: HomeRequests,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val style = tokens.style
    val group = section.group
    val chrome = rowChrome(index, count, markerWidth = 30.dp)
    val source = remember(group.id) { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    val expandedWord = stringResource(if (open) GroupsR.string.groups_card_collapse else GroupsR.string.groups_card_expand)
    val members = state.otherMembers[group.id]
    Box(chrome.outer) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(chrome.shape)
                .background(chrome.fill, chrome.shape)
                .separator(chrome)
                .heightIn(min = LIST_ROW_MIN_HEIGHT)
                .testTag(groupTag(group.name))
                .semantics { stateDescription = expandedWord }
                .combinedClickable(
                    interactionSource = source,
                    indication = null,
                    role = Role.Button,
                    onLongClick = { menuOpen = true },
                    onClick = { actions.onToggleGroup(group.id) },
                ).then(if (style == ClearlistStyle.NATIVE) Modifier.padding(horizontal = 16.dp) else Modifier.padding(horizontal = 12.dp))
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(
                        30.dp,
                    ).clip(CircleShape)
                    .background(tokens.listBaseColor(group.accentColorHex).copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { BasicText(group.emoji.ifEmpty { "📁" }, style = appText(16f, colors.text)) }
            Column(Modifier.weight(1f)) {
                BasicText(
                    group.name,
                    style = appText(17f, colors.text, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    pluralStringResource(GroupsR.plurals.groups_list_count, section.lists.size, section.lists.size) +
                        (members?.let { " · $it" } ?: ""),
                    style = appText(13f, colors.textSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.rotate(if (open) 90f else 0f)) { Symbol("chevron.right", 15f, colors.textSecondary) }
        }
        GroupMenu(menuOpen, { menuOpen = false }, section, actions, requests)
    }
}

/** A group's long-press menu (§5.3 1): Open Group, Rename, Share Group, Archive, Delete. */
@Composable
internal fun GroupMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    section: GroupSection,
    actions: HomeActions,
    requests: HomeRequests,
) {
    val red = ClearlistTheme.tokens.system.red
    val group = section.group
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag(ROW_MENU_TAG)) {
        fun run(action: () -> Unit) {
            onDismiss()
            action()
        }
        MenuItem(stringResource(GroupsR.string.groups_menu_open), "folder") { run { actions.onOpenGroup(group) } }
        if (!group.isSharedViewer) MenuItem(stringResource(GroupsR.string.groups_menu_rename), "pencil") { run { requests.rename(group) } }
        MenuItem(stringResource(GroupsR.string.groups_menu_share), "square.and.arrow.up") { run { actions.onShareGroup(group) } }
        if (!group.isPermanent) {
            HorizontalDivider()
            MenuItem(stringResource(GroupsR.string.groups_menu_archive), "archivebox") { run { requests.archive(group) } }
        }
        HorizontalDivider()
        MenuItem(stringResource(GroupsR.string.groups_menu_delete), "trash", red) { run { requests.deleteGroup(group, section.lists) } }
    }
}

@Composable
private fun MenuItem(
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
