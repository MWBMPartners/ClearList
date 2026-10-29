package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

// The Basket Tracker's three screens (iOS ViewsBasketTrackerView.swift): the baskets' cards, Create Basket's form and a
// basket's detail, over J3c's `TrackedBasket` and `BasketTracker`.

/** A basket's card on the Basket Tracker (iOS `basketCard`, :113-146): its emoji, name, item count and today's cost. */
public data class BasketCard(
    val basket: TrackedBasket,
    /** The basket at the newest prices of the products that have one; null when none has (no cost shown). */
    val latestCost: Double?,
) {
    /** "N items": every tracked item, as iOS counts `trackedItems`. */
    val itemCount: Int get() = basket.items.size
}

/** The Basket Tracker's list (iOS `BasketTrackerView`). */
public object BasketTrackerList {
    /** A card for each of [baskets] (newest first, as stored), at the newest prices in [receiptsNewestFirst]. */
    public fun cards(
        baskets: List<TrackedBasket>,
        receiptsNewestFirst: List<Receipt>,
    ): List<BasketCard> {
        val latest = BasketCost.latestPrices(receiptsNewestFirst)
        return baskets.map { BasketCard(it, BasketTracker.latestCost(it, latest)) }
    }
}

/** A product picked in Create Basket (iOS `SelectedBasketItem`): its key, the name it was picked by, its emoji. */
public data class SelectedBasketItem(
    val id: UUID = UUID.randomUUID(),
    val normalizedName: String,
    val displayName: String,
    val emoji: String,
)

/**
 * Create Basket's form (iOS `CreateBasketSheet`'s `@State`, :153-338): the name, the emoji (free text, as iOS's field
 * is), the receipt search, the picked products in the order they were picked, and whether Quick Start still offers
 * the Weekly Essentials template.
 */
public data class CreateBasketForm(
    val name: String = "",
    val emoji: String = TrackedBasket.DEFAULT_EMOJI,
    val searchText: String = "",
    val selectedItems: List<SelectedBasketItem> = emptyList(),
    val showTemplate: Boolean = true,
) {
    /** Save is off until there's a name (any text, as iOS's `name.isEmpty` reads it) and at least one product. */
    val canSave: Boolean get() = name.isNotEmpty() && selectedItems.isNotEmpty()

    /** Quick Start shows until the template is used or a product is picked. */
    val showsQuickStart: Boolean get() = showTemplate && selectedItems.isEmpty()

    /** [name] picked by that name, keyed as a receipt line is ([ProductName.canonical]); nothing if that product is in. */
    public fun adding(
        name: String,
        emoji: String,
    ): CreateBasketForm {
        val key = ProductName.canonical(name)
        if (selectedItems.any { it.normalizedName == key }) return this
        return copy(selectedItems = selectedItems + SelectedBasketItem(normalizedName = key, displayName = name, emoji = emoji))
    }

    /** A chip's ✕. */
    public fun removing(id: UUID): CreateBasketForm = copy(selectedItems = selectedItems.filterNot { it.id == id })

    /** A search result tapped: the product added and the search cleared. */
    public fun picking(
        name: String,
        emoji: String,
    ): CreateBasketForm = adding(name, emoji).copy(searchText = "")

    /** "Use "Weekly Essentials" template": its name, 🛒, its ten products, and no more Quick Start. */
    public fun withWeeklyEssentials(): CreateBasketForm =
        TrackedBasket.weeklyEssentials.fold(
            copy(name = TrackedBasket.WEEKLY_ESSENTIALS_NAME, emoji = TrackedBasket.DEFAULT_EMOJI, showTemplate = false),
        ) { form, (name, emoji) -> form.adding(name, emoji) }

    /** What the search finds among [receiptItemNames] (key and emoji): the first eight, nothing while it's empty. */
    public fun matches(receiptItemNames: List<Pair<String, String>>): List<Pair<String, String>> =
        if (searchText.isEmpty()) emptyList() else BasketTracker.searchReceiptItems(searchText, receiptItemNames).take(MAX_MATCHES)

    /** The basket Save stores (iOS `saveBasket`): the form's name and emoji, made [now], its products in order. */
    public fun basket(now: Instant): TrackedBasket =
        TrackedBasket(
            name = name,
            emoji = emoji,
            createdAt = now,
            items =
                selectedItems.map {
                    TrackedBasketItem(normalizedItemName = it.normalizedName, displayName = it.displayName, emoji = it.emoji)
                },
        )

    public companion object {
        /** iOS `matches.prefix(8)`. */
        public const val MAX_MATCHES: Int = 8
    }
}

/** A tracked product's row on its basket's detail (iOS `itemsCard`): its newest price and store, or none ("—"). */
public data class BasketItemPrice(
    val item: TrackedBasketItem,
    val latest: BasketCost.LatestPrice?,
)

/** What a basket's detail shows for one period (iOS `BasketDetailView`, :346-644). */
public data class BasketDetailFigures(
    /** The like-for-like cost at each of the period's receipts that prices the basket, oldest first. */
    val points: List<BasketCost.Point>,
    /** Each tracked product with its newest price from every receipt, whatever the period. */
    val items: List<BasketItemPrice>,
    /** The highlights card's biggest rise, if anything rose over the period. */
    val biggestIncrease: BasketTracker.ItemChange?,
    /** The highlights card's best saving, if anything fell. */
    val bestSaving: BasketTracker.ItemChange?,
) {
    /** The chart and its figures need two points or more; else "Need more receipts to show trend". */
    val hasTrend: Boolean get() = points.size >= 2

    /** The newest cost, with the trend. */
    val latestCost: Double? get() = points.lastOrNull()?.takeIf { hasTrend }?.cost

    /** The change from the period's first cost to its last, in percent; none without a trend or from nothing. */
    val change: Double?
        get() {
            if (!hasTrend) return null
            val first = points.first().cost
            if (first <= 0) return null
            return (points.last().cost - first) / first * 100
        }

    /** Whether the highlights card shows: a rise or a saving to name. */
    val hasHighlights: Boolean get() = biggestIncrease != null || bestSaving != null
}

/** A basket's detail (iOS `BasketDetailView`). */
public object BasketDetail {
    /**
     * [basket]'s figures for [period] ending [now]: the cost over time and the highlights from the period's receipts
     * (`receiptDate` in its half-open range), each item's newest price from all of [receiptsNewestFirst].
     */
    public fun figures(
        basket: TrackedBasket,
        receiptsNewestFirst: List<Receipt>,
        period: TimePeriod,
        now: Instant,
        calendar: AnalyticsCalendar = AnalyticsCalendar(),
    ): BasketDetailFigures {
        val range = period.range(now, calendar)
        val inPeriod =
            receiptsNewestFirst
                .filter { it.receiptDate >= range.start && it.receiptDate < range.end }
                .sortedBy { it.receiptDate }
        val latest = BasketCost.latestPrices(receiptsNewestFirst)
        val (biggest, best) = BasketTracker.highlights(BasketTracker.itemPriceChanges(basket, inPeriod))
        return BasketDetailFigures(
            points = BasketTracker.costOverTime(basket, inPeriod),
            items = basket.items.map { BasketItemPrice(it, latest[it.normalizedItemName]) },
            biggestIncrease = biggest,
            bestSaving = best,
        )
    }

    /** The cost's change as its capsule writes it: "9%", whichever way it went (`String(format: "%.0f", abs(change))`). */
    public fun changeText(change: Double): String = AnalyticsText.fixed(abs(change), 0) + "%"
}
