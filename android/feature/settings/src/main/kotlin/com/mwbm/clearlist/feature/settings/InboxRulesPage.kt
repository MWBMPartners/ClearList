package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.network.inbox.InboxRule
import com.mwbm.clearlist.core.network.inbox.InboxRulesApi
import com.mwbm.clearlist.core.network.inbox.InboxRulesModel
import com.mwbm.clearlist.core.network.inbox.InboxRulesText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

// Settings ▸ Smart Inbox ▸ Learned Rules (iOS `InboxRulesView`, ViewsInboxRulesView.swift; S2-02, CONTRACT section 14): what ClearList
// has learned from your choices, what you told it to always do, and each rule's state (suggested, active, paused or expired) with the
// server's own explanation. A rule can be used, edited, paused, resumed or reset, and every rule can be forgotten at once after a
// confirmation. Nothing is filed by a rule unless automatic filing is on.

@Immutable
internal data class InboxRulesState(
    val rules: List<InboxRule> = emptyList(),
    val automation: Boolean = false,
    val loaded: Boolean = false,
    val working: Boolean = false,
    val message: String? = null,
)

/** The page's view model over [InboxRulesModel]. */
@HiltViewModel
internal class InboxRulesViewModel
    @Inject
    constructor(
        api: InboxRulesApi,
    ) : ViewModel() {
        private val model = InboxRulesModel(api)
        private val mutable = MutableStateFlow(InboxRulesState())
        val state: StateFlow<InboxRulesState> = mutable.asStateFlow()
        private val gate = Mutex()
        private var working = false

        private fun publish() {
            mutable.value =
                InboxRulesState(model.rules, model.automation, model.isLoaded, working, model.message)
        }

        private fun op(block: suspend () -> Unit) {
            viewModelScope.launch {
                gate.withLock {
                    working = true
                    publish()
                    try {
                        block()
                    } finally {
                        working = false
                        publish()
                    }
                }
            }
        }

        fun load() = op { model.load() }

        fun perform(
            action: InboxRulesText.Action,
            rule: InboxRule,
        ) = when (action) {
            InboxRulesText.Action.USE -> op { model.use(rule) }
            InboxRulesText.Action.PAUSE -> op { model.pause(rule) }
            InboxRulesText.Action.RESUME -> op { model.resume(rule) }
            InboxRulesText.Action.EDIT, InboxRulesText.Action.RESET -> Unit
        }

        fun edit(
            rule: InboxRule,
            outcome: String,
            listHint: String?,
        ) = op { model.edit(rule, outcome, listHint) }

        fun reset(rule: InboxRule) = op { model.reset(rule) }

        fun resetAll() = op { model.resetAll() }
    }

/** Learned Rules pushed in Settings, on its own view model. */
@Composable
internal fun InboxRulesRoute(onBack: () -> Unit) {
    val viewModel = pageViewModel<InboxRulesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    InboxRulesPage(
        state,
        InboxRulesActions(
            perform = viewModel::perform,
            edit = viewModel::edit,
            reset = viewModel::reset,
            resetAll = viewModel::resetAll,
        ),
        onBack,
        learned = inboxLearnedSections(changed = viewModel::load),
    )
}

@Immutable
internal class InboxRulesActions(
    val perform: (InboxRulesText.Action, InboxRule) -> Unit = { _, _ -> },
    val edit: (InboxRule, outcome: String, listHint: String?) -> Unit = { _, _, _ -> },
    val reset: (InboxRule) -> Unit = {},
    val resetAll: () -> Unit = {},
)

/**
 * The page over [state]: the back button and "Learned Rules", then the rules in a card with the footer that says whether they may file by
 * themselves, and Reset All Rules. [initialEditing], [initialResetting] and [initialResettingAll] open a dialog for screenshots and tests.
 */
