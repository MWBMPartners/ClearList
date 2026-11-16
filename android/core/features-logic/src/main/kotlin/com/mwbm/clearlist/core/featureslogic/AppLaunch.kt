package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The pinned "Groceries" list a first launch starts with (iOS `StarterGroceryList`, ModelsList.swift:518-558). */
public object StarterGroceryList {
    /**
     * Stands in for the starter's id in `clearlist.nativeGroceryListID` when an install began with lists already in
     * the store, so none is seeded later (after every list is deleted, say).
     */
    public const val NOT_SEEDED: String = "none"

    /**
     * The starter, only for an empty store ([listCount] counts every list, archived, template or shared): on a
     * reinstall or a restore the user's lists may already be here, and must not gain a second Groceries.
     * [backupScope] is iOS `AccountDataMigration.bindNewPersonalList`: the signed-in account, else "unassigned".
     */
    public fun seed(
        listCount: Int,
        backupScope: String,
        now: Instant,
    ): ClearList? {
        if (listCount != 0) return null
        return ClearList(
            name = "Groceries",
            listType = ListType.GROCERY,
            emoji = "🛒",
            accentColorHex = "#34C759",
            isPinned = true,
            backupAccountScope = backupScope,
            createdAt = now,
            updatedAt = now,
        )
    }

    /** What [settle] found. */
    public enum class Settlement {
        /** Nothing more to decide: the starter is gone, in use, or edited. */
        SETTLED,

        /** An older personal grocery list exists, so the unused starter goes; then settled. */
        DELETE_STARTER,

        /** The starter is unused and nothing older has arrived: ask again later. */
        UNDECIDED,
    }

    /**
     * iCloud can deliver the user's lists after a starter was seeded into an empty store. An unused starter (no
     * items, never edited) goes once an older personal grocery list exists; comparing age means two devices seeded
     * at once keep exactly one starter between them. [lists] are every list on the device (only personal ones that
     * are neither archived nor templates count); [starterItemCount] is the starter's number of items.
     */
    public fun settle(
        starterId: UUID,
        lists: List<ClearList>,
        starterItemCount: Int,
    ): Settlement {
        val personal = lists.filter { !it.isArchived && !it.isTemplate && !it.isSharedRemotely }
        val starter = personal.firstOrNull { it.id == starterId } ?: return Settlement.SETTLED
        val edited = Duration.between(starter.createdAt, starter.updatedAt) >= Duration.ofSeconds(1)
        if (starterItemCount > 0 || edited) return Settlement.SETTLED
        val older = personal.any { it.listType == ListType.GROCERY && rank.compare(it, starter) < 0 }
        return if (older) Settlement.DELETE_STARTER else Settlement.UNDECIDED
    }

    /** iOS `(createdAt, id.uuidString)`: oldest first, ties by the upper-case id. */
    private val rank: Comparator<ClearList> = compareBy<ClearList> { it.createdAt }.thenBy { it.id.toString().uppercase() }
}

/**
 * When a list was finished (iOS `ContentView.updateListCompletionDates`, ContentView.swift:445-469), for the archive
 * nudge on Home. Set when every item is ticked, cleared when one isn't (or the list is empty). Permanent lists reset
 * themselves and aren't tracked.
 */
public object ListCompletion {
    /** Whether launch tracks [list] for [scope]: active, not permanent, not a template, visible and editable. */
    public fun isTracked(
        list: ClearList,
        scope: String,
    ): Boolean = !list.isArchived && !list.isPermanent && !list.isTemplate && list.isVisible(scope) && !list.isSharedViewer

    /** The completion date [list] should hold now: kept while still complete, [now] when it just became so. */
    public fun completedAt(
        list: ClearList,
        items: List<ListItem>,
        now: Instant,
    ): Instant? {
        if (items.isEmpty()) return null
        val complete = ListStats(items, budget = null).progress >= 1.0
        return when {
            !complete -> null
            list.completedAt == null -> now
            else -> list.completedAt
        }
    }
}
