package com.mwbm.clearlist.core.common

import com.mwbm.clearlist.core.model.Place
import java.text.BreakIterator
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * What the server's columns accept: CHECK constraints on text and numeric(10,2)
 * money. Values are brought into range at the sync boundary, so local == server
 * and a push can never be rejected (and retried) forever.
 * Mirrors iOS `ServerBounds` (`ServicesSharedListItemMerge.swift`).
 */
public object ServerBounds {
    public const val NAME_LENGTH: Int = 1000
    public const val NOTES_LENGTH: Int = 10_000
    public const val DISPLAY_NAME_LENGTH: Int = 200
    public const val MAX_AMOUNT: Double = 99_999_999.99

    /**
     * `list_items.link`'s CHECK (20261107120000): at most 2048 characters (iOS `ServerBounds.linkLength`,
     * ServicesSharedListItemMerge.swift:22).
     */
    public const val LINK_LENGTH: Int = 2048

    /**
     * Latest instant stored as whole seconds: 9999-12-31T23:59:59Z, the last
     * date a four-digit ISO 8601 year (and so the server's parser) accepts.
     */
    public const val LATEST_EPOCH_SECOND: Long = 253_402_300_799L

    /**
     * A link the server's CHECK accepts, unchanged, else null (iOS `ServerBounds.link`, ServicesSharedListItemMerge.swift:24-37):
     * it starts with "https://", has at most [LINK_LENGTH] Unicode scalars (Postgres `char_length`), and no whitespace,
     * control, zero-width character (set S, [LinkUrl.isRefused]) or backslash. Counted and checked code point by code
     * point, with no regex. A link is dropped, never cut: a cut URL is a different, broken page.
     */
    public fun link(value: String?): String? {
        if (value == null || !value.startsWith("https://")) return null
        var count = 0
        var index = 0
        while (index < value.length) {
            val scalar = value.codePointAt(index)
            count++
            if (count > LINK_LENGTH || scalar == '\\'.code || LinkUrl.isRefused(scalar)) return null
            index += Character.charCount(scalar)
        }
        return value
    }

    /** Finite and within 0…100 000; a non-finite quantity becomes 1. */
    public fun quantity(value: Double): Double = if (value.isFinite()) value.coerceIn(0.0, 100_000.0) else 1.0

