package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant

/** Ticking off a list's items from a scanned receipt (iOS `ReceiptCheckOff`). */
public object ReceiptCheckOff {
    /**
     * The list the scan came from, else the oldest active permanent grocery
     * list. [candidates] must already be sorted oldest first; [isAvailable] says
     * whether a list still exists. A list the user can't edit is never chosen.
     */
    public fun targetList(
        target: ClearList?,
        candidates: List<ClearList>,
        scope: String,
        isAvailable: (ClearList) -> Boolean,
    ): ClearList? {
        fun isEditable(list: ClearList) = isAvailable(list) && list.isVisible(scope) && !list.isSharedViewer
        if (target != null) return target.takeIf(::isEditable)
        return candidates.firstOrNull {
            // Everyday lists only (ViewsReceiptDetailView.swift:37, M5 design §3.3).
            it.isPermanent && it.isEverydayList && !it.isTemplate && it.listType == ListType.GROCERY && isEditable(it)
        }
    }

    /** Unchecked items whose product key matches one of the receipt lines' [ReceiptParser.matchKeys]. */
    public fun matches(
        items: List<ListItem>,
        receiptKeys: Set<String>,
    ): List<ListItem> = items.filter { !it.isChecked && ProductName.canonical(it.name) in receiptKeys }
}

/** The Buy Again sheet's rules (iOS `BuyAgainSheet.newItems`). */
public object BuyAgain {
    /**
     * One line per product, skipping anything already on the list. Both sides
     * compare by product key, so a re-added "Tesco Milk 2pt" still counts as on
     * the list. Savings, coupons and refunds are not products to buy again.
     */
    public fun newItems(
        receiptItems: List<ReceiptItem>,
        listNames: List<String>,
    ): List<ReceiptItem> {
        val taken = listNames.map(ProductName::canonical).toMutableSet()
        return receiptItems.filter { item ->
            if (!item.isPurchaseLine) return@filter false
            val keys = ReceiptParser.matchKeys(item.name, item.normalizedName)
            if (keys.any { it in taken }) return@filter false
            taken += keys
            true
        }
    }
}

/** A basket's cost over time (iOS `BasketCost`). */
public object BasketCost {
    public data class LatestPrice(
        val price: Double,
        val store: String,
    )

    public data class Observation(
        val date: Instant,
        /** Unit prices by product key. */
        val prices: List<Pair<String, Double>>,
    )

    public data class Point(
        val date: Instant,
        val cost: Double,
    )

    /** The newest unit price, and its store, for every product key. [receipts] must be newest first. */
    public fun latestPrices(receipts: List<Receipt>): Map<String, LatestPrice> {
        val latest = LinkedHashMap<String, LatestPrice>()
        for (receipt in receipts) {
            // Savings and refund lines are not the item's price.
            for (item in receipt.items) {
                if (item.isPurchaseLine &&
                    item.normalizedName !in latest
                ) {
                    latest[item.normalizedName] = LatestPrice(item.unitPrice, receipt.storeName)
                }
            }
        }
        return latest
    }

    /**
     * Like-for-like cost: the first point fixes the basket to the items priced
     * by then (at least half the tracked items), and every later point sums the
     * latest prices of only those, so an item first seen later can't look like
     * inflation. [observations] must be in date order.
     */
    public fun series(
        observations: List<Observation>,
        trackedNames: Set<String>,
    ): List<Point> {
        val latestPrices = LinkedHashMap<String, Double>()
        var basket: Set<String>? = null
        val points = mutableListOf<Point>()
        for (observation in observations) {
            val tracked = observation.prices.filter { it.first in trackedNames }
            if (tracked.isEmpty()) continue
            tracked.forEach { (name, price) -> latestPrices[name] = price }
            if (basket == null && latestPrices.size >= maxOf(1, trackedNames.size / 2)) basket = latestPrices.keys.toSet()
            val fixed = basket ?: continue
            if (tracked.none { it.first in fixed }) continue
            points += Point(observation.date, CurrencyFormat.sum(fixed.mapNotNull { latestPrices[it] }))
        }
        return points
    }
}

/** Upkeep of stored receipts at launch (iOS `ReceiptMaintenance`). Android never stored receipt photos, so only keys are rebuilt. */
public object ReceiptMaintenance {
    /** Bump when [ProductName.canonical] improves: stored keys are rebuilt once more. Same number as iOS. */
    public const val PRODUCT_KEYS_VERSION: Int = 1
    public const val PRODUCT_KEYS_VERSION_KEY: String = "clearlist.receiptProductKeysVersion"

    /** Whether keys stored under [storedVersion] need rebuilding. */
    public fun needsKeyRebuild(storedVersion: Int): Boolean = storedVersion < PRODUCT_KEYS_VERSION

    /** The canonical key for a stored [key] (or [name] when it has none), if it differs; null when nothing should change. */
    public fun rebuiltKey(
        key: String,
        name: String,
    ): String? {
        val rebuilt = ProductName.canonical(key.ifEmpty { name })
        return rebuilt.takeIf { it.isNotEmpty() && it != key }
    }
}
