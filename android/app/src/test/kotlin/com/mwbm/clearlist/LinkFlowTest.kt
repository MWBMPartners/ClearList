package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.entity.toDomain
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
import javax.inject.Inject

/**
 * Links on items through the whole app (holiday plan M1), signed out so no preview is asked for and the run needs no
 * network (iOS `ClearlistUITests.testTypedLinkMakesAnItemNamedAfterItsHostWithALinkChip`, ClearlistUITests.swift:445-479).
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
            shadowOf(Looper.getMainLooper()).idle()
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
}
