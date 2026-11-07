package com.mwbm.clearlist.core.common

import java.text.BreakIterator
import java.time.Instant
import kotlin.math.floor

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
