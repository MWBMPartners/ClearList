package com.mwbm.clearlist.core.featureslogic

import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Bill text that isn't a translated string (holiday plan M7, docs/plans/designs/M7-bills.md §2.6): how much of a line
 * someone had, as a fraction. A port of iOS `BillText` (UtilitiesBillText.swift:13-43).
 */
public object BillText {
    /** The single-character fractions, keyed by reduced denominator and numerator. */
    private val glyphs: Map<Long, Map<Long, String>> =
        mapOf(
            2L to mapOf(1L to "½"),
            3L to mapOf(1L to "⅓", 2L to "⅔"),
            4L to mapOf(1L to "¼", 3L to "¾"),
            5L to mapOf(1L to "⅕", 2L to "⅖", 3L to "⅗", 4L to "⅘"),
            6L to mapOf(1L to "⅙", 5L to "⅚"),
            8L to mapOf(1L to "⅛", 3L to "⅜", 5L to "⅝", 7L to "⅞"),
        )

    /**
     * [parts] as units of a line: "1", "½", "1½", "1/7", else the decimal to 2 places ("0.06"), rounded half up in integers,
     * with [locale]'s decimal mark ([DecimalFormatSymbols], the same on the JDK and ART for the pinned locales) and ASCII
     * digits like the whole numbers beside it. Negative parts read as 0.
     */
    public fun units(
        parts: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val unit = BillMath.PARTS_PER_UNIT
        val counted = maxOf(0L, parts)
        val whole = counted / unit
        val rest = counted % unit
        if (rest == 0L) return "$whole"
        val divisor = gcd(rest, unit)
        val (numerator, denominator) = rest / divisor to unit / divisor
        glyphs[denominator]?.get(numerator)?.let { return (if (whole > 0) "$whole" else "") + it }
        if (denominator <= 16) return (if (whole > 0) "$whole " else "") + "$numerator/$denominator"
        val hundredths = (counted * 200 + unit) / (2 * unit)
        val cents = hundredths % 100
        return "${hundredths / 100}${DecimalFormatSymbols.getInstance(locale).decimalSeparator}${if (cents < 10) "0" else ""}$cents"
    }

    private tailrec fun gcd(
        a: Long,
        b: Long,
    ): Long = if (b == 0L) a else gcd(b, a % b)
}
