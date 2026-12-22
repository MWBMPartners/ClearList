package com.mwbm.clearlist.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.GroupExpansion
import com.mwbm.clearlist.core.data.HomeCardsStore
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TravelDetectionService
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.UserCustomItemStore
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.ArchiveContent
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.HomeContent
import com.mwbm.clearlist.core.featureslogic.HomeListSections
import com.mwbm.clearlist.core.featureslogic.HomeRowSummary
import com.mwbm.clearlist.core.featureslogic.HomeTopCards
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.ListTemplates
import com.mwbm.clearlist.core.featureslogic.OpenListRequest
import com.mwbm.clearlist.core.featureslogic.PackingListGenerator
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.GroupError
import com.mwbm.clearlist.core.network.GroupText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/** The lists, templates and archive as stored for this screen's account, with their items. */
internal data class StoredLists(
    val active: List<ClearList>,
    val templates: List<ClearList>,
    val archived: List<ClearList>,
    val items: Map<ListKey, List<ListItem>>,
    val householdMe: String?,
) {
    /** What an open request can name: any list that isn't archived, templates too (iOS `requestedList`). */
    val open: List<ClearList> get() = active + templates

    /** Everything the screen has, for the deleter's availability check (lists hidden while a delete waits included). */
    val all: List<ClearList> get() = active + templates + archived
}

/** What the cards above the lists show (iOS `HomeView`, ViewsHomeView.swift:277-299). */
public data class HomeCards(
    /** The receipt Buy Again offers, or none. */
    val buyAgain: Receipt? = null,
    /** The trip to offer a packing list for (the first pending one, with Travel Detection on), or none. */
    val trip: DetectedTrip? = null,
    /** Lists finished half an hour ago, to archive (at most two). */
    val nudges: List<ClearList> = emptyList(),
)

/** What the Lists screen draws (iOS `HomeView`). */
public data class HomeState(
    /** False until the stored lists have been read once: nothing to show yet, rather than "No Lists Yet". */
    val loaded: Boolean,
    val content: HomeContent,
    /** The search box's text. */
    val query: String,
    /** The list waiting out its Undo window, for the Undo bar. */
    val pendingDelete: ListDeleter.Pending?,
    /** A shared list couldn't be deleted and is back: "Couldn't Delete List" with this message. */
    val deleteError: String?,
    val cards: HomeCards = HomeCards(),
    /** The first other member of each shared list, by list id (Tint's "· with Aleesha"). */
    val otherMembers: Map<UUID, String?> = emptyMap(),
    /** The list Compact's quick add chose; null: the primary grocery list. */
    val quickAddListId: UUID? = null,
    /** When the screen was last worked out (iOS reads the clock as it draws): ages ("1 hr ago"), Soft's greeting. */
    val now: Instant = Instant.EPOCH,
    /** The Archive sheet's lists, less any waiting out a delete (iOS passes Home's archive query and deleter). */
    val archive: ArchiveContent = ArchiveContent.EMPTY,
    /** Settings ▸ Currency, for the archived lists' estimates and prices. */
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
    /** The group cards the person collapsed, per device (§5.3 1); every other group is open. */
    val collapsedGroups: Set<UUID> = emptySet(),
    /** Why a move into or out of a group was refused (docs/groups/DESIGN.md D13, D14), until it is dismissed. */
    val groupMessage: String? = null,
) {
    /** "No results for …" replaces the lists while the search box isn't empty and nothing matched. */
    val showsNoResults: Boolean get() = HomeListSections.showsNoResults(query, content.sections)

    /** The lists Compact's quick add can add to: every one that isn't view-only (ViewsHomeView.swift:904). */
    val quickAddLists: List<ClearList> get() = content.lists.filter { !it.isSharedViewer && !it.isGroup }

    /** Where Compact's quick add puts items: the list chosen, else the primary grocery list (ViewsHomeView.swift:1748-1750). */
    val quickAddTarget: ClearList? get() =
        quickAddListId?.let { id -> quickAddLists.firstOrNull { it.id == id } } ?: content.primaryWritableList

    /** What a list's row says, from its counts. */
    public fun summary(list: ClearList): HomeRowSummary =
        HomeRowSummary.of(list, content.stats(list), content.yours(list), otherMembers[list.id])
}

