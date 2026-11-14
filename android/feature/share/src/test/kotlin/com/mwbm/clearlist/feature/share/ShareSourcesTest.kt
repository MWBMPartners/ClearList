package com.mwbm.clearlist.feature.share

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The share sheet's words against the Swift they come from (ios/ClearlistShare/ShareView.swift, the inbox's errors in
 * ios/Clearlist/UtilitiesAppGroup.swift and the redirect notice in ContentView.swift), so a change on iOS fails here
 * until Android follows.
 */
class ShareSourcesTest {
    private val document by lazy {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings.xml"))
    }

    private val strings: Map<String, String> by lazy {
        val nodes = document.getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private fun swift(file: String): String {
        var dir: File? = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/$file")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("ios/$file not found")
    }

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
                name == "share_dont_add" -> assertTrue(view.contains("\"Don’t add \\(item.name)\""))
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
