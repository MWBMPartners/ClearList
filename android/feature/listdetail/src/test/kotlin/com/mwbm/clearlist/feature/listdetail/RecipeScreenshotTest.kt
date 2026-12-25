package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AtHome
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
 * ClearList V2's recipe library, recipe page, week plan and shopping preview in all five styles: light, dark, font scale 2
 * and right to left. The recipes are made up. src/test/screenshots/v2-<screen>/<style>-<variant>.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class RecipeScreenshotTest(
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
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, if (variant == "large") 2f else 1f),
                    LocalLayoutDirection provides if (variant == "rtl") LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
                }
            }
        }
        compose.captureRoot("src/test/screenshots/v2-$screen/${style.raw}-$variant.png")
    }

    private val document =
        RecipeDocument(
            title = "Lemon lentil soup",
            servings = 4,
            prepMinutes = 10,
            cookMinutes = 35,
            seq = 5,
            ingredients =
                listOf("300 g red lentils", "2 carrots, chopped", "1½ tbsp olive oil", "a squeeze of lemon")
                    .mapIndexed { index, line -> RecipeDocument.Ingredient.reading(line, "i${index + 1}") },
            steps = listOf(RecipeDocument.Step("s5", "Simmer the lentils and carrots until soft.", minutes = 25)),
        )
    private val soup = Recipe(name = "Lemon lentil soup", documentJson = document.encoded())
    private val plan = ClearList(name = "This week", layout = ProjectLayout.PROJECT, projectType = "meal_plan")

    @Test
    fun library() =
        capture("recipe-library") {
            val oats = Recipe(name = "Overnight oats with stewed plums", isFavourite = true)
            RecipeLibraryContent(
                LibraryUi(
                    listOf(plan),
                    listOf(soup, oats),
                    meals = mapOf(plan.id to 3),
                    times = mapOf(soup.id to "45 min"),
                    toBuy = mapOf(soup.id to 2, oats.id to 0),
                    home =
                        AtHome.Page(
                            listOf("rolled oats", "plums", "red lentils").map {
                                AtHome.Thing(it, "", AtHome.Thing.Level.ENOUGH, 2, 14, "2026-12-20")
                            },
                            isReady = true,
                        ),
                ),
                {},
                {},
                {},
                {},
                {},
                {},
                {},
            )
        }

    @Test
    fun page() =
        capture("recipe-page") {
            RecipeContent(RecipeUi(soup.name, mine = soup, document = document), 6, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }

    private val days = (21..27).map { "2026-12-$it" }

    private fun meal(
        day: String,
        slot: MealShopping.Slot,
        name: String,
        eaten: Boolean = false,
    ) = PlanMeal(
        MealPlanner.Meal(
            ListItem(id = UUID.randomUUID(), name = name, isChecked = eaten),
            PlannedMeal(day, slot, 4, link = name),
        ),
        name,
        MealPlanner.Source.Mine(soup),
        canCook = true,
    )

    private fun weekUi(): PlanUi {
        val today =
            listOf(
                meal("2026-12-22", MealShopping.Slot.LUNCH, "Overnight oats with stewed plums", eaten = true),
                meal("2026-12-22", MealShopping.Slot.DINNER, "Lemon lentil soup"),
            )
        return PlanUi(
            plan,
            days,
            "2026-12-22",
            today + meal("2026-12-24", MealShopping.Slot.DINNER, "Leftovers"),
            emptyList(),
            listOf(PlanList(UUID(0, 1), "This week shopping", 3)),
            canEdit = true,
            cookToday = today.takeLast(1),
        )
    }

    private val actions = PlanActions({}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {})

    @Test
    fun week() = capture("recipe-week") { MealPlanContent(weekUi(), actions) }

    @Test
    fun addMeal() =
        capture("meal-add") {
            val recipes = listOf(soup, Recipe(name = "Overnight oats with stewed plums", isFavourite = true))
            AddMealContent(AddMealUi(plans = listOf(plan), recipes = recipes, loaded = true), plan.id, {}, { _, _ -> }, day = days[0])
        }

    @Test
    fun addRecipe() =
        capture("meal-add-recipe") {
            AddMealContent(AddMealUi(recipes = listOf(soup), loaded = true), plan.id, {}, { _, _ -> }, soup.id, 4)
        }

    @Test
    fun meal() =
        capture("meal") {
            val ui = weekUi()
            MealContent(ui, ui.meals[1], {}, {}, {}, { _, _, _ -> }, {}, {}, {})
        }

    @Test
    fun repeatMeal() = capture("meal-repeat") { RepeatMealContent(days, days[0], {}, {}) }

    @Test
    fun shopping() =
        capture("recipe-shopping") {
            val list = ClearList(name = "Groceries", isSharedRemotely = true)
            val entries =
                MealShopping
                    .propose(
                        listOf(MealShopping.Meal("m", "2026-12-22", MealShopping.Slot.DINNER, document, 8)),
                        listOf(MealShopping.Item("a", "olive oil", null, null, userEdited = true)),
                        emptyList(),
                        com.mwbm.clearlist.core.featureslogic.RecipeMath.Convention.UK,
                    )!!
                    .entries
            val ui =
                ShoppingUi(
                    loaded = true,
                    lists = listOf(list),
                    target = list,
                    rows =
                        entries.map {
                            // The carrots are likely at home: apart, unticked and labelled.
                            val atHome = it.name.startsWith("carrot")
                            val thing = AtHome.Thing("carrots", "", AtHome.Thing.Level.ENOUGH, 2, 14, "2026-12-20")
                            ShoppingRow(
                                it,
                                if (it.kind == MealShopping.Kind.ADD) !atHome else null,
                                checkFirst = atHome,
                                thing = thing.takeIf { atHome },
                            )
                        },
                    unknown = listOf("Lemon lentil soup"),
                    // From a recipe onto a shared list: the longer of the two notices.
                    fromRecipe = true,
                )
            val foot: @Composable () -> Unit = { ShoppingButton(ui, "Groceries") {} }
            MealSheetPage("Add to Grocery List", "shopping-cancel", {}, "shopping-sheet", foot = foot) {
                ShoppingContent(ui, "Groceries", {}, {})
            }
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style ->
                listOf("light", "dark", "large", "rtl").map { arrayOf(style, it) }
            }
    }
}
