package com.mwbm.clearlist.core.common

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS CurrencyFormattingTests, CurrencyInputTests, NumericCrashSafetyTests and the moneySum checks. */
class CurrencyFormatTest {
    private val uk = Locale.UK
    private val germany = Locale.GERMANY

    private fun gbp(
        value: Double,
        fractionDigits: Int = 2,
    ) = CurrencyFormat.string(value, fractionDigits, "GBP", uk)

    @Test
    fun `gbp uses the pound symbol and two decimals`() {
        assertEquals("£1.50", gbp(1.5))
        assertEquals("£42", gbp(42.0, 0))
        assertEquals("£1,234.50", gbp(1234.5))
        assertTrue(gbp(-3.20).contains("£") && gbp(-3.20).contains("3.20"))
    }

    /**
     * ICU, which formats on Android and iOS, rounds the number as written: 2.675 is a tie, so half-even gives 2.68.
     * The JDK's own formatter would round the binary value 2.67499… down to 2.67 (`:compat:device` runs this on ART).
     */
    @Test
    fun `a tie rounds on the amount as written, as ICU does on Android and iOS`() {
        assertEquals("£2.68", gbp(2.675))
        assertEquals("-£2.68", gbp(-2.675))
        assertEquals("£1.02", gbp(1.015))
        // Exact ties round to even, and amounts that aren't ties as usual.
        assertEquals("£0.12", gbp(0.125))
        assertEquals("£2", gbp(2.5, 0))
        assertEquals("£1.00", gbp(1.004999))
        assertEquals("1,02\u00A0€", CurrencyFormat.string(1.015, 2, "EUR", germany))
        assertEquals("£0.00", gbp(0.0))
    }

    @Test
    fun `the currency's usual decimals and locale separators are used`() {
        assertEquals(2, CurrencyFormat.fractionDigits("GBP"))
        assertEquals(0, CurrencyFormat.fractionDigits("JPY"))
        assertEquals(3, CurrencyFormat.fractionDigits("BHD"))
        assertEquals(CurrencyFormat.string(1.5, 2, "GBP", uk), CurrencyFormat.asCurrency(1.5, "GBP", uk))
        assertEquals(CurrencyFormat.string(42.0, 0, "GBP", uk), CurrencyFormat.asCurrencyWhole(42.0, "GBP", uk))
        val euros = CurrencyFormat.string(1.5, 2, "EUR", germany)
        assertTrue(euros.contains("1,50") && euros.contains("€"), euros)
        assertFalse(CurrencyFormat.asCurrency(150.0, "JPY", uk).contains("."))
    }

    /** iOS Cycle2ListDetailTests symbol checks. */
    @Test
    fun `symbols come from the code`() {
        assertEquals("£", CurrencyFormat.symbol("GBP", uk))
        assertEquals("€", CurrencyFormat.symbol("EUR", uk))
        assertEquals("$", CurrencyFormat.symbol("USD", Locale.US))
        assertEquals("£", CurrencyFormat.symbol("GBP", uk))
    }

    /** iOS `CurrencyFormat.symbolName` (UtilitiesCurrency.swift:93-102): the budget banner's and menu's icon. */
    @Test
    fun `budget symbols follow the currency`() {
        assertEquals("sterlingsign.circle", CurrencyFormat.symbolName("GBP"))
        assertEquals("eurosign.circle", CurrencyFormat.symbolName("EUR"))
        assertEquals("yensign.circle", CurrencyFormat.symbolName("JPY"))
        assertEquals("yensign.circle", CurrencyFormat.symbolName("CNY"))
        assertEquals("indianrupeesign.circle", CurrencyFormat.symbolName("INR"))
        for (code in listOf("USD", "CAD", "AUD", "NZD")) assertEquals("dollarsign.circle", CurrencyFormat.symbolName(code))
        assertEquals("banknote", CurrencyFormat.symbolName("CHF"))
    }

    @Test
    fun `decimal comma does not become hundreds`() {
        assertEquals(1.5, CurrencyFormat.parseInput("1,50", germany))
        assertEquals(80.25, CurrencyFormat.parseInput(" 80,25 ", Locale.FRANCE))
    }

    @Test
    fun `plain decimal still works for existing drafts`() {
        assertEquals(1.5, CurrencyFormat.parseInput("1.50", germany))
        assertEquals(-2.5, CurrencyFormat.parseInput("-2.50", uk))
    }

    @Test
    fun `invalid or ambiguous money is rejected`() {
        listOf("", "NaN", "inf", "1e309", "12oops", "1.2.3", "1,234", "1,234.50").forEach {
            assertNull(CurrencyFormat.parseInput(it, uk), "'$it'")
        }
    }

