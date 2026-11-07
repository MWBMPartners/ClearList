package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

/**
 * Who added a shared item and when, as every member reads it ("Added 2 min ago
 * by Sam"). Neither is replicated by [SyncedItemFields]: each is written once,
 * on insert, and the server freezes `added_by`. Port of iOS `ItemAttribution`.
 */
public object ItemAttribution {
    /**
     * The row for an item the server hasn't seen yet, attributing it to the
     * adder once, and only to a real display name (never a placeholder).
     * Returns the item as attributed, and its row. [soleWriter] is for the first
     * share, whose rows are still the owner's alone (`SupabaseRows.item`;
     * ServicesSharedListItemMerge.swift:477-487).
     */
    public fun firstPushRow(
        item: ListItem,
        listId: UUID,
        userId: String?,
        adderName: String?,
        soleWriter: Boolean = false,
    ): Pair<ListItem, JsonObject> {
        val attributed = if (item.addedBy == null) displayName(adderName)?.let { item.copy(addedBy = it) } ?: item else item
        return attributed to SupabaseRows.item(attributed, listId, userId, soleWriter)
    }

    /** A remote row applied locally: its name fills a missing local one; a copy inserted now takes the server's creation time. */
    public fun receive(
        remote: RemoteListItem,
        item: ListItem,
        isNew: Boolean,
        insertedAt: Instant = Instant.now(),
    ): ListItem {
        var result = item
        if (result.addedBy == null) displayName(remote.addedBy)?.let { result = result.copy(addedBy = it) }
        if (isNew) SupabaseTimestamp.parse(remote.createdAt)?.let { result = result.copy(createdAt = createdAt(it, insertedAt)) }
        return result
    }

    /**
     * The server's creation second, so every member reads the same "Added …",
     * with this device's own sub-second fraction so two devices' copies never tie.
     */
    public fun createdAt(
        server: Instant,
        insertedAt: Instant,
    ): Instant = Instant.ofEpochSecond(server.epochSecond, insertedAt.nano.toLong())

    /**
     * "Crossed out by Sam" for a trimmed, non-empty name (only shared lists sign a cross-out), else null: the row keeps its
     * usual second line. Pass the name only while the item `isCrossedOut` (iOS `crossedOutText(by:)`,
     * ServicesSharedListItemMerge.swift:368-374).
     */
    public fun crossedOutText(by: String?): String? = by?.let(SwiftText::trimmed)?.takeIf { it.isNotEmpty() }?.let { "Crossed out by $it" }

    /** "Added 2 min ago", plus "by Sam" on a shared list that knows who added it. */
    public fun addedText(
        relative: String,
        addedBy: String?,
        isShared: Boolean,
    ): String {
        val name = addedBy?.trim()?.takeIf { it.isNotEmpty() }
        return if (isShared && name != null) "Added $relative by $name" else "Added $relative"
    }

    private fun displayName(raw: String?): String? =
        raw
            ?.trim()
            ?.takeIf {
                it.isNotEmpty()
            }?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) }
}
