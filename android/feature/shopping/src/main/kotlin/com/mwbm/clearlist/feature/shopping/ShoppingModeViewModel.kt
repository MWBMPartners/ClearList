package com.mwbm.clearlist.feature.shopping

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.ShoppingTripFinisher
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShoppingItemOrdering
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingModeContent
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.featureslogic.SoloRow
import com.mwbm.clearlist.core.featureslogic.StoreLocations
import com.mwbm.clearlist.core.featureslogic.afterCollecting
import com.mwbm.clearlist.core.featureslogic.solo
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.ListAlerts
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.util.Locale
import java.util.UUID

/** What solo shopping mode draws (iOS `ShoppingModeView`'s derived data and `@State`). */
public data class ShoppingModeState(
    /** False until the list and its items have been read once. */
    val loaded: Boolean,
    /** The list's shop; null before it's read and once it has gone. */
    val content: ShoppingModeContent?,
    /** The list was deleted, left or never here: shopping mode closes (iOS `dismiss()` when it isn't available). */
    val isGone: Boolean,
    /** Done Shopping's summary, while it shows. */
    val summary: ShoppingSummary?,
    /** Finish has run: shopping mode closes. */
    val isFinished: Boolean,
    /** "Everyone knows you're shopping": the alert went (or went in the last few minutes). */
    val toldEveryone: Boolean,
    /** "Tell everyone" is on its way. */
    val tellingEveryone: Boolean,
    /** Settings ▸ Keep Screen On (iOS `clearlist.keepScreenOn`, on by default). */
    val keepScreenOn: Boolean,
    /** The currency the basket is in (Settings ▸ Currency). */
    val currencyCode: String,
    /** The emoji the person chose per item name: only those show on rows (`ItemEmoji.shown`). */
    val rememberedEmoji: Map<String, String>,
    /** The summary's Scan Receipt was tapped: the receipt scanner shows over shopping mode, which finishes once it closes. */
    val scanningReceipt: Boolean = false,
    /** Finish has run and "Save Store Location?" is up over the summary; shopping mode closes once it's answered. */
    val savingStore: Boolean = false,
) {
    public companion object {
        public val LOADING: ShoppingModeState =
            ShoppingModeState(
                loaded = false,
                content = null,
                isGone = false,
                summary = null,
                isFinished = false,
                toldEveryone = false,
                tellingEveryone = false,
                keepScreenOn = true,
                currencyCode = CurrencyFormat.DEFAULT_CODE,
                rememberedEmoji = emptyMap(),
            )
    }
}

/** The screen's own state (iOS `@State`). */
private data class Session(
    val flashing: Set<UUID> = emptySet(),
    val summary: ShoppingSummary? = null,
    val finished: Boolean = false,
    val told: Boolean = false,
    val telling: Boolean = false,
    val scanningReceipt: Boolean = false,
    val savingStore: Boolean = false,
)

/** The list and its rows as read: [list] null once it has gone; [itemsKey] the copy [items] were read for. */
private data class Read(
    val list: ClearList?,
    val listRead: Boolean,
    val items: List<ListItem>,
    val itemsKey: ListKey?,
)

