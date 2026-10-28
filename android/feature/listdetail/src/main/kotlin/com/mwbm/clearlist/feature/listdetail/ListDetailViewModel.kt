package com.mwbm.clearlist.feature.listdetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.Locale
import java.util.UUID

/** What a list's screen draws (iOS `ListDetailView`'s derived data and `@State`). */
public data class ListDetailState(
    /** False until the list has been read once. */
    val loaded: Boolean,
    /** The list, its items and what the screen offers; null before it's read and once it has gone. */
    val content: ListDetailContent?,
    /** The list was deleted, left or never here: the screen closes (iOS `dismiss()` when it isn't available). */
    val isGone: Boolean,
    /** The Collected group is open (collapsed by default). */
    val isCollectedExpanded: Boolean,
    /** Edit mode: rows show drag handles, to reorder within an aisle. */
    val isReordering: Boolean,
    /** Items a collaborator just changed (the row glow). */
    val recentlyChanged: Set<UUID>,
    /** Items with a photo (the row's camera badge). */
    val itemIdsWithPhotos: Set<UUID>,
    /** The currency the budget banner and alert use (Settings ▸ Currency). */
    val currencyCode: String,
    /** The emoji the person chose per item name (iOS `RememberedEmoji`): only those show on rows (`ItemEmoji.shown`). */
    val rememberedEmoji: Map<String, String>,
) {
    public companion object {
        public val LOADING: ListDetailState =
            ListDetailState(
                loaded = false,
                content = null,
                isGone = false,
                isCollectedExpanded = false,
                isReordering = false,
                recentlyChanged = emptySet(),
                itemIdsWithPhotos = emptySet(),
                currencyCode = CurrencyFormat.DEFAULT_CODE,
                rememberedEmoji = emptyMap(),
            )
    }
}

/** The screen's own choices (iOS `@State`): sort, person filter, the Collected group, edit mode. */
private data class Choices(
    val sortOrder: ItemSortOrder = ItemSortOrder.CATEGORY,
    val filter: PersonFilter = PersonFilter.Everyone,
    val isCollectedExpanded: Boolean = false,
    val isReordering: Boolean = false,
)

/** The list as last read: [list] null once it has gone (or was never here). */
private data class Stored(
    val list: ClearList?,
)

/** What the engine knows about the list's people right now. */
private data class People(
    val household: List<HouseholdMember>,
    val members: List<ListMember>,
    val shoppers: List<String>,
)

