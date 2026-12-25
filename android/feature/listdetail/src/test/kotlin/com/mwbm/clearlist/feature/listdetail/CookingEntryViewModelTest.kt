package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.database.RoomRecipeStore
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.RecipeWire
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Cooking opened from the recipe page and the plan page (iOS `cookingSection` and `cook`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CookingEntryViewModelTest : ViewModelTestBase() {
    private val today = LocalDate.of(2026, 10, 28)
    private val plan =
        ClearList(id = id(3), name = "Week", layout = ProjectLayout.PROJECT, projectType = "meal_plan", createdAt = t0, updatedAt = t0)
    private val document =
        RecipeDocument(
            title = "Bean stew",
            servings = 2,
            seq = 2,
            steps = listOf(RecipeDocument.Step("s1", "Simmer the beans.", minutes = 20)),
        )
    private val stew = Recipe(id = id(30), name = "Bean stew", documentJson = document.encoded())
    private val flatbread =
        Recipe(id = id(31), name = "Flatbread", documentJson = RecipeDocument(title = "Flatbread", servings = 4).encoded())
    private val cooking = CookingLauncher()

    private suspend fun TestScope.kitchen(): Screen =
        screen(groceries) { store ->
            store.insertList(plan, emptyList())
            store.insertList(groceries, emptyList())
            RoomRecipeStore(this).save(stew)
            RoomRecipeStore(this).save(flatbread)
        }

    private fun TestScope.recipePage(
        screen: Screen,
        recipeId: UUID,
        sharedName: String? = null,
    ): RecipeViewModel {
        val vm =
            RecipeViewModel(
                recipeId,
                sharedName,
                screen.store,
                RoomRecipeStore(screen.db),
                screen.engine,
                screen.auth,
                Clock.fixed(now, ZoneOffset.UTC),
                cooking,
            )
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        return vm
    }

    private fun TestScope.planPage(screen: Screen): MealPlanViewModel {
        val vm =
            MealPlanViewModel(
                plan.id,
                screen.store,
                screen.repository,
                screen.engine,
                screen.auth,
                Clock.fixed(now, ZoneOffset.UTC),
                cooking,
                DeviceZone { phoneZone },
            )
        backgroundScope.launch { vm.state.collect {} }
        vm.shown()
        advanceUntilIdle()
        return vm
    }

    private suspend fun Screen.planToday(
        recipe: Recipe,
        slot: MealShopping.Slot,
        servings: Int?,
    ) {
        MealPlanner(engine, repository).planRecipe(plan, recipe, MealWeek.day(today), slot, servings)
    }

    @Test
    fun `the recipe page cooks its recipe for the servings chosen on it, with no plan`() =
        runTest {
            val vm = recipePage(kitchen(), stew.id)
            vm.startCooking(6)
            val request = checkNotNull(cooking.request.value)
            assertEquals(listOf("Bean stew" to 6), request.dishes.map { it.document.title to it.servings })
            assertNull(request.planId)
        }

    @Test
    fun `a recipe with no steps opens nothing`() =
        runTest {
            recipePage(kitchen(), flatbread.id).startCooking(null)
            assertNull(cooking.request.value)
        }

    @Test
    fun `someone else's recipe is cooked from what the server sent`() =
        runTest {
            val screen = kitchen()
            backend.projectReply = { path ->
                if (path == RecipeWire.READ_PATH) {
                    HttpResponse(200, """{"revision":1,"mine":false,"document":${JsonPrimitive(document.encoded())}}""")
                } else {
                    HttpResponse(404, "")
                }
            }
            recipePage(screen, id(77), sharedName = "Bean stew").startCooking(null)
            val request = checkNotNull(cooking.request.value)
            assertEquals(listOf("Bean stew" to null), request.dishes.map { it.document.title to it.servings })
        }

    @Test
    fun `a time of day cooks today's uneaten meals with steps, for the plan`() =
        runTest {
            val screen = kitchen()
            screen.planToday(stew, MealShopping.Slot.DINNER, 4)
            screen.planToday(flatbread, MealShopping.Slot.DINNER, null)
            val vm = planPage(screen)
            val ui = checkNotNull(vm.state.value)
            // The recipe with no steps isn't offered.
            assertEquals(listOf("Bean stew"), ui.cookToday.map { it.title })
            assertEquals(listOf(true, false), ui.meals.sortedByDescending { it.canCook }.map { it.canCook })
            vm.cookToday(MealShopping.Slot.LUNCH)
            advanceUntilIdle()
            assertNull(cooking.request.value)
            vm.cookToday(MealShopping.Slot.DINNER)
            advanceUntilIdle()
            val request = checkNotNull(cooking.request.value)
            assertEquals(listOf("Bean stew" to 4), request.dishes.map { it.document.title to it.servings })
            assertEquals(plan.id, request.planId)
            assertNull(checkNotNull(vm.state.value).cookingProblem)
        }

    @Test
    fun `today's meals are offered whichever week shows, and an eaten one isn't`() =
        runTest {
            val screen = kitchen()
            screen.planToday(stew, MealShopping.Slot.DINNER, 4)
            val vm = planPage(screen)
            vm.moveWeek(2)
            advanceUntilIdle()
            assertEquals(emptyList<PlanMeal>(), checkNotNull(vm.state.value).meals)
            assertEquals(1, checkNotNull(vm.state.value).cookToday.size)
            val item =
                screen.store
                    .visibleItems(screen.auth.accountScope)
                    .first()
                    .getValue(plan.key)
                    .single()
            screen.store.edit(plan.key) { saveItem(item.copy(isChecked = true)) }
            advanceUntilIdle()
            assertEquals(emptyList<PlanMeal>(), checkNotNull(vm.state.value).cookToday)
        }

    @Test
    fun `a shopping list says how much is still to buy`() =
        runTest {
            val screen = kitchen()
            val list = screen.repository.createList(ClearList(name = "Groceries"))
            screen.store.edit(list.key) {
                saveItem(ListItem(id = id(91), name = "Lentils"))
                saveItem(ListItem(id = id(92), name = "Lemons", isChecked = true))
            }
            screen.store.edit(plan.key) {
                saveList(
                    plan.copy(
                        projectLinks =
                            listOf(
                                LocalProjectLink(role = ProjectRole.SHOPPING, kind = LocalProjectLink.Kind.LIST, target = list.id),
                            ),
                    ),
                )
            }
            assertEquals(listOf(PlanList(list.id, "Groceries", 1)), checkNotNull(planPage(screen).state.value).shoppingLists)
        }

    @Test
    fun `a shared recipe that can't be read is left out and said so`() =
        runTest {
            val screen = kitchen()
            screen.planToday(stew, MealShopping.Slot.DINNER, 4)
            screen.planToday(flatbread, MealShopping.Slot.DINNER, null)
            // The flatbread becomes someone else's: its link is the server's, and the read is refused.
            val link =
                checkNotNull(
                    screen.store
                        .activeLists(screen.auth.accountScope)
                        .first()
                        .first { it.id == plan.id }
                        .projectLinks
                        .firstOrNull { it.target == flatbread.id },
                )
            screen.store.edit(plan.key) { list -> saveList(list.copy(projectLinks = list.projectLinks - link)) }
            RoomRecipeStore(screen.db).delete(flatbread.id)
            backend.projectReply = { path ->
                if (path == RecipeWire.LINKED_PATH) {
                    HttpResponse(
                        200,
                        """{"recipes":[{"linkId":"${link.id}","recipeId":"${id(88)}","name":"Flatbread","revision":1,"mine":false}]}""",
                    )
                } else {
                    HttpResponse(404, "")
                }
            }
            val vm = planPage(screen)
            assertEquals(2, checkNotNull(vm.state.value).cookToday.size)
            vm.cookToday(MealShopping.Slot.DINNER)
            advanceUntilIdle()
            assertEquals(CookingProblem.LEFT_OUT, checkNotNull(vm.state.value).cookingProblem)
            assertEquals(listOf("Bean stew"), checkNotNull(cooking.request.value).dishes.map { it.document.title })
            cooking.close()
            val shared = checkNotNull(vm.state.value).cookToday.single { it.title == "Flatbread" }
            vm.cookMeal(shared.id)
            advanceUntilIdle()
            assertEquals(CookingProblem.NOTHING_TO_FOLLOW, checkNotNull(vm.state.value).cookingProblem)
            assertNull(cooking.request.value)
            assertTrue(!checkNotNull(vm.state.value).opening)
        }

    @Test
    fun `today is the phone's day, not the clock's`() =
        runTest {
            val screen = kitchen()
            screen.planToday(stew, MealShopping.Slot.DINNER, 4)
            // 10:00 UTC on the 28th is already the 29th fourteen hours east.
            phoneZone = ZoneOffset.ofHours(14)
            assertEquals(emptyList<PlanMeal>(), checkNotNull(planPage(screen).state.value).cookToday)
        }
}
