package com.mwbm.clearlist.shell

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.JoinNotice
import com.mwbm.clearlist.core.data.RecipeLinkNotice
import com.mwbm.clearlist.core.data.ShortcutReply
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.StyleTabBar
import com.mwbm.clearlist.feature.analytics.AnalyticsScreen
import com.mwbm.clearlist.feature.analytics.AnalyticsViewModel
import com.mwbm.clearlist.feature.analytics.BasketDetailScreen
import com.mwbm.clearlist.feature.analytics.BasketDetailViewModel
import com.mwbm.clearlist.feature.analytics.BasketTrackerScreen
import com.mwbm.clearlist.feature.analytics.BasketTrackerViewModel
import com.mwbm.clearlist.feature.analytics.ExportSheet
import com.mwbm.clearlist.feature.analytics.ReceiptDetailScreen
import com.mwbm.clearlist.feature.analytics.ReceiptDetailViewModel
import com.mwbm.clearlist.feature.analytics.ReceiptsScreen
import com.mwbm.clearlist.feature.analytics.ReceiptsViewModel
import com.mwbm.clearlist.feature.auth.SignInScreen
import com.mwbm.clearlist.feature.home.HomeScreen
import com.mwbm.clearlist.feature.home.HomeViewModel
import com.mwbm.clearlist.feature.home.ReceiptDetectedViewModel
import com.mwbm.clearlist.feature.home.StartFromTemplatePrompt
import com.mwbm.clearlist.feature.listdetail.ListDetailScreen
import com.mwbm.clearlist.feature.listdetail.ListDetailViewModel
import com.mwbm.clearlist.feature.newlist.NewListSheet
import com.mwbm.clearlist.feature.newlist.NewListViewModel
import com.mwbm.clearlist.feature.receipts.BuyAgainRequest
import com.mwbm.clearlist.feature.receipts.BuyAgainSheet
import com.mwbm.clearlist.feature.receipts.ReceiptScanner
import com.mwbm.clearlist.feature.settings.SettingsSheet
import com.mwbm.clearlist.feature.settings.settingsViewModel
import com.mwbm.clearlist.feature.sharing.DisplayNamePromptHost
import java.util.UUID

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
            Gate.SignIn -> SignInScreen(hiltViewModel(), onContinueWithoutSigningIn = viewModel::continueWithoutSigningIn)
            is Gate.Main ->
                key(current.lease.generation) {
                    LaunchedEffect(Unit) { viewModel.mainShown(current.lease) }
                    val openListId by viewModel.openListId.collectAsStateWithLifecycle()
                    val notice by viewModel.joinNotice.collectAsStateWithLifecycle()
                    val recipeNotice by viewModel.recipeNotice.collectAsStateWithLifecycle()
                    val watchRefusal by viewModel.watchRefusal.collectAsStateWithLifecycle()
                    // The New List sheet while it shows: a new presentation each time it opens (iOS
                    // `showNewListSheet`), kept across Activity recreation. Home shows its own Archive sheet.
                    var newListPresentation by rememberSaveable { mutableStateOf<String?>(null) }
                    val onNewList = { newListPresentation = UUID.randomUUID().toString() }
                    // Settings while it shows (iOS `showSettings`, ViewsHomeView.swift:225-227), from Home's toolbar.
                    var settingsShown by rememberSaveable { mutableStateOf(false) }
                    // The template whose screen asked to start a list from it (its banner's Start List).
                    var templateStartId by rememberSaveable { mutableStateOf<String?>(null) }
                    // The receipt scanner while it shows (iOS `showReceiptScanner` on Analytics and Receipts): a new
                    // showing each time it opens.
                    var receiptScan by rememberSaveable { mutableStateOf<String?>(null) }
                    // The photo Home's receipt-detected card found, which that showing reads at once (iOS `initialImage`).
                    var receiptScanPhoto by rememberSaveable { mutableStateOf<String?>(null) }
                    val onScanReceipt = {
                        receiptScanPhoto = null
                        receiptScan = UUID.randomUUID().toString()
                    }
                    // Buy Again while it shows (iOS `showBuyAgain` on Home and on a receipt's screen), over whichever tab
                    // opened it.
                    var buyAgain by rememberSaveable(stateSaver = BuyAgainRequest.Saver) { mutableStateOf<BuyAgainRequest?>(null) }
                    // Export Data while it shows (iOS `showExportSheet` on Analytics): a new showing each time it opens.
                    var export by rememberSaveable { mutableStateOf<String?>(null) }
                    // A list asked for from outside (a notification's tap, a widget, a link, a shortcut) is what the
                    // person wants to see. These sheets are windows of their own over every screen, so the list would
                    // open behind whichever was up: they go first. (iOS pushes the list under its sheet: Settings stays
                    // up over it until closed, while New List goes, docs/ios-reference/notification-tap.)
                    val closeSheets = {
                        settingsShown = false
                        newListPresentation = null
                        templateStartId = null
                        receiptScan = null
                        receiptScanPhoto = null
                        buyAgain = null
                        export = null
                    }
                    MainShell(
                        navController = rememberNavController(),
                        openListId = openListId,
                        onNewList = onNewList,
                        home = { openList, tabBar ->
                            val home = hiltViewModel<HomeViewModel>()
                            HomeScreen(
                                home,
                                onOpenList = { openList(it.id) },
                                onNewList = onNewList,
                                tabBar = tabBar,
                                onShowSettings = { settingsShown = true },
                                // Find Receipts in Photos (M11h): its card's Scan reads the photo in the scanner.
                                receiptDetected = hiltViewModel<ReceiptDetectedViewModel>(),
                                onScanDetectedReceipt = { photo ->
                                    receiptScanPhoto = photo.uri
                                    receiptScan = UUID.randomUUID().toString()
                                },
                                // Into the list Home offers it for (iOS `firstGroceryList`, less any list waiting out a delete).
                                onBuyAgain = {
                                    home.state.value.content.primaryWritableList
                                        ?.let { buyAgain = BuyAgainRequest.FromHome(it.id) }
                                },
                            )
                        },
                        list = { route, onBack ->
                            // Home opens lists by their UUID; a route naming anything else closes at once.
                            when (val listId = Ids.parse(route)) {
                                null -> LaunchedEffect(route) { onBack() }
                                else ->
                                    ListDetailScreen(
                                        hiltViewModel<ListDetailViewModel, ListDetailViewModel.Factory> { it.create(listId) },
                                        onBack = onBack,
                                        onStartFromTemplate = { templateStartId = listId.toString() },
                                        // Its prompt is over the template, where a shake does nothing (iOS `templateStart`).
                                        callerPresenting = templateStartId == listId.toString(),
                                    )
                            }
                        },
                        listsTab = { homeEntry, openList ->
                            ListsTabEffects(hiltViewModel(homeEntry)) { id ->
                                closeSheets()
                                openList(id)
                            }
                            // "Start from Template" over the template's screen; Start opens the new list in its place
                            // (iOS sets `openListID`, ViewsListDetailView.swift:421).
                            templateStartId?.let(Ids::parse)?.let { templateId ->
                                StartFromTemplatePrompt(
                                    hiltViewModel<HomeViewModel>(homeEntry),
                                    templateId,
                                    onStarted = { openList(it.id) },
                                    onDismiss = { templateStartId = null },
                                )
                            }
                            // Settings over Home, with a view model of its own made from Home's entry.
                            if (settingsShown) SettingsSheet(settingsViewModel(homeEntry), onDismiss = { settingsShown = false })
                            // Over whatever the Lists tab shows, so it can slide away over the list it opens.
                            newListPresentation?.let { presentation ->
                                NewListSheet(
                                    hiltViewModel<NewListViewModel>(homeEntry),
                                    presentation,
                                    onOpenList = { openList(it.id) },
                                    onDismiss = { newListPresentation = null },
                                )
                            }
                        },
                        // The Analytics tab (M11a), Scan Receipt (M11b), Export Spending (M11g) and the Basket Tracker
                        // (M11f, its Overview card shown once a basket exists, as iOS's is).
                        analytics = { openReceipts, openBasketTracker, tabBar ->
                            AnalyticsScreen(
                                hiltViewModel<AnalyticsViewModel>(),
                                onOpenReceipts = openReceipts,
                                onScanReceipt = onScanReceipt,
                                tabBar = tabBar,
                                onExport = { export = UUID.randomUUID().toString() },
                                onOpenBasketTracker = openBasketTracker,
                            )
                        },
                        basketTracker = { openBasket, onBack ->
                            BasketTrackerScreen(hiltViewModel<BasketTrackerViewModel>(), onBack = onBack, onOpenBasket = openBasket)
                        },
                        basket = { route, onBack ->
                            // Baskets open by their UUID; a route naming anything else closes at once.
                            when (val basketId = Ids.parse(route)) {
                                null -> LaunchedEffect(route) { onBack() }
                                else ->
                                    BasketDetailScreen(
                                        hiltViewModel<BasketDetailViewModel, BasketDetailViewModel.Factory> { it.create(basketId) },
                                        onBack = onBack,
                                    )
                            }
                        },
                        receipts = { openReceipt, onBack ->
                            ReceiptsScreen(
                                hiltViewModel<ReceiptsViewModel>(),
                                onBack = onBack,
                                onOpenReceipt = openReceipt,
                                onScanReceipt = onScanReceipt,
                            )
                        },
                        receipt = { route, onBack ->
                            // Receipts open by their UUID; a route naming anything else closes at once.
                            when (val receiptId = Ids.parse(route)) {
                                null -> LaunchedEffect(route) { onBack() }
                                else ->
                                    ReceiptDetailScreen(
                                        hiltViewModel<ReceiptDetailViewModel, ReceiptDetailViewModel.Factory> { it.create(receiptId) },
                                        onBack = onBack,
                                        onBuyAgain = { buyAgain = BuyAgainRequest.FromReceipt(it.id) },
                                    )
                            }
                        },
                    )
                    // Over whichever tab opened it, as iOS's sheet covers the tab bar. A receipt read ends in its review,
                    // where it's saved (M11c).
                    receiptScan?.let { showing ->
                        key(showing) {
                            ReceiptScanner(
                                onDismiss = {
                                    receiptScan = null
                                    receiptScanPhoto = null
                                },
                                initialPhoto = receiptScanPhoto?.let(Uri::parse),
                            )
                        }
                    }
                    buyAgain?.let { request -> key(request) { BuyAgainSheet(request, onDismiss = { buyAgain = null }) } }
                    export?.let { showing -> key(showing) { ExportSheet(onDismiss = { export = null }) } }
                    notice?.let { JoinNoticeDialog(it, onDismiss = viewModel::dismissJoinNotice) }
                    recipeNotice?.let { RecipeNoticeDialog(it, onDismiss = viewModel::dismissRecipeNotice) }
                    watchRefusal?.let { WatchRefusalDialog(it, onDismiss = viewModel::watchRefusalSeen) }
                    ShortcutReplies(viewModel)
                    DisplayNamePromptHost(viewModel.joinNamePrompter)
                }
        }
    }
}

