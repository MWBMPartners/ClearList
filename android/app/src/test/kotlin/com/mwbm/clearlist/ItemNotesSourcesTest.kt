package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the iOS Item Details notes field (ViewsItemDetailSheet.swift, f190d964) that the Android field follows: the
 * `item-notes` identifier, a line limit of three with no upper bound, and the scroll that keeps the caret above
 * the keyboard (iOS scrolls only while the caret is at the end of the text; Android follows the caret anywhere).
 */
class ItemNotesSourcesTest {
    private val ios: String by lazy {
        val root = IosSources.inputDir()
        File(root, "Clearlist/ViewsItemDetailSheet.swift").readText()
    }

    @Test
    fun `iOS notes field is item-notes, three lines and no cap, scrolled to the caret above the keyboard`() {
        assertTrue(ios.contains(".accessibilityIdentifier(\"item-notes\")"))
        assertTrue(ios.contains(".lineLimit(3...)"))
        assertFalse(ios.contains(".lineLimit(3...6)"))
        assertTrue(ios.contains("proxy.scrollTo(Self.notesScrollID, anchor: nil)"))
        assertTrue(ios.contains("private func followNotesCaret(_ proxy: ScrollViewProxy) {"))
        assertTrue(ios.contains("guard notesFocused, notesCaretAtEnd else { return }"))
        assertTrue(ios.contains(".scrollDismissesKeyboard(.interactively)"))
    }
}
