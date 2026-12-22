package com.mwbm.clearlist.core.featureslogic

import java.text.Normalizer
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.zone.ZoneRulesException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// What kind of thing a captured booking is (V2 brief §2.8): iOS UtilitiesBookingShape.swift and the server's
// _shared/inbox/shape.ts, with the same answers on ios/ClearlistTests/BookingShapeVectors.json. Every answer is a
// suggestion; nothing is filed here. Pure: no storage, no network, no clock.

/** A calendar date as the number of days since 1970-01-01. */
public object CivilDate {
    /** "YYYY-MM-DD", a real date in 1900..2100; else null. */
    public fun day(text: String): Int? {
        val (year, month, date) =
            DATE.matchEntire(text)?.destructured?.let { (y, m, d) -> Triple(y.toInt(), m.toInt(), d.toInt()) }
                ?: return null
        return if (year in 1900..2100) day(year, month, date) else null
    }

    /** A real date in the years 1 to 9999; else null. */
    public fun day(
        year: Int,
        month: Int,
        date: Int,
    ): Int? {
        if (year !in 1..9999) return null
        return try {
            LocalDate.of(year, month, date).toEpochDay().toInt()
        } catch (_: DateTimeException) {
            null
        }
    }

    internal fun length(
        month: Int,
        year: Int,
    ): Int = YearMonth.of(year, month).lengthOfMonth()

    /** "HH:MM" from 00:00 to 23:59, as minutes after midnight; else null. */
    public fun minutes(text: String): Int? =
        TIME.matchEntire(text)?.destructured?.let { (hour, minute) -> hour.toInt() * 60 + minute.toInt() }

    public fun text(day: Int): String = LocalDate.ofEpochDay(day.toLong()).toString()

    private val DATE = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")
    private val TIME = Regex("([01][0-9]|2[0-3]):([0-5][0-9])")
}

/** One end of a booking as it was printed: every part may be missing. */
public data class ShapeMoment(
    val date: String? = null,
    val time: String? = null,
    val zone: String? = null,
)

public data class ShapePlace(
    val name: String? = null,
    val city: String? = null,
)

public data class ShapeTrip(
    val id: String,
    val start: String,
    val end: String,
    val places: List<String> = emptyList(),
)

public data class ShapeInput(
    /** A [ShapeType] word; anything else is read as `other`. */
    val type: String,
    val title: String? = null,
    val start: ShapeMoment? = null,
    val end: ShapeMoment? = null,
    val place: ShapePlace? = null,
    /** Where transport arrives. */
    val endPlace: ShapePlace? = null,
    val trips: List<ShapeTrip> = emptyList(),
)

public enum class ShapeType(
    public val raw: String,
) {
    FLIGHT("flight"),
    TRAIN("train"),
    COACH("coach"),
    FERRY("ferry"),
    HOTEL("hotel"),
    CAR_HIRE("carHire"),
    CONCERT("concert"),
    THEATRE("theatre"),
    SPORT("sport"),
    CINEMA("cinema"),
    RESTAURANT("restaurant"),
    APPOINTMENT("appointment"),
    DELIVERY("delivery"),
    OTHER("other"),
    ;

    public val isTransport: Boolean get() = this == FLIGHT || this == TRAIN || this == COACH || this == FERRY
    public val isStay: Boolean get() = this == HOTEL || this == CAR_HIRE
}

public data class ShapeChoice(
    /** joinTrip, newTrip or event. */
    val kind: String,
    val tripId: String? = null,
)

/** The calendar entry the item would make. Nothing missing is filled in: [endKnown] says whether an end was printed. */
public data class ShapeCalendar(
    val title: String?,
    val startDate: String,
    val startTime: String?,
    val startZone: String?,
    val endDate: String?,
    val endTime: String?,
    val endZone: String?,
    val place: String?,
    val allDay: Boolean,
    val endKnown: Boolean,
)

public data class ShapeResult(
    /** joinTrip, newTrip, event or ask. */
    val decision: String,
    val reason: String,
    val tripId: String? = null,
    /** Ranked, best first; only for `ask`. */
    val choices: List<ShapeChoice>? = null,
    val calendar: ShapeCalendar? = null,
    /** What was wrong with the input and therefore left out, in the order it was read. */
    val problems: List<String> = emptyList(),
)

