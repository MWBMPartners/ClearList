package com.mwbm.clearlist.core.common

import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The locale the app runs in, as iOS picks it for an app written in English only (Clearlist.xcodeproj's knownRegions
 * are `en` and `Base`): the person's own when it is English, else English with their region, so words stay English
 * while dates, numbers and money follow the region (iOS's `Locale.current` is then "en_DE" on a German iPhone).
 */
class AppLocaleTest {
    private fun resolve(vararg tags: String) = AppLocale.resolve(tags.map(Locale::forLanguageTag)).toLanguageTag()

    @Test
    fun `the app is written in English only, as iOS is`() {
        assertEquals(listOf("en"), AppLocale.LANGUAGES)
        assertEquals(listOf("en-XA", "ar-XB"), AppLocale.PSEUDO_LOCALES)
    }

    @Test
    fun `an English locale is kept whole`() {
        assertEquals("en-US", resolve("en-US"))
        assertEquals("en-GB", resolve("en-GB"))
        assertEquals("en-IE", resolve("en-IE", "ga-IE"))
        assertEquals("en", resolve("en"))
    }

    @Test
    fun `another language becomes English in the person's region`() {
        assertEquals("en-DE", resolve("de-DE"))
        assertEquals("en-FR", resolve("fr-FR", "en-GB"))
        // An Arabic phone gets English, laid out left to right, as iOS shows an app written only in English.
        assertEquals("en-EG", resolve("ar-EG"))
    }

    @Test
    fun `the region's own script and variant go, its preferences stay`() {
        assertEquals("en-TW", resolve("zh-Hant-TW"))
        assertEquals("en-ES", resolve("ca-ES-valencia"))
        // Android 14's regional preferences (first day of the week, temperature) travel as Unicode extensions.
        assertEquals("en-DE-u-fw-mon-mu-celsius", resolve("de-DE-u-fw-mon-mu-celsius"))
    }

    @Test
    fun `no region is English alone`() {
        assertEquals("en", resolve("de"))
        assertEquals("en", resolve())
        assertEquals("en", AppLocale.resolve(listOf(Locale.ROOT)).toLanguageTag())
    }

    /**
     * What the app's locale formats, the same on the JDK and on ART (`:compat:device`), as iOS's `Locale.current`
     * does for an app written in English: English month names with the region's order and separators, and Latin digits
     * on a phone set to Arabic.
     */
    @Test
    fun `the app's locale formats English words with the region's numbers`() {
        val germany = AppLocale.resolve(listOf(Locale.GERMANY))
        val day = LocalDate.of(2026, 10, 30)
        assertEquals("30 Oct 2026", DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(germany).format(day))
        assertEquals("1.234,5", NumberFormat.getInstance(germany).format(1234.5))
        val euros = CurrencyFormat.asCurrency(1234.5, "EUR", germany)
        assertTrue(euros.contains("1.234,50") && euros.contains("€"), euros)
        // ART's money symbols for en-DE keep English's "." (it wrote £57.82 on the emulator set to German): amounts
        // take the region's separators, as its numbers and typed amounts do and as iOS writes 57,82 £.
        val pounds = CurrencyFormat.asCurrency(57.82, "GBP", germany)
        assertTrue(pounds.contains("57,82") && pounds.contains("£"), pounds)
        val refund = CurrencyFormat.asCurrency(-1234.5, "GBP", germany)
        assertTrue(refund.contains("1.234,50") && refund.contains("-") && refund.contains("£"), refund)
        val egypt = AppLocale.resolve(listOf(Locale.forLanguageTag("ar-EG")))
        assertEquals("1,234.5", NumberFormat.getInstance(egypt).format(1234.5))
        assertEquals("Oct", DateTimeFormatter.ofPattern("MMM", egypt).format(day))
        val britain = AppLocale.resolve(listOf(Locale.UK))
        assertEquals("30 Oct 2026", DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(britain).format(day))
        assertEquals("£1,234.50", CurrencyFormat.asCurrency(1234.5, "GBP", britain))
    }

    /** Debug builds carry the pseudo-locales, made from the English strings; a device set to one keeps it. */
    @Test
    fun `the pseudo-locales are kept`() {
        assertEquals("ar-XB", resolve("ar-XB"))
        assertEquals("en-XA", resolve("en-XA"))
        assertEquals("ar-XB", resolve("ar-XB", "en-US"))
    }
}
