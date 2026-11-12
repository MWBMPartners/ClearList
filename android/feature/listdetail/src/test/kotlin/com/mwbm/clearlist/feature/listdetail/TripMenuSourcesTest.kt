package com.mwbm.clearlist.feature.listdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The trip items of the More menu against the Swift they come from (ViewsListDetailView.swift, holiday plan M5, design 6.2). */
class TripMenuSourcesTest {
    private val strings: Map<String, String> by lazy {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/values/strings.xml"))
                .getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private fun swift(file: String): String {
        var dir: File? = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null) {
            File(dir, "ios/Clearlist/$file").takeIf { it.exists() }?.let { return it.readText() }
            dir = dir.parentFile
        }
        error("ios/Clearlist/$file not found")
    }

    @Test
    fun `the trip menu items are iOS's words, symbols and identifiers`() {
        val screen = swift("ViewsListDetailView.swift")
        val table =
            listOf(
                listOf("list_make_trip", "Label(\"Make This a Trip\", systemImage: \"signpost.right.and.left\")", "Make This a Trip"),
                listOf("list_add_to_trip", "Label(\"Add to Trip…\", systemImage: \"suitcase\")", "Add to Trip…"),
            )
        for ((name, source, text) in table) {
            assertTrue("$name: `$source` isn't in ViewsListDetailView.swift", source in screen)
            assertEquals(name, text, strings[name])
        }
        assertTrue(".accessibilityIdentifier(\"list-make-trip\")" in screen && ".accessibilityIdentifier(\"list-add-to-trip\")" in screen)
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailScreen.kt").readText()
        assertTrue("tag = \"list-make-trip\"" in android && "tag = \"list-add-to-trip\"" in android)
        // The rule: personal lists and the owner's shared lists that aren't templates, archived, permanent or recurring.
        assertTrue(
            "!isReadOnlyShare && !list.isTemplate && !list.isArchived && !list.isPermanent && list.recurrenceFrequency == 0" in screen,
        )
        assertTrue("private var addToTripShown: Bool { !list.isSharedRemotely }" in screen)
    }
}
