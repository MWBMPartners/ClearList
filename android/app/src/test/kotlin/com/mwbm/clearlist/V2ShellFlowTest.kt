package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.inject.Inject

/**
 * ClearList V2's shell on the app's Hilt graph (iOS `V2ShellUITests`): the three tabs with the switch on and V1's with it
 * off, where the app opens, where links land, and Insights. The switch is offered in debug builds only.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class V2ShellFlowTest {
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

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        assumeTrue(BuildConfig.DEBUG)
        hilt.inject()
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
    }

    private fun switchOn(start: StartScreen = StartScreen.LISTS) =
        runBlocking {
            settings.set(AppSetting.V2_SHELL, true)
            settings.set(AppSetting.V2_START_SCREEN, start)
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

    private fun open(link: String) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
        compose.waitForIdle()
    }

    private fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun isTab(title: String) = hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tab(title: String) = compose.onNode(isTab(title))

    private fun hasTab(title: String) = compose.onAllNodes(isTab(title)).fetchSemanticsNodes().isNotEmpty()

    private fun selected(title: String) = compose.onAllNodes(isTab(title) and isSelected()).fetchSemanticsNodes().isNotEmpty()

    private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun groceries() = runBlocking { lists.allLists().map { it.toDomain() } }.single()

    @Test
    fun `with the switch off the tabs are still Home, Lists and Folders`() {
        launch()
        assertTrue(hasTab("Home") && hasTab("Lists") && hasTab("Folders") && !hasTab("Analytics"))
        tab("Lists").assertIsSelected()
    }

    @Test
    fun `with the switch on there are Home, Lists and Folders, and it opens on Lists`() {
        switchOn()
        launch()
        assertTrue(hasTab("Home") && hasTab("Folders") && !hasTab("Analytics"))
        tab("Lists").assertIsSelected()
        tab("Home").performClick()
        waitFor { shows("dashboard") }
        tab("Folders").performClick()
        // The page shows before its folders are read.
        waitFor { shows("groups-home") && compose.onAllNodesWithText("No Folders Yet").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No Folders Yet").assertIsDisplayed()
    }

    @Test
    fun `Home opens a list over itself, and a widget link brings Lists forward`() {
        switchOn(StartScreen.HOME)
        launch()
        waitFor { selected("Home") }
        // The seeded Groceries is pinned, so Home shows it.
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val card = "home-card-pinned:${groceries().id}"
        waitFor { shows(card) }
        compose.onNodeWithTag(card).performClick()
        waitFor { !shows("dashboard") }
        back()
        waitFor { shows("dashboard") && selected("Home") }

        open("clearlist://list?id=${groceries().id}")
        // The list is up, which hides the tabs: the request is cleared a frame before the list is pushed.
        waitFor { settings[AppSetting.OPEN_LIST_ID].isEmpty() && !shows("dashboard") && !hasTab("Lists") }
        back()
        waitFor { selected("Lists") }
    }

    @Test
    fun `a link the app was opened with wins over the start screen`() {
        switchOn(StartScreen.HOME)
        launch("clearlist://list?id=0C3D5E2A-6F1B-4C11-9A7E-2B4D6F8A0C1E")
        waitFor { selected("Lists") }
    }

    @Test
    fun `Insights opens from Home's Settings, and Back returns to Home`() {
        switchOn(StartScreen.HOME)
        launch()
        waitFor { shows("home-settings") }
        compose.onNodeWithTag("home-settings").performClick()
        waitFor { shows("settings-insights") && shows("v2-shell") && shows("v2-start") }
        compose.onNodeWithTag("settings-insights").performScrollTo().performClick()
        waitFor { compose.onAllNodes(hasText("Insights")).fetchSemanticsNodes().isNotEmpty() && !shows("dashboard") }
        back()
        waitFor { shows("dashboard") && selected("Home") }
    }

    @Test
    fun `turning the switch off leaves the tab showing`() {
        switchOn()
        launch()
        tab("Folders").performClick()
        waitFor { shows("groups-home") }
        runBlocking { settings.set(AppSetting.V2_SHELL, false) }
        compose.waitForIdle()
        tab("Folders").assertIsSelected()
    }
}
