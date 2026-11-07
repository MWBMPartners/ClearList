package com.mwbm.clearlist.core.common

import java.util.Locale

/**
 * Integer amounts in a currency's minor unit (pence, cents, yen), as link previews carry prices (iOS `MinorUnits`,
 * UtilitiesCurrency.swift:114-140). The digits come from ISO 4217's table, the same on iOS, Android and the server
 * (`parse.ts`), not the JDK's or CLDR's ([CurrencyFormat.fractionDigits]): ISO gives IQD 3 where CLDR gives 0, for
 * example.
 */
public object MinorUnits {
    private val none =
        setOf("BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF")
    private val three = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")
    private val four = setOf("CLF", "UYW")

    /** The ISO 4217 exponent: the number of minor-unit digits (GBP 2, JPY 0, KWD 3, CLF 4); UtilitiesCurrency.swift:125-131. */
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
     * [minor] minor units of [code] as currency text in [locale], with the code's ISO digits, through
     * [CurrencyFormat.string] as iOS goes through `CurrencyFormat.string` (UtilitiesCurrency.swift:135-139). The words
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
