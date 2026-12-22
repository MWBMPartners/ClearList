package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The sheet's words against the Swift they come from (ViewsInboxSheet.swift, ViewsInboxRow.swift, UtilitiesInboxSheetModel.swift and
 * the icon's in ViewsHomeView.swift), so a change on iOS fails here until Android follows. The words of `InboxSheetModel` are read
 * from its own source: every string it writes must be in the iOS model, apart from the few that are Android's own.
 */
class InboxSourcesTest {
    private val sheet by lazy { IosSources.swift("ViewsInboxSheet.swift") }
    private val row by lazy { IosSources.swift("ViewsInboxRow.swift") }
    private val model by lazy { IosSources.swift("UtilitiesInboxSheetModel.swift") }
    private val home by lazy { IosSources.swift("ViewsHomeView.swift") }
    private val status by lazy { IosSources.swift("ModelsInboxStatus.swift") }

    /** Swift writes a scalar as `\u{201C}`; Kotlin as `\u201C`. */
    private fun swiftText(source: String): String =
        Regex("""\\u\{([0-9A-Fa-f]{1,6})}""").replace(source) { String(Character.toChars(it.groupValues[1].toInt(16))) }

    private fun kotlinText(source: String): String =
        Regex("""\\u([0-9A-Fa-f]{4})""").replace(source) {
            it.groupValues[1]
                .toInt(16)
                .toChar()
                .toString()
        }

    @Test
    fun `the sheets words are the iOS views`() {
        val views = swiftText(sheet + row)
        for ((name, text) in AndroidStrings.read()) {
            when {
                // Android's own: iOS shows Quick Look, which has its words.
                name == "inbox_original_close" || name == "inbox_original_page" -> Unit
                else -> assertTrue("$name: \"$text\"", views.contains("\"$text\""))
            }
        }
    }

    @Test
    fun `the icons label is the models and the homes`() {
        assertTrue(model.contains("static let buttonLabel = \"${InboxSheetModel.BUTTON_LABEL}\""))
        assertTrue(home.contains("BarIcon(\"${InboxSheetModel.BUTTON_LABEL}\", systemImage: \"tray\")"))
        // Home sets the button's count and identifier through `inboxCount`, beside the badge (ViewsInboxSheet.swift).
        assertTrue(home.contains(".inboxCount("))
        assertTrue(sheet.contains("accessibilityIdentifier(\"inbox-button\")"))
        assertTrue(sheet.contains("accessibilityIdentifier(\"inbox-badge\")"))
        val homeStrings = AndroidStrings.read("../home/src/main/res/values/strings.xml")
        assertTrue(homeStrings.getValue("home_inbox") == InboxSheetModel.BUTTON_LABEL)
    }

    @Test
    fun `every word the model writes is the iOS models`() {
        val kotlin = File("src/main/kotlin/com/mwbm/clearlist/feature/inbox/InboxSheetModel.kt").readText()
        val swift = swiftText(model + status)
        // Whole string literals of four characters or more with no interpolation; the keys the model reads are code, not words,
        // and are in the iOS file too.
        val literals =
            Regex("\"((?:[^\"\\\\\\n]|\\\\.)*)\"")
                .findAll(kotlinText(kotlin))
                .map { it.groupValues[1] }
                .filter {
                    it.length >= 4 &&
                        '$' !in it &&
                        !it.startsWith("}")
                }.toSet()
        assertTrue("found only ${literals.size}", literals.size > 60)
        val missing = literals.filter { !swift.contains("\"$it\"") && !swift.contains(it) }
        assertTrue("not in the iOS model: $missing", missing.isEmpty())
    }

    @Test
    fun `the identifiers are iOS ones`() {
        val ids = swiftText(sheet + row)
        for (tag in listOf(
            INBOX_SHEET_TAG,
            INBOX_DONE_TAG,
            INBOX_EMPTY_TAG,
            INBOX_REFRESH_ERROR_TAG,
            inboxRowTag("\\(rowID)"),
            inboxStatusTag("\\(rowID)"),
            inboxConfirmTag("\\(id)"),
            inboxEditTag("\\(id)"),
            inboxSaveTag("\\(id)"),
            inboxCancelEditTag("\\(id)"),
            inboxDismissTag("\\(id)"),
            inboxUndoTag("\\(id)"),
            inboxKeptTag("\\(id)"),
            inboxQuestionTag("\\(id)"),
            inboxNewTripTag("\\(id)"),
            inboxOpenTag("\\(id)"),
            inboxOriginalTag("\\(rowID)"),
            inboxNoteTag("\\(rowID)"),
            inboxDismissCaptureTag("\\(rowID)"),
        )) {
            assertTrue(tag, ids.contains("\"$tag\""))
        }
        assertTrue(ids.contains("\"inbox-option-\\(trip.id.uuidString.lowercased())\""))
        assertTrue(ids.contains("\"inbox-field-\\(id)-\\(field.id)\""))
    }

    @Test
    fun `always do this and the rule note are iOS's`() {
        // S2-02: the button after Open and before Undo, the note under the flags, and the sentence once the rule is made.
        for (id in listOf("inbox-rules-note-\\(id)", "inbox-rules-always-\\(id)", "inbox-rules-saved-\\(id)")) {
            assertTrue(id, "accessibilityIdentifier(\"$id\")" in row)
        }
        assertTrue("Button(\"Always Do This\")" in row && "AccessibilityNotification.Announcement(\"Rule saved\")" in row)
        assertTrue("rule.explanation.isEmpty ? \"Saved as a rule.\" : rule.explanation" in row)
        assertTrue(
            row.indexOf("destination.buttonTitle") < row.indexOf("Always Do This") &&
                row.indexOf("Always Do This") < row.indexOf("Button(\"Undo\")"),
        )
        assertTrue(row.indexOf("flagNotes(action, id: id)") < row.indexOf("InboxRulesText.ruleNote(action)"))
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/inbox/InboxSheet.kt").readText()
        assertTrue(
            "\"inbox-rules-note-\$id\"" in android && "\"inbox-rules-always-\$id\"" in android && "\"inbox-rules-saved-\$id\"" in android,
        )
        assertTrue(com.mwbm.clearlist.core.network.inbox.InboxRulesText.SAVED_DEFAULT == "Saved as a rule.")
    }
}
