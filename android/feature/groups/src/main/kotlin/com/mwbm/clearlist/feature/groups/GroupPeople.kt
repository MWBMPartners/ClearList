package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.formBody

/** A person in the group's people list (§5.3 6). */
public data class GroupPerson(
    val userId: String,
    val name: String,
    /** `owner`, `editor` or `viewer`. */
    val role: String,
    val isAdmin: Boolean,
)

/**
 * The group's people (§5.3 6): the group root's members with their roles, an admin row where the person is one, and, for a list
 * inside a group, "Through {group}" with the group's people, read-only. A list-only member's sheet has no such section and no
 * heading: [groupName] is null for them (D8).
 */
@Composable
public fun GroupPeopleSection(
    people: List<GroupPerson>,
    groupName: String?,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(modifier.testTag("group-people-section")) {
        SectionLabel(
            if (groupName !=
                null
            ) {
                stringResource(R.string.groups_people_through, groupName)
            } else {
                stringResource(R.string.groups_people_through_plain)
            },
        )
        Column {
            people.forEachIndexed { index, person ->
                FormRow(FormRowPosition.of(index, people.size), Modifier.testTag("person-${person.userId}")) {
                    Initials(person.name, Modifier.padding(end = 12.dp))
                    BasicText(person.name, Modifier.weight(1f), style = formBody(colors.text), maxLines = 1)
                    Tag(roleLabel(person))
                }
            }
        }
    }
}

@Composable
private fun roleLabel(person: GroupPerson): String =
    when {
        person.role == "owner" -> stringResource(R.string.groups_people_role_owner)
        person.isAdmin -> stringResource(R.string.groups_people_role_admin)
        person.role == "viewer" -> stringResource(R.string.groups_people_role_viewer)
        else -> stringResource(R.string.groups_people_role_editor)
    }
