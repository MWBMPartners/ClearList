package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Links on items through the whole app (holiday plan M1), signed out so no preview is asked for and the run needs no
 * network (iOS `ClearlistUITests.testTypedLinkMakesAnItemNamedAfterItsHostWithALinkChip`, ClearlistUITests.swift:539-573).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class LinkFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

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

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(8_000) {
            MainLooper.idle()
            condition()
        }

    private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun testTypedLinkMakesAnItemNamedAfterItsHostWithALinkChip() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists().map { it.toDomain() } }.single()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { compose.onAllNodesWithText("Your list is empty").fetchSemanticsNodes().isNotEmpty() }

        // Typed, not pasted (a paste into the empty bar adds at once): the first character, then the rest, then Done.
        compose.onNodeWithTag("add-item").performTextInput("h")
        compose.onNodeWithTag("add-item").performTextInput("ttps://www.example.com/kettle")
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { shows("item-toggle-example.com") }
        waitFor { shows("item-link-example.com") }
        compose.onNodeWithContentDescription("Open example.com").assertIsDisplayed()
        assertEquals(
            listOf("example.com" to "https://www.example.com/kettle"),
            runBlocking { items.items("", groceries.id) }.map { it.name to it.link },
        )

        compose.onNodeWithText("example.com").performClick()
        waitFor { shows("item-link-open") }
        compose.onNodeWithTag("item-link-menu").performScrollTo().performClick()
        waitFor { compose.onAllNodesWithText("Remove Link").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Remove Link").performClick()
        waitFor { shows("item-link-add") }
        assertEquals(false, shows("item-link-open"))
        assertEquals(null, runBlocking { items.items("", groceries.id) }.single().link)
    }

    // Renaming an item named after a link (F1; iOS `ClearlistUITests` `listWithAddedLink`, `replaceNameAndFinish` and the four
    // tests after them, ClearlistUITests.swift:575-661).

    private fun openListWithAddedLink(): String {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists().map { it.toDomain() } }.single()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { compose.onAllNodesWithText("Your list is empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("add-item").performTextInput("h")
        compose.onNodeWithTag("add-item").performTextInput("ttps://www.example.com/kettle")
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { shows("item-toggle-example.com") }
        return groceries.id.toString()
    }

    /** Time passes on the main looper, which the view model's toast timer runs on. */
    private fun pass(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)
        compose.waitForIdle()
    }

    private val nameField get() = compose.onNode(hasSetTextAction() and hasText("example.com"))

    /** With the name focused and all of it selected, typing replaces the name; Done keeps the link. */
    private fun replaceNameAndFinish(
        newName: String,
        listId: String,
    ) {
        waitFor { compose.onAllNodes(hasSetTextAction() and hasText("example.com")).fetchSemanticsNodes().isNotEmpty() }
        waitFor {
            runCatching {
                nameField.assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
                nameField.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, "example.com".length)))
            }.isSuccess
        }
        nameField.performTextInput(newName)
        compose.onNodeWithText("Done").performClick()
        waitFor { runBlocking { items.items("", java.util.UUID.fromString(listId)) }.map { it.name } == listOf(newName) }
        assertEquals("https://www.example.com/kettle", runBlocking { items.items("", java.util.UUID.fromString(listId)) }.single().link)
        waitFor { shows("item-toggle-$newName") }
        compose.onNodeWithContentDescription("Open example.com").assertIsDisplayed()
    }

    @Test
    fun testAddingALinkOffersToRenameItAndRenameSelectsTheName() {
        val listId = openListWithAddedLink()
        waitFor { shows("link-toast") }
        compose.onNodeWithText("Named from the link").assertIsDisplayed()
        compose.onNodeWithTag("link-toast-rename").performClick()
        waitFor { shows("item-name-edit") }
        waitFor { !shows("link-toast") }
        replaceNameAndFinish("Kettle", listId)
        assertEquals(false, shows("link-toast"))
    }

    @Test
    fun testTheLinkToastHidesAfterSixSeconds() {
        openListWithAddedLink()
        waitFor { shows("link-toast") }
        pass(5)
        assertEquals(true, shows("link-toast"))
        pass(2)
        waitFor { !shows("link-toast") }
    }

    @Test
    fun testLongPressRenameOpensItemDetailsWithTheNameSelected() {
        val listId = openListWithAddedLink()
        waitFor { shows("link-toast") }
        pass(7)
        waitFor { !shows("link-toast") }
        compose.onNodeWithText("example.com").performTouchInput { longClick() }
        waitFor { compose.onAllNodesWithText("Rename…").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Rename…").performClick()
        replaceNameAndFinish("Kettle", listId)
    }

    @Test
    fun testThePencilBesideTheNameFocusesAndSelectsIt() {
        val listId = openListWithAddedLink()
        pass(7)
        compose.onNodeWithText("example.com").performClick()
        waitFor { shows("item-name-edit") }
        compose.onNodeWithTag("item-name-edit").assertContentDescriptionEquals("Rename").performClick()
        replaceNameAndFinish("Kettle", listId)
    }
}
