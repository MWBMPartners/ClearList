package com.mwbm.clearlist.feature.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ask.AskCardState
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.data.ask.AskSessionState
import com.mwbm.clearlist.core.data.ask.AskStage
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormSwitch
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.AskConsent
import com.mwbm.clearlist.core.featureslogic.AskContext
import com.mwbm.clearlist.core.featureslogic.AskEditField
import com.mwbm.clearlist.core.featureslogic.AskProposalState
import com.mwbm.clearlist.core.featureslogic.AskProposalText
import com.mwbm.clearlist.core.featureslogic.AskReply
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.text
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

// The Ask ClearList sheet (ClearList V2 P5-1; iOS ViewsAskSheet.swift): the agreement, which record is meant, exactly what will
// be sent, then the answer as cards. Nothing is sent without a tap, and nothing is applied without Approve.

internal class AskSheetActions(
    val agree: () -> Unit = {},
    val choose: (String) -> Unit = {},
    val send: () -> Unit = {},
    val cancel: () -> Unit = {},
    val retry: () -> Unit = {},
    val approve: (Int) -> Unit = {},
    val revise: (Int, List<AskEditField>) -> Unit = { _, _ -> },
    val dismissProposal: (Int) -> Unit = {},
    val undo: (Int) -> Unit = {},
    val open: (UUID) -> Unit = {},
    val addAsItem: () -> Unit = {},
    val close: () -> Unit = {},
    val setDraft: (String) -> Unit = {},
    val submit: () -> Unit = {},
    val dropScope: () -> Unit = {},
    val followUp: () -> Unit = {},
    val press: (AskCommandCard.Press) -> Unit = {},
    val dictate: () -> Unit = {},
    val dictationRefused: () -> Unit = {},
)

private class Editing(
    val index: Int,
    val fields: List<AskEditField>,
)

/** The sheet's content, or the form that edits one proposal. */
@Composable
internal fun AskSheetContent(
    question: String,
    state: AskSessionState,
    actions: AskSheetActions,
    voice: AskVoice = AskVoice(),
) {
    var editing by remember { mutableStateOf<Editing?>(null) }
    val current = editing
    Column(Modifier.fillMaxSize().imePadding().testTag("ask-sheet")) {
        if (current == null) {
            SheetTop(stringResource(R.string.ask_title)) {
                AskButton(stringResource(R.string.ask_done_button), actions.close)
            }
            SheetBody {
                if (state.stage != AskStage.Composing && question.isNotEmpty()) AskPanel { Body(question, FontWeight.SemiBold) }
                Stage(state, voice, actions) { index, fields -> editing = Editing(index, fields) }
            }
        } else {
            EditForm(current.fields, onCancel = { editing = null }) { fields ->
                editing = null
                actions.revise(current.index, fields)
            }
        }
    }
}

/** The title, with the sheet's buttons on a line of their own so large text keeps both. */
@Composable
private fun SheetTop(
    title: String,
    buttons: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        AskFlow(Modifier.fillMaxWidth()) {
            BasicText(
                title,
                Modifier.weight(1f).align(Alignment.CenterVertically).semantics { heading() },
                style = appText(20f, ClearlistTheme.colors.text, FontWeight.Bold),
            )
            buttons()
        }
    }
}

@Composable
private fun SheetBody(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content() }
    }
}

@Composable
private fun AskPanel(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().styledCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content()
    }
}

@Composable
private fun Heading(text: String) {
    BasicText(text, Modifier.semantics { heading() }, style = appText(16f, ClearlistTheme.colors.text, FontWeight.Bold))
}

@Composable
private fun Body(
    text: String,
    weight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier, style = appText(16f, ClearlistTheme.colors.text, weight))
}

@Composable
private fun Note(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier, style = appText(13f, ClearlistTheme.colors.textSecondary))
}

