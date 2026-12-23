package com.mwbm.clearlist.core.designsystem.component

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * [age] in words, as iOS's `RelativeDateTimeFormatter` with `.abbreviated` units says it ("1 hr ago", "6 days ago",
 * "in 0 sec."): ICU's short style, which is the same CLDR data Apple's formatter reads.
 */
public fun abbreviatedRelativeText(
    age: RelativeAge,
    locale: Locale,
): String {
    val formatter =
        relativeFormatters.getOrPut(locale) {
            RelativeDateTimeFormatter.getInstance(
                ULocale.forLocale(locale),
                null,
                RelativeDateTimeFormatter.Style.SHORT,
                DisplayContext.CAPITALIZATION_NONE,
            )
        }
    val direction = if (age.isPast) RelativeDateTimeFormatter.Direction.LAST else RelativeDateTimeFormatter.Direction.NEXT
    return formatter.format(abs(age.amount).toDouble(), direction, relativeUnit(age.unit))
}

/** ICU's unit for [unit]. */
public fun relativeUnit(unit: RelativeAge.Field): RelativeDateTimeFormatter.RelativeUnit =
    when (unit) {
        RelativeAge.Field.YEAR -> RelativeDateTimeFormatter.RelativeUnit.YEARS
        RelativeAge.Field.MONTH -> RelativeDateTimeFormatter.RelativeUnit.MONTHS
        RelativeAge.Field.WEEK -> RelativeDateTimeFormatter.RelativeUnit.WEEKS
        RelativeAge.Field.DAY -> RelativeDateTimeFormatter.RelativeUnit.DAYS
        RelativeAge.Field.HOUR -> RelativeDateTimeFormatter.RelativeUnit.HOURS
        RelativeAge.Field.MINUTE -> RelativeDateTimeFormatter.RelativeUnit.MINUTES
        RelativeAge.Field.SECOND -> RelativeDateTimeFormatter.RelativeUnit.SECONDS
    }

/**
 * [abbreviatedRelativeText]'s formatters, one per locale, made once rather than for every row drawn. ICU's formatter is
 * immutable and safe to share between threads (it guards its own number format and break iterator).
 */
private val relativeFormatters = ConcurrentHashMap<Locale, RelativeDateTimeFormatter>()
