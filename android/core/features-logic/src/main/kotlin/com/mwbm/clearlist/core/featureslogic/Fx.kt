package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.MinorUnits
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

// Exchange rates for display (holiday plan M8, docs/plans/designs/M8-balances.md §2.5): the ECB's daily reference rates from
// the `fx` function as integer micro-units per euro, and conversion between currencies' minor units with integer
// half-away-from-zero rounding, so both platforms show the same pennies. A port of iOS's UtilitiesFx.swift, with BigInteger
// where it uses Int128.

/**
 * One day's rates: micro-units of each currency per euro ("0.83595" → 835,950). iOS `FxTable` (UtilitiesFx.swift:13-65).
 */
public data class FxTable(
    /** The rates' day, "yyyy-MM-dd". */
    val date: String,
    /** Micro-units per euro, by ISO 4217 code; `EUR` is always 1,000,000. */
    val micros: Map<String, Long>,
) {
    /** Whether [code] has a rate. */
    public fun has(code: String): Boolean = micros[code] != null

    public companion object {
        /**
         * A table from the `fx` reply's `date` and `rates` (decimal strings). Malformed entries are dropped; null when the
         * date isn't a real "yyyy-MM-dd" day, or no rate other than the euro's is left.
         */
        public fun parse(
            date: String?,
            rates: Map<String, String>?,
        ): FxTable? {
            if (date == null || BillDraft.validDate(date) == null || rates == null) return null
            val micros = HashMap<String, Long>()
            for ((code, rate) in rates) {
                if (code == "EUR" || !isCode(code)) continue
                micros(rate)?.let { micros[code] = it }
            }
            if (micros.isEmpty()) return null
            micros["EUR"] = 1_000_000L
            return FxTable(date, micros)
        }

        /**
         * [parse] over a JSON object with "date" and "rates" (the reply, or the disk cache). Only string rates are read
         * (numbers would go through a Double), as iOS's `compactMapValues { $0 as? String }`.
         */
        public fun parse(json: String): FxTable? {
            val root =
                try {
                    Json.parseToJsonElement(json) as? JsonObject
                } catch (_: SerializationException) {
                    null
                } ?: return null
            val rates = root["rates"] as? JsonObject ?: return null
            val date = (root["date"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val strings =
                rates.mapNotNull { (code, value) ->
                    (value as? JsonPrimitive)?.takeIf { it.isString }?.let { code to it.content }
                }
            return parse(date, strings.toMap())
        }

        /**
         * A rate string as micro-units: `^[0-9]{1,9}(\.[0-9]{1,6})?$`, checked character by character (no regex), and > 0;
         * whole × 10⁶ + the decimals padded to 6 ("20225.76" → 20,225,760,000).
         */
        public fun micros(rate: String): Long? {
            val dot = rate.indexOf('.')
            val whole = if (dot < 0) rate else rate.substring(0, dot)
            val fraction = if (dot < 0) null else rate.substring(dot + 1)
            if (whole.length !in 1..9 || !whole.all(::isDigit)) return null
            if (fraction != null && (fraction.length !in 1..6 || !fraction.all(::isDigit))) return null
            var value = 0L
            for (digit in whole) value = value * 10 + (digit - '0')
            var decimals = 0L
            val digits = fraction.orEmpty()
            for (index in 0 until 6) decimals = decimals * 10 + (if (index < digits.length) (digits[index] - '0').toLong() else 0L)
            val micros = value * 1_000_000 + decimals
            return if (micros > 0) micros else null
        }

        private fun isDigit(char: Char): Boolean = char in '0'..'9'

        private fun isCode(code: String): Boolean = code.length == 3 && code.all { it in 'A'..'Z' }
    }
}

/** Converted amounts and the total of them (§2.5, D10; iOS `FxTotal`). */
public data class FxTotal(
    /** Σ of [converted]; null when the home currency itself has no rate (nothing converts), or the sum is past a Long. */
    val total: Long?,
    /** The currencies left out for want of a rate, ascending (`[home]` when home has none). */
    val missing: List<String>,
    /** Each currency's amount in the home currency, rounded on its own. */
    val converted: Map<String, Long>,
)

/** iOS `FxMath` (UtilitiesFx.swift:77-116). */
public object FxMath {
    /**
     * [minor] of [from] in [to]'s minor units: m × micros[to] × 10^exp(to) ÷ (micros[from] × 10^exp(from)), rounded half away
     * from zero, in BigInteger. Null when a rate is missing or the result doesn't fit a Long.
     */
    public fun convert(
        minor: Long,
        from: String,
        to: String,
        table: FxTable,
    ): Long? {
        if (from == to) return minor
        val rateFrom = table.micros[from] ?: return null
        val rateTo = table.micros[to] ?: return null
        val numerator = BigInteger.valueOf(minor).abs() * BigInteger.valueOf(rateTo) * power(MinorUnits.exponent(to))
        val denominator = BigInteger.valueOf(rateFrom) * power(MinorUnits.exponent(from))
        val (quotient, remainder) = numerator.divideAndRemainder(denominator).let { it[0] to it[1] }
        val rounded = if (remainder.shiftLeft(1) >= denominator) quotient + BigInteger.ONE else quotient
        if (rounded > LONG_MAX) return null
        return if (minor < 0) -rounded.toLong() else rounded.toLong()
    }

    /**
     * Each currency's amount converted to [home] and rounded on its own, then summed, so the figures shown beside each
     * currency add up to the total shown. Currencies without a rate are left out and listed. The sum runs in code order
     * (iOS's runs in its dictionary's order); one past a Long shows no total rather than a wrong one.
     */
    public fun total(
        amounts: Map<String, Long>,
        home: String,
        table: FxTable,
    ): FxTotal {
        if (!table.has(home)) return FxTotal(null, listOf(home), emptyMap())
        val converted = LinkedHashMap<String, Long>()
        val missing = mutableListOf<String>()
        var total: Long? = 0L
        for (code in amounts.keys.sortedWith(PartyKey.ORDER)) {
            val value = convert(amounts.getValue(code), code, home, table)
            if (value == null) {
                missing += code
                continue
            }
            converted[code] = value
            total =
                total?.let { sum ->
                    try {
                        Math.addExact(sum, value)
                    } catch (_: ArithmeticException) {
                        null
                    }
                }
        }
        return FxTotal(total, missing.sortedWith(PartyKey.ORDER), converted)
    }

    private val LONG_MAX: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)

    private fun power(exponent: Int): BigInteger = BigInteger.TEN.pow(maxOf(0, exponent))
}
