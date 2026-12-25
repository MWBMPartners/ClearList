package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ItemActor
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.WidgetApprovals
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetSnapshots
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/**
 * The lists the home-screen widget shows, now and after every change (iOS ContentView `syncListsToAppGroup`, which
 * writes them to the App Group for the widget extension each time the app's lists change, ContentView.swift `syncListsToAppGroup`).
 * Android's widget runs in the app's process, so it reads them from the store itself: the signed-in account's open
 * lists in Home's order with their items, the emoji the person chose, and `clearlist.nativeGroceryListID` for the
 * grocery list. Equal readings are given once, so a write that changes nothing the widget shows redraws nothing.
 *
 * Given [sharing], one reading is shared by everything collecting the lists at once (the widget's redraws and the
 * watch follow them for the app's life), so each write is read and made into snapshots once; the newest reading is
 * kept for each new collector while any other is collecting, and none once nothing is, so the next collector reads
 * afresh. Without it, each collector reads for itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public class WidgetLists(
    /** The account's open lists ([ListStore.activeLists]). */
    private val lists: (scope: String) -> Flow<List<ClearList>>,
    /** The items of every list the account sees, by list ([ListStore.visibleItems]). */
    private val items: (scope: String) -> Flow<Map<ListKey, List<ListItem>>>,
    private val remembered: Flow<Map<String, String>>,
    private val nativeGroceryListId: Flow<String>,
    /** The account's scope now, then each change. */
    private val accountScope: Flow<String>,
    /**
     * Who the person is on a list for the item rules ([SharedListSyncEngine.itemActor]), and a change to what that gives (the
     * members state) so the widget follows a rules change (docs/widgets/DESIGN.md W10). Default (none): the person's share role on each list.
     */
    private val actors: Flow<((ClearList) -> ItemActor)?> = flowOf(null),
    /** The person's account id now (iOS `myUserIDForRules`), for who added, ticked and was given what. */
    private val me: () -> String? = { null },
    /** The Smart Inbox widget's one fact (W26), from the inbox's badge count; until the inbox feeds it, "off". */
    inbox: Flow<WidgetInboxSnapshot> = flowOf(WidgetInboxSnapshot(count = 0, enabled = false)),
    /**
     * The ids of items the person approved from the Chores widget that the server hasn't answered yet (W18): shown ticked and no
     * longer waiting, as iOS's optimistic snapshot does ([CompanionReviews.approved]).
     */
    private val approved: Flow<Set<String>> = flowOf(emptySet()),
    /** Where the shared reading runs while anything collects it; null: no sharing. */
    sharing: CoroutineScope? = null,
    /** An item's drawing for its name (the app reads the pictures; this module can't). */
    private val drawing: (String, AisleCategory, ListType) -> String? = { _, _, _ -> null },
    /** Pictures Next to Items: a change makes the snapshots again, so the widgets are republished. */
    private val pictures: Flow<Boolean> = flowOf(true),
) {
    public constructor(
        store: ListStore,
        emoji: RememberedEmoji,
        settings: AppSettings,
        accountScope: Flow<String>,
        sharing: CoroutineScope? = null,
        engine: SharedListSyncEngine? = null,
        auth: AuthClient? = null,
        inbox: Flow<WidgetInboxSnapshot> = flowOf(WidgetInboxSnapshot(count = 0, enabled = false)),
        approved: Flow<Set<String>> = flowOf(emptySet()),
        drawing: (String, AisleCategory, ListType) -> String? = { _, _, _ -> null },
    ) : this(
        store::activeLists,
        store::visibleItems,
        emoji.observe(),
        settings.flow(AppSetting.NATIVE_GROCERY_LIST_ID),
        accountScope,
        engine?.let { e ->
            e.membersState.map<_, ((ClearList) -> ItemActor)?> { { list: ClearList -> e.itemActor(list) } }
        } ?: flowOf(null),
        { auth?.currentUserId },
        inbox,
        approved,
        sharing,
        drawing,
        settings.flow(AppSetting.ITEM_PICTURES),
    )

    private val reading: Flow<ScopedWidgetData> =
        accountScope
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                // The emoji chosen and whether anything shows them, read together (`combine` takes five).
                val looks = combine(remembered, pictures, ::Pair)
                combine(lists(scope), items(scope), looks, nativeGroceryListId, actors) { lists, items, look, grocery, actor ->
                    val ordered = ListDetail.inHomeOrder(lists)
                    val data = WidgetSnapshots.of(ordered, items, look.first, scope, grocery, actor, me(), drawing, look.second)
                    ScopedWidgetData(scope, data, WidgetSnapshots.groups(WidgetSnapshots.visibleGroups(ordered, scope), data))
                }
            }.combine(approved) { read, ids -> if (ids.isEmpty()) read else read.copy(data = WidgetApprovals.show(read.data, ids)) }
            .distinctUntilChanged()

    /** The lists with the account they were read for (the watch's snapshot names it, iOS `accountScope`). */
    public val scoped: Flow<ScopedWidgetData> =
        sharing?.let { reading.shareIn(it, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1) } ?: reading

    public val data: Flow<WidgetData> = scoped.map { it.data }.distinctUntilChanged()

    /**
     * The groups the Group widget offers, and their visible lists in Home order (docs/widgets/DESIGN.md W9, W13): only group roots
     * this account can read, so a list-only member never learns a group's name.
     */
    public val groups: Flow<List<WidgetGroupSnapshot>> = scoped.map { it.groups }.distinctUntilChanged()

    /** The Smart Inbox widget's count and whether the account has the inbox (W26): counts only, never content. */
    public val inbox: Flow<WidgetInboxSnapshot> = inbox.distinctUntilChanged()
}

/** [data] as read for the account [accountScope]. */
public data class ScopedWidgetData(
    val accountScope: String,
    val data: WidgetData,
    /** The Group widget's groups (W9). */
    val groups: List<WidgetGroupSnapshot> = emptyList(),
)
