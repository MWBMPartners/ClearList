package com.mwbm.clearlist.core.common

import java.time.DateTimeException
import java.time.LocalDate

/**
 * Calendar dates as the weather function and the strip write them, "yyyy-MM-dd" in ASCII digits whatever the locale
 * (iOS `EventRange.dayString` and `WeatherText.noon`, ModelsPlace.swift:152-155, UtilitiesWeather.swift:155-165).
 * Read and written by hand, with no formatter, so the JDK and ART agree.
 */
public object LocalDay {
    /** The date [text] names, or null when it isn't a real "yyyy-MM-dd" date (2026-02-30, 2026-13-01, 21-11-2026). */
    public fun parse(text: String): LocalDate? {
        if (text.length != 10 || text[4] != '-' || text[7] != '-') return null
        val digits = listOf(0..3, 5..6, 8..9)
        if (digits.any { range -> range.any { text[it] !in '0'..'9' } }) return null
        return try {
            LocalDate.of(text.substring(0, 4).toInt(), text.substring(5, 7).toInt(), text.substring(8, 10).toInt())
        } catch (_: DateTimeException) {
            null
        }
    }

    /** "yyyy-MM-dd" for [date] (years 0…9999), ASCII digits. */
    public fun format(date: LocalDate): String =
        buildString(10) {
            append(pad(date.year, 4))
            append('-')
            append(pad(date.monthValue, 2))
            append('-')
            append(pad(date.dayOfMonth, 2))
        }

    private fun pad(
        value: Int,
        width: Int,
    ): String = value.toString().padStart(width, '0')
}
