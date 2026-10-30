package com.mwbm.clearlist.core.wear

import kotlin.test.Test
import kotlin.test.assertEquals

/** iOS `Color(hex:)` (UtilitiesExtensions.swift:54-75), as the watch reads a list's colour. */
class HexColorTest {
    private fun hex(text: String) = HexColor.argb(text).toString(16).uppercase()

    @Test
    fun `six, three and eight digits read as iOS reads them`() {
        assertEquals("FF34C759", hex("#34C759"))
        assertEquals("FF34C759", hex("34c759"))
        assertEquals("FFFF0000", hex("#F00"))
        assertEquals("80FF2D55", hex("#80FF2D55"))
        // Trimmed of anything but letters and digits at either end.
        assertEquals("FF007AFF", hex("  #007AFF\n"))
    }

    @Test
    fun `any other length is mid grey, and digits that aren't hex read as far as they go`() {
        assertEquals("FF808080", hex(""))
        assertEquals("FF808080", hex("#12345"))
        assertEquals("FF808080", hex("#1234567"))
        // Scanner reads nothing from "zzz": black.
        assertEquals("FF000000", hex("zzz"))
        // "12G456" reads 0x12, then stops.
        assertEquals("FF000012", hex("12G456"))
    }
}
