package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.entity.toDomain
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
import javax.inject.Inject

/**
 * Share Out on the app's Hilt graph (M9b): a list's More ▸ Share Out Items…, Add Someone, the sheet's button, then
 * the people filter bar, a row's person button and claiming, over Room.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ShareOutFlowTest {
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

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
    }

    /** Waits for [condition], running the main looper meanwhile: saved settings and Room results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun tagShows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** A people filter chip, which reads "{name}, {done}/{total}". */
    private fun chip(prefix: String) =
        SemanticsMatcher("a chip reading $prefix…") { node ->
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .any { it.startsWith(prefix) }
        }

    private fun chipShows(prefix: String) = compose.onAllNodes(chip(prefix)).fetchSemanticsNodes().isNotEmpty()

    /**
     * An entry of the menu a tap just opened, once its popup is up. The popup is a window of its own, laid out after
     * the tap's frame; under a loaded full `check` it was once not there yet when looked up ("no node found"), so the
     * lookup waits for it, as every other step here waits for what it reads.
     */
    private fun menuEntry(title: String): SemanticsNodeInteraction {
        val entry = hasText(title) and hasAnyAncestor(isPopup())
        waitFor { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNode(entry)
    }

    /**
     * iOS ClearlistUITests `testSharingOutAndClaimingItems`, on the app: Share Out gives a list's items to people
     * (adding someone without the app on the way), each row can then be claimed, and the people bar shows just one
     * person's items. The list is the seeded Groceries, opened by its link (making one is AppShellTest's port).
     */
    @Test
    fun testSharingOutAndClaimingItems() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { tagShows("add-item") }
        for (item in listOf("Cake", "Crisps", "Lemonade")) {
            compose.onNodeWithTag("add-item").performTextInput(item)
            compose.onNodeWithTag("add-item").performImeAction()
            waitFor { tagShows("item-toggle-$item") }
        }

        compose.onNodeWithContentDescription("More options").performClick()
        // More has grown (Scan Bill, Bills): the popup scrolls, and a tap lands where the entry is only once it has been scrolled to.
        menuEntry("Share Out Items…").performScrollTo().performClick()
        waitFor { shows("Add Someone") }
        compose.onNode(hasText("Add Someone") and hasClickAction()).performClick()
        waitFor {
            compose
                .onAllNodes(
                    hasSetTextAction() and hasAnyAncestor(isDialog()) and !hasTestTag("add-item"),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()) and !hasTestTag("add-item")).performTextInput("Lily")
        compose.onNode(hasText("Add") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        waitFor { compose.onAllNodes(hasText("Lily") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val confirm =
            hasClickAction() and
                SemanticsMatcher("starts Share Out …") { node ->
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .any { it.text.startsWith("Share Out ") }
                }
        compose.onNode(confirm).performClick()

        // The people bar appears; every item now belongs to someone.
        waitFor { chipShows("Lily,") && !shows("Who's helping?") }
        assertTrue(!chipShows("Up for Grabs"))
        val stored = runBlocking { items.items("", groceries.id) }.map { it.toDomain() }
        assertEquals(setOf("You", "Lily"), stored.mapNotNull { it.assignedTo }.toSet())
        assertTrue(stored.all { it.assignedTo != null })

        // Give Lemonade to Lily from its row; her chip shows only her items. The test's small window leaves the list a
        // few rows above the add panel, and Lemonade's row below them, so it is scrolled to, as XCUITest's tap would.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("assign-Lemonade"))
        compose.onNodeWithTag("assign-Lemonade").performClick()
        menuEntry("Lily").performClick()
        waitFor { runBlocking { items.items("", groceries.id) }.single { it.name == "Lemonade" }.toDomain().assignedTo == "Lily" }
        compose.onNode(chip("Lily,")).performClick()
        val yours = runBlocking { items.items("", groceries.id) }.map { it.toDomain() }.filter { it.assignedTo == "You" }.map { it.name }
        assertTrue(yours.isNotEmpty())
        waitFor { tagShows("item-toggle-Lemonade") && yours.none { tagShows("item-toggle-$it") } }
        assertTrue(!shows("Yours"))
        compose.onNode(chip("Lily,")).performClick()

        // Claiming it back makes it "Yours". Everyone's list shows from the top again, as iOS's does; XCUITest's tap
        // scrolls a row into view first, so the row is scrolled to here.
        waitFor { chipShows("Everyone,") }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("assign-Lemonade"))
        compose.onNodeWithTag("assign-Lemonade").performClick()
        menuEntry("I'll Get It").performClick()
        waitFor { compose.onAllNodesWithText("Yours", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }
}
