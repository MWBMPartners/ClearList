package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.8-1.10; iOS
// UtilitiesBookingImport.swift): the pure logic that turns the server's booking entries into plan drafts for a trip. No
// models, no UI, no network: it takes value snapshots of the trip (nodes, plans), the resolved places and the person's
// access, and answers with drafts, proposals (trip dates, new stops) and each draft's target stop and day. Imported plans
// never re-flow the person's other plans (D10). BookingVectors.json pins it against iOS ([BookingImportTest]).

// Reply types

public enum class BookingKind(
    public val raw: String,
) {
    FLIGHT("flight"),
    TRAIN("train"),
    BUS("bus"),
    FERRY("ferry"),
    HOTEL("hotel"),
    CAR("car"),
    EVENT("event"),
    RESTAURANT("restaurant"),
    OTHER("other"),
    ;

    public val isTransport: Boolean get() = this == FLIGHT || this == TRAIN || this == BUS || this == FERRY

    public companion object {
        /** The kind with this word (any case), else null. */
        public fun fromRaw(raw: String): BookingKind? = SwiftText.lowercased(raw).let { word -> entries.firstOrNull { it.raw == word } }
    }
}

/** A place as the model read it (all text, none of it resolved yet). */
public data class BookingPlace(
    val name: String? = null,
    val address: String? = null,
    val city: String? = null,
    val country: String? = null,
    val code: String? = null,
    val timeZone: String? = null,
)

/** Where and when a booking starts or ends: local `yyyy-MM-dd` and `HH:mm`, exactly as printed. */
public data class BookingEndpoint(
    val date: String? = null,
    val time: String? = null,
    val place: BookingPlace? = null,
)

/**
 * One thing the traveller will be at (the reply's `booking.entries[i]`). [fromJson] reads it as leniently as iOS: an unknown
 * `kind` is `other`, a missing or wrong-typed optional is null, a missing `title` gives null (the entry is skipped).
 */
public data class BookingEntry(
    val kind: BookingKind,
    val title: String,
    val number: String? = null,
    val reference: String? = null,
    val start: BookingEndpoint? = null,
    val end: BookingEndpoint? = null,
    val costMinor: Long? = null,
    val currency: String? = null,
    val details: String? = null,
) {
    /**
     * The entry with the server's bounds applied again (§1.6, through [ServerBounds.text]): trimmed text cut to its limit
     * (empty is null), codes `[A-Z0-9]{2,5}`, zones kept only when valid, real dates and `HH:MM` times (a time without a
     * date is dropped), a cost only with both parts. Null when no title, number or place name is left. Idempotent.
     */
    public fun bounded(): BookingEntry? {
        fun clean(
            value: String?,
            limit: Int,
        ): String? {
            value ?: return null
            val cut = SwiftText.trimmed(ServerBounds.text(SwiftText.trimmed(value), limit))
            return cut.ifEmpty { null }
        }

        fun place(p: BookingPlace?): BookingPlace? {
            p ?: return null
            var name = clean(p.name, 200)
            val city = clean(p.city, 100)
            if (name == null && city == null) return null
            if (name == null) name = city
            return BookingPlace(
                name = name,
                address = clean(p.address, 500),
                city = city,
                country = clean(p.country, 100),
                code = BookingText.code(p.code),
                timeZone = ServerBounds.timeZoneId(p.timeZone)?.takeIf { TripCalendar.namedZone(it) != null },
            )
        }

        fun endpoint(e: BookingEndpoint?): BookingEndpoint? {
            e ?: return null
            val date = e.date?.takeIf { TripTime.parseDay(it) != null }
            val time = if (date == null) null else e.time?.takeIf { BookingText.minute(it) != null }
            val p = place(e.place)
            return if (date == null && time == null && p == null) null else BookingEndpoint(date, time, p)
        }

        val start = endpoint(start)
        val end = endpoint(end)
        val number = clean(number, 20)
        val title = clean(title, 200) ?: number ?: start?.place?.name ?: end?.place?.name ?: return null
        val cost = ServerBounds.cost(costMinor, currency)
        return BookingEntry(
            kind = kind,
            title = title,
            number = number,
            reference = ServerBounds.bookingRef(reference),
            start = start,
            end = end,
            costMinor = cost?.first,
            currency = cost?.second,
            details = clean(details, 300),
        )
    }

    public companion object {
        /** The entries of a reply's `booking.entries` array; an entry that can't be read (no title) is skipped. */
        public fun listFromJson(entries: JsonElement?): List<BookingEntry> = (entries as? JsonArray)?.mapNotNull(::fromJson).orEmpty()

        /** One entry, or null when it has no string `title` (or isn't an object). */
        public fun fromJson(element: JsonElement): BookingEntry? {
            val o = element as? JsonObject ?: return null
            val title = o.string("title") ?: return null
            return BookingEntry(
                kind = o.string("kind")?.let { BookingKind.fromRaw(it) } ?: BookingKind.OTHER,
                title = title,
                number = o.string("number"),
                reference = o.string("reference"),
                start = endpoint(o["start"]),
                end = endpoint(o["end"]),
                costMinor = o.long("costMinor"),
                currency = o.string("currency"),
                details = o.string("details"),
            )
        }

        private fun endpoint(element: JsonElement?): BookingEndpoint? {
            val o = element as? JsonObject ?: return null
            return BookingEndpoint(o.string("date"), o.string("time"), place(o["place"]))
        }

        private fun place(element: JsonElement?): BookingPlace? {
            val o = element as? JsonObject ?: return null
            return BookingPlace(
                o.string("name"),
                o.string("address"),
                o.string("city"),
                o.string("country"),
                o.string("code"),
                o.string("timeZone"),
            )
        }

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

        /** A whole JSON number; a string, a fraction or `null` is no cost. */
        private fun JsonObject.long(key: String): Long? {
            val p = this[key] as? JsonPrimitive ?: return null
            if (p is JsonNull || p.isString) return null
            return p.content.toLongOrNull()
        }
    }
}

// The trip, as values

/**
 * A trip node (the root, a stop or a sub-stop) reduced to what placement reads. The first node with no [parent] is the
 * root; [order] is its position in the trip tree (the root first). [zoneId] is the node's own zone (`TripTree.ownZone`):
 * null inherits the parent's, up to the device's.
 */
public data class BookingNode(
    val id: String,
    val parent: String? = null,
    val name: String,
    val zoneId: String? = null,
    val firstDay: String? = null,
    val lastDay: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val order: Int = 0,
)

/** A live plan of the trip, for the duplicate check. */
public data class BookingExistingPlan(
    val name: String,
    val bookingRef: String? = null,
    /** Whole seconds since 1970; null for an untimed plan. */
    val startAt: Long? = null,
    val dayDate: String? = null,
)

