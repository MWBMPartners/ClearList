package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "Learn What My Lists Are For" says the same on both phones: ServicesListAbout.swift and ViewsListAbout.swift against strings_list_about.xml. */
class ListAboutSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read("src/main/res/values/strings_list_about.xml") }
    private val service by lazy { IosSources.swift("ServicesListAbout.swift") }
    private val views by lazy { IosSources.swift("ViewsListAbout.swift") }

    /** iOS writes the value in the sentence; where, by string. */
    private val values =
        mapOf(
            "lists_about_many" to "\\(read)",
            "lists_about_more" to "\\(waiting)",
            "lists_about_remove_word" to "\\(word)",
            "lists_about_remove_spoken" to "\\(list.name)",
        )

    @Test
    fun `every string is iOS's text`() {
        val ios = service + views
        val problems =
            strings.filterNot { (name, text) ->
                val swift = values[name]?.let { text.replace("%1\$s", it) } ?: text
                // iOS puts the space before "More to read" inside its text.
                "\"$swift\"" in ios || "\" $swift\"" in ios
            }
        assertEquals(emptyMap<String, String>(), problems)
        assertEquals(29, strings.size)
    }

    @Test
    fun `the notice has one version, and says what the owner asked for`() {
        assertTrue("static let noticeVersion = 1" in service)
        assertEquals(1, com.mwbm.clearlist.core.data.inbox.ListAboutReader.NOTICE_VERSION)
        val notice = strings.getValue("lists_about_notice")
        for (words in listOf("up to 12", "once", "may be shared with Anthropic", "By continuing, you consent")) {
            assertTrue(
                words,
                words in notice,
            )
        }
    }

    @Test
    fun `the identifiers are iOS's`() {
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/ListAboutSettings.kt").readText()
        for (id in listOf("lists-about", "lists-about-note", "lists-about-again", "lists-about-remove-all")) {
            assertTrue("iOS: $id", "accessibilityIdentifier(\"$id\")" in views)
            assertTrue("Android: $id", "\"$id\"" in android)
        }
        for (prefix in listOf("lists-about-words", "lists-about-remove")) {
            assertTrue("iOS: $prefix", "accessibilityIdentifier(\"$prefix-\\(list.id)\")" in views)
            assertTrue("Android: $prefix", "\"$prefix-\${about.list}\"" in android)
        }
    }
}
