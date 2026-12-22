package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.MealShoppingList
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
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
import com.mwbm.clearlist.core.model.ProjectLayout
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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Recipes on a meal plan (iOS `RecipeSharingTests`, ClearlistTests/RecipeScreensTests.swift): the four recipe calls with
 * conflicts and private recipes, link ids that move, and the shopping list. [FakeBackend] stands in for the server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class RecipePlanTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeBackend()
    private lateinit var db: ClearlistDatabase
    private lateinit var store: RoomListStore
    private lateinit var recipes: RoomRecipeStore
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

    private suspend fun carbonara(revision: Int? = null): Recipe =
        Recipe(name = "Carbonara", documentJson = carbonaraDocument.encoded(), sharedRevision = revision).also { recipes.save(it) }

    private suspend fun held(recipe: Recipe) = recipes.recipe(recipe.id)!!

    @After
    fun close() = db.close()

    private suspend fun TestScope.start() {
        db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
        store = RoomListStore(db)
        recipes = RoomRecipeStore(db)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        engine =
            SharedListSyncEngine(
                auth,
                server,
                RoomSharedListStore(db),
                InMemoryPreferenceStore(),
                backgroundScope,
                recipes = recipes,
            )
        repository = ListRepository(store, engine, auth)
        server.offline = true
        engine.configure()
        runCurrent()
        server.offline = false
        server.calls.clear()
    }

    private suspend fun plan(
        shared: Boolean,
        vararg items: ListItem,
    ): ClearList {
        val list =
            ClearList(name = "Week", layout = ProjectLayout.PROJECT, projectType = "meal_plan", backupAccountScope = "user-a")
        return (if (shared) shared(list) else list).also { store.insertList(it, items.toList()) }
    }

    private fun shared(list: ClearList) =
        list.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER, shareOwnerId = "user-a")

    /** The list's copy on this device, whether or not it has become a shared one since. */
    private suspend fun stored(list: ClearList) = store.copies(list.id).single()

    private suspend fun items(list: ClearList) = store.items(stored(list).key)

    private fun sent(path: String) = server.projectCalls.last { it.first == path }.second

    private fun ok(body: String) = HttpResponse(200, body)

    private fun low(id: UUID) = id.toString().lowercase()

    @Test
    fun `saving reports a conflict and keeps the old revision`() =
        runTest {
            start()
            val recipe = carbonara()
            var reply = """{"status":"saved","revision":1}"""
            server.projectReply = { ok(reply) }
            assertTrue(engine.projectLinks.recipes.publish(recipe.id))
            assertEquals(1, held(recipe).sharedRevision)
            assertEquals(JsonPrimitive(0), sent(RecipeWire.SAVE_PATH)["p_revision"])
            reply = """{"status":"conflict","revision":3}"""
            assertFalse(engine.projectLinks.recipes.publish(recipe.id))
            assertEquals(1, held(recipe).sharedRevision)
        }

    @Test
    fun `keeping mine saves over the server's revision, taking theirs replaces the recipe`() =
        runTest {
            start()
            val recipe = carbonara(revision = 1)
            val theirs = checkNotNull(carbonaraDocument.copy(title = "Theirs").encoded())
            server.projectReply = { path ->
                if (path == RecipeWire.READ_PATH) {
                    ok("""{"revision":3,"mine":true,"document":$theirs,"dietaryWithheld":false}""")
                } else {
                    ok("""{"status":"saved","revision":4}""")
                }
            }
            engine.projectLinks.recipes.resolve(recipe.id, keepMine = true)
            assertEquals(JsonPrimitive(3), sent(RecipeWire.SAVE_PATH)["p_revision"])
            assertEquals(4, held(recipe).sharedRevision)
            assertEquals("Carbonara", held(recipe).name)
            engine.projectLinks.recipes.resolve(recipe.id, keepMine = false)
            assertEquals("Theirs", held(recipe).name)
            assertEquals(3, held(recipe).sharedRevision)
        }

    @Test
    fun `a personal plan links on the device and names the meal`() =
        runTest {
            start()
            val list = plan(shared = false)
            val recipe = carbonara()
            val made = planner.planRecipe(list, recipe, "2026-12-26", MealShopping.Slot.DINNER, 4)
            assertFalse(made.asks)
            assertEquals("Carbonara", made.item.name)
            assertEquals(low(made.linkId), made.item.meal?.link)
            assertEquals(listOf(made.linkId), stored(list).projectLinks.map { it.id })
            assertTrue(server.projectCalls.isEmpty())
        }

    @Test
    fun `a shared plan keeps a recipe private until its author says`() =
        runTest {
            start()
            val list = plan(shared = true)
            val recipe = carbonara()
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
        runTest {
            start()
            val meal = PlannedMeal("2026-12-26", MealShopping.Slot.DINNER, link = UUID.randomUUID().toString())
            val list = plan(shared = true, checkNotNull(ListItem(name = MealPlanner.PRIVATE_NAME).withMeal(meal)))
            val planned = MealPlanner.meals(items(list)).single()
            val source = MealPlanner.source(list, planned.meal, MealPlanner.Server(), emptyMap())
            assertEquals(MealPlanner.Source.Unavailable, source)
            assertEquals("Private recipe", MealPlanner.title(planned, source))
        }

    @Test
    fun `sharing a plan moves its meals and shopping items to the new link ids`() =
        runTest {
            start()
            val list = plan(shared = false)
            val shopping = ClearList(name = "Shop", backupAccountScope = "user-a").also { store.insertList(it, emptyList()) }
            val recipe = carbonara()
            planner.planRecipe(list, recipe, "2026-12-26", MealShopping.Slot.DINNER, 4)
            val shoppingLink = engine.projectLinks.linkShoppingList(shopping.id, list.id)
            val record = MealShoppingRecord("k", "eggs", null, null, link = low(shoppingLink))
            repository.addItems(shopping) { _, _ -> listOf(checkNotNull(ListItem(name = "eggs").withMealShopping(record))) }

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
            val planned = items(list)
            val personal = stored(list)
            store.edit(personal.key) { deleteList() }
            store.insertList(shared(personal), planned)
            engine.projectLinks.uploadPending(list.id)
            runCurrent()

            assertTrue(stored(list).projectLinks.isEmpty())
            assertEquals(1, held(recipe).sharedRevision)
            assertEquals(low(newRecipe), items(list).single().meal?.link)
            assertEquals(low(newShopping), items(shopping).single().mealShopping?.link)
        }

    @Test
    fun `the shopping list is a suggestion and keeps a person's own items`() =
        runTest {
            start()
            val own = ListItem(name = "eggs", quantity = 12.0)
            val shopping = ClearList(name = "Shop", backupAccountScope = "user-a").also { store.insertList(it, listOf(own)) }
            val link = UUID.randomUUID()

            fun meals(servings: Int) = listOf(MealShopping.Meal("m", "2026-12-26", MealShopping.Slot.DINNER, carbonaraDocument, servings))
            val lists = MealShoppingList(engine, repository, RememberedEmoji { emptyMap() })
            val first = checkNotNull(MealShoppingList.proposal(meals(4), items(shopping), link))
            assertEquals("nothing is written by proposing", listOf(own.id), items(shopping).map { it.id })
            assertEquals(MealShopping.Kind.KEEP_EDITED, first.entries.first { it.name == "eggs" }.kind)
            lists.apply(first.entries, stored(shopping), link)
            assertEquals(3, items(shopping).size)
            assertEquals(12.0, items(shopping).first { it.id == own.id }.quantity, 0.0)
            val pasta = items(shopping).first { it.name == "spaghetti" }
            assertEquals(400.0 to "g", pasta.quantity to pasta.unit)
            assertEquals(low(link), pasta.mealShopping?.link)

            val again = checkNotNull(MealShoppingList.proposal(meals(4), items(shopping), link))
            assertTrue(again.entries.all { it.kind == MealShopping.Kind.ON_LIST || it.kind == MealShopping.Kind.KEEP_EDITED })
            val fewer = checkNotNull(MealShoppingList.proposal(meals(2), items(shopping), link))
            assertEquals(MealShopping.Kind.CHANGE, fewer.entries.first { it.name == "spaghetti" }.kind)
        }
}
