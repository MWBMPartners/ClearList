package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.HomeFacts
import com.mwbm.clearlist.core.featureslogic.HomeFeedFacts
import com.mwbm.clearlist.core.featureslogic.NowNextEntries
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Gathers what V2's Home is worked out from (iOS `HomeFactsCollector.collect`, ServicesHomeFeed.swift): the lists as the widgets
 * see them, the trips' plans, the inbox's count and what was ticked off before. Everything is read and worked out on [io], and
 * nothing leaves the device.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
public class HomeFactsFeed(
    private val widgetData: Flow<ScopedWidgetData>,
    private val nowNext: Flow<NowNextData>,
    private val trees: (scope: String) -> Flow<List<TripTreeRows>>,
    private val inboxToReview: Flow<Int>,
    private val purchases: PurchaseHistoryStore,
    private val smartSuggestions: Flow<Boolean>,
    private val io: CoroutineDispatcher = Dispatchers.Default,
) {
    /**
     * The facts as of each moment [now] gives, and after each change. Saves come in bursts (sync, a shopping trip): after the
     * first answer, changes settle for [SETTLE_MILLIS] so cards don't jump about.
     */
    public fun facts(
        now: Flow<Instant>,
        zone: () -> ZoneId = ZoneId::systemDefault,
        locale: () -> Locale = Locale::getDefault,
    ): Flow<HomeFeedFacts> {
        var answered = false
        val stored =
            combine(
                widgetData,
                nowNext,
                widgetData.map { it.accountScope }.distinctUntilChanged().flatMapLatest { trees(it) },
                inboxToReview.distinctUntilChanged(),
                combine(purchases.checkOffCount(), smartSuggestions) { _, smart ->
                    if (smart) purchases.all() else emptyList()
                },
            ) { widgets, next, trips, inbox, bought -> Stored(widgets, next, trips, inbox, bought) }
        return combine(stored.debounce { if (answered) SETTLE_MILLIS else 0L }, now) { rows, at ->
            answered = true
            collect(rows, at, zone(), locale())
        }.distinctUntilChanged().flowOn(io)
    }

    private class Stored(
        val widgets: ScopedWidgetData,
        val nowNext: NowNextData,
        val trees: List<TripTreeRows>,
        val inbox: Int,
        val purchases: List<PurchaseRecord>,
    )

    private fun collect(
        rows: Stored,
        now: Instant,
        zone: ZoneId,
        locale: Locale,
    ): HomeFeedFacts {
        val data = rows.widgets.data
        val groceryId = data.groceryId.takeIf { it.isNotEmpty() }
        return HomeFeedFacts(
            lists = data.lists,
            nowNext = NowNextEntries.of(rows.nowNext.plans, rows.nowNext.trips, now.epochSecond, locale),
            trips =
                HomeFacts.trips(
                    rows.trees.flatMap { it.lists },
                    rows.trees.flatMap { it.items.entries }.associate { it.key to it.value },
                    rows.widgets.accountScope,
                    now,
                    zone,
                ),
            groceryID = data.lists.firstOrNull { it.id.equals(groceryId, ignoreCase = true) }?.id,
            inboxToReview = rows.inbox,
            stock = if (groceryId == null) emptyList() else HomeFacts.stock(rows.purchases, now),
        )
    }

    private companion object {
        const val SETTLE_MILLIS = 600L
    }
}
