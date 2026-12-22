package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** How the stored rows become Home's facts (iOS `HomeFactsCollector`, ServicesHomeFeed.swift). Nothing is sent anywhere. */
public object HomeFacts {
    /** How far back a shopping habit is read. */
    public val STOCK_WINDOW: Duration = Duration.ofDays(180)

    /**
     * The account's live trips with their days, what is left to pack, and the plans on days still to come that overlap.
     * [lists] are each trip's root and stops, [items] their plans by list; [fallback] is the zone a trip without a place
     * reads in.
     */
    public fun trips(
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        accountScope: String,
        now: Instant,
        fallback: ZoneId,
    ): List<HomeTripFact> {
        val all = lists.distinctBy { it.id }
        val roots =
            all.filter { it.isItinerary && it.parentListId == null && !it.isArchived && !it.isTemplate && it.isVisible(accountScope) }
        return roots.mapNotNull { root ->
            val days = TripTree.tripDays(root.id, all, fallback)
            if (days.isEmpty()) return@mapNotNull null
            val trip = TripHubFacts(root, all, items, fallback)
            HomeTripFact(
                id = root.id.toString().lowercase(),
                name = root.name,
                emoji = root.emoji,
                accentColorHex = root.accentColorHex,
                startDay = days.first(),
                endDay = days.last(),
                zoneID = trip.zone(root).id,
                unpacked = trip.packing?.left ?: 0,
                clashes = trip.clashes(now),
            )
        }
    }

    /** What was ticked off in the last [STOCK_WINDOW], by name, for those ticked often enough to judge. */
    public fun stock(
        records: List<PurchaseRecord>,
        now: Instant,
    ): List<HomeStockFact> {
        val cutoff = now - STOCK_WINDOW
        return records
            .filter { it.purchasedAt >= cutoff && it.listName != null && it.itemName.isNotEmpty() }
            .groupBy { it.itemName }
            .filterValues { it.size >= StockEstimate.MIN_DAYS }
            .map { (name, bought) ->
                HomeStockFact(
                    name = name,
                    emoji = bought.firstNotNullOfOrNull { record -> record.emoji?.takeIf { it.isNotEmpty() } }.orEmpty(),
                    purchases = bought.map { it.purchasedAt },
                )
            }.sortedBy { it.name }
    }
}
