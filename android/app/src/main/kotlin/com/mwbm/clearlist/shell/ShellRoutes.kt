package com.mwbm.clearlist.shell

import androidx.annotation.StringRes
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.featureslogic.ShellTab
import kotlinx.serialization.Serializable

// Type-safe routes. Each tab is a nested graph with its own back stack (iOS gives each tab its own NavigationStack).

/** The Lists tab (iOS tab 0, `HomeView`). */
@Serializable
data object ListsTab

/** The Analytics tab (iOS tab 1, `NavigationStack { AnalyticsView }`). */
@Serializable
data object AnalyticsTab

/** Lists' first screen: Home (M7 draws it). */
@Serializable
data object HomeRoute

/** A list, pushed on the Lists tab (iOS `ListDetailView`; M7). [listId] as Home navigates to it. */
@Serializable
data class ListRoute(
    val listId: String,
)

/** A group, pushed on the Lists tab (docs/groups/DESIGN.md §5.3 3). [groupId] as Home navigates to it. */
@Serializable
data class GroupRoute(
    val groupId: String,
)

/** Analytics' first screen (iOS `AnalyticsView`; M11). */
@Serializable
data object AnalyticsRoute

/** Receipts, pushed on the Analytics tab (iOS `ReceiptsHistoryView`; M11). */
@Serializable
data object ReceiptsRoute

/** A receipt, pushed over Receipts (iOS `ReceiptDetailView`). [receiptId] as Receipts navigates to it. */
@Serializable
data class ReceiptRoute(
    val receiptId: String,
)

/** The Basket Tracker, pushed from Analytics' Overview (iOS `BasketTrackerView`; M11f). */
@Serializable
data object BasketTrackerRoute

/** A tracked basket, pushed over the Basket Tracker (iOS `BasketDetailView`). [basketId] as the tracker navigates to it. */
@Serializable
data class BasketRoute(
    val basketId: String,
)

// ClearList V2's tabs (docs/clearlist-v2/ARCHITECTURE.md A2). A list or group opened from Home or Groups has routes of its own,
// so it stays on that tab's back stack.

/** V2's Home tab (iOS `ShellTab.home`, `DashboardView`). */
@Serializable
data object DashboardTab

@Serializable
data object DashboardRoute

@Serializable
data class DashboardListRoute(
    val listId: String,
)

@Serializable
data class DashboardGroupRoute(
    val groupId: String,
)

/** V2's Groups tab (iOS `ShellTab.groups`, `GroupsHomeView`). */
@Serializable
data object GroupsTab

@Serializable
data object GroupsRoute

@Serializable
data class GroupsListRoute(
    val listId: String,
)

@Serializable
data class GroupsGroupRoute(
    val groupId: String,
)

/**
 * Insights: the Analytics screen over the current tab, where V2 has no Analytics tab (iOS `InsightsSheet`). [section] is the
 * section it opens on (`AnalyticsSection.raw`), "" for the overview.
 */
@Serializable
data class InsightsRoute(
    val section: String = "",
)

/** ClearList V2's recipe library (iOS `RecipeLibraryView`), over whichever tab opened it. */
@Serializable
data object RecipesRoute

/**
 * One recipe's page (iOS `RecipePage`). [name] is what a link to it calls it, shown when it can't be read; [servings] what
 * a planned meal asks for, 0 for the recipe's own.
 */
@Serializable
data class RecipePageRoute(
    val recipeId: String,
    val name: String = "",
    val servings: Int = 0,
)

/** The tab's graph. */
val ShellTab.graph: Any
    get() =
        when (this) {
            ShellTab.LISTS -> ListsTab
            ShellTab.ANALYTICS -> AnalyticsTab
            ShellTab.HOME -> DashboardTab
            ShellTab.GROUPS -> GroupsTab
        }

/** The tab's first screen. */
val ShellTab.root: Any
    get() =
        when (this) {
            ShellTab.LISTS -> HomeRoute
            ShellTab.ANALYTICS -> AnalyticsRoute
            ShellTab.HOME -> DashboardRoute
            ShellTab.GROUPS -> GroupsRoute
        }

/** iOS's titles (`ShellTab.title`). The icons are the design system's (`styleTab`). */
val ShellTab.title: Int
    @StringRes get() =
        when (this) {
            ShellTab.LISTS -> R.string.tab_lists
            ShellTab.ANALYTICS -> R.string.tab_analytics
            ShellTab.HOME -> R.string.tab_home
            ShellTab.GROUPS -> R.string.tab_groups
        }

/** Whether [destination] is on this tab. */
fun ShellTab.contains(destination: NavDestination?): Boolean = destination?.hierarchy?.any { it.hasRoute(graph::class) } == true

/** Whether [destination] is a list, which hides the system tab bar. */
fun isList(destination: NavDestination?): Boolean =
    destination != null &&
        (destination.hasRoute<ListRoute>() || destination.hasRoute<DashboardListRoute>() || destination.hasRoute<GroupsListRoute>())

/**
 * Shows this tab as it was left, saving the others' back stacks (Navigation's multiple back stacks). Back from another tab's
 * first screen returns to the first tab, Android's rule for a start destination; iOS has no back between tabs.
 */
fun ShellTab.select(navController: NavHostController) {
    // Insights sits over a tab (iOS's sheet): whatever asks for a tab closes it first, so it isn't saved with the one left.
    navController.popBackStack<InsightsRoute>(inclusive = true)
    navController.popBackStack<RecipesRoute>(inclusive = true)
    navController.popBackStack<RecipePageRoute>(inclusive = true)
    if (contains(navController.currentDestination)) return
    navController.navigate(graph) {
        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Back to this tab's first screen (the system tab bar does this when its selected tab is tapped again). */
fun ShellTab.popToRoot(navController: NavHostController) {
    navController.popBackStack(root, inclusive = false)
}