    @Test
    fun `malformed stored money does not prevent list totals`() {
        val invalid =
            listOf(
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                Double.MAX_VALUE,
                -Double.MAX_VALUE,
                1e17,
                -1e17,
            )
        assertEquals(3.50, CurrencyFormat.sum(invalid + listOf(1.25, 2.50, -0.25)))
        assertEquals(0.0, CurrencyFormat.sum(invalid))
    }

    @Test
    fun `cent conversion rejects the rounded integer upper boundary`() {
        val boundary = Long.MAX_VALUE.toDouble() / 100
        assertEquals(1.25, CurrencyFormat.sum(listOf(boundary, 1.25)))
        assertNull(CurrencyFormat.parseInput("92233720368547760", uk))
    }

    @Test
    fun `pasted out of range prices are rejected`() {
        listOf("100000000000000000", "-100000000000000000", "9".repeat(300)).forEach {
            assertNull(CurrencyFormat.parseInput(it, uk))
        }
        assertEquals(1999.95, CurrencyFormat.parseInput("1999.95", uk))
        assertEquals(-12.50, CurrencyFormat.parseInput("-12.50", uk))
    }

    @Test
    fun `large valid totals and refunds do not overflow`() {
        val amount = 50_000_000_000_000_000.0
        assertEquals(100_000_000_000_000_000.0, CurrencyFormat.sum(listOf(amount, amount)))
        assertEquals(0.01, CurrencyFormat.sum(listOf(amount, amount, -amount, -amount, 0.01)))
        // Half a penny rounds away from zero, as Swift's rounded() does.
        assertEquals(0.13, CurrencyFormat.sum(listOf(0.125, -0.125, 0.125)))
    }

    /** iOS SyncMergeAndMoneyTests money sums. */
    @Test
    fun `money sums are exact in pennies`() {
        assertEquals(0.3, CurrencyFormat.sum(listOf(0.1, 0.2)))
        assertEquals(1.0, CurrencyFormat.sum(List(10) { 0.1 }))
        assertEquals(25.35, CurrencyFormat.sum(listOf(19.99, 5.01, 0.35)))
    }

    /** iOS `value.formatted(.currency(code:).precision(.fractionLength(n)))`: a minus sign on -0 and on amounts that round to zero. */
    @Test
    fun `negative zero, NaN and infinity format as iOS does, and whole amounts have no decimals`() {
        val us = Locale.US
        assertEquals("-£0.00", gbp(-0.0))
        assertEquals("-£0", gbp(-0.0, 0))
        assertEquals("£0.00", gbp(0.0))
        assertEquals("£0", gbp(0.0, 0))
        assertEquals("-£0.00", gbp(-0.001))
        assertEquals("-£0", gbp(-0.001, 0))
        // NaN is left out: iOS writes "£NaN" and Android "NaN" (a known difference, see the B6 notes).
        assertEquals("£\u221E", gbp(Double.POSITIVE_INFINITY))
        assertEquals("-£\u221E", gbp(Double.NEGATIVE_INFINITY))
        assertEquals("-£\u221E", gbp(Double.NEGATIVE_INFINITY, 0))
        assertEquals("-$0.00", CurrencyFormat.string(-0.0, 2, "USD", us))
        assertEquals("$\u221E", CurrencyFormat.string(Double.POSITIVE_INFINITY, 2, "USD", us))
        assertEquals("-0,00\u00A0€", CurrencyFormat.string(-0.0, 2, "EUR", germany))
        assertEquals("-\u221E\u00A0€", CurrencyFormat.string(Double.NEGATIVE_INFINITY, 2, "EUR", germany))
        // The whole-amount form keeps the grouping separator and writes no decimals.
        assertEquals("£1,234", CurrencyFormat.asCurrencyWhole(1234.5, "GBP", uk))
        assertEquals("1.234\u00A0€", CurrencyFormat.asCurrencyWhole(1234.5, "EUR", germany))
        assertEquals("$1,234", CurrencyFormat.asCurrencyWhole(1234.5, "USD", us))
        assertEquals("-£0", CurrencyFormat.asCurrencyWhole(-0.0, "GBP", uk))
    }

    @Test
    fun `money text is the same when locales, codes and digits alternate`() {
        repeat(3) {
            assertEquals("£1,234.50", CurrencyFormat.string(1234.5, 2, "GBP", uk))
            assertEquals("1.234,50\u00A0€", CurrencyFormat.string(1234.5, 2, "EUR", germany))
            assertEquals("£1,234", CurrencyFormat.string(1234.5, 0, "GBP", uk))
            assertEquals("\u00A51,235", CurrencyFormat.asCurrency(1235.0, "JPY", Locale.US))
            assertEquals("£1,234.500", CurrencyFormat.string(1234.5, 3, "GBP", uk))
        }
    }
}
