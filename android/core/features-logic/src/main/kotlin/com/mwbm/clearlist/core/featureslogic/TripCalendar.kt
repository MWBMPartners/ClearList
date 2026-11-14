package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.Place
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.BreakIterator
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/**
 * Calendar export (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §2; iOS `TripCalendar`,
 * UtilitiesTripCalendar.swift): a trip, or one day of it, as an RFC 5545 `.ics` text. Pure values, no clock; a wall time is
 * `epoch + offset(zone, epoch)` turned into civil fields by `LocalDate`, never a formatter, so nothing depends on the locale
 * and the bytes are the iOS bytes on the shared vectors (IcsVectors.json, [TripCalendarTest]).
 *
 * ART and ICU care, in the order the code meets it: GEO is `BigDecimal` of the exact double (what C's `%.6f` prints), not
 * `String.format`; folding counts the UTF-8 octets of each code point; the file name's whitespace is an explicit set, not
 * `isWhitespace`; the 60-scalar cut is a [BreakIterator] grapheme boundary (the family emoji is pinned in the tests); a
 * zone that is not region-shaped is written as UTC by character checks; the cost exponent is [MinorUnits]'s ISO table; the
 * VTIMEZONE reads `ZoneRules.getOffset(Instant)` alone, never the transition table, whose content differs on ART.
 *
 * Choices the spec leaves open, as on iOS: a zone id that is not IANA-shaped ([ServerBounds.timeZoneId] refuses it), starts
 * `GMT+`, `GMT-`, `UTC+` or `UTC-`, or that the runtime does not know as a named region is written as UTC (`Etc/GMT-3` is
 * IANA-shaped and gets a one-observance VTIMEZONE); the description's link line is the stored link trimmed and the `URL:`
 * property is [LinkUrl.normalized]'s form, written only when that is not null; the file name is cut to 60 scalars at a
 * grapheme boundary after trimming.
 */
public object TripCalendar {
    /** A stop (or the trip's root) as the export reads it. */
    public data class Node(
        val id: UUID,
        val parent: UUID? = null,
        val name: String,
        /** The resolved zone id (the device's for a trip with no place). */
        val zoneId: String,
        val firstDay: String? = null,
        val lastDay: String? = null,
        val place: Place? = null,
        /** Tree order among siblings. */
        val order: Int = 0,
    )

    public data class Plan(
        val id: UUID,
        val node: UUID,
        val name: String,
        val dayDate: String? = null,
        val startAt: Instant? = null,
        val endAt: Instant? = null,
        val durationMinutes: Int? = null,
        val place: Place? = null,
        val bookingRef: String? = null,
        val costMinor: Long? = null,
        val currency: String? = null,
        val notes: String? = null,
        val link: String? = null,
        val crossedOut: Boolean = false,
        val sortOrder: Int = 0,
    )

    public data class Snapshot(
        /** The root's name. */
        val title: String,
        val exportedAt: Instant,
        val nodes: List<Node>,
        val plans: List<Plan>,
    )

    public sealed interface Scope {
        public data object Trip : Scope

        public data class Day(
            val node: UUID,
            val day: String,
        ) : Scope
    }

    /** 2026-01-01T00:00:00Z: `SEQUENCE` counts minutes from here. */
    public const val SEQUENCE_EPOCH: Long = 1_767_225_600L

    private const val DAY_SECONDS = 86_400L
    private const val FOLD_LIMIT = 75
    private const val NAME_SCALARS = 60

    // Entry points

