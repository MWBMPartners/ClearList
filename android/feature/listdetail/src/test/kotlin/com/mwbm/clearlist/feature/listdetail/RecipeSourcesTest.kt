package com.mwbm.clearlist.feature.listdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Import Recipe's words against the Swift they come from (ViewsRecipeImportSheet.swift, ViewsListDetailView.swift), so
 * a change on iOS fails here until Android follows. Strings are read from res/values/strings.xml and found, as Swift
 * writes them, in the source (a format's `%1$d` where Swift interpolates).
 */
class RecipeSourcesTest {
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
        val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        var dir: File? = start
        while (dir != null) {
            val candidate = File(dir, "ios/Clearlist/$file")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("ios/Clearlist/$file not found above $start")
    }

    private val sheet = "ViewsRecipeImportSheet.swift"
    private val screen = "ViewsListDetailView.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("menu_import_recipe", screen, "Label(\"Import Recipe\", systemImage: \"fork.knife\")", "Import Recipe"),
            listOf("recipe_title", sheet, ".navigationTitle(\"Import Recipe\")", "Import Recipe"),
            listOf("cancel", sheet, "BarButton(\"Cancel\", systemImage: \"xmark\") { dismiss() }", "Cancel"),
            listOf(
                "recipe_prompt",
                sheet,
                "Text(\"Paste a recipe URL to import ingredients\")",
                "Paste a recipe URL to import ingredients",
            ),
            listOf(
                "recipe_url_placeholder",
                sheet,
                "TextField(\"https://example.com/recipe...\", text: \$urlText)",
                "https://example.com/recipe...",
            ),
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
            listOf("recipe_add", sheet, "Text(\"Add \\(includedIngredients.count) Items to \\(list.name)\")", "Add %1\$d Items to %2\$s"),
        )

    @Test
    fun `Import Recipe's words are iOS's`() {
        for ((name, file, swiftText, text) in table) {
            assertTrue("$name: not in $file: $swiftText", swiftText in swift(file))
            assertEquals(name, text, strings[name])
        }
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
