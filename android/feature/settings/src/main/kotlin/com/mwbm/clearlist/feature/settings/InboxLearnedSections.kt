package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.inbox.InboxSettings
import com.mwbm.clearlist.core.network.inbox.InboxSettingsApi
import com.mwbm.clearlist.core.network.inbox.InboxSettingsModel
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.inbox.InboxLearnedWords
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.mwbm.clearlist.feature.inbox.R as InboxR

// ClearList V2 G8's sections at the top of Learned Rules (iOS `InboxLearnedSections`, ViewsInboxLearned.swift): one switch for
// filing by itself and the places usually chosen, each with its reason and Forget. The places are worked out on the phone.

@Immutable
internal data class InboxLearnedState(
    val shown: Boolean = false,
    val settings: InboxSettings = InboxSettings(),
    val loaded: Boolean = false,
    val saving: Boolean = false,
    val message: String? = null,
    /** Whether learned rules may file; null where the server can't stop just those. */
    val learnedFiling: Boolean? = null,
    val rules: List<DestinationRule> = emptyList(),
    val containers: List<DestinationContainer> = emptyList(),
    val filing: FilingState = FilingState(),
)

@HiltViewModel
internal class InboxLearnedViewModel
    @Inject
    constructor(
        api: InboxSettingsApi,
        private val store: InboxStore,
        appSettings: AppSettings,
        private val v2: V2Switch,
        private val reader: ListAboutReader,
        private val lists: ListStore,
        repository: ListRepository,
        prefs: PreferenceStore,
        private val auth: AuthClient,
    ) : ViewModel() {
        private val extras = ListExtras(lists, repository, prefs) { auth.accountScope }

        /** The list whose own words are being written, over the page. */
        var editing by mutableStateOf<ClearList?>(null)
            private set

        private val model = InboxSettingsModel(api) { on -> InboxSmartFiling.setEnabled(appSettings, on) }
        private val mutable = MutableStateFlow(InboxLearnedState())
        val state: StateFlow<InboxLearnedState> = mutable.asStateFlow()
        private var containers: List<DestinationContainer> = emptyList()
        private var targets: List<DestinationContainer> = emptyList()
        private var saving = false
        private var keptUnder: List<InboxStore.KeptUnder> = emptyList()

        private fun filing(): FilingState {
            val memory = store.filing()
            val about = memory.about
            return FilingState(
                memory.byItself.agreed.orEmpty().map { rule ->
                    val place = containers.firstOrNull { it.id == rule.place.substringAfter(':') }?.name
                    AgreedRow(rule.id, store.words(rule.pattern), place)
                },
                memory.learned(store.learnedToday()).map { it to memory.words(it) },
                memory.rules,
                keptUnder,
                targets.mapNotNull { list ->
                    about?.words(list.id, list.name)?.takeIf { it.isNotEmpty() }?.let { AboutWords(list.id, list.name, it) }
                },
                containers,
                targets,
                !memory.isEmpty,
            )
        }

        val filingActions =
            FilingActions(
                stop = { id -> store.filing().changeByItself { it.stop(id) }.also { publish() } },
                accept = { store.filing().accept(it).also { publish() } },
                forget = { store.filing().forgetLearned(it).also { publish() } },
                remove = { store.filing().remove(it).also { publish() } },
                write = { words, target -> store.filing().write(words, target).also { publish() } },
                reset = {
                    store.filing().reset()
                    keptUnder = emptyList()
                    publish()
                },
                changeAbout = {
                    store.filing().changeAbout(it)
                    publish()
                    reader.launch { run() }
                },
                editAbout = { id ->
                    viewModelScope.launch {
                        editing = lists.activeLists(auth.accountScope).first().firstOrNull { it.id.toString() == id }
                    }
                },
                forgetWords = { items ->
                    store.filing().forgetKeptUnder(items)
                    keptUnder = keptUnder.filterNot { it.items == items }
                    publish()
                },
            )

        private fun publish() {
            mutable.value =
                InboxLearnedState(
                    shown = v2.isOn,
                    settings = model.settings,
                    loaded = model.isLoaded,
                    saving = saving,
                    message = model.message,
                    learnedFiling = model.learnedFiling,
                    rules = store.learnedRules(),
                    containers = containers,
                    filing = filing(),
                )
        }

        fun load() {
            if (!v2.isOn) return
            viewModelScope.launch {
                containers = store.places()
                targets = store.rulePlaces()
                keptUnder = store.keptUnder()
                publish()
                model.loadWithLearned()
                publish()
            }
        }

        fun stopEditing() {
            editing = null
        }

        fun say(
            list: ClearList,
            words: String,
        ) {
            editing = null
            viewModelScope.launch {
                extras.setPurpose(list, words, false)
                reader.launch { run() }
            }
        }

        /** The switch: the learned rules' own, else all filing by itself. [changed] runs once the server has answered. */
        fun setFiling(
            on: Boolean,
            changed: () -> Unit,
        ) {
            viewModelScope.launch {
                saving = true
                publish()
                try {
                    if (model.learnedFiling == null) model.setAutoFile(on) else model.setLearnedFiling(on)
                } finally {
                    saving = false
                    publish()
                }
                changed()
            }
        }

        fun forget(key: String) {
            store.forgetLearned(key)
            publish()
        }
    }

