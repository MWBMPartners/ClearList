package com.mwbm.clearlist.core.model

/**
 * Trips (holiday plan M5, docs/plans/designs/M5-trips.md §0, §1.1): a trip is an ordinary list whose `layout` is
 * "itinerary". It holds stops (lists whose `parentListId` is the trip) and sub-stops (whose parent is a stop): at most 3
 * levels and 50 lists, one owner, and only that owner shapes the tree. Every list below the top is stored filed under the
 * trip (`isArchived`, "In a trip"). iOS `TripLayout`, ModelsTrip.swift:21-30.
 */
public object TripLayout {
    /** `layout` of a trip or a stop. */
    public const val ITINERARY: String = "itinerary"

    /** The archive reason a stop is filed with (older iPhones print it in their Archive). */
    public const val FILED_REASON: String = "In a trip"

    /** A root, its stops and their sub-stops. */
    public const val MAX_DEPTH: Int = 3

    /** The root and 49 more (`too_many`); a realtime `in` filter takes them all. */
    public const val MAX_LISTS: Int = 50
}

/** List groups (docs/groups/DESIGN.md D1, D5): a group is a top-level list whose `layout` is "group". */
public object GroupLayout {
    /** `layout` of a group root. */
    public const val GROUP: String = "group"

    /** At most 50 live lists per group, not counting the root (hint `too_many`). */
    public const val MAX_LISTS: Int = 50
}
