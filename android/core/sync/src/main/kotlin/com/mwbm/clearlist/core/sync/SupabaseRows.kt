package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * The one body shape per table the app writes (iOS `SupabaseRows`). Callers
 * bring models within [ServerBounds] first.
 */
public object SupabaseRows {
    /**
     * A `list_items` row with every synced column and explicit nulls.
     * `deleted_at` is left out so a stale upsert can't revive an item a
     * collaborator deleted; `updated_at` is server-stamped; `added_by` only
     * matters on insert (the server freezes it). Every row has the same keys,
     * which a bulk upsert needs.
     */
    public fun item(
        item: ListItem,
        listId: UUID,
        userId: String?,
    ): JsonObject =
        JsonObject(
            SyncedItemFields.from(item).fullBodyFields() +
                buildMap {
                    put("id", JsonPrimitive(Ids.wire(item.id)))
                    put("list_id", JsonPrimitive(Ids.wire(listId)))
                    put("source", JsonPrimitive("manual"))
                    put(
                        "added_by",
                        item.addedBy?.let { JsonPrimitive(ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH)) } ?: JsonNull,
                    )
                    if (userId != null) put("user_id", JsonPrimitive(userId))
                },
        )
}
