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
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.network.inbox.InboxAutonomy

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
                // "File by itself" only where the server says it can; "" is not set.
                val choices = listOfNotNull("", "ask", "suggest", "auto".takeIf { row.canFile || row.level == "auto" })
                MenuPickerRow(
                    position,
                    stringResource(typeName(row.type)),
                    "inbox-level-${row.type}",
                    null,
                    choices,
                    row.level.orEmpty(),
                    { stringResource(levelName(it)) },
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
private fun typeName(type: String): Int =
    when (type) {
        "travel" -> R.string.inbox_type_travel
        "event" -> R.string.inbox_type_event
        "appointment" -> R.string.inbox_type_appointment
        "shopping" -> R.string.inbox_type_shopping
        "receipt" -> R.string.inbox_type_receipt
        "recipe" -> R.string.inbox_type_recipe
        "link" -> R.string.inbox_type_link
        "document" -> R.string.inbox_type_document
        else -> R.string.inbox_type_not_sure
    }

@StringRes
private fun levelName(level: String): Int =
    when (level) {
        "ask" -> R.string.inbox_level_ask
        "suggest" -> R.string.inbox_level_suggest
        "auto" -> R.string.inbox_level_auto
        else -> R.string.inbox_level_not_set
    }
