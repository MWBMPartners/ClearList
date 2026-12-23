package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formSections
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.RecurrenceDates
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.core.model.RecurringInterval
import com.mwbm.clearlist.core.network.ErrorText
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

// Recurring bills (holiday plan M8, docs/plans/designs/M8-balances.md §7, §9.7): rent or a bill a shared list splits the same way
// every time. The template is the server's; whichever owner's or editor's phone is next online makes each bill on its date. Reached
// from the bills screen's More menu. iOS: ViewsRecurringBillsView.swift.

@Immutable
public data class RecurringBillsState(
    val templates: List<RecurrenceSnapshot> = emptyList(),
    /** Owners and editors of a shared list on an M8 server may add one. */
    val canCreate: Boolean = false,
    val loaded: Boolean = false,
)

/** The template list's view model (iOS `RecurringBillsView`, ViewsRecurringBillsView.swift:12-110). */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = RecurringBillsViewModel.Factory::class)
public class RecurringBillsViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        private val env: BalancesEnvironment,
        private val bills: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): RecurringBillsViewModel
        }

        private val error = MutableStateFlow<String?>(null)
        private val editing = MutableStateFlow(false)

        public val state: StateFlow<RecurringBillsState> =
            combine(env.recurrences(listId), env.balancesAvailable) { held, _ -> held }
                .mapLatest { RecurringBillsState(it, env.canCreateRecurrence(listId), true) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, RecurringBillsState())

        /** A refusal arrives as an alert, unless the editor is up and shows it itself (iOS `billRefusals(enabled: editing == nil)`). */
        public val errorMessage: StateFlow<String?> = error.asStateFlow()

        init {
            viewModelScope.launch { bills.collectRefusals(listId, null, editing.map { !it }) { message -> error.value = message } }
        }

        public fun shown() {
            env.open(listOf(listId))
        }

        public fun setEditing(up: Boolean) {
            editing.value = up
        }

        public fun dismissError() {
            error.value = null
        }
    }

/** The Recurring Bills list over [listId]'s bills, with a back button to them (iOS pushes it from the bills screen). */
@Composable
internal fun RecurringBillsPage(
    listId: UUID,
    onBack: () -> Unit,
) {
    val owner = rememberBillShowing()
    val viewModel =
        hiltViewModel<RecurringBillsViewModel, RecurringBillsViewModel.Factory>(owner, key = "recurring") { it.create(listId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val error by viewModel.errorMessage.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { viewModel.shown() }
    LaunchedEffect(editing) { viewModel.setEditing(editing != null) }
    RecurringBillsContent(
        state,
        error,
        onBack,
        onAdd = { editing = NEW },
        onOpen = { editing = it.id.toString() },
        onDismissError = viewModel::dismissError,
    )
    editing?.let { id ->
        val template = state.templates.firstOrNull { it.id.toString() == id }
        if (id == NEW || template != null) {
            RecurringBillEditorSheet(listId, template, onDismiss = { editing = null })
        }
    }
}

private const val NEW = "new"

@Composable
internal fun RecurringBillsContent(
    state: RecurringBillsState,
    errorMessage: String?,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpen: (RecurrenceSnapshot) -> Unit,
    onDismissError: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(colors.canvas)) {
            SheetBar(
                stringResource(R.string.recurring_title),
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = { BarIconButton("chevron.left", stringResource(R.string.bills_title), onBack) },
                trailing = {
                    if (state.canCreate) {
                        BarIconButton("plus", stringResource(R.string.recurring_add), onAdd, Modifier.testTag(BalanceTags.RECURRING_ADD))
                    }
                },
            )
            if (state.loaded && state.templates.isEmpty()) {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp)
                        .testTag(BalanceTags.RECURRING_EMPTY),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BillSymbol("repeat", 40f, colors.textSecondary)
                    BasicText(
                        stringResource(R.string.recurring_empty_title),
                        Modifier.padding(top = 12.dp),
                        style = billText(AppTextStyle.TITLE3, colors.text, FontWeight.SemiBold),
                    )
                    BasicText(
                        stringResource(R.string.recurring_empty_message),
                        Modifier.padding(top = 4.dp),
                        style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary).copy(textAlign = TextAlign.Center),
                    )
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding =
                        androidx.compose.foundation.layout
                            .PaddingValues(16.dp),
                ) {
                    items(state.templates, key = { it.id }) { template -> TemplateRow(template, onOpen) }
                }
            }
            NavigationBarClearance()
        }
        errorMessage?.let { message ->
            Prompt(
                stringResource(R.string.recurring_error_title),
                onDismiss = onDismissError,
                buttons = { PromptButton(stringResource(R.string.bill_ok), onDismissError, bold = true) },
            ) { PromptMessage(message) }
        }
    }
}

