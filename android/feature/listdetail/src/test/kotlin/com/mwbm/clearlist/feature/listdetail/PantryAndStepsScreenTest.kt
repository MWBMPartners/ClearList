package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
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
import com.mwbm.clearlist.core.featureslogic.AtHome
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

    private fun move(
        grip: String,
        action: String,
    ) {
        val node = compose.onNodeWithContentDescription(grip).fetchSemanticsNode()
        compose.runOnUiThread { node.config[SemanticsActions.CustomActions].first { it.label == action }.action() }
        compose.waitForIdle()
    }

    @Test
    fun `at the same time, the suggestion, and a move that is refused`() {
        show { RecipeEditorFields(EditorState(null, RecipeDocument(), form)) { form = it(form) } }
        val second = "recipe-form-step-same-2"
        // A step's order stays behind its timer until it is asked for.
        compose.onNodeWithTag(second).assertDoesNotExist()
        press("recipe-form-step-timer-2")
        compose.onNodeWithTag(second).assertIsOff()
        press(second)
        compose.onNodeWithTag(second).assertIsOn()
        assertEquals(emptyList<String>(), form.steps[1].after)

        press("recipe-form-step-timer-3")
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
        move("Reorder Step 1", "Move Down")
        assertEquals(listOf(order[1], order[0], order[2]), form.steps.map { it.text })
        move("Reorder Step 3", "Move Up")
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
        val noted = Pantry.Entry("1", "Rice", "500 g", "2026-12-20")
        val ui = ShoppingUi(loaded = true, rows = entries.map { ShoppingRow(it, true, noted = noted) }, today = "2026-12-22")
        show { ShoppingContent(ui, "Groceries", {}, {}) }
        compose.onNodeWithText("200 g rice", useUnmergedTree = true).performScrollTo()
        compose.onNodeWithText("You may have this: 500 g, noted 2 days ago", substring = true).performScrollTo()
        compose.onNodeWithTag("shopping-row-rice").assertIsOn()
    }

    @Test
    fun `what is likely at home is apart, says Add, and waits for a tap`() {
        val document =
            RecipeDocument(title = "Rice", servings = 2, ingredients = listOf(RecipeDocument.Ingredient.reading("200 g rice", "i1")))
        val entry =
            MealShopping
                .propose(
                    listOf(MealShopping.Meal("m", "2026-12-22", MealShopping.Slot.DINNER, document, 2)),
                    emptyList(),
                    emptyList(),
                    com.mwbm.clearlist.core.featureslogic.RecipeMath.Convention.UK,
                )!!
                .entries
                .single()
        val thing = AtHome.Thing("rice", "", AtHome.Thing.Level.ENOUGH, 3, 30, "2026-12-19")
        val ui = ShoppingUi(loaded = true, rows = listOf(ShoppingRow(entry, false, checkFirst = true, thing = thing)))
        val flipped = mutableListOf<String>()
        show { ShoppingContent(ui, "Groceries", {}, { flipped += it }) }
        compose.onNodeWithText("CHECK FIRST", ignoreCase = true).performScrollTo()
        compose.onNodeWithText("To buy", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Add", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("usually lasts 30 days", substring = true).performScrollTo()
        compose.onNodeWithTag("shopping-row-rice").assertIsOff()
        press("shopping-row-rice")
        assertEquals(listOf(ui.rows.single().key), flipped)
    }

    @Test
    fun `what's at home says how long it lasts, and takes the person's word`() {
        val page =
            AtHome.Page(
                listOf(
                    AtHome.Thing("milk", "", AtHome.Thing.Level.ENOUGH, 2, 7, "2026-12-20"),
                    AtHome.Thing("eggs", "", AtHome.Thing.Level.LOW, 8, 10, "2026-12-14"),
                    AtHome.Thing("butter", "", AtHome.Thing.Level.LOW, 20, 21, "2026-12-02"),
                ),
                isReady = true,
            )
        val said = mutableListOf<String>()
        // The page scrolls itself: not inside the other tests' scrolling column.
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                PantryContent(
                    PantryUi(page, listed = setOf("butter")),
                    "2026-12-22",
                    {},
                    {},
                    {},
                    {},
                    {},
                    { name, gone -> said += "$name gone=$gone" },
                    { said += "buy $it" },
                )
            }
        }
        compose
            .onNodeWithText("Worked out from how often you buy things. An estimate, so check before you rely on it.")
            .assertExists()
        compose.onNodeWithText("Bought 2 days ago, usually lasts 7 days", useUnmergedTree = true).performScrollTo()
        compose.onNodeWithText("On your list").performScrollTo()
        compose.onNodeWithTag("pantry-buy-butter").assertDoesNotExist()
        press("pantry-buy-eggs")
        press("pantry-thing-milk")
        compose.onNodeWithTag("pantry-gone-milk").performClick()
        press("pantry-thing-eggs")
        compose.onNodeWithTag("pantry-still-eggs").performClick()
        assertEquals(listOf("buy eggs", "milk gone=true", "eggs gone=false"), said)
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
