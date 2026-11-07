package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem

/** The item with its synced fields within [ServerBounds] (iOS `ListItem.fitServerBounds`). */
public fun ListItem.fitServerBounds(): ListItem =
    copy(
        name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
        notes = notes?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) },
        quantity = ServerBounds.quantity(quantity),
        estimatedPrice = ServerBounds.amount(estimatedPrice),
        assignedTo = assignedTo?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
        // Dropped, never cut (ServicesSharedListItemMerge.swift:100-101).
        link = ServerBounds.link(link),
        // A display name, like the assignee's (ServicesSharedListItemMerge.swift:102-103).
        crossedOutBy = crossedOutBy?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
    )

/**
 * The list with its synced fields within [ServerBounds] (iOS `ClearList.fitServerBounds`,
 * ServicesSharedListItemMerge.swift:207-223); items separately. The place and the text naming it are fitted as a pair:
 * a text that named the raw place names the bounded one, so fitting never makes it stale. A place that can't be bounded
 * is cleared; an end that doesn't count (before the start, more than 366 days after it, or without one) is cleared.
 */
public fun ClearList.fitServerBounds(): ClearList {
    val raw = place
    val bounded = ServerBounds.place(raw)
    // Kotlin's `==` compares UTF-16 units: iOS's scalar-by-scalar `sameText`.
    val named = raw != null && eventPlace == raw.name
    val text = if (named && bounded != null) bounded.name else eventPlace?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) }
    return copy(
        name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
        budget = ServerBounds.amount(budget),
        eventPlace = text,
        place = bounded,
        eventEndDate = ServerBounds.eventEnd(eventEndDate, eventDate),
    )
}
