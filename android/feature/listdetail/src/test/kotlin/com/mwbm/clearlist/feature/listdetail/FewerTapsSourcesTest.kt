package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The list screen's F3 shortcuts (docs/plans/designs/F3-fewer-taps-everywhere.md §3) against the Swift they come from, so a
 * change on iOS fails here until Android follows: More ▸ Rename with its "Rename List" prompt ("Rename Template" on a
 * template), and Return in the add bar reading a typed amount.
 */
class FewerTapsSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private val listScreen: String by lazy { IosSources.swift("ViewsListDetailView.swift") }

    private val kotlin: String by lazy {
        File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail")
            .walkTopDown()
            .filter { it.extension == "kt" }
            .joinToString("\n") { it.readText() }
    }

    /** Each string: its name, the Swift text in ViewsListDetailView.swift, and the Android text. */
    private val table =
        listOf(
            listOf("menu_rename_list", "Label(\"Rename…\", systemImage: \"pencil\")", "Rename…"),
            listOf(
                "rename_alert_title",
                ".alert(list.isTemplate ? \"Rename Template\" : \"Rename List\", isPresented: \$showRename)",
                "Rename List",
            ),
            listOf("rename_alert_field", "TextField(list.isTemplate ? \"Template name\" : \"List name\", text: \$renameText)", "List name"),
            listOf("rename_alert_save", "Button(\"Save\")", "Save"),
            // On a template, the same prompt in the template's words.
            listOf(
                "rename_template_alert_title",
                ".alert(list.isTemplate ? \"Rename Template\" : \"Rename List\", isPresented: \$showRename)",
                "Rename Template",
            ),
            listOf(
                "rename_template_alert_field",
                "TextField(list.isTemplate ? \"Template name\" : \"List name\", text: \$renameText)",
                "Template name",
            ),
        )

    @Test
    fun `More's Rename and its prompt are iOS's words, found in the list screen`() {
        val problems =
            table.mapNotNull { (name, snippet, value) ->
                when {
                    strings[name] != value -> "$name is ${strings[name]}, not $value"
                    snippet !in listScreen -> "ViewsListDetailView.swift doesn't have $snippet"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test
    fun `Rename comes first in the section with Icon & Colour, not on a view-only copy, with iOS's identifier`() {
        val section = listScreen.substringAfter("if !isReadOnlyShare {\n                Section {")
        assertTrue("Rename opens the section", section.indexOf("Label(\"Rename…\"") in 0 until section.indexOf("Label(\"Icon & Colour…\""))
        assertTrue("accessibilityIdentifier(\"list-rename\")" in listScreen)
        assertTrue("tag = \"list-rename\"," in kotlin)
        val menu = kotlin.substringAfter("// Rename, Icon & Colour, Import Recipe, Scan Receipt and the budget")
        assertTrue("if (!content.isReadOnly)" in menu.substringBefore("R.string.menu_rename_list"))
        assertTrue(menu.indexOf("R.string.menu_rename_list") < menu.indexOf("R.string.menu_icon_colour"))
    }

    @Test
    fun `a blank name changes nothing, on both`() {
        assertTrue("guard !isReadOnlyShare, !name.isEmpty else { return }" in listScreen)
        val model = File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailViewModel.kt").readText()
        assertTrue("repository.rename(list, name)" in model)
    }

    @Test
    fun `Return in the add bar reads a typed amount, as iOS's submit does`() {
        assertTrue("let typed = TypedAmount.parse(text)" in listScreen)
        assertTrue("private func submit()" in listScreen && "{ submit() }" in listScreen)
        assertTrue("onSubmit = { if (actions.addTyped(text)) added() }" in kotlin)
        assertTrue("TypedAmount.parse(text)" in kotlin)
    }
}
