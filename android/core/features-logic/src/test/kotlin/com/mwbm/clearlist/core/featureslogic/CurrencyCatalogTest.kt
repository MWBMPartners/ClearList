package com.mwbm.clearlist.core.featureslogic

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Settings ▸ Currency's choices (iOS `CurrencyCatalog`, ViewsCurrencyPickerView.swift:13-49). The expectations were
 * read from Foundation on macOS 26 in en_GB (`swift`: `Locale.commonISOCurrencyCodes`, `localizedString(forCurrencyCode:)`,
 * `localizedStandardCompare`, `localizedStandardContains`, the currency symbol), as iOS shows them. Only names every
 * platform's CLDR agrees on are pinned: the newest currencies (the Caribbean guilder, Zimbabwe gold) are named a little
 * differently by each.
 */
class CurrencyCatalogTest {
    private val uk = Locale.UK
    private val catalog = CurrencyCatalog.entries(uk)

    private fun codes(query: String): List<String> = CurrencyCatalog.matching(query, catalog.all).map { it.code }

    @Test
    fun `the list is iOS's 159 current currencies, each once`() {
        assertEquals(159, CurrencyCatalog.ISO_CODES.size)
        assertEquals(CurrencyCatalog.ISO_CODES.sorted(), CurrencyCatalog.ISO_CODES)
        assertEquals(
            159,
            catalog.all
                .map { it.code }
                .toSet()
                .size,
        )
        assertEquals(CurrencyCatalog.ISO_CODES.toSet(), catalog.all.map { it.code }.toSet())
        assertTrue(CurrencyCatalog.ISO_CODES.containsAll(CurrencyCatalog.COMMON_CODES))
    }

    @Test
    fun `the common currencies come first, in iOS's order, with their names`() {
        assertEquals(
            listOf(
                "GBP" to "British Pound",
                "EUR" to "Euro",
                "USD" to "US Dollar",
                "CAD" to "Canadian Dollar",
                "AUD" to "Australian Dollar",
                "NZD" to "New Zealand Dollar",
                "JPY" to "Japanese Yen",
                "CHF" to "Swiss Franc",
                "SEK" to "Swedish Krona",
                "NOK" to "Norwegian Krone",
                "DKK" to "Danish Krone",
                "INR" to "Indian Rupee",
                "ZAR" to "South African Rand",
            ),
            catalog.common.map { it.code to it.name },
        )
        assertEquals(146, catalog.others.size)
    }

    @Test
    fun `the rest go by name, case ignored and accents after the letter`() {
        assertEquals(
            listOf("AFN", "ALL", "DZD", "AOA", "ARS", "AMD", "AWG", "AZN", "BSD", "BHD", "BDT", "BBD"),
            catalog.others.take(12).map { it.code },
        )
        assertEquals("Afghan Afghani", catalog.others.first().name)
        // "Central African CFA Franc", "CFP Franc", "Chilean Peso": capitals don't sort first.
        assertInOrder("XAF", "XPF", "CLP", "CNY")
        // "Samoan Tala", "São Tomé & Príncipe Dobra", "Saudi Riyal": the accented a sorts as an a.
        assertInOrder("WST", "STN", "SAR", "RSD")
        assertInOrder("CRC", "HRK", "CUC", "CUP")
        assertEquals("ZMW", catalog.others[catalog.others.size - 2].code)
    }

    private fun assertInOrder(vararg codes: String) {
        val order = catalog.others.map { it.code }
        val positions = codes.map { order.indexOf(it) }
        assertTrue(positions.all { it >= 0 } && positions == positions.sorted(), "${codes.toList()} at $positions")
    }

    @Test
    fun `a search matches names and codes, ignoring case and accents, in the list's order`() {
        assertEquals(listOf("JPY"), codes("yen"))
        assertEquals(listOf("STN"), codes("sao"))
        assertEquals(listOf("STN"), codes("SÃO"))
        assertEquals(listOf("GBP"), codes("gbp"))
        assertEquals(listOf("EUR"), codes("  euro  "))
        assertEquals(listOf("CRC"), codes("colon"))
        assertEquals(listOf("GBP", "EGP", "FKP", "GIP", "LBP", "SSP", "SHP", "SDG", "SYP"), codes("pound"))
        assertEquals(listOf("SEK", "NOK", "DKK", "ISK", "PKR", "KRW", "LKR", "UAH"), codes("kr"))
        assertEquals(listOf("BYN", "RUB"), codes("rouble"))
        assertEquals(listOf("PLN", "SZL"), codes("zl"))
        // ł is a letter of its own, not an accented l.
        assertEquals(emptyList(), codes("zł"))
        assertEquals(emptyList(), codes("xx"))
    }

    @Test
    fun `a blank search shows everything`() {
        assertEquals(catalog.all, CurrencyCatalog.matching("", catalog.all))
        assertEquals(catalog.all, CurrencyCatalog.matching(" \n", catalog.all))
    }

    @Test
    fun `the Settings row shows the symbol and the code, or the code alone when it is its own symbol`() {
        assertEquals("£ GBP", CurrencyCatalog.summary("GBP", uk))
        assertEquals("US$ USD", CurrencyCatalog.summary("USD", uk))
        assertEquals("€ EUR", CurrencyCatalog.summary("EUR", uk))
        assertEquals("JP¥ JPY", CurrencyCatalog.summary("JPY", uk))
        assertEquals("₹ INR", CurrencyCatalog.summary("INR", uk))
        assertEquals("CHF", CurrencyCatalog.summary("CHF", uk))
        assertEquals("ZAR", CurrencyCatalog.summary("ZAR", uk))
        assertEquals("SEK", CurrencyCatalog.summary("SEK", uk))
    }

    @Test
    fun `a code the platform can't name is shown as itself`() {
        assertEquals("XYZ", CurrencyCatalog.name("XYZ", uk))
        assertEquals("XYZ", CurrencyCatalog.summary("XYZ", uk))
    }
}