public object BookingShape {
    /** Multi-day means different local days and more than this many minutes. */
    private const val MULTI_DAY_MINUTES = 720

    /** An end further than this from the start is a misreading. */
    private const val MAX_SPAN_DAYS = 366
    private const val MAX_TITLE = 200

    /** At most this many trips are offered in one question. */
    private const val MAX_TRIP_CHOICES = 3
    private const val MAX_TRIPS = 500

    public fun classify(input: ShapeInput): ShapeResult {
        val type = ShapeType.entries.firstOrNull { it.raw == input.type } ?: ShapeType.OTHER
        val problems = mutableListOf<String>()
        val item = read(input, problems)
        val itemPlaces = placeWords(listOf(input.place, input.endPlace))
        val trips = readTrips(input.trips, itemPlaces, problems)

        if (item == null) {
            val rest = if (type.isTransport || type.isStay) listOf("newTrip", "event") else listOf("event", "newTrip")
            val choices = joins(trips.filter { it.matches }) + rest.map { ShapeChoice(it) }
            return ShapeResult("ask", "noDate", choices = choices, problems = problems)
        }
        val calendar = calendarEntry(input, item)

        fun answer(
            decision: String,
            reason: String,
            tripId: String? = null,
        ) = ShapeResult(decision, reason, tripId = tripId, calendar = calendar, problems = problems)

        fun ask(
            reason: String,
            choices: List<ShapeChoice>,
        ) = ShapeResult("ask", reason, choices = choices, calendar = calendar, problems = problems)

        val multiDay = isMultiDay(item, type)
        val fallback = ShapeChoice(if (multiDay || type.isTransport) "newTrip" else "event")
        val first = min(item.startDay, item.endDay ?: item.startDay)
        val last = max(item.startDay, item.endDay ?: item.startDay)
        // A delivery goes to an address, so it belongs to a trip only when the place says so.
        val possible = if (type == ShapeType.DELIVERY) trips.filter { it.matches } else trips

        var covering = possible.filter { it.start <= first && it.end >= last }
        if (covering.any { it.matches }) covering = covering.filter { it.matches }
        if (covering.size > 1) return ask("severalTripsFit", joins(covering) + fallback)
        covering.firstOrNull()?.let { trip ->
            if (!trip.matches && trip.hasPlaces && itemPlaces.isNotEmpty()) {
                return ask("placeDiffers", listOf(ShapeChoice("joinTrip", trip.id), fallback))
            }
            return answer("joinTrip", if (trip.matches) "daysAndPlace" else "daysCover", trip.id)
        }

        // Partly inside a trip's days, or the day before or after a trip to the same place.
        val near =
            possible.filter { trip ->
                val overlaps = first <= trip.end && last >= trip.start
                val adjacent = first == trip.end + 1 || last == trip.start - 1
                overlaps || (adjacent && trip.matches)
            }
        if (near.isNotEmpty()) return ask("nearTrip", joins(near) + fallback)

        val tripOrEvent = listOf(ShapeChoice("newTrip"), ShapeChoice("event"))
        if (type.isStay && item.endDay == null) return ask("noEndDate", tripOrEvent)
        if (type.isTransport) return ask("oneWayTravel", tripOrEvent)
        if (multiDay) return answer("newTrip", "multiDay")
        return answer("event", if (type == ShapeType.DELIVERY) "delivery" else "shortItem")
    }

    // Reading

    private data class Item(
        val startDay: Int,
        val startMinute: Int?,
        val startZone: ZoneId?,
        val startZoneName: String?,
        val endDay: Int?,
        val endMinute: Int?,
        val endZone: ZoneId?,
        val endZoneName: String?,
    )