/** Everything [BookingPlans.build] reads besides the entries. */
public data class BookingContext(
    /** The device's local date, `yyyy-MM-dd`. */
    val today: String,
    val deviceZone: ZoneId,
    val locale: Locale = Locale.forLanguageTag("en-GB"),
    /** `access.canEdit`: may change the trip's details (the trip-dates proposal). */
    val canEdit: Boolean,
    /** `access.canShape`: the owner, who may add stops. */
    val canShape: Boolean,
    val nodes: List<BookingNode>,
    val plans: List<BookingExistingPlan> = emptyList(),
    /** Resolved places by query ([BookingText.placeQuery]); a query that is missing didn't resolve. */
    val resolved: Map<String, Place> = emptyMap(),
) {
    public companion object {
        /** A new trip ("Add to ▸ New Trip"): a root without dates, which the person can edit and shape. */
        public fun newTrip(
            today: String,
            deviceZone: ZoneId,
            locale: Locale = Locale.forLanguageTag("en-GB"),
            resolved: Map<String, Place> = emptyMap(),
        ): BookingContext =
            BookingContext(
                today = today,
                deviceZone = deviceZone,
                locale = locale,
                canEdit = true,
                canShape = true,
                nodes = listOf(BookingNode(id = "new-trip", name = "Trip")),
                resolved = resolved,
            )
    }
}

/** Which proposals are switched on (the review's toggles; all on by default). */
public data class BookingAccept(
    val tripDates: Boolean = true,
    /** Indexes into [BookingBuild.stops]; null means all of them. */
    val stops: Set<Int>? = null,
) {
    public fun accepts(stop: Int): Boolean = stops?.contains(stop) ?: true

    public companion object {
        public val ALL: BookingAccept = BookingAccept()
    }
}

// Output

/** Where a draft goes. */
public sealed interface BookingTarget {
    /** The vectors' spelling: the node id, `new:<i>`, or `not-in-stop`. */
    public val text: String

    /** A stop (or the root of a trip without stops) by id. */
    public data class Node(
        val id: String,
    ) : BookingTarget {
        override val text: String get() = id
    }

    /** The accepted new stop at this index of [BookingBuild.stops]. */
    public data class NewStop(
        val index: Int,
    ) : BookingTarget {
        override val text: String get() = "new:$index"
    }

    /** The trip itself: "Trip · not in a stop". */
    public data object NotInStop : BookingTarget {
        override val text: String get() = "not-in-stop"
    }
}

public enum class BookingRole(
    public val raw: String,
    /** Sort order of drafts that start at the same moment of the same entry. */
    public val order: Int,
) {
    DEPART("depart", 0),
    ARRIVE("arrive", 1),
    CHECK_IN("checkIn", 2),
    CHECK_OUT("checkOut", 5),
    PICK_UP("pickUp", 3),
    DROP_OFF("dropOff", 6),
    SINGLE("single", 4),
    ;

    /** Arrivals and starts go to the stop that starts latest among equals; departures and ends to the earliest. */
    public val prefersLatestStop: Boolean get() = this == ARRIVE || this == CHECK_IN || this == PICK_UP || this == SINGLE
}

public data class BookingFlags(
    /** A plan of the trip already matches (§1.10): the draft starts excluded. */
    val duplicate: Boolean = false,
    /** The endpoint's zone wasn't known, so its clock time was read in the stop's zone (or the device's). */
    val zoneGuessed: Boolean = false,
    /**
     * F8 §2 (docs/plans/designs/F8-suggestions-you-can-trust.md): a hotel whose place is near another stop than the one its
     * dates put it in (or near a stop while in none): that stop, for the row to point out and move to.
     */
    val nearStop: BookingTarget? = null,
)

/** A plan to add. Names and notes are data literals (English, synced); times are whole seconds since 1970. */
public data class BookingDraft(
    /** `"<entry index>-<role>"`: stable across rebuilds, so the review's overrides survive a toggle. */
    val key: String,
    val entryIndex: Int,
    val kind: BookingKind,
    val role: BookingRole,
    val name: String,
    val start: Long?,
    val end: Long?,
    val dayDate: String?,
    /** The endpoint's printed date and minute of day, kept to recompute the day when the target changes. */
    val date: String?,
    val minute: Int?,
    /** The zone [start] was read in was known (resolved or the server's), not guessed. */
    val zoneKnown: Boolean,
    /** The target's zone: what the review shows times in. */
    val zoneId: String,
    val place: Place?,
    /** The extracted place's name for display when it didn't resolve (no coordinates, so no [place]). */
    val placeLabel: String?,
    /** The query that didn't resolve (also the notes' first line, `📍 <query>`). */
    val placeQuery: String?,
    val bookingRef: String?,
    val costMinor: Long?,
    val currency: String?,
    val notes: String?,
    val travelModeToNext: String?,
    val target: BookingTarget,
    val included: Boolean,
    val flags: BookingFlags,
)

public data class BookingTripDates(
    val firstDay: String,
    val lastDay: String,
    val placeQuery: String?,
    val place: Place?,
    /** The city the dates are in, for the toggle's text and a new trip's name. */
    val city: String?,
)

public data class BookingStopProposal(
    val name: String,
    val placeQuery: String?,
    val place: Place?,
    val firstDay: String,
    val lastDay: String,
)

/** A stop the review's "Stop" picker offers. */
public data class BookingChoice(
    val target: BookingTarget,
    val name: String,
    val zoneId: String,
    val firstDay: String?,
    val lastDay: String?,
)

public data class BookingBuild(
    val tripDates: BookingTripDates?,
    val stops: List<BookingStopProposal>,
    /** In sort order; the screens' row index is the index here. */
    val drafts: List<BookingDraft>,
    val choices: List<BookingChoice>,
)

// Places

public object BookingPlaces {
    /** At most this many lookups per import. */
    public const val MAX_QUERIES: Int = 8

    /**
     * The distinct queries to resolve, in entry order (start, then end), then the trip-dates and new-stop cities, cut to
     * [MAX_QUERIES]. The rest stay unresolved. `context.resolved` is ignored; zones come from the server.
     */
    public fun queries(
        entries: List<BookingEntry>,
        context: BookingContext,
    ): List<String> {
        val bounded = entries.mapNotNull { it.bounded() }
        val result = ArrayList<String>()

        fun add(query: String?) {
            if (query != null && query !in result) result += query
        }
        for (entry in bounded) {
            add(BookingText.placeQuery(entry.start?.place, entry.kind))
            add(BookingText.placeQuery(entry.end?.place, entry.kind))
        }
        val build = BookingPlans.build(bounded, context.copy(resolved = emptyMap()))
        add(build.tripDates?.placeQuery)
        for (stop in build.stops) add(stop.placeQuery)
        return result.take(MAX_QUERIES)
    }
}

// Mapping, placement, proposals, duplicates

public object BookingPlans {
    /** `list_items.travel_mode_to_next` for "the trip continues somewhere else" (D6). */
    public const val NO_GAP: String = TravelMode.NO_GAP

    /** `TripLayout.MAX_DEPTH` and `MAX_LISTS` (M5), repeated here. */
    public const val MAX_DEPTH: Int = 3
    public const val MAX_LISTS: Int = 50

    /** A transport leg's arrival counts as a connection when the next leg leaves this soon after. */
    public const val CONNECTION_WINDOW: Long = 24 * 3_600L
    public const val CONNECTION_METERS: Double = 1_000.0
    public const val EVENT_SPAN_SECONDS: Long = 24 * 3_600L

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    // Tree

