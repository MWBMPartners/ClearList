package com.mwbm.clearlist.shell

import androidx.annotation.StringRes
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import com.mwbm.clearlist.R
import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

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

/** The two tabs (ContentView.swift:60-73), with iOS's titles and icons: the system tab bar's, and the style bar's. */
enum class ShellTab(
    val graph: Any,
    private val root: Any,
    private val graphClass: KClass<*>,
    @param:StringRes val title: Int,
    /** The system tab bar's icon (ContentView.swift:62, :71). */
    val systemSymbol: String,
    /** The style tab bar's icon (ViewsComponentsStyleKit.swift:20). */
    val styleSymbol: String,
) {
    LISTS(ListsTab, HomeRoute, ListsTab::class, R.string.tab_lists, "list.bullet", "list.bullet"),
    ANALYTICS(AnalyticsTab, AnalyticsRoute, AnalyticsTab::class, R.string.tab_analytics, "chart.bar.fill", "chart.bar"),
    ;

    /** Whether [destination] is on this tab. */
    fun contains(destination: NavDestination?): Boolean = destination?.hierarchy?.any { it.hasRoute(graphClass) } == true

    /** Whether [destination] is this tab's first screen, where the style tab bar shows. */
    fun isRoot(destination: NavDestination?): Boolean = destination?.hasRoute(root::class) == true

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