    /** The dates and times that can be believed; null with no usable start date. */
    private fun read(
        input: ShapeInput,
        problems: MutableList<String>,
    ): Item? {
        fun <T> part(
            text: String?,
            problem: String,
            parse: (String) -> T?,
        ): T? {
            if (text == null) return null
            val value = parse(text)
            if (value == null) problems.add(problem)
            return value
        }
        val startDay = part(input.start?.date, "badStartDate", CivilDate::day)
        val startMinute = part(input.start?.time, "badStartTime", CivilDate::minutes)
        val startZone = part(input.start?.zone, "badStartZone", ::zone)
        var endDay = part(input.end?.date, "badEndDate", CivilDate::day)
        var endMinute = part(input.end?.time, "badEndTime", CivilDate::minutes)
        val endZone = part(input.end?.zone, "badEndZone", ::zone)
        if (startDay == null) return null
        // A printed end time with no end date is that day, or the next morning when it is earlier than the start.
        if (input.end?.date == null && endMinute != null) {
            if (startMinute != null) {
                endDay = if (endMinute < startMinute) startDay + 1 else startDay
            } else {
                endMinute = null
            }
        }
        if (endDay == null) endMinute = null
        val item =
            Item(
                startDay,
                startMinute,
                startZone,
                input.start?.zone?.takeIf { startZone != null },
                endDay,
                endMinute,
                endZone,
                input.end?.zone?.takeIf { endZone != null },
            )
        if (endDay != null) {
            val problem =
                when {
                    abs(endDay - startDay) > MAX_SPAN_DAYS -> "spanTooLong"
                    endsBeforeStart(item, endDay) -> "endBeforeStart"
                    else -> null
                }
            if (problem != null) {
                problems.add(problem)
                return item.copy(endDay = null, endMinute = null)
            }
        }
        return item
    }

    /** With both zones the instants decide (a flight across the date line lands on an earlier date); else the clock does. */
    private fun endsBeforeStart(
        item: Item,
        endDay: Int,
    ): Boolean =
        if (item.startMinute != null && item.endMinute != null) {
            minutesBetween(item, item.startMinute, endDay, item.endMinute) < 0
        } else {
            endDay < item.startDay
        }

    /** The time from start to end: between instants when both ends name a zone, else on the printed clock. */
    private fun minutesBetween(
        item: Item,
        start: Int,
        endDay: Int,
        end: Int,
    ): Long {
        val from = item.startDay * 1440L + start
        val to = endDay * 1440L + end
        val startZone = item.startZone
        val endZone = item.endZone
        if (startZone == null || endZone == null) return to - from
        return (instant(to * 60, endZone) - instant(from * 60, startZone)) / 60
    }

    /** The instant of a local time (both in seconds): the earlier one when the clocks repeat it, and one hour later on the clock when they skip it. */
    internal fun instant(
        local: Long,
        zone: ZoneId,
    ): Long {
        fun offset(at: Long): Int = zone.rules.getOffset(Instant.ofEpochSecond(at)).totalSeconds
        val before = offset(local - 86_400)
        val after = offset(local + 86_400)
        return listOf(local - before, local - after).filter { offset(it).toLong() == local - it }.minOrNull() ?: (local - before)
    }

    private val ZONE_NAME = Regex("[A-Z][A-Za-z0-9_+-]*(/[A-Z][A-Za-z0-9_+-]*)+")

