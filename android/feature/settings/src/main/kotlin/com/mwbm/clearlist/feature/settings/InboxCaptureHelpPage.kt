package com.mwbm.clearlist.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText

// Settings ▸ Smart Inbox ▸ Capture Shortcuts (iOS `InboxCaptureHelpView`, ViewsInboxCaptureHelp.swift; S2-14, BRIEF 1): the ways to save
// something to the Smart Inbox without opening ClearList. iOS's are the Action Button, Back Tap, Siri and Shortcuts, Control Center and
// Safari. Android's are the ones it really has, and this page says only that: the share sheet (and pinning ClearList in it) and what the
// Assistant does and doesn't do. ClearList has no Quick Settings tile and no home screen shortcut for saving, and the page says so.
// It says plainly that which options you have depends on the phone, and that none works everywhere.

/** One way to save: its stable id, title, a note on where it works, and its numbered steps. */
internal class InboxHelpTopic(
    val id: String,
    @StringRes val title: Int,
    @StringRes val note: Int,
    val steps: List<Int>,
)

/** The page's words, as a test reads them. */
internal object InboxCaptureHelp {
    /** Always works, and the base for the rest. */
    @StringRes
    val intro: Int = R.string.inbox_help_intro

    val topics: List<InboxHelpTopic> =
        listOf(
            InboxHelpTopic(
                "share-sheet",
                R.string.inbox_help_share_title,
                R.string.inbox_help_share_note,
                listOf(R.string.inbox_help_share_1, R.string.inbox_help_share_2, R.string.inbox_help_share_3),
            ),
            InboxHelpTopic(
                "pin",
                R.string.inbox_help_pin_title,
                R.string.inbox_help_pin_note,
                listOf(R.string.inbox_help_pin_1, R.string.inbox_help_pin_2),
            ),
            InboxHelpTopic(
                "assistant",
                R.string.inbox_help_assistant_title,
                R.string.inbox_help_assistant_note,
                listOf(R.string.inbox_help_assistant_1, R.string.inbox_help_assistant_2),
            ),
        )

    @StringRes
    val footer: Int = R.string.inbox_help_footer
}

/** Capture Shortcuts pushed in Settings. */
@Composable
internal fun InboxCaptureHelpPage(onBack: () -> Unit) {
    val title = stringResource(R.string.inbox_help_title)
    val colors = ClearlistTheme.colors
    // iOS's inset-grouped List: the cards sit on the style's canvas (Settings' own).
    val background = colors.canvas
    val sections = mutableListOf<FormSection>()
    val intro = stringResource(InboxCaptureHelp.intro)
    sections +=
        FormSection(
            null,
            listOf { position ->
                FormRow(position, Modifier.testTag("inbox-settings-shortcuts-help"), vertical = 12.dp) {
                    BasicText(intro, style = appText(15f, colors.text))
                }
            },
        )
    val footer = stringResource(InboxCaptureHelp.footer)
    for ((topicIndex, topic) in InboxCaptureHelp.topics.withIndex()) {
        val rows = mutableListOf<@Composable (RowPosition) -> Unit>()
        val note = stringResource(topic.note)
        rows +=
            { position ->
                FormRow(position, Modifier.testTag("inbox-settings-shortcuts-${topic.id}"), vertical = 12.dp) {
                    BasicText(note, style = appText(13f, formSecondaryText()))
                }
            }
        topic.steps.forEachIndexed { index, step ->
            val text = "${index + 1}. ${stringResource(step)}"
            rows += { position -> FormRow(position, vertical = 12.dp) { BasicText(text, style = appText(15f, colors.text)) } }
        }
        sections +=
            FormSection(
                stringResource(topic.title),
                rows,
                footer =
                    footer.takeIf {
                        topicIndex == InboxCaptureHelp.topics.lastIndex
                    },
                styledHeader = true,
            )
    }
    Column(Modifier.fillMaxSize().background(background).semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            FormSections(sections)
            Spacer(Modifier.height(footInset() + 32.dp))
        }
    }
}
