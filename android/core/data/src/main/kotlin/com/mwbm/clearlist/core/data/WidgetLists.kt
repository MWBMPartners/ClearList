package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetSnapshots
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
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
    /** Where the shared reading runs while anything collects it; null: no sharing. */
    sharing: CoroutineScope? = null,
) {
    public constructor(
        store: ListStore,
        emoji: RememberedEmoji,
        settings: AppSettings,
        accountScope: Flow<String>,
        sharing: CoroutineScope? = null,
    ) : this(
        store::activeLists,
        store::visibleItems,
        emoji.observe(),
        settings.flow(AppSetting.NATIVE_GROCERY_LIST_ID),
        accountScope,
        sharing,
    )

    private val reading: Flow<ScopedWidgetData> =
        accountScope
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                combine(lists(scope), items(scope), remembered, nativeGroceryListId) { lists, items, remembered, grocery ->
                    ScopedWidgetData(scope, WidgetSnapshots.of(ListDetail.inHomeOrder(lists), items, remembered, scope, grocery))
                }
            }.distinctUntilChanged()

    /** The lists with the account they were read for (the watch's snapshot names it, iOS `accountScope`). */
    public val scoped: Flow<ScopedWidgetData> =
        sharing?.let { reading.shareIn(it, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1) } ?: reading

    public val data: Flow<WidgetData> = scoped.map { it.data }.distinctUntilChanged()
}

/** [data] as read for the account [accountScope]. */
public data class ScopedWidgetData(
    val accountScope: String,
    val data: WidgetData,
)