/** Read out once when it appears or changes. */
private fun Modifier.announced(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

@Composable
private fun AddAsItem(
    state: AskSessionState,
    actions: AskSheetActions,
) {
    if (state.question.isEmpty() && state.stage != AskStage.Starting) return
    if (state.earlier != null) return
    AskButton(stringResource(R.string.ask_add_as_item_instead), actions.addAsItem, Modifier.testTag("ask-add-as-item"))
}

@Composable
private fun Composing(
    state: AskSessionState,
    voice: AskVoice,
    actions: AskSheetActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AskPanel {
            state.scopeName?.let { name ->
                Note(stringResource(R.string.ask_about, name))
                AskButton(stringResource(R.string.ask_not_about), actions.dropScope, Modifier.testTag("ask-drop-scope"))
            }
            AskField(state.draft, stringResource(R.string.ask_prompt), voice, actions)
            AskFlow {
                AskButton(
                    stringResource(R.string.ask_continue),
                    actions.submit,
                    Modifier.testTag("ask-compose-continue"),
                    prominent = true,
                    enabled = state.draft.isNotBlank(),
                )
            }
            Note(stringResource(R.string.ask_nothing_sent_yet))
        }
        if (state.draft.isEmpty()) {
            AskPanel {
                Heading(stringResource(R.string.ask_try))
                state.suggestions.forEachIndexed { index, words ->
                    AskButton(words, { actions.setDraft(words) }, Modifier.fillMaxWidth().testTag("ask-suggestion-$index"))
                }
            }
        }
    }
}

/** A text field with a microphone. Dictation only fills the field. */
@Composable
private fun AskField(
    value: String,
    prompt: String,
    voice: AskVoice,
    actions: AskSheetActions,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius)
    val microphone =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) actions.dictate() else actions.dictationRefused()
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            Box(
                Modifier
                    .weight(1f)
                    .background(colors.field, shape)
                    .border(1.dp, colors.separator, shape)
                    .heightIn(min = 48.dp)
                    .padding(12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) BasicText(prompt, Modifier.clearAndSetSemantics {}, style = appText(16f, colors.textTertiary))
                BasicTextField(
                    value = value,
                    onValueChange = actions.setDraft,
                    maxLines = 6,
                    textStyle = appText(16f, colors.text),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().testTag("ask-field").semantics { contentDescription = prompt },
                )
            }
            StyleIconButton(
                if (voice.isRecording) "stop.circle.fill" else "mic",
                stringResource(if (voice.isRecording) R.string.ask_stop_dictating else R.string.ask_dictate),
                {
                    val allowed =
                        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    if (voice.isRecording || allowed) actions.dictate() else microphone.launch(Manifest.permission.RECORD_AUDIO)
                },
                Modifier.testTag("ask-dictate"),
            )
        }
        voice.problem?.let {
            Note(
                stringResource(
                    if (it == AskVoice.Problem.NOT_ALLOWED) R.string.ask_dictate_denied else R.string.ask_dictate_unavailable,
                ),
            )
        }
    }
}

@Composable
private fun FollowUp(
    state: AskSessionState,
    voice: AskVoice,
    actions: AskSheetActions,
) {
    AskPanel {
        Heading(stringResource(R.string.ask_follow_up))
        AskField(state.draft, stringResource(R.string.ask_follow_up_prompt), voice, actions)
        AskFlow {
            AskButton(
                stringResource(R.string.ask_continue),
                actions.followUp,
                Modifier.testTag("ask-follow-up"),
                enabled = state.draft.isNotBlank(),
            )
        }
    }
}

@Composable
private fun Stage(
    state: AskSessionState,
    voice: AskVoice,
    actions: AskSheetActions,
    onEdit: (Int, List<AskEditField>) -> Unit,
) {
    val context = LocalContext.current
    when (val stage = state.stage) {
        AskStage.Starting -> Progress()
        AskStage.Composing -> Composing(state, voice, actions)
        is AskStage.Local ->
            AskCommandCardView(stage.card) { press ->
                when (press) {
                    is AskCommandCard.Press.Open -> actions.open(press.listId)
                    AskCommandCard.Press.Dismiss -> actions.close()
                    else -> actions.press(press)
                }
            }
        is AskStage.Consent ->
            AskPanel {
                Heading(stringResource(R.string.ask_before_you_ask))
                val known = stage.version == AskConsent.VERSION
                Body(stringResource(if (known) R.string.ask_consent_message else R.string.ask_update_app))
                AskFlow {
                    AskButton(
                        stringResource(R.string.ask_continue),
                        actions.agree,
                        Modifier.testTag("ask-continue"),
                        prominent = true,
                        enabled = known && !state.isWorking,
                    )
                    AskButton(stringResource(R.string.ask_not_now), actions.close)
                    AddAsItem(state, actions)
                }
            }
        is AskStage.Choosing -> Choosing(state, stage, actions)
        is AskStage.Preview -> Preview(state, stage.plan, actions)
        AskStage.Sending ->
            AskPanel {
                Progress()
                Body(stringResource(R.string.ask_asking), modifier = Modifier.announced())
                AskButton(stringResource(R.string.ask_cancel), actions.cancel, Modifier.testTag("ask-cancel"))
            }
        is AskStage.Answered ->
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Answered(state, stage, actions, onEdit)
                if (state.canFollowUp) FollowUp(state, voice, actions)
            }
        is AskStage.Failed ->
            AskPanel {
                Body(askString(context, stage.failure.text), modifier = Modifier.announced())
                AskFlow {
                    val retry = stage.failure.retry
                    if (retry != AskFailure.Retry.NONE) {
                        val label = if (retry == AskFailure.Retry.NEW_QUESTION) R.string.ask_again else R.string.ask_try_again
                        AskButton(stringResource(label), actions.retry, prominent = true)
                    }
                    AddAsItem(state, actions)
                }
            }
    }
}