    /** An IANA name the system knows ("Area/Place", or "UTC"): no offsets or abbreviations. */
    internal fun zone(text: String): ZoneId? {
        if (text != "UTC" && (text.length > 64 || !ZONE_NAME.matches(text))) return null
        return try {
            ZoneId.of(text)
        } catch (_: ZoneRulesException) {
            null
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun isMultiDay(
        item: Item,
        type: ShapeType,
    ): Boolean {
        val endDay = item.endDay ?: return false
        if (endDay == item.startDay) return false
        if (item.startMinute != null && item.endMinute != null) {
            return minutesBetween(item, item.startMinute, endDay, item.endMinute) > MULTI_DAY_MINUTES
        }
        // Without both times the length isn't known. Two midnights apart is surely long enough; one is for a hotel or a
        // hire car, and for whole days that aren't travel (an overnight journey alone is not a trip).
        if (abs(endDay - item.startDay) > 1 || type.isStay) return true
        return item.startMinute == null && item.endMinute == null && !type.isTransport
    }

    // Trips and places

    private data class Trip(
        val id: String,
        val start: Int,
        val end: Int,
        val matches: Boolean,
        val hasPlaces: Boolean,
    )

    /** The usable trips, best first: the right place, then the shortest, the earliest, the id. */
    private fun readTrips(
        trips: List<ShapeTrip>,
        itemPlaces: List<String>,
        problems: MutableList<String>,
    ): List<Trip> {
        val seen = mutableSetOf<String>()
        var bad = false
        val read =
            trips.take(MAX_TRIPS).mapNotNull { trip ->
                val start = CivilDate.day(trip.start)
                val end = CivilDate.day(trip.end)
                if (start == null || end == null || end < start || trip.id.isEmpty()) {
                    bad = true
                    null
                } else if (!seen.add(trip.id)) {
                    // Each trip once, the first as given.
                    null
                } else {
                    val places = trip.places.map(::words).filter { it.isNotEmpty() }
                    val matches = places.any { place -> itemPlaces.any { samePlace(it, place) } }
                    Trip(trip.id, start, end, matches, places.isNotEmpty())
                }
            }
        if (bad) problems.add("badTrip")
        return read.sortedWith(compareBy<Trip>({ !it.matches }, { it.end - it.start }, { it.start }).thenBy(codePointOrder) { it.id })
    }

    private fun joins(trips: List<Trip>): List<ShapeChoice> = trips.take(MAX_TRIP_CHOICES).map { ShapeChoice("joinTrip", it.id) }

    private fun placeWords(places: List<ShapePlace?>): List<String> =
        places.flatMap { listOfNotNull(it?.name, it?.city) }.map(::words).filter { it.isNotEmpty() }

    private val MARKS = Regex("\\p{M}")
    private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")

    /** The first [limit] code points: never half of one. */
    private fun head(
        text: String,
        limit: Int,
    ): String = text.substring(0, text.offsetByCodePoints(0, min(limit, text.codePointCount(0, text.length))))

    /** Lower case with no accents, runs of anything but letters and digits as one space. */
    internal fun words(
        text: String,
        limit: Int = MAX_TITLE,
    ): String =
        Normalizer
            .normalize(head(text, limit), Normalizer.Form.NFD)
            .lowercase()
            // Only some languages' lower-casing writes a final sigma: one form, so the three agree.
            .replace('ς', 'σ')
            .replace(MARKS, "")
            .replace(NOT_WORDS, " ")
            .trim()

    /** The same words, or one name holding the other as whole words ("Paris" and "Paris Gare du Nord"). */
    private fun samePlace(
        a: String,
        b: String,
    ): Boolean {
        if (a == b) return true
        val (short, long) = if (a.length <= b.length) a to b else b to a
        return short.codePointCount(0, short.length) >= 3 && " $long ".contains(" $short ")
    }

    // Calendar entry

    private fun calendarEntry(
        input: ShapeInput,
        item: Item,
    ): ShapeCalendar {
        val name = clean(input.place?.name)
        val city = clean(input.place?.city)
        val place = if (name != null && city != null && !samePlace(words(name), words(city))) "$name, $city" else name ?: city

        fun clock(minute: Int?): String? = minute?.let { "%02d:%02d".format(java.util.Locale.ROOT, it / 60, it % 60) }
        val allDay = item.startMinute == null
        return ShapeCalendar(
            title = clean(input.title),
            startDate = CivilDate.text(item.startDay),
            startTime = clock(item.startMinute),
            startZone = item.startZoneName,
            endDate = item.endDay?.let(CivilDate::text),
            endTime = if (allDay) null else clock(item.endMinute),
            endZone = item.endZoneName,
            place = place,
            allDay = allDay,
            endKnown = item.endDay != null && (allDay || item.endMinute != null),
        )
    }

    /** Text for a calendar field: no control or direction-override characters, single spaces, at most [limit]. */
    internal fun clean(
        text: String?,
        limit: Int = MAX_TITLE,
    ): String? {
        if (text == null) return null
        val out = StringBuilder()
        var gap = false
        var count = 0
        var index = 0
        while (index < text.length) {
            val v = text.codePointAt(index)
            index += Character.charCount(v)
            if (v <= 0x20 || v in 0x7F..0xA0 || v in 0x2028..0x202E || v in 0x2066..0x2069) {
                gap = true
                continue
            }
            if (gap && out.isNotEmpty()) {
                if (count + 1 >= limit) break
                out.append(' ')
                count++
            }
            gap = false
            out.appendCodePoint(v)
            count++
            if (count >= limit) break
        }
        return out.toString().ifEmpty { null }
    }
}
