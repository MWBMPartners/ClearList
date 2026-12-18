package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxAppResult
import com.mwbm.clearlist.core.data.inbox.InboxCaptureTemp
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The in-app capture's words, identifiers and temporary-file prefixes against the Swift they come from (ViewsInboxCapture.swift and its services). */
class InboxCaptureSourcesTest {
    private val view by lazy { IosSources.swift("ViewsInboxCapture.swift") }
    private val capture by lazy { IosSources.swift("ServicesInboxAppCapture.swift") }
    private val result by lazy { IosSources.swift("ServicesInboxIntentCapture.swift") }
    private val outbox by lazy { IosSources.swift("ServicesInboxOutbox.swift") }

    @Test
    fun `the Add menus words are the iOS views`() {
        val strings = AndroidStrings.read("src/main/res/values/strings_capture.xml")
        assertEquals(5, strings.size)
        for ((name, text) in strings) {
            assertTrue("$name: \"$text\"", view.contains("\"$text\""))
        }
    }

    @Test
    fun `the identifiers are iOS ones`() {
        for (tag in listOf(INBOX_ADD_TAG, INBOX_ADD_FILES_TAG, INBOX_ADD_PHOTOS_TAG, INBOX_ADD_SCAN_TAG, INBOX_CAPTURE_STATUS_TAG)) {
            assertTrue(tag, view.contains("accessibilityIdentifier(\"$tag\")"))
        }
    }

    @Test
    fun `the results lines are the iOS ones`() {
        for (line in
            listOf(
                InboxAppResult.SMART_FILING_OFF,
                InboxAppResult.SIGN_IN,
                InboxAppResult.UNAVAILABLE,
                InboxAppResult.TOO_LARGE,
                InboxAppResult.UNSUPPORTED,
                InboxAppResult.FAILED,
                "Saved on device.",
                "Saved \\(savedCount) items on device.",
                " ClearList sends \\(savedCount == 1 ? \"it\" : \"them\") when it can.",
                " \\(missed) not saved.",
            )) {
            assertTrue(line, (result + outbox).contains(line))
        }
    }

    @Test
    fun `the temporary prefixes are iOS's and the one Android adds`() {
        assertTrue(capture.contains("static let prefixes = [\"${InboxCaptureTemp.PHOTO}\", \"${InboxCaptureTemp.SCAN}\"]"))
        assertEquals(listOf("inbox-photo-", "inbox-scan-", "inbox-file-"), InboxCaptureTemp.prefixes)
    }

    @Test
    fun `the channel is the Android twin of the iOS in app one`() {
        assertTrue(capture.contains("static let channel = \"ios_app\""))
        assertEquals("android_app", com.mwbm.clearlist.core.network.inbox.InboxEnvelope.CHANNEL_APP)
    }
}
