package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.PersonAvatar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.PeopleFilterChip
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType

// Who's getting what (iOS ViewsListDetailView.swift:374-400, 820-842, 883-888, 1018-1035, 1436-1465, 2012-2108)

/**
 * Who's getting [item] (iOS `assignMenu`): "I'll Get It" ("I'll Do It" on a to-do list) unless it's already the
 * user's; "Give To" with everyone else, a tick on whoever has it, and "Someone Else…"; "Nobody" once it's someone's.
 */
@Composable
internal fun assignEntries(
    item: ListItem,
    content: RowsContent,
    onAssign: (AssignablePerson?) -> Unit,
    onSomeoneElse: () -> Unit,
): List<MenuEntry> {
    val current = item.assigneeKey
    val me = content.people.firstOrNull { it.isMe }
    val claim = stringResource(if (content.listType == ListType.TODO) R.string.assign_me_do else R.string.assign_me_get)
    val giveTo = stringResource(R.string.assign_give_to)
    val someoneElse = stringResource(R.string.assign_someone_else)
    val nobody = stringResource(R.string.assign_nobody)
    return buildList {
        if (me != null && current != me.id) add(MenuEntry(claim, "hand.raised.fill") { onAssign(me) })
        add(MenuEntry(giveTo, null, divided = isNotEmpty(), header = true))
        content.people.filter { !it.isMe }.forEach { person ->
            add(MenuEntry(person.name, if (current == person.id) "checkmark" else null) { onAssign(person) })
        }
        add(MenuEntry(someoneElse, "person.badge.plus", onClick = onSomeoneElse))
        if (current != null) add(MenuEntry(nobody, "person.slash", destructive = true, divided = true) { onAssign(null) })
    }
}

/**
 * The row's person button (iOS `AssignButtonLabel` in a `Menu`, ViewsListDetailView.swift `itemRow`, 2012-2031): whose
 * it is, their 26 avatar, or an empty slot to claim, a dashed circle with `person.badge.plus`; 34 × 44, beside the
 * amount. TalkBack reads "Milk: Sam" or "Who's getting Milk", and the menu it opens. [assignee] is whose it is, if anyone's.
 */
@Composable
internal fun AssignButton(
    item: ListItem,
    assignee: AssignablePerson?,
    content: RowsContent,
    onAssign: (AssignablePerson?) -> Unit,
    onSomeoneElse: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val gray3 = ClearlistTheme.tokens.system.gray3
    var open by remember { mutableStateOf(false) }
    val label =
        assignee?.let { stringResource(R.string.assign_label_person, item.name, it.displayName) }
            ?: stringResource(R.string.assign_label_nobody, item.name)
    val hint = stringResource(R.string.assign_hint)
    Box {
        Box(
            Modifier
                .size(MinTouch)
                .testTag("assign-${item.name}")
                .clickable(interactionSource = null, indication = ripple(bounded = false), role = Role.Button, onClickLabel = hint) {
                    open = true
                }.semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            if (assignee != null) {
                PersonAvatar(assignee, 26.dp)
            } else {
                Box(
                    Modifier.size(26.dp).drawBehind {
                        val width = 1.2.dp.toPx()
                        drawCircle(
                            gray3,
                            radius = (size.minDimension - width) / 2,
                            center = Offset(size.width / 2, size.height / 2),
                            style = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.5.dp.toPx()))),
                        )
                    },
                    contentAlignment = Alignment.Center,
                ) { Symbol("person.badge.plus", 13f, colors.textSecondary, scales = false) }
            }
        }
        ContextMenu(open, onDismiss = { open = false }, entries = assignEntries(item, content, onAssign, onSomeoneElse))
    }
}

/**
 * "Someone Else" (ViewsListDetailView.swift:383-400): a name for someone without Clearlist, added to the household
 * (or the person of that name reused) and given the item. Share Out's "Add Someone" (ViewsShareOutSheet.swift:101-110)
 * is the same alert under its own [title].
 */
