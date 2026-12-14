package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.AppStartup
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.PurchaseHistoryDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.wear.WatchInboxError
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchToggle
import com.mwbm.clearlist.feature.home.NEW_LIST_TAG
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * The app as launched, on the app's Hilt graph (only the Keystore key is replaced): the sign-in gate, links that
 * open the app (ClearlistApp.swift:189-209, ContentView.swift `handleDeepLink` and the link handlers after it), the start-up pipeline when the tabs appear,
 * and the theme following Settings.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class AppShellTest {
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

    @Inject lateinit var startup: AppStartup

    @Inject lateinit var auth: AuthClient

    @Inject lateinit var watch: WatchCompanion

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
    }

    private fun launch(link: String? = null) {
        val intent = Intent(context, MainActivity::class.java)
        if (link != null) {
            intent.action = Intent.ACTION_VIEW
            intent.data = Uri.parse(link)
        }
        scenario = ActivityScenario.launch(intent)
        compose.waitForIdle()
    }

    /** A link arriving while the app runs (singleTop: onNewIntent). */
    private fun open(link: String) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
        compose.waitForIdle()
    }

    private fun localOnly() = runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }

    /** Waits for [condition], running the main looper meanwhile: saved settings and Room results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun newListShown() = compose.onAllNodesWithTag(NEW_LIST_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun isTab(title: String) = hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tab(title: String) = compose.onNode(isTab(title))

    private fun homeLists() = runBlocking { lists.allLists().map { it.toDomain() } }

    @Test
    fun `signed out, the app opens on the sign-in screen, and continuing without signing in opens the tabs`() {
        launch()
        compose.onNodeWithText("ClearList").assertIsDisplayed()
        compose.onNodeWithText("Your smart shopping companion").assertIsDisplayed()
        // The start-up pipeline waits for the tabs, as iOS's waits for ContentView.
        assertTrue(homeLists().isEmpty())
        // Below the fold on Robolectric's small screen: the sign-in screen scrolls, as iOS's does.
        compose.onNodeWithText("Continue Without Signing In").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(settings[AppSetting.SKIPPED_AUTH])
        tab("Lists").assertIsSelected()
        waitFor { homeLists().isNotEmpty() }
    }

    @Test
    fun `a join opened on the sign-in screen is kept quietly for after sign-in`() {
        launch("clearlist://joinList?token=test")
        waitFor { settings[AppSetting.PENDING_INVITE_TOKEN] == "test" }
        compose.onNodeWithText("Couldn't Join List").assertDoesNotExist()
        compose.onNodeWithText("Continue Without Signing In").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `using the app without an account, a join waits for sign-in and says so`() {
        localOnly()
        launch("https://clearl1st.mwbm.io/join?token=abc123")
        waitFor { settings[AppSetting.PENDING_INVITE_TOKEN] == "abc123" }
        waitFor { compose.onAllNodesWithText("Couldn't Join List").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Couldn't Join List").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Sign in to join this shared list. Open Settings → Account to sign in, then tap Join.",
            ).assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't Join List").assertDoesNotExist()
    }

    @Test
    fun `a widget link while the app runs brings the Lists tab forward and asks Home for the list`() {
        localOnly()
        launch()
        tab("Analytics").performClick()
        compose.waitForIdle()
        tab("Analytics").assertIsSelected()
        open("clearlist://list?id=0C3D5E2A-6F1B-4C11-9A7E-2B4D6F8A0C1E")
        waitFor { settings[AppSetting.OPEN_LIST_ID] == "0c3d5e2a-6f1b-4c11-9a7e-2b4d6f8a0c1e" }
        waitFor { compose.onAllNodes(isTab("Lists") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        tab("Lists").assertIsSelected()
    }

    private fun homeShows(name: String) = compose.onAllNodesWithTag("list-$name").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `Home shows the seeded Groceries, and a widget link opens it over Home`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val groceries = homeLists().single()

        // Widgets write iOS's upper-case ids.
        open("clearlist://list?id=${groceries.id.toString().uppercase()}")
        waitFor { settings[AppSetting.OPEN_LIST_ID].isEmpty() && !homeShows("Groceries") }
        // A list hides Native's tab bar, as iOS's does (M12s).
        assertTrue(compose.onAllNodes(isTab("Lists")).fetchSemanticsNodes().isEmpty())

        // Back to Home on the Lists tab, which lists it again.
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor { homeShows("Groceries") }
        tab("Lists").assertIsSelected()
    }

    /**
     * iOS ClearlistUITests `testSwipeDeletesAListWithUndo`, on the app: swiping a list left reveals Delete, which
     * deletes it with no question asked; Undo brings it back, and once the Undo bar goes the list stays gone.
     */
    @Test
    fun testSwipeDeletesAListWithUndo() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val undo = "undo-delete"
        for (pass in listOf("undo", "delete")) {
            val row = compose.onNodeWithTag("list-Groceries")
            row.performTouchInput { swipeLeft(startX = right - 10f, endX = right - 10f - 120.dp.toPx()) }
            compose.waitForIdle()
            // A short swipe only reveals the buttons, Delete outermost.
            compose.onNodeWithTag("list-Groceries").performTouchInput { click(centerRight.copy(x = right - 10f)) }
            waitFor { compose.onAllNodesWithTag(undo).fetchSemanticsNodes().isNotEmpty() && !homeShows("Groceries") }
            if (pass == "undo") {
                compose.onNodeWithTag(undo).performClick()
                waitFor { homeShows("Groceries") }
            }
        }
        // Still there during the 6 s window; deleted once it ends.
        assertEquals(1, homeLists().size)
        compose.mainClock.advanceTimeBy(7_000)
        MainLooper.idleFor(Duration.ofSeconds(7))
        waitFor { homeLists().isEmpty() }
        // Home follows the store: the row and the Undo bar are gone.
        waitFor { compose.onAllNodesWithTag(undo).fetchSemanticsNodes().isEmpty() && !homeShows("Groceries") }
    }

    /**
     * iOS `ListDeletionUndo`'s scene-phase handler (ViewsComponentsListDeletionUndo.swift:116-118) on the app's wiring:
     * the process leaving the foreground (the real `ProcessLifecycleOwner`, driven by the test) ends the Undo
     * window at once, so a deletion can't outlive the app. The window is 6 s; the list is gone well inside it.
     */
    @Test
    fun `leaving the app ends the list's Undo window`() {
        localOnly()
        // Robolectric doesn't run androidx.startup, so nothing feeds the process lifecycle from the Activities: the test
        // does, on the real ProcessLifecycleOwner the shell's effect watches.
        val process = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        if (process.currentState == Lifecycle.State.INITIALIZED) process.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        if (process.currentState == Lifecycle.State.CREATED) process.handleLifecycleEvent(Lifecycle.Event.ON_START)
        if (process.currentState == Lifecycle.State.STARTED) process.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        launch()
        waitFor { homeShows("Groceries") }
        compose.onNodeWithTag("list-Groceries").performTouchInput {
            swipeLeft(startX = right - 10f, endX = right - 10f - 120.dp.toPx())
        }
        compose.waitForIdle()
        compose.onNodeWithTag("list-Groceries").performTouchInput { click(centerRight.copy(x = right - 10f)) }
        waitFor { compose.onAllNodesWithTag("undo-delete").fetchSemanticsNodes().isNotEmpty() && !homeShows("Groceries") }
        // A second into the window the list is still stored.
        MainLooper.idleFor(Duration.ofSeconds(1))
        assertEquals(1, homeLists().size)

        // The app leaves the foreground.
        process.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        process.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        MainLooper.idleFor(Duration.ofSeconds(1))
        waitFor { homeLists().isEmpty() }
    }

    /** Part of iOS ClearlistUITests `testArchivedListOpensReadOnlyThenRestoresAndDeletes`: archiving from the long-press menu. */
    @Test
    fun `a long press archives a list with a reason, and the archive button appears`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        assertTrue(compose.onAllNodesWithContentDescription("Archive (1)").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("list-Groceries").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Archive").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Seasonal").performClick()
        waitFor { !homeShows("Groceries") && homeLists().single().isArchived }
        assertEquals("Seasonal", homeLists().single().archiveReason)
        waitFor { compose.onAllNodesWithContentDescription("Archive (1)").fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * iOS ClearlistUITests `testArchivedListOpensReadOnlyThenRestoresAndDeletes`, on the app: a list with Milk is
     * archived as Seasonal from its long-press menu, opened from the Archive read-only (Milk listed as not collected,
     * nothing to type into or tick), then restored there, which opens the list and closes the archive (F3 §17); archived
     * again, opened and deleted, which asks nothing and offers Undo and returns to the archive. Once the Undo window ends
     * the list is gone for good.
     */
    @Test
    fun testArchivedListOpensReadOnlyThenRestoresAndDeletes() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val groceries = homeLists().single()
        open("clearlist://list?id=${groceries.id}")
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("add-item").performTextInput("Milk")
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { homeShows("Groceries") }

        val row = "archived-Groceries"
        for (action in listOf("Restore", "Delete")) {
            compose.onNodeWithTag("list-Groceries").performTouchInput { longClick() }
            compose.waitForIdle()
            compose.onNodeWithText("Archive").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Seasonal").performClick()
            waitFor { !homeShows("Groceries") }

            compose.onNodeWithContentDescription("Archive (1)").performClick()
            waitFor { compose.onAllNodesWithTag(row).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(row).performClick()

            // Read-only: the item is listed with its state, with no way to edit it.
            waitFor { compose.onAllNodesWithContentDescription("Milk").fetchSemanticsNodes().isNotEmpty() }
            val milk = compose.onNodeWithContentDescription("Milk").fetchSemanticsNode()
            assertEquals("Not collected", milk.config[SemanticsProperties.StateDescription])
            assertTrue(compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isEmpty())

            if (action ==
                "Restore"
            ) {
                compose.onNodeWithText("Restore").performClick()
            } else {
                compose.onNodeWithContentDescription("Delete").performClick()
            }
            if (action == "Restore") {
                waitFor { !homeLists().single().isArchived }
                assertNull(homeLists().single().completedAt)
                // F3 §17: restored from its read-only view, the list opens, editable again, and the archive has closed.
                waitFor {
                    compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithTag(row).fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithTag("add-item").assertExists()
                assertTrue(compose.onAllNodesWithText("Nothing Archived").fetchSemanticsNodes().isEmpty())
                compose.onNodeWithContentDescription("Back").performClick()
                waitFor { homeShows("Groceries") }
                // Back on Home, the archive stays closed.
                assertTrue(compose.onAllNodesWithText("Nothing Archived").fetchSemanticsNodes().isEmpty())
                continue
            }
            waitFor {
                compose.onAllNodesWithText("Archive").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithTag(row).fetchSemanticsNodes().isEmpty()
            }
            // Deleting asks nothing: it goes at once and offers Undo.
            waitFor { compose.onAllNodesWithTag("undo-delete").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Done").performClick()
            waitFor { compose.onAllNodesWithText("Done").fetchSemanticsNodes().isEmpty() }
        }
        assertTrue(!homeShows("Groceries"))
        compose.mainClock.advanceTimeBy(7_000)
        MainLooper.idleFor(Duration.ofSeconds(7))
        waitFor { homeLists().isEmpty() }
        assertTrue(!homeShows("Groceries"))
    }

    /**
     * Templates end to end: Move to Templates turns Groceries (with Milk ticked) into a template, unticked; tapping
     * it asks for a name and starts a list that opens; the template's own screen starts another from its banner; and
     * Move to Lists brings it back.
     */
    @Test
    fun `a list becomes a template, and lists start from it on Home and on its own screen`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val groceries = homeLists().single()
        open("clearlist://list?id=${groceries.id}")
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("add-item").performTextInput("Milk")
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("item-toggle-Milk").performClick()
        waitFor { runBlocking { items.items("", groceries.id) }.single().isChecked }
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { homeShows("Groceries") }

        // Both apply: under "Template".
        compose.onNodeWithTag("list-Groceries").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Template").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Move to Templates").performClick()
        waitFor { homeLists().single().isTemplate }
        assertTrue(runBlocking { items.items("", groceries.id) }.none { it.isChecked })
        waitFor { compose.onAllNodesWithContentDescription("Start a list from Groceries").fetchSemanticsNodes().isNotEmpty() }

        // Tapping the template asks for a name; Start makes the list and opens it.
        compose.onNodeWithContentDescription("Start a list from Groceries").performClick()
        // The prompt is titled Start List, as the row's capsule reads: wait for its own words.
        waitFor { compose.onAllNodesWithText(GROCERIES_PROMPT).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Start").performClick()
        waitFor { homeLists().size == 2 }
        val started = homeLists().single { !it.isTemplate }
        assertEquals("Groceries", started.name)
        assertEquals(listOf("Milk"), runBlocking { items.items("", started.id) }.map { it.name })
        waitFor { compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() }

        // The template's own screen: its banner's Start List.
        open("clearlist://list?id=${groceries.id}")
        waitFor { compose.onAllNodesWithText("Start List").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Start List").performClick()
        waitFor { compose.onAllNodesWithText(GROCERIES_PROMPT).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Start").performClick()
        waitFor { homeLists().size == 3 }
        assertTrue(homeLists().single { it.id == groceries.id }.isTemplate)
    }

    @Test
    fun `an opened list is its own screen, where an item typed in is added and ticking it is stored and bought`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val groceries = homeLists().single()
        open("clearlist://list?id=${groceries.id}")
        waitFor { compose.onAllNodesWithText("Your list is empty").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("add-item").performTextInput("Milk")
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { runBlocking { items.items("", groceries.id) }.map { it.name } == listOf("Milk") }
        waitFor { compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("item-toggle-Milk").performClick()
        waitFor { runBlocking { items.items("", groceries.id) }.single().isChecked }
        waitFor { runBlocking { purchases.all() }.map { it.itemName to it.listName } == listOf("milk" to "Groceries") }

        // Back from the list's own button returns to Home.
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { homeShows("Groceries") }
    }

    /**
     * Share on a list, without an account: Share List asks to sign in (its Sign In opening the sign-in sheet is
     * `:feature:sharing`'s test; a second dialog window over the first never shows in Robolectric) and Done leaves the
     * list open.
     */
    @Test
    fun `without an account, Share on a list opens Share List asking to sign in, and Done closes it`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val groceries = homeLists().single()
        open("clearlist://list?id=${groceries.id}")
        waitFor { compose.onAllNodesWithContentDescription("Share list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Share list").performClick()
        waitFor { compose.onAllNodesWithText("Sign In to Share Lists").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Share List").assertExists()
        compose.onNode(hasText("Sign In") and hasClickAction()).assertExists()
        compose.onNode(hasText("Done") and hasClickAction()).performClick()
        waitFor { compose.onAllNodesWithText("Sign In to Share Lists").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Share list").assertExists()
    }

    /**
     * The start of iOS ClearlistUITests `testCreateCollectAndPersistShoppingList` (and StylesAndKindsUITests'
     * `createList`), on the app: New list opens the sheet with the name field focused, a name suggests the kind,
     * Create makes the list and opens it, and back on Home it's listed.
     */
    @Test
    fun `creating a list from New list opens it`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        compose.onNodeWithTag(NEW_LIST_TAG).performClick()
        waitFor { compose.onAllNodesWithTag("new-list-name").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("new-list-name").assertIsFocused()
        compose.onNodeWithTag("kind-groceries").assertIsSelected()

        compose.onNodeWithTag("new-list-name").performTextInput("Sam's wedding")
        compose.waitForIdle()
        compose.onNodeWithTag("kind-wedding").assertIsSelected()
        compose.onNodeWithTag("create-list").performClick()

        waitFor { homeLists().any { it.name == "Sam's wedding" } }
        val created = homeLists().single { it.name == "Sam's wedding" }
        assertEquals("💒", created.emoji)
        assertEquals(ListType.TODO, created.listType)
        assertEquals("#FF2D55", created.accentColorHex)
        // The list opens over Home and the sheet goes.
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        waitFor { compose.onAllNodesWithTag("new-list-name").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { homeShows("Groceries") }
        // Below Groceries on Robolectric's small screen: scrolled to, it's on Home.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("list-Sam's wedding"))
        assertTrue(homeShows("Sam's wedding"))
    }

    /** Each style's New list (Tint's tab bar, Compact's toolbar plus and foot row) opens the same sheet; Cancel makes nothing. */
    @Test
    fun `every style's New list opens the sheet, and Cancel closes it without making a list`() {
        localOnly()
        runBlocking { settings.set(AppSetting.APP_STYLE, AppStyle.TINT) }
        launch()
        waitFor { homeShows("Groceries") && newListShown() }
        for (style in listOf(AppStyle.TINT, AppStyle.COMPACT)) {
            runBlocking { settings.set(AppSetting.APP_STYLE, style) }
            waitFor { newListShown() }
            val buttons = compose.onAllNodesWithTag(NEW_LIST_TAG).fetchSemanticsNodes().size
            for (index in 0 until buttons) {
                compose.onAllNodesWithTag(NEW_LIST_TAG)[index].performClick()
                waitFor { compose.onAllNodesWithTag("new-list-name").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Cancel").performClick()
                waitFor { compose.onAllNodesWithTag("new-list-name").fetchSemanticsNodes().isEmpty() }
            }
            assertEquals(if (style == AppStyle.COMPACT) 2 else 1, buttons)
        }
        assertEquals(listOf("Groceries"), homeLists().map { it.name })
    }

    @Test
    fun `a row's tap opens Item Details over the list, where a change is stored, and Done closes it`() {
        localOnly()
        launch()
        waitFor { homeShows("Groceries") }
        val groceries = homeLists().single()
        open("clearlist://list?id=${groceries.id}")
        waitFor { compose.onAllNodesWithText("Your list is empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("add-item").performTextInput("Milk")
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() }

        // The sheet's view model comes from the app's graph, for this list and item.
        compose.onNodeWithText("Milk").performClick()
        waitFor { compose.onAllNodesWithText("Item Details").fetchSemanticsNodes().isNotEmpty() }
        // Once it has slid up.
        waitFor { runCatching { compose.onNodeWithTag("item-emoji").assertIsDisplayed() }.isSuccess }
        // Robolectric's window is short: the stepper is below the medium sheet's fold until scrolled to.
        compose.onNodeWithContentDescription("Increase Quantity").performScrollTo().performClick()
        waitFor { runBlocking { items.items("", groceries.id) }.single().quantity == 2.0 }

        compose.onNodeWithText("Done").performClick()
        waitFor { compose.onAllNodesWithText("Item Details").fetchSemanticsNodes().isEmpty() }
        // The list shows the new amount.
        waitFor { compose.onAllNodesWithText("2 each").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a link's items go into their list`() {
        localOnly()
        launch()
        waitFor { homeLists().isNotEmpty() }
        val groceries = homeLists().single()
        open("clearlist://addItems?listId=${groceries.id}&items=Milk,%20Eggs%20,,Bread&recipe=Pancakes")
        waitFor { compose.onAllNodesWithText("Add 3 items").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, runBlocking { items.items("", groceries.id) }.size)
        compose.onNodeWithText("Add 3 items").performClick()
        waitFor { runBlocking { items.items("", groceries.id) }.size == 3 }
        val added = runBlocking { items.items("", groceries.id) }
        assertEquals(listOf("Milk", "Eggs", "Bread"), added.map { it.name })
        assertTrue(added.all { it.recipeSource == "Pancakes" })
        // The list opens.
        waitFor { !homeShows("Groceries") }
    }

    @Test
    fun `the start-up pipeline seeds Groceries once, however often it runs`() {
        localOnly()
        launch()
        waitFor { homeLists().isNotEmpty() }
        val starter = homeLists().single()
        assertEquals("Groceries", starter.name)
        waitFor { settings[AppSetting.NATIVE_GROCERY_LIST_ID].isNotEmpty() }
        assertEquals(starter.id.toString().uppercase(), settings[AppSetting.NATIVE_GROCERY_LIST_ID])
        // The launch ran once for this account; coming back to the foreground decides nothing new.
        compose.runOnIdle { assertNull(startup.launch(auth.accountLease, isActive = true)) }
        val foreground = compose.runOnIdle { checkNotNull(startup.foreground()) }
        waitFor { foreground.isCompleted }
        assertEquals(listOf(starter.id), homeLists().map { it.id })
    }

    @Test
    fun `the style and Light and Dark follow Settings as they change`() {
        localOnly()
        runBlocking {
            settings.set(AppSetting.APP_STYLE, AppStyle.LEDGER)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
        }
        launch()
        waitFor { homeLists().isNotEmpty() && newListShown() }
        compose.onNodeWithTag(NEW_LIST_TAG).assertIsDisplayed()
        assertEquals(canvas(ClearlistStyle.LEDGER, dark = false), topLeftPixel())

        runBlocking { settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.DARK) }
        waitFor { topLeftPixel() == canvas(ClearlistStyle.LEDGER, dark = true) }

        runBlocking { settings.set(AppSetting.APP_STYLE, AppStyle.SOFT) }
        waitFor { topLeftPixel() == canvas(ClearlistStyle.SOFT, dark = true) }
        // Same screen, other bar: Soft's New list is the round plus.
        compose.onNodeWithTag(NEW_LIST_TAG).assertIsDisplayed()
        tab("Lists").assertIsSelected()
    }

    @Test
    fun `a watch's tick the phone refuses says so on the phone too, until OK`() {
        // iOS posts `appGroupQueueFailure` for every refusal and ContentView shows it (ContentView.swift:183-185, :209-215).
        localOnly()
        launch()
        waitFor { homeLists().isNotEmpty() }
        // A tick for an account this phone doesn't use.
        val toggle = WatchToggle(UUID.randomUUID().toString(), UUID.randomUUID().toString(), true, Instant.now(), "watch-a", 1)
        runBlocking { watch.receive("watch-node", WatchMessage.Toggle(toggle, "someone-else", UUID.randomUUID())) }
        waitFor { compose.onAllNodesWithText("Couldn't Save Changes").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(WatchInboxError.ACCOUNT_CHANGED.message).assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        waitFor { compose.onAllNodesWithText("Couldn't Save Changes").fetchSemanticsNodes().isEmpty() }
        assertNull(watch.refusal.value)
    }

    private fun canvas(
        style: ClearlistStyle,
        dark: Boolean,
    ): Int =
        ClearlistTokens
            .of(style, dark)
            .colors.canvas
            .toArgb()

    private fun topLeftPixel(): Int {
        val image = compose.onRoot().captureToImage()
        val pixels = IntArray(1)
        image.readPixels(pixels, startX = 2, startY = 2, width = 1, height = 1)
        return pixels.single()
    }
}

/** The Start List prompt's message for the Groceries template (iOS `StartFromTemplateAlert`). */
private const val GROCERIES_PROMPT = "Creates a new list with every item from Groceries, ready to tick off."
