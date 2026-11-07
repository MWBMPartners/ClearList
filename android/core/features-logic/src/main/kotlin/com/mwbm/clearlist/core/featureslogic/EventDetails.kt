package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.common.LocalDay
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.RsvpStatus
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The Event sheet's form (iOS `ListEventSheet`'s `hasDate`, `date` and `place`, ViewsListEventSheet.swift:171-336):
 * whether the list has a date, the date the "Starts" picker shows (kept while the switch is off, as iOS keeps its
 * `date`), and the place as typed.
 */
public data class EventForm(
    val hasDate: Boolean,
    val date: Instant,
    val place: String,
) {
    /**
     * What "Open in Maps" looks up: the place as typed, once it has more than spaces and tabs (iOS trims
     * `.whitespaces` here, not `.whitespacesAndNewlines`); null hides the button.
     */
    val mapsQuery: String? get() = place.takeIf { SwiftText.trimmedOfSpaces(it).isNotEmpty() }

    /** The "Starts" date picked: that day, at the time already chosen. */
    public fun on(
        day: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(date = ItemDetail.dueOn(date, day, zone))

    /** The "Starts" time picked: that hour and minute on the day already chosen, on the minute. */
    public fun at(
        hour: Int,
        minute: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(date = ItemDetail.dueAt(date, hour, minute, zone))

    /**
     * What Done saves (iOS `save()`): the date only while the switch is on, the place trimmed of spaces and line breaks
     * and cut to the server's 200 (none when blank). Null when that's what [list] has already, so nothing is written.
     */
    public fun changes(list: ClearList): EventDetails? {
        val trimmed = SwiftText.trimmed(place)
        val details =
            EventDetails(
                date = date.takeIf { hasDate },
                place = trimmed.takeIf { it.isNotEmpty() }?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
            )
        return details.takeIf { it.date != list.eventDate || it.place != list.eventPlace }
    }

    /** "Remove Event Details": no date and no place. */
    public fun removed(): EventForm = copy(hasDate = false, place = "")

    public companion object {
        /** The sheet as it opens on [list] (iOS `onAppear`): its date, or 7 pm today or tomorrow for a new one, and its place. */
        public fun of(
            list: ClearList,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): EventForm = EventForm(list.eventDate != null, list.eventDate ?: EventText.defaultStart(now, zone), list.eventPlace.orEmpty())

        /** "Remove Event Details" shows on an editable list that has a date or a place (an empty one counts, as on iOS). */
        public fun offersRemove(list: ClearList): Boolean = !list.isSharedViewer && (list.eventDate != null || list.eventPlace != null)
    }
}

/** A list's event as the Event sheet saves it: [date] and [place], each null when there's none. */
public data class EventDetails(
    val date: Instant?,
    val place: String?,
)

/**
 * The structured place a list's event uses (iOS `ClearList.effectivePlace`, ModelsPlace.swift:86-95): the stored place,
 * bounded, and only while `eventPlace` still names it. An older app that edited or cleared the text leaves stale place
 * fields behind, which never count (the server's `grocery_lists_event_consistency` drops them too). The comparison is
 * Kotlin's `==` on UTF-16 units, which is iOS's scalar-by-scalar `sameText` (no trimming, case folding or normalising).
 */
public object EventPlace {
    public fun effective(list: ClearList): Place? = ServerBounds.place(list.place)?.takeIf { list.eventPlace == it.name }

    /** The zone to read [place]'s local dates in: its own, when this device knows it, else the device's (iOS `Place.timeZone`). */
    public fun zone(
        place: Place,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ZoneId = zone(place.timeZoneId, fallback)

    /** [id] as a zone this device knows, else [fallback]. */
    public fun zone(
        id: String?,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ZoneId =
        id?.let {
            try {
                ZoneId.of(it)
            } catch (_: DateTimeException) {
                null
            }
        } ?: fallback
}

/**
 * A list event's date range: which lists are trips, the end's default and the local days it covers (iOS `EventRange`,
 * ModelsPlace.swift:103-165).
 */
public object EventRange {
    /** The trip kinds besides packing lists (ViewsComponentsListKinds.swift:64-71; M5 adds trips). */
    private val TRIP_KINDS = setOf("holiday", "travel", "camping")

    /** The event's end when it counts: not before the start, nor more than 366 days after it (iOS `effectiveEventEnd`). */
    public fun effectiveEnd(list: ClearList): Instant? = ServerBounds.eventEnd(list.eventEndDate, list.eventDate)

    /** Packing lists and the Holiday, Travel and Camping kinds (iOS `isTripLike`, ModelsPlace.swift:105-108). */
    public fun isTripLike(list: ClearList): Boolean = list.listType == ListType.PACKING || ListKind.matching(list.emoji)?.id in TRIP_KINDS

    /**
     * A trip's end defaults to 7 days after its start (the same time of day in [zone], across a clock change), anything
     * else to 3 hours (iOS `defaultEnd`, ModelsPlace.swift:110-114).
     */
    public fun defaultEnd(
        start: Instant,
        tripLike: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant = if (tripLike) start.atZone(zone).plusDays(7).toInstant() else start.plusSeconds(3 * 3600)

    /**
     * Local dates "yyyy-MM-dd" from [start] to [end] (inclusive) in [zone], at most [limit]. Without an end, or with one
     * before the start, it's the start's day alone (iOS `days`, ModelsPlace.swift:116-123).
     */
    public fun days(
        start: Instant,
        end: Instant?,
        zone: ZoneId,
        limit: Int = 31,
    ): List<String> {
        val last = maxOf(end ?: start, start)
        return localDays(start.atZone(zone).toLocalDate(), last.atZone(zone).toLocalDate(), limit)
    }

    /** [instant]'s local day in [zone], "yyyy-MM-dd" (iOS `localDate`, ModelsPlace.swift:125-128). */
    public fun localDate(
        instant: Instant,
        zone: ZoneId,
    ): String = LocalDay.format(instant.atZone(zone).toLocalDate())

    /** The calendar days from [first] through [last], at most [limit] (iOS `localDays`, ModelsPlace.swift:130-144). */
    public fun localDays(
        first: LocalDate,
        last: LocalDate,
        limit: Int,
    ): List<String> =
        buildList {
            var day = first
            while (size < limit && !day.isAfter(last)) {
                add(LocalDay.format(day))
                day = day.plusDays(1)
            }
        }
}

/** Who's coming to a shared list's event (iOS `ListEventSheet.whosComing` and `myReply`). */
public object EventReplies {
    /** The user's own reply ("Your reply"), or null before they've replied (or signed out, with no account to reply as). */
    public fun mine(
        people: List<AssignablePerson>,
        replies: Map<String, String>,
    ): RsvpStatus? =
        people
            .firstOrNull { it.isMe }
            ?.userId
            ?.let { replies[it] }
            ?.let(RsvpStatus::fromRaw)

    /** Each person with an account, in [people]'s order (the user first), with their reply or null ("No reply"). */
    public fun rows(
        people: List<AssignablePerson>,
        replies: Map<String, String>,
    ): List<Pair<AssignablePerson, RsvpStatus?>> =
        people.mapNotNull { person -> person.userId?.let { person to RsvpStatus.fromRaw(replies[it]) } }

    /**
     * [replies] with the user's reply set to [status] (taken back with null), as iOS shows it at once before the
     * server has it; null when the user has no account on the list to reply as.
     */
    public fun replying(
        people: List<AssignablePerson>,
        replies: Map<String, String>,
        status: RsvpStatus?,
    ): Map<String, String>? {
        val me = people.firstOrNull { it.isMe }?.userId ?: return null
        return if (status == null) replies - me else replies + (me to status.raw)
    }
}