    private class Tree(
        val nodes: List<BookingNode>,
        val deviceZone: ZoneId,
    ) {
        val root: BookingNode get() = nodes.firstOrNull { it.parent == null } ?: nodes[0]
        val leaves: List<BookingNode> get() = nodes.filter { node -> nodes.none { it.parent == node.id } }

        fun node(id: String?): BookingNode? = if (id == null) null else nodes.firstOrNull { it.id == id }

        fun zone(node: BookingNode): ZoneId {
            var current: BookingNode? = node
            repeat(MAX_DEPTH) {
                val n = current ?: return deviceZone
                n.zoneId?.let { TripCalendar.namedZone(it) }?.let { return it }
                current = node(n.parent)
            }
            return deviceZone
        }

        fun coordinate(node: BookingNode): TravelPoint? {
            var current: BookingNode? = node
            repeat(MAX_DEPTH) {
                val n = current ?: return null
                val lat = n.latitude
                val lng = n.longitude
                if (lat != null && lng != null) return TravelPoint(lat, lng)
                current = node(n.parent)
            }
            return null
        }

        fun target(node: BookingNode): BookingTarget {
            if (node.id.startsWith("new:")) {
                node.id
                    .substring(4)
                    .toIntOrNull()
                    ?.let { return BookingTarget.NewStop(it) }
            }
            return BookingTarget.Node(node.id)
        }

        /** Whether [day] is one of the node's days (its range, at most [TripTime.DAY_LIMIT]). */
        fun contains(
            day: String,
            node: BookingNode,
        ): Boolean {
            val a = node.firstDay?.let { TripTime.parseDay(it) } ?: return false
            val b = TripTime.parseDay(day) ?: return false
            val offset = b.toEpochDay() - a.toEpochDay()
            if (offset < 0 || offset >= TripTime.DAY_LIMIT) return false
            val last = node.lastDay ?: return offset == 0L
            return day <= last
        }
    }

    // Endpoints

    private class Ep(
        val date: String?,
        val minute: Int?,
        val place: BookingPlace?,
        val query: String?,
        val resolved: Place?,
        /** The resolved place's zone, else the server's. */
        val zone: ZoneId?,
    ) {
        val point: TravelPoint? get() = resolved?.let { TravelPoint(it.latitude, it.longitude) }
    }

    private fun endpoint(
        e: BookingEndpoint?,
        fallback: BookingPlace? = null,
        kind: BookingKind,
        context: BookingContext,
    ): Ep {
        val place = e?.place ?: fallback
        val query = BookingText.placeQuery(place, kind)
        val resolved = query?.let { context.resolved[it] }
        val zone = (resolved?.timeZoneId ?: place?.timeZone)?.let { TripCalendar.namedZone(it) }
        return Ep(e?.date, BookingText.minute(e?.time), place, query, resolved, zone)
    }

    // Placement (§1.10)

    private class Placement(
        val target: BookingTarget,
        val zone: ZoneId,
        val guessed: Boolean,
        val dayDate: String?,
        val instant: Instant?,
        val hadCandidate: Boolean,
    )

    /** Chooses where a dated endpoint goes: the stop whose zone matches, then the nearest, then by role. */
    private fun place(
        ep: Ep,
        role: BookingRole,
        tree: Tree,
    ): Placement? {
        val date = ep.date ?: return null
        val known = ep.zone
        var instant: Instant? = known?.let { zone -> ep.minute?.let { TripTime.instant(date, it, zone) } }

        fun day(leaf: BookingNode): String = instant?.let { TripTime.localDate(it, tree.zone(leaf)) } ?: date
        var candidates = tree.leaves.filter { tree.contains(day(it), it) }
        if (candidates.size > 1 && known != null) {
            val at = (instant ?: TripTime.noon(date, known) ?: Instant.ofEpochSecond(0)).epochSecond
            val wanted = TripTime.offset(known, at)
            val same = candidates.filter { TripTime.offset(tree.zone(it), at) == wanted }
            if (same.isNotEmpty()) candidates = same
        }
        val point = ep.point
        if (candidates.size > 1 && point != null) {
            val ranked = candidates.mapNotNull { leaf -> tree.coordinate(leaf)?.let { leaf to meters(it, point) } }
            val best = ranked.minOfOrNull { it.second }
            if (best != null) candidates = ranked.filter { it.second == best }.map { it.first }
        }
        if (candidates.size > 1) {
            val firsts = candidates.mapNotNull { it.firstDay }
            val pick = if (role.prefersLatestStop) firsts.maxOrNull() else firsts.minOrNull()
            if (pick != null) candidates = candidates.filter { it.firstDay == pick }
        }
        candidates = candidates.sortedWith(compareBy<BookingNode> { it.order }.thenBy { it.id })
        val leaf = candidates.firstOrNull()
        if (leaf != null) {
            val zone = tree.zone(leaf)
            if (known == null) instant = ep.minute?.let { TripTime.instant(date, it, zone) }
            return Placement(
                target = tree.target(leaf),
                zone = zone,
                guessed = known == null && ep.minute != null,
                dayDate = instant?.let { TripTime.localDate(it, zone) } ?: date,
                instant = instant,
                hadCandidate = true,
            )
        }
        // Not in a stop: the trip's own days, read in the root's zone (where such plans show).
        val root = tree.root
        val zone = tree.zone(root)
        if (known == null) instant = ep.minute?.let { TripTime.instant(date, it, zone) }
        val local = instant?.let { TripTime.localDate(it, zone) } ?: date
        return Placement(
            target = BookingTarget.NotInStop,
            zone = zone,
            guessed = known == null && ep.minute != null,
            dayDate = if (tree.contains(local, root)) local else null,
            instant = instant,
            hadCandidate = false,
        )
    }

    /**
     * F8 §2: the stop a hotel's place is near when its dates put it elsewhere: the nearest stop within [TripStay.NEAR_METERS]
     * (stops within [TripStay.SAME_TOWN_METERS] of it as near), unless the draft's own is among them. Null for other kinds, a
     * hotel without a place, or one near none.
     */
    private fun nearStop(
        draft: BookingDraft,
        tree: Tree,
    ): BookingTarget? {
        val place = draft.place
        if (draft.kind != BookingKind.HOTEL || place == null) return null
        val hotel = TravelPoint(place.latitude, place.longitude)
        val near =
            tree.leaves
                .sortedWith(compareBy<BookingNode>({ it.order }, { it.id }))
                .mapNotNull { leaf -> tree.coordinate(leaf)?.let { tree.target(leaf) to meters(it, hotel) } }
                .filter { it.second <= TripStay.NEAR_METERS }
        val best = near.minOfOrNull { it.second } ?: return null
        val tied = near.filter { it.second <= best + TripStay.SAME_TOWN_METERS }
        if (tied.any { it.first == draft.target }) return null
        return tied.firstOrNull()?.first
    }

    // Build

