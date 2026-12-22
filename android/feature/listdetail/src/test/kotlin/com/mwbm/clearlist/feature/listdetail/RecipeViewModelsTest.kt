package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.database.RoomRecipeStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

/** The shopping list from a week's plan (iOS `ShoppingSheet`): a preview that writes nothing until it is confirmed. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RecipeViewModelsTest : ViewModelTestBase() {
    private val today = LocalDate.of(2026, 10, 28)
    private val days = (0L until 7L).map { MealWeek.day(LocalDate.of(2026, 10, 26).plusDays(it)) }
    private val plan =
        ClearList(id = id(3), name = "Week", layout = ProjectLayout.PROJECT, projectType = "meal_plan", createdAt = t0, updatedAt = t0)
    private val document =
        RecipeDocument(
            title = "Bean stew",
            servings = 2,
            seq = 2,
            ingredients =
                listOf("200 g beans", "2 carrots").mapIndexed { index, line ->
                    RecipeDocument.Ingredient.reading(line, "i${index + 1}")
                },
        )
    private val stew = Recipe(id = id(30), name = "Bean stew", documentJson = document.encoded())

    private class Sheet(
        val vm: ShoppingViewModel,
        val screen: Screen,
    )

    private suspend fun TestScope.sheet(
        target: ClearList = groceries,
        onList: List<ListItem> = emptyList(),
    ): Sheet {
        val screen =
            screen(target) { store ->
                store.insertList(plan, emptyList())
                store.insertList(target, onList)
                RoomRecipeStore(this).save(stew)
            }
        MealPlanner(screen.engine, screen.repository).planRecipe(plan, stew, MealWeek.day(today), MealShopping.Slot.DINNER, 4)
        val vm =
            ShoppingViewModel(
                screen.store,
                screen.repository,
                screen.engine,
                screen.auth,
                RoomRememberedEmoji(screen.db),
                Clock.fixed(now, ZoneOffset.UTC),
            )
        backgroundScope.launch { vm.state.collect {} }
        vm.start(ShoppingFor.Week(plan.id, days))
        advanceUntilIdle()
        vm.target(target.id)
        advanceUntilIdle()
        return Sheet(vm, screen)
    }

    private suspend fun Sheet.onList(list: ClearList = groceries) =
        screen.store
            .visibleItems(screen.auth.accountScope)
            .first()[list.key]
            .orEmpty()

    @Test
    fun `the preview writes nothing`() =
        runTest {
            val sheet = sheet()
            assertEquals(
                listOf("beans", "carrots"),
                sheet.vm.state.value.rows
                    .map { it.entry.name }
                    .sorted(),
            )
            assertEquals(2, sheet.vm.state.value.chosen)
            assertEquals(emptyList<ListItem>(), sheet.onList())
        }

    @Test
    fun `confirming adds once, however often the button is tapped, and again adds nothing`() =
        runTest {
            val sheet = sheet()
            sheet.vm.apply("Shopping")
            sheet.vm.apply("Shopping")
            advanceUntilIdle()
            assertTrue(sheet.vm.state.value.done)
            assertEquals(2, sheet.onList().size)
            assertEquals(400.0, sheet.onList().first { it.name == "beans" }.quantity, 0.0)
            assertEquals(0, sheet.vm.state.value.chosen)
            sheet.vm.apply("Shopping")
            advanceUntilIdle()
            assertEquals(2, sheet.onList().size)
        }

    @Test
    fun `an amount the person changed is kept`() =
        runTest {
            val own = ListItem(id = id(40), name = "beans", quantity = 3.0, createdAt = t0)
            val sheet = sheet(onList = listOf(own))
            val row =
                sheet.vm.state.value.rows
                    .first { it.entry.name == "beans" }
            assertEquals(MealShopping.Kind.KEEP_EDITED, row.entry.kind)
            assertNull(row.ticked)
            sheet.vm.apply("Shopping")
            advanceUntilIdle()
            assertEquals(
                3.0,
                sheet
                    .onList()
                    .first { it.id == own.id }
                    .quantity,
                0.0,
            )
            assertEquals(2, sheet.onList().size)
        }

    @Test
    fun `losing permission after the preview writes nothing`() =
        runTest {
            val party = shared.copy(listType = ListType.GROCERY)
            val sheet = sheet(party)
            assertEquals(
                party.id,
                sheet.vm.state.value.target
                    ?.id,
            )
            assertTrue(checkNotNull(sheet.vm.state.value.target).isSharedRemotely)
            val shown = sheet.vm.state.value
            sheet.screen.store.edit(party.key) { saveList(it.copy(shareRole = ShareRole.VIEWER)) }
            sheet.vm.apply("Shopping")
            advanceUntilIdle()
            assertTrue(shown.chosen > 0)
            assertEquals(emptyList<ListItem>(), sheet.onList(party))
        }
}
