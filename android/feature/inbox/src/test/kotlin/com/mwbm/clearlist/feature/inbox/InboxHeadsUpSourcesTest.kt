package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxFinding
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Heads Up group's words, symbols and identifiers against the Swift they come from (ViewsInboxHeadsUp.swift, ViewsInboxSheet.swift). */
class InboxHeadsUpSourcesTest {
    private val sheet by lazy { IosSources.swift("ViewsInboxSheet.swift") }
    private val headsUp by lazy { IosSources.swift("ViewsInboxHeadsUp.swift") }

    @Test
    fun `the group's words are the iOS views`() {
        val strings = AndroidStrings.read("src/main/res/values/strings_headsup.xml")
        assertEquals(6, strings.size)
        for ((name, text) in strings) {
            assertTrue("$name: \"$text\"", (sheet + headsUp).contains("\"$text\""))
        }
    }

    @Test
    fun `the identifiers are iOS ones`() {
        assertTrue(headsUp.contains("\"inbox-headsup-\\(finding.id)\""))
        assertTrue(headsUp.contains("\"inbox-headsup-open-\\(finding.id)\""))
        assertTrue(headsUp.contains("\"inbox-headsup-dismiss-\\(finding.id)\""))
        assertEquals("inbox-headsup-x", inboxHeadsUpTag("x"))
        assertEquals("inbox-headsup-open-x", inboxHeadsUpOpenTag("x"))
        assertEquals("inbox-headsup-dismiss-x", inboxHeadsUpDismissTag("x"))
    }

    @Test
    fun `every check has the iOS symbol or its Android twin`() {
        for (check in listOf("overlap", "arrival_gap", "missing_segment", "duplicate_receipt", "receipt_total", "recipe_suggestion")) {
            val finding = InboxFinding("$check:a", check, "digest", "x.", InboxFinding.Link("trip", "a"), listOf("a"))
            assertTrue(
                com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
                    .forSymbol(InboxHeadsUp.symbol(finding)) != null,
            )
        }
        assertTrue(headsUp.contains("case \"overlap\": return \"calendar.badge.exclamationmark\""))
    }
}
