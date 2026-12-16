package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.PromptTextField
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formSections
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.RecurrenceDates
import com.mwbm.clearlist.core.network.ErrorText
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

// Add Expense (holiday plan M8, docs/plans/designs/M8-balances.md §9.5): "I paid £40 for the taxi, split between Sam, Alex and me".
// An expense is a bill, not a settlement: it's saved closed, so nobody picks anything and nobody has to confirm it. iOS:
// ViewsQuickExpenseSheet.swift.

/** Where an expense goes, or which one is edited (iOS `QuickExpenseSheet(list:editing:)`). */
public data class QuickExpenseRequest(
    /** The list it goes on (null: a personal expense that belongs to no list). */
    val listId: UUID?,
    val shared: Boolean,
    /** A saved expense being edited (managers). */
    val editing: BillRef? = null,
)

@Immutable
public data class QuickExpenseState(
    val form: ExpenseForm? = null,
    /** The id the saved bill would have (an edit's own), for the preview's tie-breaks. */
    val billId: UUID = UUID.randomUUID(),
    val isEditing: Boolean = false,
    val errorMessage: String? = null,
    val saved: Boolean = false,
) {
    val problems: List<QuickExpense.Problem> get() = form?.problems() ?: listOf(QuickExpense.Problem.AMOUNT)

    /** Save is on: the form is valid and nothing was saved yet. */
    val canSave: Boolean get() = form != null && problems.isEmpty() && !saved
}

/** Add Expense's view model (iOS `QuickExpenseSheet`, ViewsQuickExpenseSheet.swift:12-215). */
@HiltViewModel(assistedFactory = QuickExpenseViewModel.Factory::class)
public class QuickExpenseViewModel
    @AssistedInject
    constructor(
        @Assisted private val request: QuickExpenseRequest,
        private val env: BalancesEnvironment,
        private val bills: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(request: QuickExpenseRequest): QuickExpenseViewModel
        }

        private val mutable =
            MutableStateFlow(
                QuickExpenseState(
                    billId = request.editing?.id ?: UUID.randomUUID(),
                    isEditing =
                        request.editing != null,
                ),
            )
        public val state: StateFlow<QuickExpenseState> = mutable.asStateFlow()
        private var started = false

        /** A save is on its way: a second tap before it lands saves nothing more (iOS saves synchronously). */
        private var saving = false

        /** The sheet appeared: its form is made from the scope's members, or from the saved expense (iOS `loadIfNeeded`). */
        public fun start(
            words: BillWords,
            locale: Locale = Locale.getDefault(),
        ) {
            if (started) return
            started = true
            viewModelScope.launch {
                val shared = request.editing?.isShared ?: request.shared
                val listId = request.editing?.listId ?: request.listId
                val members = if (shared) bills.members(listId).first() else emptyList()
                val others = people(words, shared, members)
                val today = RecurrenceDates.today()
                val editing = request.editing
                if (editing == null) {
                    // A new expense starts in the currency of the scope's newest bill.
                    val newest =
                        listId?.let {
                            env
                                .store(shared)
                                .bills(it)
                                .firstOrNull()
                                ?.currency
                        }
                    mutable.update {
                        it.copy(form = ExpenseForm(currency = newest ?: env.homeCurrency, date = today, people = others, locale = locale))
                    }
                    return@launch
                }
                val bill = env.store(editing.isShared).bill(editing.id) ?: return@launch
                val names =
                    BillNames(
                        members.mapNotNull { m -> m.displayName?.takeIf { it.isNotEmpty() }?.let { m.userId.lowercase() to it } }.toMap(),
                        env.myUserId,
                        words,
                    )
                val rest = others.map { it.copy(included = false) }
                mutable.update { it.copy(form = ExpenseForm.editing(bill, names, rest, today, locale)) }
            }
        }

        /** You first, then a shared list's other members (a stop's are its trip's; iOS `people(of:)`). */
        private fun people(
            words: BillWords,
            shared: Boolean,
            members: List<com.mwbm.clearlist.core.network.ListShareMember>,
        ): List<ExpenseForm.Person> {
            val people = mutableListOf(ExpenseForm.Person(BillPerson.Me, words.you))
            if (!shared) return people
            val me = env.myUserId
            for (member in members) {
                if (member.userId.lowercase() == me) continue
                val name = member.displayName?.trim().orEmpty()
                people += ExpenseForm.Person(BillPerson.Member(member.userId.lowercase()), name.ifEmpty { words.member })
            }
            return people
        }

        public fun edit(change: (ExpenseForm) -> ExpenseForm) {
            mutable.update { current -> current.form?.let { current.copy(form = change(it)) } ?: current }
        }

        public fun addGuest(name: String) {
            edit { it.addingGuest(name).first }
        }

        /** Save: a new expense through the scope's store, or an edit through the bill's own. */
        public fun save() {
            val current = mutable.value
            val form = current.form ?: return
            val expense = form.expense() ?: return
            if (current.saved || saving || !current.canSave) return
            saving = true
            viewModelScope.launch {
                try {
                    val editing = request.editing
                    if (editing != null) {
                        env.store(editing.isShared).updateExpense(expense, editing.id)
                    } else {
                        // Saved under the bill id its pennies were previewed with (§9.5; iOS `save`).
                        env.store(request.shared).createExpense(expense.copy(billId = current.billId), request.listId)
                    }
                    mutable.update { it.copy(saved = true) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    mutable.update { it.copy(errorMessage = ErrorText.message(failure)) }
                } finally {
                    saving = false
                }
            }
        }

        public fun dismissError() {
            mutable.update { it.copy(errorMessage = null) }
        }
    }