/** The sections over their own view model; none while V2 is off, so V1's page is unchanged. */
@Composable
internal fun inboxLearnedSections(
    /** The switch moved: the rules below say something else about themselves now. */
    changed: () -> Unit,
): List<FormSection> {
    val viewModel = pageViewModel<InboxLearnedViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    viewModel.editing?.let { list ->
        ListWordsDialog(list.name, list.purpose.orEmpty(), { viewModel.say(list, it) }, viewModel::stopEditing)
    }
    val learned = inboxLearnedSections(state, { viewModel.setFiling(it, changed) }, viewModel::forget)
    return if (state.shown) learned + filingSections(state.filing, viewModel.filingActions) else learned
}

@Composable
internal fun inboxLearnedSections(
    state: InboxLearnedState,
    setFiling: (Boolean) -> Unit,
    forget: (String) -> Unit,
): List<FormSection> {
    if (!state.shown) return emptyList()
    val context = LocalContext.current
    val own = state.learnedFiling
    val auto = stringResource(if (own == null) InboxR.string.inbox_learned_auto else InboxR.string.inbox_learned_auto_rules)
    val note =
        when {
            !state.loaded -> null
            !state.settings.autoFile -> stringResource(InboxR.string.inbox_learned_waits)
            own == false -> stringResource(InboxR.string.inbox_learned_rules_wait)
            else -> stringResource(InboxR.string.inbox_learned_files)
        }
    val sections =
        mutableListOf(
            FormSection(
                null,
                listOf { position ->
                    FormToggleRow(
                        position,
                        auto,
                        state.settings.autoFile && own != false,
                        setFiling,
                        modifier = Modifier.testTag("inbox-learned-auto"),
                        // Learned rules file nothing while filing by itself is off, so there is nothing to switch.
                        enabled =
                            state.loaded &&
                                !state.saving &&
                                state.settings.autoFileAvailable &&
                                (own == null || state.settings.autoFile),
                    )
                },
                footer = note ?: state.message,
                footerContent = {
                    Column(Modifier.testTag("inbox-learned-auto-note"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (note != null) BasicText(note, style = textStyle(AppTextStyle.FOOTNOTE, formSecondaryText()))
                        state.message?.let { BasicText(it, style = textStyle(AppTextStyle.FOOTNOTE, WarningText.color())) }
                    }
                },
            ),
        )
    if (state.rules.isNotEmpty()) {
        sections +=
            FormSection(
                stringResource(InboxR.string.inbox_learned_places),
                state.rules.map { rule -> { position: RowPosition -> PlaceRow(position, context, rule, state.containers, forget) } },
                footer = stringResource(InboxR.string.inbox_learned_kept),
                rowKeys = state.rules.map { it.key },
                styledHeader = true,
            )
    }
    return sections
}

@Composable
private fun PlaceRow(
    position: RowPosition,
    context: Context,
    rule: DestinationRule,
    containers: List<DestinationContainer>,
    forget: (String) -> Unit,
) {
    val view = LocalView.current
    val scope = InboxLearnedWords.scope(context, rule.key)
    val forgotten = stringResource(InboxR.string.inbox_learned_forgotten)
    FormRow(position, vertical = 12.dp) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(
                Modifier.semantics(mergeDescendants = true) {}.testTag("inbox-learned-place-${rule.key}"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(scope, style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold))
                BasicText(InboxLearnedWords.placeName(context, rule, containers), style = appText(15f, ClearlistTheme.colors.text))
                BasicText(InboxLearnedWords.reason(context, rule), style = appText(13f, formSecondaryText()))
            }
            RuleButton(
                stringResource(InboxR.string.inbox_learned_forget),
                destructive = true,
                enabled = true,
                tag = "inbox-learned-forget-${rule.key}",
                spoken = stringResource(InboxR.string.inbox_learned_forget_spoken, scope),
                onClick = {
                    forget(rule.key)
                    @Suppress("DEPRECATION")
                    view.announceForAccessibility(forgotten)
                },
            )
        }
    }
}

/** Learned Rules on its own, for the inbox's "What I learned" card. */
@Composable
public fun LearnedRulesPage(onBack: () -> Unit) {
    InboxRulesRoute(onBack)
}
