package com.mwbm.clearlist.core.featureslogic

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.BreakIterator
import java.text.Normalizer
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

/**
 * How the Analytics and Receipts screens write their numbers and names, the two ways iOS does: `String(format:)`
 * (C's printf: never localised, the exact binary value rounded half to even) and SwiftUI's `Text("\(v, specifier:)")`
 * (localised, with grouping: "1,000 kcal").
 */
public object AnalyticsText {
    /** Swift `String(format: "%.Nf", value)`: "1235", "2.0"; no grouping in any locale. */
    public fun fixed(
        value: Double,
        digits: Int,
    ): String = CsvExport.printf(value, digits)

    /**
     * SwiftUI `Text("\(value, specifier: "%.0f")")` (the nutrition figures): rounded as printf rounds, then written
     * in [locale] with its grouping, "1,000" in English. A value that isn't finite is written as printf writes it.
     */
    public fun grouped(
        value: Double,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!value.isFinite()) return fixed(value, 0)
        val rounded = BigDecimal(value).setScale(0, RoundingMode.HALF_EVEN)
        return NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = true }.format(rounded)
    }

    /**
     * This Month's change against last month to date (ViewsAnalyticsView.swift:445-447): the size of the move in
     * whole percent, capped so a tiny baseline can't show "39900%".
     */
    public fun changePercent(percent: Double): String = if (abs(percent) >= 1000) "999%+" else "${fixed(abs(percent), 0)}%"

    /** This month against the same point last month, in percent; 0 without anything last month (:426). */
    public fun monthChange(overview: Analytics.Overview): Double {
        val last = overview.lastMonthToDateTotal
        return if (last > 0) (overview.monthTotal - last) / last * 100 else 0.0
    }

    /**
     * Shopping Frequency's "· Every Nd" (:1474-1476): the average gap in whole days, cut toward zero as Swift's
     * `Int(days)` does, only when it's finite and between 0 and 100 years.
     */
    public fun everyDays(days: Double?): Int? = days?.takeIf { it.isFinite() && it > 0 && it < 36_500 }?.toInt()

    /** Swift `String.prefix(n)`: the first [count] user-perceived characters (the leaderboard cards show 12). */
    public fun prefix(
        text: String,
        count: Int,
    ): String {
        val clusters = BreakIterator.getCharacterInstance().apply { setText(text) }
        var end = clusters.first()
        repeat(count) {
            val next = clusters.next()
            if (next == BreakIterator.DONE) return text
            end = next
        }
        return text.substring(0, end)
    }

    /**
     * Foundation's `String.capitalized` (CFStringCapitalize), as the product rows show names: a cased letter is
     * upper-cased (title-cased) unless the last cased-or-not character before it was cased, and lower-cased if it
     * was. Digits, spaces and symbols aren't cased, so "wholemeal bread 800g" is "Wholemeal Bread 800G" and
     * "1kg" is "1Kg", as on iOS; case-ignorable characters (an apostrophe, a full stop, combining marks) are skipped,
     * so "don't" stays "Don't". Case mapping is the locale-independent one.
     */
    public fun capitalized(text: String): String {
        val out = StringBuilder(text.length)
        var lastCased = false
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            index += Character.charCount(point)
            if (isCaseIgnorable(point)) {
                out.appendCodePoint(point)
                continue
            }
            when {
                lastCased -> out.append(String(Character.toChars(point)).lowercase(Locale.ROOT))
                else -> out.appendCodePoint(Character.toTitleCase(point))
            }
            lastCased = isCased(point)
        }
        return out.toString()
    }

    /** Unicode's Cased property: upper, lower or title case. */
    private fun isCased(point: Int): Boolean = Character.isUpperCase(point) || Character.isLowerCase(point) || Character.isTitleCase(point)

    /** Unicode's Case_Ignorable: marks, format characters, modifiers, and the word-internal punctuation of UAX #29. */
    private fun isCaseIgnorable(point: Int): Boolean {
        when (Character.getType(point).toByte()) {
            Character.NON_SPACING_MARK,
            Character.ENCLOSING_MARK,
            Character.FORMAT,
            Character.MODIFIER_LETTER,
            Character.MODIFIER_SYMBOL,
            -> return true
        }
        return point in WORD_INTERNAL_PUNCTUATION
    }

    /** Word_Break MidLetter, MidNumLet and Single_Quote: apostrophes, full stops, colons, middle dots. */
    private val WORD_INTERNAL_PUNCTUATION =
        setOf(
            0x0027,
            0x002E,
            0x003A,
            0x00B7,
            0x0387,
            0x055F,
            0x05F4,
            0x2018,
            0x2019,
            0x2024,
            0x2027,
            0xFE13,
            0xFE52,
            0xFE55,
            0xFF07,
            0xFF0E,
            0xFF1A,
        )

    /**
     * iOS's `.lowercased().contains(query)` for search: both sides lower-cased without a locale and composed (NFC),
     * so "café" typed one way finds it stored the other.
     */
    public fun containsFolded(
        text: String,
        loweredQuery: String,
    ): Boolean = fold(text).contains(loweredQuery)

    /** [text] lower-cased without a locale and composed, as [containsFolded] compares it. */
    public fun fold(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFC)
}
