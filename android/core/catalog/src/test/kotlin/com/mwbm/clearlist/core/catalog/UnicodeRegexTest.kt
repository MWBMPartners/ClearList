package com.mwbm.clearlist.core.catalog

import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ICU's character classes on both platforms: the JDK takes `UNICODE_CHARACTER_CLASS`; Android's ICU-based `Pattern`
 * refuses it (an `IllegalArgumentException` that crashed the first grocery add on the emulator), so there the
 * patterns compile without it and ICU's own classes apply. `:compat:device` runs these on ART too.
 */
class UnicodeRegexTest {
    /** ART (Android's runtime) calls itself Dalvik. */
    private val onAndroid = System.getProperty("java.vm.name") == "Dalvik"

    @Test
    fun `the JDK takes the flag and Android refuses it, and either way the classes cover all of Unicode as ICU's do`() {
        assertEquals(if (onAndroid) 0 else Pattern.UNICODE_CHARACTER_CLASS, UnicodeRegex.UNICODE_CLASSES)
        assertTrue(UnicodeRegex.compile("""^\w+$""").matches("Crème"))
        assertTrue(UnicodeRegex.compile("""^\d$""").matches("٣"))
        assertTrue(UnicodeRegex.compile("""^\s$""").matches(" "))
        assertTrue(UnicodeRegex.compile("ÉCLAIR", ignoreCase = true).matches("éclair"))
        assertFalse(UnicodeRegex.compile("ÉCLAIR").matches("éclair"))
        // Where the JDK's own classes (ASCII) and ICU's differ: other Unicode spaces and digits, letters with
        // accents or joiners, and word boundaries around them.
        for (space in listOf('\u2007', '\u202F', '\u2028', '\u3000', '\u0085')) {
            assertTrue(UnicodeRegex.compile("""^\s$""").matches(space.toString()), "U+${space.code.toString(16)}")
        }
        for (digit in listOf("۳", "३", "５")) assertTrue(UnicodeRegex.compile("""^\d$""").matches(digit), digit)
        assertTrue(UnicodeRegex.compile("""^\w+$""").matches("a\u200Cb"))
        assertEquals(listOf(0, 5), wordBoundaries("crème"))
        assertEquals(listOf(0, 3), wordBoundaries("日本語"))
    }

    private val wordBoundary = UnicodeRegex.compile("""\b""")

    private fun wordBoundaries(text: String): List<Int> = wordBoundary.findAll(text).map { it.range.first }.toList()

    @Test
    fun `where the platform refuses the flag, as Android's does, patterns compile without it`() {
        val refused = UnicodeRegex.supported { throw IllegalArgumentException("UNICODE_CHARACTER_CLASS flag not supported") }
        assertEquals(0, refused)
        assertEquals(0, UnicodeRegex.flags(ignoreCase = false, unicodeClasses = refused))
        assertEquals(Pattern.CASE_INSENSITIVE, UnicodeRegex.flags(ignoreCase = true, unicodeClasses = refused))
        // Taken (as the JDK does): the flag is kept, with case-insensitivity when asked for.
        val taken = UnicodeRegex.supported { }
        assertEquals(
            Pattern.UNICODE_CHARACTER_CLASS or Pattern.CASE_INSENSITIVE,
            UnicodeRegex.flags(ignoreCase = true, unicodeClasses = taken),
        )
    }

    @Test
    fun `product names and receipt lines still read as before`() {
        // The rewrite rules compile through UnicodeRegex now; the iOS table tests in ProductNameTest cover the rest.
        assertEquals(ProductName.canonical("Semi Skimmed Milk 2 Pint"), ProductName.canonical("semi skimmed milk 2 pint"))
    }
}