@Composable
private fun TemplateRow(
    template: RecurrenceSnapshot,
    onOpen: (RecurrenceSnapshot) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalLocale.current.platformLocale
    val interval = RecurringInterval.fromRaw(template.repeats)?.displayName ?: template.repeats
    val amount = MinorUnits.text(template.amountMinor, template.currency, locale)
    val second =
        if (template.paused) {
            stringResource(R.string.recurring_row_paused, amount, interval)
        } else {
            stringResource(R.string.recurring_row, amount, interval, BillDates.text(template.nextDue, locale) ?: template.nextDue)
        }
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(BalanceTags.recurringRow(template.name))
            .background(colors.surface, RoundedCornerShape(ClearlistTheme.metrics.cardRadius))
            .clickable(role = Role.Button) { onOpen(template) }
            .clearAndSetSemantics { contentDescription = "${template.name}, $second" }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(template.name, style = billText(AppTextStyle.BODY, colors.text, FontWeight.SemiBold))
            BasicText(second, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary))
        }
        BillSymbol("chevron.forward", 13f, colors.textTertiary)
    }
}

// The editor (iOS `RecurringBillEditor`, :112-334)

/** Which template the editor shows: a new one on [listId], or the saved one. */
public data class RecurringEditorRequest(
    val listId: UUID,
    val template: RecurrenceSnapshot?,
)

@Immutable
public data class RecurringEditorState(
    val form: ExpenseForm? = null,
    val repeats: String = RecurringInterval.MONTHLY.raw,
    val paused: Boolean = false,
    val canEdit: Boolean = false,
    val isNew: Boolean = true,
    val problems: List<RecurrenceDraft.Problem> = listOf(RecurrenceDraft.Problem.AMOUNT),
    val showDelete: Boolean = false,
    val errorMessage: String? = null,
    val done: Boolean = false,
)

