package com.mwbm.clearlist.feature.listdetail

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.Recipe
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** What the meal plan's page and sheets do when touched (iOS `MealPlanPage`, `AddMealSheet` and `MealSheet`). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rGB-w400dp-h1600dp")
class MealPlanPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val plan = ClearList(name = "Meal plan", layout = ProjectLayout.PROJECT, projectType = "meal_plan")
    private val days = (21..27).map { "2026-12-$it" }
    private val done = mutableListOf<String>()

    private fun meal(
        day: String,
        name: String,
    ) = PlanMeal(
        MealPlanner.Meal(ListItem(id = UUID.randomUUID(), name = name), PlannedMeal(day, MealShopping.Slot.DINNER, 2)),
        name,
        MealPlanner.Source.None,
        canCook = true,
    )

    private val soup = meal("2026-12-25", "Soup")
    private val pie = meal("2026-12-25", "Fish pie")

    private fun page(
        week: List<String> = days,
        canEdit: Boolean = true,
    ) {
        val ui = PlanUi(plan, week, "2026-12-25", listOf(soup, pie), emptyList(), emptyList(), canEdit, cookToday = listOf(soup, pie))
        val actions =
            PlanActions(
                onBack = {},
                onDetails = {},
                onEdit = {},
                onShare = {},
                onOpenAsList = {},
                onWeek = {},
                onThisWeek = { done += "this week" },
                onAdd = { done += "add $it" },
                onOpenMeal = { done += "open" },
                onMoveDay = { _, by -> done += "move $by" },
                onRemove = { done += "remove" },
                onOpenList = {},
                onShopping = {},
                onCookToday = { done += "cook ${it.id}" },
            )
        show { MealPlanContent(ui, actions) }
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) =
        compose.setContent { ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { content() } }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun `today's first meal of a time of day has the one Cook button, and an empty day can be added to`() {
        page()
        compose.onNodeWithText("This Week").assertExists()
        compose.onNodeWithText("21 Dec to 27 Dec", substring = true).assertExists()
        tap("plan-cook-dinner")
        tap("plan-add-2026-12-22")
        tap("plan-meal-Soup")
        assertEquals(listOf("cook dinner", "add 2026-12-22", "open"), done)
    }

    @Test
    fun `holding a meal offers to move or remove it`() {
        page()
        compose.onNodeWithTag("plan-meal-Soup").performTouchInput { longClick() }
        compose.onNodeWithText("Move a Day Later").performClick()
        compose.onNodeWithTag("plan-meal-Soup").performTouchInput { longClick() }
        compose.onNodeWithText("Remove…").performClick()
        assertEquals(listOf("move 1", "remove"), done)
    }

    @Test
    fun `another week is named, with the way back`() {
        page(week = (28..31).map { "2026-12-$it" } + (1..3).map { "2027-01-0$it" })
        compose.onNodeWithText("Next Week").assertExists()
        tap("plan-today")
        assertEquals(listOf("this week"), done)
    }

    @Test
    fun `a tap on a recipe plans it, and so does a meal by its name`() {
        val choices = mutableListOf<MealChoice>()
        val recipe = Recipe(name = "Soup")
        show {
            AddMealContent(
                AddMealUi(plans = listOf(plan), recipes = listOf(recipe), loaded = true),
                plan.id,
                {},
                { choice, _ -> choices += choice },
                day = days[1],
            )
        }
        compose.onNodeWithTag("meal-name-save").assertIsNotEnabled()
        tap("meal-slot-lunch")
        tap("meal-pick-Soup")
        compose.onNodeWithTag("meal-name").performScrollTo().performTextInput("Leftovers")
        tap("meal-name-save")
        val edit = MealEdit(days[1], MealShopping.Slot.LUNCH, null)
        assertEquals(listOf(MealChoice(plan.id, recipe.id, "", edit), MealChoice(plan.id, null, "Leftovers", edit)), choices)
    }

    @Test
    fun `a meal's time and servings are changed and saved`() {
        val saved = mutableListOf<MealEdit>()
        val ui = PlanUi(plan, days, days[4], listOf(soup), emptyList(), emptyList(), canEdit = true)
        show { MealContent(ui, soup, {}, { saved += it }, {}, { _, _, _ -> }, {}, {}, {}) }
        tap("meal-slot-snack")
        tap("meal-servings-Increment")
        compose.onNodeWithTag("meal-save").performClick()
        assertEquals(listOf(MealEdit("2026-12-25", MealShopping.Slot.SNACK, 3)), saved)
    }

    @Test
    fun `someone only looking can change nothing`() {
        val ui = PlanUi(plan, days, days[4], listOf(soup), emptyList(), emptyList(), canEdit = false)
        show { MealContent(ui, soup, {}, {}, {}, { _, _, _ -> }, {}, {}, {}) }
        compose.onNodeWithTag("meal-slot-snack").assertIsNotEnabled()
        compose.onNodeWithTag("meal-servings-Increment").assertIsNotEnabled()
        compose.onNodeWithTag("meal-save").assertDoesNotExist()
        compose.onNodeWithTag("meal-remove").assertDoesNotExist()
    }
}
