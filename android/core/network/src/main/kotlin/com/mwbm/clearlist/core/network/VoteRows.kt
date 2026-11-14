package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * The Ideas board's votes on the wire (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A4.1, §A4.3-§A4.5;
 * API_CONTRACT §2.13, §3.21; iOS `VoteWire`, ServicesSharedVotes.swift:59-113): `plan_votes` is read-only for clients and
 * written only through `clearlist_set_plan_vote`, whose body is exactly the list, the plan and the value (the server stamps
 * the voter and `updated_at`). Every id is lowercase.
 */
public object VoteRows {
    public const val TABLE: String = "plan_votes"

    /** A primary-key lookup that matches nothing, so the server answers from the index whoever asks (iOS `probePath`, :63). */
    public const val PROBE_PATH: String = "/rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000"

    public const val RPC_PATH: String = "/rest/v1/rpc/clearlist_set_plan_vote"

    /** Every column the app reads (iOS `columns`, :65). */
    public const val COLUMNS: String = "id,item_id,list_id,user_id,voted,updated_at"

    public const val PAGE_SIZE: Int = 500

    /** `eq.<id>` for one list, else `in.(<ids>)`: lowercase, sorted, each once (iOS `listFilter`, :83-87). */
    public fun listFilter(listIds: List<UUID>): String {
        val ids = listIds.map(Ids::wire).toSortedSet().toList()
        return if (ids.size == 1) "eq.${ids[0]}" else "in.(${ids.joinToString(",")})"
    }

    /** One page of a pull, in id order, after [cursor] (the last id of the page before; iOS `pullPath`, :89-94). */
    public fun pullPath(
        listIds: List<UUID>,
        cursor: String? = null,
    ): String {
        var path = "/rest/v1/plan_votes?list_id=${listFilter(listIds)}&select=$COLUMNS&order=id.asc&limit=$PAGE_SIZE"
        if (cursor != null) path += "&id=gt.$cursor"
        return path
    }

    /** The RPC's body: exactly the list, the plan and the value (no user id, no timestamps; iOS `body`, :96-99). */
    public fun body(
        listId: UUID,
        itemId: UUID,
        voted: Boolean,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(listId))
            put("p_item", Ids.wire(itemId))
            put("p_voted", voted)
        }
}