/** The recurring-bill editor's view model: a form, a schedule and the save, pause and delete through the shared bills. */
@HiltViewModel(assistedFactory = RecurringEditorViewModel.Factory::class)
public class RecurringEditorViewModel
    @AssistedInject
    constructor(
        @Assisted private val request: RecurringEditorRequest,
        private val env: BalancesEnvironment,
        private val bills: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(request: RecurringEditorRequest): RecurringEditorViewModel
        }

        private val mutable = MutableStateFlow(RecurringEditorState(isNew = request.template == null))
        public val state: StateFlow<RecurringEditorState> = mutable.asStateFlow()
        private var started = false

        /** The device's date, "yyyy-MM-dd" (a template's first date window is measured from it). */
        public fun today(): String = RecurrenceDates.today(env.now())

        /** The editor appeared: the form is made from the list's members, then the template is read into it (iOS `load`). */
        public fun start(
            words: BillWords,
            locale: Locale = Locale.getDefault(),
        ) {
            if (started) return
            started = true
            viewModelScope.launch {
                val template = request.template
                val members = bills.members(request.listId).first()
                val me = env.myUserId
                val people = mutableListOf(ExpenseForm.Person(BillPerson.Me, words.you))
                for (member in members) {
                    if (member.userId.lowercase() == me) continue
                    people +=
                        ExpenseForm.Person(
                            BillPerson.Member(member.userId.lowercase()),
                            member.displayName
                                ?.trim()
                                .orEmpty()
                                .ifEmpty { words.member },
                        )
                }
                var form = ExpenseForm(currency = env.homeCurrency, date = today(), people = people, locale = locale)
                var repeats = RecurringInterval.MONTHLY.raw
                var paused = false
                if (template != null) {
                    val draft = RecurrenceDraft.of(template)

                    fun person(value: BillPerson): BillPerson =
                        if (value is BillPerson.Member &&
                            value.userId == me
                        ) {
                            BillPerson.Me
                        } else {
                            value
                        }
                    form =
                        form.copy(
                            name = draft.name,
                            amountText =
                                com.mwbm.clearlist.core.featureslogic.PaymentLinks
                                    .amountText(draft.amountMinor, draft.currency),
                            currency = draft.currency,
                            date = draft.anchorDate,
                            people = form.people.map { it.copy(included = false) },
                        )
                    repeats = draft.repeats
                    paused = draft.paused
                    for ((offset, entry) in draft.people.withIndex()) {
                        val key = person(entry)
                        if (form.people.none { it.key == key } && key is BillPerson.Guest) form = form.addingGuest(key.name).first
                        val index = form.people.indexOfFirst { it.key == key }
                        if (index >= 0) {
                            val shares = (draft.weights?.get(offset) ?: 1L).coerceIn(1L, QuickExpense.MAX_SHARES)
                            form =
                                form.copy(
                                    people =
                                        form.people.mapIndexed { i, p ->
                                            if (i ==
                                                index
                                            ) {
                                                p.copy(included = true, shares = shares)
                                            } else {
                                                p
                                            }
                                        },
                                )
                        }
                    }
                    if (draft.weights != null && draft.weights!!.toSet().size > 1) form = form.copy(byShares = true)
                    draft.payer?.let { form = form.copy(payer = person(it)) }
                }
                val canEdit = template?.let { env.canManage(it) } ?: env.canCreateRecurrence(request.listId)
                mutable.update { recompute(it.copy(form = form, repeats = repeats, paused = paused, canEdit = canEdit)) }
            }
        }

        private fun draft(current: RecurringEditorState): RecurrenceDraft? {
            val form = current.form ?: return null
            val amount = form.amountMinor ?: return null
            val split = form.included
            return RecurrenceDraft(
                name = form.name,
                amountMinor = amount,
                currency = form.currency,
                repeats = current.repeats,
                anchorDate = form.date,
                payer = form.effectivePayer,
                people = split.map { it.key },
                weights = if (form.byShares) split.map { it.shares } else null,
                paused = current.paused,
            )
        }

        /** An edit that keeps the schedule keeps the first date, however long ago (only a new schedule needs a recent one). */
        private fun recompute(current: RecurringEditorState): RecurringEditorState =
            current.copy(
                problems = draft(current)?.validate(today(), request.template) ?: listOf(RecurrenceDraft.Problem.AMOUNT),
            )

        public fun edit(change: (ExpenseForm) -> ExpenseForm) {
            mutable.update { current ->
                if (!current.canEdit) {
                    current
                } else {
                    current.form?.let { recompute(current.copy(form = change(it))) }
                        ?: current
                }
            }
        }

        public fun setRepeats(value: String) {
            mutable.update { if (it.canEdit) recompute(it.copy(repeats = value)) else it }
        }

        public fun setPaused(value: Boolean) {
            mutable.update { if (it.canEdit) recompute(it.copy(paused = value)) else it }
        }

        public fun addGuest(name: String) {
            edit { it.addingGuest(name).first }
        }

        public fun askDelete(show: Boolean) {
            mutable.update { it.copy(showDelete = show) }
        }

        public fun save() {
            val current = mutable.value
            val draft = draft(current) ?: return
            if (!current.canEdit || current.problems.isNotEmpty()) return
            run {
                val template = request.template
                if (template != null) env.updateRecurrence(draft, template.id) else env.createRecurrence(draft, request.listId)
            }
        }

        public fun delete() {
            val template = request.template ?: return
            mutable.update { it.copy(showDelete = false) }
            run { env.deleteRecurrence(template.id) }
        }

        private fun run(work: suspend () -> Unit) {
            viewModelScope.launch {
                try {
                    work()
                    mutable.update { it.copy(done = true) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    mutable.update { it.copy(errorMessage = ErrorText.message(failure)) }
                }
            }
        }

        public fun dismissError() {
            mutable.update { it.copy(errorMessage = null) }
        }
    }

