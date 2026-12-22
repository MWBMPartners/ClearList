package com.mwbm.clearlist.core.featureslogic

import java.text.Normalizer
import java.time.ZoneId

// Copying a finished trip (V2 brief §2.8): from the trip's facts and a new first day, what a copy would contain and what
// it leaves out, and why. iOS UtilitiesTripCopy.swift, with the same answers on ios/ClearlistTests/TripCopyVectors.json.
// Pure: nothing is written here, and ids come from the caller. Dates move by whole days; a time stays at the same clock
// time in its stop's zone. A draft has no field for anything that belongs to the old trip's bookings, money or people.

public data class TripCopyPlace(
    val name: String,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val zone: String? = null,
    /** The map provider's id: never copied. */
    val providerID: String? = null,
)

public data class TripCopyItem(
    val id: String,
    val name: String,
    val emoji: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val category: String? = null,
    val notes: String? = null,
    val link: String? = null,
    val day: String? = null,
    /** Seconds since 1970, as [end] and [due]. */
    val start: Long? = null,
    val end: Long? = null,
    val durationMinutes: Int? = null,
    val travelModeToNext: String? = null,
    val place: TripCopyPlace? = null,
    val sortOrder: Int? = null,
    /** When to be reminded. */
    val due: Long? = null,
    // Read only to say what is left out.
    val bookingRef: String? = null,
    val costMinor: Long? = null,
    val attachments: Int = 0,
    val assigned: Boolean = false,
    val ticked: Boolean = false,
    val crossedOut: Boolean = false,
    val votes: Int = 0,
)

public data class TripCopyList(
    val id: String,
    val name: String,
    val parentID: String? = null,
    val emoji: String? = null,
    /** The list's type. */
    val type: String? = null,
    /** Its layout is the itinerary one. */
    val itinerary: Boolean = false,
    val order: Int? = null,
    val place: TripCopyPlace? = null,
    val firstDay: String? = null,
    val lastDay: String? = null,
    val budgetMinor: Long? = null,
    val currency: String? = null,
    val items: List<TripCopyItem> = emptyList(),
)

public data class TripCopyInput(
    val rootID: String,
    val newStartDay: String,
    val deviceZone: String,
    val now: Long,
    /** plans, places (ideas), lists (packing and to-do), notes (on plans), budget. */
    val parts: List<String>,
    /** The trip's tree, in any order. */
    val lists: List<TripCopyList>,
    val members: Int = 0,
    val bills: Int = 0,
)

public data class TripCopyItemDraft(
    val id: String,
    val sourceID: String,
    /** plan, place or listItem. */
    val kind: String,
    val name: String,
    val emoji: String?,
    val quantity: Double?,
    val unit: String?,
    val category: String?,
    val notes: String?,
    val link: String?,
    val day: String?,
    val start: Long?,
    val end: Long?,
    val durationMinutes: Int?,
    val travelModeToNext: String?,
    val place: TripCopyPlace?,
    val sortOrder: Int?,
    val due: Long?,
)

public data class TripCopyListDraft(
    val id: String,
    val sourceID: String,
    val parentID: String?,
    val name: String,
    val emoji: String?,
    val type: String?,
    val itinerary: Boolean,
    val order: Int?,
    val place: TripCopyPlace?,
    val firstDay: String?,
    val lastDay: String?,
    val budgetMinor: Long?,
    val currency: String?,
    val items: List<TripCopyItemDraft>,
)

public data class TripCopyCounts(
    val lists: Int = 0,
    val plans: Int = 0,
    val places: Int = 0,
    val listItems: Int = 0,
    val notes: Int = 0,
    val budgets: Int = 0,
    val reminders: Int = 0,
)

public data class TripCopyLeftOut(
    val what: String,
    /** oldBooking, oldTrip, people, private, done, past, cancelled, notChosen, tooDeep or tooMany. */
    val why: String,
    val count: Int,
)

