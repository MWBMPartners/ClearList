package com.mwbm.clearlist.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import com.mwbm.clearlist.core.data.inbox.InboxSelfFiling
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.network.inbox.InboxAutonomy
import com.mwbm.clearlist.feature.inbox.inboxTypeLabel

// Settings ▸ Smart Inbox ▸ How Much ClearList Does (iOS `InboxLevelsView`, ViewsInboxAutonomy.swift; API_CONTRACT §15.5): a
// level is a limit, not a switch.

/** How much ClearList does with each type of item, over Settings. */
@Composable
internal fun InboxLevelsSheet(
    levels: List<InboxAutonomy>,
    failed: Boolean,
    onPick: (type: String, level: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss, containerColor = ClearlistTheme.colors.canvas) {
        InboxLevelsContent(levels, failed, onPick, onDismiss)
    }
}

@Composable
internal fun InboxLevelsContent(
    levels: List<InboxAutonomy>,
    failed: Boolean,
    onPick: (type: String, level: String?) -> Unit,
    onDone: () -> Unit,
) {
    val title = stringResource(R.string.inbox_levels_title)
    val rows: List<@Composable (RowPosition) -> Unit> =
        levels.map { row ->
            { position ->
                // "File by itself" only where the server says it can; "" is not set. Receipts and recipes are saved by
                // themselves unless they are to ask.
                val saved = row.type in InboxSelfFiling.types.values
                val choices =
                    if (saved) {
                        listOfNotNull("", "ask", row.level?.takeIf { it != "ask" && it.isNotEmpty() })
                    } else {
                        listOfNotNull("", "ask", "suggest", "auto".takeIf { row.canFile || row.level == "auto" })
                    }
                MenuPickerRow(
                    position,
                    stringResource(inboxTypeLabel(row.type)),
                    "inbox-level-${row.type}",
                    null,
                    choices,
                    row.level.orEmpty(),
                    { stringResource(levelName(if (saved && it.isEmpty()) "auto" else it)) },
                    { onPick(row.type, it.ifEmpty { null }) },
                )
            }
        }
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, trailing = {
            SheetButton(stringResource(R.string.settings_done), sheetButtonText(), onClick = onDone)
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("inbox-levels-note")) {
            FormSections(listOf(FormSection(null, rows, footer = stringResource(R.string.inbox_levels_note))))
            if (failed) {
                BasicText(
                    stringResource(R.string.inbox_level_failed),
                    style = textStyle(AppTextStyle.FOOTNOTE, WarningText.color()),
                )
            }
        }
    }
}

@StringRes
private fun levelName(level: String): Int =
    when (level) {
        "ask" -> R.string.inbox_level_ask
        "suggest" -> R.string.inbox_level_suggest
        "auto" -> R.string.inbox_level_auto
        else -> R.string.inbox_level_not_set
    }
