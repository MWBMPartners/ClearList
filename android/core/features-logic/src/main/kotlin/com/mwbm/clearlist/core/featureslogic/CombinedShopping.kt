package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import java.util.Locale
import java.util.UUID

/** A list on the Start Shopping sheet and how much of it is still to get (iOS `uncheckedCount`). */
public data class ShoppingChoice(
    val list: ClearList,
    val uncheckedCount: Int,
)

/** Which lists the Start Shopping sheet offers and shops together (iOS `CombineShoppingSheet`, ViewsCombineShoppingSheet.swift:17-60). */
public object CombineShopping {
    /**
     * "Combine With" (iOS `combinableLists`): of the account's active [lists] (neither archived nor templates) and
     * their [items], every grocery list but [primaryId] that this user can edit and that has something still to get,
     * most recently updated first (iOS's `@Query` order).
     */
    public fun combinable(
        primaryId: UUID,
        lists: List<ClearList>,
        items: Map<ListKey, List<ListItem>>,
    ): List<ShoppingChoice> =
        lists
            // Everyday lists only: never a trip's stop (ViewsCombineShoppingSheet.swift:18, M5 design §3.3).
            .filter { it.id != primaryId && !it.isSharedViewer && it.listType == ListType.GROCERY && it.isEverydayList && !it.isTemplate }
            // Items still to get: crossed-out ones aren't (iOS `uncheckedCount`, ModelsList.swift:305-309).
            .map { list -> ShoppingChoice(list, items[list.key].orEmpty().count { it.isOpen }) }
            .filter { it.uncheckedCount > 0 }
            .sortedByDescending { it.list.updatedAt }

    /**
     * The lists a shop would take (iOS `selectedLists`): the current list first, so its name, emoji and colour lead,
     * then each chosen one in the sheet's order; never a view-only list.
     */
    public fun selected(
        primary: ShoppingChoice?,
        combinable: List<ShoppingChoice>,
        selectedIds: Set<UUID>,
    ): List<ShoppingChoice> = (listOfNotNull(primary) + combinable).filter { it.list.id in selectedIds && !it.list.isSharedViewer }
}

/** One aisle of a combined shop. */
public data class CombinedSection(
    val category: AisleCategory,
    val items: List<CombinedItem>,
)

/**
 * What combined shopping mode shows (iOS `CombinedShoppingModeView`'s derived data and what it hands
 * `ShoppingModeScaffold`, ViewsCombinedShoppingModeView.swift:30-96, 141-166): the merged rows ([rows], the session's
 * `allItems`); those still to get, plus any still flashing after a check-off, by aisle in the primary list's store
 * order ([sections]; each aisle's rows by name, as merged); the collected ones in the same order ([collected]); and
 * the header's and the summary's counts over every merged row. Unlike solo shopping there's no basket, no "Sorted by
 * your usual path" and no "Tell everyone".
 */
public data class CombinedShoppingContent(
    /** The lists still taking part, the primary first (iOS `sourceLists`); never empty. */
    val sourceLists: List<ClearList>,
    val rows: List<CombinedItem>,
    val sections: List<CombinedSection>,
    val collected: List<CombinedItem>,
    /** The aisle order the sections follow. */
    val aisleOrder: List<AisleCategory>,
    /** Rows ticked in the last half second: still on screen, washed green. */
    val flashing: Set<String>,
    /** Finish will clear a permanent list's collected items (iOS `clearsCollected`). */
    val clearsCollected: Boolean,
) {
    /** The header's "{c} of {t} items", the progress bar and the summary: the collected rows. */
    val checkedCount: Int get() = collected.size

    /** Every merged row (iOS `session.totalCount`). */
    val totalCount: Int get() = rows.size

    /** 0…1, as iOS clamps the bar; 0 with nothing to shop. */
    val progress: Double get() = if (totalCount > 0) (checkedCount.toDouble() / totalCount).coerceIn(0.0, 1.0) else 0.0

    /** The list whose name, emoji and colour lead (iOS `sourceLists.first`). */
    val primary: ClearList get() = sourceLists.first()

    /** The header's emoji (iOS `displayEmoji`). */
    val displayEmoji: String get() = primary.emoji

    /** The list's name when only one is left; null with two or more, which read "{n} lists combined" (iOS `displayName`). */
    val singleListName: String? get() = sourceLists.singleOrNull()?.name

    /** The primary list's colour (iOS `accentColorHex`). */
    val accentColorHex: String get() = primary.accentColorHex

    /**
     * What the ongoing notification shows (iOS `updateLiveActivity`, ViewsCombinedShoppingModeView.swift:255-260):
     * the merged rows, with the first aisle still to get as the current one (a row still flashing never holds it);
     * a tap on a row toggles its next source.
     */
    public fun liveState(
        remembered: Map<String, String> = emptyMap(),
        actor: ((ClearList) -> ItemActor)? = null,
    ): ShoppingLiveState {
        val current = sectionsOf(rows, emptySet(), aisleOrder).firstOrNull()?.let { it.category to it.items }
        return ShoppingLiveState.of(rows, current, remembered) { row -> actor == null || row.liveCanTickFor(actor) }
    }

    public companion object {
        /**
         * The content of [session] over [snapshot], in the order a manual [storeLayout] or a confident [learned]
         * route for the primary list's store gives, with [flashing] rows kept on screen; null once no list is left.
         */
        public fun of(
            session: CombinedShoppingSession,
            snapshot: ShoppingSnapshot,
            learned: LearnedStoreLayout? = null,
            flashing: Set<String> = emptySet(),
            storeLayout: StoreLayout? = null,
            locale: Locale = Locale.getDefault(),
        ): CombinedShoppingContent? {
            val lists = session.sourceLists(snapshot)
            if (lists.isEmpty()) return null
            val rows = session.allItems(snapshot, locale)
            val preferred = ShoppingItemOrdering.preferredOrder(storeLayout, learned)
            return CombinedShoppingContent(
                sourceLists = lists,
                rows = rows,
                sections = sectionsOf(rows, flashing, preferred),
                collected = rows.filter { it.isChecked },
                aisleOrder = preferred,
                flashing = flashing,
                // Over everything collected on the list, not only this shop's rows (iOS `checkedCount`).
                clearsCollected = lists.any { list -> list.isPermanent && snapshot.items[list.id].orEmpty().any { it.isChecked } },
            )
        }

        /** Rows still to get, plus [flashing] ones, grouped by aisle in route order (iOS `ShoppingItemOrdering.sections`, no sort). */
        private fun sectionsOf(
            rows: List<CombinedItem>,
            flashing: Set<String>,
            preferred: List<AisleCategory>,
        ): List<CombinedSection> {
            val grouped = rows.filter { !it.isChecked || it.id in flashing }.groupBy { it.category }
            return ListDetail.categories(preferred, grouped.keys).mapNotNull { category ->
                grouped[category]?.takeIf { it.isNotEmpty() }?.let { CombinedSection(category, it) }
            }
        }
    }
}
