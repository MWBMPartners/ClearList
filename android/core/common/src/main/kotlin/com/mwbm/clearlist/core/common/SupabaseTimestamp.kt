package com.mwbm.clearlist.core.common

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * Postgres `timestamptz` parsing and formatting (iOS `SupabaseTimestamp`,
 * `ServicesSupabaseManager.swift`). The server sends microseconds with an
 * offset; the client sends whole-second UTC `Z` strings.
 */
public object SupabaseTimestamp {
    /** Every form PostgREST emits (fractional or not, `Z` or `±hh:mm`); null for anything else. */
    public fun parse(value: String?): Instant? {
        if (value.isNullOrEmpty()) return null
        return try {
            OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /**
     * UTC `Z` form in whole seconds, e.g. `2026-06-11T10:36:00Z`. It never
     * contains `+`, which would decode to a space in a query string and corrupt
     * PostgREST filters such as `updated_at=gt.<ts>`.
     */
    public fun format(instant: Instant): String = DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS))
}
