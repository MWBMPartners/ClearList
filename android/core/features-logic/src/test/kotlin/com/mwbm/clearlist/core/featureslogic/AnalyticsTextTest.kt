package com.mwbm.clearlist.core.featureslogic

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How the Analytics and Receipts screens write numbers and names. Each answer is pinned for the JDK the tests run
 * on and for ART, where `:compat:device` runs this class too: number formatting, case mapping, grapheme breaks and
 * normalisation all come from ICU there.
 */
class AnalyticsTextTest {
    @Test
    fun `fixed is String(format) - never grouped, the binary value rounded half to even`() {
        assertEquals("1235", AnalyticsText.fixed(1234.6, 0))
        assertEquals("2", AnalyticsText.fixed(2.5, 0))
        assertEquals("2", AnalyticsText.fixed(1.5, 0))
        assertEquals("0", AnalyticsText.fixed(0.5, 0))
        assertEquals("2.0", AnalyticsText.fixed(2.0, 1))
        // 1.05 is really 1.05000000000000004…, so it rounds up; 0.25 is exact and goes to the even 0.2.
        assertEquals("1.1", AnalyticsText.fixed(1.05, 1))
        assertEquals("0.2", AnalyticsText.fixed(0.25, 1))
        assertEquals("100000", AnalyticsText.fixed(100_000.0, 0))
    }

    @Test
    fun `grouped is SwiftUI's specifier - rounded like printf, then grouped in the locale`() {
        assertEquals("1,000", AnalyticsText.grouped(1_000.0, Locale.UK))
        assertEquals("4,820", AnalyticsText.grouped(4_820.0, Locale.UK))
        assertEquals("1,000", AnalyticsText.grouped(999.5, Locale.UK))
        assertEquals("2", AnalyticsText.grouped(2.5, Locale.UK))
        assertEquals("13", AnalyticsText.grouped(13.4, Locale.US))
        assertEquals("1.234.568", AnalyticsText.grouped(1_234_567.89, Locale.GERMANY))
        assertEquals("nan", AnalyticsText.grouped(Double.NaN, Locale.UK))
        assertEquals("inf", AnalyticsText.grouped(Double.POSITIVE_INFINITY, Locale.UK))
    }

    @Test
    fun `this month's change is capped at 999 percent and written without its sign`() {
        assertEquals("999%+", AnalyticsText.changePercent(1_217.8))
        assertEquals("999%+", AnalyticsText.changePercent(-1_000.0))
        assertEquals("999%", AnalyticsText.changePercent(999.4))
        assertEquals("12%", AnalyticsText.changePercent(-12.4))
        assertEquals("0%", AnalyticsText.changePercent(0.0))
        val overview = Analytics.Overview(42.17, 2, 3.20, 10, 45.37, null, 0.0)
        assertEquals((42.17 - 3.20) / 3.20 * 100, AnalyticsText.monthChange(overview), 1e-9)
        assertEquals(0.0, AnalyticsText.monthChange(overview.copy(lastMonthToDateTotal = 0.0)))
    }

    @Test
    fun `every so many days is cut to whole days and only for a usable gap`() {
        assertEquals(12, AnalyticsText.everyDays(12.9))
        assertEquals(36_499, AnalyticsText.everyDays(36_499.9))
        assertNull(AnalyticsText.everyDays(36_500.0))
        assertNull(AnalyticsText.everyDays(0.0))
        assertNull(AnalyticsText.everyDays(-3.0))
        assertNull(AnalyticsText.everyDays(Double.NaN))
        assertNull(AnalyticsText.everyDays(null))
    }

    @Test
    fun `prefix counts user-perceived characters as Swift does`() {
        assertEquals("semi skimmed", AnalyticsText.prefix("semi skimmed milk 4 pints", 12))
        assertEquals("salted butte", AnalyticsText.prefix("salted butter 250g", 12))
        assertEquals("milk", AnalyticsText.prefix("milk", 12))
        assertEquals("👩‍👩‍👧‍👦", AnalyticsText.prefix("👩‍👩‍👧‍👦 family pack", 1))
        assertEquals("🇬🇧 t", AnalyticsText.prefix("🇬🇧 tea", 3))
        assertEquals("", AnalyticsText.prefix("tea", 0))
    }

    /** As the iOS references show the seed's product names (docs/ios-reference/analytics/analytics-items-*). */
    @Test
    fun `capitalized follows Foundation - a letter after anything uncased starts a word`() {
        assertEquals("Wholemeal Bread 800G", AnalyticsText.capitalized("wholemeal bread 800g"))
        assertEquals("Washing Up Liquid Lemon 433Ml", AnalyticsText.capitalized("washing up liquid lemon 433ml"))
        assertEquals("Basmati Rice 1Kg", AnalyticsText.capitalized("basmati rice 1kg"))
        assertEquals("Orange Juice Smooth 1L", AnalyticsText.capitalized("orange juice smooth 1l"))
        assertEquals("Free Range Eggs 12 Pack", AnalyticsText.capitalized("free range eggs 12 pack"))
        assertEquals("🍌 Bananas Loose", AnalyticsText.capitalized("🍌 bananas loose"))
        assertEquals("Semi-Skimmed Milk", AnalyticsText.capitalized("SEMI-SKIMMED MILK"))
        assertEquals("Don't Forget", AnalyticsText.capitalized("don't forget"))
        assertEquals("E.g. Tea", AnalyticsText.capitalized("e.g. tea"))
        assertEquals("Éclair Au Café", AnalyticsText.capitalized("éclair au café"))
        // A digraph takes its title case form, not its capital.
        assertEquals("ǅemal", AnalyticsText.capitalized("ǆemal"))
        assertEquals("", AnalyticsText.capitalized(""))
    }

    @Test
    fun `search folds case without a locale and composes accents`() {
        val query = AnalyticsText.fold("CAFÉ")
        assertTrue(AnalyticsText.containsFolded("Café Nero", query))
        assertTrue(AnalyticsText.containsFolded("CAFÉ NERO", AnalyticsText.fold("café")))
        assertFalse(AnalyticsText.containsFolded("Cafe Nero", query))
        // Not the Turkish dotless i: case folds the same in every locale.
        assertEquals("istanbul", AnalyticsText.fold("ISTANBUL"))
    }
}
