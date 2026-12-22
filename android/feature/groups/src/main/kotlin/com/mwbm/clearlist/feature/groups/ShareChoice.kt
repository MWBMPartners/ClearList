package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText

/**
 * The share choice (§5.3 5) for the owner of a list in a group: "Share {group}" (an invite on the group's root, covering every
 * list now and later) and "Share this list only". It is the first step of the share sheet; a list-only member's sheet never shows
 * it, so never names the group (D8).
 */
@Composable
public fun ShareChoice(
    groupName: String,
    listName: String,
    onShareGroup: () -> Unit,
    onShareListOnly: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GroupsPage(
        title = stringResource(R.string.groups_share_choice_title),
        modifier = modifier.testTag("share-choice"),
        leading = { BarButton(stringResource(R.string.groups_cancel), onCancel) },
    ) {
        SectionLabel(stringResource(R.string.groups_share_choice_title))
        Column {
            ChoiceRow(
                FormRowPosition.FIRST,
                stringResource(R.string.groups_share_group, groupName),
                stringResource(R.string.groups_share_group_detail),
                "person.3",
                onShareGroup,
                Modifier.testTag("share-choice-group"),
            )
            ChoiceRow(
                FormRowPosition.LAST,
                stringResource(R.string.groups_share_list_only),
                stringResource(R.string.groups_share_list_only_detail, listName),
                "person.fill",
                onShareListOnly,
                Modifier.testTag("share-choice-list"),
            )
        }
    }
}

/** A choice with its own explanation under it (iOS `ShareChoiceContent.choice`); TalkBack reads the two as one button. */
@Composable
private fun ChoiceRow(
    position: FormRowPosition,
    title: String,
    detail: String,
    symbol: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, modifier.clickable(role = Role.Button, onClick = onClick), separatorStart = 16.dp + 28.dp + 12.dp) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { Symbol(symbol, 18f, colors.accent) }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 6.dp).heightIn(min = 40.dp), verticalArrangement = Arrangement.Center) {
            BasicText(title, style = appText(16f, colors.text, FontWeight.SemiBold))
            BasicText(detail, style = appText(12f, colors.textSecondary))
        }
        Symbol("chevron.right", 12f, colors.textTertiary)
    }
}