internal class RecurringEditorActions(
    val edit: (((ExpenseForm) -> ExpenseForm)) -> Unit = {},
    val setRepeats: (String) -> Unit = {},
    val setPaused: (Boolean) -> Unit = {},
    val addGuest: (String) -> Unit = {},
    val askDelete: (Boolean) -> Unit = {},
    val save: () -> Unit = {},
    val delete: () -> Unit = {},
    val dismissError: () -> Unit = {},
)

/** The recurring-bill editor as a sheet over the template list. */
@Composable
internal fun RecurringBillEditorSheet(
    listId: UUID,
    template: RecurrenceSnapshot?,
    onDismiss: () -> Unit,
) {
    val owner = rememberBillShowing()
    val viewModel =
        hiltViewModel<RecurringEditorViewModel, RecurringEditorViewModel.Factory>(owner, key = "recurring-editor") {
            it.create(RecurringEditorRequest(listId, template))
        }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sentences = rememberBillSentences()
    val locale = LocalLocale.current.platformLocale
    LaunchedEffect(Unit) { viewModel.start(sentences.words, locale) }
    BillSheet(onDismiss) { close ->
        LaunchedEffect(state.done) { if (state.done) close() }
        RecurringEditorPage(
            state,
            RecurringEditorActions(
                viewModel::edit,
                viewModel::setRepeats,
                viewModel::setPaused,
                viewModel::addGuest,
                viewModel::askDelete,
                viewModel::save,
                viewModel::delete,
                viewModel::dismissError,
            ),
            viewModel.today(),
            onCancel = close,
        )
    }
}