/**
 * The Lists screen (iOS `HomeView`): this account's lists in iOS's order, search, counts, the cards above the
 * lists, every action a row offers, the list deleter, and the list Home is asked to open. One per account
 * generation, as the shell rebuilds the tabs for each; it reads the account it was made for and stays on it.
 */
@HiltViewModel
public class HomeViewModel
    @Inject
    constructor(
        store: ListStore,
        auth: AuthClient,
        private val settings: AppSettings,
        deleters: ListDeleterFactory,
        private val repository: ListRepository,
        private val trips: TripRepository,
        private val cardsStore: HomeCardsStore,
        private val engine: SharedListSyncEngine,
        private val rememberedEmoji: RememberedEmoji,
        private val aisleMemory: AisleMemoryStore,
        private val clock: Clock,
        private val travel: TravelDetectionService,
        /** Compact's quick add takes the usual amount from these (iOS `defaultAmount`). */
        private val purchases: PurchaseHistoryStore,
        /** And learns the typed name for "Your Items" (iOS `UserCustomItem.learn`). */
        private val customItems: UserCustomItemStore,
        /** Which group cards are collapsed, per device (docs/groups/DESIGN.md §5.3 1). */
        private val groupExpansion: GroupExpansion = GroupExpansion(),
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId
        private val query = MutableStateFlow("")

        /** Nudges dismissed while this screen lives (iOS keeps them for the session, `@State dismissedNudgeIDs`). */
        private val dismissedNudges = MutableStateFlow<Set<UUID>>(emptySet())
        private val quickAddListId = MutableStateFlow<UUID?>(null)

        private val stored: StateFlow<StoredLists?> =
            combine(
                store.activeLists(scope),
                store.templates(scope),
                store.archivedLists(scope),
                store.visibleItems(scope),
                store.householdMeName(),
                ::StoredLists,
            ).stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** Deletes with Undo; Home and the archive share it (iOS passes Home's deleter to `ArchivedListsView`). */
        public val deleter: ListDeleter = deleters.create(viewModelScope) { stored.value?.all.orEmpty() }

        /** The lists as Home shows them, with the search they were worked out for. */
        private class Shown(
            val lists: StoredLists?,
            val content: HomeContent,
            val query: String,
            val archive: ArchiveContent,
        )

        private val shown: Flow<Shown> =
            combine(stored, deleter.state, query) { lists, deletion, text ->
                val content =
                    lists?.let {
                        HomeContent.of(
                            it.active,
                            it.templates,
                            it.archived,
                            it.items,
                            scope,
                            deletion.hiddenIds,
                            text,
                            myUserId,
                            it.householdMe,
                            Locale.getDefault(),
                        )
                    } ?: HomeContent.EMPTY
                // Stops are filed in the archive but never listed there; orphaned ones (their trip isn't here) are (ViewsHomeView.swift:102-110).
                val archive =
                    lists?.let { ArchiveContent.of(it.archived, it.items, scope, deletion.hiddenIds, allLists = it.all) }
                        ?: ArchiveContent.EMPTY
                Shown(lists, content, text, archive)
            }

        private val cardInputs: Flow<CardInputs> =
            combine(
                cardsStore.latestReceipt(),
                cardsStore.pendingTrips(),
                settings.flow(AppSetting.BUY_AGAIN_DISMISSED_RECEIPT_ID),
                settings.flow(AppSetting.TRAVEL_DETECTION_ENABLED),
                dismissedNudges,
                ::CardInputs,
            )

        private val members: Flow<Map<UUID, String?>> =
            engine.members.map { byList ->
                byList.mapValues { (_, rows) ->
                    HomeRowSummary.otherMember(rows.map { ListMember(it.userId, it.role, it.displayName) }, myUserId)
                }
            }

        private class ScreenChoices(
            val quickAddTarget: UUID?,
            val currency: String,
            val collapsedGroups: Set<UUID>,
            val groupMessage: String?,
        )

        private val groupMessage = MutableStateFlow<String?>(null)

        private val screenChoices: Flow<ScreenChoices> =
            combine(quickAddListId, settings.flow(AppSetting.CURRENCY_CODE), groupExpansion.collapsed, groupMessage, ::ScreenChoices)

        public val state: StateFlow<HomeState> =
            combine(shown, deleter.state, cardInputs, members, screenChoices) { home, deletion, cards, others, choices ->
                // Read at each change, as iOS reads the clock as it draws: ages, the nudges' half hour, the greeting.
                val now = clock.instant()
                HomeState(
                    loaded = home.lists != null,
                    content = home.content,
                    query = home.query,
                    pendingDelete = deletion.pending,
                    deleteError = deletion.errorMessage,
                    cards = cards.resolve(home.content, now),
                    otherMembers = others,
                    quickAddListId = choices.quickAddTarget,
                    now = now,
                    archive = home.archive,
                    currencyCode = choices.currency,
                    collapsedGroups = choices.collapsedGroups,
                    groupMessage = choices.groupMessage,
                )
            }.stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                HomeState(loaded = false, HomeContent.EMPTY, "", pendingDelete = null, deleteError = null),
            )

        /**
         * The lists to open, as `clearlist.openListID` names them (a widget, a link, a join, a notification;
         * ViewsHomeView.swift:364-377): each once it's on this device and active, retried on every change to the
         * stored lists, the request cleared once it's used and dropped if it hasn't resolved after
         * [OpenListRequest.EXPIRY]. Ids compare ignoring case. Collect while the Lists tab shows, and open each.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        public val openRequests: Flow<UUID> =
            channelFlow {
                launch {
                    settings.flow(AppSetting.OPEN_LIST_ID).collectLatest { id ->
                        if (id.isEmpty()) return@collectLatest
                        delay(OpenListRequest.EXPIRY)
                        if (settings[AppSetting.OPEN_LIST_ID] == id) clearOpenRequest()
                    }
                }
                // A widget link's request for the list's screen (add, shop, review) is dropped with it if that list never opens.
                launch {
                    settings.flow(AppSetting.OPEN_LIST_ACTION).collectLatest { stored ->
                        if (stored.isEmpty()) return@collectLatest
                        delay(OpenListRequest.EXPIRY)
                        if (settings[AppSetting.OPEN_LIST_ACTION] == stored) {
                            try {
                                settings.set(AppSetting.OPEN_LIST_ACTION, "")
                            } catch (_: IOException) {
                                // Not saved: the next list that opens finds none for it.
                            }
                        }
                    }
                }
                settings
                    .flow(AppSetting.OPEN_LIST_ID)
                    .flatMapLatest { id ->
                        // A stop's id (a shared trip's alert) opens its trip: the stop isn't among Home's lists, so it's looked up.
                        val stop = Ids.parse(id)?.let { store.observeList(it, scope) } ?: flowOf(null)
                        combine(stored.filterNotNull(), stop) { lists, stop ->
                            OpenListRequest.resolve(id, lists.open, scope, stop)?.let { id to it.id }
                        }
                    }.distinctUntilChanged()
                    .filterNotNull()
                    .map { (_, listId) -> listId }
                    .collect { listId ->
                        clearOpenRequest()
                        send(listId)
                    }
            }

        public fun search(text: String) {
            query.value = text
        }

        // List actions (ViewsHomeView.swift:1247-1311, 1262-1336). Each acts on the copy the row shows; a list sync
        // removed meanwhile is left alone by the repository.

        /**
         * Deletes a group (docs/groups/DESIGN.md D17): [keepLists] leaves its lists as ordinary lists (a personal group detaches them
         * here; the server detaches a shared group's), otherwise each is deleted first by the normal list delete.
         */
        public fun deleteGroup(
            group: ClearList,
            inGroup: List<ClearList>,
            keepLists: Boolean,
        ) {
            viewModelScope.launch {
                if (keepLists) {
                    if (!group.isSharedRemotely) {
                        for (list in inGroup) {
                            repository.editList(
                                list,
                            ) { it.copy(groupId = null, rulesFollowGroup = true) }
                        }
                    }
                } else {
                    for (list in inGroup) repository.deleteList(list)
                }
                repository.deleteList(group)
            }
        }

        /**
         * Moves [list] into [group] (§5.3 4): a personal group is a local change that starts by following the group's rules; a shared one
         * goes through the server ([SharedListSyncEngine.moveListIntoGroup]), and a refusal is said as the server's words.
         */
        /** "Kept for later" is private: never offered for a group. */
        public fun isKept(list: ClearList): Boolean = repository.isKept(list)

        public fun moveToGroup(
            list: ClearList,
            group: ClearList,
        ) {
            if (repository.isKept(list)) return
            viewModelScope.launch {
                if (!group.isSharedRemotely) {
                    repository.editList(list) { it.copy(groupId = group.id, rules = group.rules, rulesFollowGroup = true) }
                    return@launch
                }
                try {
                    engine.moveListIntoGroup(list.id, group.id)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    groupMessage.value = e.text() ?: GroupText.TRY_AGAIN
                } catch (_: Exception) {
                    groupMessage.value = GroupText.OFFLINE
                }
            }
        }

        /** Takes [list] out of its group (§5.3 4): it keeps its current rules as its own (D14, D31). */
        public fun removeFromGroup(list: ClearList) {
            viewModelScope.launch {
                if (!list.isSharedRemotely) {
                    repository.editList(list) { it.copy(groupId = null, rulesFollowGroup = true) }
                    return@launch
                }
                try {
                    engine.moveListOutOfGroup(list.id)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    groupMessage.value = e.text() ?: GroupText.TRY_AGAIN
                } catch (_: Exception) {
                    groupMessage.value = GroupText.OFFLINE
                }
            }
        }

        public fun dismissGroupMessage() {
            groupMessage.value = null
        }

        /** The group card's chevron: collapses an open group and opens a collapsed one, kept on this device. */
        public fun toggleGroup(id: UUID) {
            groupExpansion.toggle(id)
        }

        /** The shared groups whose channel this screen holds (docs/groups/DESIGN.md §5.2): those Home shows, live. */
        private val heldGroups = HashSet<UUID>()

        init {
            // A group's channel is open while Home shows the group: a list added to it, taken out of it or a rule changed arrives live.
            viewModelScope.launch {
                stored
                    .filterNotNull()
                    .map { lists -> lists.active.filter { it.isGroup && it.isSharedRemotely && it.shareRole != ShareRole.REVOKED } }
                    .distinctUntilChanged { old, new -> old.map { it.id } == new.map { it.id } }
                    .collect { groups ->
                        val ids = groups.mapTo(HashSet()) { it.id }
                        for (gone in heldGroups.filter { it !in ids }) engine.unsubscribe(gone)
                        heldGroups.retainAll(ids)
                        for (group in groups) if (heldGroups.add(group.id)) engine.subscribe(group)
                    }
            }
        }

        override fun onCleared() {
            heldGroups.forEach(engine::unsubscribe)
            heldGroups.clear()
        }

        /** Swipe right or the menu: Pin / Unpin. */
        public fun togglePin(list: ClearList) {
            viewModelScope.launch { repository.setPinned(list, !list.isPinned) }
        }

        /** Swipe right or the menu: Lock / Unlock (Make Permanent / Remove Permanent). */
        public fun togglePermanent(list: ClearList) {
            viewModelScope.launch { repository.setPermanent(list, !list.isPermanent) }
        }

        /** The archive dialog's choice: one of [ClearList.archiveReasons], or none. */
        public fun archive(
            list: ClearList,
            reason: String?,
        ) {
            viewModelScope.launch { repository.archive(list, reason) }
        }

        /** "Rename List" → Save: trimmed; a blank name changes nothing. */
        public fun rename(
            list: ClearList,
            name: String,
        ) {
            viewModelScope.launch { repository.rename(list, name) }
        }

        /** "Clear {n} Collected". */
        public fun clearCollected(list: ClearList) {
            viewModelScope.launch { repository.clearCollected(list) }
        }

        public fun delete(list: ClearList): Unit = deleter.delete(list)

        public fun undoDelete(): Unit = deleter.undo()

        /** Leaving the foreground ends the Undo window now, so a waiting deletion can't outlive the app. */
        public fun commitDelete(): Unit = deleter.commit()

        public fun dismissDeleteError(): Unit = deleter.dismissError()

        // The archive (iOS `ArchivedListsView`, ViewsArchivedListsView.swift): delete is [delete], Home's deleter.

        /** Restore (the row's pill, a swipe right or the read-only view): an open list again, no "done" nudge. */
        public fun restore(list: ClearList) {
            viewModelScope.launch { repository.restoreFromArchive(list) }
        }

        /**
         * The route learned for [list]'s store, which orders the read-only view's aisles as the list's own screen does
         * (iOS `ShoppingTrip.learnedLayout(for:in:)`).
         */
        public suspend fun learnedLayout(list: ClearList): LearnedStoreLayout? =
            aisleMemory.learnedLayout(ShoppingTrip.storeName(list, null))

        /** The emoji the person chose per item name: only those show on the read-only view's rows (iOS `ItemEmoji.shown`). */
        public suspend fun rememberedEmoji(): Map<String, String> = rememberedEmoji.remembered()

        // Templates (ViewsHomeView.swift:1153-1167, 1167-1262, 1401-1460).

        /**
         * The "Start List" prompt → Start (iOS `TemplateStartRequest.start`): a new list copied from [template] as stored
         * now, named [name] (a blank one keeps the template's), every item unticked. Returns it, to open; null, with
         * nothing made, when the template went while the prompt was up.
         */
        public suspend fun startFromTemplate(
            template: ClearList,
            name: String,
        ): ClearList? = repository.startList(template) { stored, items -> ListTemplates.startList(stored, items, name, clock.instant()) }

        /** The template [id] names, as stored now (the list screen's Start List prompt names it). */
        public fun template(id: UUID): ClearList? = stored.value?.templates?.firstOrNull { it.id == id }

        /** "Save Copy as Template": the list stays, a template copied from it appears under Templates. */
        public fun saveCopyAsTemplate(list: ClearList) {
            viewModelScope.launch { repository.saveAsTemplate(list) }
        }

        /** "Move to Templates": the list itself becomes a template (not a shared list). */
        public fun moveToTemplates(list: ClearList) {
            viewModelScope.launch { repository.moveToTemplates(list) }
        }

        /** A template's "Move to Lists". */
        public fun moveToLists(template: ClearList) {
            viewModelScope.launch { repository.moveToLists(template) }
        }

        // The cards.

        /** Buy Again's ✕: this receipt's card stays away; a newer receipt brings it back (iOS keeps its upper-case id). */
        public fun dismissBuyAgain(receipt: Receipt) {
            viewModelScope.launch {
                try {
                    settings.set(AppSetting.BUY_AGAIN_DISMISSED_RECEIPT_ID, receipt.id.toString().uppercase(Locale.ROOT))
                } catch (_: IOException) {
                    // Not saved: the card stays, as if the tap was missed.
                }
            }
        }

        /** A nudge's ✕, or its Archive (which then asks for a reason): gone for this session. */
        public fun dismissNudge(list: ClearList) {
            dismissedNudges.value += list.id
        }

        /**
         * The calendar scan Home runs each time it shows (iOS `HomeView`'s `.task`, ViewsHomeView.swift:378-385): with
         * Calendar Scanning on and the calendar readable, the next 60 days' trips never suggested before are kept, and
         * the first pending one shows as the trip card.
         */
        public fun scanCalendar() {
            viewModelScope.launch {
                if (settings[AppSetting.TRAVEL_DETECTION_ENABLED] && travel.hasCalendarAccess()) travel.scanAndSave()
            }
        }

        public fun dismissTrip(trip: DetectedTrip) {
            viewModelScope.launch { cardsStore.dismissTrip(trip.id) }
        }

        /**
         * "Create Packing List" (iOS `createPackingList`): the generated list with the person's own emoji for its
         * items, stored as a new personal list, the trip marked as made into it. Returns the list, to open.
         */
        public suspend fun createPackingList(trip: DetectedTrip): ClearList {
            val remembered = rememberedEmoji.remembered()
            val (list, items) =
                PackingListGenerator.generate(trip, ZoneId.systemDefault(), clock.instant()) { name ->
                    EmojiMemory.customEmoji(name, remembered)
                }
            val created = repository.createList(list, items)
            cardsStore.markTripConverted(trip.id, created.id)
            return created
        }

        // Compact's quick add (ViewsHomeView.swift:1736-1809).

        public fun chooseQuickAddList(list: ClearList) {
            quickAddListId.value = list.id
        }

        /**
         * Adds [name] to [list] as the add bar does (iOS `ListDetailView.addItem(named:to:smartSuggestions:in:)`,
         * ViewsListDetailView.swift:1640-1645): trimmed, the person's own emoji for it and the catalog's aisle, the
         * usual amount from purchase history with Smart Quantity Suggestions on (an amount typed with the name instead,
         * F3 §1), placed last, and learnt for "Your Items". False when nothing was added (a blank name, a view-only or
         * gone list), so the field keeps its text.
         */
        public suspend fun quickAdd(
            name: String,
            list: ClearList,
        ): Boolean = quickAddItem(name, list) != null

        /** As [quickAdd], with the item added (V2's Home says which). */
        public suspend fun quickAddItem(
            name: String,
            list: ClearList,
        ): ListItem? {
            if (name.isBlank() || list.isSharedViewer) return null
            val typed = ListAdd.typed(name, list)
            val itemName = typed?.name ?: name
            val amount = typed?.let { AmountDefault(it.quantity, it.unit) }
            val remembered = rememberedEmoji.remembered()
            val smart = settings[AppSetting.SMART_SUGGESTIONS]
            val history = purchases.records(itemName)
            val now = clock.instant()
            val added =
                repository
                    .addItems(list) { current, items ->
                        listOfNotNull(ListAdd.newItem(itemName, current, items, remembered, history, smart, amount = amount, now = now))
                    }.firstOrNull() ?: return null
            customItems.learn(added.name, added.emoji, added.category, list.listType, now)
            return added
        }

        private suspend fun clearOpenRequest() {
            try {
                settings.set(AppSetting.OPEN_LIST_ID, "")
            } catch (_: IOException) {
                // Not saved: it isn't opened twice (the pair is seen once), and its expiry tries again.
            }
        }

        private data class CardInputs(
            val latestReceipt: Receipt?,
            val pendingTrips: List<DetectedTrip>,
            val dismissedReceiptId: String,
            val travelDetection: Boolean,
            val dismissedNudges: Set<UUID>,
        ) {
            fun resolve(
                content: HomeContent,
                now: Instant,
            ) = HomeCards(
                buyAgain = HomeTopCards.buyAgain(latestReceipt, dismissedReceiptId, content.primaryWritableList, now),
                trip = pendingTrips.firstOrNull()?.takeIf { travelDetection },
                nudges = HomeTopCards.completionNudges(content.lists, content::stats, dismissedNudges, now),
            )
        }
    }
