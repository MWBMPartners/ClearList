package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.AiList
import com.mwbm.clearlist.core.data.inbox.ListAboutState
import com.mwbm.clearlist.core.data.inbox.ListAboutState.Problem
import com.mwbm.clearlist.core.data.inbox.ListsAbout
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.ListLockRow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.R as DesignR

// Lists the AI may see (ClearList V2 A13; iOS ViewsListAbout.swift): the switch with its state in Settings ▸ Smart Inbox, the
// Private Lists page, and what was learned in Learned Rules, each removable.

/**
 * The setting's rows. [offered]: smart filing is on, and only then is the setting offered. While it is on it always shows, so
 * it can be turned off.
 */
@Composable
internal fun listAboutRows(
    state: ListAboutState,
    offered: Boolean,
    set: (Boolean) -> Unit,
    again: () -> Unit,
    openPrivate: () -> Unit = {},
): List<@Composable (RowPosition) -> Unit> {
    val shown = state.isOn || offered && (state.isAvailable == true || state.stopped == "offline" || state.problem != null)
    if (!shown) return emptyList()
    val title = stringResource(R.string.lists_about_title)
    val note = listAboutNote(state)
    val problem = state.problem?.let { stringResource(problemText(it)) }
    val againTitle = stringResource(R.string.lists_about_again)
    val privateTitle = stringResource(R.string.lists_private_title)
    return buildList {
        add { position ->
            FormToggleRow(
                position,
                title,
                state.isOn,
                set,
                modifier = Modifier.testTag("lists-about"),
                symbol = "sparkles",
                enabled = !state.isChanging && (state.isOn || state.isAvailable == true),
            )
        }
        add { position ->
            FormRow(position) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(note, Modifier.testTag("lists-about-note"), style = textStyle(AppTextStyle.FOOTNOTE, formSecondaryText()))
                    problem?.let { BasicText(it, style = textStyle(AppTextStyle.FOOTNOTE, WarningText.color())) }
                }
            }
        }
        if (state.isOn && (state.isUnsaved || state.stopped != null && state.waiting > 0)) {
            add { position ->
                ActionRow(position, againTitle, again, Modifier.tagged("lists-about-again"), enabled = !state.isReading)
            }
        }
        if (state.isOn) {
            add { position ->
                ActionRow(position, privateTitle, openPrivate, Modifier.tagged("lists-private-link"), symbol = "lock")
            }
        }
    }
}

/** The line under the switch. */
@Composable
internal fun listAboutNote(state: ListAboutState): String {
    if (!state.isOn) {
        return stringResource(if (state.stopped == "offline") R.string.lists_about_unreachable else R.string.lists_about_off)
    }
    if (state.isUnsaved || state.stopped == "offline") return stringResource(R.string.lists_about_unsaved)
    val kept = state.privateIds.size
    val seen = state.lists.size - kept
    val counts =
        stringResource(
            R.string.lists_about_on,
            if (seen == 1) {
                stringResource(R.string.lists_about_sees_one)
            } else {
                stringResource(R.string.lists_about_sees_many, seen.toString())
            },
            if (kept == 1) {
                stringResource(R.string.lists_about_kept_one)
            } else {
                stringResource(R.string.lists_about_kept_many, kept.toString())
            },
        )
    val more =
        when {
            state.isReading -> R.string.lists_about_reading
            state.stopped == "limit" -> R.string.lists_about_limit
            state.stopped == "paused" -> R.string.lists_about_paused
            state.stopped == "unavailable" -> R.string.lists_about_unavailable
            state.stopped == "failed" -> R.string.lists_about_failed
            else -> return counts
        }
    return counts + " " + stringResource(more)
}

private fun problemText(problem: Problem): Int =
    when (problem) {
        Problem.ENDED_ELSEWHERE -> R.string.lists_about_ended
        Problem.REPLACED -> R.string.lists_about_replaced
        Problem.OFFLINE -> R.string.lists_about_not_offline
        Problem.UPDATE -> R.string.lists_about_not_update
        Problem.UNAVAILABLE -> R.string.lists_about_not_available
        Problem.FAILED -> R.string.lists_about_not_on
    }

