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
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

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
        Column(Modifier.padding(top = 16.dp)) {
            FormActionRow(
                FormRowPosition.FIRST,
                stringResource(R.string.groups_share_group, groupName),
                onShareGroup,
                Modifier.testTag("share-group"),
                symbol = "person.3",
                chevron = true,
            )
            FormActionRow(
                FormRowPosition.LAST,
                stringResource(R.string.groups_share_list_only),
                onShareListOnly,
                Modifier.testTag("share-list-only"),
                symbol = "person.2",
                chevron = true,
            )
        }
        BasicText(
            stringResource(R.string.groups_share_group_detail),
            Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
        )
        BasicText(
            stringResource(R.string.groups_share_list_only_detail, listName),
            Modifier.padding(horizontal = 32.dp),
            style = formTextStyle(AppTextStyle.FOOTNOTE, ClearlistTheme.colors.text.copy(alpha = 0.6f)),
        )
    }
}
