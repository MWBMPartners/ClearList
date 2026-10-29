package com.mwbm.clearlist.feature.shopping

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
) {
    /** "Start Shopping (3 items)": what's still to get on the list. */
    val uncheckedCount: Int get() = items.count { !it.isChecked }

    /** The solo button works for a list this user can edit with something to get (iOS `.disabled(…)`). */
    val canStartSolo: Boolean get() = list != null && !list.isSharedViewer && uncheckedCount > 0

    public companion object {
        public val LOADING: StartShoppingState = StartShoppingState(loaded = false, list = null, items = emptyList(), isGone = false)
    }
}

/**
 * The Start Shopping sheet (iOS `CombineShoppingSheet`, ViewsCombineShoppingSheet.swift) for the list [listId] names
 * as this account sees it: the current list, locked, and its solo start. Combining other grocery lists into one shop
 * (its "Combine With" and "Summary" sections and Start Combined) comes with combined shopping (M10b). One per showing
 * of the sheet.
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

        public val state: StateFlow<StartShoppingState> =
            store
                .observeListFollowingRekeys(listId, auth.account.value.lease.scope, engine::rekeyedId)
                .distinctUntilChanged()
                .flatMapLatest { list ->
                    list?.let { store.observeItems(it.key).map { items -> StartShoppingState(true, list, items, isGone = false) } }
                        ?: flowOf(StartShoppingState(loaded = true, list = null, items = emptyList(), isGone = true))
                }.stateIn(viewModelScope, SharingStarted.Eagerly, StartShoppingState.LOADING)
    }