    /**
     * Maps the entries to drafts and proposals for the trip in [context] (§1.9-1.10). Entries are bounded again
     * ([BookingEntry.bounded]); the survivors keep their order and number the drafts' `entryIndex`.
     */
    public fun build(
        rawEntries: List<BookingEntry>,
        context: BookingContext,
        accept: BookingAccept = BookingAccept.ALL,
    ): BookingBuild {
        val entries = rawEntries.mapNotNull { it.bounded() }
        val baseNodes = context.nodes.ifEmpty { listOf(BookingNode(id = "root", name = "Trip")) }
        val base = Tree(baseNodes, context.deviceZone)
        val root = base.root

        // Proposals, against the trip as it is.
        var tripDates: BookingTripDates? = null
        if (base.nodes.size == 1 && root.firstDay == null && context.canEdit) tripDates = proposeTripDates(entries, context)
        var stops: List<BookingStopProposal> = emptyList()
        if (context.canShape && (base.nodes.size > 1 || root.firstDay != null)) {
            stops = proposeStops(entries, context, base)
            stops = stops.take(maxOf(0, MAX_LISTS - base.nodes.size))
        }

        // The trip with the accepted proposals, which placement runs against.
        val nodes = baseNodes.toMutableList()
        val dates = tripDates
        if (dates != null && accept.tripDates) {
            val index = nodes.indexOfFirst { it.id == root.id }
            if (index >= 0) {
                var node = nodes[index].copy(firstDay = dates.firstDay, lastDay = dates.lastDay)
                dates.place?.let { place ->
                    node = node.copy(zoneId = place.timeZoneId ?: node.zoneId, latitude = place.latitude, longitude = place.longitude)
                }
                nodes[index] = node
            }
        }
        val maxOrder = nodes.maxOfOrNull { it.order } ?: 0
        for ((index, stop) in stops.withIndex()) {
            if (!accept.accepts(index)) continue
            nodes +=
                BookingNode(
                    id = "new:$index",
                    parent = root.id,
                    name = stop.name,
                    zoneId = stop.place?.timeZoneId,
                    firstDay = stop.firstDay,
                    lastDay = stop.lastDay,
                    latitude = stop.place?.latitude,
                    longitude = stop.place?.longitude,
                    order = maxOrder + 1 + index,
                )
        }
        val tree = Tree(nodes, context.deviceZone)

        var drafts = ArrayList<BookingDraft>()
        for ((index, entry) in entries.withIndex()) drafts += makeDrafts(entry, index, tree, context)
        drafts = ArrayList(removingConnections(drafts, entries, context))
        drafts =
            ArrayList(
                drafts.map { draft ->
                    val duplicate = isDuplicate(draft, context.plans)
                    draft.copy(flags = draft.flags.copy(duplicate = duplicate, nearStop = nearStop(draft, tree)), included = !duplicate)
                },
            )
        val rootZone = tree.zone(tree.root)

        fun key(d: BookingDraft): Long {
            d.start?.let { return it }
            val day = d.dayDate
            if (day != null) TripTime.noon(day, TripCalendar.namedZone(d.zoneId) ?: rootZone)?.let { return it.epochSecond }
            return Long.MAX_VALUE
        }
        val sorted = drafts.sortedWith(compareBy<BookingDraft> { key(it) }.thenBy { it.entryIndex }.thenBy { it.role.order })

        val choices =
            tree.leaves
                .sortedWith(compareBy<BookingNode> { it.order }.thenBy { it.id })
                .mapTo(ArrayList()) { leaf ->
                    BookingChoice(tree.target(leaf), leaf.name, tree.zone(leaf).id, leaf.firstDay, leaf.lastDay)
                }
        val rootNode = tree.root
        if (tree.nodes.size > 1) {
            choices += BookingChoice(BookingTarget.NotInStop, rootNode.name, rootZone.id, rootNode.firstDay, rootNode.lastDay)
        }
        return BookingBuild(tripDates, stops, sorted, choices)
    }

    // Drafts per entry (§1.9)

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun makeDrafts(
        entry: BookingEntry,
        index: Int,
        tree: Tree,
        context: BookingContext,
    ): List<BookingDraft> {
        val drafts = ArrayList<BookingDraft>()
        val kind = entry.kind
        val ref = entry.reference
        val details = entry.details?.let { listOf(it) } ?: emptyList()

        /** One draft from an endpoint, its placement and the plan's fields. */
        fun draft(
            role: BookingRole,
            name: String,
            ep: Ep,
            other: Ep?,
            end: Long? = null,
            cost: Boolean = false,
            lines: List<String> = emptyList(),
            mode: String? = null,
            placed: Placement? = null,
        ): BookingDraft? {
            var placement = placed ?: place(ep, role, tree)
            if (placement == null && other != null) placement = place(other, role, tree)
            var start: Long? = null
            var dayDate: String? = null
            var target: BookingTarget = BookingTarget.NotInStop
            var zone = tree.zone(tree.root)
            var guessed = false
            if (ep.date != null && placement != null) {
                start = if (ep.minute == null) null else placement.instant?.epochSecond
                dayDate = placement.dayDate
                target = placement.target
                zone = placement.zone
                guessed = placement.guessed
            } else if (placement != null) {
                // No date: an Idea in the stop of the entry's other endpoint.
                target = placement.target
                zone = placement.zone
            }
            val unresolved = if (ep.place != null && ep.resolved == null) ep.query else null
            val all = lines.toMutableList()
            if (unresolved != null) all.add(0, "📍 $unresolved")
            val notes = if (all.isEmpty()) null else ServerBounds.text(all.joinToString("\n"), ServerBounds.NOTES_LENGTH)
            var endTime = end
            if (start != null && endTime != null && (endTime <= start || ServerBounds.planTimes(start, endTime, null).second == null)) {
                endTime = null
            }
            return BookingDraft(
                key = "$index-${role.raw}",
                entryIndex = index,
                kind = kind,
                role = role,
                name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
                start = start,
                end = if (start == null) null else endTime,
                dayDate = dayDate,
                date = ep.date,
                minute = ep.minute,
                zoneKnown = ep.zone != null,
                zoneId = zone.id,
                place = ep.resolved,
                placeLabel = ep.resolved?.name ?: ep.place?.name ?: ep.place?.city,
                placeQuery = unresolved,
                bookingRef = ref,
                costMinor = if (cost) entry.costMinor else null,
                currency = if (cost) entry.currency else null,
                notes = notes,
                travelModeToNext = mode,
                target = target,
                included = true,
                flags = BookingFlags(duplicate = false, zoneGuessed = guessed),
            )
        }

        val startEp = endpoint(entry.start, kind = kind, context = context)
        val endEp = endpoint(entry.end, kind = kind, context = context)

        when (kind) {
            BookingKind.FLIGHT, BookingKind.TRAIN, BookingKind.BUS, BookingKind.FERRY -> {
                // The arrival, placed first: it gives the departure's end and the arrival note.
                val arrival = place(endEp, BookingRole.ARRIVE, tree)
                val departPlacement = place(startEp, BookingRole.DEPART, tree)
                val arrivalInstant = if (endEp.minute == null) null else arrival?.instant
                val lines = details.toMutableList()
                if (arrivalInstant != null && arrival != null && departPlacement != null) {
                    // The arrival's own zone (its place's), not the stop it lands in: "not in a stop" reads in the root's.
                    val arrivalZone = endEp.zone ?: arrival.zone
                    val at = arrivalInstant.epochSecond
                    if (TripTime.offset(arrivalZone, at) != TripTime.offset(departPlacement.zone, at)) {
                        val city = BookingText.zoneCity(arrivalZone.id) ?: endEp.place?.city ?: "local"
                        lines += "Arrives ${TripText.time(arrivalInstant, arrivalZone, context.locale)} $city time"
                    }
                }
                val makesArrive = endEp.date != null && endEp.minute != null && endEp.place != null
                draft(
                    BookingRole.DEPART,
                    BookingText.departName(entry),
                    startEp,
                    endEp,
                    end = arrivalInstant?.epochSecond,
                    cost = true,
                    lines = lines,
                    mode = if (makesArrive) NO_GAP else null,
                    placed = departPlacement,
                )?.let { drafts += it }
                if (makesArrive) {
                    draft(BookingRole.ARRIVE, BookingText.arriveName(entry), endEp, null, placed = arrival)?.let { drafts += it }
                }
            }

            BookingKind.HOTEL -> {
                val checkIn = TripStay.checkInName(entry.title)
                draft(BookingRole.CHECK_IN, checkIn, startEp, endEp, cost = true, lines = details)?.let { drafts += it }
                val out = endpoint(entry.end, entry.start?.place, kind, context)
                if (out.date != null) draft(BookingRole.CHECK_OUT, TripStay.checkOutName(entry.title), out, null)?.let { drafts += it }
            }

            BookingKind.CAR -> {
                draft(BookingRole.PICK_UP, "Pick up: ${entry.title}", startEp, endEp, cost = true, lines = details)?.let { drafts += it }
                val out = endpoint(entry.end, entry.start?.place, kind, context)
                if (out.date != null) draft(BookingRole.DROP_OFF, "Drop off: ${entry.title}", out, null)?.let { drafts += it }
            }

            BookingKind.EVENT, BookingKind.RESTAURANT, BookingKind.OTHER -> {
                val placement = place(startEp, BookingRole.SINGLE, tree)
                var end: Long? = null
                val startInstant = placement?.instant
                val endDate = endEp.date
                val endMinute = endEp.minute
                if (startEp.date != null && startEp.minute != null && endDate != null && endMinute != null && startInstant != null) {
                    val zone = endEp.zone ?: placement.zone
                    val endInstant = TripTime.instant(endDate, endMinute, zone)
                    if (endInstant != null) {
                        val s = startInstant.epochSecond
                        val e = endInstant.epochSecond
                        if (e > s && e - s <= EVENT_SPAN_SECONDS) end = e
                    }
                }
                draft(BookingRole.SINGLE, entry.title, startEp, endEp, end = end, cost = true, lines = details, placed = placement)
                    ?.let { drafts += it }
            }
        }
        return drafts
    }

