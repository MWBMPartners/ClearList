package com.mwbm.clearlist.feature.receipts

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.Saver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.featureslogic.BuyAgainForm
import com.mwbm.clearlist.core.featureslogic.BuyAgainTarget
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID

/**
 * What opened Buy Again, which says what it offers and where it adds (iOS's two presentations of `BuyAgainSheet`):
 * Home's card, or a receipt's screen.
 */
@Immutable
public sealed interface BuyAgainRequest {
    /**
     * Home's Buy Again card (ViewsHomeView.swift:355-358): the five newest receipts, added to [listId], Home's primary
     * writable list (iOS `firstGroceryList`), drawn in that list's colour in the style.
     */
    public data class FromHome(
        val listId: UUID,
    ) : BuyAgainRequest

    /**
     * A receipt's Buy Again (ViewsReceiptDetailView.swift:126-136): only [receiptId], added to the newest editable
     * grocery list ([BuyAgainTarget.forReceipt]) in its colour as stored, or "No List to Add To" without one.
     */
    public data class FromReceipt(
        val receiptId: UUID,
    ) : BuyAgainRequest

    public companion object {
        /** Kept across Activity recreation as "home:<id>" or "receipt:<id>". */
        public val Saver: Saver<BuyAgainRequest?, String> =
            Saver(
                save = { request ->
                    when (request) {
                        is FromHome -> "home:${request.listId}"
                        is FromReceipt -> "receipt:${request.receiptId}"
                        null -> ""
                    }
                },
                restore = { saved ->
                    val id = Ids.parse(saved.substringAfter(':'))
                    when {
                        id == null -> null
                        saved.startsWith("home:") -> FromHome(id)
                        saved.startsWith("receipt:") -> FromReceipt(id)
                        else -> null
                    }
                },
            )
    }
}

/** What the Buy Again sheet shows. */
@Immutable
public data class BuyAgainState(
    /** False until the receipts and the target list have been read: nothing drawn yet. */
    val loaded: Boolean = false,
    val form: BuyAgainForm = BuyAgainForm(emptyList(), preselected = false, listNames = emptyList()),
    /** Where Add puts the items; null from a receipt with no list to add to ("No List to Add To"). */
    val target: ClearList? = null,
    /** The accent is the target's stored colour as it is (a receipt's Buy Again), not its colour in the style (Home's). */
    val accentAsStored: Boolean = false,
    /** Add was tapped and its items are on their way. */
    val isAdding: Boolean = false,
    /** Added: "N items added", a success haptic, and the sheet closes a second later. */
    val isAdded: Boolean = false,
    /** Home's list went while the sheet showed (iOS never reads it again and dismisses), or a second has passed since Add. */
    val isFinished: Boolean = false,
) {
    /** "No List to Add To" (iOS `NoBuyAgainListView`), in place of the sheet. */
    val hasNoList: Boolean get() = loaded && target == null && !isFinished
}

