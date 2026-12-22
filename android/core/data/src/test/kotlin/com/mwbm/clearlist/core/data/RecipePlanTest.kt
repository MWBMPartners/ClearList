package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealShoppingRecord
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.meal
import com.mwbm.clearlist.core.featureslogic.mealShopping
import com.mwbm.clearlist.core.featureslogic.withMeal
import com.mwbm.clearlist.core.featureslogic.withMealShopping
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.RecipeWire
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Recipes on a meal plan (iOS `RecipeSharingTests`, ClearlistTests/RecipeScreensTests.swift): the four recipe calls with
 * conflicts and private recipes, link ids that move, and the shopping list. [FakeBackend] stands in for the server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipePlanTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = FakeBackend()
    private val recipes = MemoryRecipes()

    private class MemoryRecipes : RecipeStore {
        val held = LinkedHashMap<UUID, Recipe>()

        override suspend fun all() = held.values.toList()

        override suspend fun recipe(id: UUID) = held[id]

        override suspend fun save(recipe: Recipe) {
            held[recipe.id] = recipe
        }

        override suspend fun delete(id: UUID) {
            held.remove(id)
        }

        override suspend fun adopt() = 0
    }

    private lateinit var engine: SharedListSyncEngine
    private lateinit var repository: ListRepository
    private val planner get() = MealPlanner(engine, repository)

    private val carbonaraDocument =
        RecipeDocument(
            title = "Carbonara",
            servings = 2,
            seq = 3,
            ingredients =
                listOf("200 g spaghetti", "2 eggs", "a little pepper").mapIndexed { index, line ->
                    RecipeDocument.Ingredient.reading(line, "i${index + 1}")
                },
        )

    private fun carbonara(revision: Int? = null): Recipe =
        Recipe(name = "Carbonara", documentJson = carbonaraDocument.encoded(), sharedRevision = revision)
            .also { recipes.held[it.id] = it }

    private fun TestScope.start() {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        engine = SharedListSyncEngine(auth, server, store, prefs, backgroundScope, recipes = recipes)
        repository = ListRepository(store, engine, auth)
        server.offline = true
        engine.configure()
        runCurrent()
        server.offline = false
        server.calls.clear()
    }

    private fun plan(shared: Boolean): ClearList {
        val list =
            ClearList(name = "Week", layout = ProjectLayout.PROJECT, projectType = "meal_plan", backupAccountScope = "user-a")
        return (if (shared) shared(list) else list).also(store::put)
    }

    private fun shared(list: ClearList) =
        list.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER, shareOwnerId = "user-a")

    private fun stored(list: ClearList) = store.lists.getValue(list.id)

    private fun items(list: ClearList) = store.items[list.id].orEmpty()

    private fun sent(path: String) = server.projectCalls.last { it.first == path }.second

    private fun ok(body: String) = HttpResponse(200, body)

    private fun low(id: UUID) = id.toString().lowercase()

    @Test
    fun `saving reports a conflict and keeps the old revision`() =
        runTest(UnconfinedTestDispatcher()) {
            val recipe = carbonara()
            start()
            var reply = """{"status":"saved","revision":1}"""
            server.projectReply = { ok(reply) }
            assertTrue(engine.projectLinks.recipes.publish(recipe.id))
            assertEquals(1, recipes.held.getValue(recipe.id).sharedRevision)
            assertEquals(JsonPrimitive(0), sent(RecipeWire.SAVE_PATH)["p_revision"])
            reply = """{"status":"conflict","revision":3}"""
            assertFalse(engine.projectLinks.recipes.publish(recipe.id))
            assertEquals(1, recipes.held.getValue(recipe.id).sharedRevision)
        }

    @Test
    fun `keeping mine saves over the server's revision, taking theirs replaces the recipe`() =
        runTest(UnconfinedTestDispatcher()) {
            val recipe = carbonara(revision = 1)
            start()
            val theirs = assertNotNull(carbonaraDocument.copy(title = "Theirs").encoded())
            server.projectReply = { path ->
                if (path == RecipeWire.READ_PATH) {
                    ok("""{"revision":3,"mine":true,"document":$theirs,"dietaryWithheld":false}""")
                } else {
                    ok("""{"status":"saved","revision":4}""")
                }
            }
            engine.projectLinks.recipes.resolve(recipe.id, keepMine = true)
            assertEquals(JsonPrimitive(3), sent(RecipeWire.SAVE_PATH)["p_revision"])
            assertEquals(4, recipes.held.getValue(recipe.id).sharedRevision)
            assertEquals("Carbonara", recipes.held.getValue(recipe.id).name)
            engine.projectLinks.recipes.resolve(recipe.id, keepMine = false)
            assertEquals("Theirs", recipes.held.getValue(recipe.id).name)
            assertEquals(3, recipes.held.getValue(recipe.id).sharedRevision)
        }

    @Test
    fun `a personal plan links on the device and names the meal`() =
        runTest(UnconfinedTestDispatcher()) {
            val list = plan(shared = false)
            val recipe = carbonara()
            start()
            val made = planner.planRecipe(list, recipe, "2026-12-26", MealShopping.Slot.DINNER, 4)
            assertFalse(made.asks)
            assertEquals("Carbonara", made.item.name)
            assertEquals(low(made.linkId), made.item.meal?.link)
            assertEquals(listOf(made.linkId), stored(list).projectLinks.map { it.id })
            assertTrue(server.projectCalls.isEmpty())
        }

    @Test
    fun `a shared plan keeps a recipe private until its author says`() =
        runTest(UnconfinedTestDispatcher()) {
            val list = plan(shared = true)
            val recipe = carbonara()
            start()
            val link = UUID.randomUUID()
            var share = "none"
            server.projectReply = { path ->
                when (path) {
                    RecipeWire.SAVE_PATH -> ok("""{"status":"saved","revision":1}""")
                    ProjectWire.ADD_PATH -> ok("""{"linkId":"${low(link)}","added":true}""")
                    ProjectWire.LINKS_PATH ->
                        ok(
                            """{"canEdit":true,"links":[{"id":"${low(link)}","role":"menu","state":"open","kind":"recipe",
                               "targetId":"${low(recipe.id)}","name":"Carbonara"}]}""",
                        )
                    RecipeWire.LINKED_PATH ->
                        ok(
                            """{"recipes":[{"linkId":"${low(link)}","recipeId":"${low(recipe.id)}","name":"Carbonara",
                               "revision":1,"mine":true,"share":"$share"}]}""",
                        )
                    RecipeWire.SHARE_PATH -> ok("""{"share":"recipe"}""").also { share = "recipe" }
                    else -> HttpResponse(404, "")
                }
            }
            val made = planner.planRecipe(list, recipe, "2026-12-26", MealShopping.Slot.DINNER, null)
            assertTrue(made.asks)
            assertEquals(MealPlanner.PRIVATE_NAME, made.item.name)
            assertEquals(low(link), made.item.meal?.link)
            assertTrue(stored(list).projectLinks.isEmpty())
            planner.share(list, MealPlanner.meals(items(list)), RecipeWire.Share.RECIPE, recipe.name, link)
            assertEquals("Carbonara", items(list).single().name)
            assertEquals(JsonPrimitive("recipe"), sent(RecipeWire.SHARE_PATH)["p_share"])
        }

    @Test
    fun `someone else's private recipe has no name`() =
        runTest(UnconfinedTestDispatcher()) {
            val list = plan(shared = true)
            start()
            val meal = PlannedMeal("2026-12-26", MealShopping.Slot.DINNER, link = UUID.randomUUID().toString())
            store.items[list.id] = mutableListOf(assertNotNull(ListItem(name = MealPlanner.PRIVATE_NAME).withMeal(meal)))
            val planned = MealPlanner.meals(items(list)).single()
            val source = MealPlanner.source(list, planned.meal, MealPlanner.Server(), emptyMap())
            assertEquals(MealPlanner.Source.Unavailable, source)
            assertEquals("Private recipe", MealPlanner.title(planned, source))
        }

    @Test
    fun `sharing a plan moves its meals and shopping items to the new link ids`() =
        runTest(UnconfinedTestDispatcher()) {
            val list = plan(shared = false)
            val shopping = ClearList(name = "Shop", backupAccountScope = "user-a").also(store::put)
            val recipe = carbonara()
            start()
            planner.planRecipe(list, recipe, "2026-12-26", MealShopping.Slot.DINNER, 4)
            val shoppingLink = engine.projectLinks.linkShoppingList(shopping.id, list.id)
            val record = MealShoppingRecord("k", "eggs", null, null, link = low(shoppingLink))
            store.items[shopping.id] = mutableListOf(assertNotNull(ListItem(name = "eggs").withMealShopping(record)))

            val newRecipe = UUID.randomUUID()
            val newShopping = UUID.randomUUID()
            server.projectReply = { path ->
                when (path) {
                    RecipeWire.SAVE_PATH -> ok("""{"status":"saved","revision":1}""")
                    ProjectWire.ADD_PATH -> {
                        val isRecipe =
                            server.projectCalls
                                .last()
                                .second
                                .containsKey("p_recipe")
                        ok("""{"linkId":"${low(if (isRecipe) newRecipe else newShopping)}"}""")
                    }
                    ProjectWire.LINKS_PATH -> ok("""{"canEdit":true,"links":[]}""")
                    else -> ok("""{"recipes":[]}""")
                }
            }
            store.put(shared(stored(list)))
            engine.projectLinks.uploadPending(list.id)
            runCurrent()

            assertTrue(stored(list).projectLinks.isEmpty())
            assertEquals(1, recipes.held.getValue(recipe.id).sharedRevision)
            assertEquals(low(newRecipe), items(list).single().meal?.link)
            assertEquals(low(newShopping), items(shopping).single().mealShopping?.link)
        }

    @Test
    fun `stopping sharing keeps the recipe links under their ids, but not someone else's recipe`() =
        runTest(UnconfinedTestDispatcher()) {
            val list = plan(shared = true)
            start()
            val mine = UUID.randomUUID()
            val mineRecipe = UUID.randomUUID()
            val theirs = UUID.randomUUID()

            fun row(
                link: UUID,
                target: UUID,
            ) = """{"id":"${low(link)}","role":"menu","state":"open","kind":"recipe","targetId":"${low(target)}","name":"Pie"}"""
            server.projectReply = { path ->
                when (path) {
                    ProjectWire.LINKS_PATH ->
                        ok("""{"canEdit":true,"links":[${row(mine, mineRecipe)},${row(theirs, UUID.randomUUID())}]}""")
                    RecipeWire.LINKED_PATH ->
                        ok(
                            """{"recipes":[{"linkId":"${low(theirs)}","recipeId":"${low(UUID.randomUUID())}","name":"Pie",
                               "revision":1,"mine":false}]}""",
                        )
                    else -> HttpResponse(404, "")
                }
            }
            engine.projectLinks.recipes.refresh(list.id)
            assertTrue(engine.projectLinks.readBeforeUnsharing(list.id))
            engine.projectLinks.keepOnDevice(list.id)
            assertEquals(
                listOf(LocalProjectLink(mine, ProjectRole.MENU, LocalProjectLink.Kind.RECIPE, mineRecipe)),
                stored(list).projectLinks,
            )
        }

    @Test
    fun `the shopping list is a suggestion and keeps a person's own items`() =
        runTest(UnconfinedTestDispatcher()) {
            val shopping = ClearList(name = "Shop", backupAccountScope = "user-a").also(store::put)
            start()
            val own = ListItem(name = "eggs", quantity = 12.0)
            store.items[shopping.id] = mutableListOf(own)
            val link = UUID.randomUUID()

            fun meals(servings: Int) = listOf(MealShopping.Meal("m", "2026-12-26", MealShopping.Slot.DINNER, carbonaraDocument, servings))
            val lists = MealShoppingList(engine, repository, RememberedEmoji { emptyMap() })
            val first = assertNotNull(MealShoppingList.proposal(meals(4), items(shopping), link))
            assertEquals(listOf(own), items(shopping), "nothing is written by proposing")
            assertEquals(MealShopping.Kind.KEEP_EDITED, first.entries.first { it.name == "eggs" }.kind)
            lists.apply(first.entries, stored(shopping), link)
            assertEquals(3, items(shopping).size)
            assertEquals(12.0, items(shopping).first { it.id == own.id }.quantity)
            val pasta = items(shopping).first { it.name == "spaghetti" }
            assertEquals(400.0 to "g", pasta.quantity to pasta.unit)
            assertEquals(low(link), pasta.mealShopping?.link)

            val again = assertNotNull(MealShoppingList.proposal(meals(4), items(shopping), link))
            assertTrue(again.entries.all { it.kind == MealShopping.Kind.ON_LIST || it.kind == MealShopping.Kind.KEEP_EDITED })
            val fewer = assertNotNull(MealShoppingList.proposal(meals(2), items(shopping), link))
            assertEquals(MealShopping.Kind.CHANGE, fewer.entries.first { it.name == "spaghetti" }.kind)
        }
}
