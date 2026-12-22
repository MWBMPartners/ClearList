package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * The one body shape per table the app writes (iOS `SupabaseRows`). Callers
 * bring models within [ServerBounds] first.
 *
 * `soleWriter`: the row is the owner's alone, so it sends every optional column,
 * null when unset (API_CONTRACT §5.2, §8; ServicesSupabaseManager.swift:586-596).
 * Only the first share and the personal backup pass it: they upsert the same ids,
 * so without the nulls a value cleared since the last backup would survive on the
 * server and come back to every member with the next pull. Any other full row (a
 * shared list's insert or PATCH fallback) leaves unset optional columns out, so it
 * never erases what another member set.
 */
public object SupabaseRows {
    /**
     * A `grocery_lists` row. Pin and archive are personal: only a personal list
     * or the owner's copy writes them, and the tree's structure too, as one group
     * (M5 §1.7). Event columns only once set, or all of them for a [soleWriter]
     * row. [backup] (the personal backup's sole-writer rows) sends the structure
     * only once set, never as nulls: a device that hasn't yet received a move of
     * the list into a shared trip must not move it back out (M5 review finding 8).
     * The first share sends all four, null when unset, so its row is reshaped.
     * [structureBackedUp] (a backup only): this device's last backup of the list
     * sent a shape, so a list it has since moved out of a personal trip, or turned
     * back into a plain list, sends the four nulls (review 2, S3): otherwise its row
     * stays live under the old root and counts toward that trip's 50 lists
     * (iOS `SupabaseRows.list`, ServicesSupabaseManager.swift:598-634).
     */
    public fun list(
        list: ClearList,
        userId: String?,
        soleWriter: Boolean = false,
        backup: Boolean = false,
        structureBackedUp: Boolean = false,
    ): JsonObject {
        val metadata = SyncedListMetadata.from(list)
        return JsonObject(
            buildMap {
                put("id", JsonPrimitive(Ids.wire(list.id)))
                put("name", JsonPrimitive(list.name))
                put("emoji", JsonPrimitive(list.emoji))
                put("list_type", JsonPrimitive(list.listType.raw))
                put("accent_color_hex", JsonPrimitive(list.accentColorHex))
                put("is_permanent", JsonPrimitive(list.isPermanent))
                put("budget", metadata.budget?.let(::JsonPrimitive) ?: JsonNull)
                if (list.shareRole == null || list.shareRole == ShareRole.OWNER) {
                    put("is_pinned", JsonPrimitive(list.isPinned))
                    put("is_archived", JsonPrimitive(list.isArchived))
                    putAll(
                        if (soleWriter && (!backup || structureBackedUp)) {
                            metadata.soleWriterStructureFields()
                        } else {
                            metadata.structureFields()
                        },
                    )
                }
                putAll(if (soleWriter) metadata.soleWriterEventFields() else metadata.eventFields())
                // Only a list that is or was a project: every other row is as it always was. A backup never nulls them.
                putAll(if (soleWriter && !backup) metadata.soleWriterProjectFields() else metadata.projectFields())
                // Only what the trip has, or had and a sole writer clears: every other list's row is as it always was.
                putAll(metadata.trip.changes(SyncedTrip()))
                if (soleWriter && metadata.layout == TripLayout.ITINERARY) {
                    if (list.travellers == 0) put("travellers", JsonNull)
                    if (list.stayDraftJson == "") put("stay_draft", JsonNull)
                    if (list.projectBudgetMinor == 0L) {
                        put("project_budget_minor", JsonNull)
                        put("project_budget_currency", JsonNull)
                    }
                }
                // Only a list that has a purpose names the column; one taken away is cleared by a sole writer.
                metadata.purpose?.takeIf { it.isNotEmpty() }?.let { put("purpose", JsonPrimitive(it)) }
                if (soleWriter && list.purpose == "" && UniversalColumns.live) put("purpose", JsonNull)
                if (userId != null) put("user_id", JsonPrimitive(userId))
            },
        )
    }

    /**
     * A `list_items` row with every synced column and explicit nulls.
     * `deleted_at` is left out so a stale upsert can't revive an item a
     * collaborator deleted; `updated_at` is server-stamped; `added_by` only
     * matters on insert (the server freezes it). Optional columns
     * (`assignee_*`, `due_at`, `link`, `crossed_out_*`) are present only once
     * set, so rows can differ in keys: a bulk upsert sends them by [columnGroups].
     * A [soleWriter] row sends all of them, null when unset. [backup] marks the personal backup, which only its owner
     * reads: it keeps the details' quotes and the like.
     */
    public fun item(
        item: ListItem,
        listId: UUID,
        userId: String?,
        soleWriter: Boolean = false,
        backup: Boolean = false,
    ): JsonObject {
        var fields = SyncedItemFields.from(item)
        if (backup) fields = fields.copy(facts = ItemFactsWire.shared(item.factsJson))
        return JsonObject(
            (if (soleWriter) fields.soleWriterBodyFields() else fields.fullBodyFields()) +
                buildMap {
                    put("id", JsonPrimitive(Ids.wire(item.id)))
                    put("list_id", JsonPrimitive(Ids.wire(listId)))
                    put("source", JsonPrimitive("manual"))
                    put(
                        "added_by",
                        item.addedBy?.let { JsonPrimitive(ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH)) } ?: JsonNull,
                    )
                    if (userId != null) put("user_id", JsonPrimitive(userId))
                    // Not in `OPTIONAL_COLUMNS`: only an item that had one names the column, so a server without
                    // 20261226100000 or 20261228100000 takes every other row. One taken away ("") is cleared, as those columns are.
                    if (soleWriter) {
                        if (item.mealJson == "") put("meal", JsonNull)
                        if (item.mealShoppingJson == "") put("meal_shopping", JsonNull)
                        if (item.cancelByText == "") put("cancel_by", JsonNull)
                        // A first share overwrites what a backup left, even when nothing of it can be sent now.
                        val unsendable = !backup && item.factsJson != null && fields.facts == null
                        if ((item.factsJson == "" || unsendable) && UniversalColumns.live) put("facts", JsonNull)
                    }
                },
        )
    }

    /**
     * List rows in layers by their parents within this batch (a row whose parent isn't here goes in layer 0), then each
     * layer split by key set ([columnGroups]). One POST per element, in order: a parent is always written before a child
     * in another POST, as the tree guard reads a stop's parent as the earlier rows left it. Rows keep their order within a
     * group; a row in a parent cycle, which can't happen, goes last (iOS `listBatches`, ServicesSupabaseManager.swift:1756-1797;
     * M5 design §1.7).
     */
    public fun listBatches(rows: List<JsonObject>): List<List<JsonObject>> {
        fun key(
            row: JsonObject,
            column: String,
        ): String? = (row[column] as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()

        // A grouped list waits for its group as a stop waits for its parent (a row has one or the other; D15, §8 of the contract).
        fun parentOf(row: JsonObject): String? = key(row, "parent_list_id") ?: key(row, "group_id")
        val ids = rows.mapNotNullTo(HashSet()) { key(it, "id") }
        val layerOf = HashMap<String, Int>()
        val layers = mutableListOf<List<JsonObject>>()
        var waiting = mutableListOf<JsonObject>()
        val first = mutableListOf<JsonObject>()
        for (row in rows) {
            val parent = parentOf(row)
            if (parent != null && parent in ids) {
                waiting += row
            } else {
                key(row, "id")?.let { layerOf[it] = 0 }
                first += row
            }
        }
        if (first.isNotEmpty()) layers += first
        while (waiting.isNotEmpty()) {
            val depth = layers.size
            val layer = mutableListOf<JsonObject>()
            val next = mutableListOf<JsonObject>()
            for (row in waiting) {
                if (parentOf(row)?.let(layerOf::get) == depth - 1) layer += row else next += row
            }
            if (layer.isEmpty()) {
                layers += next // a cycle
                break
            }
            for (row in layer) key(row, "id")?.let { layerOf[it] = depth }
            layers += layer
            waiting = next
        }
        return layers.flatMap(::columnGroups)
    }

    /**
     * [rows] split into groups whose rows have identical key sets, in order of each key set's first appearance (rows
     * keep their order within a group), as iOS `SupabaseManager.columnGroups` (ServicesSupabaseManager.swift:1799-1815).
     * PostgREST refuses a JSON array whose objects have different keys (400 PGRST102 "All object keys must match"), and
     * full rows carry optional columns only once set, so each group is one bulk body it accepts. Empty input, no groups.
     */
    public fun columnGroups(rows: List<JsonObject>): List<List<JsonObject>> {
        val groups = LinkedHashMap<Set<String>, MutableList<JsonObject>>()
        for (row in rows) groups.getOrPut(row.keys) { mutableListOf() } += row
        return groups.values.toList()
    }
}
