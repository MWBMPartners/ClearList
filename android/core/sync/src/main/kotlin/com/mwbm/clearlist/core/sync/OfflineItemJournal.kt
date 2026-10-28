package com.mwbm.clearlist.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Durable local item edits and their common ancestor, plus the last state the
 * server is known to hold and pending deletions. Keeping both sides lets a
 * restart merge a collaborator's changes without discarding offline work.
 * Port of iOS `OfflineItemJournal` (SYNC_SPEC §3). Not thread-safe: the sync
 * engine owns it on one dispatcher. Missing keys decode as empty, as on iOS.
 */
@Serializable
public class OfflineItemJournal(
    @SerialName("entries") private val pendingEntries: MutableMap<String, Entry> = mutableMapOf(),
    @SerialName("acknowledged") private val acknowledgedFields: MutableMap<String, Acknowledged> = mutableMapOf(),
    @SerialName("deletions") private val pendingDeletions: MutableMap<String, String> = mutableMapOf(),
) {
    @Serializable
    public data class Entry(
        val listId: String,
        val fields: SyncedItemFields,
        /** The last server-known state; null means the server has never seen the item (an insert). */
        val baseline: SyncedItemFields? = null,
        val revision: String = UUID.randomUUID().toString(),
    )

    @Serializable
    public data class Acknowledged(
        val listId: String,
        val fields: SyncedItemFields,
    )

    public val entries: Map<String, Entry> get() = pendingEntries
    public val acknowledged: Map<String, Acknowledged> get() = acknowledgedFields

    /** Item id → list id. */
    public val deletions: Map<String, String> get() = pendingDeletions

    public fun entry(itemId: UUID): Entry? = pendingEntries[itemId.toString()]

    /** Records an unsent edit (always a new revision). Nothing once a deletion is recorded. */
    public fun record(
        itemId: UUID,
        listId: UUID,
        fields: SyncedItemFields,
        baseline: SyncedItemFields?,
    ): String {
        val revision = UUID.randomUUID().toString()
        val key = itemId.toString()
        if (key in pendingDeletions) return revision
        pendingEntries[key] = Entry(listId.toString(), fields, baseline ?: acknowledgedFields[key]?.fields, revision)
        return revision
    }

    /**
     * A remote row arrived for an item with an unsent edit: rebase the edit onto
     * it. A pending insert has no ancestor yet, so its captured local data wins.
     */
    public fun merge(
        remote: SyncedItemFields,
        itemId: UUID,
    ): SyncedItemFields? {
        val key = itemId.toString()
        val entry = pendingEntries[key] ?: return null
        val merged = entry.baseline?.let { remote.merging(entry.fields, it) } ?: entry.fields
        pendingEntries[key] = entry.copy(fields = merged, baseline = remote, revision = UUID.randomUUID().toString())
        return merged
    }

    public fun remember(
        fields: SyncedItemFields,
        itemId: UUID,
        listId: UUID,
    ) {
        val key = itemId.toString()
        if (key in pendingDeletions) return
        acknowledgedFields[key] = Acknowledged(listId.toString(), fields)
    }

    /**
     * A comparison point for a previously synced local row with no baseline.
     * Never assumes a known pending edit is acknowledged; the caller also forces
     * a full pull.
     */
    public fun seedMissingBaseline(
        fields: SyncedItemFields,
        itemId: UUID,
        listId: UUID,
        hasLegacyPendingEdit: Boolean,
    ): Boolean {
        val key = itemId.toString()
        if (key in acknowledgedFields || key in pendingEntries || key in pendingDeletions || hasLegacyPendingEdit) return false
        remember(fields, itemId, listId)
        return true
    }

    /** Drops a baseline that didn't describe a server row, so the next push is a full insert. */
    public fun forgetBaseline(itemId: UUID) {
        acknowledgedFields.remove(itemId.toString())
    }

    /**
     * A sent entry completed. The same revision is done; a newer one (even a
     * reversal) is rebased onto what was actually sent, so its next PATCH is
     * relative to the request that completed.
     */
    public fun acknowledge(
        itemId: UUID,
        sent: Entry,
    ) {
        val key = itemId.toString()
        val current = pendingEntries[key] ?: return
        remember(sent.fields, itemId, UUID.fromString(sent.listId))
        if (current.revision == sent.revision) pendingEntries.remove(key) else pendingEntries[key] = current.copy(baseline = sent.fields)
    }

    public fun removeItem(itemId: UUID) {
        pendingEntries.remove(itemId.toString())
        acknowledgedFields.remove(itemId.toString())
    }

    public fun recordDeletion(
        itemId: UUID,
        listId: UUID,
    ) {
        removeItem(itemId)
        pendingDeletions[itemId.toString()] = listId.toString()
    }

    public fun acknowledgeDeletion(itemId: UUID) {
        pendingDeletions.remove(itemId.toString())
    }

    public fun removeList(listId: UUID) {
        val list = listId.toString()
        pendingEntries.values.removeAll { it.listId == list }
        acknowledgedFields.values.removeAll { it.listId == list }
        pendingDeletions.values.removeAll { it == list }
    }
}
