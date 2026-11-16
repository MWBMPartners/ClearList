package com.mwbm.clearlist.core.common

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Preview prices in ISO 4217 minor units (iOS `ItemLinkTests.previewPricesUseISOExponents`, ItemLinkTests.swift:575-590). */
class MinorUnitsTest {
    /**
     * The exponents are iOS's and the server's table. The text is Android's own, pinned here for the JDK and ART
     * (`:compat:device` runs this on ART): "JP¥" is en-GB's yen (CLDR's, as on iOS), and a letter code comes straight
     * before the digits ("KWD1.234"), where iOS's formatter puts a no-break space between them.
     */
    @Test
    fun `preview prices use ISO exponents`() {
        assertEquals(2, MinorUnits.exponent("GBP"))
        assertEquals(0, MinorUnits.exponent("JPY"))
        assertEquals(3, MinorUnits.exponent("KWD"))
        // ISO 4217; CLDR (and the JDK's Currency) says 0.
        assertEquals(3, MinorUnits.exponent("IQD"))
        assertEquals(4, MinorUnits.exponent("CLF"))
        assertEquals(0, MinorUnits.exponent("jpy"))
        assertEquals(2, MinorUnits.exponent("EUR"))
        val gb = Locale.UK
        assertEquals("£239.00", MinorUnits.text(23900, "GBP", gb))
        assertEquals("JP¥1,500", MinorUnits.text(1500, "JPY", gb))
        assertEquals("¥1,500", MinorUnits.text(1500, "JPY", Locale.US))
        assertEquals("KWD1.234", MinorUnits.text(1234, "KWD", gb))
        assertEquals("IQD1.234", MinorUnits.text(1234, "IQD", gb))
        assertEquals("12,99 €", MinorUnits.text(1299, "EUR", Locale.GERMANY))
        assertEquals("£99,999,999.99", MinorUnits.text(9_999_999_999, "GBP", gb))
    }

    /**
     * A bill's typed amounts (holiday plan M7 §8.3; iOS `BillMathTests.minorUnitsParseLocaleInput`,
     * ClearlistTests/BillMathTests.swift:955-982): half up past the currency's digits, grouping in threes, the locale's
     * decimal mark (or a plain "." where that can't be grouping), clamped to 1,000,000,000. The separators are the
     * platform's CLDR data, so `:compat:device` runs this on ART too: fr-FR groups with a narrow no-break space on both.
     */
    @Test
    fun `minor units parse locale input`() {
        val gb = Locale.UK
        val de = Locale.GERMANY
        val fr = Locale.FRANCE
        assertEquals(1250L, MinorUnits.parse("12.50", "GBP", gb))
        assertEquals(1250L, MinorUnits.parse("12,50", "EUR", de))
        assertEquals(1500L, MinorUnits.parse("1,500", "JPY", gb))
        assertNull(MinorUnits.parse("abc", "GBP", gb))
        // Whole amounts, short or long decimals (half up), grouping in threes, a space-grouping locale.
        assertEquals(1200L, MinorUnits.parse(" 12 ", "GBP", gb))
        assertEquals(1250L, MinorUnits.parse("12.5", "GBP", gb))
        assertEquals(50L, MinorUnits.parse(".5", "GBP", gb))
        assertEquals(1256L, MinorUnits.parse("12.555", "GBP", gb))
        assertEquals(1255L, MinorUnits.parse("12.554", "GBP", gb))
        assertEquals(2L, MinorUnits.parse("1.5", "JPY", gb))
        assertEquals(1235L, MinorUnits.parse("1.2345", "KWD", gb))
        assertEquals(123_456L, MinorUnits.parse("1,234.56", "GBP", gb))
        assertEquals(123_456L, MinorUnits.parse("1.234,56", "EUR", de))
        assertEquals(1250L, MinorUnits.parse("12.50", "EUR", fr))
        assertEquals(150_025L, MinorUnits.parse("1 500,25", "EUR", fr))
        assertEquals(150_025L, MinorUnits.parse("1\u202F500,25", "EUR", fr))
        assertEquals(0L, MinorUnits.parse("0", "GBP", gb))
        // Clamped to 1,000,000,000, as the editor clamps.
        assertEquals(ServerBounds.BILL_MAX_MINOR, MinorUnits.parse("2000000000", "JPY", gb))
        assertEquals(ServerBounds.BILL_MAX_MINOR, MinorUnits.parse("99999999999999999999999.99", "GBP", gb))
        // Ambiguous or not an amount.
        val refused =
            listOf(
                "" to gb,
                "." to gb,
                "-5" to gb,
                "+5" to gb,
                "1.2.3" to gb,
                "12,5" to gb,
                "1,50" to gb,
                "12.50" to de,
                "£12" to gb,
                "1e3" to gb,
                "12,50," to de,
                "١٢" to gb,
            )
        for ((text, locale) in refused) assertNull(MinorUnits.parse(text, "GBP", locale), text)
    }

    /** iOS `BillEditorFormTests` "an amount past the bound is replaced by the bound" (N7): the parse says it was clamped. */
    @Test
    fun `an amount past the bound says it was clamped`() {
        val gb = Locale.UK
        assertEquals(MinorUnits.Checked(1250L, false), MinorUnits.parseChecked("12.50", "GBP", gb))
        assertEquals(MinorUnits.Checked(ServerBounds.BILL_MAX_MINOR, false), MinorUnits.parseChecked("10000000.00", "GBP", gb))
        assertEquals(MinorUnits.Checked(ServerBounds.BILL_MAX_MINOR, true), MinorUnits.parseChecked("10000000.01", "GBP", gb))
        assertEquals(MinorUnits.Checked(ServerBounds.BILL_MAX_MINOR, true), MinorUnits.parseChecked("99999999999999999999999", "GBP", gb))
        assertNull(MinorUnits.parseChecked("abc", "GBP", gb))
    }
}