/**
 * What runs while the Lists tab shows, whichever of its screens is on top: Home opens the lists it is asked to
 * (`clearlist.openListID`, ViewsHomeView.swift:243-256) through [openRequested], and leaving the foreground ends a
 * delete's Undo window (ViewsComponentsListDeletionUndo.swift:116-118) so the deletion can't outlive the app.
 */
@Composable
private fun ListsTabEffects(
    home: HomeViewModel,
    openRequested: (UUID) -> Unit,
) {
    val open by rememberUpdatedState(openRequested)
    LaunchedEffect(home) { home.openRequests.collect { open(it) } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, ProcessLifecycleOwner.get()) { home.commitDelete() }
}

/**
 * Pushes a list on the Lists tab, over Home: a list already open there is replaced, as iOS gives each opened list
 * a new identity (ViewsHomeView.swift:237-242).
 */
fun NavHostController.openList(id: UUID) {
    navigate(ListRoute(id.toString())) { popUpTo<HomeRoute>() }
}

/**
 * The two tabs, each with its own back stack (iOS `ContentView`'s `TabView`, ContentView.swift:57-73). Native keeps
 * the system tab bar on every screen but a list, which hides it as iOS's does (`.toolbar(.hidden, for: .tabBar)`,
 * ViewsListDetailView.swift:395); the other styles draw their own on each tab's first screen only. Changing
 * style changes only the bar: both tabs keep their screens. A list Home is asked to open ([openListId]) brings the
 * Lists tab forward (ContentView.swift:188-191).
 *
 * [home] draws the Lists tab's first screen, given how to open a list and the style tab bar to draw, which it tells
 * whether there are lists (New list shows only then). [list] draws a pushed list from its route's id, given how to
 * close it. [listsTab] runs while the Lists tab shows, with Home's back stack entry (Home's view model lives there).
 * [analytics] draws the Analytics tab's first screen, given how to push Receipts and the Basket Tracker and the style
 * tab bar; [receipts] draws Receipts, given how to open a receipt and how to close; [receipt] a receipt from its
 * route's id; [basketTracker] the Basket Tracker, given how to open a basket and how to close; [basket] a basket from
 * its route's id.
 */
