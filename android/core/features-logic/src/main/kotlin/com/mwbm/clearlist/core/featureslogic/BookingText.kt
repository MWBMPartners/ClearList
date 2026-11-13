package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import java.text.BreakIterator
import java.util.Locale

/**
 * The words and small rules of booking import (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.3,
 * §1.8-1.9; iOS `BookingText`, UtilitiesBookingImport.swift, and `BookingInbox`, UtilitiesAppGroup.swift). Pure Kotlin,
 * run on ART too; BookingVectors.json pins the answers ([BookingImportTest]).
 */
public object BookingText {
    private val transportWords: Map<BookingKind, String> =
        mapOf(BookingKind.FLIGHT to "Flight", BookingKind.TRAIN to "Train", BookingKind.BUS to "Bus", BookingKind.FERRY to "Ferry")

    /** An uppercased `[A-Z0-9]{2,5}` code, else null. */
    public fun code(value: String?): String? {
        value ?: return null
        val upper = SwiftText.uppercased(SwiftText.trimmed(value))
        val count = upper.codePointCount(0, upper.length)
        if (count !in 2..5) return null
        return upper.takeIf { text -> text.all { it in 'A'..'Z' || it in '0'..'9' } }
    }

    /** Minutes since midnight of `HH:MM` (24 hour, ASCII), else null. */
    public fun minute(time: String?): Int? {
        time ?: return null
        if (time.length != 5 || time[2] != ':') return null

        fun digit(i: Int): Int? = if (time[i] in '0'..'9') time[i] - '0' else null
        val h1 = digit(0) ?: return null
        val h2 = digit(1) ?: return null
        val m1 = digit(3) ?: return null
        val m2 = digit(4) ?: return null
        val hour = h1 * 10 + h2
        val minute = m1 * 10 + m2
        return if (hour < 24 && minute < 60) hour * 60 + minute else null
    }

    /**
     * What the place lookup is asked (§1.8): a flight with a `code` asks `"<code> airport"`; otherwise the parts
     * `[name, address ?? city, address == null ? country : null]`, dropping empty parts and any part the name already
     * contains (case-insensitive), joined with ", ", cut to 100 scalars at a character boundary. Null without a place.
     */
    public fun placeQuery(
        place: BookingPlace?,
        kind: BookingKind,
    ): String? {
        place ?: return null
        val code = place.code
        if (kind == BookingKind.FLIGHT && !code.isNullOrEmpty()) return "$code airport"
        val name = place.name ?: ""
        val second = place.address ?: place.city
        val third = if (place.address == null) place.country else null
        val parts = ArrayList<String>()
        if (name.isNotEmpty()) parts += name
        for (part in listOf(second, third)) {
            if (part.isNullOrEmpty()) continue
            if (name.isNotEmpty() && SwiftText.lowercased(name).contains(SwiftText.lowercased(part))) continue
            parts += part
        }
        val query = ServerBounds.text(parts.joinToString(", "), 100)
        return query.ifEmpty { null }
    }

    /** `"<city>, <country>"` (just the city without a country); null without a city. */
    public fun cityQuery(place: BookingPlace?): String? {
        val city = place?.city
        if (city.isNullOrEmpty()) return null
        val country = place.country ?: ""
        return ServerBounds.text(if (country.isEmpty()) city else "$city, $country", 100)
    }

    /**
     * The city a zone ID names (M9b §3.4): null for IDs without "/" and for `Etc/`; else the last non-empty path component
     * with "_" turned into spaces ("Asia/Qatar" -> "Qatar").
     */
    public fun zoneCity(zoneId: String): String? {
        if (!zoneId.contains('/') || zoneId.startsWith("Etc/")) return null
        return zoneId.split('/').lastOrNull { it.isNotEmpty() }?.replace('_', ' ')
    }

    /** "Flight BA117 to New York", "Train to Paris", "Bus 12", "Ferry". */
    public fun departName(entry: BookingEntry): String {
        val parts = mutableListOf(transportWords[entry.kind] ?: "Trip")
        entry.number?.takeIf { it.isNotEmpty() }?.let { parts += it }
        val end = entry.end?.place
        listOf(end?.city, end?.code, end?.name).firstOrNull { !it.isNullOrEmpty() }?.let { parts += "to $it" }
        return parts.joinToString(" ")
    }

    /** "Arrive at New York JFK" (a flight with a city and a code), else the place's name, city or code. */
    public fun arriveName(entry: BookingEntry): String {
        val place = entry.end?.place
        val city = place?.city
        val code = place?.code
        val label =
            if (entry.kind == BookingKind.FLIGHT && !city.isNullOrEmpty() && !code.isNullOrEmpty()) {
                "$city $code"
            } else {
                listOf(place?.name, place?.city, place?.code).firstOrNull { !it.isNullOrEmpty() }
            }
        return label?.let { "Arrive at $it" } ?: "Arrive"
    }

