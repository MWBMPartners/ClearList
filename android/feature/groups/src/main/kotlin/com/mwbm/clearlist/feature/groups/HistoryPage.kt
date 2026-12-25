package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.NamedItemPicture
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import java.util.UUID

/**
 * One entry of "Done and removed" (docs/groups/DESIGN.md §5.3 9): the item and what happened to it, as the server's history
 * reply says it, with who and when already worded for the screen ([addedBy], [tickedBy] and [removedBy] are names;
 * [tickedOn] and [removedOn] are short dates).
 */
public data class HistoryRowState(
    val id: UUID,
    val name: String,
    val emoji: String,
    /** `removed`, `cleared` or `not_added`. */
    val kind: String,
    val addedBy: String?,
    val tickedBy: String?,
    val tickedOn: String?,
    val removedBy: String?,
    val removedOn: String?,
    val canRestore: Boolean,
)

/** What the history shows: its rows, whether this person may empty it (admins), and a failure to say. */
public data class HistoryState(
    val rows: List<HistoryRowState>,
    val canEmpty: Boolean,
    val error: String? = null,
)

/**
 * The history (§5.3 9): each row names the item and, beneath, "Added by A · Ticked by B, 2 Dec · Cleared by B, 3 Dec", with a
 * Restore button; admins also get "Empty history" behind a confirmation. The footer says how long entries are shown, and
 * promises nothing more (scope 35).
 */
@Composable
public fun HistoryPage(
    state: HistoryState,
    onDone: () -> Unit,
    onRestore: (UUID) -> Unit,
    onEmpty: () -> Unit,
    modifier: Modifier = Modifier,
    confirmingEmpty: Boolean = false,
) {
    var confirming by remember(confirmingEmpty) { mutableStateOf(confirmingEmpty) }
    GroupsPage(
        title = stringResource(R.string.history_title),
        modifier = modifier.testTag("item-history"),
        trailing = { BarButton(stringResource(R.string.groups_done), onDone, bold = true) },
    ) {
        if (state.rows.isEmpty()) {
            Footnote(stringResource(R.string.history_none), Modifier.padding(top = 12.dp))
        } else {
            Column(Modifier.padding(top = 12.dp)) {
                state.rows.forEachIndexed { index, row -> HistoryRow(row, FormRowPosition.of(index, state.rows.size), onRestore) }
            }
        }
        Footnote(stringResource(R.string.history_footer))
        state.error?.let { Footnote(it) }
        if (state.canEmpty && state.rows.isNotEmpty()) {
            Column(Modifier.padding(top = 12.dp)) {
                FormActionRow(
                    position = FormRowPosition.ONLY,
                    title = stringResource(R.string.history_empty_action),
                    onClick = { confirming = true },
                    modifier = Modifier.testTag("history-empty"),
                )
            }
        }
    }
    if (confirming) {
        Prompt(
            title = stringResource(R.string.history_empty_title),
            onDismiss = { confirming = false },
            buttons = {
                PromptButton(stringResource(R.string.groups_cancel), { confirming = false }, bold = true)
                PromptButton(
                    stringResource(R.string.history_empty_action),
                    {
                        confirming = false
                        onEmpty()
                    },
                    color = ClearlistTheme.tokens.system.red,
                )
            },
        ) { PromptMessage(stringResource(R.string.history_empty_message)) }
    }
}

@Composable
private fun HistoryRow(
    row: HistoryRowState,
    position: FormRowPosition,
    onRestore: (UUID) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val someone = stringResource(R.string.history_someone)
    val parts =
        buildList {
            if (row.kind == "not_added") {
                add(stringResource(R.string.history_not_added))
            } else {
                row.addedBy?.let { add(stringResource(R.string.history_added_by, it)) }
                row.tickedBy?.let {
                    add(
                        row.tickedOn?.let { on -> stringResource(R.string.history_ticked_by_on, it, on) }
                            ?: stringResource(R.string.history_ticked_by, it),
                    )
                }
                val by = row.removedBy ?: someone
                val on = row.removedOn
                if (on != null) {
                    add(
                        stringResource(
                            if (row.kind == "cleared") R.string.history_cleared_by_on else R.string.history_removed_by_on,
                            by,
                            on,
                        ),
                    )
                }
            }
        }
    FormRow(position, Modifier.testTag("history-row-${row.id}"), vertical = 8.dp) {
        NamedItemPicture(row.name, 26f, Modifier.padding(end = 10.dp), emoji = row.emoji)
        Column(Modifier.weight(1f)) {
            BasicText(
                row.name,
                style = formBody(colors.text),
                maxLines = 1,
            )
            BasicText(
                parts.joinToString(" · "),
                style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                maxLines = 3,
            )
        }
        if (row.canRestore) {
            Box(
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { onRestore(row.id) }
                    .testTag("history-restore-${row.id}"),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.history_restore),
                    Modifier.padding(horizontal = 8.dp),
                    style = appText(AppTextStyle.SUBHEADLINE, colors.accent, FontWeight.SemiBold),
                )
            }
        }
    }
}
