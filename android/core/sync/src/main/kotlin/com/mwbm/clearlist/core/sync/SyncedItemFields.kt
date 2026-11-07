package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The replicated fields of a shared item, and the three-way merge used when a
 * collaborator's change arrives while local edits are unsent. Port of iOS
 * `SyncedItemFields` (`ServicesSharedListItemMerge.swift`); SYNC_SPEC §4.
 */
@Serializable
public data class SyncedItemFields(
    val name: String,
    val emoji: String,
    val quantity: Double,
    val unit: String,
    val category: String,
    val isChecked: Boolean,
    val sortOrder: Int,
    val notes: String? = null,
    val price: Double? = null,
    val recipeSource: String? = null,
    val checkedBy: String? = null,
    /** Whole seconds: the server returns microseconds, so a round trip must not look like an edit. */
    val checkedAt: Long? = null,
    /** Who's getting it: a member's account (lowercased) and/or a name. */
    val assigneeId: String? = null,
    val assigneeName: String? = null,
    /** Whole seconds, like [checkedAt]. */
    val dueAt: Long? = null,
    /**
     * The item's https link (`list_items.link`), within [ServerBounds.link] (ServicesSharedListItemMerge.swift:137-139).
     * Journals written before links decode it as null.
     */
    val link: String? = null,
    /**
     * Crossed out (`list_items.crossed_out_at`, 20261107130000): whole seconds, like [checkedAt]. With [crossedOutBy], one
     * merge group, separate from the check group. The raw values travel even while the item is checked (a tick wins on
     * display; the server's trigger clears the pair). Journals written before cross-outs decode both as null
     * (ServicesSharedListItemMerge.swift:142-149).
     */
    val crossedOutAt: Long? = null,
    /** Who crossed it out: a display name, like [checkedBy], within [ServerBounds.DISPLAY_NAME_LENGTH]. */
    val crossedOutBy: String? = null,
) {
    /**
     * Remote state with every field the user changed locally since [base] kept.
     * Without a base, remote wins outright.
     */
    public fun merging(
        localEdits: SyncedItemFields,
        since: SyncedItemFields?,
    ): SyncedItemFields {
        val base = since ?: return this
        val local = localEdits
        var result =
            copy(
                name = if (local.name != base.name) local.name else name,
                emoji = if (local.emoji != base.emoji) local.emoji else emoji,
                quantity = if (local.quantity != base.quantity) local.quantity else quantity,
                unit = if (local.unit != base.unit) local.unit else unit,
                category = if (local.category != base.category) local.category else category,
                sortOrder = if (local.sortOrder != base.sortOrder) local.sortOrder else sortOrder,
                notes = if (local.notes != base.notes) local.notes else notes,
                price = if (local.price != base.price) local.price else price,
                recipeSource = if (local.recipeSource != base.recipeSource) local.recipeSource else recipeSource,
                dueAt = if (local.dueAt != base.dueAt) local.dueAt else dueAt,
                // An ordinary field, merged on its own like notes (ServicesSharedListItemMerge.swift:194).
                link = if (local.link != base.link) local.link else link,
            )
        // Checked state, who and when travel together, so a local re-attribution is carried forward too.
        val localCheckEdit = local.isChecked != base.isChecked || local.checkedBy != base.checkedBy || local.checkedAt != base.checkedAt
        if (localCheckEdit) {
            result = result.copy(isChecked = local.isChecked, checkedBy = local.checkedBy, checkedAt = local.checkedAt)
        }
        // The assignee's account and name are one choice.
        if (local.assigneeId != base.assigneeId || local.assigneeName != base.assigneeName) {
            result = result.copy(assigneeId = local.assigneeId, assigneeName = local.assigneeName)
        }
        // Crossed out, who and when: one group, independent of the check group, except when the remote tick wins (the check
        // group is the remote's, and it ticked an item open at the base). Then the remote pair is taken too: the server's
        // trigger has cleared it, a local cross-out sent now would only be dropped, and that write would still restamp the
        // row's `last_modified_by`, so this person's next "collected" batch would claim the other's tick. A local tick still
        // sends its nulls, design §2.4 rule 1 (ServicesSharedListItemMerge.swift:332-344).
        val remoteTickWins = !localCheckEdit && result.isChecked && !base.isChecked
        if (!remoteTickWins && (local.crossedOutAt != base.crossedOutAt || local.crossedOutBy != base.crossedOutBy)) {
            result = result.copy(crossedOutAt = local.crossedOutAt, crossedOutBy = local.crossedOutBy)
        }
        return result
    }

    /**
     * Every replicated column with explicit nulls, for full-row upserts. The
     * assignee columns, `due_at`, `link` and the cross-out pair only once set:
     * older servers lack them, and a shared list's full row (an insert, or the
     * fallback when a PATCH matched no live row) can land on a row other members
     * write, where a merge-duplicates upsert with nulls would erase what they set
     * (ServicesSharedListItemMerge.swift:362-383). The pair goes as a pair, with
     * an explicit null for a missing half.
     */
    public fun fullBodyFields(): JsonObject =
        JsonObject(
            buildMap {
                put("name", JsonPrimitive(name))
                put("emoji", JsonPrimitive(emoji))
                put("quantity", JsonPrimitive(quantity))
                put("unit", JsonPrimitive(unit))
                put("category", JsonPrimitive(category))
                put("is_checked", JsonPrimitive(isChecked))
                put("sort_order", JsonPrimitive(sortOrder))
                put("notes", text(notes))
                put("price", number(price))
                put("recipe_source", text(recipeSource))
                put("checked_by", text(checkedBy))
                put("checked_at", stamp(checkedAt))
                if (assigneeId != null || assigneeName != null) {
                    put("assignee_id", text(assigneeId))
                    put("assignee_name", text(assigneeName))
                }
                if (dueAt != null) put("due_at", stamp(dueAt))
                if (link != null) put("link", JsonPrimitive(link))
                if (crossedOutAt != null || crossedOutBy != null) {
                    put("crossed_out_at", stamp(crossedOutAt))
                    put("crossed_out_by", text(crossedOutBy))
                }
            },
        )

    /**
     * [fullBodyFields] plus each of [OPTIONAL_COLUMNS] it left out, as an explicit null: for a row only its owner writes
     * (`SupabaseRows.item(soleWriter = true)`). Every such row has the same keys, so a bulk upsert is one column group
     * (iOS `soleWriterBodyFields`, ServicesSharedListItemMerge.swift:385-392).
     */
    public fun soleWriterBodyFields(): JsonObject {
        val fields = fullBodyFields()
        return JsonObject(fields + OPTIONAL_COLUMNS.filterNot(fields::containsKey).associateWith { JsonNull })
    }

    /** The PATCH body: only changed columns, the check, assignee and cross-out groups whole, clears as null. */
    public fun changes(since: SyncedItemFields): JsonObject {
        val base = since
        return JsonObject(
            buildMap {
                if (name != base.name) put("name", JsonPrimitive(name))
                if (emoji != base.emoji) put("emoji", JsonPrimitive(emoji))
                if (quantity != base.quantity) put("quantity", JsonPrimitive(quantity))
                if (unit != base.unit) put("unit", JsonPrimitive(unit))
                if (category != base.category) put("category", JsonPrimitive(category))
                if (sortOrder != base.sortOrder) put("sort_order", JsonPrimitive(sortOrder))
                if (notes != base.notes) put("notes", text(notes))
                if (price != base.price) put("price", number(price))
                if (recipeSource != base.recipeSource) put("recipe_source", text(recipeSource))
                if (isChecked != base.isChecked || checkedBy != base.checkedBy || checkedAt != base.checkedAt) {
                    put("is_checked", JsonPrimitive(isChecked))
                    put("checked_by", text(checkedBy))
                    put("checked_at", stamp(checkedAt))
                }
                if (assigneeId != base.assigneeId || assigneeName != base.assigneeName) {
                    put("assignee_id", text(assigneeId))
                    put("assignee_name", text(assigneeName))
                }
                if (dueAt != base.dueAt) put("due_at", stamp(dueAt))
                // On its own, an explicit null when cleared (ServicesSharedListItemMerge.swift:264).
                if (link != base.link) put("link", text(link))
                // The cross-out pair always travels together; restoring sends both as null (ServicesSharedListItemMerge.swift:296-300).
                if (crossedOutAt != base.crossedOutAt || crossedOutBy != base.crossedOutBy) {
                    put("crossed_out_at", stamp(crossedOutAt))
                    put("crossed_out_by", text(crossedOutBy))
                }
            },
        )
    }

    /** These values written onto [item]. An unknown category keeps the item's own. */
    public fun applyTo(item: ListItem): ListItem =
        item.copy(
            name = name,
            emoji = emoji,
            quantity = quantity,
            unit = unit,
            category = AisleCategory.fromRaw(category) ?: item.category,
            isChecked = isChecked,
            sortOrder = sortOrder,
            notes = notes,
            estimatedPrice = price,
            recipeSource = recipeSource,
            checkedBy = checkedBy,
            // Keep the local sub-second instant when the whole second already matches.
            checkedAt =
                if (item.checkedAt?.let(ServerBounds::epochSeconds) ==
                    checkedAt
                ) {
                    item.checkedAt
                } else {
                    checkedAt?.let(ServerBounds::instant)
                },
            assignedToUserId = if (item.assignedToUserId?.lowercase() == assigneeId) item.assignedToUserId else assigneeId,
            assignedTo = assigneeName,
            dueDate = if (item.dueDate?.let(ServerBounds::epochSeconds) == dueAt) item.dueDate else dueAt?.let(ServerBounds::instant),
            link = link,
            // Whole seconds, keeping the local sub-second instant, as checkedAt (ServicesSharedListItemMerge.swift:324-329).
            crossedOutAt =
                if (item.crossedOutAt?.let(ServerBounds::epochSeconds) == crossedOutAt) {
                    item.crossedOutAt
                } else {
                    crossedOutAt?.let(ServerBounds::instant)
                },
            crossedOutBy = crossedOutBy,
        )

    public companion object {
        /**
         * The optional item columns [fullBodyFields] leaves out until set, each with the migration that adds it
         * (iOS `optionalColumns`, ServicesSharedListItemMerge.swift:348-360). A full row with a single writer, the owner's
         * own rows (the first share and the personal backup: API_CONTRACT §5.2, §8), sends every one of them, null when
         * unset: those rows have the same ids, so a value cleared after a backup must be cleared on the server before the
         * list is shared, or the next pull brings it back. A server without a column answers PGRST204 to every such row,
         * so a column joins this list only once its migration is live or ROLLOUT requires it before the apps ship.
         */
        public val OPTIONAL_COLUMNS: List<String> =
            listOf(
                "assignee_id", // 20261017120000 (live)
                "assignee_name",
                "due_at", // 20261019120000 (live)
                "link", // 20261107120000
                "crossed_out_at", // 20261107130000
                "crossed_out_by",
            )

        /** An item's replicated fields, with numbers and names brought within the server's bounds. */
        public fun from(item: ListItem): SyncedItemFields =
            SyncedItemFields(
                name = item.name,
                emoji = item.emoji,
                quantity = ServerBounds.quantity(item.quantity),
                unit = item.unit,
                category = item.category.raw,
                isChecked = item.isChecked,
                sortOrder = item.sortOrder,
                notes = item.notes,
                price = ServerBounds.amount(item.estimatedPrice),
                recipeSource = item.recipeSource,
                checkedBy = item.checkedBy,
                checkedAt = item.checkedAt?.let(ServerBounds::epochSeconds),
                assigneeId = item.assignedToUserId?.lowercase(),
                assigneeName = item.assignedTo?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                dueAt = item.dueDate?.let(ServerBounds::epochSeconds),
                link = ServerBounds.link(item.link),
                // The raw pair, even while the item is checked (ServicesSharedListItemMerge.swift:168-169).
                crossedOutAt = item.crossedOutAt?.let(ServerBounds::epochSeconds),
                crossedOutBy = item.crossedOutBy?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
            )

        /**
         * Remote values, keeping the local emoji and category when the server's are
         * missing or unknown to this app version. Numbers are clamped: another client
         * (or the web) can store values this app would never produce.
         */
        public fun from(
            remote: RemoteListItem,
            fallback: ListItem,
        ): SyncedItemFields =
            SyncedItemFields(
                name = remote.name,
                emoji = remote.emoji?.takeIf { it.isNotEmpty() } ?: fallback.emoji,
                quantity = ServerBounds.quantity(remote.quantity),
                unit = remote.unit,
                category = if (AisleCategory.fromRaw(remote.category) != null) remote.category else fallback.category.raw,
                isChecked = remote.isChecked,
                sortOrder = remote.sortOrder,
                notes = remote.notes,
                price = ServerBounds.amount(remote.price),
                recipeSource = remote.recipeSource,
                checkedBy = remote.checkedBy,
                checkedAt = SupabaseTimestamp.parse(remote.checkedAt)?.let(ServerBounds::epochSeconds),
                assigneeId = remote.assigneeId?.lowercase(),
                assigneeName = remote.assigneeName,
                dueAt = SupabaseTimestamp.parse(remote.dueAt)?.let(ServerBounds::epochSeconds),
                // A link another client stored outside the bounds is dropped on arrival (ServicesSharedListItemMerge.swift:179).
                link = ServerBounds.link(remote.link),
                // Clamped as checked_at is; the name as it is, as checked_by (ServicesSharedListItemMerge.swift:192-193).
                crossedOutAt = SupabaseTimestamp.parse(remote.crossedOutAt)?.let(ServerBounds::epochSeconds),
                crossedOutBy = remote.crossedOutBy,
            )

        private fun text(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

        private fun number(value: Double?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

        private fun stamp(seconds: Long?): JsonElement =
            seconds?.let { JsonPrimitive(SupabaseTimestamp.format(ServerBounds.instant(it))) } ?: JsonNull
    }
}