@Composable
internal fun InboxRulesPage(
    state: InboxRulesState,
    actions: InboxRulesActions,
    onBack: () -> Unit,
    initialEditing: String? = null,
    initialResetting: String? = null,
    initialResettingAll: Boolean = false,
    /** ClearList V2's sections above the rules; none while V2 is off. */
    learned: List<FormSection> = emptyList(),
) {
    val title = stringResource(R.string.inbox_rules_title)
    var editing by rememberSaveable { mutableStateOf(initialEditing) }
    var resetting by rememberSaveable { mutableStateOf(initialResetting) }
    var confirmResetAll by rememberSaveable { mutableStateOf(initialResettingAll) }
    // iOS's inset-grouped List: the cards sit on the style's canvas (Settings' own).
    val background = ClearlistTheme.colors.canvas
    val rows = mutableListOf<@Composable (RowPosition) -> Unit>()
    state.message?.let { message ->
        rows +=
            { position ->
                FormRow(position) {
                    BasicText(
                        message,
                        Modifier.testTag("inbox-rules-note"),
                        style = textStyle(com.mwbm.clearlist.core.designsystem.type.AppTextStyle.FOOTNOTE, WarningText.color()),
                    )
                }
            }
    }
    if (state.loaded && state.rules.isEmpty()) rows += { position -> EmptyRow(position) }
    for (rule in state.rules) {
        rows +=
            { position ->
                RuleRow(
                    rule,
                    position,
                    enabled = !state.working,
                    onAction = { action ->
                        when (action) {
                            InboxRulesText.Action.EDIT -> editing = rule.id
                            InboxRulesText.Action.RESET -> resetting = rule.id
                            else -> actions.perform(action, rule)
                        }
                    },
                )
            }
    }
    val footer = stringResource(if (state.automation) R.string.inbox_rules_footer_on else R.string.inbox_rules_footer_off)
    val sections = mutableListOf<FormSection>()
    // V2 says what it learned above, so these are only shown once there are some.
    if (learned.isEmpty() || state.rules.isNotEmpty() || state.message != null) sections += FormSection(null, rows, footer = footer)
    if (state.rules.isNotEmpty()) {
        val resetAllTitle = stringResource(R.string.inbox_rules_reset_all)
        sections +=
            FormSection(
                null,
                listOf { position ->
                    ActionRow(
                        position,
                        resetAllTitle,
                        { confirmResetAll = true },
                        Modifier.tagged("inbox-rules-reset-all"),
                        enabled = !state.working,
                    )
                },
            )
    }
    Column(Modifier.fillMaxSize().background(background).semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("inbox-rules-list")) {
            FormSections(learned + sections)
            Spacer(Modifier.height(footInset() + 32.dp))
        }
    }
    editing?.let { id ->
        state.rules.firstOrNull { it.id == id }?.let { rule ->
            EditRuleDialog(rule, onCancel = { editing = null }, onSave = { outcome, hint ->
                editing = null
                actions.edit(rule, outcome, hint)
            })
        }
    }
    resetting?.let { id ->
        state.rules.firstOrNull { it.id == id }?.let { rule ->
            AlertDialog(
                onDismissRequest = { resetting = null },
                title = { Text(stringResource(R.string.inbox_rules_reset_title, rule.label)) },
                text = { Text(stringResource(R.string.inbox_rules_reset_message)) },
                confirmButton = {
                    TextButton({
                        resetting = null
                        actions.reset(rule)
                    }) { Text(stringResource(R.string.inbox_rules_reset_confirm), color = ClearlistTheme.tokens.system.red) }
                },
                dismissButton = { TextButton({ resetting = null }) { Text(stringResource(R.string.inbox_rules_cancel)) } },
            )
        }
    }
    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            title = { Text(stringResource(R.string.inbox_rules_reset_all_title)) },
            text = { Text(stringResource(R.string.inbox_rules_reset_all_message)) },
            confirmButton = {
                TextButton({
                    confirmResetAll = false
                    actions.resetAll()
                }) { Text(stringResource(R.string.inbox_rules_reset_all), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmResetAll = false }) { Text(stringResource(R.string.inbox_rules_cancel)) } },
        )
    }
}

/** iOS's `ContentUnavailableView("No Rules Yet", systemImage: "wand.and.stars", description:)`. */
@Composable
private fun EmptyRow(position: RowPosition) {
    val colors = ClearlistTheme.colors
    FormRow(position, Modifier.testTag("inbox-rules-empty"), vertical = 24.dp) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Symbol("wand.and.stars", 34f, formSecondaryText())
            BasicText(stringResource(R.string.inbox_rules_empty_title), style = appText(20f, colors.text, FontWeight.SemiBold))
            BasicText(stringResource(R.string.inbox_rules_empty_message), style = appText(15f, formSecondaryText()))
        }
    }
}

