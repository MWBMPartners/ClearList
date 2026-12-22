package com.mwbm.clearlist.feature.shopping

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.featureslogic.CombineShopping
import com.mwbm.clearlist.core.featureslogic.SameItem
import com.mwbm.clearlist.core.featureslogic.ShoppingChoice
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.util.UUID

/** What the Start Shopping sheet draws (iOS `CombineShoppingSheet`). */
public data class StartShoppingState(
    /** False until the list has been read once. */
    val loaded: Boolean,
    /** The list Start Shopping was tapped on (iOS `primaryList`), with its items; null once it has gone. */
    val list: ClearList?,
    val items: List<ListItem>,
    /** The list was deleted, left or never here: the sheet closes. */
    val isGone: Boolean,
    /** "Combine With" (iOS `combinableLists`): the other grocery lists this user can edit with something to get. */
    val combinable: List<ShoppingChoice> = emptyList(),
    /** The lists ticked (iOS `selectedIDs`): the current list always, and any chosen under Combine With. */
    val selectedIds: Set<UUID> = emptySet(),
    /** Every list's items, so an item in two chosen lists is counted once ([SameItem]). */
    val everyItem: Map<ListKey, List<ListItem>> = emptyMap(),
) {
    // Worked out once for each state (the sheet reads them on every redraw), from the values above, which a state never
    // changes.

    /** "Start Shopping (3 items)": what's still to get on the list, never a crossed-out item (iOS `uncheckedCount`). */
    val uncheckedCount: Int = items.count { it.isOpen }

    /** The solo button works for a list this user can edit with something to get (iOS `.disabled(…)`). */
    val canStartSolo: Boolean = list != null && !list.isSharedViewer && uncheckedCount > 0

    /** The lists a shop would take, the current one first (iOS `selectedLists`). */
    val selectedLists: List<ShoppingChoice> =
        CombineShopping.selected(list?.let { ShoppingChoice(it, uncheckedCount) }, combinable, selectedIds)

    /** Two or more lists chosen: the Summary, Start Combined, and "Just {name}" for the solo start. */
    val isCombining: Boolean = selectedLists.size > 1

    /** "Start Combined (n items)": what's still to get across the chosen lists (iOS `totalUnchecked`). */
    val totalUnchecked: Int =
        if (everyItem.isEmpty()) {
            selectedLists.sumOf { it.uncheckedCount }
        } else {
            SameItem.across(everyItem, selectedLists.map { it.list }) { it.isOpen }.left
        }

    /** Start Combined works with something to get (iOS `.disabled(totalUnchecked == 0)`). */
    val canStartCombined: Boolean = isCombining && totalUnchecked > 0

    public companion object {
        public val LOADING: StartShoppingState = StartShoppingState(loaded = false, list = null, items = emptyList(), isGone = false)
    }
}

/**
 * The Start Shopping sheet (iOS `CombineShoppingSheet`, ViewsCombineShoppingSheet.swift) for the list [listId] names
 * as this account sees it: the current list, locked; under "Combine With" the account's other grocery lists it can
 * edit with something to get, each ticked or not with a tap ([toggle]); and the solo or combined start. One per
 * showing of the sheet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = StartShoppingViewModel.Factory::class)
public class StartShoppingViewModel
    @AssistedInject
    constructor(
        @Assisted listId: UUID,
        store: ListStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): StartShoppingViewModel
        }

        private val scope = auth.account.value.lease.scope

        /** The current list is ticked from the start and stays so (iOS `State(initialValue: [primaryList.id])`). */
        private val selected = MutableStateFlow(setOf(listId))

        private val primary =
            store
                .observeListFollowingRekeys(listId, scope, engine::rekeyedId)
                .distinctUntilChanged()
                .flatMapLatest { list ->
                    list?.let { store.observeItems(it.key).map { items -> StartShoppingState(true, list, items, isGone = false) } }
                        ?: flowOf(StartShoppingState(loaded = true, list = null, items = emptyList(), isGone = true))
                }

        public val state: StateFlow<StartShoppingState> =
            combine(primary, store.activeLists(scope), store.visibleItems(scope), selected) { current, lists, items, chosen ->
                val others = current.list?.let { CombineShopping.combinable(it.id, lists, items) }.orEmpty()
                current.copy(combinable = others, selectedIds = chosen + listOfNotNull(current.list?.id), everyItem = items)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, StartShoppingState.LOADING)

        /** A tap on a list under Combine With: chosen, or not any more. The current list stays chosen (iOS `locked`). */
        public fun toggle(id: UUID) {
            if (id == state.value.list?.id) return
            selected.update { if (id in it) it - id else it + id }
        }
    }