/**
 * Solo shopping mode (iOS `ShoppingModeView`, ViewsShoppingModeView.swift:115-446) for the list [listId] names as this
 * account sees it, showing [filter]'s items (the list screen's person filter): aisle by aisle in the store's learned
 * route, collected by a swipe (and uncollected the same way), each collection recording a purchase on grocery
 * lists and the aisle's place in the trip; the basket's running total; on a shared list the realtime channel held
 * and "… is shopping now" shown to everyone else ([shown]/[hidden], iOS `onAppear`/`onDisappear`), and "Tell
 * everyone you're shopping"; Done Shopping's summary, and Finish, which records the route for the list's store and
 * archives and clears a permanent list ([ShoppingTripFinisher]). Every write goes through [ListRepository]. One per
 * showing of shopping mode.
 *
 * [liveState] is what the ongoing notification shows ([ShoppingActivityService]): started once shopping mode shows,
 * following the shop, ended at Done (its last count stays a few seconds) and again by Keep Shopping, and ended at
 * once when shopping mode goes without Done, as iOS drives its Live Activity.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ShoppingModeViewModel.Factory::class)
public class ShoppingModeViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        @Assisted private val filter: PersonFilter,
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        auth: AuthClient,
        settings: AppSettings,
        rememberedEmoji: RememberedEmoji,
        private val recorder: PurchaseHistoryRecorder,
        aisleMemory: AisleMemoryStore,
        private val alerts: ListAlerts,
        private val clock: Clock,
        private val deviceZone: DeviceZone,
        activities: ShoppingActivityService,
        private val location: LocationService,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(
                listId: UUID,
                filter: PersonFilter,
            ): ShoppingModeViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val finisher = ShoppingTripFinisher(store, repository, aisleMemory, clock::instant)
        private val session = MutableStateFlow(Session())
        private val learned = MutableStateFlow<LearnedStoreLayout?>(null)
        private val remembered = MutableStateFlow<Map<String, String>>(emptyMap())
        private val list = MutableStateFlow<ClearList?>(null)
        private val listRead = MutableStateFlow(false)
        private val items = MutableStateFlow<List<ListItem>>(emptyList())
        private val itemsKey = MutableStateFlow<ListKey?>(null)

        /** The aisles collected in order, for the store's route (iOS `checkOffSequence`). */
        private var checkOffSequence: List<AisleCategory> = emptyList()

        /** Finish ran (route recorded, permanent list archived): never run it twice (iOS `tripFinished`). */
        private var tripFinished = false

        /** Set while shopping mode holds the list's realtime channel and shows it shopping (iOS `subscribedListID`). */
        private var subscribedListId: UUID? = null
        private var isShown = false

        init {
            // Followed through Stop Sharing, which gives the list new ids, as the list screen follows it.
            viewModelScope.launch {
                store.observeListFollowingRekeys(listId, scope, engine::rekeyedId).collect {
                    list.value = it
                    listRead.value = true
                }
            }
            viewModelScope.launch {
                list
                    .map { it?.key }
                    .distinctUntilChanged()
                    .flatMapLatest { copy ->
                        copy?.let { store.observeItems(it).map { rows -> copy to rows } }
                            ?: flowOf(null to emptyList())
                    }.collect { (copy, rows) ->
                        items.value = rows
                        itemsKey.value = copy
                    }
            }
            viewModelScope.launch { rememberedEmoji.observe().collect { remembered.value = it } }
            // The learned route loads once, as iOS's `.task` does; then a shared list starts showing its shopper.
            viewModelScope.launch {
                val first = list.filterNotNull().first()
                learned.value = aisleMemory.learnedLayout(ShoppingTrip.storeName(first, null))
            }
            viewModelScope.launch {
                val first = list.filterNotNull().first()
                if (isShown) subscribe(first)
            }
        }

        public val state: StateFlow<ShoppingModeState> =
            combine(
                combine(list, listRead, items, itemsKey, ::Read),
                session,
                learned,
                combine(settings.flow(AppSetting.KEEP_SCREEN_ON), settings.flow(AppSetting.CURRENCY_CODE), remembered, ::Triple),
            ) { read, current, route, (keepOn, currency, emoji) ->
                val shown = read.list
                // A list whose items haven't been read yet isn't drawn: it would flash "0 of 0".
                val itemsRead = shown != null && read.itemsKey == shown.key
                ShoppingModeState(
                    loaded = read.listRead && (shown == null || itemsRead),
                    content = shown?.takeIf { itemsRead }?.let { ShoppingModeContent.of(it, read.items, filter, route, current.flashing) },
                    isGone = read.listRead && shown == null,
                    summary = current.summary,
                    isFinished = current.finished,
                    toldEveryone = current.told,
                    tellingEveryone = current.telling,
                    keepScreenOn = keepOn,
                    currencyCode = currency,
                    rememberedEmoji = emoji,
                    scanningReceipt = current.scanningReceipt,
                    savingStore = current.savingStore,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ShoppingModeState.LOADING)

        /**
         * What the ongoing notification shows while shopping (iOS `ShoppingLiveActivity.update`): null before the
         * list is read, while the summary is up (iOS ends the activity at Done and starts it again on Keep
         * Shopping), while the receipt is scanned after it, and once shopping is over.
         */
        public val liveState: StateFlow<ShoppingLiveState?> =
            // The actor changes with the members state (a promotion or a demotion), so a read of it re-derives the rows.
            combine(state, engine.membersState) { current, _ ->
                current.content
                    ?.takeIf { current.summary == null && !current.scanningReceipt && !current.isFinished }
                    ?.let { content -> content.liveState(current.rememberedEmoji, engine.itemActor(content.list)) }
            }.distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** The ongoing notification, from the list as shopping mode first shows it (iOS `start(for: list)`). */
        private val trip =
            TripActivity(activities) {
                state.value.content?.let { ShoppingLiveStart.solo(it.list, totalItems = it.totalCount) }
            }

        init {
            viewModelScope.launch { liveState.collect(trip::changed) }
        }

        private val currentList: ClearList? get() = list.value

        // Showing (iOS onAppear / onDisappear)

        /** Shopping mode is on show: a shared list holds its channel and shows this user shopping (balanced by [hidden]). */
        public fun shown() {
            isShown = true
            currentList?.let(::subscribe)
            trip.shown()
            // A fresh position for Finish's "Save Store Location?" (iOS `refreshCurrentLocation`), when location is allowed.
            viewModelScope.launch { location.refreshCurrentLocation() }
        }

        /** Shopping mode has gone: the list no longer shows this user shopping, and the channel is released. */
        public fun hidden() {
            isShown = false
            trip.hidden()
            subscribedListId?.let {
                engine.setShopping(false, it)
                engine.unsubscribe(it)
            }
            subscribedListId = null
        }

        private fun subscribe(list: ClearList) {
            // Subscriptions are counted: exactly one release per hold.
            if (!list.isSharedRemotely || subscribedListId != null) return
            subscribedListId = list.id
            engine.subscribe(list)
            // Everyone else on the list sees "… is shopping now".
            engine.setShopping(true, list.id)
        }

        override fun onCleared() {
            hidden()
        }

        // Collecting (iOS `checkItem` / `uncheckItem`)

        /**
         * A swipe right: [itemId] is collected, stays on screen washed green for half a second, records a purchase on
         * a grocery list, and its aisle joins the trip's route. Nothing on a view-only copy or for an item already
         * collected. The last item still to get opens Done Shopping's summary at once (F3 §17); a collaborator's tick
         * doesn't come through here, so it never does.
         */
        public fun collect(itemId: UUID) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            val item = items.value.firstOrNull { it.id == itemId }?.takeIf { !it.isChecked } ?: return
            // Read before the tick, which clears a cross-out.
            val wasToGet = !item.isCrossedOut
            session.update { it.copy(flashing = it.flashing + itemId) }
            viewModelScope.launch {
                val collected = repository.setChecked(list, itemId, checked = true)
                if (collected != null) {
                    if (list.listType == ListType.GROCERY) recorder.toggled(list, collected)
                    checkOffSequence = checkOffSequence.afterCollecting(item.category)
                    // F3 §17 (iOS `checkItem`): the last thing to get, collected: the summary at once, over the rows as
                    // stored now (Keep Shopping or a tap on the dim goes back).
                    val stored = store.items(list.key)
                    val rows = ListDetail.uniqueById(stored).filter(filter::includes).map { SoloRow(it, list.id) }
                    if (session.value.summary == null && ShoppingItemOrdering.collectedTheLast(wasToGet, rows)) {
                        currentList?.let { showSummary(it, stored) }
                    }
                }
                delay(FLASH_MILLIS)
                session.update { it.copy(flashing = it.flashing - itemId) }
            }
        }

        /** A collected row swiped left: back on the list, the purchase taken back on a grocery list. */
        public fun uncollect(itemId: UUID) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            items.value.firstOrNull { it.id == itemId }?.takeIf { it.isChecked } ?: return
            session.update { it.copy(flashing = it.flashing - itemId) }
            viewModelScope.launch {
                val uncollected = repository.setChecked(list, itemId, checked = false) ?: return@launch
                if (list.listType == ListType.GROCERY) recorder.toggled(list, uncollected)
            }
        }

        // "I'm at the shop"

        /**
         * "Tell everyone you're shopping" on a shared list this user can edit (iOS `tellEveryoneAction`): the other
         * members hear it at once. Sent, or already sent in the last few minutes, it reads "Everyone knows you're
         * shopping"; offline or refused, it can be tapped again.
         */
        public fun tellEveryone() {
            val list = currentList?.takeIf { it.isSharedRemotely && !it.isSharedViewer } ?: return
            val current = session.value
            if (current.told || current.telling) return
            session.update { it.copy(telling = true) }
            viewModelScope.launch {
                val outcome = alerts.tellShopping(list.id)
                val told = outcome == ListAlerts.Outcome.Done || outcome is ListAlerts.Outcome.Retry
                session.update { it.copy(telling = false, told = it.told || told) }
            }
        }

        // Done and Finish

        /** Done Shopping: the summary over the list as it is now (iOS `onDone`). A list that has gone closes instead. */
        public fun done() {
            val list = currentList ?: return
            showSummary(list, items.value)
        }

        /** The summary over [list] and its [rows]: Done Shopping's, or the last collection's (iOS `showTripSummary`). */
        private fun showSummary(
            list: ClearList,
            rows: List<ListItem>,
        ) {
            val summary = ShoppingSummary.of(list, rows)
            // The notification keeps the whole list's count for a few seconds (iOS `end(checkedCount:total:)`).
            trip.done(summary.collectedCount, summary.totalCount)
            session.update { it.copy(summary = summary) }
        }

        /** Keep Shopping (or a tap on the dim): back to the shop, and the notification starts again. */
        public fun keepShopping() {
            trip.keepShopping()
            session.update { it.copy(summary = null) }
        }

        /**
         * The summary's Scan Receipt (iOS `onScanReceipt`, ViewsShoppingModeView.swift:286-289): the summary goes and the
         * receipt scanner opens for this list; shopping mode doesn't start again. [receiptScanClosed] finishes the trip.
         */
        public fun scanReceipt() {
            session.update { it.copy(summary = null, scanningReceipt = true) }
        }

        /**
         * The receipt scanner closed, whatever it read (iOS `.sheet(onDismiss: finishShopping)`): Finish. Shopping mode
         * stays off the ongoing notification until it has closed.
         */
        public fun receiptScanClosed() {
            finish()
        }

        /**
         * Finish (iOS `finishShopping`): once only, the trip's route is recorded for the list's store and a permanent
         * list is archived and cleared ([ShoppingTripFinisher]); then, with location allowed, a position known and no
         * saved store within 200 m of it, "Save Store Location?" asks ([saveStore], [notNow]), else shopping mode
         * closes. A list that has gone just closes.
         */
        public fun finish(locale: Locale = Locale.getDefault()) {
            val list = currentList
            if (list == null || tripFinished) {
                session.update { it.copy(finished = true) }
                return
            }
            tripFinished = true
            val sequence = checkOffSequence
            checkOffSequence = emptyList()
            viewModelScope.launch {
                // Crossed-out items aren't part of the trip (iOS `itemCount: list.countedCount`, ViewsShoppingModeView.swift:430).
                val itemCount = items.value.count { !it.isCrossedOut }
                finisher.finish(listOf(list), sequence, itemCount = itemCount, zone = deviceZone.current(), locale = locale)
                if (location.offersToSaveStore()) {
                    session.update { it.copy(savingStore = true) }
                } else {
                    session.update { it.copy(finished = true) }
                }
            }
        }

        /**
         * "Save Store Location?" ▸ Save (ViewsShoppingModeView.swift:303-329): [typed] trimmed (Save is off while it's
         * blank), a fresh position, and the store saved there linked to this list, while shopping mode closes (the
         * trip is already finished). No position, no store.
         */
        public fun saveStore(typed: String) {
            val name = StoreLocations.savedName(typed) ?: return
            val listId = currentList?.id
            viewModelScope.launch { withContext(NonCancellable) { location.saveStoreHere(name, listId) } }
            session.update { it.copy(savingStore = false, finished = true) }
        }

        /** "Save Store Location?" ▸ Not Now: shopping mode closes. */
        public fun notNow() {
            session.update { it.copy(savingStore = false, finished = true) }
        }

        public companion object {
            /** How long a collected row stays on screen, washed green (iOS 0.5 s). */
            public const val FLASH_MILLIS: Long = 500
        }
    }
