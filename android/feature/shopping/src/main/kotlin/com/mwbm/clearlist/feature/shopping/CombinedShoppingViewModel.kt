package com.mwbm.clearlist.feature.shopping

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.ShoppingTripFinisher
import com.mwbm.clearlist.core.featureslogic.CombinedItem
import com.mwbm.clearlist.core.featureslogic.CombinedShoppingContent
import com.mwbm.clearlist.core.featureslogic.CombinedShoppingSession
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ShoppingItemOrdering
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingSnapshot
import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.featureslogic.afterCollecting
import com.mwbm.clearlist.core.featureslogic.combined
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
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
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.Locale
import java.util.UUID

/** What combined shopping mode draws (iOS `CombinedShoppingModeView`'s derived data and `@State`). */
public data class CombinedShoppingState(
    /** False until every chosen list and its items have been read once. */
    val loaded: Boolean,
    /** The shop; null before it's read and once every list has gone. */
    val content: CombinedShoppingContent?,
    /** Every list was deleted, archived, left or made view-only: shopping mode closes (iOS `sourceLists.isEmpty`). */
    val isGone: Boolean,
    /** Done Shopping's summary is up (iOS `showSummary`). */
    val showsSummary: Boolean,
    /** Finish has run: shopping mode closes. */
    val isFinished: Boolean,
    /** Settings ▸ Keep Screen On (iOS `clearlist.keepScreenOn`, on by default). */
    val keepScreenOn: Boolean,
    /** The emoji the person chose per item name: only those show on rows (`ItemEmoji.shown`). */
    val rememberedEmoji: Map<String, String>,
) {
    public companion object {
        public val LOADING: CombinedShoppingState =
            CombinedShoppingState(
                loaded = false,
                content = null,
                isGone = false,
                showsSummary = false,
                isFinished = false,
                keepScreenOn = true,
                rememberedEmoji = emptyMap(),
            )
    }
}

/** The screen's own state (iOS `@State`). */
private data class CombinedUi(
    val flashing: Set<String> = emptySet(),
    val summary: Boolean = false,
    val finished: Boolean = false,
)

