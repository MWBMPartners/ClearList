package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import java.util.Locale
import java.util.UUID

/** One archived list as the Archive sheet shows it: the list and its counts. */
public data class ArchivedEntry(
    val list: ClearList,
    val stats: ListStats,
)

/**
 * The Archive sheet's lists (iOS `ArchivedListsView`, ViewsArchivedListsView.swift, fed by Home's archive query,
 * ViewsHomeView.swift:83-92): the archived lists and templates [scope] sees, most recently updated first, less any
 * waiting out a delete (iOS `isShown`), each with its counts. Its size is Home's "Archived lists (n)".
 */
public data class ArchiveContent(
    val entries: List<ArchivedEntry>,
) {
    val isEmpty: Boolean get() = entries.isEmpty()

    /** The entry for the copy [key] names, while it's still in the archive (the read-only view closes once it isn't). */
    public fun entry(key: ListKey): ArchivedEntry? = entries.firstOrNull { it.list.key == key }

    public companion object {
        public val EMPTY: ArchiveContent = ArchiveContent(emptyList())

        public fun of(
            archived: List<ClearList>,
            items: Map<ListKey, List<ListItem>>,
            scope: String,
            hidden: Set<UUID> = emptySet(),
            allLists: List<ClearList>? = null,
        ): ArchiveContent =
            ArchiveContent(
                // Stops are filed here by convention but never listed; orphans are, given every list ([allLists]) to find
                // them (`TripTree.archiveShown`, ViewsHomeView.swift:102-110, M5 design §3.3).
                (
                    allLists?.let { TripTree.archiveShown(archived.filter { it.isArchived }, it) }
                        ?: archived.filter { it.parentListId == null }
                ).filter { it.isArchived && it.isVisible(scope) && it.id !in hidden }
                    .sortedWith(compareByDescending<ClearList> { it.updatedAt }.thenBy { it.id.toString().uppercase() })
                    .map { list -> ArchivedEntry(list, ListStats(items[list.key].orEmpty(), list.budget)) },
            )
    }
}

/**
 * The read-only view of an archived list (iOS `ArchivedListDetailView`, ViewsArchivedListDetailView.swift): its
 * items as the list was left, grouped by aisle as on the list's screen, with a summary and each item's details.
 */
public object ArchivedListDetail {
    /**
     * "5 items · 3 collected · £12.40 estimated" (iOS `summary(of:)`, ViewsArchivedListDetailView.swift:113-123): the
     * estimate only when something is priced; null for an empty list, which the empty state speaks for. Crossed-out items
     * aren't counted, nor priced.
     */
    public fun summary(
        stats: ListStats,
        currencyCode: String,
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (stats.totalCount <= 0) return null
        val total = stats.countedCount
        val parts = mutableListOf("$total ${if (total == 1) "item" else "items"}", "${stats.checkedCount} collected")
        stats.estimatedTotal?.let { parts += "${CurrencyFormat.asCurrency(it, currencyCode, locale)} estimated" }
        return parts.joinToString(" · ")
    }

    /** An item's amount and price, whichever are set: ["2 L", "£1.50"] (iOS `details(of:)`). */
    public fun details(
        item: ListItem,
        currencyCode: String,
        locale: Locale = Locale.getDefault(),
    ): List<String> =
        listOf(
            QuantityFormat.text(item.quantity, item.unit, locale),
            item.estimatedPrice?.let { CurrencyFormat.asCurrency(it, currencyCode, locale) }.orEmpty(),
        ).filter { it.isNotEmpty() }

    /**
     * The items in aisle sections (iOS `ListDetailView.sections(of:aisleOrder:sortOrder: .category)`): collected and
     * uncollected together, in the list's store order ([learned] for its name when confident, else the default).
     */
    public fun sections(
        items: List<ListItem>,
        learned: LearnedStoreLayout?,
    ): List<ItemSection> = ListDetail.sections(items, ShoppingItemOrdering.preferredOrder(null, learned), ItemSortOrder.CATEGORY)
}
