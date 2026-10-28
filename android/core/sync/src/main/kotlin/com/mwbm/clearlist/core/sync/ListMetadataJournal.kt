package com.mwbm.clearlist.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Durable list-metadata edits not yet acknowledged, and the last state the
 * server is known to hold, per list (iOS `ListMetadataJournal`; SYNC_SPEC §5.2).
 * Not thread-safe: the sync engine owns it on one dispatcher.
 */
@Serializable
public class ListMetadataJournal(
    @SerialName("pending") private val pendingEntries: MutableMap<String, Entry> = mutableMapOf(),
    @SerialName("acknowledged") private val acknowledgedFields: MutableMap<String, SyncedListMetadata> = mutableMapOf(),
) {
    @Serializable
    public data class Entry(
        val fields: SyncedListMetadata,
        val baseline: SyncedListMetadata? = null,
        val revision: String = UUID.randomUUID().toString(),
    )

    public val pending: Map<String, Entry> get() = pendingEntries
    public val acknowledged: Map<String, SyncedListMetadata> get() = acknowledgedFields

    /**
     * Records the list's current fields. Nothing when they equal the acknowledged
     * state with nothing pending, or equal the pending entry. A reversal is kept
     * while an older version may be in flight; its acknowledgement rebases it.
     */
    public fun record(
        fields: SyncedListMetadata,
        listId: UUID,
    ) {
        val key = listId.toString()
        if (fields == acknowledgedFields[key] && key !in pendingEntries) return
        if (pendingEntries[key]?.fields == fields) return
        pendingEntries[key] = Entry(fields, acknowledgedFields[key])
    }

    /** A server copy arrived: merge local edits onto it and make it the baseline. Returns what the list should now show. */
    public fun receive(
        remote: SyncedListMetadata,
        local: SyncedListMetadata,
        listId: UUID,
    ): SyncedListMetadata {
        val key = listId.toString()
        val entry = pendingEntries[key]
        val baseline = acknowledgedFields[key]
        val merged =
            when {
                entry != null -> remote.merging(local, entry.baseline)
                baseline != null -> remote.merging(local, baseline)
                else -> remote
            }
        acknowledgedFields[key] = remote
        pendingEntries.remove(key)
        record(merged, listId)
        return merged
    }

    /** Takes the server's copy as both state and baseline (a join or rejoin): no unsent edit survives. */
    public fun adopt(
        remote: SyncedListMetadata,
        listId: UUID,
    ) {
        acknowledgedFields[listId.toString()] = remote
        pendingEntries.remove(listId.toString())
    }

    /**
     * Assumes the local copy is what the server last held, so only later edits
     * are sent. Never replaces a baseline or a pending entry.
     */
    public fun seedMissingBaseline(
        local: SyncedListMetadata,
        listId: UUID,
    ): Boolean {
        val key = listId.toString()
        if (key in acknowledgedFields || key in pendingEntries) return false
        acknowledgedFields[key] = local
        return true
    }

    /** A sent entry was stored: drop it, or rebase a newer one onto what was sent. */
    public fun acknowledge(
        entry: Entry,
        listId: UUID,
    ) {
        val key = listId.toString()
        val current = pendingEntries[key] ?: return
        acknowledgedFields[key] = entry.fields
        if (current.revision == entry.revision) pendingEntries.remove(key) else pendingEntries[key] = current.copy(baseline = entry.fields)
    }

    public fun removeList(listId: UUID) {
        pendingEntries.remove(listId.toString())
        acknowledgedFields.remove(listId.toString())
    }
}
