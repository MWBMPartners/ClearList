package com.mwbm.clearlist.feature.sharing

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.Calendar
import android.icu.util.ULocale
import android.os.Build
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import com.mwbm.clearlist.core.featureslogic.RelativeNamed
import java.time.DayOfWeek
import java.util.Locale
import kotlin.math.abs

/**
 * [named] in words, as `Date.formatted(.relative(presentation: .named))` says it ("next week", "tomorrow",
 * "in 6 days", "now"): ICU's `ureldatefmt_format`, which Foundation calls, long style. Android has it from API 28
 * (`format(Double, RelativeDateTimeUnit)`); before that the named forms ICU has for every locale (now, and next or
 * last day, week, month and year) and numbers for the rest.
 */
internal fun namedRelativeText(
    named: RelativeNamed,
    locale: Locale,
): String {
    val formatter =
        RelativeDateTimeFormatter.getInstance(
            ULocale.forLocale(locale),
            null,
            RelativeDateTimeFormatter.Style.LONG,
            DisplayContext.CAPITALIZATION_NONE,
        )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val unit =
            when (named.unit) {
                RelativeAge.Field.YEAR -> RelativeDateTimeFormatter.RelativeDateTimeUnit.YEAR
                RelativeAge.Field.MONTH -> RelativeDateTimeFormatter.RelativeDateTimeUnit.MONTH
                RelativeAge.Field.WEEK -> RelativeDateTimeFormatter.RelativeDateTimeUnit.WEEK
                RelativeAge.Field.DAY -> RelativeDateTimeFormatter.RelativeDateTimeUnit.DAY
                RelativeAge.Field.HOUR -> RelativeDateTimeFormatter.RelativeDateTimeUnit.HOUR
                RelativeAge.Field.MINUTE -> RelativeDateTimeFormatter.RelativeDateTimeUnit.MINUTE
                RelativeAge.Field.SECOND -> RelativeDateTimeFormatter.RelativeDateTimeUnit.SECOND
            }
        return formatter.format(named.value.toDouble(), unit)
    }
    if (named.value == 0L) return formatter.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
    val direction = if (named.value < 0) RelativeDateTimeFormatter.Direction.LAST else RelativeDateTimeFormatter.Direction.NEXT
    if (abs(named.value) == 1L) {
        val absolute =
            when (named.unit) {
                RelativeAge.Field.YEAR -> RelativeDateTimeFormatter.AbsoluteUnit.YEAR
                RelativeAge.Field.MONTH -> RelativeDateTimeFormatter.AbsoluteUnit.MONTH
                RelativeAge.Field.WEEK -> RelativeDateTimeFormatter.AbsoluteUnit.WEEK
                RelativeAge.Field.DAY -> RelativeDateTimeFormatter.AbsoluteUnit.DAY
                else -> null
            }
        if (absolute != null) return formatter.format(direction, absolute)
    }
    return formatter.format(abs(named.value).toDouble(), direction, relativeUnit(named.unit))
}

/**
 * [age] in words, as iOS's `Date.relativeFormatted` (`RelativeDateTimeFormatter` with `.abbreviated` units) says it
 * ("2 min ago", "1 hr ago"): ICU's short style, the same CLDR data Apple's formatter reads (as Home's rows do).
 */
internal fun abbreviatedRelativeText(
    age: RelativeAge,
    locale: Locale,
): String {
    val formatter =
        RelativeDateTimeFormatter.getInstance(
            ULocale.forLocale(locale),
            null,
            RelativeDateTimeFormatter.Style.SHORT,
            DisplayContext.CAPITALIZATION_NONE,
        )
    val direction = if (age.isPast) RelativeDateTimeFormatter.Direction.LAST else RelativeDateTimeFormatter.Direction.NEXT
    return formatter.format(abs(age.amount).toDouble(), direction, relativeUnit(age.unit))
}

/** The first day of [locale]'s week (iOS `Calendar.current.firstWeekday`), from ICU as Foundation reads it. */
internal fun firstDayOfWeek(locale: Locale): DayOfWeek {
    // ICU numbers Sunday 1 to Saturday 7; java.time Monday 1 to Sunday 7.
    val icu = Calendar.getInstance(ULocale.forLocale(locale)).firstDayOfWeek
    return DayOfWeek.SUNDAY.plus((icu - 1).toLong())
}

private fun relativeUnit(unit: RelativeAge.Field): RelativeDateTimeFormatter.RelativeUnit =
    when (unit) {
        RelativeAge.Field.YEAR -> RelativeDateTimeFormatter.RelativeUnit.YEARS
        RelativeAge.Field.MONTH -> RelativeDateTimeFormatter.RelativeUnit.MONTHS
        RelativeAge.Field.WEEK -> RelativeDateTimeFormatter.RelativeUnit.WEEKS
        RelativeAge.Field.DAY -> RelativeDateTimeFormatter.RelativeUnit.DAYS
        RelativeAge.Field.HOUR -> RelativeDateTimeFormatter.RelativeUnit.HOURS
        RelativeAge.Field.MINUTE -> RelativeDateTimeFormatter.RelativeUnit.MINUTES
        RelativeAge.Field.SECOND -> RelativeDateTimeFormatter.RelativeUnit.SECONDS
    }