public data class TripCopyResult(
    /** ok or refused. */
    val status: String,
    /** tripNotFound or badStartDay. */
    val refusal: String? = null,
    val dayShift: Int? = null,
    val firstDay: String? = null,
    val lastDay: String? = null,
    /** The new root first, parents before children. */
    val lists: List<TripCopyListDraft> = emptyList(),
    val counts: TripCopyCounts = TripCopyCounts(),
    val leftOut: List<TripCopyLeftOut> = emptyList(),
)

/** A copied name that still holds a booking reference: the rules leave a field out, but can't take part of a name away. */
public data class TripCopyName(
    /** The draft's id, a list's or an item's. */
    val id: String,
    val sourceID: String,
    val name: String,
)

public object TripCopy {
    /** [TripTree]'s limits. */
    public const val MAX_DEPTH: Int = 3
    public const val MAX_LISTS: Int = 50
    private val CHECKLIST_TYPES = setOf("packing", "todo", "grocery", "gift")

    /**
     * A list nested in a trip is a checklist rather than a stop when it isn't an itinerary, or is of another checklist kind
     * than the trip (a packing list moved into it).
     */
    public fun isChecklist(
        type: String?,
        itinerary: Boolean,
        tripType: String?,
    ): Boolean = !itinerary || (type != tripType && type in CHECKLIST_TYPES)

    public fun plan(
        input: TripCopyInput,
        newID: () -> String,
    ): TripCopyResult {
        val byID = linkedMapOf<String, TripCopyList>()
        input.lists.forEach { byID.putIfAbsent(it.id, it) }
        val root = byID[input.rootID] ?: return TripCopyResult("refused", "tripNotFound")
        val newStart = dayIndex(input.newStartDay) ?: return TripCopyResult("refused", "badStartDay")
        return Copy(input, root, byID.values, newStart, newID).result()
    }

    /** The lists' and items' names in [result] that hold one of the trip's booking references, for the preview to point out. */
    public fun namesWithReferences(
        input: TripCopyInput,
        result: TripCopyResult,
    ): List<TripCopyName> {
        val references = references(input.lists)
        return result.lists
            .flatMap { list ->
                listOf(TripCopyName(list.id, list.sourceID, list.name)) + list.items.map { TripCopyName(it.id, it.sourceID, it.name) }
            }.filter { quotes(references, it.name) }
    }

    /** Short ones are left out: "12" is in too many names. */
    private fun references(lists: List<TripCopyList>): List<String> =
        lists.flatMap { it.items }.map { squashed(it.bookingRef) }.filter { it.codePointCount(0, it.length) >= 5 }

    private fun quotes(
        references: List<String>,
        text: String,
    ): Boolean = squashed(text).let { squashed -> references.any { it in squashed } }

    private fun dayIndex(day: String?): Long? = day?.let(TripTime::parseDay)?.toEpochDay()

    /** Seconds either side of 1970; a time beyond it is damaged and is left behind. */
    private const val MAX_TIME = 100_000_000_000L

    /** Letters and digits, upper case with no accents, to find a reference however it was typed. */
    private fun squashed(text: String?): String =
        Normalizer
            .normalize(text.orEmpty().uppercase(), Normalizer.Form.NFD)
            .replace(NOT_LETTERS_OR_NUMBERS, "")

    private val NOT_LETTERS_OR_NUMBERS = Regex("[^\\p{L}\\p{N}]+")

    /** Named zones only, the ones both platforms read alike ("EST" and "+05:00" don't). */
    private fun zone(id: String?): ZoneId? = id?.let(BookingShape::zone)

    private data class Node(
        val list: TripCopyList,
        val depth: Int,
        val zone: ZoneId,
        val excluded: String?,
    )

