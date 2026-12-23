package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "Let the AI See My Lists" says the same on both phones: ServicesListAbout.swift and ViewsListAbout.swift against strings_list_about.xml. */
class ListAboutSourcesTest {
    private val strings: Map<String, String> by lazy {
        AndroidStrings.read("src/main/res/values/strings_list_about.xml") +
            AndroidStrings.read("../../core/designsystem/src/main/res/values/strings_list_access.xml")
    }
    private val service by lazy { IosSources.swift("ServicesListAbout.swift") }
    private val views by lazy { IosSources.swift("ViewsListAbout.swift") }

    /** iOS writes the value in the sentence; where, by string. */
    private val values =
        mapOf(
            "lists_about_sees_many" to "\\(seen)",
            "lists_about_kept_many" to "\\(kept)",
            "list_unlock_title" to "\\(name)",
            "lists_about_remove_word" to "\\(word)",
            "lists_about_remove_spoken" to "\\(list.name)",
        )

    /** Put together in iOS's code from parts: each is checked on the screen instead. */
    private val composed =
        setOf("lists_about_notice", "lists_about_on", "list_unlock_shared", "list_unlock_sensitive", "lists_about_edit_spoken")

    @Test
    fun `every string is iOS's text`() {
        val ios = service + views + IosSources.swift("ViewsListPurpose.swift")
        val problems =
            strings.filterNot { (name, _) -> name in composed }.filterNot { (name, text) ->
                val named = values[name]?.let { text.replace("%1\$s", it) } ?: text
                // Where iOS says "this iPhone", Android says "this phone".
                val swift = if (name == "list_private_footer") named.replace("this phone", "this iPhone") else named
                // iOS puts the space before what follows the counts inside its text.
                "\"$swift\"" in ios || "\" $swift\"" in ios
            }
        assertEquals(emptyMap<String, String>(), problems)
        assertEquals(56, strings.size)
    }

    @Test
    fun `the notice is iOS's three parts, item names included`() {
        val parts =
            listOf("noticeStart", "noticeItems", "noticeEnd").map {
                Regex("static let $it = \"([^\"]*)\"").find(service)!!.groupValues[1]
            }
        assertEquals(parts.joinToString(""), strings.getValue("lists_about_notice"))
    }

    @Test
    fun `the notice has one version, and says what the owner asked for`() {
        assertTrue("static let noticeVersion = 2" in service)
        assertEquals(2, com.mwbm.clearlist.core.data.inbox.ListAboutReader.NOTICE_VERSION)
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
        for (prefix in listOf("lists-about-words", "lists-about-remove", "lists-about-edit")) {
            assertTrue("iOS: $prefix", "accessibilityIdentifier(\"$prefix-\\(list.id)\")" in views)
            assertTrue("Android: $prefix", "\"$prefix-\${about.list}\"" in android)
        }
    }
}
