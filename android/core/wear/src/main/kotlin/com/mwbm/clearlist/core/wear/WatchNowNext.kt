package com.mwbm.clearlist.core.wear

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * One upcoming plan as the watch reads it (the phone's `NowNextEntry`, docs/widgets/DESIGN.md W39): the data item's `nowNext`
 * key holds at most [MAX] of them. Dates are as a Swift `JSONEncoder` writes a `Date` (seconds since 2001-01-01).
 */
public data class WatchNowNext(
    val tripId: String,
    val tripName: String,
    val tripEmoji: String,
    val accentColorHex: String,
    val stopId: String,
    val day: String,
    val planId: String,
    val planName: String,
    val start: Instant,
    val leaveBy: Instant?,
    val caption: String,
    val startText: String,
    val journey: String?,
    val modeSymbol: String?,
    val directionsLink: String? = null,
) {
    public companion object {
        /** At most this many go in the data item. */
        public const val MAX: Int = 4

        /** The first [MAX] of [entries], encoded; empty for none. */
        public fun encode(entries: List<WatchNowNext>): ByteArray =
            JsonArray(entries.take(MAX).map(::json)).toString().toByteArray(Charsets.UTF_8)

        /** The entries in [bytes] (none when it isn't a valid array; an unreadable entry fails the lot). */
        public fun decode(bytes: ByteArray?): List<WatchNowNext> =
            runCatching {
                val root = Json.parseToJsonElement((bytes ?: return emptyList()).toString(Charsets.UTF_8)) as? JsonArray
                root?.map { read(it) ?: return emptyList() }.orEmpty()
            }.getOrDefault(emptyList())

        private fun json(e: WatchNowNext): JsonObject =
            JsonObject(
                buildMap<String, JsonElement> {
                    put("tripID", JsonPrimitive(e.tripId))
                    put("tripName", JsonPrimitive(e.tripName))
                    put("tripEmoji", JsonPrimitive(e.tripEmoji))
                    put("accentColorHex", JsonPrimitive(e.accentColorHex))
                    put("stopID", JsonPrimitive(e.stopId))
                    put("day", JsonPrimitive(e.day))
                    put("planID", JsonPrimitive(e.planId))
                    put("planName", JsonPrimitive(e.planName))
                    put("start", WatchSnapshotJson.number(referenceSeconds(e.start)))
                    e.leaveBy?.let { put("leaveBy", WatchSnapshotJson.number(referenceSeconds(it))) }
                    put("caption", JsonPrimitive(e.caption))
                    put("startText", JsonPrimitive(e.startText))
                    e.journey?.let { put("journey", JsonPrimitive(it)) }
                    e.modeSymbol?.let { put("modeSymbol", JsonPrimitive(it)) }
                    e.directionsLink?.let { put("directionsLink", JsonPrimitive(it)) }
                },
            )

        private fun read(element: JsonElement): WatchNowNext? {
            val o = element as? JsonObject ?: return null
            return WatchNowNext(
                tripId = o.string("tripID") ?: return null,
                tripName = o.string("tripName") ?: return null,
                tripEmoji = o.string("tripEmoji") ?: return null,
                accentColorHex = o.string("accentColorHex") ?: return null,
                stopId = o.string("stopID") ?: return null,
                day = o.string("day") ?: return null,
                planId = o.string("planID") ?: return null,
                planName = o.string("planName") ?: return null,
                start = o["start"]?.let(::jsonNumber)?.let(::fromReferenceSeconds) ?: return null,
                leaveBy = (o.optional("leaveBy", ::jsonNumber) ?: return null).value?.let(::fromReferenceSeconds),
                caption = o.string("caption") ?: return null,
                startText = o.string("startText") ?: return null,
                journey = (o.optional("journey") { it.stringOrNull() } ?: return null).value,
                modeSymbol = (o.optional("modeSymbol") { it.stringOrNull() } ?: return null).value,
                directionsLink = (o.optional("directionsLink") { it.stringOrNull() } ?: return null).value,
            )
        }
    }
}