    // Connections

    /**
     * Drops an Arrive draft when another leg of the same import leaves within 24 hours after it from the same airport or
     * station code, or from a resolved place within 1 km. The first leg keeps `none`.
     */
    private fun removingConnections(
        drafts: List<BookingDraft>,
        entries: List<BookingEntry>,
        context: BookingContext,
    ): List<BookingDraft> {
        fun point(
            place: BookingPlace?,
            kind: BookingKind,
        ): TravelPoint? = BookingText.placeQuery(place, kind)?.let { context.resolved[it] }?.let { TravelPoint(it.latitude, it.longitude) }
        return drafts.filter { arrive ->
            val arrivalAt = arrive.start
            if (arrive.role != BookingRole.ARRIVE || arrivalAt == null) return@filter true
            val entry = entries[arrive.entryIndex]
            val arrivalCode = entry.end?.place?.code
            val arrivalPoint = point(entry.end?.place, entry.kind)
            val connects =
                drafts.any { next ->
                    val leaves = next.start
                    if (next.role != BookingRole.DEPART || next.entryIndex == arrive.entryIndex || leaves == null) return@any false
                    if (leaves - arrivalAt !in 0..CONNECTION_WINDOW) return@any false
                    val nextEntry = entries[next.entryIndex]
                    val b = nextEntry.start?.place?.code
                    if (arrivalCode != null && b != null && arrivalCode == b) return@any true
                    val nextPoint = point(nextEntry.start?.place, nextEntry.kind)
                    if (arrivalPoint != null && nextPoint != null) meters(arrivalPoint, nextPoint) <= CONNECTION_METERS else false
                }
            !connects
        }
    }

    // Proposals (§1.10)

    private fun proposeTripDates(
        entries: List<BookingEntry>,
        context: BookingContext,
    ): BookingTripDates? {
        val dates = entries.flatMap { listOf(it.start?.date, it.end?.date) }.filterNotNull()
        val first = dates.minOrNull() ?: return null
        val last = dates.maxOrNull() ?: return null
        if (spanDays(first, last) > TripTime.DAY_LIMIT) return null
        val source =
            entries.firstOrNull { it.kind == BookingKind.HOTEL && BookingText.cityQuery(it.start?.place) != null }?.start?.place
                ?: entries.firstOrNull { it.kind.isTransport && BookingText.cityQuery(it.end?.place) != null }?.end?.place
        val query = BookingText.cityQuery(source)
        return BookingTripDates(first, last, query, query?.let { context.resolved[it] }, source?.city)
    }

    private fun proposeStops(
        entries: List<BookingEntry>,
        context: BookingContext,
        tree: Tree,
    ): List<BookingStopProposal> {
        val found = ArrayList<BookingStopProposal>()
        for (entry in entries) {
            if (entry.kind != BookingKind.HOTEL) continue
            val first = entry.start?.date ?: continue
            val last = entry.end?.date ?: continue
            if (last < first || spanDays(first, last) > TripTime.DAY_LIMIT) continue
            val ep = endpoint(entry.start, kind = BookingKind.HOTEL, context = context)
            val placement = place(ep, BookingRole.CHECK_IN, tree)
            if (placement == null || placement.hadCandidate) continue
            val query = BookingText.cityQuery(entry.start.place)
            val city = entry.start.place?.city
            found += BookingStopProposal(city ?: entry.title, query, query?.let { context.resolved[it] }, first, last)
        }
        found.sortWith(compareBy<BookingStopProposal> { it.firstDay }.thenBy { it.lastDay })
        val merged = ArrayList<BookingStopProposal>()
        for (stop in found) {
            val index = merged.indexOfFirst { sameCity(it, stop) && touches(it, stop) }
            if (index >= 0) {
                var m =
                    merged[index].copy(
                        firstDay = minOf(merged[index].firstDay, stop.firstDay),
                        lastDay = maxOf(merged[index].lastDay, stop.lastDay),
                    )
                if (m.place == null && stop.place != null) m = m.copy(place = stop.place, placeQuery = stop.placeQuery)
                merged[index] = m
            } else {
                merged += stop
            }
        }
        return merged.sortedWith(compareBy<BookingStopProposal> { it.firstDay }.thenBy { it.lastDay })
    }

    private fun sameCity(
        a: BookingStopProposal,
        b: BookingStopProposal,
    ): Boolean = SwiftText.lowercased(SwiftText.trimmed(a.name)) == SwiftText.lowercased(SwiftText.trimmed(b.name))

