package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import java.text.Normalizer
import java.util.Currency
import java.util.Locale

/**
 * Settings ▸ Currency's choices as plain data (iOS `CurrencyCatalog`, ViewsCurrencyPickerView.swift:13-49): the common
 * currencies first, in iOS's order, then every other currency by its name in the person's language.
 */
public object CurrencyCatalog {
    public data class Entry(
        val code: String,
        val name: String,
    )

    /** The picker's two sections. */
    public data class Entries(
        val common: List<Entry>,
        val others: List<Entry>,
    ) {
        /** Both, as a search looks through them. */
        val all: List<Entry> get() = common + others
    }

    /** iOS `commonCodes`, in its order. */
    public val COMMON_CODES: List<String> =
        listOf("GBP", "EUR", "USD", "CAD", "AUD", "NZD", "JPY", "CHF", "SEK", "NOK", "DKK", "INR", "ZAR")

    /**
     * The currencies iOS lists (`Locale.commonISOCurrencyCodes`, ICU's current, non-deprecated ISO 4217 codes), as
     * iOS 26 and macOS 26 return them. Java has no such list: its `Currency.getAvailableCurrencies()` also holds
     * withdrawn currencies (the franc, the mark, the peseta…), so the codes are kept here and only their names come
     * from the platform.
     */
    public val ISO_CODES: List<String> =
        (
            "AED AFN ALL AMD ANG AOA ARS AUD AWG AZN BAM BBD BDT BGN BHD BIF BMD BND BOB BRL BSD BTN BWP BYN BZD CAD CDF " +
                "CHF CLP CNY COP CRC CUC CUP CVE CZK DJF DKK DOP DZD EGP ERN ETB EUR FJD FKP GBP GEL GHS GIP GMD GNF GTQ " +
                "GYD HKD HNL HRK HTG HUF IDR ILS INR IQD IRR ISK JMD JOD JPY KES KGS KHR KMF KPW KRW KWD KYD KZT LAK LBP " +
                "LKR LRD LSL LYD MAD MDL MGA MKD MMK MNT MOP MRU MUR MVR MWK MXN MYR MZN NAD NGN NIO NOK NPR NZD OMR PAB " +
                "PEN PGK PHP PKR PLN PYG QAR RON RSD RUB RWF SAR SBD SCR SDG SEK SGD SHP SLE SLL SOS SRD SSP STN SYP SZL " +
                "THB TJS TMT TND TOP TRY TTD TWD TZS UAH UGX USD UYU UZS VEF VES VND VUV WST XAF XCD XCG XOF XPF YER ZAR " +
                "ZMW ZWG"
        ).split(' ')

    /**
     * The common currencies in [COMMON_CODES] order, then every other one by its name in [locale] (iOS
     * `entries(locale:)`). A code the platform can't name is shown as itself, as iOS does.
     */
    public fun entries(locale: Locale = Locale.getDefault()): Entries {
        fun entry(code: String) = Entry(code, name(code, locale))
        val order = LocalizedStandardOrder(locale)
        val others = (ISO_CODES - COMMON_CODES.toSet()).map(::entry).sortedWith { a, b -> order.compare(a.name, b.name) }
        return Entries(COMMON_CODES.map(::entry), others)
    }

    /**
     * The entries whose name or code contains [query], ignoring case and accents (iOS `localizedStandardContains`:
     * "sao" finds São Tomé & Príncipe Dobra, "colon" the Costa Rican Colón); all of them when the query is blank.
     */
    public fun matching(
        query: String,
        entries: List<Entry>,
    ): List<Entry> {
        val trimmed = query.trim { it.isWhitespace() }
        if (trimmed.isEmpty()) return entries
        val folded = fold(trimmed)
        return entries.filter { fold(it.name).contains(folded) || fold(it.code).contains(folded) }
    }

    /** The Settings row's value, "£ GBP"; just the code when it is its own symbol ("CHF"). */
    public fun summary(
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        val symbol = CurrencyFormat.symbol(code, locale)
        return if (symbol == code) code else "$symbol $code"
    }

    /** The currency's name in [locale], or the code when the platform doesn't know it. */
    public fun name(
        code: String,
        locale: Locale = Locale.getDefault(),
    ): String =
        try {
            Currency.getInstance(code).getDisplayName(locale)
        } catch (_: IllegalArgumentException) {
            code
        }

    /** Case and accents dropped: "SÃO" is "sao", "Straße" is "strasse". Letters that aren't an accented form stay ("ł"). */
    private fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text.uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return buildString(decomposed.length) {
            for (ch in decomposed) if (!ch.isMark()) append(ch)
        }
    }

    private fun Char.isMark(): Boolean =
        when (Character.getType(this).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
            else -> false
        }
}