@Composable
private fun Progress() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = ClearlistTheme.colors.accent)
    }
}

@Composable
private fun kindWord(kind: AskContext.Kind): String =
    stringResource(
        when (kind) {
            AskContext.Kind.LIST -> R.string.ask_kind_list
            AskContext.Kind.GROUP -> R.string.ask_kind_group
            AskContext.Kind.PROJECT -> R.string.ask_kind_project
            AskContext.Kind.TRIP -> R.string.ask_kind_trip
            AskContext.Kind.RECIPE -> R.string.ask_kind_recipe
        },
    )

@Composable
private fun Choosing(
    state: AskSessionState,
    stage: AskStage.Choosing,
    actions: AskSheetActions,
) {
    val context = LocalContext.current
    AskPanel {
        Heading(
            stringResource(
                when (stage.why) {
                    AskContext.Ask.SHARED -> R.string.ask_send_shared
                    AskContext.Ask.SAME -> R.string.ask_which_mean
                    AskContext.Ask.UNSURE -> R.string.ask_is_this
                    AskContext.Ask.NONE -> R.string.ask_about_what
                    AskContext.Ask.PRIVATE_LIST -> R.string.ask_include_private
                },
            ),
        )
        if (stage.why == AskContext.Ask.SHARED) Body(stringResource(R.string.ask_other_words))
        if (stage.why == AskContext.Ask.PRIVATE_LIST) Body(stringResource(R.string.ask_private))
        stage.options.forEachIndexed { index, option ->
            val word = kindWord(option.kind)
            var title = stringResource(if (option.shared) R.string.ask_option_shared else R.string.ask_option, option.title, word)
            option.detail?.let { title = stringResource(R.string.ask_option_detail, title, askString(context, it)) }
            AskButton(title, { actions.choose(option.id) }, Modifier.fillMaxWidth().testTag("ask-option-$index"))
        }
        AskFlow {
            AskButton(stringResource(R.string.ask_cancel), actions.close)
            AddAsItem(state, actions)
        }
    }
}

@Composable
private fun Preview(
    state: AskSessionState,
    plan: AskContext.Plan,
    actions: AskSheetActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (state.isOffTopic) {
            Column(Modifier.fillMaxWidth().testTag("ask-off-topic")) {
                AskPanel { Body(stringResource(R.string.ask_off_topic)) }
            }
        }
        Column(Modifier.fillMaxWidth().testTag("ask-preview")) {
            AskPanel {
                Heading(stringResource(R.string.ask_will_be_sent))
                for (line in plan.shows) Body(stringResource(R.string.ask_bullet, line))
                state.earlier?.let { Body(stringResource(R.string.ask_bullet, stringResource(R.string.ask_earlier, it))) }
                if (plan.records.isEmpty()) Note(stringResource(R.string.ask_nothing_goes))
                for (record in plan.records) {
                    // One stop for TalkBack: the record's name and its lines.
                    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Body(record.title, FontWeight.SemiBold)
                        for (line in record.lines) Note(line)
                    }
                }
                if (plan.leftOut > 0) Note(stringResource(R.string.ask_left_out, plan.leftOut))
                Note(stringResource(R.string.ask_date_goes))
                Note(stringResource(R.string.ask_shared_with))
            }
        }
        AskFlow {
            val send = stringResource(if (state.isOffTopic) R.string.ask_send_anyway else R.string.ask_send)
            AskButton(send, actions.send, Modifier.testTag("ask-send"), prominent = true)
            AddAsItem(state, actions)
        }
    }
}

@Composable
private fun Extras(result: AskResult) {
    val context = LocalContext.current
    if (result.missing.isNotEmpty()) Note(stringResource(R.string.ask_missing, askNames(context, result.missing)))
    if (result.contradictions.isNotEmpty()) Note(stringResource(R.string.ask_disagrees, askNames(context, result.contradictions)))
}

