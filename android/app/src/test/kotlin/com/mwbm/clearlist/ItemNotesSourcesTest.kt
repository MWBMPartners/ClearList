package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the iOS Item Details notes field (ViewsItemNotesField.swift) that the Android field follows: the
 * `item-notes` identifier, a line limit of three with no upper bound, and the scroll that keeps the caret above
 * the keyboard (iOS scrolls only while the caret is at the end of the text; Android follows the caret anywhere).
 */
class ItemNotesSourcesTest {
    private fun source(name: String) = File(IosSources.inputDir(), "Clearlist/$name.swift").readText()

    @Test
    fun `iOS notes field is item-notes, three lines and no cap, scrolled to the caret above the keyboard`() {
        val ios = source("ViewsItemNotesField")
        assertTrue(ios.contains(".accessibilityIdentifier(\"item-notes\")"))
        assertTrue(ios.contains(".lineLimit(3...)"))
        assertFalse(ios.contains(".lineLimit(3...6)"))
        assertTrue(ios.contains("page.scrollTo(Self.endID, anchor: nil)"))
        assertTrue(ios.contains("private func followCaret() {"))
        assertTrue(ios.contains("guard focused, caretAtEnd else { return }"))
        assertTrue(source("ViewsItemDetailSheet").contains(".scrollDismissesKeyboard(.interactively)"))
    }
}
