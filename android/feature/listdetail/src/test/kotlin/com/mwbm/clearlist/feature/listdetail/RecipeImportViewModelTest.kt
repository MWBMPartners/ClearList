package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.RecipePage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.EmptyCoroutineContext

/**
 * More ▸ Import Recipe (iOS `RecipeImportSheet`, ViewsRecipeImportSheet.swift) through its view model over Room, the
 * real repository and engine and its scripted server; pages come from a scripted fetch: the URL typed and fetched,
 * the reason there's no recipe, choosing ingredients, and adding them with the recipe kept, the sheet then closing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class RecipeImportViewModelTest : ViewModelTestBase() {
    private val pestoPage =
        """
        <script type="application/ld+json">
        {"@type": "Recipe", "name": "Pesto pasta", "recipeYield": "4", "prepTime": "PT10M", "cookTime": "PT15M",
         "recipeIngredient": ["400g spaghetti", "2 garlic cloves", "50g pine nuts", "Milk"]}
        </script>
        """.trimIndent()

    /** The URLs fetched, and a reply held back until released. */
    private val fetched = mutableListOf<String>()
    private var held: CompletableDeferred<Unit>? = null

    private suspend fun page(url: String): RecipePage {
        fetched += url
        // As the app's fetcher does: only https is fetched.
        if (!url.startsWith("https://")) return RecipePage.InvalidUrl
        held?.await()
        return when (url) {
            "https://example.com/pesto" -> RecipePage.Html(pestoPage)
            "https://example.com/blog" -> RecipePage.Html("<p>Just a story</p>")
            else -> RecipePage.FetchFailed("The request timed out.")
        }
    }

    private class Sheet(
        val vm: RecipeImportViewModel,
        val screen: Screen,
    )

    private suspend fun TestScope.sheet(
        list: ClearList = groceries,
        seed: Boolean = true,
    ): Sheet {
        val screen = screen(list) { store -> if (seed) store.insertList(list, listOf(milk, bread)) }
        val imports =
            RecipeImports(::page, screen.repository, RoomRememberedEmoji(screen.db), clock = { now }, parsing = EmptyCoroutineContext)
        val vm = RecipeImportViewModel(list.id, screen.store, screen.engine, screen.auth, imports)
        runCurrent()
        return Sheet(vm, screen)
    }

    @Test
    fun `a recipe page is read, its chosen ingredients go into the list with the recipe, and the sheet closes`() =
        runTest {
            val sheet = sheet()
            val vm = sheet.vm
            assertEquals(
                "Groceries",
                vm.state.value.list
                    ?.name,
            )
            assertFalse(vm.state.value.form.canImport)

            vm.typeUrl("example.com/pesto")
            held = CompletableDeferred()
            vm.importRecipe()
            runCurrent()
            assertTrue(vm.state.value.form.isLoading)
            // A second tap while it fetches asks for nothing more.
            vm.importRecipe()
            held?.complete(Unit)
            runCurrent()

            assertEquals(listOf("https://example.com/pesto"), fetched)
            val form = vm.state.value.form
            assertFalse(form.isLoading)
            assertEquals("Pesto pasta", form.recipe?.name)
            assertEquals(setOf(0, 1, 2, 3), form.included)

            vm.toggle(1)
            vm.add()
            runCurrent()

            assertTrue(vm.state.value.added)
            val added =
                sheet.screen.store
                    .items(groceries.key)
                    .filter { it.recipeSource == "Pesto pasta" }
                    .sortedBy { it.sortOrder }
            assertEquals(listOf("400g spaghetti", "50g pine nuts", "Milk"), added.map { it.name })
            assertEquals(listOf(2, 3, 4), added.map { it.sortOrder })
            val recipes =
                sheet.screen.db
                    .recipeDao()
                    .observeRecipes(PERSONAL_SCOPE, groceries.id)
                    .first()
            assertEquals(listOf("Pesto pasta"), recipes.map { it.name })
            // A personal list tells the server nothing.
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a page without a recipe, or one that can't be fetched, says why in red until the next try`() =
        runTest {
            val vm = sheet().vm
            vm.typeUrl("  example.com/blog ")
            vm.importRecipe()
            runCurrent()
            assertEquals("No recipe data found on this page.", vm.state.value.form.errorMessage)
            assertNull(vm.state.value.form.recipe)

            vm.typeUrl("https://example.com/slow")
            held = CompletableDeferred()
            vm.importRecipe()
            runCurrent()
            assertNull(vm.state.value.form.errorMessage)
            held?.complete(Unit)
            runCurrent()
            assertEquals("Could not fetch the page. Check your connection and try again.", vm.state.value.form.errorMessage)

            // http isn't fetched.
            vm.typeUrl("http://example.com/pesto")
            vm.importRecipe()
            runCurrent()
            assertEquals("The URL is not valid.", vm.state.value.form.errorMessage)
            assertEquals(listOf("https://example.com/blog", "https://example.com/slow", "http://example.com/pesto"), fetched)
        }

    @Test
    fun `nothing is fetched with only spaces typed, and nothing added with nothing chosen`() =
        runTest {
            val vm = sheet().vm
            vm.typeUrl(" \t ")
            vm.importRecipe()
            runCurrent()
            assertTrue(fetched.isEmpty())

            vm.typeUrl("example.com/pesto")
            vm.importRecipe()
            runCurrent()
            vm.toggleAll()
            runCurrent()
            assertTrue(
                vm.state.value.form.included
                    .isEmpty(),
            )
            vm.add()
            runCurrent()
            assertFalse(vm.state.value.added)
            vm.toggleAll()
            runCurrent()
            assertTrue(vm.state.value.form.allSelected)
        }

    @Test
    fun `on a shared list each ingredient reaches the members at once, with the feed saying added`() =
        runTest {
            val sheet = sheet(shared)
            val vm = sheet.vm
            vm.typeUrl("example.com/pesto")
            vm.importRecipe()
            runCurrent()
            vm.toggleAll()
            vm.toggle(3)
            vm.add()
            runCurrent()

            assertTrue(vm.state.value.added)
            assertEquals(listOf(Logged(ActivityAction.ADDED, "Milk")), backend.activity)
            assertEquals(listOf("Milk"), backend.upserted.map { (it["name"] as JsonPrimitive).content })
        }

    @Test
    fun `a list deleted or made view-only meanwhile closes the sheet and takes nothing`() =
        runTest {
            val sheet = sheet()
            val vm = sheet.vm
            vm.typeUrl("example.com/pesto")
            vm.importRecipe()
            runCurrent()
            sheet.screen.repository.deleteList(groceries)
            runCurrent()
            assertTrue(vm.state.value.isGone)
            vm.add()
            runCurrent()
            assertFalse(vm.state.value.added)

            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            assertTrue(
                sheet(viewing)
                    .vm.state.value.isGone,
            )
            assertTrue(
                sheet(groceries.copy(id = id(9)), seed = false)
                    .vm.state.value.isGone,
            )
        }
}
