package com.mwbm.clearlist.feature.share

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The share sheet's words against the Swift they come from (ios/ClearlistShare/ShareView.swift, the inbox's errors in
 * ios/Clearlist/UtilitiesAppGroup.swift and the redirect notice in ContentView.swift), so a change on iOS fails here
 * until Android follows.
 */
class ShareSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.read(file)

    @Test
    fun `the sheet's words are ShareView's`() {
        val view = swift("ClearlistShare/ShareView.swift")
        val inbox = swift("Clearlist/UtilitiesAppGroup.swift")
        for ((name, text) in strings) {
            when {
                name == "share_account_changed" -> assertTrue(text, inbox.contains("\"$text\""))
                name.startsWith("share_redirected") -> Unit
                // Android only: iOS shows the system's own description of why its inbox couldn't be written.
                name == "share_booking_not_saved" -> Unit
                // Android only: the confirm sheet before a smart-filing share writes the Smart Inbox outbox.
                name.startsWith("share_inbox_confirm") -> Unit
                // The "n left out" counts: iOS interpolates the report's number into the same words (SmartInboxShareModel.finish).
                name == "share_inbox_left_too_large" ->
                    assertTrue(
                        text,
                        view.contains(
                            "\"" + text.replace("%1\$d", "\\(report.tooLarge)") + "\"",
                        ),
                    )
                name == "share_inbox_left_unsupported" ->
                    assertTrue(
                        text,
                        view.contains(
                            "\"" + text.replace("%1\$d", "\\(report.unsupported)") + "\"",
                        ),
                    )
                name == "share_inbox_left_not_saved" ->
                    assertTrue(text, view.contains("\"" + text.replace("%1\$d", "\\(report.skipped + report.failed)") + "\""))
                name == "share_dont_add" -> assertTrue(view.contains("\"Don't add \\(item.name)\""))
                name == "share_add_named" -> assertTrue(view.contains("\"Add \\(item.name)\""))
                else -> assertTrue("$name: \"$text\"", view.contains("\"$text\""))
            }
        }
    }

    @Test
    fun `the redirect notice is the app's`() {
        val content = swift("Clearlist/ContentView.swift")
        assertTrue(content.contains("notice = (\"Added to \\(fallback.name)\","))
        assertTrue(content.contains("from Siri or the Share sheet went to \\(fallback.name): the list"))
        assertTrue(content.contains("was deleted, archived or is read-only."))
    }
}