    /** Prices and budgets: finite and within 0…[MAX_AMOUNT]; non-finite becomes null. */
    public fun amount(value: Double?): Double? = value?.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_AMOUNT)

    /**
     * Whole seconds since 1970 for a stored time, or null when it isn't a real
     * instant. iOS dates are doubles that companions may hand over as NaN or
     * huge values, so this takes seconds as a Double: before 1970 becomes 0,
     * after year 9999 the last second.
     */
    public fun epochSeconds(secondsSince1970: Double): Long? {
        if (!secondsSince1970.isFinite()) return null
        return floor(secondsSince1970).coerceIn(0.0, LATEST_EPOCH_SECOND.toDouble()).toLong()
    }

    /** [epochSeconds] for an [Instant] (always finite). */
    public fun epochSeconds(instant: Instant): Long = instant.epochSecond.coerceIn(0L, LATEST_EPOCH_SECOND)

    /** The instant for stored whole seconds, brought into the same range. */
    public fun instant(epochSeconds: Long): Instant = Instant.ofEpochSecond(epochSeconds.coerceIn(0L, LATEST_EPOCH_SECOND))

    // Places and date ranges (20261107140000, 20261107140100; iOS ServicesSharedListItemMerge.swift:86-184)

    /** `grocery_lists.place_address`'s CHECK: 1-500 characters (iOS `addressLength`). */
    public const val ADDRESS_LENGTH: Int = 500

    /** `place_maps_id`: 1-200 printable ASCII characters (iOS `mapsIDLength`). */
    public const val MAPS_ID_LENGTH: Int = 200

    /** `place_tz`: at most 64 characters (iOS `timeZoneIDLength`). */
    public const val TIME_ZONE_ID_LENGTH: Int = 64

    /**
     * The longest event (`grocery_lists_event_consistency`, 20261107140100): an end more than 366 days after the start
     * is dropped (iOS `maxEventSpanSeconds`, :97).
     */
    public const val MAX_EVENT_SPAN_SECONDS: Long = 366L * 86_400

    /**
     * A coordinate to 6 decimal places (about 11 cm), half away from zero, -0 becoming 0 (iOS `coordinate`, :99-104):
     * the same IEEE operations, so both platforms agree bit for bit.
     */
    public fun coordinate(v: Double): Double {
        val r = sign(v) * floor(abs(v) * 1_000_000.0 + 0.5) / 1_000_000.0
        return if (r == 0.0) 0.0 else r
    }

    /**
     * The place the server's CHECKs accept, field by field, or null (iOS `place`, :106-123; design §1.1):
     * - the name trimmed, cut to [DISPLAY_NAME_LENGTH] and trimmed again (so the rule is idempotent); empty means none;
     * - the address's lines (split at `\n`/`\r`) trimmed, empty ones dropped, joined with ", ", cut to [ADDRESS_LENGTH]
     *   and trimmed; empty means no address;
     * - each coordinate finite and in range (else no place), then [coordinate];
     * - the Maps ID and the zone kept only when valid: **dropped**, never cut.
     * `place(place(p)) == place(p)`.
     */
    public fun place(p: Place?): Place? {
        p ?: return null
        val name = SwiftText.trimmed(text(SwiftText.trimmed(p.name), DISPLAY_NAME_LENGTH))
        if (name.isEmpty() || !p.latitude.isFinite() || p.latitude !in -90.0..90.0) return null
        if (!p.longitude.isFinite() || p.longitude !in -180.0..180.0) return null
        return Place(
            name = name,
            address = address(p.address),
            latitude = coordinate(p.latitude),
            longitude = coordinate(p.longitude),
            appleMapsId = mapsId(p.appleMapsId),
            timeZoneId = timeZoneId(p.timeZoneId),
        )
    }

    /** The address on one line (see [place]), or null when nothing is left (iOS `address`, :125-131). */
    public fun address(value: String?): String? {
        value ?: return null
        val lines = value.split('\n', '\r').map(SwiftText::trimmed).filter { it.isNotEmpty() }
        return SwiftText.trimmed(text(lines.joinToString(", "), ADDRESS_LENGTH)).ifEmpty { null }
    }

    /** An Apple Maps place ID: 1-[MAPS_ID_LENGTH] scalars, each U+0021…U+007E; else null (iOS `mapsID`, :133-142). */
    public fun mapsId(value: String?): String? {
        if (value.isNullOrEmpty()) return null
        // Printable ASCII is one UTF-16 unit per scalar, so units count scalars here.
        if (value.length > MAPS_ID_LENGTH || value.any { it.code !in 0x21..0x7E }) return null
        return value
    }

    /**
     * An IANA zone name the server's pattern accepts (`^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$`, at most
     * [TIME_ZONE_ID_LENGTH]), checked by character with no regex; else null (iOS `timeZoneID`, :144-159).
     */
    public fun timeZoneId(value: String?): String? {
        if (value.isNullOrEmpty() || value.codePointCount(0, value.length) > TIME_ZONE_ID_LENGTH) return null
        val parts = value.split('/')
        if (parts.size !in 1..3) return null
        for ((index, part) in parts.withIndex()) {
            val first = part.firstOrNull() ?: return null
            if (index == 0 && !isAsciiLetter(first)) return null
            if (!part.all { isAsciiLetter(it) || it in '0'..'9' || it == '_' || it == '+' || it == '-' }) return null
        }
        return value
    }

    /**
     * The end when it counts: both set, the end not before the start and at most 366 days after it, compared in whole
     * seconds as they're stored. Otherwise null; a kept end is returned unchanged (iOS `eventEnd`, :161-168).
     */
    public fun eventEnd(
        end: Instant?,
        start: Instant?,
    ): Instant? {
        if (end == null || start == null) return null
        return end.takeIf { eventEndSeconds(epochSeconds(end), epochSeconds(start)) != null }
    }

    /** [eventEnd] in stored whole seconds (iOS `eventEndSeconds`, :170-174). */
    public fun eventEndSeconds(
        end: Long?,
        start: Long?,
    ): Long? {
        if (end == null || start == null || end < start || end - start > MAX_EVENT_SPAN_SECONDS) return null
        return end
    }

    private fun isAsciiLetter(char: Char): Boolean = char in 'A'..'Z' || char in 'a'..'z'

    /**
     * Postgres `char_length` counts Unicode scalars (code points); cut at a
     * grapheme-cluster boundary so an emoji or accented letter is never split.
     */
    public fun text(
        value: String,
        limit: Int,
    ): String {
        if (value.codePointCount(0, value.length) <= limit) return value
        val clusters = BreakIterator.getCharacterInstance().apply { setText(value) }
        var scalars = 0
        var end = 0
        var start = clusters.first()
        var next = clusters.next()
        while (next != BreakIterator.DONE) {
            scalars += value.codePointCount(start, next)
            if (scalars > limit) break
            end = next
            start = next
            next = clusters.next()
        }
        return value.substring(0, end)
    }
}