@Composable
fun MainShell(
    navController: NavHostController,
    openListId: String,
    onNewList: () -> Unit,
    modifier: Modifier = Modifier,
    home: @Composable (openList: (UUID) -> Unit, tabBar: @Composable (hasAnyLists: Boolean) -> Unit) -> Unit,
    list: @Composable (listId: String, onBack: () -> Unit) -> Unit = { _, _ -> ListPlaceholder() },
    listsTab: @Composable (home: NavBackStackEntry, openList: (UUID) -> Unit) -> Unit = { _, _ -> },
    analytics: @Composable (
        openReceipts: () -> Unit,
        openBasketTracker: () -> Unit,
        tabBar: @Composable () -> Unit,
    ) -> Unit = { _, _, tabBar -> AnalyticsPlaceholder(tabBar) },
    receipts: @Composable (openReceipt: (UUID) -> Unit, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
    receipt: @Composable (receiptId: String, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
    basketTracker: @Composable (openBasket: (UUID) -> Unit, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
    basket: @Composable (basketId: String, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
) {
    val usesSystemTabBar = ClearlistTheme.metrics.usesSystemTabBar
    val backStack by navController.currentBackStackEntryAsState()
    val selected = ShellTab.of(backStack?.destination)
    LaunchedEffect(openListId) { if (openListId.isNotEmpty()) ShellTab.LISTS.select(navController) }

    // Read inside the destinations, so the graph itself never changes and no back stack is reset.
    val homeScreen by rememberUpdatedState(home)
    val listScreen by rememberUpdatedState(list)
    val analyticsScreen by rememberUpdatedState(analytics)
    val receiptsScreen by rememberUpdatedState(receipts)
    val receiptScreen by rememberUpdatedState(receipt)
    val basketTrackerScreen by rememberUpdatedState(basketTracker)
    val basketScreen by rememberUpdatedState(basket)
    val newList by rememberUpdatedState(onNewList)
    val select = remember(navController) { { tab: ShellTab -> tab.select(navController) } }
    val openList = remember(navController) { { id: UUID -> navController.openList(id) } }
    if (selected == ShellTab.LISTS) {
        val homeEntry = remember(backStack) { runCatching { navController.getBackStackEntry<HomeRoute>() }.getOrNull() }
        homeEntry?.let { listsTab(it, openList) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ClearlistTheme.colors.canvas,
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (usesSystemTabBar && backStack?.destination?.hasRoute<ListRoute>() != true) {
                SystemTabBar(selected, onSelect = select, onReselect = { it.popToRoot(navController) })
            }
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
                    homeScreen(openList) { hasAnyLists ->
                        // ViewsHomeView.swift:381-382: New list once there are lists, except in Compact (it's in the list).
                        val offersNewList = hasAnyLists && ClearlistTheme.style != ClearlistStyle.COMPACT
                        StyleTabBarIfDrawn(ShellTab.LISTS, select, onNewList = { newList() }.takeIf { offersNewList })
                    }
                }
                composable<ListRoute> { entry ->
                    // Closes only while it's the screen on top, so a list that goes as Back is pressed isn't popped twice.
                    val close = { if (navController.currentBackStackEntry == entry) navController.popBackStack() }
                    listScreen(entry.toRoute<ListRoute>().listId) { close() }
                }
            }
            navigation<AnalyticsTab>(startDestination = AnalyticsRoute) {
                composable<AnalyticsRoute> {
                    analyticsScreen(
                        { navController.navigate(ReceiptsRoute) { launchSingleTop = true } },
                        { navController.navigate(BasketTrackerRoute) { launchSingleTop = true } },
                    ) {
                        StyleTabBarIfDrawn(ShellTab.ANALYTICS, select, onNewList = null)
                    }
                }
                composable<ReceiptsRoute> { entry ->
                    val close = { if (navController.currentBackStackEntry == entry) navController.popBackStack() }
                    receiptsScreen({ id -> navController.navigate(ReceiptRoute(id.toString())) { launchSingleTop = true } }) { close() }
                }
                composable<ReceiptRoute> { entry ->
                    // Closes only while it's the screen on top: a receipt deleted as Back is pressed isn't popped twice.
                    val close = { if (navController.currentBackStackEntry == entry) navController.popBackStack() }
                    receiptScreen(entry.toRoute<ReceiptRoute>().receiptId) { close() }
                }
                composable<BasketTrackerRoute> { entry ->
                    val close = { if (navController.currentBackStackEntry == entry) navController.popBackStack() }
                    basketTrackerScreen({ id -> navController.navigate(BasketRoute(id.toString())) { launchSingleTop = true } }) { close() }
                }
                composable<BasketRoute> { entry ->
                    // Closes only while it's the screen on top: a basket deleted as Back is pressed isn't popped twice.
                    val close = { if (navController.currentBackStackEntry == entry) navController.popBackStack() }
                    basketScreen(entry.toRoute<BasketRoute>().basketId) { close() }
                }
            }
        }
    }
}

/**
 * The style tab bar (M6b's `StyleTabBar`, iOS `StyleTabBar`) on a tab's first screen, except in Native, whose system
 * bar is the Scaffold's.
 */
@Composable
private fun StyleTabBarIfDrawn(
    tab: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    if (!ClearlistTheme.metrics.usesSystemTabBar) {
        StyleTabBar(tab.styleTab, onSelect = { onSelect(ShellTab.of(it)) }, modifier = Modifier.fillMaxWidth(), onNewList = onNewList)
    }
}

/**
 * What a launcher shortcut or App Action answers (M13c; iOS: what Siri shows and says for an App Intent): the reply in
 * an alert under the intent's title, or as a toast for Start Shopping, whose answer is the list it opens (iOS
 * `openAppWhenRun`); Export Analytics Data's JSON in the share sheet, as AI Shortcuts Pack's Share Data for AI hands it.
 */
@Composable
private fun ShortcutReplies(viewModel: ShellViewModel) {
    val reply by viewModel.shortcutReply.collectAsStateWithLifecycle()
    val export by viewModel.shortcutExport.collectAsStateWithLifecycle()
    val context = LocalContext.current
    reply?.let { shown ->
        if (shown.isBrief) {
            LaunchedEffect(shown) {
                Toast.makeText(context, shown.message, Toast.LENGTH_LONG).show()
                viewModel.shortcutReplyShown()
            }
        } else {
            ShortcutReplyDialog(shown, onDismiss = viewModel::shortcutReplyShown)
        }
    }
    LaunchedEffect(export) {
        val json = export ?: return@LaunchedEffect
        viewModel.shortcutExportShared()
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, json)
        try {
            context.startActivity(Intent.createChooser(send, null))
        } catch (_: ActivityNotFoundException) {
            // Nothing can take it: as iOS's Shortcuts action with no next action.
        }
    }
}

/** A shortcut's reply: the intent's title, iOS's words, and OK. */
@Composable
fun ShortcutReplyDialog(
    reply: ShortcutReply,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(reply.title) },
        text = { Text(reply.message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** "Couldn't Import Recipe" with its reason and OK (ContentView.swift:198-205, :784, :814). */
@Composable
fun RecipeNoticeDialog(
    notice: RecipeLinkNotice,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recipe_import_failed_title)) },
        text = { Text(notice.message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** "Couldn't Save Changes" with why the phone refused a watch's tick, and OK (ContentView.swift:206-212). */
@Composable
fun WatchRefusalDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.watch_refused_title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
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
