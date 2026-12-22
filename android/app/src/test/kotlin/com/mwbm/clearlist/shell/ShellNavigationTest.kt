package com.mwbm.clearlist.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ShellTab
import com.mwbm.clearlist.feature.home.NEW_LIST_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.reflect.KClass

/** The two tabs (iOS ContentView's TabView): their own back stacks, back, the tab bars per style, New list. */
@Config(application = Application::class)
@RunWith(AndroidJUnit4::class)
class ShellNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var nav: NavHostController
    private var style by mutableStateOf(ClearlistStyle.NATIVE)
    private var hasAnyLists by mutableStateOf(true)
    private var openListId by mutableStateOf("")
    private var newListTaps = 0

    /** What the Lists tab's effects were last given: Home's entry, and how to open a list. */
    private var listsTab: Pair<NavBackStackEntry, (UUID) -> Unit>? = null

    private fun show(initial: ClearlistStyle = ClearlistStyle.NATIVE) {
        style = initial
        compose.setContent {
            ClearlistTheme(style = style, darkMode = false) {
                MainShell(
                    navController = rememberNavController().also { nav = it },
                    openListId = openListId,
                    onNewList = { newListTaps++ },
                    home = { _, tabBar -> HomePlaceholder { tabBar(hasAnyLists) } },
                    listsTab = { home, openList ->
                        DisposableEffect(home) {
                            listsTab = home to openList
                            onDispose { listsTab = null }
                        }
                    },
                )
            }
        }
    }

    private fun isTab(title: String) = hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tab(title: String) = compose.onNode(isTab(title))

    private fun tabIsShown(title: String) = compose.onAllNodes(isTab(title)).fetchSemanticsNodes().isNotEmpty()

    private fun on(route: KClass<*>) = nav.currentDestination?.hasRoute(route) == true

    private fun push(route: Any) = compose.runOnIdle { nav.navigate(route) }

    /** Changes tab as a link or a shortcut does ([ShellTab.select]), from a list too, which has no tab bar. */
    private fun select(tab: ShellTab) {
        compose.runOnIdle { tab.select(nav) }
        compose.waitForIdle()
    }

    private fun back() =
        compose.runOnIdle {
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }

    @Test
    fun `it opens on Home with Lists selected`() {
        show()
        compose.waitForIdle()
        assertTrue(on(HomeRoute::class))
        tab("Lists").assertIsSelected()
        tab("Analytics").assertIsNotSelected()
    }

    /**
     * A list has no tab bar (M12s), so the Lists tab is left from its list by [ShellTab.select], as a link or a shortcut
     * changes tab, and comes back from Receipts' bar.
     */
    @Test
    fun `each tab keeps its own back stack`() {
        show()
        push(ListRoute("L1"))
        select(ShellTab.ANALYTICS)
        assertTrue(on(AnalyticsRoute::class))
        tab("Analytics").assertIsSelected()
        push(ReceiptsRoute)

        tab("Lists").performClick()
        compose.waitForIdle()
        assertTrue(on(ListRoute::class))
        assertEquals("L1", nav.currentBackStackEntry?.arguments?.getString("listId"))

        select(ShellTab.ANALYTICS)
        assertTrue(on(ReceiptsRoute::class))
    }

    @Test
    fun `back leaves a pushed screen, then Analytics for Lists, and Home is the last screen`() {
        show()
        tab("Analytics").performClick()
        push(ReceiptsRoute)
        back()
        compose.waitForIdle()
        assertTrue(on(AnalyticsRoute::class))
        back()
        compose.waitForIdle()
        assertTrue(on(HomeRoute::class))
        tab("Lists").assertIsSelected()
        // Nothing left to go back to: back now leaves the app.
        compose.runOnIdle { assertFalse(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }

    @Test
    fun `tapping Native's selected tab returns it to its first screen`() {
        show()
        tab("Analytics").performClick()
        push(ReceiptsRoute)
        push(ReceiptRoute("R1"))
        tab("Analytics").performClick()
        compose.waitForIdle()
        assertTrue(on(AnalyticsRoute::class))
    }

    @Test
    fun `Native's system tab bar stays on Analytics' pushed screens, the style bars only on a tab's first screen`() {
        show()
        tab("Analytics").performClick()
        for (route in listOf(ReceiptsRoute, ReceiptRoute("R1"), BasketTrackerRoute, BasketRoute("B1"))) {
            push(route)
            compose.waitForIdle()
            assertTrue("$route", tabIsShown("Lists"))
            tab("Analytics").assertIsSelected()
        }

        style = ClearlistStyle.LEDGER
        compose.waitForIdle()
        assertFalse(tabIsShown("Lists"))
        repeat(4) {
            back()
            compose.waitForIdle()
        }
        assertTrue(on(AnalyticsRoute::class))
        assertTrue(tabIsShown("Lists"))
        tab("Analytics").assertIsSelected()
    }

    /** iOS hides the tab bar on a list (`.toolbar(.hidden, for: .tabBar)`, ViewsListDetailView.swift:394; M12s). */
    @Test
    fun `Native's system tab bar hides on a list and is back on Home, and no style draws one there`() {
        show()
        push(ListRoute("L1"))
        compose.waitForIdle()
        assertFalse(tabIsShown("Lists"))
        assertFalse(tabIsShown("Analytics"))
        back()
        compose.waitForIdle()
        assertTrue(on(HomeRoute::class))
        tab("Lists").assertIsSelected()
        tab("Analytics").assertIsNotSelected()

        for (each in ClearlistStyle.entries) {
            style = each
            push(ListRoute("L1"))
            compose.waitForIdle()
            assertFalse("$each", tabIsShown("Analytics"))
            back()
            compose.waitForIdle()
            assertTrue("$each", tabIsShown("Analytics"))
        }
    }

    @Test
    fun `the style tab bars switch tabs, and a tap on the tab showing does nothing`() {
        for (each in listOf(ClearlistStyle.LEDGER, ClearlistStyle.TINT, ClearlistStyle.SOFT, ClearlistStyle.COMPACT)) {
            style = each
            if (each == ClearlistStyle.LEDGER) show(each)
            compose.waitForIdle()
            tab("Analytics").performClick()
            compose.waitForIdle()
            assertTrue("$each", on(AnalyticsRoute::class))
            tab("Analytics").assertIsSelected()
            tab("Analytics").performClick()
            compose.waitForIdle()
            assertTrue("$each", on(AnalyticsRoute::class))
            tab("Lists").performClick()
            compose.waitForIdle()
            assertTrue("$each", on(HomeRoute::class))
        }
    }

    @Test
    fun `changing style keeps both tabs' screens`() {
        show()
        tab("Analytics").performClick()
        push(ReceiptsRoute)
        tab("Lists").performClick()
        push(ListRoute("L1"))
        style = ClearlistStyle.SOFT
        compose.waitForIdle()
        assertTrue(on(ListRoute::class))
        back()
        compose.waitForIdle()
        tab("Analytics").performClick()
        compose.waitForIdle()
        assertTrue(on(ReceiptsRoute::class))
    }

    @Test
    fun `New list is on the Lists tab of the styles that draw it, once there are lists`() {
        show(ClearlistStyle.LEDGER)
        compose.onNodeWithTag(NEW_LIST_TAG).performClick()
        assertEquals(1, newListTaps)

        hasAnyLists = false
        compose.waitForIdle()
        compose.onNodeWithTag(NEW_LIST_TAG).assertDoesNotExist()
        hasAnyLists = true
        style = ClearlistStyle.COMPACT
        compose.waitForIdle()
        compose.onNodeWithTag(NEW_LIST_TAG).assertDoesNotExist()
        for (each in listOf(ClearlistStyle.TINT, ClearlistStyle.SOFT)) {
            style = each
            compose.waitForIdle()
            compose.onNodeWithTag(NEW_LIST_TAG).assertExists()
        }
        tab("Analytics").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(NEW_LIST_TAG).assertDoesNotExist()
        // Native's New List button belongs to Home's own bottom bar (M7).
        style = ClearlistStyle.NATIVE
        tab("Lists").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(NEW_LIST_TAG).assertDoesNotExist()
    }

    @Test
    fun `a list to open brings the Lists tab forward`() {
        show()
        tab("Analytics").performClick()
        compose.waitForIdle()
        openListId = "L1"
        compose.waitForIdle()
        tab("Lists").assertIsSelected()
        assertTrue(on(HomeRoute::class))
    }

    @Test
    fun `Home's effects run while the Lists tab shows, and a list it opens replaces one already open`() {
        show()
        compose.waitForIdle()
        val (home, openList) = checkNotNull(listsTab)
        assertTrue(home.destination.hasRoute(HomeRoute::class))

        val first = UUID.randomUUID()
        compose.runOnIdle { openList(first) }
        compose.waitForIdle()
        assertTrue(on(ListRoute::class))
        assertEquals(first.toString(), nav.currentBackStackEntry?.arguments?.getString("listId"))
        // Still running under a pushed list.
        assertEquals(home, listsTab?.first)

        val second = UUID.randomUUID()
        compose.runOnIdle { openList(second) }
        compose.waitForIdle()
        assertEquals(second.toString(), nav.currentBackStackEntry?.arguments?.getString("listId"))
        back()
        compose.waitForIdle()
        assertTrue(on(HomeRoute::class))

        tab("Analytics").performClick()
        compose.waitForIdle()
        assertEquals(null, listsTab)
        tab("Lists").performClick()
        compose.waitForIdle()
        assertTrue(listsTab?.first?.destination?.hasRoute(HomeRoute::class) == true)
    }

    @Test
    fun `both tabs' screens survive the Activity being recreated`() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                MainShell(rememberNavController().also { nav = it }, openListId = "", onNewList = {}, home = { _, tabBar ->
                    HomePlaceholder { tabBar(true) }
                })
            }
        }
        tab("Analytics").performClick()
        push(ReceiptsRoute)
        tab("Lists").performClick()
        push(ListRoute("L1"))
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertTrue(on(ListRoute::class))
        select(ShellTab.ANALYTICS)
        assertTrue(on(ReceiptsRoute::class))
    }
}