    /** Overlapping or adjacent (the next starts no later than the day after the other's last). */
    private fun touches(
        a: BookingStopProposal,
        b: BookingStopProposal,
    ): Boolean {
        val aNext = TripCalendar.addingDays(1, a.lastDay) ?: a.lastDay
        val bNext = TripCalendar.addingDays(1, b.lastDay) ?: b.lastDay
        return b.firstDay <= aNext && a.firstDay <= bNext
    }

    /** Days from [first] to [last] inclusive; `Int.MAX_VALUE` when either isn't a date. */
    private fun spanDays(
        first: String,
        last: String,
    ): Int {
        val a = TripTime.parseDay(first) ?: return Int.MAX_VALUE
        val b = TripTime.parseDay(last) ?: return Int.MAX_VALUE
        return (b.toEpochDay() - a.toEpochDay()).toInt() + 1
    }

    // Duplicates (§1.10)

    /**
     * A live plan of the trip has the same booking reference (case-insensitive) and start, or, with no reference on one
     * side, the same trimmed, case-insensitive name and start. An untimed draft matches on day and name.
     */
    public fun isDuplicate(
        draft: BookingDraft,
        among: List<BookingExistingPlan>,
    ): Boolean {
        fun fold(s: String): String = SwiftText.lowercased(SwiftText.trimmed(s))
        return among.any { plan ->
            val sameStart = draft.start != null && draft.start == plan.startAt
            val sameUntimed = draft.start == null && plan.startAt == null && draft.dayDate == plan.dayDate
            val sameName = fold(draft.name) == fold(plan.name)
            val a = draft.bookingRef
            val b = plan.bookingRef
            if (a != null && b != null) {
                fold(a) == fold(b) && (sameStart || (sameUntimed && sameName))
            } else {
                sameName && (sameStart || sameUntimed)
            }
        }
    }

    // Re-targeting (the row editor's "Stop" picker)

    /**
     * The draft moved to [target]: its day is recomputed in that stop's zone, and it goes to the stop's Ideas when the day
     * isn't one of the stop's. A booked instant stays; a guessed one is read again in the new zone.
     */
    public fun retarget(
        draft: BookingDraft,
        target: BookingTarget,
        build: BookingBuild,
    ): BookingDraft {
        val choice = build.choices.firstOrNull { it.target == target } ?: return draft
        val zone = TripCalendar.namedZone(choice.zoneId) ?: return draft
        var moved = draft.copy(target = target, zoneId = choice.zoneId)
        var day = draft.date
        val date = draft.date
        val minute = draft.minute
        if (date != null && minute != null && !draft.zoneKnown) {
            val instant = TripTime.instant(date, minute, zone)
            if (instant != null) {
                val shift = draft.start?.let { instant.epochSecond - it }
                moved = moved.copy(start = instant.epochSecond)
                if (shift != null && draft.end != null) moved = moved.copy(end = draft.end + shift)
            }
        }
        moved.start?.let { day = TripTime.localDate(it, zone) }
        val node = BookingNode(id = "choice", name = choice.name, firstDay = choice.firstDay, lastDay = choice.lastDay)
        val tree = Tree(listOf(node), zone)
        val kept = day?.takeIf { tree.contains(it, node) }
        return moved.copy(dayDate = kept)
    }

    // Distance

    /** Great-circle distance in metres on a sphere of radius 6,371,000 m. */
    public fun meters(
        a: TravelPoint,
        b: TravelPoint,
    ): Double {
        val p1 = a.lat * Math.PI / 180
        val p2 = b.lat * Math.PI / 180
        val dp = (b.lat - a.lat) * Math.PI / 180
        val dl = (b.lng - a.lng) * Math.PI / 180
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_METERS * asin(min(1.0, sqrt(h)))
    }

    /** A new trip's name: the trip-dates proposal's city, else "Trip". */
    public fun newTripName(build: BookingBuild): String = build.tripDates?.city ?: "Trip"
}

// The review screen's state

/**
 * What the Review Booking screen shows and edits, as values: the build, the toggles and the per-row edits. Immutable here (a
 * ViewModel keeps it in a `StateFlow`): each change returns the new review. A change to the proposals or the target trip
 * rebuilds, keeping the row edits that still apply.
 */
public class BookingReview private constructor(
    public val entries: List<BookingEntry>,
    public val context: BookingContext,
    private val accept: BookingAccept,
    private val edits: Map<String, Edit>,
    private val base: BookingBuild,
) {
    public data class Edit(
        val included: Boolean? = null,
        val name: String? = null,
        val target: BookingTarget? = null,
    )

    public constructor(entries: List<BookingEntry>, context: BookingContext) :
        this(entries, context, BookingAccept.ALL, emptyMap(), BookingPlans.build(entries, context))

    /** The drafts with the person's edits applied, in sort order. */
    public val drafts: List<BookingDraft>
        get() =
            base.drafts.map { draft ->
                val edit = edits[draft.key] ?: return@map draft
                var result = draft
                val target = edit.target
                if (target != null && base.choices.any { it.target == target }) result = BookingPlans.retarget(result, target, base)
                edit.name?.let {
                    result = result.copy(name = ServerBounds.text(SwiftText.trimmed(it), ServerBounds.NAME_LENGTH))
                }
                edit.included?.let { result = result.copy(included = it) }
                result
            }

    public val tripDates: BookingTripDates? get() = base.tripDates
    public val stops: List<BookingStopProposal> get() = base.stops
    public val acceptsTripDates: Boolean get() = base.tripDates != null && accept.tripDates

    public fun acceptsStop(index: Int): Boolean = accept.accepts(index)

    public val choices: List<BookingChoice> get() = base.choices

    public val includedCount: Int get() = drafts.count { it.included }
    public val proposalCount: Int get() = (if (acceptsTripDates) 1 else 0) + base.stops.indices.count { accept.accepts(it) }
    public val canAdd: Boolean get() = includedCount > 0 || proposalCount > 0
    public val addLabel: String get() = BookingText.addLabel(includedCount, proposalCount)

    private fun edited(
        key: String,
        change: (Edit) -> Edit,
    ): BookingReview = BookingReview(entries, context, accept, edits + (key to change(edits[key] ?: Edit())), base)

    public fun setIncluded(
        key: String,
        included: Boolean,
    ): BookingReview = edited(key) { it.copy(included = included) }

    /** A blank name is ignored: the draft keeps its current one. */
    public fun rename(
        key: String,
        name: String,
    ): BookingReview = if (SwiftText.trimmed(name).isEmpty()) this else edited(key) { it.copy(name = name) }

    public fun retarget(
        key: String,
        target: BookingTarget,
    ): BookingReview = edited(key) { it.copy(target = target) }

    /**
     * F8 §2: the stop a row's hotel is near, when its dates put it elsewhere and the person hasn't moved the row: pointed out
     * on the row, one tap from moving there. Null otherwise.
     */
    public fun nearStop(draft: BookingDraft): BookingChoice? {
        val near = draft.flags.nearStop ?: return null
        if (edits[draft.key]?.target != null || draft.target == near) return null
        return base.choices.firstOrNull { it.target == near }
    }

    /**
     * F8 §2: moves the row's hotel to the stop it is near: its check-in and check-out together (every row of the same booking
     * pointed there), as the person's own edit.
     */
    public fun moveToNearStop(key: String): BookingReview {
        val all = drafts
        val draft = all.firstOrNull { it.key == key } ?: return this
        val near = nearStop(draft)?.target ?: return this
        val moved =
            all
                .filter { it.entryIndex == draft.entryIndex && it.flags.nearStop == near && edits[it.key]?.target == null }
                .associate { it.key to (edits[it.key] ?: Edit()).copy(target = near) }
        return BookingReview(entries, context, accept, edits + moved, base)
    }

    public fun setTripDates(on: Boolean): BookingReview = rebuilt(context, accept.copy(tripDates = on))

    public fun setStop(
        index: Int,
        on: Boolean,
    ): BookingReview {
        val set = (accept.stops ?: base.stops.indices.toSet()).toMutableSet()
        if (on) set.add(index) else set.remove(index)
        return rebuilt(context, accept.copy(stops = set))
    }

    /**
     * Switches to another trip (the "Add to" picker) or the same trip with newly resolved places. The toggles go back to on;
     * row edits are kept where their target still exists.
     */
    public fun setContext(context: BookingContext): BookingReview = rebuilt(context, BookingAccept.ALL)

    private fun rebuilt(
        context: BookingContext,
        accept: BookingAccept,
    ): BookingReview {
        val build = BookingPlans.build(entries, context, accept)
        val targets = build.choices.map { it.target }.toSet()
        val kept = edits.mapValues { (_, edit) -> if (edit.target != null && edit.target !in targets) edit.copy(target = null) else edit }
        return BookingReview(entries, context, accept, kept, build)
    }
}

