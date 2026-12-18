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
 * The Event sheet's form (iOS `ListEventSheet`'s `hasDate`, `date`, `place`, `hasEnd`, `endDate` and `pickedPlace`,
 * ViewsListEventSheet.swift:259-336): whether the list has a date, the date the "Starts" picker shows (kept while the
 * switch is off, as iOS keeps its `date`), the place as typed, whether it has an end ("End Date"), the "Ends" date and
 * the place picked on the map ([picked]; the text is for a place typed by hand).
 */
public data class EventForm(
    val hasDate: Boolean,
    val date: Instant,
    val place: String,
    val hasEnd: Boolean = false,
    val end: Instant = date,
    val picked: Place? = null,
) {
    /**
     * What "Open in Maps" looks up for a place typed by hand: the text, once it has more than spaces and tabs (iOS
     * `EventPlaceLink.url(forText:)` trims `.whitespaces`, not `.whitespacesAndNewlines`); null hides the button.
     */
    val mapsQuery: String? get() = place.takeIf { SwiftText.trimmedOfSpaces(it).isNotEmpty() }

    /** The "Starts" date picked: that day, at the time already chosen. The end stays inside its range (iOS `.onChange(of: date)`). */
    public fun on(
        day: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(date = ItemDetail.dueOn(date, day, zone)).clampingEnd()

    /** The "Starts" time picked: that hour and minute on the day already chosen, on the minute. */
    public fun at(
        hour: Int,
        minute: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(date = ItemDetail.dueAt(date, hour, minute, zone)).clampingEnd()

    /** The "Ends" day picked: that day at the end's time, kept inside [EventRangeInput.endRange]. */
    public fun endOn(
        day: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(end = ItemDetail.dueOn(end, day, zone)).clampingEnd()

    /** The "Ends" time picked, on the end's day, kept inside the range. */
    public fun endAt(
        hour: Int,
        minute: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(end = ItemDetail.dueAt(end, hour, minute, zone)).clampingEnd()

    /** "End Date" switched: turned on with an end before the start, it takes the default (iOS `.onChange(of: hasEnd)`). */
    public fun withEnd(
        on: Boolean,
        tripLike: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EventForm = copy(hasEnd = on, end = if (on && end <= date) EventRange.defaultEnd(date, tripLike, zone) else end)

    private fun clampingEnd(): EventForm = copy(end = EventRangeInput.clampedEnd(end, date))

    /** A place picked on the map: the structured place, its name the text (iOS `pickedPlace = picked; place = picked.name`). */
    public fun picking(place: Place): EventForm = copy(picked = place, place = place.name)

    /** "Remove Place": the structured place and the text both go. */
    public fun withoutPlace(): EventForm = copy(picked = null, place = "")

    /**
     * What Done saves (iOS `save()`, ViewsListEventSheet.swift:469-483): the date only while the switch is on; the end
     * only with a date and End Date on, never before the start; the picked place within the server's bounds, its name the
     * text, else the typed text trimmed of spaces and line breaks and cut to the server's 200 (none when blank). Null
     * when that's what [list] has already, so nothing is written.
     */
    public fun changes(list: ClearList): EventDetails? {
        val trimmed = SwiftText.trimmed(place)
        val newDate = date.takeIf { hasDate }
        val newEnd = newDate?.let { start -> if (hasEnd) maxOf(end, start) else null }
        val newPlace = ServerBounds.place(picked)
        val newText =
            newPlace?.name ?: trimmed.takeIf { it.isNotEmpty() }?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) }
        val details = EventDetails(date = newDate, place = newText, end = newEnd, structured = newPlace)
        val unchanged =
            details.date == list.eventDate &&
                details.end == list.eventEndDate &&
                details.place == list.eventPlace &&
                details.structured == list.place
        return details.takeUnless { unchanged }
    }

    /** "Remove Event Details": no date, end or place. */
    public fun removed(): EventForm = copy(hasDate = false, hasEnd = false, picked = null, place = "")

    public companion object {
        /**
         * The sheet as it opens on [list] (iOS `onAppear`, :357-368): its date, or 7 pm today or tomorrow for a new one,
         * its end (or the default one, a week for a trip, three hours otherwise), its place text and its structured place.
         */
        public fun of(
            list: ClearList,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): EventForm {
            val start = list.eventDate ?: EventText.defaultStart(now, zone)
            val end = EventRange.effectiveEnd(list)
            return EventForm(
                hasDate = list.eventDate != null,
                date = start,
                place = list.eventPlace.orEmpty(),
                hasEnd = end != null,
                end = end ?: EventRange.defaultEnd(start, EventRange.isTripLike(list), zone),
                picked = EventPlace.effective(list),
            )
        }

        /** "Remove Event Details" shows on an editable list that has a date, a place's text or a place (an empty text counts, as on iOS). */
        public fun offersRemove(list: ClearList): Boolean =
            !list.isSharedViewer && (list.eventDate != null || list.eventPlace != null || list.place != null)
    }
}

/** A list's event as the Event sheet saves it: [date], [end], the place's [place] text and its [structured] place, each null when there's none. */
public data class EventDetails(
    val date: Instant?,
    val place: String?,
    val end: Instant? = null,
    val structured: Place? = null,
)

/** The end picker's bounds and the Open in Maps link (iOS `EventRangeInput` and `EventPlaceLink`, ViewsListEventSheet.swift:95-128). */
public object EventRangeInput {
    /** The end can't be before the start or more than 366 days after it (`ServerBounds.MAX_EVENT_SPAN_SECONDS`). */
    public fun endRange(start: Instant): ClosedRange<Instant> = start..start.plusSeconds(ServerBounds.MAX_EVENT_SPAN_SECONDS)

    /** [end] kept inside [endRange]. */
    public fun clampedEnd(
        end: Instant,
        start: Instant,
    ): Instant {
        val range = endRange(start)
        return minOf(maxOf(end, range.start), range.endInclusive)
    }
}

/**
 * Open in Maps for a place. iOS opens Apple Maps (`https://maps.apple.com/?ll=<lat>,<lng>&q=<name>`, or `?q=<text>`);
 * Android asks for a `geo:` URI, which the maps app answers (the same coordinate and name, or the text as a search).
 */
public object EventPlaceLink {
    /** `geo:<lat>,<lng>?q=<lat>,<lng>(<name>)`: the pin at the coordinate, labelled with the name (percent-encoded). */
    public fun geoUri(place: Place): String =
        "geo:${place.latitude},${place.longitude}?q=${place.latitude},${place.longitude}(${encode(place.name)})"

    /** `geo:0,0?q=<text>`: a search for text typed by hand; null when it is blank (spaces and tabs only). */
    public fun geoUri(text: String): String? = text.takeIf { SwiftText.trimmedOfSpaces(it).isNotEmpty() }?.let { "geo:0,0?q=${encode(it)}" }

    /** Google Maps' search for text, the fallback when no app answers `geo:`. */
    public fun webUri(text: String): String = "https://www.google.com/maps/search/?api=1&query=${encode(text)}"

    /** Google Maps at a coordinate, the fallback for a picked place. */
    public fun webUri(place: Place): String = "https://www.google.com/maps/search/?api=1&query=${place.latitude},${place.longitude}"

    /** UTF-8 percent-encoding of everything but the unreserved characters (so `& + = # ? ( )` never split the query). */
    internal fun encode(text: String): String =
        buildString {
            for (byte in text.toByteArray(Charsets.UTF_8)) {
                val c = byte.toInt() and 0xFF
                if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "-._~")) {
                    append(c.toChar())
                } else {
                    append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
                }
            }
        }
}

/**
 * The structured place a list's event uses (iOS `ClearList.effectivePlace`, ModelsPlace.swift:106-115): the stored place,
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
 * ModelsPlace.swift:123-185).
 */
public object EventRange {
    /** The trip kinds besides packing lists (ViewsComponentsListKinds.swift:68-75; M5 adds trips). */
    private val TRIP_KINDS = setOf("holiday", "travel", "camping")

    /** The event's end when it counts: not before the start, nor more than 366 days after it (iOS `effectiveEventEnd`). */
    public fun effectiveEnd(list: ClearList): Instant? = ServerBounds.eventEnd(list.eventEndDate, list.eventDate)

    /** Packing lists and the Holiday, Travel and Camping kinds (iOS `isTripLike`, ModelsPlace.swift:125-128). */
    public fun isTripLike(list: ClearList): Boolean = list.listType == ListType.PACKING || ListKind.matching(list.emoji)?.id in TRIP_KINDS

    /**
     * A trip's end defaults to 7 days after its start (the same time of day in [zone], across a clock change), anything
     * else to 3 hours (iOS `defaultEnd`, ModelsPlace.swift:130-134).
     */
    public fun defaultEnd(
        start: Instant,
        tripLike: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant = if (tripLike) start.atZone(zone).plusDays(7).toInstant() else start.plusSeconds(3 * 3600)

    /**
     * Local dates "yyyy-MM-dd" from [start] to [end] (inclusive) in [zone], at most [limit]. Without an end, or with one
     * before the start, it's the start's day alone (iOS `days`, ModelsPlace.swift:136-143).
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

    /** [instant]'s local day in [zone], "yyyy-MM-dd" (iOS `localDate`, ModelsPlace.swift:145-148). */
    public fun localDate(
        instant: Instant,
        zone: ZoneId,
    ): String = LocalDay.format(instant.atZone(zone).toLocalDate())

    /** The calendar days from [first] through [last], at most [limit] (iOS `localDays`, ModelsPlace.swift:150-164). */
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
    /** The user's own reply ("Your Reply"), or null before they've replied (or signed out, with no account to reply as). */
    public fun mine(
        people: List<AssignablePerson>,
        replies: Map<String, String>,
    ): RsvpStatus? =
        people
            .firstOrNull { it.isMe }
            ?.userId
            ?.let { replies[it] }
            ?.let(RsvpStatus::fromRaw)

    /** Each person with an account, in [people]'s order (the user first), with their reply or null ("No Reply"). */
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