@Composable
internal fun SomeoneElseAlert(
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.someone_else_title),
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.someone_else_message))
                OutlinedTextField(
                    name,
                    { name = it },
                    placeholder = { Text(stringResource(R.string.someone_else_field)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton({
                onAdd(name)
                onDismiss()
            }) { Text(stringResource(R.string.someone_else_add)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** "Clear Who's Getting What?" (ViewsListDetailView.swift:374-382): every item back to nobody, the items kept. */
@Composable
internal fun ClearAssignmentsAlert(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.clear_assignments_title)) },
        text = { Text(stringResource(R.string.clear_assignments_message)) },
        confirmButton = {
            TextButton({
                onConfirm()
                onDismiss()
            }) { Text(stringResource(R.string.clear_assignments_confirm), color = ClearlistTheme.tokens.system.red) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The people filter bar (iOS `PeopleFilterBar`, ViewsListDetailView.swift:2577-2654), once anything is someone's:
 * capsules at least 36 high, 8 apart, scrolling sideways, for Everyone, each person with items and Up for Grabs. The
 * chosen one is filled with the list's colour; choosing it again goes back to Everyone, with a light haptic.
 */
@Composable
internal fun PeopleFilterBar(
    content: ListDetailContent,
    onSelect: (PersonFilter) -> Unit,
) {
    val haptics = rememberClearlistHaptics()
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("people-filter")
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content.peopleFilterChips.forEach { chip ->
            val selected = content.filter == chip.filter
            FilterChip(chip, content, selected) {
                haptics(ClearlistHaptic.LIGHT)
                onSelect(if (selected) PersonFilter.Everyone else chip.filter)
            }
        }
    }
}

@Composable
private fun FilterChip(
    chip: PeopleFilterChip,
    content: ListDetailContent,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val accent = listAccent(content.list)
    // White or black on the list's colour, whichever reads (`ListColors.onBase`).
    val onAccent = tokens.listColors(content.list.accentColorHex).onBase
    val foreground = if (selected) onAccent else colors.text
    val detailColor = if (selected) onAccent.copy(alpha = 0.85f) else colors.textSecondary
    val (label, detail) =
        when (chip) {
            is PeopleFilterChip.Everyone -> stringResource(R.string.filter_everyone) to "${chip.open}"
            is PeopleFilterChip.UpForGrabs -> stringResource(R.string.filter_up_for_grabs) to "${chip.open}"
            is PeopleFilterChip.Person -> {
                val progress = stringResource(R.string.filter_progress, chip.progress.done, chip.progress.total)
                (if (chip.isLeader) "👑 ${chip.person.displayName}" else chip.person.displayName) to
                    (if (chip.isChores) "⭐️$progress" else progress)
            }
        }
    // TalkBack reads the crown and the star as words, as iOS swaps them for VoiceOver (ViewsListDetailView.swift:2639).
    val leader = (chip as? PeopleFilterChip.Person)?.takeIf { it.isLeader }
    val chores = (chip as? PeopleFilterChip.Person)?.takeIf { it.isChores }
    val spokenLabel = if (leader != null) stringResource(R.string.filter_chip_leader, leader.person.displayName) else label
    val spokenDetail = if (chores != null) stringResource(R.string.filter_chip_stars, detail.removePrefix("⭐️")) else detail
    val spoken = stringResource(R.string.filter_chip_label, spokenLabel, spokenDetail)
    // The capsule is drawn 36 tall, inside a 48 dp target (FL2-L10).
    Box(
        Modifier
            .heightIn(min = MinTouch)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 36.dp)
                .background(if (selected) accent else colors.field, CircleShape)
                .padding(start = 8.dp, end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (chip) {
                is PeopleFilterChip.Everyone -> Symbol("person.3.fill", 17f, foreground)
                is PeopleFilterChip.UpForGrabs -> Symbol("hand.raised", 17f, foreground)
                is PeopleFilterChip.Person -> PersonAvatar(chip.person, 20.dp)
            }
            BasicText(label, style = appText(14f, foreground, FontWeight.SemiBold), maxLines = 1)
            BasicText(detail, style = appText(12f, detailColor, FontWeight.Medium), maxLines = 1)
        }
    }
}