/**
 * A hotel stay added by hand (F5 §3, docs/plans/designs/F5-trip-setup.md; iOS `TripStay`, UtilitiesBookingImport.swift): the
 * same two plans booking import makes for a hotel, so a stay reads the same however it was added.
 */
public object TripStay {
    /** 15:00 and 11:00: the usual check-in and check-out, shown on the plans and two taps to change. */
    public const val CHECK_IN_MINUTE: Int = 15 * 60
    public const val CHECK_OUT_MINUTE: Int = 11 * 60
    private const val CHECK_IN_PREFIX = StayPlanNames.CHECK_IN
    private const val CHECK_OUT_PREFIX = StayPlanNames.CHECK_OUT

    public fun checkInName(hotel: String): String = CHECK_IN_PREFIX + hotel

    public fun checkOutName(hotel: String): String = CHECK_OUT_PREFIX + hotel

    /**
     * The nights proposed for a new stay in a stop with [stopDays] (sorted): from the latest day a stay checks out there (a
     * plan named "Check out: …"), else the stop's first day, to its last day, as a proposal (one tap on a later day moves the
     * check-out). Null for a stop without days.
     */
    public fun proposal(
        stopDays: List<String>,
        plans: List<Pair<String, String?>>,
    ): DateRangePick? {
        val firstDay = stopDays.firstOrNull() ?: return null
        val lastDay = stopDays.last()
        val checkOuts =
            plans
                .filter { (name, _) -> name.startsWith(CHECK_OUT_PREFIX) }
                .mapNotNull { it.second }
                .filter { it in firstDay..lastDay }
        val first = checkOuts.maxOrNull() ?: firstDay
        return DateRangePick(first, if (lastDay > first) lastDay else null, proposed = true)
    }

    /** Whether the picked days are inside the stop's days: the sheet says so when they aren't. */
    public fun isInside(
        pick: DateRangePick,
        stopDays: List<String>,
    ): Boolean {
        val (first, last) = pick.saved ?: return false
        val firstDay = stopDays.firstOrNull() ?: return false
        return firstDay <= first && last <= stopDays.last()
    }

    /** Whether Add can write the stay: at least one night, inside the stop's days. */
    public fun canAdd(
        pick: DateRangePick,
        stopDays: List<String>,
    ): Boolean {
        val (first, last) = pick.saved ?: return false
        return last > first && isInside(pick, stopDays)
    }

    /**
     * The check-in at 15:00 on [first] and the check-out at 11:00 on [last], in [zone], at [place], for the import's writer.
     * Empty for a blank name.
     */
    public fun drafts(
        name: String,
        place: Place?,
        first: String,
        last: String,
        zone: ZoneId,
        stopId: String,
    ): List<BookingDraft> {
        val hotel = name.trim()
        if (hotel.isEmpty()) return emptyList()

        fun draft(
            role: BookingRole,
            planName: String,
            day: String,
            minute: Int,
        ): BookingDraft? {
            val start = TripTime.instant(day, minute, zone) ?: return null
            return BookingDraft(
                key = "stay-${role.raw}",
                entryIndex = 0,
                kind = BookingKind.HOTEL,
                role = role,
                name = planName,
                start = start.epochSecond,
                end = null,
                dayDate = day,
                date = day,
                minute = minute,
                zoneKnown = true,
                zoneId = zone.id,
                place = place,
                placeLabel = null,
                placeQuery = null,
                bookingRef = null,
                costMinor = null,
                currency = null,
                notes = null,
                travelModeToNext = null,
                target = BookingTarget.Node(stopId),
                included = true,
                flags = BookingFlags(),
            )
        }
        return listOfNotNull(
            draft(BookingRole.CHECK_IN, checkInName(hotel), first, CHECK_IN_MINUTE),
            draft(BookingRole.CHECK_OUT, checkOutName(hotel), last, CHECK_OUT_MINUTE),
        )
    }

    // The leg a stay goes in (F6 §1, docs/plans/designs/F6-stay-finds-its-leg.md)

    /** A hotel this near a leg's place, or nearer, is in that leg: a city and its day trips. */
    public const val NEAR_METERS: Double = 100_000.0

    /** Legs within this of the nearest one's distance count as the same place (a city visited twice). */
    public const val SAME_TOWN_METERS: Double = 5_000.0

    /**
     * A node a stay can go in (no stops of its own, two days or more): its place's point (else its parent's), its days,
     * and its plans' names and days, for its proposal.
     */
    public data class Leg(
        val id: String,
        val name: String,
        val point: TravelPoint?,
        val days: List<String>,
        val plans: List<Pair<String, String?>> = emptyList(),
        /**
         * F8 §1 (docs/plans/designs/F8-suggestions-you-can-trust.md): the hotels the user has put in it. While it has nights
         * left they say where it is too, so a hotel near one is suggested here.
         */
        val stays: List<Stay> = emptyList(),
    )

    /** F8 §1: a hotel of a stay in a leg: its check-in plan's hotel and place. */
    public data class Stay(
        val hotel: String,
        val point: TravelPoint,
    )

    /** F8 §1: how far a hotel is from a leg, and from what: the leg's own place ([stay] null), or a stay's hotel. */
    public data class Near(
        val meters: Double,
        val stay: String?,
    )

    /** F8 §1: the stays among a leg's plans (name and place): each "Check in: …" plan with a place. */
    public fun stays(plans: List<Pair<String, Place?>>): List<Stay> =
        plans.mapNotNull { (name, place) ->
            if (!name.startsWith(CHECK_IN_PREFIX) || place == null) return@mapNotNull null
            val hotel = SwiftText.trimmed(name.substring(CHECK_IN_PREFIX.length))
            if (hotel.isEmpty()) null else Stay(hotel, TravelPoint(place.latitude, place.longitude))
        }