@Composable
internal fun RecurringEditorPage(
    state: RecurringEditorState,
    actions: RecurringEditorActions,
    today: String,
    onCancel: () -> Unit,
    initialAddGuest: Boolean = false,
) {
    var addingGuest by rememberSaveable { mutableStateOf(initialAddGuest) }
    var guestName by rememberSaveable { mutableStateOf("") }
    val form = state.form
    val colors = ClearlistTheme.colors
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(if (state.isNew) R.string.recurring_new else R.string.recurring_edit),
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = { SheetButton(stringResource(R.string.bill_cancel), barButtonText(), onClick = onCancel) },
                trailing = {
                    if (state.canEdit) {
                        val on = state.problems.isEmpty()
                        SheetButton(
                            stringResource(R.string.expense_save),
                            barButtonText(semibold = true).let { if (on) it else it.copy(color = formSecondaryText()) },
                            Modifier.testTag(BalanceTags.RECURRING_SAVE),
                            enabled = on,
                            onClick = actions.save,
                        )
                    }
                },
            )
            if (form != null) {
                val todayDay = BillDates.date(today) ?: LocalDate.now()
                val own = BillDates.date(form.date) ?: todayDay
                val low = todayDay.plusDays(RecurrenceDraft.EARLIEST_DAYS.toLong())
                val high = todayDay.plusDays(RecurrenceDraft.LATEST_DAYS.toLong())
                val sections =
                    buildList {
                        add(
                            detailsSection(
                                form,
                                RecurringTags,
                                stringResource(R.string.recurring_name_placeholder),
                                stringResource(R.string.recurring_name),
                                stringResource(R.string.recurring_first),
                                minOf(low, own)..maxOf(high, own),
                                actions.edit,
                                problems =
                                    FieldProblems(
                                        name = RecurrenceDraft.Problem.NAME in state.problems,
                                        amount = RecurrenceDraft.Problem.AMOUNT in state.problems,
                                    ),
                            ) {
                                // Repeats sits between the currency and the first bill's date (iOS :171-175).
                                add { position ->
                                    var menu by remember { mutableStateOf(false) }
                                    FormRow(
                                        position,
                                        Modifier.testTag(BalanceTags.RECURRING_REPEATS).clickable(role = Role.DropdownList) {
                                            menu =
                                                true
                                        },
                                    ) {
                                        BasicText(
                                            stringResource(R.string.recurring_repeats),
                                            Modifier.weight(1f),
                                            style = formBody(colors.text),
                                        )
                                        BasicText(
                                            RecurringInterval.fromRaw(state.repeats)?.displayName ?: state.repeats,
                                            style = formBody(colors.accent),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        BillSymbol("chevron.up.chevron.down", 14f, colors.accent)
                                        ContextMenu(
                                            expanded = menu,
                                            onDismiss = { menu = false },
                                            entries =
                                                RecurringInterval.entries.map { interval ->
                                                    MenuEntry(
                                                        interval.displayName,
                                                        null,
                                                        checked = interval.raw == state.repeats,
                                                    ) { actions.setRepeats(interval.raw) }
                                                },
                                        )
                                    }
                                }
                            },
                        )
                        add(payerSection(form, BalanceTags.RECURRING_PAYER, actions.edit))
                        add(
                            splitSection(
                                form,
                                RecurringTags,
                                null,
                                stringResource(R.string.recurring_footer),
                                actions.edit,
                            ) { addingGuest = true },
                        )
                        if (!state.isNew && state.canEdit) {
                            add(
                                FormSection(
                                    null,
                                    listOf(
                                        { position ->
                                            FormToggleRow(
                                                position,
                                                stringResource(R.string.recurring_pause),
                                                state.paused,
                                                actions.setPaused,
                                                Modifier.testTag(BalanceTags.RECURRING_PAUSED),
                                            )
                                        },
                                        { position ->
                                            FormRow(
                                                position,
                                                Modifier
                                                    .testTag(
                                                        BalanceTags.RECURRING_DELETE,
                                                    ).clickable(role = Role.Button) { actions.askDelete(true) },
                                            ) {
                                                BasicText(
                                                    stringResource(R.string.recurring_delete_button),
                                                    style = formBody(ClearlistTheme.tokens.system.red),
                                                )
                                            }
                                        },
                                    ),
                                ),
                            )
                        }
                    }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding()) {
                    formSections(sections)
                    item(key = "end") { Spacer(Modifier.height(32.dp)) }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            NavigationBarClearance()
        }
        if (addingGuest) {
            AddGuestPrompt(
                guestName,
                { guestName = it },
                onAdd = {
                    actions.addGuest(guestName)
                    addingGuest = false
                    guestName = ""
                },
                onCancel = {
                    addingGuest = false
                    guestName = ""
                },
            )
        }
        if (state.showDelete) {
            Prompt(
                stringResource(R.string.recurring_delete_title),
                onDismiss = { actions.askDelete(false) },
                buttons = {
                    PromptButton(stringResource(R.string.bill_cancel), { actions.askDelete(false) }, bold = true)
                    PromptButton(stringResource(R.string.recurring_delete), actions.delete, color = ClearlistTheme.tokens.system.red)
                },
            ) { PromptMessage(stringResource(R.string.recurring_delete_message)) }
        }
        state.errorMessage?.let { message ->
            Prompt(
                stringResource(R.string.recurring_save_failed),
                onDismiss = actions.dismissError,
                buttons = { PromptButton(stringResource(R.string.bill_ok), actions.dismissError, bold = true) },
            ) { PromptMessage(message) }
        }
    }
}
