package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/** How a list detail section orders its items (iOS `ItemSortOrder`; the raw value is the menu label). */
public enum class ItemSortOrder(
    public val label: String,
) {
    CATEGORY("Category"),
    NAME("Name"),
    ADDED("Date Added"),
}

/** One aisle's items. */
public data class ItemSection(
    val category: AisleCategory,
    val items: List<ListItem>,
)

/** Which items the list shows: everyone's, one person's, or nobody's yet (iOS `PersonFilter`). */
public sealed interface PersonFilter {
    public fun includes(item: ListItem): Boolean

    public data object Everyone : PersonFilter {
        override fun includes(item: ListItem): Boolean = true
    }

    /** One person's items, by [AssignablePerson.id]. */
    public data class Person(
        val key: String,
    ) : PersonFilter {
        override fun includes(item: ListItem): Boolean = item.assigneeKey == key
    }

    public data object Nobody : PersonFilter {
        override fun includes(item: ListItem): Boolean = item.assigneeKey == null
    }

    public companion object {
        /** [filter], unless the person it names no longer has anything (iOS `activeFilter`). */
        public fun active(
            filter: PersonFilter,
            items: List<ListItem>,
        ): PersonFilter = if (filter is Person && items.none { it.assigneeKey == filter.key }) Everyone else filter
    }
}

/** The list detail screen's derived data (iOS `ListDetailView`, `ClearList` helpers, `ListViewSafety`). */
public object ListDetail {
    /** Aisles in [preferred] order first, then the default order, then any left, each once and only if present. */
    public fun categories(
        preferred: List<AisleCategory>,
        available: Set<AisleCategory>,
    ): List<AisleCategory> = (preferred + AisleCategory.defaultAisleOrder + AisleCategory.entries).filter { it in available }.distinct()

    /**
     * Groups items into aisle sections following [aisleOrder] (aisles it omits
     * follow in default order), sorting each section by [sortOrder]. Each id
     * appears once.
     */
    public fun sections(
        items: List<ListItem>,
        aisleOrder: List<AisleCategory>,
        sortOrder: ItemSortOrder,
    ): List<ItemSection> {
        val grouped = uniqueById(items).groupBy { it.category }
        return categories(aisleOrder, grouped.keys).map { category ->
            val rows = grouped.getValue(category)
            val sorted =
                when (sortOrder) {
                    ItemSortOrder.CATEGORY -> rows.sortedBy { it.sortOrder }
                    ItemSortOrder.NAME -> rows.sortedBy { it.name.lowercase() }
                    ItemSortOrder.ADDED -> rows.sortedBy { it.createdAt }
                }
            ItemSection(category, sorted)
        }
    }

    /** The unchecked items the filter shows, in aisle sections. */
    public fun uncheckedSections(
        items: List<ListItem>,
        filter: PersonFilter,
        aisleOrder: List<AisleCategory>,
        sortOrder: ItemSortOrder,
    ): List<ItemSection> = sections(items.filter { !it.isChecked && filter.includes(it) }, aisleOrder, sortOrder)

    /** The collected group: checked items the filter shows, most recently checked first. */
    public fun collected(
        items: List<ListItem>,
        filter: PersonFilter = PersonFilter.Everyone,
    ): List<ListItem> =
        uniqueById(items).filter { it.isChecked && filter.includes(it) }.sortedByDescending {
            it.checkedAt?.toEpochMilli()
                ?: Long.MIN_VALUE
        }

    /** Each id once (a merge can briefly hold two copies; duplicate ids break list diffing). */
    public fun uniqueById(items: List<ListItem>): List<ListItem> = items.distinctBy { it.id }

    /** Items in the order the list shows them; ties break on id, so snapshots are stable. */
    public fun orderedItems(items: List<ListItem>): List<ListItem> =
        items.sortedWith(compareBy<ListItem>({ it.sortOrder }, { it.id.toString().uppercase() }))

    /** A sort order after every existing item. */
    public fun nextSortOrder(items: List<ListItem>): Int = (items.maxOfOrNull { it.sortOrder } ?: -1) + 1

    /** Done and total for one assignee key (null: nobody's items). Crossed-out items count in neither. */
    public fun progress(
        key: String?,
        items: List<ListItem>,
    ): Pair<Int, Int> {
        val theirs = items.filter { it.assigneeKey == key && !it.isCrossedOut }
        return theirs.count { it.isChecked } to theirs.size
    }

    /**
     * Moves the ids the user actually saw, then reconciles with the list as it
     * is now: a collaborator may remove or check off an item mid-drag. Returns
     * the items whose sort order changed (numbered 0… within the aisle), or
     * nothing for an invalid drag or a viewer.
     */
    public fun reorder(
        list: ClearList,
        items: List<ListItem>,
        category: AisleCategory,
        renderedIds: List<UUID>,
        from: Set<Int>,
        to: Int,
    ): List<ListItem> {
        if (list.isSharedViewer ||
            from.isEmpty() ||
            from.any { it !in renderedIds.indices } ||
            to !in 0..renderedIds.size
        ) {
            return emptyList()
        }
        val moving = from.sorted().map { renderedIds[it] }
        val reordered = renderedIds.filterIndexed { index, _ -> index !in from }.toMutableList()
        val insertion = to - from.count { it < to }
        reordered.addAll(insertion, moving)
        val current = items.filter { !it.isChecked && it.category == category }.sortedBy { it.sortOrder }
        val byId = current.associateBy { it.id }
        val order = (reordered + current.map { it.id }).filter { it in byId }.distinct()
        return order.mapIndexedNotNull { index, id -> byId.getValue(id).takeIf { it.sortOrder != index }?.copy(sortOrder = index) }
    }

