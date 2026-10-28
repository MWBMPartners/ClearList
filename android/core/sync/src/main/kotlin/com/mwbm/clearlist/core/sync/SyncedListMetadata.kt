package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A shared list's replicated fields (iOS `SyncedListMetadata`,
 * `ServicesListMetadataJournal.swift`; SYNC_SPEC §5). Pin, archive and list type
 * are personal or fixed, so they aren't here.
 */
@Serializable
public data class SyncedListMetadata(
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    val budget: Double? = null,
    /** Whole seconds. */
    val eventAt: Long? = null,
    val eventPlace: String? = null,
) {
    /** The event columns for a full row: only those that are set (older servers lack them). */
    public fun eventFields(): Map<String, JsonElement> =
        buildMap {
            eventAt?.let { put("event_at", stamp(it)) }
            eventPlace?.let { put("event_place", JsonPrimitive(it)) }
        }

    /**
     * The server's copy (this) with every field the user changed since
     * [baseline] kept. Without a baseline nothing proves a local value is an edit
     * rather than a stale copy, so the server's copy wins: keeping local values
     * would PATCH them over every member's list.
     */
    public fun merging(
        local: SyncedListMetadata,
        baseline: SyncedListMetadata?,
    ): SyncedListMetadata {
        baseline ?: return this
        return SyncedListMetadata(
            name = if (local.name != baseline.name) local.name else name,
            emoji = if (local.emoji != baseline.emoji) local.emoji else emoji,
            accentColorHex = if (local.accentColorHex != baseline.accentColorHex) local.accentColorHex else accentColorHex,
            budget = if (local.budget != baseline.budget) local.budget else budget,
            eventAt = if (local.eventAt != baseline.eventAt) local.eventAt else eventAt,
            eventPlace = if (local.eventPlace != baseline.eventPlace) local.eventPlace else eventPlace,
        )
    }

    /**
     * The PATCH body. With no baseline: name, emoji, colour and budget always,
     * event columns only once set. Clearing the budget or an event sends null.
     */
    public fun changes(since: SyncedListMetadata?): JsonObject =
        JsonObject(
            buildMap {
                if (since?.name != name) put("name", JsonPrimitive(name))
                if (since?.emoji != emoji) put("emoji", JsonPrimitive(emoji))
                if (since?.accentColorHex != accentColorHex) put("accent_color_hex", JsonPrimitive(accentColorHex))
                if (since == null || since.budget != budget) put("budget", budget?.let(::JsonPrimitive) ?: JsonNull)
                if (since?.eventAt != eventAt && (since != null || eventAt != null)) put("event_at", eventAt?.let(::stamp) ?: JsonNull)
                if (since?.eventPlace != eventPlace && (since != null || eventPlace != null)) {
                    put("event_place", eventPlace?.let(::JsonPrimitive) ?: JsonNull)
                }
            },
        )

    public fun applyTo(list: ClearList): ClearList =
        list.copy(
            name = name,
            emoji = emoji,
            accentColorHex = accentColorHex,
            budget = budget,
            eventDate =
                if (list.eventDate?.let(ServerBounds::epochSeconds) ==
                    eventAt
                ) {
                    list.eventDate
                } else {
                    eventAt?.let(ServerBounds::instant)
                },
            eventPlace = eventPlace,
        )

    public companion object {
        public fun from(list: ClearList): SyncedListMetadata =
            SyncedListMetadata(
                name = list.name,
                emoji = list.emoji,
                accentColorHex = list.accentColorHex,
                budget = ServerBounds.amount(list.budget),
                eventAt = list.eventDate?.let(ServerBounds::epochSeconds),
                eventPlace = list.eventPlace?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
            )

        /** The server's copy; remote places aren't re-bounded (the server's CHECK already holds them). */
        public fun from(remote: RemoteList): SyncedListMetadata =
            SyncedListMetadata(
                name = remote.name,
                emoji = remote.emoji,
                accentColorHex = remote.accentColorHex,
                budget = ServerBounds.amount(remote.budget),
                eventAt = SupabaseTimestamp.parse(remote.eventAt)?.let(ServerBounds::epochSeconds),
                eventPlace = remote.eventPlace,
            )

        private fun stamp(seconds: Long): JsonElement = JsonPrimitive(SupabaseTimestamp.format(ServerBounds.instant(seconds)))
    }
}
