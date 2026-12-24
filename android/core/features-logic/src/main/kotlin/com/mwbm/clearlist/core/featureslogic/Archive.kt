package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import java.util.Locale
import java.util.UUID

/**
 * One archived list as the Archive sheet shows it: the list and its counts. [memberCount] is a group's number of lists. [through] is the
 * archived group a list that isn't archived itself is read as archived by (docs/groups/DESIGN.md D16): it has no Restore of its own,
 * and restoring it restores that group.
 */
public data class ArchivedEntry(
    val list: ClearList,
    val stats: ListStats,
    val memberCount: Int? = null,
    val through: ClearList? = null,
) {
    /** The list a Restore on this entry brings back: the list, or the archived group it is read through. */
    val restores: ClearList get() = through ?: list
}

/** A line of the Archive sheet: a group's heading over its archived lists, or an entry, [nested] when it sits under a group's line. */
public sealed interface ArchiveRow {
    public data class Header(
        val group: ClearList,
    ) : ArchiveRow

    public data class Line(
        val entry: ArchivedEntry,
        val nested: Boolean,
    ) : ArchiveRow
}

/**
 * The Archive sheet's lists (iOS `ArchivedListsView`, ViewsArchivedListsView.swift, fed by Home's archive query,
 * ViewsHomeView.swift:83-92): the archived lists and templates [scope] sees, most recently updated first, less any
 * waiting out a delete (iOS `isShown`), each with its counts. Its size is Home's "Archive (n)".
 *
 * Lists in a group show under it (docs/groups/DESIGN.md D16, §5.3): an archived group is a line with its lists beneath it, read as
 * archived though only its root is ([members]); an archived list of a group that isn't archived sits under a heading with the group's
 * name. [rows] is that layout; [entries] stays the archived lists alone, for the count and the lookups.
 */
public data class ArchiveContent(
    val entries: List<ArchivedEntry>,
    val rows: List<ArchiveRow> = entries.map { ArchiveRow.Line(it, nested = false) },
    val members: List<ArchivedEntry> = emptyList(),
) {
    val isEmpty: Boolean get() = entries.isEmpty()

    /** The entry for the copy [key] names, while it's still in the archive (the read-only view closes once it isn't). */
    public fun entry(key: ListKey): ArchivedEntry? =
        entries.firstOrNull { it.list.key == key } ?: members.firstOrNull { it.list.key == key }

    public companion object {
        public val EMPTY: ArchiveContent = ArchiveContent(emptyList())

        /** The ids of the archived groups [scope] sees (not waiting out a delete): the lists inside them leave Home. */
        public fun archivedGroupIds(
            archived: List<ClearList>,
            scope: String,
            hidden: Set<UUID> = emptySet(),
        ): Set<UUID> = archived.filter { it.isGroup && it.isArchived && it.isVisible(scope) && it.id !in hidden }.mapTo(HashSet()) { it.id }

        public fun of(
            archived: List<ClearList>,
            items: Map<ListKey, List<ListItem>>,
            scope: String,
            hidden: Set<UUID> = emptySet(),
            allLists: List<ClearList>? = null,
        ): ArchiveContent {
            val shown =
                (
                    // Stops are filed here by convention but never listed; orphans are, given every list ([allLists]) to find
                    // them (`TripTree.archiveShown`, ViewsHomeView.swift:102-110, M5 design §3.3).
                    allLists?.let { TripTree.archiveShown(archived.filter { it.isArchived }, it) }
                        ?: archived.filter { it.parentListId == null }
                ).filter { it.isArchived && it.isVisible(scope) && it.id !in hidden }
                    .sortedWith(compareByDescending<ClearList> { it.updatedAt }.thenBy { it.id.toString().uppercase() })

            fun statsOf(list: ClearList) = ListStats(items[list.key].orEmpty(), list.budget)
            val live = allLists.orEmpty().filter { !it.isTemplate && it.isVisible(scope) && it.id !in hidden && it.parentListId == null }
            val folders = GroupLogic.folders(live + shown)
            val inGroup = live.filter { !it.isGroup }.groupBy { GroupLogic.folderOf(it, folders) }
            val groupsById = shown.filter { it.isGroup }.associateBy { it.id }
            val liveGroups = live.filter { it.isGroup && !it.isArchived }.associateBy { it.id }

            fun entryOf(list: ClearList): ArchivedEntry =
                if (list.isGroup) {
                    ArchivedEntry(list, statsOf(list), memberCount = inGroup[list.id].orEmpty().size)
                } else {
                    ArchivedEntry(list, statsOf(list))
                }
            val entries = shown.map(::entryOf)
            val entryById = entries.associateBy { it.list.id }
            val members = ArrayList<ArchivedEntry>()

            // A unit is a line and what sits under it, ordered by its newest list (the sheet's order: most recently updated first).
            class Cluster(
                val at: java.time.Instant,
                val id: String,
                val rows: List<ArchiveRow>,
            )
            val units = ArrayList<Cluster>()
            val placed = HashSet<UUID>()
            for (root in shown.filter { it.isGroup }) {
                val rows = ArrayList<ArchiveRow>()
                rows += ArchiveRow.Line(entryById.getValue(root.id), nested = false)
                for (member in inGroup[root.id].orEmpty()) {
                    placed += member.id
                    val own = entryById[member.id]
                    if (own != null) {
                        rows += ArchiveRow.Line(own, nested = true)
                    } else {
                        val read = ArchivedEntry(member, statsOf(member), through = root)
                        members += read
                        rows += ArchiveRow.Line(read, nested = true)
                    }
                }
                units += Cluster(root.updatedAt, root.id.toString().uppercase(), rows)
            }
            val byLiveGroup =
                entries
                    .filter {
                        !it.list.isGroup && it.list.id !in placed && GroupLogic.folderOf(it.list, folders) in liveGroups
                    }.groupBy { GroupLogic.folderOf(it.list, folders) }
            for ((groupId, grouped) in byLiveGroup) {
                val group = liveGroups.getValue(groupId!!)
                grouped.forEach { placed += it.list.id }
                units +=
                    Cluster(
                        grouped.maxOf { it.list.updatedAt },
                        groupId.toString().uppercase(),
                        listOf<ArchiveRow>(ArchiveRow.Header(group)) + grouped.map { ArchiveRow.Line(it, nested = true) },
                    )
            }
            for (entry in entries) {
                if (entry.list.isGroup || entry.list.id in placed) continue
                units +=
                    Cluster(
                        entry.list.updatedAt,
                        entry.list.id
                            .toString()
                            .uppercase(),
                        listOf(ArchiveRow.Line(entry, nested = false)),
                    )
            }
            val rows = units.sortedWith(compareByDescending<Cluster> { it.at }.thenBy { it.id }).flatMap { it.rows }
            return ArchiveContent(entries, rows, members)
        }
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
