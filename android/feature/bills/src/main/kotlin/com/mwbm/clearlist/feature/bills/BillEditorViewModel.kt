package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.data.GrocerySplitPrepared
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** What the editor edits (iOS `BillEditorView.Mode`, ViewsBillEditorView.swift:14-19). */
public sealed interface BillEditorRequest {
    /** A new bill from a scan's or an empty draft, on [scope] (no list: a personal bill from Receipts). */
    public data class New(
        val draft: BillDraft,
        val scope: BillScope,
        /** Why the AI didn't read the scan, shown above the form. */
        val aiFallbackMessage: String? = null,
        /** A grocery split's people and what matched (M9.9): the editor then shows Who Had What and is titled Split Receipt. */
        val grocery: GrocerySplitPrepared? = null,
    ) : BillEditorRequest

    /** A saved bill, by its managers while it is open. */
    public data class Edit(
        val ref: BillRef,
    ) : BillEditorRequest
}

@Immutable
public data class BillEditorState(
    val form: BillEditorForm = BillEditorForm(),
    val loaded: Boolean = false,
    val isNew: Boolean = true,
    val listId: java.util.UUID? = null,
    val isShared: Boolean = false,
    val aiFallbackMessage: String? = null,
    /** The person whose removal asks "Remove …? Their claims become unclaimed." */
    val removal: Person.Key? = null,
    /** "Couldn't Save This Bill". */
    val errorMessage: String? = null,
    /** What a save left out (someone else's change got there first); shown once, then the editor closes. */
    val skippedNote: String? = null,
    val suggestions: List<String> = emptyList(),
    /** Set once the bill is saved: a new bill's caller dismisses; an edit's editor does. */
    val saved: BillRef? = null,
    /** A save is in flight: Save is off until it ends (iOS saves synchronously, so it can't be pressed twice). */
    val saving: Boolean = false,
    /** The server already has a split of this grocery receipt (iOS `onAlreadySplit`): the caller says "This receipt is already split.". */
    val alreadySplit: Boolean = false,
) {
    /** Save Bill is on: the form can be saved, no save is running and the bill isn't saved already. */
    val canSave: Boolean get() = form.canSave() && !saving && saved == null

    val removalName: String get() =
        form.people
            .firstOrNull { it.key == removal }
            ?.name
            .orEmpty()
}

/**
 * The bill editor's view model (iOS `BillEditorView`, ViewsBillEditorView.swift): a [BillEditorForm] and the save through the
 * bill's store. [start] fills the form (it needs the words "You" and "Member", which are strings.xml's).
 */
