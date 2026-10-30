package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.StoreLocation
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** A choice in a saved store's Linked List picker (ViewsStoreLocationsView.swift:185-196). */
public sealed interface StoreLink {
    /** The list it picks; null for None. */
    public val listId: UUID?

    /** "None": arriving suggests no list. */
    public data object None : StoreLink {
        override val listId: UUID? get() = null
    }

    /** A grocery list, by name. */
    public data class Linked(
        override val listId: UUID,
        val name: String,
    ) : StoreLink

    /** "Unavailable list": the store is still linked to a list since archived, deleted, retyped or another account's. */
    public data class Unavailable(
        override val listId: UUID,
    ) : StoreLink
}

/** A saved store as Settings ▸ Store Locations shows it (iOS `StoreLocationsView.storeRow`). */
public data class StoreLocationRow(
    val store: StoreLocation,
    /** The picker's choices: None, the grocery lists, and "Unavailable list" for a link to any other. */
    val links: List<StoreLink>,
    /** The choice showing (iOS's binding reads `store.linkedListID`). */
    val selected: StoreLink,
)

/** Settings ▸ Store Locations' rules (iOS `StoreLocationsView`, ViewsStoreLocationsView.swift). */
public object StoreLocations {
    /**
     * The lists a store can be linked to (iOS's `@Query` of lists not archived, newest updated first, filtered to
     * grocery lists the account sees): templates too, as iOS doesn't leave them out.
     */
    public fun linkableLists(lists: List<ClearList>): List<ClearList> =
        lists
            .filter { !it.isArchived && it.listType == ListType.GROCERY }
            .sortedWith(compareByDescending<ClearList> { it.updatedAt }.thenBy { it.id })

    /** Every saved store's row, in iOS's order ([StoreGeofences.ORDER]), over [linkable] ([linkableLists]). */
    public fun rows(
        stores: List<StoreLocation>,
        linkable: List<ClearList>,
    ): List<StoreLocationRow> {
        val lists = linkable.map { StoreLink.Linked(it.id, it.name) }
        return stores.sortedWith(StoreGeofences.ORDER).map { store ->
            val linked = store.linkedListId
            val unavailable = linked?.takeIf { id -> lists.none { it.listId == id } }?.let(StoreLink::Unavailable)
            val links = listOf(StoreLink.None) + lists + listOfNotNull(unavailable)
            StoreLocationRow(store, links, links.firstOrNull { it.listId == linked } ?: StoreLink.None)
        }
    }

    /** "Add Store" ▸ Use Current Location: the name trimmed of spaces and tabs (iOS `.whitespaces`), or null when empty. */
    public fun addedName(text: String): String? = SwiftText.trimmedOfSpaces(text).takeIf { it.isNotEmpty() }

    /** "Save Store Location?" ▸ Save: the name trimmed of spaces and line breaks (iOS `.whitespacesAndNewlines`), or null. */
    public fun savedName(text: String): String? = SwiftText.trimmed(text).takeIf { it.isNotEmpty() }

    /**
     * The row's last visit, as iOS's `Text(visited, style: .relative)` says it: how long ago, in M13a's [RelativeText]
     * ("2 hrs, 30 mins", "3 days, 4 hrs"), without "ago".
     */
    public fun visitText(
        visited: Instant,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = if (visited <= now) RelativeText.of(now, visited, zone) else RelativeText.of(visited, now, zone)
}