/**
 * A list's screen (iOS `ListDetailView`): the list [listId] names as this account sees it, with its items in aisle
 * sections in the store's learned order, sorting, the Collected group, budget, the people on a shared list and who's
 * shopping; ticking (with purchase history on grocery lists), reordering within an aisle, Clear Collected, the budget
 * and a simple add, every write through [ListRepository]. While shown, a shared list holds its realtime channel
 * ([shown]/[hidden], iOS `onAppear`/`onDisappear`). One per account generation, as the shell rebuilds its tabs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ListDetailViewModel.Factory::class)
public class ListDetailViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        auth: AuthClient,
        private val settings: AppSettings,
        private val rememberedEmoji: RememberedEmoji,
        private val purchases: PurchaseHistoryStore,
        private val recorder: PurchaseHistoryRecorder,
        private val aisleMemory: AisleMemoryStore,
        private val clock: Clock,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): ListDetailViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId
        private val choices = MutableStateFlow(Choices())
        private val learned = MutableStateFlow<LearnedStoreLayout?>(null)
        private val added = MutableSharedFlow<UUID>(extraBufferCapacity = 1)

        /** Null until read. */
        private val list = MutableStateFlow<Stored?>(null)
        private val items = MutableStateFlow<List<ListItem>>(emptyList())
        private val photos = MutableStateFlow<Set<UUID>>(emptySet())
        private val remembered = MutableStateFlow<Map<String, String>>(emptyMap())

        /** Set while this screen holds the list's realtime channel. */
        private var subscribedListId: UUID? = null
        private var isShown = false

        init {
            viewModelScope.launch { store.observeList(listId, scope).collect { list.value = Stored(it) } }
            val key = list.map { it?.list?.key }.distinctUntilChanged()
            viewModelScope.launch {
                key.flatMapLatest { it?.let(store::observeItems) ?: flowOf(emptyList()) }.collect { items.value = it }
            }
            viewModelScope.launch {
                key.flatMapLatest { it?.let(store::observeItemIdsWithPhotos) ?: flowOf(emptySet()) }.collect { photos.value = it }
            }
            viewModelScope.launch { remembered.value = rememberedEmoji.remembered() }
            // The learned route loads once per screen, as iOS's `.task` does.
            viewModelScope.launch {
                val first = list.filterNotNull().first().list ?: return@launch
                learned.value = aisleMemory.learnedLayout(ShoppingTrip.storeName(first, null))
                if (isShown) subscribe(first)
            }
        }

        private val people =
            combine(store.householdMembers(), engine.members, engine.shoppers) { household, members, shoppers ->
                People(
                    household = household,
                    members = members[listId].orEmpty().map { ListMember(it.userId, it.role, it.displayName) },
                    shoppers = shoppers[listId].orEmpty(),
                )
            }

        public val state: StateFlow<ListDetailState> =
            combine(
                combine(list, items, photos, ::Triple),
                choices,
                learned,
                people,
                combine(engine.recentlyChangedItemIds, settings.flow(AppSetting.CURRENCY_CODE), remembered, ::Triple),
            ) { (read, rows, withPhotos), chosen, route, everyone, (changed, currency, emoji) ->
                val current = read?.list
                ListDetailState(
                    loaded = read != null,
                    content =
                        current?.let {
                            ListDetailContent.of(
                                it,
                                rows,
                                chosen.sortOrder,
                                chosen.filter,
                                route,
                                everyone.members.takeIf { _ -> it.isSharedRemotely }.orEmpty(),
                                everyone.household,
                                myUserId,
                                engine.myDisplayNameIfLoaded,
                                everyone.shoppers,
                            )
                        },
                    isGone = read != null && current == null,
                    isCollectedExpanded = chosen.isCollectedExpanded,
                    isReordering = chosen.isReordering && chosen.sortOrder == ItemSortOrder.CATEGORY && current?.isSharedViewer == false,
                    recentlyChanged = changed,
                    itemIdsWithPhotos = withPhotos,
                    currencyCode = currency,
                    rememberedEmoji = emoji,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ListDetailState.LOADING)

        /** Each item the add bar adds, so the list can scroll it into view (iOS `lastAddedID`). */
        public val addedItems: SharedFlow<UUID> = added.asSharedFlow()

        private val currentList: ClearList? get() = list.value?.list

        // Showing (iOS onAppear / onDisappear)

        /** The screen is on show: a shared list opens its channel and reconciles (balanced by [hidden]). */
        public fun shown() {
            isShown = true
            currentList?.let(::subscribe)
        }

        /** The screen has gone (pushed over or closed): release the channel. */
        public fun hidden() {
            isShown = false
            subscribedListId?.let(engine::unsubscribe)
            subscribedListId = null
        }

        private fun subscribe(list: ClearList) {
            if (subscribedListId != null) return
            subscribedListId = list.id
            engine.subscribe(list)
        }

        override fun onCleared() {
            hidden()
        }

        // The screen's choices

        public fun setSortOrder(order: ItemSortOrder) {
            // Leaving category order ends edit mode (iOS `onChange(of: sortOrder)`).
            choices.value =
                choices.value.copy(sortOrder = order, isReordering = choices.value.isReordering && order == ItemSortOrder.CATEGORY)
        }

        public fun setFilter(filter: PersonFilter) {
            choices.value = choices.value.copy(filter = filter)
        }

        public fun setCollectedExpanded(expanded: Boolean) {
            choices.value = choices.value.copy(isCollectedExpanded = expanded)
        }

        /** "Reorder Items" (category order, someone who can edit) and "Done". */
        public fun setReordering(reordering: Boolean) {
            val chosen = choices.value
            val offered = chosen.sortOrder == ItemSortOrder.CATEGORY && currentList?.isSharedViewer == false
            choices.value = chosen.copy(isReordering = reordering && offered)
        }

        // Writes

        /**
         * Ticks or unticks an item (iOS `toggleCheck`): on a shared list it records who ticked it; on an everyday
         * grocery list ticking records a purchase and unticking takes it back.
         */
        public fun toggle(itemId: UUID) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            viewModelScope.launch {
                val item = repository.toggle(list, itemId) ?: return@launch
                if (ListAdd.recordsPurchases(list)) recorder.toggled(list, item)
            }
        }

        /** A drag within an aisle (iOS `moveItems`): only in category order, from the ids the person saw. */
        public fun reorder(
            category: AisleCategory,
            renderedIds: List<UUID>,
            from: Int,
            to: Int,
        ) {
            val list = currentList ?: return
            if (choices.value.sortOrder != ItemSortOrder.CATEGORY) return
            viewModelScope.launch { repository.reorder(list, category, renderedIds, setOf(from), to) }
        }

        /** Clear Collected: every ticked item goes (not on a template or a viewer's copy), and the group closes. */
        public fun clearCollected() {
            val content = state.value.content ?: return
            if (!content.offersClearInCollected) return
            choices.value = choices.value.copy(isCollectedExpanded = false)
            viewModelScope.launch { repository.clearCollected(content.list) }
        }

        /** "Save" in Set Budget: a positive amount sets the budget, anything else removes it (iOS `CurrencyFormat.parseInput`). */
        public fun saveBudget(
            text: String,
            locale: Locale = Locale.getDefault(),
        ) {
            val value = CurrencyFormat.parseInput(text, locale)
            setBudget(value?.takeIf { it > 0 })
        }

        /** "Remove Budget". */
        public fun removeBudget(): Unit = setBudget(null)

        private fun setBudget(budget: Double?) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            viewModelScope.launch { repository.editList(list) { it.copy(budget = budget) } }
        }

        /**
         * Adds a typed item (iOS `insertItem`): the person's remembered emoji for the name, the catalog's aisle, the
         * remembered amount when Smart Quantity Suggestions is on, placed last, and given to the person the list is
         * filtered to. False, adding nothing, for a blank name or a view-only list. The add panel's suggestions,
         * chips, paste detection and learning "Your Items" come with M7e.
         */
        public fun addItem(name: String): Boolean {
            val content = state.value.content ?: return false
            if (name.isBlank() || content.isReadOnly) return false
            val person = (content.filter as? PersonFilter.Person)?.let { filter -> content.people.firstOrNull { it.id == filter.key } }
            viewModelScope.launch {
                val emoji = rememberedEmoji.remembered().also { remembered.value = it }
                val history = purchases.records(name)
                val smart = settings[AppSetting.SMART_SUGGESTIONS]
                val now = clock.instant()
                val item =
                    repository
                        .addItems(content.list) { current, stored ->
                            listOfNotNull(ListAdd.newItem(name, current, stored, emoji, history, smart, person = person, now = now))
                        }.firstOrNull() ?: return@launch
                added.tryEmit(item.id)
            }
            return true
        }
    }
