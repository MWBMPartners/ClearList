package com.mwbm.clearlist.core.common

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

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
     * Prototypes, built once per everything a format's text depends on (the locale, the currency code and the digits),
     * so a locale or currency change finds another entry. A `NumberFormat` isn't thread-safe, so a prototype is never
     * formatted with or changed once stored: each call formats with its own clone.
     */
    private data class MoneyKey(
        val locale: Locale,
        val code: String,
        val digits: Int,
    )

    private data class AmountKey(
        val locale: Locale,
        val digits: Int,
    )

    private val moneyFormats = ConcurrentHashMap<MoneyKey, NumberFormat>()
    private val amountFormats = ConcurrentHashMap<AmountKey, NumberFormat>()

    private fun moneyFormat(
        locale: Locale,
        code: String,
        fractionDigits: Int,
    ): NumberFormat {
        val prototype = moneyFormats.getOrPut(MoneyKey(locale, code, fractionDigits)) { buildMoney(locale, code, fractionDigits) }
        return prototype.clone() as NumberFormat
    }

    private fun amountFormat(
        locale: Locale,
        fractionDigits: Int,
    ): NumberFormat {
        val prototype = amountFormats.getOrPut(AmountKey(locale, fractionDigits)) { buildAmount(locale, fractionDigits) }
        return prototype.clone() as NumberFormat
    }

    private fun buildMoney(
        locale: Locale,
        code: String,
        fractionDigits: Int,
    ): NumberFormat =
        NumberFormat.getCurrencyInstance(locale).apply {
            currency(code)?.let { currency = it }
            minimumFractionDigits = fractionDigits
            maximumFractionDigits = fractionDigits
            roundingMode = RoundingMode.HALF_EVEN
        }

    private fun buildAmount(
        locale: Locale,
        fractionDigits: Int,
    ): NumberFormat =
        NumberFormat.getInstance(locale).apply {
            minimumFractionDigits = fractionDigits
            maximumFractionDigits = fractionDigits
            roundingMode = RoundingMode.HALF_EVEN
            isGroupingUsed = true
        }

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

    /**
     * [value] as currency with a fixed number of fraction digits: the amount written with the locale's own decimal and
     * grouping separators, as its numbers are (and as typed amounts are read, [parseInput]), between the currency
     * format's prefix and suffix for the sign. ART's money symbols for English with a European region (en-DE, en-FR,
     * en-NL) keep English's ".", so its currency format wrote £57.82 on a German phone, whose numbers read "1.234,5"
     * and where iOS writes 57,82 £ (M14b device check); the JDK, like iOS, uses the region's.
     */
    public fun string(
        value: Double,
        fractionDigits: Int,
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        val money = moneyFormat(locale, code, fractionDigits)
        if (money !is DecimalFormat || !value.isFinite()) return money.format(asWritten(value))
        val amount = amountFormat(locale, fractionDigits)
        val negative = value < 0.0 || (value == 0.0 && 1.0 / value < 0.0)
        val body = amount.format(asWritten(abs(value)))
        return if (negative) money.negativePrefix + body + money.negativeSuffix else money.positivePrefix + body + money.positiveSuffix
    }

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