/** What Add Expense's page does. */
internal class QuickExpenseActions(
    val edit: (((ExpenseForm) -> ExpenseForm)) -> Unit = {},
    val addGuest: (String) -> Unit = {},
    val save: () -> Unit = {},
    val dismissError: () -> Unit = {},
)

/** Add Expense or Edit Expense as a sheet (iOS `NavigationStack { QuickExpenseSheet(...) }`). */
@Composable
public fun QuickExpenseSheet(
    request: QuickExpenseRequest,
    onDismiss: () -> Unit,
    onSaved: () -> Unit = {},
) {
    val owner = rememberBillShowing()
    val viewModel =
        hiltViewModel<QuickExpenseViewModel, QuickExpenseViewModel.Factory>(owner, key = "expense") { it.create(request) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sentences = rememberBillSentences()
    val locale = LocalLocale.current.platformLocale
    LaunchedEffect(Unit) { viewModel.start(sentences.words, locale) }
    val saved by rememberUpdatedState(onSaved)
    BillSheet(onDismiss) { close ->
        LaunchedEffect(state.saved) {
            if (state.saved) {
                saved()
                close()
            }
        }
        QuickExpensePage(
            state,
            QuickExpenseActions(viewModel::edit, viewModel::addGuest, viewModel::save, viewModel::dismissError),
            onCancel = close,
        )
    }
}

@Composable
internal fun QuickExpensePage(
    state: QuickExpenseState,
    actions: QuickExpenseActions,
    onCancel: () -> Unit,
    initialAddGuest: Boolean = false,
) {
    var addingGuest by rememberSaveable { mutableStateOf(initialAddGuest) }
    var guestName by rememberSaveable { mutableStateOf("") }
    // A new expense starts in its name, once (not again as the name scrolls back into view); editing focuses nothing.
    var startedInName by rememberSaveable { mutableStateOf(false) }
    val form = state.form
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(if (state.isEditing) R.string.expense_edit else R.string.expense_new),
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = {
                    SheetButton(
                        stringResource(R.string.bill_cancel),
                        barButtonText(),
                        Modifier.testTag(BalanceTags.EXPENSE_CANCEL),
                        onClick = onCancel,
                    )
                },
                trailing = {
                    SheetButton(
                        stringResource(R.string.expense_save),
                        barButtonText(semibold = true).let { if (state.canSave) it else it.copy(color = formSecondaryText()) },
                        Modifier.testTag(BalanceTags.EXPENSE_SAVE),
                        enabled = state.canSave,
                        onClick = actions.save,
                    )
                },
            )
            if (form != null) {
                val amounts = form.amounts(state.billId)
                val sections =
                    listOf(
                        detailsSection(
                            form,
                            ExpenseTags,
                            stringResource(R.string.expense_name),
                            null,
                            stringResource(R.string.bill_date),
                            BillDates.EARLIEST..LocalDate.of(9999, 12, 31),
                            actions.edit,
                            NameToAmount(!state.isEditing && !startedInName) { startedInName = true },
                            FieldProblems(
                                name = QuickExpense.Problem.NAME in state.problems,
                                amount = QuickExpense.Problem.AMOUNT in state.problems,
                            ),
                        ),
                        payerSection(form, BalanceTags.EXPENSE_PAYER, actions.edit),
                        splitSection(
                            form,
                            ExpenseTags,
                            amounts,
                            form.footer { person -> form.people.firstOrNull { it.key == person }?.name ?: "Member" },
                            actions.edit,
                        ) { addingGuest = true },
                    )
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
        state.errorMessage?.let { message ->
            Prompt(
                stringResource(R.string.expense_save_failed),
                onDismiss = actions.dismissError,
                buttons = { PromptButton(stringResource(R.string.bill_ok), actions.dismissError, bold = true) },
            ) { PromptMessage(message) }
        }
    }
}

/** "Add Guest" with a name field (iOS `.alert("Add Guest")`). */
@Composable
internal fun AddGuestPrompt(
    name: String,
    onName: (String) -> Unit,
    onAdd: () -> Unit,
    onCancel: () -> Unit,
) {
    Prompt(
        stringResource(R.string.bill_add_guest),
        onDismiss = onCancel,
        buttons = {
            PromptButton(stringResource(R.string.bill_cancel), onCancel)
            PromptButton(stringResource(R.string.bill_guest_add), onAdd, bold = true)
        },
    ) { PromptTextField(name, onName, stringResource(R.string.bill_guest_name), onDone = onAdd) }
}
