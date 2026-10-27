package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ListItem

/** The item with its synced fields within [ServerBounds] (iOS `ListItem.fitServerBounds`). */
public fun ListItem.fitServerBounds(): ListItem =
    copy(
        name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
        notes = notes?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) },
        quantity = ServerBounds.quantity(quantity),
        estimatedPrice = ServerBounds.amount(estimatedPrice),
        assignedTo = assignedTo?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
    )
