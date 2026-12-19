package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

/**
 * A shared group's realtime channel (docs/groups/DESIGN.md §4 §5.23, §5.2): topic `realtime:coop:<G>`, the group root's own topic, with
 * four bindings in place of a list's item bindings. A group holds no items, so none are bound; a list added to the group, or taken
 * out of it, arrives as a `grocery_lists` row with `group_id = G`, and a rules change as G's own row (the server copies a group's rules
 * into the lists that follow it in the same transaction, so those rows arrive too).
 */
public object GroupChannel {
    /** The four bindings of §5.23, in that order. */
    public fun bindings(groupId: UUID): List<RealtimePostgresBinding> {
        val g = Ids.wire(groupId)
        return listOf(
            RealtimePostgresBinding("*", "grocery_lists", "id=eq.$g"),
            RealtimePostgresBinding("*", "grocery_lists", "group_id=eq.$g"),
            RealtimePostgresBinding("*", "list_shares", "list_id=eq.$g"),
            RealtimePostgresBinding("INSERT", "list_activity", "list_id=eq.$g"),
        )
    }

    /** Where an event on group [groupId]'s channel goes: the group's own row, a list of the group, its feed, or its members. */
    public fun route(
        table: String,
        record: JsonObject,
        groupId: UUID,
        oldRecord: JsonObject = JsonObject(emptyMap()),
    ): TreeRoute {
        fun id(key: String): UUID? = (record[key] as? JsonPrimitive)?.contentOrNull?.let { Ids.parse(it.lowercase()) }

        // A list that left the group names it in the old row only (when the table keeps old values), as one that joined names it in the new.
        fun oldGroup(): UUID? = (oldRecord["group_id"] as? JsonPrimitive)?.contentOrNull?.let { Ids.parse(it.lowercase()) }
        return when (table) {
            "grocery_lists" ->
                when {
                    id("id") == groupId -> TreeRoute.Root
                    id("group_id") == groupId || oldGroup() == groupId -> TreeRoute.GroupList
                    else -> TreeRoute.Drop
                }
            "list_activity" -> TreeRoute.Activity
            "list_shares" -> TreeRoute.Shares
            else -> TreeRoute.Drop
        }
    }
}
