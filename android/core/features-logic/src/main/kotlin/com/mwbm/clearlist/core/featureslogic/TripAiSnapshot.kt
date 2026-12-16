package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * The snapshot a local trip uploads (AI trips A1; iOS `TripAISnapshot`, UtilitiesTripAISnapshot.swift; API_CONTRACT §2.16 and
 * §3.30 `localSnapshot`), built by the same rules as the server's `clearlist_trip_ai_snapshot` for a shared trip. The canonical
 * cases are `ios/ClearlistTests/TripAISnapshotVectors.json` (`TripAiSnapshotTest` reads that file): compared as parsed JSON,
 * nodes and plans ordered by their lowercase id.
 *
 * - NODES are the trip and every live list below it whose parents are live (at most 3 deep). A name is cut to its first 200
 *   Unicode SCALARS (code points: an emoji of several scalars splits exactly as Postgres and iOS do).
 * - ZONE: a node's own place's zone when the platform knows it BY NAME ([ZoneId.getAvailableZoneIds]; an offset form such as
 *   "GMT+9" never counts), else its parent's, up to the root's, else null. Never the device's zone: a trip with no zone has no
 *   days. `place.tz` is that same validated zone, so the server's check `zone == (place.tz ?: parent's zone)` holds.
 * - DAYS: the local dates of `eventAt` and of its effective end (else `eventAt`) in that zone; none without a zone or a start.
 * - PLANS: live, in a live list of the snapshot, not crossed out unless ticked. Times are whole-second UTC `Z`, rounded down;
 *   `endAt` is the stored end (only after a start, at most 7 days later, and then no duration), never computed from a duration.
 *   `booked` is only whether a booking reference exists. `travelMode` is `walk`, `drive` or `transit`, else null. Places carry
 *   name, address, lat, lng and the validated tz, never `mapsId`.
 * - NOTHING ELSE: no notes, booking references, costs, links, assignees, members or other lists.
 *
 * The rules live in [build] over plain rows, so the vectors run through it directly (deleted rows included) and again through
 * the models ([make]).
 */
public object TripAiSnapshot {
    // Rows in

    public data class NodeRow(
        val id: UUID,
        val parentId: UUID?,
        val name: String,
        val eventAt: Instant?,
        val eventEndAt: Instant?,
        val place: Place?,
        val deleted: Boolean = false,
    )

    public data class PlanRow(
        val id: UUID,
        val listId: UUID,
        val name: String,
        val dayDate: String?,
        val startAt: Instant?,
        val endAt: Instant?,
        val durationMinutes: Int?,
        val place: Place?,
        val travelMode: String?,
        val hasBooking: Boolean,
        val checked: Boolean,
        val crossedOut: Boolean,
        val deleted: Boolean = false,
    )

    // Snapshot out

    public data class PlaceOut(
        val name: String,
        val address: String?,
        val lat: Double,
        val lng: Double,
        val tz: String?,
    ) {
        public val json: JsonObject
            get() =
                JsonObject(
                    mapOf(
                        "name" to JsonPrimitive(name),
                        "address" to text(address),
                        "lat" to JsonPrimitive(lat),
                        "lng" to JsonPrimitive(lng),
                        "tz" to text(tz),
                    ),
                )
    }

    public data class Node(
        val id: UUID,
        val parentId: UUID?,
        val name: String,
        val zone: String?,
        val startDate: String?,
        val endDate: String?,
        val place: PlaceOut?,
    ) {
        public val json: JsonObject
            get() =
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive(TripAiStamp.lower(id)),
                        "parentId" to (parentId?.let { JsonPrimitive(TripAiStamp.lower(it)) } ?: JsonNull),
                        "name" to JsonPrimitive(name),
                        "zone" to text(zone),
                        "startDate" to text(startDate),
                        "endDate" to text(endDate),
                        "place" to (place?.json ?: JsonNull),
                    ),
                )
    }

    public data class Plan(
        val id: UUID,
        val listId: UUID,
        val name: String,
        val dayDate: String?,
        val startAt: Instant?,
        val endAt: Instant?,
        val durationMinutes: Int?,
        val place: PlaceOut?,
        val travelMode: String?,
        val booked: Boolean,
    ) {
        public val json: JsonObject
            get() =
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive(TripAiStamp.lower(id)),
                        "listId" to JsonPrimitive(TripAiStamp.lower(listId)),
                        "name" to JsonPrimitive(name),
                        "dayDate" to text(dayDate),
                        "startAt" to (startAt?.let { JsonPrimitive(TripAiStamp.string(it)) } ?: JsonNull),
                        "endAt" to (endAt?.let { JsonPrimitive(TripAiStamp.string(it)) } ?: JsonNull),
                        "durationMinutes" to (durationMinutes?.let(::JsonPrimitive) ?: JsonNull),
                        "place" to (place?.json ?: JsonNull),
                        "travelMode" to text(travelMode),
                        "booked" to JsonPrimitive(booked),
                    ),
                )
    }

    public data class Snapshot(
        val nodes: List<Node>,
        val plans: List<Plan>,
    ) {
        /** `{"nodes": […], "plans": […]}`, exactly the keys of §3.30, each list in lowercase id order. */
        public val json: JsonObject get() =
            JsonObject(
                mapOf(
                    "nodes" to JsonArray(nodes.map { it.json }),
                    "plans" to JsonArray(plans.map { it.json }),
                ),
            )
    }

    private fun text(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

    // Limits and words

    public const val NAME_SCALARS: Int = 200
    public const val PLAN_NAME_SCALARS: Int = 1000

    /** A stop reads at most 3 levels: the trip, a stop, a sub-stop. */
    public const val MAX_DEPTH: Int = 3
    public val travelModes: Set<String> = setOf("walk", "drive", "transit")

    /** The zones the platform knows by name (never an offset form such as "GMT+9"). */
    public val knownZones: Set<String> by lazy { ZoneId.getAvailableZoneIds().toSet() }

    /** The first [limit] Unicode scalars (code points) of [text]. */
    public fun cut(
        text: String,
        limit: Int,
    ): String = if (text.codePointCount(0, text.length) <= limit) text else text.substring(0, text.offsetByCodePoints(0, limit))

    /** A place as the server holds it, its zone kept only when the platform knows it by name. */
    public fun place(place: Place?): PlaceOut? {
        val bounded = ServerBounds.place(place) ?: return null
        val tz = bounded.timeZoneId?.takeIf { it in knownZones }
        return PlaceOut(bounded.name, bounded.address, bounded.latitude, bounded.longitude, tz)
    }

    // The rules

    private fun lowerId(id: UUID): String = TripAiStamp.lower(id)

    /** The snapshot of the trip [trip] from every list and plan row of its account (rows of other trips and deleted rows are ignored). */
    public fun build(
        trip: UUID,
        lists: List<NodeRow>,
        plans: List<PlanRow>,
    ): Snapshot {
        val byId = LinkedHashMap<UUID, NodeRow>()
        for (row in lists) if (!row.deleted) byId.putIfAbsent(row.id, row)
        val root = byId[trip] ?: return Snapshot(emptyList(), emptyList())

        // The trip, then each level of live children, so a parent's zone is known before its children's.
        val included = arrayListOf(root)
        val zones = HashMap<UUID, String?>()
        val depth = hashMapOf(root.id to 1)
        var index = 0
        while (index < included.size) {
            val parent = included[index]
            index += 1
            if ((depth[parent.id] ?: MAX_DEPTH) >= MAX_DEPTH) continue
            val children =
                byId.values
                    .filter { it.parentId == parent.id && depth[it.id] == null }
                    .sortedBy { lowerId(it.id) }
            for (child in children) {
                depth[child.id] = (depth[parent.id] ?: 1) + 1
                included += child
            }
        }

        val nodes = ArrayList<Node>()
        for (row in included) {
            val own = place(row.place)
            val inherited = if (row.id == trip) null else row.parentId?.let { zones[it] }
            val zone = own?.tz ?: inherited
            zones[row.id] = zone
            var startDate: String? = null
            var endDate: String? = null
            val start = row.eventAt
            if (zone != null && start != null) {
                // The stored end counts only when it isn't before the start or beyond the longest event.
                val end = ServerBounds.eventEnd(row.eventEndAt, start) ?: start
                val tz = ZoneId.of(zone)
                startDate = TripTime.localDate(start, tz)
                endDate = TripTime.localDate(end, tz)
            }
            nodes +=
                Node(
                    id = row.id,
                    parentId = if (row.id == trip) null else row.parentId,
                    name = cut(row.name, NAME_SCALARS),
                    zone = zone,
                    startDate = startDate,
                    endDate = endDate,
                    place = own,
                )
        }

        val live = nodes.map { it.id }.toSet()
        val seen = HashSet<UUID>()
        val out = ArrayList<Plan>()
        for (row in plans) {
            if (row.deleted || row.listId !in live || (row.crossedOut && !row.checked)) continue
            if (!seen.add(row.id)) continue
            val start = row.startAt?.let(TripAiStamp::wholeSecond)
            var end = row.endAt?.let(TripAiStamp::wholeSecond)
            if (end != null) {
                // As the server keeps plans: an end only from a start on, at most 7 days later.
                val kept = start != null && end >= start && end.epochSecond - start.epochSecond <= ServerBounds.MAX_PLAN_SPAN_SECONDS
                if (!kept) end = null
            }
            out +=
                Plan(
                    id = row.id,
                    listId = row.listId,
                    name = cut(row.name, PLAN_NAME_SCALARS),
                    dayDate = ServerBounds.dayDate(row.dayDate),
                    startAt = start,
                    endAt = end,
                    durationMinutes = if (end == null) ServerBounds.duration(row.durationMinutes) else null,
                    place = place(row.place),
                    travelMode = row.travelMode?.takeIf { it in travelModes },
                    booked = row.hasBooking,
                )
        }
        return Snapshot(nodes.sortedBy { lowerId(it.id) }, out.sortedBy { lowerId(it.id) })
    }

    // From the models

    /**
     * The trip [root]'s snapshot from the lists on this device (the trip, its stops and sub-stops, with their plans, [items] by
     * list), as the JSON `localSnapshot` takes. Only a local trip's is ever sent, and only after consent.
     */
    public fun make(
        root: ClearList,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
    ): JsonObject = snapshot(root, lists, items).json

    public fun snapshot(
        root: ClearList,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
    ): Snapshot {
        val tree = TripTree.tree(root.id, lists + root)
        val rows =
            tree.map { list ->
                NodeRow(
                    id = list.id,
                    parentId = if (list.id == root.id) null else list.parentListId,
                    name = list.name,
                    eventAt = list.eventDate,
                    eventEndAt = list.eventEndDate,
                    place = list.place,
                )
            }
        val planRows =
            tree.flatMap { list ->
                items[list.id].orEmpty().map { item ->
                    PlanRow(
                        id = item.id,
                        listId = list.id,
                        name = item.name,
                        dayDate = item.dayDate,
                        startAt = item.startAt,
                        endAt = item.endAt,
                        durationMinutes = item.durationMinutes,
                        place = item.place,
                        travelMode = item.travelModeToNext,
                        hasBooking = !item.bookingRef.isNullOrEmpty(),
                        checked = item.isChecked,
                        crossedOut = item.crossedOutAt != null,
                    )
                }
            }
        return build(root.id, rows, planRows)
    }

    // What the consent sheet lists

    /** One line of "View Data Being Shared": the same data the upload carries, in words. */
    public data class PreviewRow(
        val id: UUID,
        val kind: Kind,
        val title: String,
        /** Dates, the place with its coordinates, or a plan's time; null when there is nothing to add. */
        val detail: String?,
    ) {
        public enum class Kind { TRIP, STOP, PLAN }
    }

    /** The consent sheet's rows: each node (name, dates, place and coordinates) then each plan (name, time, place). */
    public fun preview(
        root: ClearList,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
    ): List<PreviewRow> = preview(snapshot(root, lists, items), root.id)

    public fun preview(
        snapshot: Snapshot,
        trip: UUID,
    ): List<PreviewRow> {
        fun placeText(place: PlaceOut?): String? =
            place?.let { "${it.name} (${String.format(Locale.ROOT, "%.4f", it.lat)}, ${String.format(Locale.ROOT, "%.4f", it.lng)})" }

        fun join(parts: List<String?>): String? =
            parts
                .filterNotNull()
                .filter { it.isNotEmpty() }
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" · ")
        val ordered = snapshot.nodes.sortedWith(compareBy({ if (it.id == trip) 0 else 1 }, { lowerId(it.id) }))
        val nodeRows =
            ordered.map { node ->
                val days = node.startDate?.let { start -> node.endDate?.let { if (it == start) start else "$start – $it" } ?: start }
                PreviewRow(
                    node.id,
                    if (node.id ==
                        trip
                    ) {
                        PreviewRow.Kind.TRIP
                    } else {
                        PreviewRow.Kind.STOP
                    },
                    node.name,
                    join(listOf(days, placeText(node.place))),
                )
            }
        val planRows =
            snapshot.plans.map { plan ->
                val time = plan.startAt?.let { TripAiStamp.string(it) }
                PreviewRow(plan.id, PreviewRow.Kind.PLAN, plan.name, join(listOf(plan.dayDate, time, placeText(plan.place))))
            }
        return nodeRows + planRows
    }
}
