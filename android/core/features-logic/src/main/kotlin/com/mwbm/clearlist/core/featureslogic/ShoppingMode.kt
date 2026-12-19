package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.UUID

/**
 * What solo shopping mode shows (iOS `ShoppingModeView`'s derived data and what it hands `ShoppingModeScaffold`,
 * ViewsShoppingModeView.swift:172-231, 313-321, 488-523): the list's items for the person filter, each id once
 * ([rows]); the ones still to get, plus any still flashing after a check-off, by aisle in the store's order (a manual
 * layout, else a confident learned route, else the default) with each aisle's rows in the list's order ([sections]);
 * the collected ones, most recently collected first ([collected]); and the header's count, which iOS takes over
 * the collected rows shown and the whole list ("1 of 4 items").
 */
public data class ShoppingModeContent(
    val list: ClearList,
    val rows: List<ListItem>,
    val sections: List<ItemSection>,
    val collected: List<ListItem>,
    /**
     * Every item on the list that counts, whoever it's for: crossed-out items aren't part of the trip (iOS
     * `list.countedCount`, ViewsShoppingModeView.swift:221).
     */
    val totalCount: Int,
    /** The aisle order the sections follow. */
    val aisleOrder: List<AisleCategory>,
    /** "Sorted by your usual path": a confident learned route orders the aisles and no manual layout is set. */
    val showsLearnedRoute: Boolean,
    /** Rows ticked in the last half second: still on screen, washed green. */
    val flashing: Set<UUID>,
) {
    /** The header's "{c} of {t} items" and the progress bar: the collected rows shown. */
    val checkedCount: Int get() = collected.size

    /** 0…1, as iOS clamps the bar; 0 for an empty list. */
    val progress: Double get() = if (totalCount > 0) (checkedCount.toDouble() / totalCount).coerceIn(0.0, 1.0) else 0.0

    /** The collected rows' estimated prices (iOS `basketPrices`): the basket line shows only when there is one. */
    val basketPrices: List<Double> get() = collected.mapNotNull { it.estimatedPrice }

    /** The basket's running total in exact pennies (iOS `moneySum`), or null with nothing priced collected. */
    val basketTotal: Double? get() = basketPrices.takeIf { it.isNotEmpty() }?.let(CurrencyFormat::sum)

    /** "of £40" beside the basket: a budget above nothing. */
    val budget: Double? get() = list.budget?.takeIf { it > 0 }

    /** A view-only copy shows the shop but nothing on it can be collected (iOS `canEdit: !list.isSharedViewer`). */
    val canEdit: Boolean get() = !list.isSharedViewer

    /** "Tell everyone you're shopping": a shared list this user can edit (iOS `tellEveryoneAction`). */
    val offersTellEveryone: Boolean get() = list.isSharedRemotely && !list.isSharedViewer

    /**
     * What the ongoing notification shows (iOS `updateLiveActivity`, ViewsShoppingModeView.swift:407-424): the
     * rows, with the first aisle that still has something to get as the current one; a row still flashing never
     * holds it on a finished aisle, nor a crossed-out row (the notification leaves them out).
     */
    public fun liveState(
        remembered: Map<String, String> = emptyMap(),
        actor: ItemActor? = null,
    ): ShoppingLiveState {
        val rows = rows.filter { !it.isCrossedOut }

        // A row the List Rules would refuse this person is drawn as text, not a button (iOS `liveActivityCanTick`).
        fun solo(item: ListItem) = SoloRow(item, list.id, canTick = actor == null || ShoppingTick.canTick(item, list, actor))
        val current =
            ShoppingItemOrdering
                .sections(rows, emptySet(), aisleOrder, BY_LIST_ORDER)
                .firstOrNull()
                ?.let { section -> section.category to section.items.map(::solo) }
        return ShoppingLiveState.of(rows.map(::solo), current, remembered)
    }

    public companion object {
        /** Each aisle's rows in the list's own order (iOS `by: { $0.sortOrder < $1.sortOrder }`). */
        public val BY_LIST_ORDER: Comparator<ListItem> = compareBy { it.sortOrder }

        /**
         * The content for [list] and its [items] (every item, as stored), shown for [filter], in the order a manual
         * [storeLayout] or a confident [learned] route gives, with [flashing] rows kept on screen.
         */
        public fun of(
            list: ClearList,
            items: List<ListItem>,
            filter: PersonFilter = PersonFilter.Everyone,
            learned: LearnedStoreLayout? = null,
            flashing: Set<UUID> = emptySet(),
            storeLayout: StoreLayout? = null,
        ): ShoppingModeContent {
            // Each id once (a shared row can briefly arrive twice), then the person filter (iOS `rows`).
            val rows = ListDetail.uniqueById(items).filter(filter::includes)
            val preferred = ShoppingItemOrdering.preferredOrder(storeLayout, learned)
            return ShoppingModeContent(
                list = list,
                rows = rows,
                sections = ShoppingItemOrdering.sections(rows, flashing, preferred, BY_LIST_ORDER),
                // A check-off without a time counts as long ago (iOS `.distantPast`).
                collected = rows.filter { it.isChecked }.sortedByDescending { it.checkedAt ?: Instant.MIN },
                totalCount = ListStats(items, list.budget).countedCount,
                aisleOrder = preferred,
                showsLearnedRoute = storeLayout == null && ShoppingItemOrdering.confidentRoute(learned) != null,
                flashing = flashing,
            )
        }
    }
}

/**
 * The overlay Done Shopping opens (iOS `ShoppingSummaryView` and the counts `onDone` takes,
 * ViewsShoppingModeView.swift:208-218, 256-274): "{c} of {t}" over the whole list as it was at Done, Scan Receipt
 * on grocery lists, and the note that Finish clears a permanent list's collected items.
 */
public data class ShoppingSummary(
    val collectedCount: Int,
    val totalCount: Int,
    val isGrocery: Boolean,
    val clearsCollected: Boolean,
) {
    public companion object {
        /** The summary for [list] and its [items] (every item, whoever it's for) at Done; crossed-out ones don't count (ViewsShoppingModeView.swift:347-348). */
        public fun of(
            list: ClearList,
            items: List<ListItem>,
        ): ShoppingSummary {
            val collected = items.count { it.isChecked }
            return ShoppingSummary(
                collectedCount = collected,
                totalCount = ListStats(items, list.budget).countedCount,
                isGrocery = list.listType == ListType.GROCERY,
                clearsCollected = list.isPermanent && collected > 0,
            )
        }
    }
}

/**
 * The check-off order Finish records for route learning (iOS `checkOffSequence`): the aisle of each item collected,
 * unless it's the aisle collected last. Unticking leaves it as it is, as on iOS.
 */
public fun List<AisleCategory>.afterCollecting(category: AisleCategory): List<AisleCategory> =
    if (lastOrNull() == category) this else this + category
