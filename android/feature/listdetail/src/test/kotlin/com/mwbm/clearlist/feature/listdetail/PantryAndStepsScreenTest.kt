package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The step order in the recipe editor, the pantry, and "You may have this": what they say and do. Made-up data. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class PantryAndStepsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var form by mutableStateOf(
        RecipeForm(
            title = "Pasta",
            steps = listOf(RecipeForm.Step("Boil water"), RecipeForm.Step("Chop onions"), RecipeForm.Step("Cook pasta")),
        ),
    )

    private fun show(content: @Composable () -> Unit) =
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) { content() }
            }
        }

    private fun press(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun `at the same time, the suggestion, and a move that is refused`() {
        show { RecipeEditorFields(EditorState(null, RecipeDocument(), form)) { form = it(form) } }
        val second = "recipe-form-step-same-2"
        compose.onNodeWithTag(second).assertIsOff()
        press(second)
        compose.onNodeWithTag(second).assertIsOn()
        assertEquals(emptyList<String>(), form.steps[1].after)

        compose.onNodeWithText("Suggested: Also wait for step 1").performScrollTo()
        assertEquals(null, form.steps[2].after)
        press("recipe-form-step-suggestion-3")
        assertEquals(listOf(form.steps[0].key, form.steps[1].key), form.steps[2].after)
        compose.onNodeWithText("Starts after steps 1 and 2").performScrollTo()

        press("recipe-form-step-after-3")
        press("recipe-form-step-after-3-2")
        assertEquals(listOf(form.steps[0].key), form.steps[2].after)

        compose.onNodeWithText("Usual order: after step 2").performScrollTo()

        // Step 1 can move down past a step it has nothing to do with. Step 3 then can't go above the step it starts after:
        // nothing changes and the screen says why.
        val order = form.steps.map { it.text }
        compose.onNodeWithContentDescription("More for Step 1").performScrollTo().performClick()
        compose.onNodeWithText("Move Down").performClick()
        assertEquals(listOf(order[1], order[0], order[2]), form.steps.map { it.text })
        compose.onNodeWithContentDescription("More for Step 3").performScrollTo().performClick()
        compose.onNodeWithText("Move Up").performClick()
        assertEquals(listOf(order[1], order[0], order[2]), form.steps.map { it.text })
        compose
            .onNodeWithText(
                "Step 3 starts after step 2, so it has to stay below it. Change “Can start after…” to move it.",
            ).performScrollTo()
    }

    @Test
    fun `a shopping line says what may be at home and stays ticked`() {
        val document =
            RecipeDocument(title = "Rice", servings = 2, ingredients = listOf(RecipeDocument.Ingredient.reading("200 g rice", "i1")))
        val entries =
            MealShopping
                .propose(
                    listOf(MealShopping.Meal("m", "2026-12-22", MealShopping.Slot.DINNER, document, 2)),
                    emptyList(),
                    emptyList(),
                    com.mwbm.clearlist.core.featureslogic.RecipeMath.Convention.UK,
                )!!
                .entries
        val ui = ShoppingUi(loaded = true, rows = entries.map { ShoppingRow(it, true) })
        val noted = Pantry.Entry("1", "Rice", "500 g", "2026-12-20")
        show { ShoppingContent(ui, "Shopping", {}, {}, have = mapOf("rice" to noted), today = "2026-12-22") }
        compose.onNodeWithText("200 g · You may have this: 500 g, noted 2 days ago", substring = true).performScrollTo()
        compose.onNodeWithTag("shopping-row-rice").assertIsOn()
    }

    private fun words(
        file: String,
        list: String = "words",
    ): List<JsonObject> =
        Json
            .parseToJsonElement(IosSources.read("ClearlistTests/$file"))
            .jsonObject
            .getValue(list)
            .jsonArray
            .map { it.jsonObject }

    @Test
    fun `the pantry's words are iOS's`() {
        val cases = words("PantryVectors.json")
        val got = mutableListOf<Pair<String, String>>()
        compose.setContent {
            got.clear()
            for (case in cases) {
                val entry = case.getValue("entry").jsonObject

                fun text(key: String) = entry.getValue(key).jsonPrimitive.content
                val made = Pantry.Entry(text("id"), text("name"), text("quantity"), text("day"))
                val today = case.getValue("today").jsonPrimitive.content
                got += pantryDetail(made, today) to pantryMayHave(made, today)
            }
        }
        compose.waitForIdle()
        assertEquals(
            cases.map { it.getValue("detail").jsonPrimitive.content to it.getValue("mayHave").jsonPrimitive.content },
            got,
        )
    }
}
