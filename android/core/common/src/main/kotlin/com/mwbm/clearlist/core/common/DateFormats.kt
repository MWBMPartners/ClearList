package com.mwbm.clearlist.core.common

import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Date and time formatters parsed once. A [DateTimeFormatter] is immutable, so one can be shared by every thread; the
 * zone is not part of the key because `withZone` makes a cheap copy at each use. The key is everything a formatter's
 * text depends on (the pattern and the full [Locale]), so a locale change finds a different entry, never a stale one.
 * The 12/24-hour choice and the time zone are applied by the caller, after the lookup.
 */
public object DateFormats {
    private val formatters = ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()
    private val shortTimes = ConcurrentHashMap<Locale, String>()
    private val longDates = ConcurrentHashMap<Locale, String>()
    private val mediumDates = ConcurrentHashMap<Locale, String>()

    /** `DateTimeFormatter.ofPattern(pattern, locale)`, built once per (pattern, locale). */
    public fun formatter(
        pattern: String,
        locale: Locale,
    ): DateTimeFormatter = formatters.getOrPut(pattern to locale) { DateTimeFormatter.ofPattern(pattern, locale) }

    /** The locale's short time pattern ("HH:mm", "h:mm a"). */
    public fun shortTimePattern(locale: Locale): String =
        shortTimes.getOrPut(locale) {
            DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)
        }

    /** The locale's long date pattern. */
    public fun longDatePattern(locale: Locale): String =
        longDates.getOrPut(locale) {
            DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.LONG, null, IsoChronology.INSTANCE, locale)
        }

    /** The locale's medium date pattern. */
    public fun mediumDatePattern(locale: Locale): String =
        mediumDates.getOrPut(locale) {
            DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.MEDIUM, null, IsoChronology.INSTANCE, locale)
        }
}