    /** One run of [plan]: what it has left out so far and how much it has copied. */
    private class Copy(
        private val input: TripCopyInput,
        private val root: TripCopyList,
        lists: Collection<TripCopyList>,
        newStart: Long,
        private val newID: () -> String,
    ) {
        private val left = mutableMapOf<Pair<String, String>, Int>()
        private val parts = input.parts.toSet()
        private val nodes = walk(lists)
        private val shift: Long?
        private val references: List<String>
        private var counts = TripCopyCounts()

        init {
            val oldDays =
                nodes
                    .map { it.list }
                    .filter { !isChecklist(it) }
                    .flatMap { list -> listOf(list.firstDay, list.lastDay) + list.items.map { it.day } }
                    .mapNotNull(::dayIndex)
            shift = oldDays.minOrNull()?.let { newStart - it }
            references = references(nodes.map { it.list })
        }

        private fun isChecklist(list: TripCopyList) = list.id != root.id && isChecklist(list.type, list.itinerary, root.type)

        private fun leave(
            what: String,
            why: String,
            count: Int = 1,
        ) {
            if (count > 0) left.merge(what to why, count, Int::plus)
        }

        /** Breadth first from the root: each list once, whatever cycles the data holds. */
        private fun walk(lists: Collection<TripCopyList>): List<Node> {
            val children =
                lists
                    .filter { it.id != root.id && it.parentID != null }
                    .sortedWith(compareBy<TripCopyList>({ it.order ?: 0 }, { it.firstDay ?: "9999" }).thenBy(codePointOrder) { it.id })
                    .groupBy { it.parentID }
            val device = zone(input.deviceZone) ?: ZoneId.of("UTC")
            val queue = mutableListOf(Node(root, 1, zone(root.place?.zone) ?: device, null))
            val seen = mutableSetOf(root.id)
            var index = 0
            var kept = 0
            while (index < queue.size) {
                var node = queue[index]
                if (node.excluded == null) {
                    val why =
                        when {
                            node.depth > MAX_DEPTH -> "tooDeep"
                            isChecklist(node.list) && "lists" !in parts -> "notChosen"
                            kept >= MAX_LISTS -> "tooMany"
                            else -> null
                        }
                    if (why == null) kept += 1
                    node = node.copy(excluded = why)
                    queue[index] = node
                }
                for (child in children[node.list.id].orEmpty()) {
                    if (seen.add(child.id)) {
                        queue += Node(child, node.depth + 1, zone(child.place?.zone) ?: node.zone, node.excluded)
                    }
                }
                index += 1
            }
            return queue
        }

        fun result(): TripCopyResult {
            val newIDs = mutableMapOf<String, String>()
            val drafts = mutableListOf<TripCopyListDraft>()
            for (node in nodes) {
                val why = node.excluded
                if (why != null) {
                    leave("lists", why)
                    leave("listItems", why, node.list.items.size)
                    continue
                }
                val id = newID()
                newIDs[node.list.id] = id
                drafts +=
                    draft(
                        node,
                        id,
                        node.list.parentID
                            .takeIf { node.list.id != root.id }
                            ?.let(newIDs::get),
                    )
            }
            counts = counts.copy(lists = drafts.size)
            leave("members", "people", input.members)
            leave("bills", "private", input.bills)
            val days = drafts.flatMap { d -> listOf(d.firstDay, d.lastDay) + d.items.map { it.day } }.filterNotNull().sorted()
            return TripCopyResult(
                status = "ok",
                dayShift = shift?.toInt(),
                firstDay = days.firstOrNull(),
                lastDay = days.lastOrNull(),
                lists = drafts,
                counts = counts,
                leftOut =
                    left
                        .map { (key, count) -> TripCopyLeftOut(key.first, key.second, count) }
                        .sortedWith(compareBy({ it.what }, { it.why })),
            )
        }

        private fun draft(
            node: Node,
            id: String,
            parentID: String?,
        ): TripCopyListDraft {
            val list = node.list
            val checklist = isChecklist(list)
            val place = place(list.place)
            val budget = list.budgetMinor?.takeIf { "budget" in parts }
            if (list.budgetMinor != null) {
                if (budget != null) counts = counts.copy(budgets = counts.budgets + 1) else leave("budgets", "notChosen")
            }
            val items =
                list.items
                    .sortedWith(compareBy<TripCopyItem>({ it.day ?: "9999" }, { it.sortOrder ?: 0 }).thenBy(codePointOrder) { it.id })
                    .mapNotNull { item(it, checklist, node.zone) }
            return TripCopyListDraft(
                id = id,
                sourceID = list.id,
                parentID = parentID,
                name = list.name,
                emoji = list.emoji,
                type = list.type,
                itinerary = list.itinerary,
                order = list.order,
                place = place,
                firstDay = if (checklist) null else moved(list.firstDay),
                lastDay = if (checklist) null else moved(list.lastDay),
                budgetMinor = budget,
                currency = list.currency.takeIf { budget != null },
                items = items,
            )
        }

        private fun item(
            item: TripCopyItem,
            checklist: Boolean,
            zone: ZoneId,
        ): TripCopyItemDraft? {
            val kind =
                when {
                    checklist -> "listItem"
                    item.day == null -> "place"
                    else -> "plan"
                }
            val what = kind + "s"
            if (!checklist) {
                if (item.crossedOut) {
                    leave(what, "cancelled")
                    return null
                }
                if (what !in parts) {
                    leave(what, "notChosen")
                    return null
                }
            }
            val booked = !item.bookingRef.isNullOrEmpty()
            if (booked) leave("bookingReferences", "oldBooking")
            if (item.costMinor != null) leave("prices", "oldBooking")
            leave("attachments", "oldBooking", item.attachments)
            leave("votes", "people", item.votes)
            if (item.assigned) leave("assignments", "people")
            if (item.ticked) leave("ticks", "done")

            val place = place(item.place)
            var notes: String? = null
            if (item.notes != null) {
                when {
                    booked || quotesAReference(item.notes) -> leave("notes", "oldBooking")
                    !checklist && "notes" !in parts -> leave("notes", "notChosen")
                    else -> {
                        notes = item.notes
                        if (!checklist) counts = counts.copy(notes = counts.notes + 1)
                    }
                }
            }
            var link: String? = null
            if (item.link != null) {
                if (booked || quotesAReference(item.link)) leave("links", "oldBooking") else link = item.link
            }
            val plan = kind == "plan"
            val start = if (plan) moved(item.start, zone) else null
            var end: Long? = null
            if (start != null && item.start != null && item.end != null && item.end in -MAX_TIME..MAX_TIME) {
                val next = moved(item.end, zone) ?: start
                // A clock change can turn a short plan inside out: then it keeps its length.
                end = if (next >= start) next else start + (item.end - item.start)
            }
            var due: Long? = null
            if (item.due != null) {
                val next = moved(item.due, zone)
                if (next != null && next > input.now) {
                    due = next
                    counts = counts.copy(reminders = counts.reminders + 1)
                } else {
                    leave("reminders", "past")
                }
            }
            counts =
                when (kind) {
                    "plan" -> counts.copy(plans = counts.plans + 1)
                    "place" -> counts.copy(places = counts.places + 1)
                    else -> counts.copy(listItems = counts.listItems + 1)
                }
            return TripCopyItemDraft(
                id = newID(),
                sourceID = item.id,
                kind = kind,
                name = item.name,
                emoji = item.emoji,
                quantity = item.quantity,
                unit = item.unit,
                category = item.category,
                notes = notes,
                link = link,
                day = if (plan) moved(item.day) else null,
                start = start,
                end = end,
                durationMinutes = item.durationMinutes.takeIf { plan },
                travelModeToNext = item.travelModeToNext,
                place = place,
                sortOrder = item.sortOrder,
                due = due,
            )
        }

        private fun place(place: TripCopyPlace?): TripCopyPlace? {
            if (place?.providerID != null) leave("providerIDs", "oldTrip")
            return place?.copy(providerID = null)
        }

        private fun quotesAReference(text: String): Boolean = quotes(references, text)

        private fun moved(day: String?): String? {
            val days = shift ?: return null
            // Null past year 9999 or before 0: the platforms write those differently.
            return day
                ?.let(TripTime::parseDay)
                ?.plusDays(days)
                ?.takeIf { it.year in 0..9999 }
                ?.toString()
        }

        /** The same clock time in the zone, [shift] days on. */
        private fun moved(
            instant: Long?,
            zone: ZoneId,
        ): Long? {
            if (instant == null || instant < -MAX_TIME || instant > MAX_TIME) return null
            val day = moved(TripTime.localDate(instant, zone)) ?: return null
            return TripTime.instant(day, TripTime.minuteOfDay(instant, zone), zone)?.epochSecond
        }
    }
}