    /** The `.ics` text, or null when nothing would be exported. */
    public fun ics(
        snapshot: Snapshot,
        scope: Scope,
    ): String? {
        val exported = snapshot.exportedAt.epochSecond
        val sequence = maxOf(0L, Math.floorDiv(exported - SEQUENCE_EPOCH, 60L))
        val events = ArrayList<List<String>>()
        val zoneSpans = LinkedHashMap<String, MutableList<LongArray>>()

        fun header(uid: UUID): MutableList<String> =
            mutableListOf(
                "BEGIN:VEVENT",
                "UID:${uid.toString().lowercase(Locale.ROOT)}",
                "DTSTAMP:${stamp(exported, 0)}Z",
                "SEQUENCE:$sequence",
            )

        if (scope == Scope.Trip) {
            val parents = snapshot.nodes.mapNotNull { it.parent }.toSet()
            val stops =
                snapshot.nodes
                    .filter { it.id !in parents && it.firstDay != null }
                    .sortedWith(compareBy<Node> { it.firstDay!! }.thenBy { it.order }.thenBy { lowerId(it.id) })
            for (node in stops) {
                val first = node.firstDay!!
                val end = addingDays(1, node.lastDay ?: first) ?: continue
                val lines = header(node.id)
                lines += "DTSTART;VALUE=DATE:${compact(first)}"
                lines += "DTEND;VALUE=DATE:${compact(end)}"
                lines += "SUMMARY:${text(node.name)}"
                lines += placeLines(node.place)
                lines += listOf("TRANSP:TRANSPARENT", "END:VEVENT")
                events += lines
            }
        }

        var plans = snapshot.plans.filter { !it.crossedOut && it.dayDate != null }
        if (scope is Scope.Day) plans = plans.filter { it.node == scope.node && it.dayDate == scope.day }
        plans =
            plans.sortedWith(
                compareBy<Plan> { it.dayDate!! }
                    .thenBy { if (it.startAt == null) 0 else 1 }
                    .thenBy { it.startAt?.epochSecond ?: 0L }
                    .thenBy { it.sortOrder }
                    .thenBy { lowerId(it.id) },
            )
        val nodesById = LinkedHashMap<UUID, Node>()
        for (node in snapshot.nodes) nodesById.putIfAbsent(node.id, node)
        for (plan in plans) {
            val lines = header(plan.id)
            val start = plan.startAt?.epochSecond
            if (start != null) {
                val end = plan.endAt?.epochSecond ?: plan.durationMinutes?.let { start + it * 60L }
                val zoneId = nodesById[plan.node]?.zoneId ?: "UTC"
                val zone = realZone(zoneId)
                if (zone != null) {
                    lines += "DTSTART;TZID=$zoneId:" + stamp(start, TripTime.offset(zone, start))
                    if (end != null && end > start) lines += "DTEND;TZID=$zoneId:" + stamp(end, TripTime.offset(zone, end))
                    zoneSpans.getOrPut(zoneId) { ArrayList() }.add(longArrayOf(start, if (end != null && end > start) end else start))
                } else {
                    lines += "DTSTART:${stamp(start, 0)}Z"
                    if (end != null && end > start) lines += "DTEND:${stamp(end, 0)}Z"
                }
            } else {
                val day = plan.dayDate ?: continue
                val next = addingDays(1, day) ?: continue
                lines += "DTSTART;VALUE=DATE:${compact(day)}"
                lines += "DTEND;VALUE=DATE:${compact(next)}"
            }
            lines += "SUMMARY:${text(plan.name)}"
            lines += placeLines(plan.place)
            description(plan)?.let { lines += "DESCRIPTION:${text(it)}" }
            plan.link?.let { LinkUrl.normalized(it) }?.let { lines += "URL:$it" }
            lines += if (plan.startAt == null) "TRANSP:TRANSPARENT" else "TRANSP:OPAQUE"
            lines += "END:VEVENT"
            events += lines
        }
        if (events.isEmpty()) return null

        var title = snapshot.title
        if (scope is Scope.Day) dayNumber(scope.day, snapshot.nodes)?.let { title = title(title, it) }
        val lines =
            mutableListOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//ClearList//Trip Calendar 1//EN",
                "CALSCALE:GREGORIAN",
                "METHOD:PUBLISH",
                "X-WR-CALNAME:${text(title)}",
            )
        for (id in zoneSpans.keys.sortedWith { a, b -> compareOctets(a, b) }) {
            val zone = realZone(id) ?: continue
            lines += vtimezone(id, zone, zoneSpans.getValue(id).map { it[0] to it[1] })
        }
        for (event in events) lines += event
        lines += "END:VCALENDAR"
        val out = StringBuilder()
        for (line in lines) for (physical in fold(line)) out.append(physical).append("\r\n")
        return out.toString()
    }

    /** The calendar name: the root's, or `"<root> · Day <n>"`. */
    public fun title(
        rootName: String,
        dayNumber: Int?,
    ): String = if (dayNumber == null) rootName else "$rootName · Day $dayNumber"

    /** `"<name>.ics"` or `"<name> - Day <n>.ics"`; [title] is the root's name. */
    public fun fileName(
        title: String,
        dayNumber: Int?,
    ): String {
        val name = sanitisedName(title)
        return if (dayNumber == null) "$name.ics" else "$name - Day $dayNumber.ics"
    }

    /** 1-based position of [day] among the trip's days (the union of every node's range), null when it isn't one. */
    public fun dayNumber(
        day: String,
        nodes: List<Node>,
    ): Int? {
        val days =
            TripTime.tripDays(
                nodes.map { node ->
                    val first = node.firstDay
                    if (first == null) emptyList() else dayRange(first, node.lastDay ?: first)
                },
            )
        return if (day in days) TripTime.dayNumber(day, days) else null
    }

    /** The days from [first] to [last] ("yyyy-MM-dd"), at most [TripTime.DAY_LIMIT]. */
    private fun dayRange(
        first: String,
        last: String,
    ): List<String> {
        val days = ArrayList<String>()
        var day = first
        while (day <= last && days.size < TripTime.DAY_LIMIT) {
            days += day
            day = addingDays(1, day) ?: break
        }
        return days
    }

    /** The day [n] days after [day], null when [day] isn't a date (iOS `TripTime.addingDays`). */
    internal fun addingDays(
        n: Int,
        day: String,
    ): String? {
        val date = TripTime.parseDay(day) ?: return null
        val moved = date.plusDays(n.toLong())
        return pad(moved.year, 4) + "-" + pad(moved.monthValue, 2) + "-" + pad(moved.dayOfMonth, 2)
    }

    // Text and folding

    /** A TEXT value: CRLF and CR become LF, TAB a space, controls go, then `\`, `;`, `,` and LF are escaped. */
    public fun text(value: String): String {
        val out = StringBuilder()
        var previousCr = false
        var index = 0
        while (index < value.length) {
            val scalar = value.codePointAt(index)
            index += Character.charCount(scalar)
            when (scalar) {
                0x0D -> {
                    out.append("\\n")
                    previousCr = true
                    continue
                }

                0x0A -> if (!previousCr) out.append("\\n")

                0x09 -> out.append(' ')

                in 0x00..0x08, in 0x0B..0x1F, 0x7F, in 0x80..0x9F -> Unit

                0x5C -> out.append("\\\\")

                0x3B -> out.append("\\;")

                0x2C -> out.append("\\,")

                else -> out.appendCodePoint(scalar)
            }
            previousCr = false
        }
        return out.toString()
    }

    /**
     * The physical lines of one content line: at most 75 octets of UTF-8 each (a continuation's leading space counts),
     * broken only between code points.
     */
    public fun fold(line: String): List<String> {
        val result = ArrayList<String>()
        var current = StringBuilder()
        var octets = 0
        var index = 0
        while (index < line.length) {
            val scalar = line.codePointAt(index)
            index += Character.charCount(scalar)
            val size = utf8Length(scalar)
            if (octets + size > FOLD_LIMIT) {
                result += current.toString()
                current = StringBuilder().append(' ')
                octets = 1
            }
            current.appendCodePoint(scalar)
            octets += size
        }
        result += current.toString()
        return result
    }

    internal fun utf8Length(scalar: Int): Int =
        when {
            scalar < 0x80 -> 1
            scalar < 0x800 -> 2
            scalar < 0x10000 -> 3
            else -> 4
        }

    private fun compareOctets(
        a: String,
        b: String,
    ): Int {
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    private fun lowerId(id: UUID): String = id.toString().lowercase(Locale.ROOT)

    // Fields

    /** `place.name`, plus `", " + address` when the address is not empty and doesn't start with the name (case-insensitively). */
    public fun location(place: Place): String {
        val address = place.address
        if (address.isNullOrEmpty() || address.lowercase(Locale.ROOT).startsWith(place.name.lowercase(Locale.ROOT))) return place.name
        return place.name + ", " + address
    }

    private fun placeLines(place: Place?): List<String> =
        if (place == null) {
            emptyList()
        } else {
            listOf("LOCATION:${text(location(place))}", "GEO:" + decimal6(place.latitude) + ";" + decimal6(place.longitude))
        }

    /**
     * `%.6f` as C prints it: the exact binary value, rounded half to even, a sign kept on a negative zero. `BigDecimal` of
     * the double rather than `String.format`, whose digits come from the shortest repr and whose digits follow the default
     * locale on some ART builds.
     */
    internal fun decimal6(value: Double): String {
        if (!value.isFinite()) return String.format(Locale.ROOT, "%.6f", value)
        val text = BigDecimal(value).setScale(6, RoundingMode.HALF_EVEN).toPlainString()
        return if (value.toRawBits() < 0 && !text.startsWith("-")) "-$text" else text
    }

    /** `Booking reference`, `Cost`, the trimmed notes and the link, one per line; null when none. */
    public fun description(plan: Plan): String? {
        val lines = ArrayList<String>()
        plan.bookingRef?.takeIf { it.isNotEmpty() }?.let { lines += "Booking reference: $it" }
        val minor = plan.costMinor
        val code = plan.currency
        if (minor != null && !code.isNullOrEmpty()) lines += "Cost: ${costText(minor, code)}"
        plan.notes
            ?.let { SwiftText.trimmed(it) }
            ?.takeIf { it.isNotEmpty() }
            ?.let { lines += it }
        plan.link
            ?.let { LinkUrl.trimmed(it) }
            ?.takeIf { it.isNotEmpty() }
            ?.let { lines += it }
        return if (lines.isEmpty()) null else lines.joinToString("\n")
    }

    /** Minor units at the ISO exponent, no grouping and no symbol: `24.00 GBP`, `3500 JPY`, `12.346 KWD`. */
    public fun costText(
        minor: Long,
        code: String,
    ): String {
        val exponent = MinorUnits.exponent(code)
        val sign = if (minor < 0) "-" else ""
        val magnitude = if (minor < 0) 0UL - minor.toULong() else minor.toULong()
        if (exponent <= 0) return "$sign$magnitude $code"
        var scale = 1UL
        repeat(exponent) { scale *= 10UL }
        val fraction = (magnitude % scale).toString()
        return "$sign${magnitude / scale}." + "0".repeat(exponent - fraction.length) + fraction + " $code"
    }

    /** `a/b:c*?` -> `a-b-c--`; control characters become dashes, whitespace runs one space, at most 60 scalars. */
    public fun sanitisedName(name: String): String {
        val replaced = StringBuilder()
        var index = 0
        while (index < name.length) {
            val scalar = name.codePointAt(index)
            index += Character.charCount(scalar)
            when (scalar) {
                0x2F, 0x5C, 0x3A, 0x2A, 0x3F, 0x22, 0x3C, 0x3E, 0x7C, in 0x00..0x1F, in 0x7F..0x9F -> replaced.append('-')
                else -> replaced.appendCodePoint(scalar)
            }
        }
        val collapsed = StringBuilder()
        var inSpace = false
        index = 0
        while (index < replaced.length) {
            val scalar = Character.codePointAt(replaced, index)
            index += Character.charCount(scalar)
            if (isWhitespace(scalar)) {
                if (!inSpace) collapsed.append(' ')
                inSpace = true
            } else {
                collapsed.appendCodePoint(scalar)
                inSpace = false
            }
        }
        val trimmed = collapsed.toString().trim(' ')
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(trimmed)
        var count = 0
        var end = 0
        var start = iterator.first()
        var next = iterator.next()
        while (next != BreakIterator.DONE) {
            val size = trimmed.codePointCount(start, next)
            if (count + size > NAME_SCALARS) break
            count += size
            end = next
            start = next
            next = iterator.next()
        }
        val result = trimmed.substring(0, end)
        return result.ifEmpty { "Trip" }
    }

    /** Unicode White_Space outside the controls: the space, NBSP, U+1680, U+2000...200A, U+2028/9, U+202F, U+205F, U+3000. */
    private fun isWhitespace(scalar: Int): Boolean =
        when (scalar) {
            0x20, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
            else -> false
        }

    // Zones and times

    /** A zone written as UTC: a fixed offset, an id the server's pattern refuses, or `UTC`/`GMT` themselves. */
    public fun isUtcLike(id: String): Boolean {
        if (id == "UTC" || id == "GMT" || id == "Etc/UTC" || id == "Etc/GMT") return true
        if (ServerBounds.timeZoneId(id) == null) return true
        return id.startsWith("GMT+") || id.startsWith("GMT-") || id.startsWith("UTC+") || id.startsWith("UTC-")
    }

    /** The zone a `TZID` can name, null when the events are written in UTC. */
    private fun realZone(id: String): ZoneId? = if (isUtcLike(id)) null else namedZone(id)

    /**
     * A named region the runtime knows, else null. `ZoneId.of` also builds offsets (`Z`) and prefixed ids (`UT`, `UT+3`);
     * those are not named regions on iOS, so an id that doesn't come back as it went in, and `UT`, are refused.
     */
    internal fun namedZone(id: String): ZoneId? =
        try {
            ZoneId.of(id).takeIf { it !is ZoneOffset && it.id == id && id != "UT" }
        } catch (_: DateTimeException) {
            null
        }

    /** `yyyyMMdd'T'HHmmss` of `epoch + offset`. */
    internal fun stamp(
        epoch: Long,
        offset: Long,
    ): String {
        val local = epoch + offset
        val days = Math.floorDiv(local, DAY_SECONDS)
        val date = LocalDate.ofEpochDay(days)
        val seconds = (local - days * DAY_SECONDS).toInt()
        return pad(date.year, 4) + pad(date.monthValue, 2) + pad(date.dayOfMonth, 2) + "T" +
            pad(seconds / 3_600, 2) + pad(seconds % 3_600 / 60, 2) + pad(seconds % 60, 2)
    }

    private fun pad(
        value: Int,
        width: Int,
    ): String = value.toString().padStart(width, '0')

    private fun compact(day: String): String = day.replace("-", "")

    /** `±HHMM`, with `SS` appended only when non-zero. */
    public fun offsetText(seconds: Long): String {
        val magnitude = Math.abs(seconds).toInt()
        var text = (if (seconds < 0) "-" else "+") + pad(magnitude / 3_600, 2) + pad(magnitude % 3_600 / 60, 2)
        if (magnitude % 60 != 0) text += pad(magnitude % 60, 2)
        return text
    }

    /**
     * The VTIMEZONE for the events that fall in [spans] (start and end epochs): only the real transitions inside the
     * span, found from `TripTime.offset` alone (§2.3): hourly steps, then a binary search for the first second of the new
     * offset. STANDARD is the smallest offset over the daily noons of the UTC year of the span's start.
     */
    public fun vtimezone(
        id: String,
        zone: ZoneId,
        spans: List<Pair<Long, Long>>,
    ): List<String> {
        val first = spans.minOfOrNull { it.first } ?: return emptyList()
        val last = spans.maxOfOrNull { it.second } ?: return emptyList()
        val start = first - DAY_SECONDS
        val end = last + DAY_SECONDS
        val year = LocalDate.ofEpochDay(Math.floorDiv(start, DAY_SECONDS)).year
        val from = LocalDate.of(year, 1, 1).toEpochDay() * DAY_SECONDS + 43_200
        val until = LocalDate.of(year + 1, 1, 1).toEpochDay() * DAY_SECONDS + 43_200
        var standard = Long.MAX_VALUE
        var noon = from
        while (noon < until) {
            standard = minOf(standard, TripTime.offset(zone, noon))
            noon += DAY_SECONDS
        }
        if (standard == Long.MAX_VALUE) standard = 0

        fun kind(offset: Long): String = if (offset > standard) "DAYLIGHT" else "STANDARD"

        class Observance(
            val kind: String,
            val from: String,
            val offsetFrom: Long,
            val offsetTo: Long,
        )

        val initial = TripTime.offset(zone, start)
        val observances = mutableListOf(Observance(kind(initial), "19700101T000000", initial, initial))
        var t = start
        while (t < end) {
            val old = TripTime.offset(zone, t)
            val new = TripTime.offset(zone, t + 3_600)
            if (new != old) {
                var lo = t
                var hi = t + 3_600
                while (hi - lo > 1) {
                    val mid = lo + (hi - lo) / 2
                    if (TripTime.offset(zone, mid) == new) hi = mid else lo = mid
                }
                if (start < hi && hi <= end) observances += Observance(kind(new), stamp(hi, old), old, new)
            }
            t += 3_600
        }
        val lines = mutableListOf("BEGIN:VTIMEZONE", "TZID:$id")
        for (o in observances) {
            lines +=
                listOf(
                    "BEGIN:${o.kind}",
                    "DTSTART:${o.from}",
                    "TZOFFSETFROM:${offsetText(o.offsetFrom)}",
                    "TZOFFSETTO:${offsetText(o.offsetTo)}",
                    "END:${o.kind}",
                )
        }
        lines += "END:VTIMEZONE"
        return lines
    }
}