/** One rule: its scope and state, what it does, the server's explanation, and the buttons its state offers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleRow(
    rule: InboxRule,
    position: RowPosition,
    enabled: Boolean,
    onAction: (InboxRulesText.Action) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val id = rule.id.lowercase()
    FormRow(position, Modifier.testTag("inbox-rules-row-$id"), vertical = 12.dp) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(InboxRulesText.scope(rule), Modifier.weight(1f), style = appText(17f, colors.text, FontWeight.SemiBold))
                BasicText(
                    InboxRulesText.stateLabel(rule.state),
                    Modifier.testTag("inbox-rules-state-$id"),
                    style = appText(13f, if (rule.state == "active") formSecondaryText() else WarningText.color(), FontWeight.Medium),
                )
            }
            BasicText(InboxRulesText.target(rule), style = appText(15f, colors.text))
            BasicText(rule.explanation, Modifier.testTag("inbox-rules-explanation-$id"), style = appText(13f, formSecondaryText()))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (action in InboxRulesText.actions(rule.state)) {
                    RuleButton(
                        InboxRulesText.title(action),
                        destructive = action == InboxRulesText.Action.RESET,
                        enabled = enabled,
                        tag = "inbox-rules-${action.raw}-$id",
                        onClick = { onAction(action) },
                    )
                }
            }
        }
    }
}

/** iOS's `.bordered` capsule button, at least 44 tall to touch (house style 9). */
@Composable
internal fun RuleButton(
    text: String,
    destructive: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    /** What TalkBack says where the button's word alone isn't enough. */
    spoken: String? = null,
) {
    val colors = ClearlistTheme.colors
    val shape = StyleMetrics.Capsule
    val content: Color = if (destructive) ClearlistTheme.tokens.system.red else colors.accent
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(colors.field, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { if (spoken != null) contentDescription = spoken }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(text, style = appText(15f, if (enabled) content else content.copy(alpha = 0.4f)))
    }
}

/** Changes what a rule does: file, or only suggest dismissing, and for a link which list it files into (iOS `InboxRuleEditSheet`). */
@Composable
private fun EditRuleDialog(
    rule: InboxRule,
    onCancel: () -> Unit,
    onSave: (outcome: String, listHint: String?) -> Unit,
) {
    val colors = ClearlistTheme.colors
    var outcome by rememberSaveable { mutableStateOf(rule.outcome) }
    var listHint by rememberSaveable { mutableStateOf(rule.listHint.orEmpty()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.inbox_rules_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(InboxRulesText.scope(rule), style = appText(13f, formSecondaryText()))
                BasicText(stringResource(R.string.inbox_rules_edit_what), style = appText(13f, formSecondaryText()))
                Column(Modifier.testTag("inbox-rules-edit-outcome")) {
                    for (
                    (value, label) in
                    listOf("file" to R.string.inbox_rules_edit_file, "dismiss" to R.string.inbox_rules_edit_dismiss)
                    ) {
                        val picked = outcome == value
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.RadioButton) { outcome = value }
                                .semantics { selected = picked },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Symbol(
                                if (picked) "checkmark.circle.fill" else "circle",
                                20f,
                                if (picked) colors.accent else formSecondaryText(),
                            )
                            BasicText(stringResource(label), style = appText(17f, colors.text))
                        }
                    }
                }
                if (rule.domain == "link" && outcome == "file") {
                    OutlinedTextField(
                        listHint,
                        { listHint = it },
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("inbox-rules-edit-list"),
                        label = { Text(stringResource(R.string.inbox_rules_edit_list)) },
                        singleLine = true,
                    )
                }
                BasicText(stringResource(R.string.inbox_rules_edit_footer), style = appText(13f, formSecondaryText()))
            }
        },
        confirmButton = {
            TextButton({ onSave(outcome, if (outcome == "file") listHint else null) }, Modifier.testTag("inbox-rules-edit-save")) {
                Text(stringResource(R.string.inbox_rules_edit_save))
            }
        },
        dismissButton = {
            TextButton(onCancel, Modifier.testTag("inbox-rules-edit-cancel")) { Text(stringResource(R.string.inbox_rules_cancel)) }
        },
    )
}
