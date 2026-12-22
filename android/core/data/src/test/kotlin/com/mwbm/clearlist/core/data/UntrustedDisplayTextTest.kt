package com.mwbm.clearlist.core.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Shared sheet sanitiser: ZWJ emoji stay, ZWJ between letters goes, and a 40-grapheme cap holds. */
class UntrustedDisplayTextTest {
    @Test
    fun `ZWJ inside an emoji grapheme is kept`() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val rainbow = "\uD83C\uDFF3\uFE0F\u200D\uD83C\uDF08"
        assertEquals(family, UntrustedDisplayText.sanitize(family, 40))
        assertEquals(rainbow, UntrustedDisplayText.sanitize(rainbow, 40))
        assertEquals("\u201C$family\u201D", LinkConfirmationCopy.quote(family))
    }

    @Test
    fun `ZWJ between letters is stripped`() {
        assertEquals("AB", UntrustedDisplayText.sanitize("A\u200DB", 40))
        assertEquals("\u201CAB\u201D", LinkConfirmationCopy.quote("A\u200DB"))
    }

    @Test
    fun `ZWJ is kept in emoji joined to a symbol and stripped after a digit`() {
        val heartOnFire = "\u2764\uFE0F\u200D\uD83D\uDD25"
        val doctor = "\uD83D\uDC69\uD83C\uDFFD\u200D\u2695\uFE0F"
        assertEquals(heartOnFire, UntrustedDisplayText.sanitize(heartOnFire, 40))
        assertEquals(doctor, UntrustedDisplayText.sanitize(doctor, 40))
        assertEquals("12", UntrustedDisplayText.sanitize("1\u200D2", 40))
    }

    @Test
    fun `text longer than 40 graphemes ends with an ellipsis`() {
        val sanitized = checkNotNull(UntrustedDisplayText.sanitize("a".repeat(80), 40))
        assertTrue(sanitized.endsWith("…"))
        assertEquals(40, sanitized.length)
        val quoted = checkNotNull(LinkConfirmationCopy.quote("a".repeat(80)))
        assertEquals(LinkConfirmationCopy.QUOTED_LIMIT + 2, quoted.length)
    }

    @Test
    fun `control and bidi characters are removed`() {
        assertEquals("MilkEggsShop", UntrustedDisplayText.sanitize("Milk\u202EEggs\u0000\u2066Shop", 40))
        assertNull(UntrustedDisplayText.sanitize("\u202E\u0000", 40))
    }

    @Test
    fun `a huge string is not scanned past the bound`() {
        val huge = "a".repeat(UntrustedDisplayText.MAX_SCAN_UTF16 + 500)
        val sanitized = checkNotNull(UntrustedDisplayText.sanitize(huge, 40))
        assertTrue(sanitized.endsWith("…"))
        assertEquals(40, sanitized.length)
        assertFalse(sanitized.contains('\u202E'))
    }
}