@Composable
private fun Answered(
    state: AskSessionState,
    stage: AskStage.Answered,
    actions: AskSheetActions,
    onEdit: (Int, List<AskEditField>) -> Unit,
) {
    val context = LocalContext.current
    val result = stage.reply.result
    when (stage.reply) {
        is AskReply.Answer ->
            AskPanel {
                Heading(stringResource(R.string.ask_answer))
                Body(result.text, modifier = Modifier.announced())
                Extras(result)
                if (result.facts.isNotEmpty()) {
                    Heading(stringResource(R.string.ask_from_data))
                    for (fact in result.facts) {
                        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Body(stringResource(R.string.ask_fact, fact.name, fact.value))
                            val source = stage.titles[fact.source]
                            Note(
                                if (source == null) {
                                    stringResource(R.string.ask_quote, fact.quote)
                                } else {
                                    stringResource(R.string.ask_quote_in, fact.quote, source)
                                },
                            )
                        }
                    }
                }
                val sources = result.sources.mapNotNull { stage.titles[it] }
                if (sources.isNotEmpty()) Note(stringResource(R.string.ask_sources, askNames(context, sources)))
            }
        is AskReply.Clarification ->
            AskPanel {
                Heading(stringResource(R.string.ask_one_question))
                Body(result.text, modifier = Modifier.announced())
                if (!state.canFollowUp) Note(stringResource(R.string.ask_again_with_that))
            }
        is AskReply.NotEnough ->
            AskPanel {
                Heading(stringResource(R.string.ask_not_enough))
                Body(result.text, modifier = Modifier.announced())
                Extras(result)
            }
        is AskReply.Proposals -> {
            if (result.text.isNotEmpty()) {
                AskPanel {
                    Body(result.text)
                    Extras(result)
                }
            }
            Note(stringResource(R.string.ask_nothing_changes), Modifier.announced())
            for (card in stage.cards) Proposal(card, actions, onEdit)
        }
    }
}

@Composable
private fun Proposal(
    item: AskCardState,
    actions: AskSheetActions,
    onEdit: (Int, List<AskEditField>) -> Unit,
) {
    val context = LocalContext.current
    val words = item.words
    val card = item.card
    val index = card.index
    val listId = item.listId
    val open = stringResource(R.string.ask_open)
    AskPanel {
        Heading(askString(context, words.title))
        for (line in words.lines) Body(askString(context, line))
        words.sharedNotice?.let { Note(askString(context, it)) }
        card.note?.let { Note(askString(context, it), Modifier.announced()) }
        when (val state = card.state) {
            AskProposalState.Ready -> {
                words.unsupported?.let { Note(askString(context, it)) }
                AskFlow {
                    val approve = askString(context, words.approve)
                    if (!card.proposal.needsApproval) {
                        if (listId != null) {
                            AskButton(approve, { actions.open(listId) }, Modifier.testTag("ask-approve-$index"), prominent = true)
                        }
                    } else if (words.unsupported == null && card.token != null) {
                        AskButton(approve, { actions.approve(index) }, Modifier.testTag("ask-approve-$index"), prominent = true)
                        val fields =
                            AskProposalText
                                .fields(card.proposal)
                        if (fields.isNotEmpty()) {
                            AskButton(
                                stringResource(R.string.ask_edit),
                                { onEdit(index, fields) },
                                Modifier.testTag("ask-edit-$index"),
                            )
                        }
                    }
                    AskButton(
                        stringResource(R.string.ask_dismiss),
                        { actions.dismissProposal(index) },
                        Modifier.testTag("ask-dismiss-$index"),
                    )
                }
            }
            AskProposalState.Working -> Progress()
            is AskProposalState.Done -> {
                Body(askString(context, state.message), FontWeight.SemiBold, Modifier.testTag("ask-state-$index").announced())
                AskFlow {
                    if (item.canUndo) {
                        AskButton(stringResource(R.string.ask_undo), { actions.undo(index) }, Modifier.testTag("ask-undo-$index"))
                    }
                    if (listId != null) AskButton(open, { actions.open(listId) })
                }
            }
            is AskProposalState.Closed -> {
                Body(askString(context, state.message), FontWeight.SemiBold, Modifier.testTag("ask-state-$index").announced())
                if (listId != null) AskButton(open, { actions.open(listId) })
            }
            AskProposalState.Dismissed ->
                Note(stringResource(R.string.ask_dismissed), Modifier.testTag("ask-state-$index").announced())
        }
    }
}

// Edit a proposal

