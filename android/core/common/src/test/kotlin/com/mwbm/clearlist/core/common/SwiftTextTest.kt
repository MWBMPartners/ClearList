package com.mwbm.clearlist.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SwiftTextTest {
    @Test
    fun `trims Swift's whitespaces and newlines - spaces, separators, tab, line breaks and NEL`() {
        assertEquals("a b", SwiftText.trimmed(" \t\n\u000B\u000C\r\u0085    a b　 "))
        assertEquals("", SwiftText.trimmed("\u0085"))
        assertEquals("", SwiftText.trimmed(""))
    }

    @Test
    fun `keeps what Swift keeps, where Kotlin's trim differs`() {
        // Information separators: Kotlin's isWhitespace drops them; Swift's set doesn't hold them.
        assertEquals("\u001C\u001D\u001E\u001F", SwiftText.trimmed("\u001C\u001D\u001E\u001F"))
        // Zero-width space and the BOM are format characters, not spaces.
        assertEquals("​x﻿", SwiftText.trimmed("​x﻿"))
    }

    @Test
    fun `trims Swift's whitespaces - spaces and tabs, never line breaks`() {
        assertEquals("a b", SwiftText.trimmedOfSpaces(" \t\u00A0\u2003a b\u3000 "))
        assertEquals("\n", SwiftText.trimmedOfSpaces(" \n "))
        assertEquals("\u0085", SwiftText.trimmedOfSpaces("\u0085"))
        assertEquals("\u2028", SwiftText.trimmedOfSpaces("\u2028"))
        assertEquals("", SwiftText.trimmedOfSpaces("\t "))
    }
}

/**
 * Swift's `Character.isNumber` and `isLetter`, `String.lowercased()` and `uppercased()`, and String equality, as iOS's
 * OCR scan reads a line with them (ViewsOCRScanSheet.swift:247-291). The answers are Swift's, printed by
 * tools/print_ios_ocr_lines.swift; every character here is old enough for ART's Unicode at minSdk 26.
 */
class SwiftCharacterTest {
    @Test
    fun `a number is a character whose first scalar has a numeric value, whatever its category`() {
        // Digits (Nd), letter numbers (Nl), other numbers (No), and ideographs and cuneiform Unicode gives a value (Lo).
        for (number in listOf("7", "٣", "๒", "Ⅻ", "½", "⅚", "①", "²", "㊈", "五", "〇", "萬", "𒀸")) {
            assertTrue(SwiftText.isNumber(number), number)
        }
        // A digit with a mark on it is still one character, and a number; a keycap too.
        assertTrue(SwiftText.isNumber("3́"))
        assertTrue(SwiftText.isNumber("1️⃣"))
        for (other in listOf("a", "É", "-", ".", " ", "日", "́", "🍎", "")) assertFalse(SwiftText.isNumber(other), other)
    }

    @Test
    fun `a letter is a character whose first scalar is alphabetic`() {
        for (letter in listOf("a", "É", "é", "ǅ", "日", "ڈ", "ᚨ", "𝐀", "Ⅻ", "五", "〇", "𒀸")) {
            assertTrue(SwiftText.isLetter(letter), letter)
        }
        for (other in listOf("7", "٣", "½", "①", "3́", "-", ".", " ", "́", "🍎", "")) assertFalse(SwiftText.isLetter(other), other)
    }

    @Test
    fun `cases change scalar by scalar, with the full mappings and no context`() {
        // No final sigma: Swift lowercases every capital sigma to σ.
        assertEquals("οδοσ τεστ", SwiftText.lowercased("ΟΔΟΣ τεστ"))
        assertEquals("i̇stanbul", SwiftText.lowercased("İstanbul"))
        assertEquals("milk & eggs", SwiftText.lowercased("MILK & Eggs"))
        assertEquals("SSEER", SwiftText.uppercased("ßeer"))
        assertEquals("FISH", SwiftText.uppercased("ﬁsh"))
        assertEquals("ʼN", SwiftText.uppercased("ŉ"))
        assertEquals("J̌", SwiftText.uppercased("ǰ"))
        assertEquals("Ǆ", SwiftText.uppercased("ǅ"))
        assertEquals("🍎 APPLES", SwiftText.uppercased("🍎 apples"))
    }

    @Test
    fun `strings are equal as Swift compares them, by canonical equivalence`() {
        assertTrue(SwiftText.equivalent("Café", "Café"))
        // GREEK ANO TELEIA is canonically a middle dot.
        assertTrue(SwiftText.equivalent("·", "·"))
        assertFalse(SwiftText.equivalent("ﬁ", "fi"))
        assertFalse(SwiftText.equivalent("Milk", "milk"))
        assertEquals(SwiftText.canonical("Café"), SwiftText.canonical("Café"))
    }
}
