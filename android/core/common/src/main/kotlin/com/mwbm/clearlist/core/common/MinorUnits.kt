package com.mwbm.clearlist.core.common

import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Integer amounts in a currency's minor unit (pence, cents, yen), as link previews carry prices (iOS `MinorUnits`,
 * UtilitiesCurrency.swift:114-141). The digits come from ISO 4217's table, the same on iOS, Android and the server
 * (`parse.ts`), not the JDK's or CLDR's ([CurrencyFormat.fractionDigits]): ISO gives IQD 3 where CLDR gives 0, for
 * example.
 */
public object MinorUnits {
    private val none =
        setOf("BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF")
    private val three = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")
    private val four = setOf("CLF", "UYW")

    /** The ISO 4217 exponent: the number of minor-unit digits (GBP 2, JPY 0, KWD 3, CLF 4); UtilitiesCurrency.swift `exponent`. */
    public fun exponent(code: String): Int {
        val upper = SwiftText.uppercased(code)
        return when (upper) {
            in none -> 0
            in three -> 3
            in four -> 4
            else -> 2
        }
    }

    /**
     * [text] as minor units of [code], or null when it isn't an amount: a bill's typed amounts (holiday plan M7; iOS
     * `MinorUnits.parse`, UtilitiesBillMath.swift:560-610). A plan's cost refuses extra decimals instead
     * (`MinorUnitsText.parseExact` in `:core:features-logic`).
     *
     * - The decimal mark is [locale]'s. Where that isn't ".", a "." is read as the decimal mark too, when the locale's mark
     *   isn't in the text and "." isn't the locale's grouping separator (plain-dot drafts).
     * - The locale's grouping separator is accepted in the whole part, in groups of three ("1,500"); spaces (U+0020,
     *   U+00A0, U+202F) count as one where the locale groups with a space.
     * - Only ASCII digits; no sign, symbol or exponent. Extra decimals round half up, and the result is clamped to
     *   0…[ServerBounds.BILL_MAX_MINOR], as the editor clamps. Digit by digit, never through a Double.
     *
     * The separators are [DecimalFormatSymbols]' (the JDK's and ART's CLDR data); [MinorUnitsTest] pins en-GB, de-DE and
     * fr-FR on both.
     */
    public fun parse(
        text: String,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): Long? = parseChecked(text, code, locale)?.minor

    /** An amount read by [parseChecked]: [minor], and whether what was typed was past [ServerBounds.BILL_MAX_MINOR]. */
    public data class Checked(
        val minor: Long,
        val clamped: Boolean,
    )

    /** [parse], and whether the amount typed was past the bound and so was clamped to it (iOS `parseChecked`, UtilitiesBillMath.swift:574-615). */
    @Suppress("ReturnCount")
    public fun parseChecked(
        text: String,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): Checked? {
        val input = SwiftText.trimmed(text)
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val decimal = symbols.decimalSeparator
        val grouping: Char? = symbols.groupingSeparator.takeIf { it != decimal }

        fun isGrouping(char: Char): Boolean {
            grouping ?: return false
            return char == grouping || (grouping in SPACES && char in SPACES)
        }
        var mark = decimal
        if (decimal != '.' && decimal !in input && grouping != '.') mark = '.'

        val pieces = input.split(mark)
        if (input.isEmpty() || pieces.size > 2) return null
        val whole = pieces[0]
        val fraction = if (pieces.size == 2) pieces[1] else ""
        if (!fraction.all(::isAsciiDigit)) return null
        val groups = splitWhere(whole, ::isGrouping)
        if (!groups.all { group -> group.all(::isAsciiDigit) }) return null
        if (groups.size > 1 && (groups[0].length !in 1..3 || groups.drop(1).any { it.length != 3 })) return null
        val digits = groups.joinToString("")
        if (digits.isEmpty() && fraction.isEmpty()) return null

        // Whole × 10^e + the first e decimals, half up on the next; at most 10⁹.
        val places = exponent(code)
        var minor = 0L
        for (digit in digits.trimStart('0') + fraction.take(places)) {
            minor = minor * 10 + (digit - '0')
            if (minor > ServerBounds.BILL_MAX_MINOR) return Checked(ServerBounds.BILL_MAX_MINOR, true)
        }
        repeat(maxOf(0, places - fraction.length)) {
            minor *= 10
            if (minor > ServerBounds.BILL_MAX_MINOR) return Checked(ServerBounds.BILL_MAX_MINOR, true)
        }
        if (fraction.length > places && fraction[places] >= '5') minor += 1
        return Checked(minOf(minor, ServerBounds.BILL_MAX_MINOR), minor > ServerBounds.BILL_MAX_MINOR)
    }

    private val SPACES = setOf(' ', ' ', ' ')

    private fun isAsciiDigit(char: Char): Boolean = char in '0'..'9'

    /** Swift `split(omittingEmptySubsequences: false, whereSeparator:)`: every piece, empty ones included. */
    private fun splitWhere(
        text: String,
        separator: (Char) -> Boolean,
    ): List<String> {
        val pieces = mutableListOf<String>()
        var start = 0
        for (index in text.indices) {
            if (separator(text[index])) {
                pieces += text.substring(start, index)
                start = index + 1
            }
        }
        pieces += text.substring(start)
        return pieces
    }

    /**
     * [minor] minor units of [code] as currency text in [locale], with the code's ISO digits, through
     * [CurrencyFormat.string] as iOS goes through `CurrencyFormat.string` (UtilitiesCurrency.swift:136-140). The words
     * are the platform's: Android writes "£239.00", "JP¥1,500" (en-GB) and "KWD1.234", where iOS writes "KWD 1.234"
     * (its formatter spaces a letter code from the digits).
     */
    public fun text(
        minor: Long,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        val digits = exponent(code)
        val value = minor.toDouble() / Math.pow(10.0, digits.toDouble())
        return CurrencyFormat.string(value, digits, code, locale)
    }
}
