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
    /**
     * Lists whose acknowledged entry is only [seedMissingBaseline]'s assumption, not a state the server was seen to hold
     * (M5: a stop the server lacks must be uploaded, not removed, §4.4; iOS `seededKeys`,
     * ServicesListMetadataJournal.swift:263-266). Null when there are none, so journals written before M5 decode (as none).
     */
    @SerialName("seededKeys") private var seededKeys: MutableSet<String>? = null,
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
     * Whether the server was seen to hold this list (pulled, adopted or acknowledged), as opposed to a seeded assumption or
     * nothing (iOS `hasServerBaseline`, ServicesListMetadataJournal.swift:268-273).
     */
    public fun hasServerBaseline(listId: UUID): Boolean {
        val key = listId.toString()
        return key in acknowledgedFields && seededKeys?.contains(key) != true
    }

    /** The server was seen to hold [key]: it's no longer a seeded assumption (iOS `confirm`, :275-278). */
    private fun confirm(key: String) {
        val seeded = seededKeys ?: return
        if (!seeded.remove(key) || seeded.isNotEmpty()) return
        seededKeys = null
    }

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
        val stored = remote.copy(trip = remote.trip.filled((baseline ?: local).trip))
        val merged =
            when {
                entry != null -> stored.merging(local, entry.baseline)
                baseline != null -> stored.merging(local, baseline)
                else -> stored
            }
        acknowledgedFields[key] = stored
        confirm(key)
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
        confirm(listId.toString())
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
        seededKeys = (seededKeys ?: mutableSetOf()).apply { add(key) }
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
        confirm(key)
        if (current.revision == entry.revision) pendingEntries.remove(key) else pendingEntries[key] = current.copy(baseline = entry.fields)
    }

    /**
     * [entry] was sent, but the server stored another shape (it corrected a root, kept a layout on a trip with stops, or
     * kept the old shape for a non-owner): the stored shape becomes the baseline, and a newer pending entry that still
     * carries the sent shape takes the stored one, so the shape snaps back instead of being sent again (M5 §4.6; iOS
     * `acknowledge(_:listID:storedShape:)`, ServicesListMetadataJournal.swift:340-359). Returns the stored fields.
     */
    public fun acknowledge(
        entry: Entry,
        listId: UUID,
        storedShape: RemoteListShape,
    ): SyncedListMetadata {
        val key = listId.toString()
        val stored = entry.fields.adoptingStructure(storedShape)
        val current = pendingEntries[key] ?: return stored
        acknowledgedFields[key] = stored
        confirm(key)
        if (current.revision == entry.revision) {
            pendingEntries.remove(key)
        } else {
            val fields = if (current.fields.hasSameStructure(entry.fields)) current.fields.adoptingStructure(stored) else current.fields
            if (fields == stored) pendingEntries.remove(key) else pendingEntries[key] = current.copy(fields = fields, baseline = stored)
        }
        return stored
    }

    /**
     * The server refused the pending entry's shape (HTTP 400, `23514 clearlist_tree:`): its structure goes back to the
     * baseline's (none without one), and everything else stays pending. Returns the entry to send next, or null when only
     * the shape differed (iOS `dropStructure`, ServicesListMetadataJournal.swift:361-376).
     */
    public fun dropStructure(listId: UUID): Entry? {
        val key = listId.toString()
        val entry = pendingEntries[key] ?: return null
        val baseline = entry.baseline ?: acknowledgedFields[key]
        val fields = entry.fields.adoptingStructure(baseline ?: SyncedListMetadata(name = "", emoji = "", accentColorHex = ""))
        if (baseline != null && fields == baseline) {
            pendingEntries.remove(key)
            return null
        }
        return entry.copy(fields = fields).also { pendingEntries[key] = it }
    }

    public fun removeList(listId: UUID) {
        pendingEntries.remove(listId.toString())
        acknowledgedFields.remove(listId.toString())
        confirm(listId.toString())
    }
}
