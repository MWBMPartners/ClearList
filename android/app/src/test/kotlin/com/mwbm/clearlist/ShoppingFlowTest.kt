package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.PurchaseHistoryDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * Start Shopping on the app's Hilt graph: from a list's screen, the Start Shopping sheet, its solo start, shopping
 * mode over everything, collecting there, Done Shopping and Finish, and back to the list; and its combined start
 * over a second grocery list.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ShoppingFlowTest {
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

    @Inject lateinit var purchases: PurchaseHistoryDao

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
    }

    private fun launch() {
        scenario?.close()
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    /** A link arriving while the app runs (singleTop: onNewIntent). */
    private fun open(link: String) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
        compose.waitForIdle()
    }

    /** Waits for [condition], running the main looper meanwhile: saved settings and Room results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun shoppingShows() = compose.onAllNodesWithContentDescription("Close Shopping Mode").fetchSemanticsNodes().isNotEmpty()

    private fun groceries() =
        runBlocking { lists.allLists() }
            .map { it.toDomain() }
            .single { it.listType == ListType.GROCERY && !it.isArchived }

    /** The seeded Groceries with Milk collected and Bread to get, as the iOS test leaves its list. */
    private fun milkAndBread(): UUID {
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = groceries()
        val now = Instant.now()
        runBlocking {
            items.upsertAll(
                listOf(
                    ListItem(
                        name = "Milk",
                        category = AisleCategory.DAIRY,
                        sortOrder = 0,
                        isChecked = true,
                        checkedAt = now,
                        createdAt = now,
                    ),
                    ListItem(name = "Bread", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = now),
                ).map { it.toEntity(groceries.id, "") },
            )
        }
        return groceries.id
    }

    /** With no other grocery list to combine, Start Shopping opens shopping mode at once, with no sheet (F3 §2). */
    private fun startShopping() {
        waitFor { shows("Start Shopping") }
        compose.onNode(hasText("Start Shopping") and hasClickAction()).performClick()
        waitFor { shoppingShows() }
        assertTrue(compose.onAllNodesWithTag("start-shopping-solo").fetchSemanticsNodes().isEmpty())
    }

    /**
     * The shopping step of iOS ClearlistUITests `testCreateCollectAndPersistShoppingList`: with Milk collected and
     * Bread to get, and no other grocery list, Start Shopping opens shopping mode at once at "1 of 2 items"; closing it
     * goes back to the list. Then, as a shop goes on: Bread collected there is stored and bought, the last thing to get,
     * so the summary opens at once (F3 §17) and Keep Shopping goes back; Done Shopping's Finish closes shopping mode.
     */
    @Test
    fun `Start Shopping with nothing to combine opens shopping mode at once, which closes back to the list`() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        launch()
        val listId = milkAndBread()
        open("clearlist://list?id=$listId")

        startShopping()
        compose.onNodeWithText("1 of 2 items").assertExists()
        compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
        waitFor { !shoppingShows() }
        compose.onNodeWithTag("add-item").assertExists()

        startShopping()
        val collect =
            compose
                .onNode(
                    hasText("Bread") and hasAnyAncestor(isDialog()) and
                        SemanticsMatcher("can Collect") { node ->
                            node.config
                                .getOrNull(SemanticsActions.CustomActions)
                                .orEmpty()
                                .any { it.label == "Collect" }
                        },
                ).fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .first { it.label == "Collect" }
        compose.runOnUiThread { collect.action() }
        waitFor { shows("2 of 2 items") }
        assertTrue(runBlocking { items.items("", listId) }.all { it.isChecked })
        waitFor { runBlocking { purchases.all() }.any { it.itemName == "bread" && it.listName == "Groceries" } }
        // F3 §17: Bread was the last thing to get, so the summary is up at once; Keep Shopping goes back to the shop.
        waitFor { shows("items collected") }
        compose.onNodeWithText("Keep Shopping").performClick()
        waitFor { !shows("items collected") }

        compose.onNodeWithText("Done Shopping").performClick()
        waitFor { shows("items collected") }
        compose.onNodeWithText("Finish").performClick()
        waitFor { !shoppingShows() }
        // An everyday list keeps what was collected (a permanent one would be archived and cleared).
        assertEquals(2, runBlocking { items.items("", listId) }.size)
    }

    /**
     * Combined shopping on the app's graph: with a second grocery list, Party (Bread and Crisps), the sheet offers it
     * under Combine With; chosen, Start Combined opens one shop over both, Bread merged; collecting it there ticks
     * and buys it on both lists; Done Shopping's summary says "From 2 lists" and Finish goes back to the list.
     */
    @Test
    fun `Start Shopping combines another grocery list, and collecting a merged row ticks it on both`() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        launch()
        val listId = milkAndBread()
        val party = ClearList(name = "Party", listType = ListType.GROCERY, emoji = "🎉", accentColorHex = "#AF52DE")
        val now = Instant.now()
        runBlocking {
            lists.upsert(party.toEntity())
            items.upsertAll(
                listOf(
                    ListItem(name = "Bread", category = AisleCategory.BAKERY, sortOrder = 0, createdAt = now),
                    ListItem(name = "Crisps", category = AisleCategory.SNACKS, sortOrder = 1, createdAt = now),
                ).map { it.toEntity(party.id, "") },
            )
        }
        open("clearlist://list?id=$listId")

        waitFor { shows("Start Shopping") }
        compose.onNode(hasText("Start Shopping") and hasClickAction()).performClick()
        waitFor { compose.onAllNodes(hasText("Party") and hasText("2 items")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Combine With").assertExists()
        // The phone's medium detent leaves Party below the fold: scrolled to first, as a person would.
        compose.onNode(hasText("Party") and hasText("2 items") and hasClickAction()).performScrollTo().performClick()
        waitFor { shows("Start Combined (3 items)") }
        compose.onNodeWithTag("start-shopping-solo").assertTextEquals("Just Groceries")
        compose.onNodeWithText("Start Combined (3 items)").performClick()
        waitFor { shoppingShows() && compose.onAllNodes(hasText("2 lists combined", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("0 of 2 items").assertExists()
        compose.onNodeWithText("Groceries, Party").assertExists()

        val collect =
            compose
                .onNode(
                    hasText("Bread") and hasAnyAncestor(isDialog()) and
                        SemanticsMatcher("can Collect") { node ->
                            node.config
                                .getOrNull(SemanticsActions.CustomActions)
                                .orEmpty()
                                .any { it.label == "Collect" }
                        },
                ).fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .first { it.label == "Collect" }
        compose.runOnUiThread { collect.action() }
        waitFor { shows("1 of 2 items") }
        waitFor {
            runBlocking { items.items("", listId) + items.items("", party.id) }.filter { it.name == "Bread" }.all { it.isChecked }
        }
        waitFor { runBlocking { purchases.all() }.count { it.itemName == "bread" } == 2 }

        compose.onNodeWithText("Done Shopping").performClick()
        // The summary says what was collected, as the solo one does (the UI clean-up dropped "Shopping Complete!").
        waitFor { shows("From 2 lists") }
        compose.onNodeWithText("1 of 2").assertExists()
        compose.onNodeWithText("items collected").assertExists()
        compose.onNodeWithText("Finish").performClick()
        waitFor { !shoppingShows() }
        compose.onNodeWithTag("add-item").assertExists()
    }

    /** The shopping step of iOS StylesAndKindsUITests `testEveryStyleRunsTheCoreListFlow`: shopping mode in every style. */
    @Test
    fun `every style opens and closes shopping mode`() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        launch()
        val listId = milkAndBread()
        for (style in AppStyle.entries) {
            // Saved off the main thread while its looper runs: blocking it here never let the write finish.
            var saved = false
            CoroutineScope(Dispatchers.IO).launch {
                settings.set(AppSetting.APP_STYLE, style)
                saved = true
            }
            waitFor { saved }
            launch()
            open("clearlist://list?id=$listId")
            startShopping()
            compose.onNodeWithText("1 of 2 items").assertExists()
            compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
            waitFor { !shoppingShows() }
        }
    }
}
