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
 * `ServicesListMetadataJournal.swift:3-134`; SYNC_SPEC §5). Pin, archive and list type
 * are personal or fixed, so they aren't here.
 *
 * Two merge groups (M4 design §1.6): the dates ([eventAt], [eventEndAt]) and the place ([eventPlace], [place]). Each
 * merges and is PATCHed whole; every other field merges on its own.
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
    /**
     * The event's end (`event_end_at`, 20261107140000): whole seconds; null without a start, before it, or more than 366
     * days after it ([ServerBounds.eventEndSeconds]). Journals written before M4 decode it as null.
     */
    val eventEndAt: Long? = null,
    /** The structured place (`place_*`), within [ServerBounds.place]. Journals written before M4 decode it as null. */
    val place: SyncedPlace? = null,
) {
    /**
     * The event columns for a full row, only those that are set: `event_at`, `event_end_at`, `event_place`, and the six
     * `place_*` (explicit nulls for its missing optionals) once there's a place. A list that never had an end or a place
     * sends neither, so servers before 20261107140000 still take it (ServicesListMetadataJournal.swift:50-60).
     */
    public fun eventFields(): Map<String, JsonElement> =
        buildMap {
            eventAt?.let { put("event_at", stamp(it)) }
            eventEndAt?.let { put("event_end_at", stamp(it)) }
            eventPlace?.let { put("event_place", JsonPrimitive(it)) }
            place?.let { putAll(it.columns()) }
        }

    /**
     * [eventFields] with every event column, null when unset, for a list row only its owner writes
     * (`SupabaseRows.list(soleWriter = true)`: the first share and the personal backup). An event, end or place removed
     * after a backup is then removed on the server too, before anyone joins
     * (iOS `soleWriterEventFields`, ServicesListMetadataJournal.swift:62-73): `event_at`, M4's `event_end_at`, `event_place`
     * and the six `place_*` columns (20261107140000, which ROLLOUT requires before the apps ship), a set value winning.
     */
    public fun soleWriterEventFields(): Map<String, JsonElement> =
        mapOf("event_at" to JsonNull, "event_end_at" to JsonNull, "event_place" to JsonNull) +
            SyncedPlace.CLEARED_COLUMNS + eventFields()

    /**
     * The server's copy (this) with every field the user changed since
     * [baseline] kept, by group for the dates and the place
     * (ServicesListMetadataJournal.swift:67-91). Without a baseline nothing proves a
     * local value is an edit rather than a stale copy, so the server's copy wins:
     * keeping local values would PATCH them over every member's list.
     */
    public fun merging(
        local: SyncedListMetadata,
        baseline: SyncedListMetadata?,
    ): SyncedListMetadata {
        baseline ?: return this
        // Any local change to a group keeps all of its local fields, so a concurrent text edit and place pick (or start
        // and end) can't mix into a mismatched pair.
        val datesEdited = local.eventAt != baseline.eventAt || local.eventEndAt != baseline.eventEndAt
        val placeEdited = local.eventPlace != baseline.eventPlace || local.place != baseline.place
        return SyncedListMetadata(
            name = if (local.name != baseline.name) local.name else name,
            emoji = if (local.emoji != baseline.emoji) local.emoji else emoji,
            accentColorHex = if (local.accentColorHex != baseline.accentColorHex) local.accentColorHex else accentColorHex,
            budget = if (local.budget != baseline.budget) local.budget else budget,
            eventAt = if (datesEdited) local.eventAt else eventAt,
            eventEndAt = if (datesEdited) local.eventEndAt else eventEndAt,
            eventPlace = if (placeEdited) local.eventPlace else eventPlace,
            place = if (placeEdited) local.place else place,
        )
    }

    /**
     * The PATCH body (ServicesListMetadataJournal.swift:93-119). With no baseline: name, emoji, colour and budget
     * always, event columns only once set. Each event group is sent whole when any of it changed: `event_at` and
     * `event_place` when there's a baseline or a value; `event_end_at` and the six `place_*` only when the baseline's or
     * the current value is set, so an end or a place that was never set is never sent (older servers lack those
     * columns). Clearing sends null.
     */
    public fun changes(since: SyncedListMetadata?): JsonObject =
        JsonObject(
            buildMap {
                if (since?.name != name) put("name", JsonPrimitive(name))
                if (since?.emoji != emoji) put("emoji", JsonPrimitive(emoji))
                if (since?.accentColorHex != accentColorHex) put("accent_color_hex", JsonPrimitive(accentColorHex))
                if (since == null || since.budget != budget) put("budget", budget?.let(::JsonPrimitive) ?: JsonNull)
                if (since?.eventAt != eventAt || since?.eventEndAt != eventEndAt) {
                    if (since != null || eventAt != null) put("event_at", eventAt?.let(::stamp) ?: JsonNull)
                    if (since?.eventEndAt != null || eventEndAt != null) put("event_end_at", eventEndAt?.let(::stamp) ?: JsonNull)
                }
                if (since?.eventPlace != eventPlace || since?.place != place) {
                    if (since != null || eventPlace != null) put("event_place", eventPlace?.let(::JsonPrimitive) ?: JsonNull)
                    if (since?.place != null || place != null) putAll(place?.columns() ?: SyncedPlace.CLEARED_COLUMNS)
                }
            },
        )

    /**
     * [list] showing these fields (ServicesListMetadataJournal.swift:121-133). The dates are compared in whole seconds,
     * so a local sub-second time survives; the text and the place come from the same merged group, so they never
     * disagree. Kotlin's `==` on strings compares UTF-16 units, which is iOS's scalar-by-scalar `sameText`.
     */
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
            eventEndDate =
                if (list.eventEndDate?.let(ServerBounds::epochSeconds) == eventEndAt) {
                    list.eventEndDate
                } else {
                    eventEndAt?.let(ServerBounds::instant)
                },
            eventPlace = eventPlace,
            place = place?.toPlace(),
        )

    public companion object {
        public fun from(list: ClearList): SyncedListMetadata {
            val eventAt = list.eventDate?.let(ServerBounds::epochSeconds)
            return SyncedListMetadata(
                name = list.name,
                emoji = list.emoji,
                accentColorHex = list.accentColorHex,
                budget = ServerBounds.amount(list.budget),
                eventAt = eventAt,
                eventPlace = list.eventPlace?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                eventEndAt = ServerBounds.eventEndSeconds(list.eventEndDate?.let(ServerBounds::epochSeconds), eventAt),
                // The effective place (`EventPlace.effective`): one the text no longer names is never sent.
                place = ServerBounds.place(list.place)?.takeIf { list.eventPlace == it.name }?.let(SyncedPlace::from),
            )
        }

        /**
         * The server's copy. `event_place` isn't re-bounded (the server's CHECK already holds it), but the place is:
         * rounding is idempotent, and another writer's 7-decimal coordinate must not look like a local edit
         * (ServicesListMetadataJournal.swift:36-48). `"infinity"` timestamps parse as absent ([SupabaseTimestamp.parse]).
         */
        public fun from(remote: RemoteList): SyncedListMetadata {
            val eventAt = SupabaseTimestamp.parse(remote.eventAt)?.let(ServerBounds::epochSeconds)
            return SyncedListMetadata(
                name = remote.name,
                emoji = remote.emoji,
                accentColorHex = remote.accentColorHex,
                budget = ServerBounds.amount(remote.budget),
                eventAt = eventAt,
                eventPlace = remote.eventPlace,
                eventEndAt =
                    ServerBounds.eventEndSeconds(
                        SupabaseTimestamp.parse(remote.eventEndAt)?.let(ServerBounds::epochSeconds),
                        eventAt,
                    ),
                place = ServerBounds.place(SyncedPlace.from(remote))?.let(SyncedPlace::from),
            )
        }

        /** A whole-second UTC `Z` timestamp. */
        private fun stamp(seconds: Long): JsonElement = JsonPrimitive(SupabaseTimestamp.format(ServerBounds.instant(seconds)))
    }
}