    /** The budget bar's fill: always finite and within 0…1. */
    public fun budgetDisplayRatio(ratio: Double): Double = if (ratio.isNaN()) 0.0 else ratio.coerceIn(0.0, 1.0)

    /** Lists in Home order: pinned first, then most recently updated, ties by id. */
    public fun inHomeOrder(lists: List<ClearList>): List<ClearList> =
        lists.sortedWith(
            compareBy<ClearList> { if (it.isPinned) 0 else 1 }
                .thenByDescending { it.updatedAt }
                .thenBy { it.id.toString().uppercase() },
        )
}

/** A list's counts and money (iOS `ClearList` computed properties). */
public data class ListStats(
    val items: List<ListItem>,
    val budget: Double?,
) {
    /** Every item, crossed out or not: what a template's "N items" copies (ModelsList.swift:308-311). */
    val totalCount: Int get() = items.size
    val checkedCount: Int get() = items.count { it.isChecked }

    /** Items still to get: neither checked nor crossed out ([ListItem.isOpen]); every "remaining" count (ModelsList.swift:275-279). */
    val uncheckedCount: Int get() = items.count { it.isOpen }

    /**
     * The items that count toward "c of t" and progress: every item but the crossed-out ones (a checked item always
     * counts, as a tick wins; ModelsList.swift:286-290).
     */
    val countedCount: Int get() = items.count { !it.isCrossedOut }

    /** 0…1, checked of counted, so crossed-out items are left out; 0 when nothing counts (ModelsList.swift:292-298). */
    val progress: Double get() {
        val counted = countedCount
        return if (counted == 0) 0.0 else checkedCount.toDouble() / counted
    }

    /**
     * Nothing left to get: every item is checked or crossed out (true for an empty list; callers that need items check
     * [totalCount]). Drives the "list is done" alert, as the server's `all_done` (ModelsList.swift:300-305).
     */
    val allCollected: Boolean get() = items.all { it.isChecked || it.isCrossedOut }

    /**
     * The sum of the priced items that count, or null when none has a price: crossed-out ones are left out (the budget
     * bar and widget spend, decision D7; ModelsList.swift:312-318).
     */
    val estimatedTotal: Double? get() =
        items
            .filter { !it.isCrossedOut }
            .mapNotNull { it.estimatedPrice }
            .takeIf { it.isNotEmpty() }
            ?.let(CurrencyFormat::sum)

    /** Spend toward the budget (0…1+), or null without a positive budget and a price. */
    val budgetUsageRatio: Double? get() {
        val b = budget?.takeIf { it > 0 } ?: return null
        val spent = estimatedTotal ?: return null
        return spent / b
    }

    /** Green below 80 %, orange from 80 %, red from 100 % (green without a ratio). */
    val budgetStatusColor: String get() {
        val ratio = budgetUsageRatio ?: return GREEN
        return when {
            ratio >= 1.0 -> RED
            ratio >= 0.8 -> ORANGE
            else -> GREEN
        }
    }

    public companion object {
        public const val GREEN: String = "#34C759"
        public const val ORANGE: String = "#FF9500"
        public const val RED: String = "#FF3B30"
    }
}

/** The list header's subtitle (iOS `ListDetailView` header). */
public object ListHeaderText {
    /** The other members: "you", "Aleesha", "Aleesha and Sam", "Aleesha and 3 others". */
    public fun others(otherNames: List<String>): String =
        when (otherNames.size) {
            0 -> "you"
            1 -> otherNames[0]
            2 -> "${otherNames[0]} and ${otherNames[1]}"
            else -> "${otherNames[0]} and ${otherNames.size - 1} others"
        }

    public fun verb(listType: ListType): String =
        when (listType) {
            ListType.TODO -> "to do"
            ListType.GENERAL -> "left"
            else -> "to get"
        }

    /** "8 items · Shared with Aleesha" (the native styles). */
    public fun nativeLine(
        total: Int,
        checked: Int,
        otherNames: List<String>?,
    ): String {
        val remaining = maxOf(0, total - checked)
        val items = "$remaining ${if (remaining == 1) "item" else "items"}"
        return if (otherNames == null) items else "$items · Shared with ${others(otherNames)}"
    }

    /** "8 to do · You and Aleesha" (the tinted styles). */
    public fun tintLine(
        total: Int,
        checked: Int,
        listType: ListType,
        otherNames: List<String>?,
    ): String {
        val remaining = maxOf(0, total - checked)
        val count =
            when {
                total == 0 -> "Nothing yet"
                remaining == 0 -> "All done"
                else -> "$remaining ${verb(listType)}"
            }
        return if (otherNames == null) count else "$count · You and ${others(otherNames)}"
    }

    /** "James is shopping now", "A and B are shopping now", "A and 2 others are shopping now" (iOS `ShoppingNowBanner.text`). */
    public fun shoppingNow(names: List<String>): String =
        when (names.size) {
            0 -> ""
            1 -> "${names[0]} is shopping now"
            2 -> "${names[0]} and ${names[1]} are shopping now"
            else -> "${names[0]} and ${names.size - 1} others are shopping now"
        }
}