/** Every list with its lock and why, over Settings. */
@Composable
internal fun PrivateListsSheet(
    lists: List<AiList>,
    set: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss, containerColor = ClearlistTheme.colors.canvas) {
        PrivateListsContent(lists, set, onDismiss)
    }
}

@Composable
internal fun PrivateListsContent(
    lists: List<AiList>,
    set: (String, Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val title = stringResource(R.string.lists_private_title)
    val rows: List<@Composable (RowPosition) -> Unit> =
        lists.map { list ->
            { position ->
                ListLockRow(
                    position,
                    list.name,
                    list.name,
                    list.lock,
                    list.automatic,
                    { on -> set(list.id, on) },
                    Modifier.testTag("lists-private-${list.id}"),
                )
            }
        }
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, trailing = {
            SheetButton(stringResource(R.string.settings_done), sheetButtonText(), onClick = onDone)
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("lists-private-page")) {
            FormSections(
                listOf(
                    FormSection(null, rows, footer = stringResource(DesignR.string.list_private_footer), rowKeys = lists.map { it.id }),
                ),
            )
        }
    }
}

/** The person's own words for what a list is for. */
@Composable
internal fun ListWordsDialog(
    name: String,
    written: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(name) { mutableStateOf(written) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            OutlinedTextField(
                text,
                { text = it.take(280) },
                Modifier.testTag("lists-about-own-words"),
                label = { Text(stringResource(R.string.lists_about_own_words)) },
            )
        },
        confirmButton = { TextButton({ onSave(text) }) { Text(stringResource(R.string.lists_about_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.lists_about_edit_cancel)) } },
    )
}

/** A list and the words its reading gave, while they count. */
internal data class AboutWords(
    val list: String,
    val name: String,
    val words: List<String>,
)

/** In Learned Rules, beside the words the lists have learned from filing; null when there are none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun listAboutWords(
    lists: List<AboutWords>,
    change: ((ListsAbout) -> ListsAbout) -> Unit,
    edit: (String) -> Unit = {},
): FormSection? {
    if (lists.isEmpty()) return null
    val rows =
        lists.map<AboutWords, @Composable (RowPosition) -> Unit> { about ->
            { position ->
                FormRow(position, vertical = 12.dp) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            Modifier.semantics(mergeDescendants = true) {}.testTag("lists-about-words-${about.list}"),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BasicText(about.name, style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold))
                            BasicText(about.words.joinToString(", "), style = appText(15f, ClearlistTheme.colors.text))
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (word in about.words) {
                                val spoken = stringResource(R.string.lists_about_remove_word, word)
                                PillChip(
                                    "$word ✕",
                                    { change { it.remove(word, about.list) } },
                                    Modifier.heightIn(min = MinTouch).semantics { contentDescription = spoken },
                                )
                            }
                        }
                        RuleButton(
                            stringResource(R.string.lists_about_own_words),
                            destructive = false,
                            enabled = true,
                            tag = "lists-about-edit-${about.list}",
                            spoken = stringResource(R.string.lists_about_edit_spoken, about.name),
                            onClick = { edit(about.list) },
                        )
                        RuleButton(
                            stringResource(R.string.lists_about_remove_list),
                            destructive = true,
                            enabled = true,
                            tag = "lists-about-remove-${about.list}",
                            spoken = stringResource(R.string.lists_about_remove_spoken, about.name),
                            onClick = { change { it.removeAll(about.list) } },
                        )
                    }
                }
            }
        } + { position: RowPosition ->
            FormRow(position, vertical = 12.dp) {
                RuleButton(
                    stringResource(R.string.lists_about_remove_all),
                    destructive = true,
                    enabled = true,
                    tag = "lists-about-remove-all",
                    onClick = { change(ListsAbout::cleared) },
                )
            }
        }
    return FormSection(
        stringResource(R.string.lists_about_words),
        rows,
        footer = stringResource(R.string.lists_about_words_footer),
        rowKeys = lists.map { "about:" + it.list } + "about-all",
    )
}
