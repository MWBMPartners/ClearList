package com.mwbm.clearlist.core.catalog

import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ICU's character classes on both platforms: the JDK takes `UNICODE_CHARACTER_CLASS`; Android's ICU-based `Pattern`
 * refuses it (an `IllegalArgumentException` that crashed the first grocery add on the emulator), so there the
 * patterns compile without it and ICU's own classes apply.
 */
class UnicodeRegexTest {
    @Test
    fun `on the JDK the flag is taken, so the classes cover all of Unicode as ICU's do`() {
        assertEquals(Pattern.UNICODE_CHARACTER_CLASS, UnicodeRegex.UNICODE_CLASSES)
        assertTrue(UnicodeRegex.compile("""^\w+$""").matches("Crème"))
        assertTrue(UnicodeRegex.compile("""^\d$""").matches("٣"))
        assertTrue(UnicodeRegex.compile("""^\s$""").matches(" "))
        assertTrue(UnicodeRegex.compile("ÉCLAIR", ignoreCase = true).matches("éclair"))
        assertFalse(UnicodeRegex.compile("ÉCLAIR").matches("éclair"))
    }

    @Test
    fun `where the platform refuses the flag, as Android's does, patterns compile without it`() {
        val refused = UnicodeRegex.supported { throw IllegalArgumentException("UNICODE_CHARACTER_CLASS flag not supported") }
        assertEquals(0, refused)
        assertEquals(0, UnicodeRegex.flags(ignoreCase = false, unicodeClasses = refused))
        assertEquals(Pattern.CASE_INSENSITIVE, UnicodeRegex.flags(ignoreCase = true, unicodeClasses = refused))
        // Taken: the flag is kept, with case-insensitivity when asked for.
        val taken = UnicodeRegex.supported { Pattern.compile("a", it) }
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
