package com.mwbm.clearlist.shell

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.data.JoinNotice
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

/**
 * The whole app (iOS `ClearlistApp`'s window): the chosen style and Light & Dark, then the sign-in screen or the
 * tabs, rebuilt for each account generation (ClearlistApp.swift:185-210). [onDarkModeChanged] lets the Activity draw
 * the system bars to match.
 */
@Composable
fun ClearlistAppShell(
    viewModel: ShellViewModel,
    onDarkModeChanged: (Boolean) -> Unit = {},
) {
    val theme by viewModel.theme.collectAsStateWithLifecycle()
    val gate by viewModel.gate.collectAsStateWithLifecycle()
    val dark = theme.isDark(isSystemInDarkTheme())
    LaunchedEffect(dark) { onDarkModeChanged(dark) }
    ClearlistTheme(style = theme.style, darkMode = dark) {
        when (val current = gate) {
            Gate.SignIn -> SignInGatePlaceholder(onContinueWithoutSigningIn = viewModel::continueWithoutSigningIn)
            is Gate.Main ->
                key(current.lease.generation) {
                    LaunchedEffect(Unit) { viewModel.mainShown(current.lease) }
                    val hasAnyLists by viewModel.hasAnyLists.collectAsStateWithLifecycle()
                    val openListId by viewModel.openListId.collectAsStateWithLifecycle()
                    val notice by viewModel.joinNotice.collectAsStateWithLifecycle()
                    MainShell(
                        navController = rememberNavController(),
                        hasAnyLists = hasAnyLists,
                        openListId = openListId,
                        // The New List sheet comes with Home (M7).
                        onNewList = {},
                    )
                    notice?.let { JoinNoticeDialog(it, onDismiss = viewModel::dismissJoinNotice) }
                }
        }
    }
}

/**
 * The two tabs, each with its own back stack (iOS `ContentView`'s `TabView`, ContentView.swift:57-73). Native keeps
 * the system tab bar on every screen; the other styles draw their own on each tab's first screen only. Changing
 * style changes only the bar: both tabs keep their screens. A list Home is asked to open ([openListId]) brings the
 * Lists tab forward (ContentView.swift:188-191).
 */
@Composable
fun MainShell(
    navController: NavHostController,
    hasAnyLists: Boolean,
    openListId: String,
    onNewList: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val usesSystemTabBar = ClearlistTheme.metrics.usesSystemTabBar
    val backStack by navController.currentBackStackEntryAsState()
    val selected = ShellTab.of(backStack?.destination)
    LaunchedEffect(openListId) { if (openListId.isNotEmpty()) ShellTab.LISTS.select(navController) }

    // Read inside the destinations, so the graph itself never changes and no back stack is reset.
    val lists by rememberUpdatedState(hasAnyLists)
    val newList by rememberUpdatedState(onNewList)
    val select = remember(navController) { { tab: ShellTab -> tab.select(navController) } }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ClearlistTheme.colors.canvas,
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (usesSystemTabBar) SystemTabBar(selected, onSelect = select, onReselect = { it.popToRoot(navController) })
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = ListsTab,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            // iOS switches tabs at once; pushes get their slide with the screens they show (M7).
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
        ) {
            navigation<ListsTab>(startDestination = HomeRoute) {
                composable<HomeRoute> {
                    // ViewsHomeView.swift:381-382: New list once there are lists, except in Compact (it's in the list).
                    val offersNewList = lists && ClearlistTheme.style != ClearlistStyle.COMPACT
                    HomePlaceholder(tabBar = {
                        StyleTabBarIfDrawn(ShellTab.LISTS, select, onNewList = { newList() }.takeIf { offersNewList })
                    })
                }
                composable<ListRoute> { ListPlaceholder() }
            }
            navigation<AnalyticsTab>(startDestination = AnalyticsRoute) {
                composable<AnalyticsRoute> {
                    AnalyticsPlaceholder(tabBar = { StyleTabBarIfDrawn(ShellTab.ANALYTICS, select, onNewList = null) })
                }
                composable<ReceiptsRoute> { ReceiptsPlaceholder() }
            }
        }
    }
}

/** The style tab bar on a tab's first screen, except in Native, whose system bar is the Scaffold's. */
@Composable
private fun StyleTabBarIfDrawn(
    tab: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    if (!ClearlistTheme.metrics.usesSystemTabBar) StyleTabBarPlaceholder(tab, onSelect, onNewList)
}

/** "Couldn't Join List" with its reason and OK (ContentView.swift:198-205). */
@Composable
fun JoinNoticeDialog(
    notice: JoinNotice,
    onDismiss: () -> Unit,
) {
    val message =
        when (notice) {
            JoinNotice.SignInToJoin -> stringResource(R.string.join_sign_in_message)
            is JoinNotice.Failed -> notice.message
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.join_failed_title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}
