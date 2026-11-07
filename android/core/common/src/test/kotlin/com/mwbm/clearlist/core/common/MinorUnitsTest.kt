package com.mwbm.clearlist.core.common

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/** Preview prices in ISO 4217 minor units (iOS `ItemLinkTests.previewPricesUseISOExponents`, ItemLinkTests.swift:323-338). */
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
}