/**
 * The Buy Again sheet (iOS `BuyAgainSheet`, ViewsBuyAgainSheet.swift) for one showing: the receipts it offers and the
 * target list's names, read again as they change; the choices through [BuyAgainForm], as iOS's `@State` keeps them.
 * As it appears the newest receipt is chosen and all its new lines ticked. Add puts the ticked lines on the target
 * list through [ListRepository] (iOS `addSelectedItems`): each with the person's own emoji for its name, its quantity
 * of "each" and its aisle, after the last item, sent at once with "added" in a shared list's feed; then "N items
 * added" shows and the sheet closes a second later. A Home list that goes while the sheet shows closes it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = BuyAgainViewModel.Factory::class)
public class BuyAgainViewModel
    @AssistedInject
    constructor(
        @Assisted private val request: BuyAgainRequest,
        analytics: AnalyticsStore,
        private val lists: ListStore,
        private val repository: ListRepository,
        private val emoji: RememberedEmoji,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        private val clock: Clock,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(request: BuyAgainRequest): BuyAgainViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val preselectedId: UUID? = (request as? BuyAgainRequest.FromReceipt)?.receiptId
        private val mutableState = MutableStateFlow(BuyAgainState(accentAsStored = request is BuyAgainRequest.FromReceipt))

        public val state: StateFlow<BuyAgainState> = mutableState.asStateFlow()

        init {
            val receipts: Flow<List<Receipt>> =
                when (request) {
                    is BuyAgainRequest.FromHome -> analytics.receipts()
                    is BuyAgainRequest.FromReceipt -> analytics.receipt(request.receiptId).map { listOfNotNull(it) }
                }
            val target: Flow<ClearList?> =
                when (request) {
                    is BuyAgainRequest.FromHome -> lists.observeListFollowingRekeys(request.listId, scope, engine::rekeyedId)
                    is BuyAgainRequest.FromReceipt -> lists.activeLists(scope).map { BuyAgainTarget.forReceipt(it, scope) }
                }
            val targetWithItems: Flow<Pair<ClearList?, List<ListItem>>> =
                target.flatMapLatest { list ->
                    if (list == null) flowOf(null to emptyList()) else lists.observeItems(list.key).map { list to it }
                }
            viewModelScope.launch {
                combine(receipts, targetWithItems) { stored, (list, items) -> Triple(stored, list, items) }
                    .collect { (stored, list, items) -> update(stored, list, items) }
            }
        }

        private fun update(
            stored: List<Receipt>,
            list: ClearList?,
            items: List<ListItem>,
        ) {
            val recent = BuyAgainForm.recent(stored, preselectedId)
            val names = items.map { it.name }
            mutableState.update { current ->
                when {
                    current.isFinished -> current
                    // Home's list has gone: never read again, and the sheet goes.
                    list == null && request is BuyAgainRequest.FromHome -> current.copy(target = null, isFinished = true)
                    // From a receipt, no list to add to: "No List to Add To" until there is one.
                    list == null -> current.copy(loaded = true, target = null)
                    // The sheet appears with its first read (iOS `onAppear`).
                    current.target == null && !current.isAdded ->
                        current.copy(
                            loaded = true,
                            target = list,
                            form = BuyAgainForm(recent, preselectedId != null, names).appeared(),
                        )
                    else -> current.copy(target = list, form = current.form.withReceipts(recent).withListNames(names))
                }
            }
        }

        /** A picker card. */
        public fun choose(receipt: Receipt) {
            mutableState.update { it.copy(form = it.form.choosing(receipt.id)) }
        }

        /** A line's row. */
        public fun toggle(item: ReceiptItem) {
            mutableState.update { it.copy(form = it.form.toggling(item)) }
        }

        /** "Add N Items to List": once; nothing with none ticked or on a list that can't take them. */
        public fun add() {
            val current = mutableState.value
            val list = current.target ?: return
            if (current.isAdding || current.isAdded || current.isFinished || current.form.addCount == 0 || list.isSharedViewer) return
            mutableState.update { it.copy(isAdding = true) }
            viewModelScope.launch {
                val remembered = emoji.remembered()
                var made = 0
                val added =
                    repository.addItems(list) { _, existing ->
                        mutableState.value.form
                            .itemsToAdd(existing, remembered, clock.instant())
                            .also { made = it.size }
                    }
                // The list went, or can't be edited after all: nothing happens, as iOS returns before adding.
                if (made > 0 && added.isEmpty()) {
                    mutableState.update { it.copy(isAdding = false) }
                    return@launch
                }
                mutableState.update { it.copy(isAdding = false, isAdded = true, form = it.form.added(added.size)) }
                delay(CLOSE_AFTER_MILLIS)
                mutableState.update { it.copy(isFinished = true) }
            }
        }

        private companion object {
            /** iOS dismisses one second after adding (`asyncAfter(deadline: .now() + 1.0)`). */
            const val CLOSE_AFTER_MILLIS = 1_000L
        }
    }