    /** The "Add" button's text: "Add 3 Plans", "Add 1 Plan", "Add" (an accepted proposal alone), "Add Plans". */
    public fun addLabel(
        plans: Int,
        proposals: Int,
    ): String {
        if (plans > 0) return if (plans == 1) "Add 1 Plan" else "Add $plans Plans"
        return if (proposals > 0) "Add" else "Add Plans"
    }
}

/**
 * The text of a shared booking, prepared before it is sent (iOS `BookingInbox`, UtilitiesAppGroup.swift). Android's share
 * intent opens the import screen directly, so only the pure rules are here: no App Group queue, no PDF file-name checks.
 */
public object BookingInbox {
    /** The text the server accepts (`validateBookingBody`): at most 20,000 UTF-16 units. */
    public const val MAX_TEXT_UNITS: Int = 20_000

    /** A shared file over this isn't read (the share view says so). */
    public const val MAX_PDF_BYTES: Int = 10_000_000

    /** A PDF's display name is cut to this many characters. */
    public const val MAX_PDF_NAME_LENGTH: Int = 200

    /** [text] after [prepare], and whether it was cut to [MAX_TEXT_UNITS]. */
    public data class Prepared(
        val text: String,
        val wasCut: Boolean,
    )

    /**
     * Scalars removed before sending: hidden text can't smuggle instructions past the person reading the review. ZWJ and ZWNJ
     * (U+200D, U+200C) stay, TAB and LF are handled by the later steps.
     */
    public fun isHidden(value: Int): Boolean =
        when (value) {
            in 0x00..0x08, in 0x0B..0x1F, 0x7F, in 0x80..0x9F, 0xAD, 0x200B, 0x200E, 0x200F, in 0x202A..0x202E,
            in 0x2060..0x2064, in 0x2066..0x206F, 0xFEFF, in 0xE0000..0xE007F,
            -> true

            else -> false
        }

    /**
     * Steps (M9b §1.3), in order: CRLF and CR become LF; hidden scalars go; TAB becomes a space and runs of spaces one; each
     * line is trimmed of U+0020 and runs of two or more empty lines become one; the whole text is trimmed of U+0020 and LF;
     * then it is cut to [MAX_TEXT_UNITS] UTF-16 units at a grapheme boundary (`wasCut`; nothing is trimmed after the cut).
     * Only U+0020 and LF are trimmed, never `String.trim()`'s wider set.
     */
    public fun prepare(raw: String): Prepared {
        val scalars = ArrayList<Int>(raw.length)
        var previousWasCr = false
        var index = 0
        while (index < raw.length) {
            val scalar = raw.codePointAt(index)
            index += Character.charCount(scalar)
            val wasCr = previousWasCr
            previousWasCr = false
            when {
                scalar == 0x0D -> {
                    scalars += 0x0A
                    previousWasCr = true
                }

                scalar == 0x0A -> if (!wasCr) scalars += 0x0A

                scalar == 0x09 -> scalars += 0x20

                isHidden(scalar) -> Unit

                else -> scalars += scalar
            }
        }
        val lines = ArrayList<ArrayList<Int>>().apply { add(ArrayList()) }
        for (scalar in scalars) {
            if (scalar == 0x0A) {
                lines += ArrayList<Int>()
            } else if (scalar == 0x20 && lines.last().lastOrNull() == 0x20) {
                continue
            } else {
                lines.last() += scalar
            }
        }
        val kept = ArrayList<List<Int>>()
        for (line in lines) {
            if (line.firstOrNull() == 0x20) line.removeAt(0)
            if (line.lastOrNull() == 0x20) line.removeAt(line.size - 1)
            if (line.isEmpty() && kept.lastOrNull()?.isEmpty() == true) continue
            kept += line
        }
        while (kept.firstOrNull()?.isEmpty() == true) kept.removeAt(0)
        while (kept.lastOrNull()?.isEmpty() == true) kept.removeAt(kept.size - 1)
        val builder = StringBuilder()
        for ((i, line) in kept.withIndex()) {
            if (i > 0) builder.append('\n')
            for (scalar in line) builder.appendCodePoint(scalar)
        }
        val text = builder.toString()
        if (text.length <= MAX_TEXT_UNITS) return Prepared(text, false)
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var end = 0
        var next = iterator.next()
        while (next != BreakIterator.DONE && next <= MAX_TEXT_UNITS) {
            end = next
            next = iterator.next()
        }
        return Prepared(text.substring(0, end), true)
    }
}
