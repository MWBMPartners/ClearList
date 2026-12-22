package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.HomeCard
import com.mwbm.clearlist.core.featureslogic.HomeFacts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import java.time.Clock
import java.time.ZoneId
import java.util.UUID

/**
 * "Milk may be running low" on a grocery list's own screen (iOS `HomeFactsCollector.runningLow`, ServicesHomeFeed.swift).
 * Worked out on this device; nothing is added until the person asks.
 */
public class RunningLow(
    private val widgetData: Flow<ScopedWidgetData>,
    private val purchases: PurchaseHistoryStore,
    private val smartSuggestions: Flow<Boolean>,
    private val store: HomeFeedStore,
    private val clock: Clock,
) {
    public fun cards(listId: UUID): Flow<List<HomeCard>> =
        combine(widgetData, purchases.checkOffCount(), smartSuggestions, store.prefs) { widgets, _, smart, prefs ->
            if (!smart) {
                emptyList()
            } else {
                HomeFacts.runningLow(
                    widgets.data.lists,
                    listId.toString(),
                    purchases.all(),
                    prefs,
                    clock.instant(),
                    ZoneId.systemDefault(),
                )
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** The same dismissal as Home's card. */
    public suspend fun dismiss(card: HomeCard) {
        store.change { it.dismiss(card, clock.instant()) }
    }
}
