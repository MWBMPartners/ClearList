package com.mwbm.clearlist.core.common

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Locale-aware currency formatting and input parsing (iOS `CurrencyFormat`,
 * `UtilitiesCurrency.swift`). The active ISO 4217 code is a setting
 * (`clearlist.currencyCode`, default [DEFAULT_CODE]); callers pass it in.
 */
public object CurrencyFormat {
    public const val DEFAULT_CODE: String = "GBP"
    public const val SETTINGS_KEY: String = "clearlist.currencyCode"

    private val symbols = ConcurrentHashMap<String, String>()
    private val digits = ConcurrentHashMap<String, Int>()

    /**
     * Decimal-pad input has no grouping separators. Accept the locale's decimal
     * separator and plain-dot decimals from existing drafts, without silently
     * dropping punctuation or accepting a numeric prefix of invalid text.
     */
    public fun parseInput(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): Double? {
        var input = text.trim()
        val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        if (separator != '.' && input.contains(separator)) {
            if (input.contains('.')) return null
            input = input.replace(separator, '.')
        }
        if (input.isEmpty() || !input.all { it in "0123456789.+-" }) return null
        val value = input.toDoubleOrNull() ?: return null
        return value.takeIf { minorUnits(it) != null }
    }

    /**
     * Whole minor units (pennies) for [value], rounded half away from zero like
     * Swift's `rounded()`, or null when it isn't finite or doesn't fit in 64 bits.
     */
    public fun minorUnits(value: Double): Long? {
        if (!value.isFinite()) return null
        val scaled = value * 100
        if (!scaled.isFinite()) return null
        return try {
            BigDecimal(scaled).setScale(0, RoundingMode.HALF_UP).longValueExact()
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** The bare symbol ("£", "€", "US$") for input prefixes. */
    public fun symbol(
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String =
        symbols.getOrPut("$code|${locale.toLanguageTag()}") {
            currency(code)?.getSymbol(locale) ?: code
        }

    /** The SF Symbol for budget controls in [code] (iOS `CurrencyFormat.symbolName`, UtilitiesCurrency.swift:93-102); append ".fill" for a set budget. */
    public fun symbolName(code: String): String =
        when (code) {
            "GBP" -> "sterlingsign.circle"
            "EUR" -> "eurosign.circle"
            "JPY", "CNY" -> "yensign.circle"
            "INR" -> "indianrupeesign.circle"
            "USD", "CAD", "AUD", "NZD" -> "dollarsign.circle"
            else -> "banknote"
        }

    /** The currency's usual number of minor-unit digits (GBP 2, JPY 0, BHD 3), within 0…4. */
    public fun fractionDigits(code: String): Int = digits.getOrPut(code) { (currency(code)?.defaultFractionDigits ?: 2).coerceIn(0, 4) }

    /** [value] as currency with a fixed number of fraction digits. */
    public fun string(
        value: Double,
        fractionDigits: Int,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String =
        NumberFormat
            .getCurrencyInstance(locale)
            .apply {
                currency(code)?.let { currency = it }
                minimumFractionDigits = fractionDigits
                maximumFractionDigits = fractionDigits
                roundingMode = RoundingMode.HALF_EVEN
            }.format(asWritten(value))

    /** "£1.50", "¥150": the currency's usual decimals (iOS `asCurrency`). */
    public fun asCurrency(
        value: Double,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String = string(value, fractionDigits(code), code, locale)

    /** "£42": no decimals (iOS `asCurrencyWhole`). */
    public fun asCurrencyWhole(
        value: Double,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String = string(value, 0, code, locale)

    /**
     * Sum of amounts in exact minor units (iOS `moneySum`). Malformed or
     * unrepresentable stored prices are skipped so one bad value can't break a
     * list's total; refunds stay signed and the total never overflows.
     */
    public fun sum(amounts: Iterable<Double>): Double =
        amounts
            .fold(BigDecimal.ZERO) { total, value -> minorUnits(value)?.let { total + BigDecimal.valueOf(it) } ?: total }
            .movePointLeft(2)
            .toDouble()

    private fun currency(code: String): Currency? =
        try {
            Currency.getInstance(code)
        } catch (_: IllegalArgumentException) {
            null
        }
}

/**
 * [value] as the decimal it's written as (its shortest form, `Double.toString`), for a NumberFormat to round. ICU,
 * which formats numbers on Android and on iOS, rounds that decimal, so 2.675 shows "2.68"; the JDK's DecimalFormat
 * would round the binary value 2.67499… to "2.67". A BigDecimal reads the same on both. Zero (whose sign a
 * BigDecimal drops) and non-finite values stay doubles.
 */
internal fun asWritten(value: Double): Number = if (value.isFinite() && value != 0.0) BigDecimal(value.toString()) else value
