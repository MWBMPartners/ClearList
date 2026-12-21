package com.mwbm.clearlist.feature.receipts

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one-time AI notice and the personal-key line against ServicesAIScanNotice.swift (GDPR sweep DEV-01 and DEV-04), so a
 * change to the wording on iOS fails here until Android follows.
 */
class AiScanNoticeSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }
    private val swift: String by lazy { IosSources.swift("ServicesAIScanNotice.swift") }

    private fun literal(name: String): String {
        val match = Regex("""static let $name = "(.*)"""").find(swift)
        return requireNotNull(match) { "ServicesAIScanNotice.swift has no $name" }.groupValues[1]
    }

    @Test
    fun `the notice's words are iOS's`() {
        val table =
            mapOf(
                "ai_notice_title" to "title",
                "ai_notice_message" to "message",
                "ai_notice_continue" to "continueButton",
                "ai_notice_on_device" to "onDeviceButton",
                "review_personal_key" to "personalKeyLine",
            )
        val problems =
            table.mapNotNull { (name, swiftName) ->
                literal(swiftName).takeIf { it != strings[name] }?.let { "$name is ${strings[name]}, iOS says $it" }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test
    fun `the notice says what it must, and both apps mark it for the owner`() {
        val message = strings.getValue("ai_notice_message")
        assertTrue("Anthropic" in message && "Settings" in message)
        assertTrue("photo" in message && "extracted text" in message)
        assertTrue("may still be shared" in message && "By continuing, you agree" in message)
        assertTrue("blacked out" !in message)
        assertEquals("Read with AI", strings.getValue("ai_notice_title"))
        assertTrue(!strings.getValue("ai_notice_title").endsWith("?"))
        assertTrue("OWNER REVIEW" in swift)
        val xml = java.io.File("src/main/res/values/strings.xml").readText()
        assertTrue("OWNER REVIEW" in xml)
    }
}
