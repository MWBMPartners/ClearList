package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * How iOS's OCR scan turns the lines read from a photo into items (`OCRScanSheet.parseItems` and `cleanLine`,
 * ViewsOCRScanSheet.swift:247-291), each answer the one iOS's own code gives: tools/print_ios_ocr_lines.swift runs that
 * code in Swift and prints them. iOS's test of it, `ocrPreviewShowsOnlyEmojiTheUserChose`, is ported in
 * PersonalisationTest. The JVM modules' tests also run on ART (`:compat:device`), whose text breaking and Unicode data
 * these lines lean on.
 */
class ScannedListLinesTest {
    private fun names(vararg lines: String) = ScannedListLines.parse(lines.toList(), emptyMap()).map { it.name }

    @Test
    fun `the gallery's photo reads as six items`() {
        assertEquals(
            listOf("Milk", "Bread", "Free range eggs", "Bananas", "Greek yoghurt", "Olive oil"),
            names("SHOPPING LIST", "- milk", "• Bread", "2) free range eggs", "Bananas", "bread", "Greek yoghurt", "x", "Olive oil"),
        )
    }

    @Test
    fun `a line is trimmed of Swift's whitespace and newlines, NEL too, but not the information separators`() {
        assertEquals(listOf("Milk", "\u001Cmilk", "Tea", "Coffee"), names("\u0085milk\u0085", "\u001Cmilk", " tea ", " - coffee"))
    }

    @Test
    fun `after a bullet or a number only spaces and tabs go, so a line break stays and is the first character`() {
        assertEquals(
            listOf("\nmilk", " tea", "Cocoa", "\u0085x", "\u0085bc"),
            names("-\nmilk", "• tea", "- cocoa", "-\u0085x", "1.\u0085bc"),
        )
    }

    @Test
    fun `a bullet or a numbering mark is a whole character, compared as Swift compares them`() {
        // A keycap starts with "*" or "1" but is one character; a dash with an accent isn't a dash; GREEK ANO TELEIA is
        // canonically the middle dot, a bullet; a full stop with an accent doesn't end a number.
        assertEquals(
            listOf("*️⃣ keycap", "-́x milk", "1️⃣ lemons", "Oats"),
            names("*️⃣ keycap", "-́x milk", "1️⃣ lemons", "· oats"),
        )
        assertEquals(listOf("3.́ ham"), names("3.́ ham"))
    }

    @Test
    fun `numbering is any of Swift's numbers - fractions, circled, Roman, Arabic-Indic, ideographs, superscripts`() {
        assertEquals(
            listOf("Eggs", "Bread", "Rice", "Lentils", "Tofu", "Flour", "Jam"),
            names("½) eggs", "①. bread", "Ⅻ: rice", "٣. lentils", "五. tofu", "²) flour", "3́. jam"),
        )
    }

    @Test
    fun `a header is two or more letters all in capitals, at most 20 characters - Swift's letters`() {
        // Mathematical bold capitals and Roman numerals are letters to Swift (alphabetic), so these are headers too.
        assertEquals(
            listOf("Ab", "A1", "ÉCLAIRS AND MORE PASTRY", "Ǆungla", "12"),
            names("ab", "AB", "A1", "ÉCLAIR", "ÉCLAIRS AND MORE PASTRY", "𝐀𝐁", "ⅫⅫ", "ǅungla", "12"),
        )
    }

    @Test
    fun `duplicates are the same once lowercased, by canonical equivalence and without a final sigma`() {
        assertEquals(
            listOf("Café", "CAFÉ AU LAIT SPECIAL OFFERS", "Straße"),
            names("Café", "Café", "CAFÉ AU LAIT SPECIAL OFFERS", "straße", "STRASSE"),
        )
        assertEquals(listOf("Milk", "İstanbul simit", "Istanbul simit"), names("MILK", "Milk", "milk", "İstanbul simit", "istanbul simit"))
        // Swift lowercases Σ to σ wherever it stands, so "ΟΔΟΣ" and "οδοσ" are one item and "οδος" another.
        assertEquals(listOf("ΟΔΟΣ τεστ", "Οδος τεστ", "Σ σ", "ΣΣ x"), names("ΟΔΟΣ τεστ", "οδοσ τεστ", "οδος τεστ", "Σ σ", "ΣΣ x"))
    }

    @Test
    fun `the first character is capitalised whole, with Swift's full mappings`() {
        assertEquals(
            listOf("Ǆem", "SSeer", "FIsh", "ʼNx", "J̌am", "Éclair", "🍎 apples", "👨‍👩‍👧 snacks"),
            names("ǆem", "ßeer", "ﬁsh", "ŉx", "ǰam", "éclair", "🍎 apples", "👨‍👩‍👧 snacks"),
        )
    }

    @Test
    fun `nothing left after the bullet or number, or a single character, is no item`() {
        assertEquals(listOf("Ab"), names("1.", "-", "• ", "2)", "-x", "  1. ab  ", "\u001C"))
    }

    @Test
    fun `lengths count characters, not UTF-16 units`() {
        // Two emoji are two characters (four units); 80 accented letters are 80 characters (160 units).
        assertEquals(listOf("🍎🍌"), names("🍎🍌"))
        val eighty = "é".repeat(80)
        assertEquals(listOf("É" + "é".repeat(79)), names(eighty))
        assertEquals(emptyList(), names(eighty + "é"))
    }
}

/** The lines the Scan List sheet offers (iOS `OCRScanSheet`'s `items` and its preview, ViewsOCRScanSheet.swift:117-200). */
class ScannedListItemsTest {
    private val read =
        ScannedListItems.of(
            ScannedListLines.parse(listOf("- milk", "Bread", "Eggs"), mapOf("milk" to "🥛")),
        )

    @Test
    fun `every line is chosen at first, so the header offers Deselect All`() {
        assertEquals(listOf("Milk", "Bread", "Eggs"), read.lines.map { it.name })
        assertEquals(listOf("🥛", "", ""), read.lines.map { it.emoji })
        assertEquals(3, read.count)
        assertEquals(3, read.selectedCount)
        assertTrue(read.allSelected)
        assertEquals(listOf("Milk", "Bread", "Eggs"), read.selectedNames)
    }

    @Test
    fun `a tap leaves a line out or brings it back`() {
        val withoutBread = read.toggled(1)
        assertEquals(listOf(true, false, true), withoutBread.chosen)
        assertFalse(withoutBread.allSelected)
        assertEquals(2, withoutBread.selectedCount)
        assertEquals(listOf("Milk", "Eggs"), withoutBread.selectedNames)
        assertEquals(read, withoutBread.toggled(1))
        // A line that isn't there (the list emptied under a tap) changes nothing.
        assertEquals(read, read.toggled(3))
        assertEquals(read, read.toggled(-1))
    }

    @Test
    fun `Deselect All leaves every line out, and Select All then chooses them all`() {
        val none = read.allToggled()
        assertEquals(listOf(false, false, false), none.chosen)
        assertEquals(0, none.selectedCount)
        assertEquals(emptyList(), none.selectedNames)
        assertFalse(none.allSelected)
        // Some chosen: Select All chooses the rest.
        assertEquals(read, none.toggled(2).allToggled())
        assertEquals(read, none.allToggled())
    }

    @Test
    fun `nothing read is nothing to choose`() {
        val empty = ScannedListItems.of(emptyList())
        assertEquals(0, empty.count)
        assertEquals(0, empty.selectedCount)
        assertEquals(emptyList(), empty.selectedNames)
    }
}
