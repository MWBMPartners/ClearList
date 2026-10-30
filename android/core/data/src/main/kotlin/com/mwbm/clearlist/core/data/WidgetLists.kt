package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetSnapshots
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/**
 * The lists the home-screen widget shows, now and after every change (iOS ContentView `syncListsToAppGroup`, which
 * writes them to the App Group for the widget extension each time the app's lists change, ContentView.swift:360-404).
 * Android's widget runs in the app's process, so it reads them from the store itself: the signed-in account's open
 * lists in Home's order with their items, the emoji the person chose, and `clearlist.nativeGroceryListID` for the
 * grocery list. Equal readings are given once, so a write that changes nothing the widget shows redraws nothing.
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
) {
    public constructor(
        store: ListStore,
        emoji: RememberedEmoji,
        settings: AppSettings,
        accountScope: Flow<String>,
    ) : this(store::activeLists, store::visibleItems, emoji.observe(), settings.flow(AppSetting.NATIVE_GROCERY_LIST_ID), accountScope)

    /** The lists with the account they were read for (the watch's snapshot names it, iOS `accountScope`). */
    public val scoped: Flow<ScopedWidgetData> =
        accountScope
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                combine(lists(scope), items(scope), remembered, nativeGroceryListId) { lists, items, remembered, grocery ->
                    ScopedWidgetData(scope, WidgetSnapshots.of(ListDetail.inHomeOrder(lists), items, remembered, scope, grocery))
                }
            }.distinctUntilChanged()

    public val data: Flow<WidgetData> = scoped.map { it.data }.distinctUntilChanged()
}

/** [data] as read for the account [accountScope]. */
public data class ScopedWidgetData(
    val accountScope: String,
    val data: WidgetData,
)
