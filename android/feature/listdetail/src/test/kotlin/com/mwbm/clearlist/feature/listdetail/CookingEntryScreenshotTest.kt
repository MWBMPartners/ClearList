package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * Where cooking starts from, on the recipe page and the week plan, in all five styles, light and dark. The recipes are made
 * up. src/test/screenshots/v2-cook-<screen>/<style>-<variant>.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class CookingEntryScreenshotTest(
    private val style: ClearlistStyle,
    private val variant: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = variant == "dark") {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
            }
        }
        compose.captureRoot("src/test/screenshots/v2-cook-$screen/${style.raw}-$variant.png")
    }

    private val document =
        RecipeDocument(
            title = "Lemon lentil soup",
            servings = 4,
            seq = 2,
            ingredients = listOf(RecipeDocument.Ingredient.reading("300 g red lentils", "i1")),
            steps = listOf(RecipeDocument.Step("s2", "Simmer the lentils until soft.", minutes = 25)),
        )
    private val soup = Recipe(name = "Lemon lentil soup", documentJson = document.encoded())
    private val plan = ClearList(name = "This week", layout = ProjectLayout.PROJECT, projectType = "meal_plan")

    @Test
    fun page() =
        capture("page") {
            RecipeContent(RecipeUi(soup.name, mine = soup, document = document), null, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }

    @Test
    fun plan() =
        capture("plan") {
            val days = (21..27).map { "2026-12-$it" }

            fun meal(
                slot: MealShopping.Slot,
                name: String,
            ) = PlanMeal(
                MealPlanner.Meal(ListItem(id = UUID.randomUUID(), name = name), PlannedMeal("2026-12-22", slot, 4)),
                name,
                MealPlanner.Source.None,
                canCook = true,
            )
            val meals = listOf(meal(MealShopping.Slot.LUNCH, "Flatbread"), meal(MealShopping.Slot.DINNER, "Lemon lentil soup"))
            MealPlanContent(
                PlanUi(
                    plan,
                    days,
                    "2026-12-22",
                    meals,
                    emptyList(),
                    emptyList(),
                    canEdit = true,
                    cookToday = meals,
                    cookingProblem = CookingProblem.LEFT_OUT,
                ),
                PlanActions({}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}),
            )
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf("light", "dark").map { arrayOf(style, it) } }
    }
}