@Composable
private fun EditForm(
    original: List<AskEditField>,
    onCancel: () -> Unit,
    onSave: (List<AskEditField>) -> Unit,
) {
    var fields by remember { mutableStateOf(original) }
    SheetTop(stringResource(R.string.ask_edit)) {
        AskButton(stringResource(R.string.ask_edit_cancel), onCancel)
        AskButton(stringResource(R.string.ask_save), { onSave(fields) }, Modifier.testTag("ask-save"), prominent = true)
    }
    SheetBody {
        fields.forEachIndexed { index, field ->
            Field(field) { value -> fields = fields.mapIndexed { at, old -> if (at == index) old.copy(value = value) else old } }
        }
    }
}

@Composable
private fun Field(
    field: AskEditField,
    onChange: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val label = askString(context, AskText(field.label))
    AskPanel {
        Heading(label)
        when (field.kind) {
            AskEditField.Kind.TEXT, AskEditField.Kind.LINES -> {
                val lines = field.kind == AskEditField.Kind.LINES
                val shape = RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius)
                BasicTextField(
                    value = field.value,
                    onValueChange = onChange,
                    singleLine = !lines,
                    minLines = if (lines) 3 else 1,
                    textStyle = appText(16f, colors.text),
                    cursorBrush = SolidColor(colors.accent),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(colors.field, shape)
                            .border(1.dp, colors.separator, shape)
                            .heightIn(min = 48.dp)
                            .padding(12.dp)
                            .testTag("ask-field-${field.id}")
                            .semantics { contentDescription = label },
                )
            }
            AskEditField.Kind.DAY -> DayField(field.value, onChange)
            AskEditField.Kind.TIME -> TimeField(field.value, onChange)
            AskEditField.Kind.DONE_CHOICE ->
                Column(Modifier.selectableGroup()) {
                    for ((value, name) in listOf("done" to R.string.ask_choice_done, "not_done" to R.string.ask_choice_not_done)) {
                        AskFlow(
                            Modifier
                                .fillMaxWidth()
                                .selectable(field.value == value, role = Role.RadioButton) { onChange(value) }
                                .heightIn(min = 48.dp),
                        ) {
                            Body(stringResource(name), modifier = Modifier.weight(1f).align(Alignment.CenterVertically))
                            if (field.value == value) {
                                Symbol("checkmark", 17f, colors.accent, Modifier.align(Alignment.CenterVertically))
                            }
                        }
                    }
                }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayField(
    value: String,
    onChange: (String) -> Unit,
) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    val day = runCatching { LocalDate.parse(value) }.getOrNull()
    AskButton(askDay(context, value), { picking = true }, Modifier.testTag("ask-field-day"))
    if (!picking) return
    val state = rememberDatePickerState(initialSelectedDateMillis = day?.atStartOfDay()?.toInstant(ZoneOffset.UTC)?.toEpochMilli())
    DatePickerDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            TextButton({
                picking = false
                state.selectedDateMillis?.let {
                    onChange(
                        Instant
                            .ofEpochMilli(it)
                            .atZone(ZoneOffset.UTC)
                            .toLocalDate()
                            .toString(),
                    )
                }
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.ask_edit_cancel)) } },
    ) { DatePicker(state) }
}

/** No time is a value of its own: the switch says whether there is one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeField(
    value: String,
    onChange: (String) -> Unit,
) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    val atSetTime = stringResource(R.string.ask_at_set_time)
    AskFlow(
        Modifier
            .fillMaxWidth()
            .selectable(value.isNotEmpty(), role = Role.Switch) { onChange(if (value.isEmpty()) "18:00" else "") }
            .heightIn(min = 48.dp),
    ) {
        Body(atSetTime, modifier = Modifier.weight(1f).align(Alignment.CenterVertically))
        Box(Modifier.align(Alignment.CenterVertically)) { FormSwitch(value.isNotEmpty()) }
    }
    if (value.isEmpty()) return
    AskButton(askTime(context, value), { picking = true }, Modifier.testTag("ask-field-time"))
    if (!picking) return
    val parts = value.split(':').mapNotNull { it.toIntOrNull() }
    val state =
        rememberTimePickerState(
            initialHour = parts.getOrElse(0) { 18 },
            initialMinute = parts.getOrElse(1) { 0 },
            is24Hour =
                android.text.format.DateFormat
                    .is24HourFormat(context),
        )
    AlertDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            TextButton({
                picking = false
                onChange("%02d:%02d".format(java.util.Locale.ROOT, state.hour, state.minute))
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.ask_edit_cancel)) } },
        text = { TimePicker(state) },
    )
}
