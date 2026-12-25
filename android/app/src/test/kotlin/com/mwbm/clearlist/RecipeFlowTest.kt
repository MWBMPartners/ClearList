package com.mwbm.clearlist

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.di.TestServer
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

/**
 * Recipes on the app's Hilt graph (M12k): a shared recipe's link (`clearlist://recipe?code=…`, ContentView.swift `handleRecipeLink`)
 * reads the recipe and its ingredients from the server (scripted), adds them to Groceries and opens it, or says why it
 * couldn't in "Couldn't Import Recipe"; and More ▸ Import Recipe opens its sheet over the list, which refuses an http
 * address before anything is fetched.
 */
@HiltAndroidTest
// A phone's height, so the list shows both rows.
@Config(application = HiltTestApplication::class, qualifiers = "w402dp-h874dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class RecipeFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var testServer: TestServer

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** Every request the scripted server answered. */
    private val asked = CopyOnWriteArrayList<String>()

    /** The shared recipes: ABCD1234 is Banana bread; any other code isn't there. */
    private val recipes =
        HttpTransport { request, _ ->
            val url = request.url
            asked += "${request.method} ${url.encodedPath}?${url.encodedQuery}"
            when (url.encodedPath) {
                "/rest/v1/recipes" ->
                    if (url.queryParameter("share_code") == "eq.ABCD1234") {
                        HttpResponse(
                            200,
                            """[{"id":"r-1","title":"Banana bread","servings":8,"share_code":"ABCD1234","author_id":"a","save_count":0,"import_count":3}]""",
                        )
                    } else {
                        HttpResponse(200, "[]")
                    }
                "/rest/v1/recipe_ingredients" ->
                    HttpResponse(
                        200,
                        """[{"id":"i-1","name":"2 ripe bananas","normalized_name":"banana","grocery_category":"fruit & veg","is_optional":false,"sort_order":0},
                           {"id":"i-2","name":"Self-raising flour","normalized_name":"flour","quantity":250,"unit":"g","grocery_category":"bakery","is_optional":false,"sort_order":1}]""",
                    )
                else -> HttpResponse(404, "")
            }
        }

    @Before
    fun start() {
        hilt.inject()
        testServer.script(recipes)
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun groceries() =
        runBlocking { lists.allLists() }
            .map { it.toDomain() }
            .single()

    private fun stored() = runBlocking { items.items("", groceries().id) }.map { it.toDomain() }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
    }

    private fun open(link: String) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
    }

    @Test
    fun `a shared recipe's link adds its ingredients to Groceries and opens it`() {
        launch()
        open("clearlist://recipe?code=ABCD1234")
        waitFor { shows("Import this shared recipe") }
        assertTrue(asked.isEmpty())
        compose.onNodeWithText("Import recipe").performClick()
        waitFor { stored().size == 2 }
        val added = stored().sortedBy { it.sortOrder }
        assertEquals(listOf("2 ripe bananas", "Self-raising flour"), added.map { it.name })
        assertEquals(listOf(1.0, 250.0), added.map { it.quantity })
        assertEquals(listOf("each", "g"), added.map { it.unit })
        assertEquals(listOf(AisleCategory.PRODUCE, AisleCategory.BAKERY), added.map { it.category })
        assertTrue(added.all { it.recipeSource == "Banana bread" })
        // Groceries opens on its rows, each "from" the recipe.
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() && shows("Self-raising flour") }
        assertTrue(compose.onAllNodesWithText("Banana bread").fetchSemanticsNodes().size >= 2)
        // Read with the anon key; signed out, the import isn't counted.
        assertEquals(
            listOf(
                "GET /rest/v1/recipes?share_code=eq.ABCD1234&select=*",
                "GET /rest/v1/recipe_ingredients?recipe_id=eq.r-1&order=sort_order.asc&select=*",
            ),
            asked,
        )
    }

    @Test
    fun `a recipe link for a recipe that isn't there says so, and adds nothing`() {
        launch()
        open("clearlist://recipe?code=NOPE")
        waitFor { shows("Import this shared recipe") }
        assertTrue(asked.isEmpty())
        compose.onNodeWithText("Import recipe").performClick()
        waitFor { shows("Couldn't Import Recipe") }
        compose.onNodeWithText("Supabase error 404: Recipe not found (code: NOPE)").assertExists()
        compose.onNodeWithText("OK").performClick()
        waitFor { !shows("Couldn't Import Recipe") }
        assertTrue(stored().isEmpty())
    }

    @Test
    fun `More's Import Recipe opens its sheet over the list, and an http address is refused before anything is fetched`() {
        launch()
        open("clearlist://list?id=${groceries().id}")
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNode(hasText("Import Recipe…") and hasAnyAncestor(isPopup())).performClick()
        waitFor { shows("Its ingredients are read from the page, and you choose which go on Groceries.") }

        compose.onNodeWithTag("recipe-url").performTextInput("http://example.com/pesto")
        compose.onNode(hasText("Import Recipe") and hasClickAction()).performClick()
        waitFor { shows("That link isn't valid.") }
        assertTrue(asked.isEmpty())
        assertTrue(testServer.refused.isEmpty())

        compose.onNodeWithText("Cancel").performClick()
        waitFor { !shows("Its ingredients are read from the page, and you choose which go on Groceries.") }
    }
}
