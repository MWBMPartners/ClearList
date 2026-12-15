package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.feature.listdetail.BillListName
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Whose bills the list shows (iOS `BillsListView.Scope`, ViewsBillsListView.swift:13-21). */
public sealed interface BillsScope {
    /** The bills of one list (a sheet), or of no list. */
    public data class OfList(
        val scope: BillScope,
    ) : BillsScope

    /**
     * A trip screen's bills (seams review S1; iOS `BillsListView.Scope.trip`): [lists] are the node's scope, the node first
     * (`TripBills.scope`); a section per list that has bills when there's more than one. New bills go on [scope]'s list, the node.
     */
    public data class OfTrip(
        val scope: BillScope,
        val lists: List<BillListName>,
    ) : BillsScope

    /** Every personal bill (pushed from Receipts). */
    public data object Personal : BillsScope
}

/** One row of the bills list: the bill, where the device's user stands on it, and whether they manage it. */
@Immutable
public data class BillRow(
    val bill: BillSnapshot,
    val ref: BillRef,
    val me: UUID?,
    val manages: Boolean,
)

/** One list's bills under its name (iOS `TripBills.Section`, headed by `Text(section.list.name)`). */
@Immutable
public data class BillsSection(
    val listId: UUID,
    val title: String,
    val rows: List<BillRow>,
)

@Immutable
public data class BillsListState(
    val rows: List<BillRow> = emptyList(),
    /** A trip screen over more than one list: its lists that have bills, in the scope's order; empty otherwise. */
    val sections: List<BillsSection> = emptyList(),
    val members: Map<String, String> = emptyMap(),
    val myUserId: String? = null,
    /** Owners and editors start bills on a shared list; on a personal list everyone can. */
    val canCreate: Boolean = false,
    val errorMessage: String? = null,
    val loaded: Boolean = false,
)

/** The bills list's view model (iOS `BillsListView`, ViewsBillsListView.swift:23-275). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = BillsListViewModel.Factory::class)
public class BillsListViewModel
    @AssistedInject
    constructor(
        @Assisted private val scope: BillsScope,
        private val env: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(scope: BillsScope): BillsListViewModel
        }

        private val tripLists = (scope as? BillsScope.OfTrip)?.lists.orEmpty().distinctBy { it.id }
        private val listScope = (scope as? BillsScope.OfList)?.scope ?: (scope as? BillsScope.OfTrip)?.scope
        private val isShared = listScope?.shared == true
        private val store = env.store(isShared)
        private val error = MutableStateFlow<String?>(null)
        private val showing = MutableStateFlow(true)
        private val screenOver = MutableStateFlow(false)
        private val refusalsShown = combine(showing, screenOver) { up, over -> up && !over }
        private var pulled = false

        /** Each list's bills, in the scope's order (a plain list is its own one). */
        private val billsByList: Flow<List<Pair<UUID?, List<BillSnapshot>>>> =
            when (scope) {
                is BillsScope.OfList ->
                    (scope.scope.listId?.let { store.observeBills(it) } ?: env.allPersonalBills()).map { listOf(scope.scope.listId to it) }
                is BillsScope.OfTrip ->
                    if (tripLists.isEmpty()) {
                        scope.scope.listId?.let { id -> store.observeBills(id).map { listOf(id to it) } } ?: flowOf(emptyList())
                    } else {
                        combine(tripLists.map { list -> store.observeBills(list.id).map { list.id to it } }) { it.toList() }
                    }
                BillsScope.Personal -> env.allPersonalBills().map { listOf(null to it) }
            }

        public val state: StateFlow<BillsListState> =
            combine(billsByList, env.members(listScope?.listId), error) { bills, members, error -> Triple(bills, members, error) }
                .mapLatest { (byList, members, error) ->
                    suspend fun row(bill: BillSnapshot) =
                        BillRow(bill, BillRef(bill.id, bill.listId, isShared), store.myParticipantId(bill), store.canManage(bill))
                    val names = tripLists.associate { it.id to it.name }
                    // A trip screen over more than one list shows a section per list that has bills (iOS `sections`).
                    val sections =
                        if (tripLists.size > 1) {
                            byList.mapNotNull { (id, held) ->
                                if (id == null || held.isEmpty()) null else BillsSection(id, names.getValue(id), held.map { row(it) })
                            }
                        } else {
                            emptyList()
                        }
                    BillsListState(
                        rows = byList.flatMap { (_, held) -> held.map { row(it) } },
                        sections = sections,
                        members = members.mapNotNull { m -> m.displayName?.takeIf { it.isNotEmpty() }?.let { m.userId to it } }.toMap(),
                        myUserId = env.myUserId,
                        canCreate = listScope?.let { env.canCreate(it) } ?: true,
                        errorMessage = error,
                        loaded = true,
                    )
                }.stateIn(viewModelScope, SharingStarted.Eagerly, BillsListState(myUserId = env.myUserId))

        init {
            // Refusals of changes made from here (a swipe-delete), or that arrive while the list is showing (iOS :140-145).
            viewModelScope.launch { env.collectRefusals(listScope?.listId, null, refusalsShown) { message -> error.value = message } }
        }

        /** The screen appeared: a shared list's bills are pulled, once per showing. */
        public fun shown() {
            if (pulled) return
            pulled = true
            if (!isShared) return
            if (tripLists.isEmpty()) listScope?.listId?.let { env.open(it) } else env.open(tripLists.map { it.id })
        }

        /** A screen over this one (a bill, the editor, the scanner) explains refusals itself (iOS `enabled:`). */
        public fun setScreenOver(over: Boolean) {
            screenOver.value = over
        }

        /** The screen is up (true) or gone (false): a gone screen leaves refusals for the next one (iOS keeps `lastError`). */
        public fun setShowing(up: Boolean) {
            showing.value = up
        }

        public fun delete(bill: UUID) {
            viewModelScope.launch {
                try {
                    store.delete(bill)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error.update { ErrorText.message(failure) }
                }
            }
        }

        public fun dismissError() {
            error.value = null
        }
    }