@HiltViewModel(assistedFactory = BillEditorViewModel.Factory::class)
public class BillEditorViewModel
    @AssistedInject
    constructor(
        @Assisted private val request: BillEditorRequest,
        private val env: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(request: BillEditorRequest): BillEditorViewModel
        }

        private val isNew = request is BillEditorRequest.New
        private val listId = (request as? BillEditorRequest.New)?.scope?.listId ?: (request as? BillEditorRequest.Edit)?.ref?.listId
        private val isShared =
            (request as? BillEditorRequest.New)?.scope?.shared ?: (request as? BillEditorRequest.Edit)?.ref?.isShared ?: false
        private val store = env.store(isShared)
        private val locale: Locale get() = Locale.getDefault()
        private val ui =
            MutableStateFlow(
                BillEditorState(
                    isNew = isNew,
                    listId = listId,
                    isShared = isShared,
                    aiFallbackMessage = (request as? BillEditorRequest.New)?.aiFallbackMessage,
                ),
            )
        private val editing = MutableStateFlow(true)
        private var started = false

        /** The changes made while a save runs, put back over each form the save lands (so typing during a save isn't lost). */
        private val pendingEdits = mutableListOf<(BillEditorForm) -> BillEditorForm>()
        private var suggesting: Job? = null

        public val state: StateFlow<BillEditorState> = ui.asStateFlow()

        init {
            // An edit's refusals (the outbox's) are explained here; a new bill has no bill to be refused on yet.
            if (!isNew) {
                viewModelScope.launch {
                    env.collectRefusals(listId, (request as BillEditorRequest.Edit).ref.id, editing) { message ->
                        ui.update { it.copy(errorMessage = message) }
                    }
                }
            }
        }

        /** Fills the form the first time the editor opens (iOS `init` for a new bill, `loadIfNeeded` for an edit). */
        public fun start(words: BillWords) {
            if (started) return
            started = true
            viewModelScope.launch {
                when (request) {
                    is BillEditorRequest.New -> {
                        // A manual bill starts in the device's currency (iOS `BillDraft(currency: CurrencyFormat.currencyCode)`).
                        val draft = request.draft.let { if (it.currency.isBlank()) it.copy(currency = env.currency) else it }
                        val grocery = request.grocery
                        if (grocery != null) {
                            // The split's own people: the device's user, the members and the guests the lines name (iOS `formPeople`).
                            val named =
                                grocery.people.map { person ->
                                    Person(Person.Key.of(person), grocery.names[person] ?: words.member)
                                }
                            ui.update {
                                it.copy(form = BillEditorForm.of(draft, named, locale, grocery.note), loaded = true)
                            }
                            refreshSuggestions(immediately = true)
                            return@launch
                        }
                        val people = mutableListOf(Person(Person.Key.Me, words.you))
                        if (request.scope.shared) {
                            val me = env.myUserId
                            for (member in env.members(request.scope.listId).first()) {
                                if (member.userId.lowercase() == me) continue
                                val name = member.displayName?.trim().orEmpty()
                                people += Person(Person.Key.Member(member.userId.lowercase()), name.ifEmpty { words.member })
                            }
                        }
                        ui.update { it.copy(form = BillEditorForm.of(draft, people, locale), loaded = true) }
                    }
                    is BillEditorRequest.Edit -> {
                        val bill = store.bill(request.ref.id)
                        if (bill != null) {
                            val members = env.members(request.ref.listId).first()
                            val named =
                                members
                                    .mapNotNull { m ->
                                        m.displayName?.takeIf { it.isNotEmpty() }?.let { m.userId to it }
                                    }.toMap()
                            val names = BillNames(named, env.myUserId, words)
                            val others =
                                members
                                    .filter { it.userId.lowercase() != names.myUserId }
                                    .map {
                                        Person(
                                            Person.Key.Member(it.userId.lowercase()),
                                            it.displayName ?: words.member,
                                            included = false,
                                        )
                                    }
                            ui.update { it.copy(form = BillEditorForm.of(bill, names, others, locale), loaded = true) }
                        } else {
                            ui.update { it.copy(loaded = true) }
                        }
                    }
                }
                refreshSuggestions(immediately = true)
            }
        }

        /** Any change to the form; an amount past the bound shows the bound it is stored as (iOS `onChange(of: form)`, :114-119). */
        public fun edit(change: (BillEditorForm) -> BillEditorForm) {
            if (ui.value.saving) pendingEdits += change
            ui.update { it.copy(form = change(it.form).clampingOversizedAmounts(locale)) }
            refreshSuggestions()
        }

        public fun addGuest(name: String) {
            edit { it.addingGuest(name).first }
        }

        /** Taking someone off asks first when they have claims on the saved bill (iOS `requestRemoval`, :422-429). */
        public fun requestRemoval(key: Person.Key) {
            val person =
                ui.value.form.people
                    .firstOrNull { it.key == key } ?: return
            if (person.participantId != null && person.hasClaims) ui.update { it.copy(removal = key) } else applyRemoval(key)
        }

        public fun confirmRemoval() {
            ui.value.removal?.let(::applyRemoval)
            ui.update { it.copy(removal = null) }
        }

        public fun cancelRemoval() {
            ui.update { it.copy(removal = null) }
        }

        private fun applyRemoval(key: Person.Key) {
            edit { form ->
                val index = form.people.indexOfFirst { it.key == key }
                when {
                    index < 0 -> form
                    form.people[index].isGuest && form.people[index].participantId == null ->
                        form.copy(people = form.people.filterIndexed { i, _ -> i != index })
                    else -> form.copy(people = form.people.mapIndexed { i, p -> if (i == index) p.copy(included = false) else p })
                }
            }
        }

        /**
         * Guest names worth offering: those on this list's other bills, or (personal) the household's (iOS `suggestions`,
         * :408-420). A read follows the last keystroke by [SUGGESTION_DEBOUNCE_MILLIS] and replaces any still waiting or running,
         * so an older read can't overwrite a newer one.
         */
        private fun refreshSuggestions(immediately: Boolean = false) {
            suggesting?.cancel()
            suggesting =
                viewModelScope.launch {
                    if (!immediately) delay(SUGGESTION_DEBOUNCE_MILLIS)
                    val form = ui.value.form
                    val taken = form.people.mapTo(HashSet()) { it.name.lowercase() }
                    val names =
                        if (isShared && listId != null) {
                            store.bills(listId).flatMap { bill -> bill.participants.filter { it.isGuest }.mapNotNull { it.name } }
                        } else {
                            env.householdNames().first()
                        }
                    val seen = HashSet<String>()
                    val suggestions =
                        names
                            .filter { it.isNotEmpty() && it.lowercase() !in taken && seen.add(it.lowercase()) }
                            .take(MAX_SUGGESTIONS)
                    ui.update { it.copy(suggestions = suggestions) }
                }
        }

        /** Save Bill: creates the bill, or applies the user's own changes to the saved one (iOS `save`, :458-479). */
        public fun save() {
            // One save at a time, and none once the bill is saved: a second tap (or one while the sheet slides away) would make
            // a second bill from the same line ids.
            val before = ui.value
            if (before.saving || before.saved != null || !before.form.canSave()) return
            ui.update { it.copy(saving = true) }
            pendingEdits.clear()
            viewModelScope.launch {
                val form = before.form
                try {
                    when (request) {
                        is BillEditorRequest.New -> {
                            val payer =
                                if (form.mode ==
                                    BillMode.ONE_PAID
                                ) {
                                    form.included.firstOrNull { it.key == form.effectivePayer }?.person
                                } else {
                                    null
                                }
                            val bill = store.create(form.draft(locale), request.scope.listId, form.billPeople, payer, form.mode)
                            ui.update { it.copy(saved = BillRef(bill.id, request.scope.listId, request.scope.shared)) }
                        }
                        is BillEditorRequest.Edit -> {
                            val outcome =
                                form.save(store, request.ref.id, locale) { landed ->
                                    // What was typed since the save began goes back over the form the step landed.
                                    ui.update {
                                        it.copy(
                                            form = pendingEdits.fold(landed) { f, change -> change(f) }.clampingOversizedAmounts(locale),
                                        )
                                    }
                                }
                            ui.update {
                                it.copy(
                                    saved = request.ref,
                                    skippedNote =
                                        outcome.skipped.joinToString("\n").takeIf { note ->
                                            note.isNotEmpty()
                                        },
                                )
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: BillStoreError.AlreadySplit) {
                    // A grocery split's caller explains it (iOS `catch BillStoreError.alreadySplit where onAlreadySplit != nil`).
                    if ((request as? BillEditorRequest.New)?.grocery != null) {
                        ui.update { it.copy(alreadySplit = true) }
                    } else {
                        ui.update { it.copy(errorMessage = BillStoreError.AlreadySplit().message) }
                    }
                } catch (error: Exception) {
                    ui.update { it.copy(errorMessage = error.message ?: error.toString()) }
                } finally {
                    ui.update { it.copy(saving = false) }
                    pendingEdits.clear()
                }
            }
        }

        public fun dismissError() {
            ui.update { it.copy(errorMessage = null) }
        }

        public fun dismissSkippedNote() {
            ui.update { it.copy(skippedNote = null) }
        }

        /** The caller took "already split". */
        public fun alreadySplitHandled() {
            ui.update { it.copy(alreadySplit = false) }
        }

        /** The caller took the saved bill. */
        public fun savedHandled() {
            ui.update { it.copy(saved = null) }
        }

        private companion object {
            const val MAX_SUGGESTIONS = 6
            const val SUGGESTION_DEBOUNCE_MILLIS = 250L
        }
    }
