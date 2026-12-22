package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.ListAboutState
import com.mwbm.clearlist.core.data.inbox.ListAboutState.Problem
import com.mwbm.clearlist.core.data.inbox.ListsAbout
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

// "Learn What My Lists Are For" on screen (ClearList V2 A12; iOS ViewsListAbout.swift): the switch with its notice and state in
// Settings ▸ Smart Inbox, and the words it learned in Learned Rules, each removable.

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
): List<@Composable (RowPosition) -> Unit> {
    val shown = state.isOn || offered && (state.isAvailable == true || state.stopped == "offline" || state.problem != null)
    if (!shown) return emptyList()
    val title = stringResource(R.string.lists_about_title)
    val note = listAboutNote(state)
    val problem = state.problem?.let { stringResource(problemText(it)) }
    val againTitle = stringResource(R.string.lists_about_again)
    return buildList {
        add { position ->
            FormToggleRow(
                position,
                title,
                state.isOn,
                set,
                modifier = Modifier.testTag("lists-about"),
                symbol = "text.magnifyingglass",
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
        if (state.isOn && state.stopped != null && state.waiting > 0) {
            add { position ->
                ActionRow(position, againTitle, again, Modifier.tagged("lists-about-again"), enabled = !state.isReading)
            }
        }
    }
}

@Composable
internal fun listAboutNote(state: ListAboutState): String {
    val why =
        when {
            !state.isOn -> if (state.stopped == "offline") R.string.lists_about_unreachable else R.string.lists_about_off
            state.isReading -> R.string.lists_about_reading
            else ->
                when (state.stopped) {
                    "offline" -> R.string.lists_about_offline
                    "limit" -> R.string.lists_about_limit
                    "paused" -> R.string.lists_about_paused
                    "unavailable" -> R.string.lists_about_unavailable
                    "failed" -> R.string.lists_about_failed
                    else -> null
                }
        }
    if (why != null) return stringResource(why)
    val done =
        when (state.read) {
            0 -> stringResource(R.string.lists_about_none)
            1 -> stringResource(R.string.lists_about_one)
            else -> stringResource(R.string.lists_about_many, state.read.toString())
        }
    return if (state.waiting == 0) done else done + " " + stringResource(R.string.lists_about_more, state.waiting.toString())
}

private fun problemText(problem: Problem): Int =
    when (problem) {
        Problem.ENDED_ELSEWHERE -> R.string.lists_about_ended
        Problem.OFFLINE -> R.string.lists_about_not_offline
        Problem.UPDATE -> R.string.lists_about_not_update
        Problem.UNAVAILABLE -> R.string.lists_about_not_available
        Problem.FAILED -> R.string.lists_about_not_on
    }

/** What is sent, before it is ever turned on: continuing is the consent. */
@Composable
internal fun ListAboutNotice(
    onDismiss: () -> Unit,
    onContinue: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lists_about_notice_title)) },
        text = { Text(stringResource(R.string.lists_about_notice)) },
        confirmButton = {
            TextButton(onContinue, Modifier.testTag("lists-about-continue")) { Text(stringResource(R.string.lists_about_continue)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.lists_about_cancel)) } },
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
