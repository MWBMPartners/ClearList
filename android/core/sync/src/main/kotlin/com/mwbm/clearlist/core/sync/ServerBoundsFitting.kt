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

/** The list with its synced fields within [ServerBounds] (iOS `ClearList.fitServerBounds`); items separately. */
public fun ClearList.fitServerBounds(): ClearList =
    copy(
        name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
        budget = ServerBounds.amount(budget),
        eventPlace = eventPlace?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
    )
