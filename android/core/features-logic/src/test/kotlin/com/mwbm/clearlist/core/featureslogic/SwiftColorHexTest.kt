package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals

/** iOS `Color(hex:)` (UtilitiesExtensions.swift:54-76), which the widget draws a list's colour with. */
class SwiftColorHexTest {
    private fun hex(text: String) = "%08X".format(SwiftColorHex.argb(text))

    @Test
    fun `six, three and eight digits read as RRGGBB, RGB and AARRGGBB`() {
        assertEquals("FF34C759", hex("#34C759"))
        assertEquals("FF34C759", hex("34c759"))
        assertEquals("FFFF3366", hex("#F36"))
        assertEquals("8034C759", hex("#8034C759"))
    }

    @Test
    fun `anything but letters, marks and numbers is trimmed from the ends only`() {
        assertEquals("FF34C759", hex("  #34C759 ;"))
        // Inside, it counts: seven characters is grey.
        assertEquals("FF808080", hex("#34 C759"))
    }

    @Test
    fun `other lengths are mid grey, and unreadable digits are zero`() {
        listOf("", "#", "#12", "#12345", "#1234567", "#123456789", "magenta").forEach { assertEquals("FF808080", hex(it), it) }
        // Three or six characters Scanner can't read as hex: black, as on iOS.
        assertEquals("FF000000", hex("red"))
        assertEquals("FF000000", hex("GGGGGG"))
        // Scanner reads the leading hex digits only.
        assertEquals("FF012345", hex("12345G"))
        // An optional "0x", which still counts towards the length.
        assertEquals("FF001234", hex("0x1234"))
        // A letter of another script counts as one character and isn't hex.
        assertEquals("FF000000", hex("ñ12345"))
    }
}
