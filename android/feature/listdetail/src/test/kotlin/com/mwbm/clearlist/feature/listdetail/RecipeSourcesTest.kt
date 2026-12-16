package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Import Recipe's words against the Swift they come from (ViewsRecipeImportSheet.swift, ViewsListDetailView.swift), so
 * a change on iOS fails here until Android follows. Strings are read from res/values/strings.xml and found, as Swift
 * writes them, in the source (a format's `%1$d` where Swift interpolates).
 */
class RecipeSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    private val sheet = "ViewsRecipeImportSheet.swift"
    private val screen = "ViewsListDetailView.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("menu_import_recipe", screen, "Label(\"Import Recipe…\", systemImage: \"fork.knife\")", "Import Recipe…"),
            listOf("recipe_title", sheet, ".navigationTitle(\"Import Recipe\")", "Import Recipe"),
            listOf("cancel", sheet, "BarButton(\"Cancel\", systemImage: \"xmark\") { dismiss() }", "Cancel"),
            listOf(
                "recipe_prompt",
                sheet,
                "Text(\"Paste a link to a recipe to import its ingredients\")",
                "Paste a link to a recipe to import its ingredients",
            ),
            listOf(
                "recipe_url_placeholder",
                sheet,
                "prompt: Text(\"https://example.com/recipe\")",
                "https://example.com/recipe",
            ),
            listOf("recipe_link_label", sheet, "TextField(\"Recipe link\", text: \$urlText", "Recipe link"),
            listOf("recipe_importing", sheet, ".accessibilityLabel(\"Importing\")", "Importing"),
            listOf("recipe_import", sheet, "Text(\"Import Recipe\")\n                            .accentButton", "Import Recipe"),
            listOf("recipe_prep", sheet, "Label(\"Prep: \\(prep)\", systemImage: \"clock\")", "Prep: %1\$s"),
            listOf("recipe_cook", sheet, "Label(\"Cook: \\(cook)\", systemImage: \"flame\")", "Cook: %1\$s"),
            listOf(
                "recipe_selected",
                sheet,
                "Text(\"\\(includedIngredients.count) of \\(recipe.ingredients.count) selected\")",
                "%1\$d of %2\$d selected",
            ),
            listOf("recipe_select_all", sheet, "? \"Deselect All\" : \"Select All\"", "Select All"),
            listOf("recipe_deselect_all", sheet, "? \"Deselect All\" : \"Select All\"", "Deselect All"),
        )

    @Test
    fun `Import Recipe's words are iOS's`() {
        for ((name, file, swiftText, text) in table) {
            assertTrue("$name: not in $file: $swiftText", swiftText in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `Add says Item for one ingredient and Items otherwise, as iOS inflects it`() {
        assertTrue("Text(\"Add ^[\\(includedIngredients.count) Item](inflect: true) to \\(list.name)\")" in swift(sheet))
        val xml = File("src/main/res/values/strings.xml").readText()
        val plural = xml.substringAfter("<plurals name=\"recipe_add\">").substringBefore("</plurals>")
        assertTrue(plural, "<item quantity=\"one\">Add %1\$d Item to %2\$s</item>" in plural)
        assertTrue(plural, "<item quantity=\"other\">Add %1\$d Items to %2\$s</item>" in plural)
    }

    @Test
    fun `the sheet draws the symbols iOS draws`() {
        val source = swift(sheet)
        for (symbol in listOf("fork.knife.circle", "person.2", "clock", "flame", "checkmark.circle.fill", "circle")) {
            assertTrue(symbol, "\"$symbol\"" in source)
        }
        assertTrue("systemImage: \"fork.knife\"" in swift(screen))
    }
}