    /** Whether a leg has a night without a stay. */
    public fun hasNightsLeft(leg: Leg): Boolean = proposal(leg.days, leg.plans)?.last != null

    /**
     * F8 §1: the nearest of a leg's places to [point]: its own place, then, while it has nights left, its stays' hotels (a
     * full leg's hotels don't pull: a city visited twice gets its second hotel). Null when it has none.
     */
    public fun near(
        point: TravelPoint,
        leg: Leg,
    ): Near? {
        var best = leg.point?.let { Near(BookingPlans.meters(it, point), null) }
        if (!hasNightsLeft(leg)) return best
        for (stay in leg.stays) {
            val meters = BookingPlans.meters(stay.point, point)
            if (meters < (best?.meters ?: Double.POSITIVE_INFINITY)) best = Near(meters, stay.hotel)
        }
        return best
    }

    /**
     * The leg chosen; whether the hotel chose it (by distance, or a leg without a place by name); and whether the hotel is
     * far from every leg (each has a place, and none is near).
     */
    public data class Match(
        val leg: String,
        val byPlace: Boolean,
        val far: Boolean,
    )

    /**
     * F6 §2: the leg the sheet shows, and the leg the user chose: the one Add Stay was opened on, a suggestion they tapped,
     * or one picked from the Stop menu. The app only suggests. A leg the user hasn't chosen shows greyed, and Add waits for a
     * tap on it (iOS `TripStay.Pick`).
     */
    public data class Pick(
        val leg: String?,
        val chosen: String?,
        /** The leg shown is where the picked hotel is. */
        val byHotel: Boolean = false,
    ) {
        /** A leg is shown that the user hasn't chosen. */
        public val isSuggestion: Boolean get() = leg != null && leg != chosen

        /**
         * A hotel picked: the leg where it is becomes the suggestion. With no match by place (a far hotel, or none), the leg
         * goes back to the user's choice, else stays: an earlier hotel's suggestion doesn't outlive it.
         */
        public fun hotel(match: Match?): Pick =
            if (match == null || !match.byPlace) copy(leg = chosen ?: leg, byHotel = false) else copy(leg = match.leg, byHotel = true)

        /** The suggestion tapped. */
        public fun confirmed(): Pick = copy(chosen = leg)

        /** A leg picked from the Stop menu. */
        public fun choosing(id: String): Pick = Pick(id, id)

        public companion object {
            /**
             * Opening on a node, given its legs (itself when it is one). A node with one leg has chosen it. Otherwise the
             * first leg with nights left is suggested.
             */
            public fun opening(
                node: String,
                legs: List<Leg>,
            ): Pick {
                val only = legs.singleOrNull()
                if (only != null) return Pick(only.id, only.id)
                return Pick(TripStay.leg(null, legs, node)?.leg, null)
            }
        }
    }

    /**
     * The leg a stay at [place] goes in, among [legs] (in the trip's order). [current] is the leg the sheet is on: it stays,
     * unless the hotel is nearer another. Null without legs.
     */
    public fun leg(
        place: Place?,
        legs: List<Leg>,
        current: String?,
    ): Match? {
        val first = legs.firstOrNull() ?: return null

        // Of legs as good as each other: the one the sheet is on, else the first with nights left, else the first.
        fun prefer(tied: List<Leg>): Leg =
            tied.firstOrNull { it.id == current } ?: tied.firstOrNull { hasNightsLeft(it) } ?: tied.firstOrNull() ?: first
        if (place == null) return Match(prefer(legs).id, byPlace = false, far = false)
        val hotel = TravelPoint(place.latitude, place.longitude)
        // F8 §1: a leg's places are its own and, while it has nights left, its stays' hotels.
        val nearby =
            legs
                .mapNotNull { leg -> near(hotel, leg)?.let { leg to it.meters } }
                .filter { it.second <= NEAR_METERS }
        val best = nearby.minOfOrNull { it.second }
        if (best != null) {
            val tied = nearby.filter { it.second <= best + SAME_TOWN_METERS }.map { it.first }
            return Match(prefer(tied).id, byPlace = true, far = false)
        }
        // A leg without a place: its name, as whole words, in the hotel's name or address.
        val text = IdeaSuggestions.fold(listOf(place.name, place.address ?: "").joinToString(", "))
        val named =
            legs.filter { leg ->
                val words = IdeaSuggestions.fold(SwiftText.trimmed(leg.name))
                leg.point == null && words.codePointCount(0, words.length) >= 3 && containsWords(text, words)
            }
        if (named.isNotEmpty()) return Match(prefer(named).id, byPlace = true, far = false)
        // Far: every leg says where it is (its place, or a stay's hotel that counts), and none is near.
        val placed = legs.all { it.point != null || (hasNightsLeft(it) && it.stays.isNotEmpty()) }
        return Match(prefer(legs).id, byPlace = false, far = placed)
    }

    /**
     * F7 §4 (docs/plans/designs/F7-suggest-dont-decide.md): after a stay at [hotel] is added in the leg [leg], checking out
     * on [checkOut], the leg Add Next Stay would suggest: the first, in the trip's order, with nights left, counting the new
     * check-out. Null when every night of the trip has a stay.
     */
    public fun nextLeg(
        hotel: String,
        leg: String,
        checkOut: String,
        legs: List<Leg>,
    ): Leg? =
        legs.firstOrNull { candidate ->
            val plans = if (candidate.id == leg) candidate.plans + (checkOutName(hotel) to checkOut) else candidate.plans
            proposal(candidate.days, plans)?.last != null
        }

    /**
     * F7 §2 (docs/plans/designs/F7-suggest-dont-decide.md): how far the hotel is from a leg's place, said under the
     * suggestion; null for a leg without a place.
     */
    public fun meters(
        place: Place,
        leg: Leg,
    ): Double? = leg.point?.let { BookingPlans.meters(it, TravelPoint(place.latitude, place.longitude)) }

    /** A distance as the footer says it: whole kilometres, or whole miles where roads are signed in miles; never under 1. */
    public fun distanceText(
        meters: Double,
        miles: Boolean,
    ): String {
        val count = maxOf(1, (meters / (if (miles) 1_609.344 else 1_000.0)).roundToInt())
        return "$count ${if (miles) "mi" else "km"}"
    }

    /** Roads are signed in miles in the US, the UK, Liberia and Myanmar. */
    public fun usesMiles(region: String?): Boolean = region?.uppercase() in setOf("US", "GB", "LR", "MM")

    /** Whether [words] is in [text] with neither a letter nor a digit right before or right after it. */
    public fun containsWords(
        text: String,
        words: String,
    ): Boolean {
        val hay = text.codePoints().toArray()
        val needle = words.codePoints().toArray()
        if (needle.isEmpty() || hay.size < needle.size) return false
        for (at in 0..hay.size - needle.size) {
            if (needle.indices.all { hay[at + it] == needle[it] }) {
                val end = at + needle.size
                val before = at == 0 || !IdeaSuggestions.isWordScalar(hay[at - 1])
                val after = end == hay.size || !IdeaSuggestions.isWordScalar(hay[end])
                if (before && after) return true
            }
        }
        return false
    }
}
