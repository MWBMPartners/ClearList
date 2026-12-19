package com.mwbm.clearlist.shell

import androidx.annotation.StringRes
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import com.mwbm.clearlist.R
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

/** The two tabs (ContentView.swift:69-84), with iOS's titles. Their icons are the design system's (`styleTab`). */
enum class ShellTab(
    val graph: Any,
    /** The tab's first screen. */
    private val root: Any,
    @param:StringRes val title: Int,
) {
    LISTS(ListsTab, HomeRoute, R.string.tab_lists),
    ANALYTICS(AnalyticsTab, AnalyticsRoute, R.string.tab_analytics),
    ;

    /** Whether [destination] is on this tab. */
    fun contains(destination: NavDestination?): Boolean = destination?.hierarchy?.any { it.hasRoute(graph::class) } == true

    companion object {
        /** The tab [destination] is on; Lists before anything is shown. */
        fun of(destination: NavDestination?): ShellTab = entries.firstOrNull { it.contains(destination) } ?: LISTS
    }

    /**
     * Shows this tab as it was left, saving the other's back stack (Navigation's multiple back stacks). Back from
     * Analytics' first screen returns to Lists, Android's rule for a start destination; iOS has no back between tabs.
     */
    fun select(navController: NavHostController) {
        if (contains(navController.currentDestination)) return
        navController.navigate(graph) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    /** Back to this tab's first screen (the system tab bar does this when its selected tab is tapped again). */
    fun popToRoot(navController: NavHostController) {
        navController.popBackStack(root, inclusive = false)
    }
}