/**
 * Combined shopping mode (iOS `CombinedShoppingModeView` on a `CombinedShoppingSession`,
 * ViewsCombinedShoppingModeView.swift) over the lists [listIds] names as this account sees them, the current list
 * first: one shop whose rows merge the same name and unit across the lists and name the lists they come from. The
 * session starts from the lists as first read (what's still to get on them) and follows every change: an item added
 * or unticked on any list joins, one deleted leaves, and a list deleted, archived, made view-only or no longer shared
 * drops out (iOS `refreshMembership` on `membershipFingerprint`); with none left, shopping mode closes. A swipe
 * collects a row on every list it comes from (and uncollects it the same way), each tick signed with the user's name
 * as iOS signs them and recording a purchase on grocery lists. The aisles follow the primary list's learned route;
 * Finish records the trip's route for the primary list's store and archives and clears every permanent list
 * ([ShoppingTripFinisher]). While shown, each shared list's realtime channel is held (iOS subscribes to every shared
 * source, ViewsCombinedShoppingModeView.swift:91-118; unlike solo shopping it doesn't show the shopper as "shopping
 * now", and offers no "Tell everyone"). Every write goes through [ListRepository]. One per showing.
 *
 * [liveState] is what the ongoing notification shows ([ShoppingActivityService]): the merged rows while shopping,
 * none while the summary is up (iOS ends the activity at Done and starts it again on Keep Shopping), gone at once when
 * shopping mode goes without Done.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = CombinedShoppingViewModel.Factory::class)
public class CombinedShoppingViewModel
    @AssistedInject
    constructor(
        @Assisted private val listIds: List<UUID>,
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        auth: AuthClient,
        settings: AppSettings,
        rememberedEmoji: RememberedEmoji,
        private val recorder: PurchaseHistoryRecorder,
        private val aisleMemory: AisleMemoryStore,
        private val clock: Clock,
        private val deviceZone: DeviceZone,
        activities: ShoppingActivityService,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            /** [listIds]: the lists to shop together, the one Start Shopping was tapped on first. */
            public fun create(listIds: List<UUID>): CombinedShoppingViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val finisher = ShoppingTripFinisher(store, repository, aisleMemory, clock::instant)
        private val ui = MutableStateFlow(CombinedUi())
        private val learned = MutableStateFlow<LearnedStoreLayout?>(null)
        private val remembered = MutableStateFlow<Map<String, String>>(emptyMap())

        /** Which lists and items take part (iOS `CombinedShoppingSession`), made from the first full read. */
        private var session: CombinedShoppingSession? = null

        /** The lists and items as last read, after the session's membership followed them. */
        private val snapshot = MutableStateFlow<ShoppingSnapshot?>(null)

        /** The aisles collected in order, for the primary list's store route (iOS `checkOffSequence`). */
        private var checkOffSequence: List<AisleCategory> = emptyList()

        /** Finish ran (route recorded, permanent lists archived): never run it twice (iOS `tripFinished`). */
        private var tripFinished = false

        /** The shared lists whose channels shopping mode holds while shown (iOS `subscribedListIDs`). */
        private var subscribedListIds: List<UUID> = emptyList()
        private var isShown = false

        init {
            viewModelScope.launch {
                reads().collect { read ->
                    val current = session ?: CombinedShoppingSession(read.lists, read.items).also { session = it }
                    // Covers in-app ticks, collaborators' edits and lost access (iOS `onChange(of: membershipFingerprint)`).
                    current.refreshMembership(read)
                    val rowIds = current.allItems(read).map { it.id }.toSet()
                    ui.update { it.copy(flashing = it.flashing intersect rowIds) }
                    val first = snapshot.value == null
                    snapshot.value = read
                    if (first) started(current, read)
                }
            }
            viewModelScope.launch { rememberedEmoji.observe().collect { remembered.value = it } }
        }

        /** Every chosen list as this account sees it, with its items, each time any of them changes. */
        private fun reads(): Flow<ShoppingSnapshot> =
            if (listIds.isEmpty()) {
                // Nothing to shop: read as every list gone, so shopping mode closes.
                flowOf(ShoppingSnapshot(emptyList(), emptyMap()))
            } else {
                readsOf(listIds.distinct())
            }

        private fun readsOf(ids: List<UUID>): Flow<ShoppingSnapshot> =
            combine(ids.map(::read)) { reads ->
                ShoppingSnapshot(reads.mapNotNull { it?.first }, reads.filterNotNull().associate { (list, items) -> list.id to items })
            }

        private fun read(id: UUID): Flow<Pair<ClearList, List<ListItem>>?> =
            store
                .observeList(id, scope)
                .distinctUntilChanged()
                .flatMapLatest { list -> list?.let { store.observeItems(it.key).map { items -> list to items } } ?: flowOf(null) }

        /** The first read: the primary list's learned route loads once (iOS `.task`), and a shown shop holds its channels. */
        private fun started(
            current: CombinedShoppingSession,
            read: ShoppingSnapshot,
        ) {
            current.sourceLists(read).firstOrNull()?.let { primary ->
                viewModelScope.launch { learned.value = aisleMemory.learnedLayout(ShoppingTrip.storeName(primary, null)) }
            }
            if (isShown) subscribe()
        }

        public val state: StateFlow<CombinedShoppingState> =
            combine(
                snapshot,
                ui,
                learned,
                settings.flow(AppSetting.KEEP_SCREEN_ON),
                remembered,
            ) { read, current, route, keepOn, emoji ->
                val shop = session
                val content = if (read != null && shop != null) CombinedShoppingContent.of(shop, read, route, current.flashing) else null
                CombinedShoppingState(
                    loaded = read != null,
                    content = content,
                    isGone = read != null && content == null,
                    showsSummary = current.summary,
                    isFinished = current.finished,
                    keepScreenOn = keepOn,
                    rememberedEmoji = emoji,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, CombinedShoppingState.LOADING)

        /**
         * What the ongoing notification shows while shopping (iOS `ShoppingLiveActivity.update` with the merged rows):
         * null before the lists are read, while the summary is up and once shopping is over.
         */
        public val liveState: StateFlow<ShoppingLiveState?> =
            combine(state, engine.membersState) { current, _ ->
                current.content?.takeIf { !current.showsSummary && !current.isFinished }?.liveState(
                    current.rememberedEmoji,
                    engine::itemActor,
                )
            }.distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** The ongoing notification, named for the session as it stands (iOS `startCombined`). */
        private val trip =
            TripActivity(activities) {
                val read = snapshot.value
                session?.takeIf { read != null }?.let { ShoppingLiveStart.combined(it, checkNotNull(read)) }
            }

        init {
            viewModelScope.launch { liveState.collect(trip::changed) }
        }

        // Showing (iOS onAppear / onDisappear)

        /** Shopping mode is on show: every shared list's channel is held (balanced by [hidden]). */
        public fun shown() {
            isShown = true
            subscribe()
            trip.shown()
        }

        /** Shopping mode has gone: the channels are released, and the notification goes unless Done ended it. */
        public fun hidden() {
            isShown = false
            trip.hidden()
            subscribedListIds.forEach(engine::unsubscribe)
            subscribedListIds = emptyList()
        }

        private fun subscribe() {
            // Subscriptions are counted: exactly one release per hold.
            if (subscribedListIds.isNotEmpty()) return
            val read = snapshot.value ?: return
            val shared = session?.sourceLists(read).orEmpty().filter { it.isSharedRemotely }
            subscribedListIds = shared.map { it.id }
            shared.forEach(engine::subscribe)
        }

        override fun onCleared() {
            hidden()
        }

        // Collecting (iOS `checkItem` / `uncheckItem`)

        /**
         * A swipe right on the merged row [rowId]: every list it comes from has it collected, signed with the user's
         * name (iOS `session.checkItem(item, userName: myName)`), a purchase recorded on each grocery list, and its
         * aisle joins the trip's route. It stays on screen washed green for half a second. Nothing for a row already
         * collected or one this user can no longer edit. The last row still to get opens Done Shopping's summary at once
         * (F3 §17); a collaborator's tick doesn't come through here, so it never does.
         */
        public fun collect(rowId: String) {
            val read = snapshot.value ?: return
            val shop = session ?: return
            val row = shop.allItems(read).firstOrNull { it.id == rowId }?.takeIf { !it.isChecked } ?: return
            val changed = shop.check(row, read, engine.myName, clock.instant())
            if (changed.isEmpty()) return
            ui.update { it.copy(flashing = it.flashing + rowId) }
            checkOffSequence = checkOffSequence.afterCollecting(row.category)
            viewModelScope.launch {
                write(row, changed, checked = true)
                // F3 §17 (iOS `checkItem`): the last thing to get, collected: the summary at once, over the lists as stored
                // now (Keep Shopping goes back).
                val stored = ShoppingSnapshot(read.lists, read.lists.associate { it.id to store.items(it.key) })
                if (!ui.value.summary && ShoppingItemOrdering.collectedTheLast(!row.isCrossedOut, shop.allItems(stored))) {
                    showSummary(stored)
                }
                delay(FLASH_MILLIS)
                ui.update { it.copy(flashing = it.flashing - rowId) }
            }
        }

        /** A collected merged row swiped left: back on every list it comes from, each purchase taken back. */
        public fun uncollect(rowId: String) {
            val read = snapshot.value ?: return
            val shop = session ?: return
            val row = shop.allItems(read).firstOrNull { it.id == rowId }?.takeIf { it.isChecked } ?: return
            val changed = shop.uncheck(row, read, clock.instant())
            ui.update { it.copy(flashing = it.flashing - rowId) }
            if (changed.isEmpty()) return
            viewModelScope.launch { write(row, changed, checked = false) }
        }

        /** Each changed source through [ListRepository], on the list it's on now; a collaborator's tick meanwhile is kept. */
        private suspend fun write(
            row: CombinedItem,
            changed: List<ListItem>,
            checked: Boolean,
        ) {
            for (item in changed) {
                val list = row.sources.firstOrNull { it.first.id == item.id }?.second ?: continue
                val written = repository.setChecked(list, item.id, checked, signedOnPersonalLists = true) ?: continue
                if (list.listType == ListType.GROCERY) recorder.toggled(list, written)
            }
        }

        // Done and Finish

        /** Done Shopping: the summary, over the shop as it is now (iOS `onDone`). */
        public fun done() {
            showSummary(snapshot.value)
        }

        /** The summary over the shop as [read]: Done Shopping's, or the last collection's (iOS `openSummary`). */
        private fun showSummary(read: ShoppingSnapshot?) {
            val shop = session
            // The notification keeps the session's count for a few seconds (iOS `end(checkedCount:total:)`).
            if (read != null && shop != null) trip.done(shop.checkedCount(read), shop.totalCount(read))
            ui.update { it.copy(summary = true) }
        }

        /** Keep Shopping: back to the shop, and the notification starts again. */
        public fun keepShopping() {
            trip.keepShopping()
            ui.update { it.copy(summary = false) }
        }

        /**
         * Finish (iOS's summary button): once only, the trip's route is recorded for the primary list's store and every
         * permanent list still taking part is archived and cleared ([ShoppingTripFinisher], iOS `ShoppingTrip.finish`
         * over `session.sourceLists` with `session.totalCount` items); then shopping mode closes.
         */
        public fun finish(locale: Locale = Locale.getDefault()) {
            val read = snapshot.value
            val shop = session
            if (read == null || shop == null || tripFinished) {
                ui.update { it.copy(finished = true) }
                return
            }
            tripFinished = true
            val sequence = checkOffSequence
            checkOffSequence = emptyList()
            val lists = shop.sourceLists(read)
            val itemCount = shop.totalCount(read)
            viewModelScope.launch {
                finisher.finish(lists, sequence, itemCount, zone = deviceZone.current(), locale = locale)
                ui.update { it.copy(finished = true) }
            }
        }

        public companion object {
            /** How long a collected row stays on screen, washed green (iOS 0.5 s). */
            public const val FLASH_MILLIS: Long = ShoppingModeViewModel.FLASH_MILLIS
        }
    }
