package com.mwbm.clearlist.shell

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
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
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.JoinNotice
import com.mwbm.clearlist.core.data.LinkConfirmationCopy
import com.mwbm.clearlist.core.data.LinkWriteNotice
import com.mwbm.clearlist.core.data.RecipeLinkNotice
import com.mwbm.clearlist.core.data.ShortcutReply
import com.mwbm.clearlist.core.data.inbox.InboxBookingAnswering
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistTab
import com.mwbm.clearlist.core.designsystem.component.LocalItemPictures
import com.mwbm.clearlist.core.designsystem.component.LocalSmartCapture
import com.mwbm.clearlist.core.designsystem.component.StyleTabBar
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.ShellTab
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
import com.mwbm.clearlist.feature.bills.BalanceScope
import com.mwbm.clearlist.feature.bills.BalancesSheet
import com.mwbm.clearlist.feature.bills.BillClaimSheet
import com.mwbm.clearlist.feature.bills.BillRef
import com.mwbm.clearlist.feature.bills.BillScanner
import com.mwbm.clearlist.feature.bills.BillScope
import com.mwbm.clearlist.feature.bills.BillsSheet
import com.mwbm.clearlist.feature.bills.GrocerySplitSheet
import com.mwbm.clearlist.feature.bills.PersonalBillsScreen
import com.mwbm.clearlist.feature.bills.QuickExpenseRequest
import com.mwbm.clearlist.feature.bills.QuickExpenseSheet
import com.mwbm.clearlist.feature.bills.SettlementAlertEffect
import com.mwbm.clearlist.feature.bills.TripBalancesSheet
import com.mwbm.clearlist.feature.cooking.CookingBar
import com.mwbm.clearlist.feature.cooking.CookingBarViewModel
import com.mwbm.clearlist.feature.cooking.CookingHost
import com.mwbm.clearlist.feature.cooking.CookingViewModel
import com.mwbm.clearlist.feature.groups.GroupScreen
import com.mwbm.clearlist.feature.groups.GroupsHomeScreen
import com.mwbm.clearlist.feature.groups.GroupsHomeViewModel
import com.mwbm.clearlist.feature.home.AskPresenter
import com.mwbm.clearlist.feature.home.AskViewModel
import com.mwbm.clearlist.feature.home.DashboardScreen
import com.mwbm.clearlist.feature.home.DashboardViewModel
import com.mwbm.clearlist.feature.home.HomeInbox
import com.mwbm.clearlist.feature.home.HomeScreen
import com.mwbm.clearlist.feature.home.HomeViewModel
import com.mwbm.clearlist.feature.home.ListRowsHost
import com.mwbm.clearlist.feature.home.StartFromTemplatePrompt
import com.mwbm.clearlist.feature.inbox.InboxChromeViewModel
import com.mwbm.clearlist.feature.inbox.InboxFiledNoticeHost
import com.mwbm.clearlist.feature.inbox.InboxOpeners
import com.mwbm.clearlist.feature.inbox.InboxSheetHost
import com.mwbm.clearlist.feature.inbox.InboxSmartCapture
import com.mwbm.clearlist.feature.listdetail.AskReviewSheet
import com.mwbm.clearlist.feature.listdetail.ListDetailScreen
import com.mwbm.clearlist.feature.listdetail.ListDetailViewModel
import com.mwbm.clearlist.feature.listdetail.ProjectDestination
import com.mwbm.clearlist.feature.listdetail.ProjectSheet
import com.mwbm.clearlist.feature.listdetail.RecipeLibraryScreen
import com.mwbm.clearlist.feature.listdetail.RecipeScreen
import com.mwbm.clearlist.feature.listdetail.RunningLowHints
import com.mwbm.clearlist.feature.listdetail.projectSheetViewModel
import com.mwbm.clearlist.feature.newlist.NewListSheet
import com.mwbm.clearlist.feature.newlist.NewListViewModel
import com.mwbm.clearlist.feature.receipts.BuyAgainRequest
import com.mwbm.clearlist.feature.receipts.BuyAgainSheet
import com.mwbm.clearlist.feature.receipts.GrocerySplitHost
import com.mwbm.clearlist.feature.receipts.LocalGrocerySplitHost
import com.mwbm.clearlist.feature.receipts.ReceiptScanner
import com.mwbm.clearlist.feature.settings.LearnedRulesPage
import com.mwbm.clearlist.feature.settings.SettingsSheet
import com.mwbm.clearlist.feature.settings.settingsViewModel
import com.mwbm.clearlist.feature.sharing.ActivityFeedSheet
import com.mwbm.clearlist.feature.sharing.DisplayNamePromptHost
import com.mwbm.clearlist.feature.sharing.ShareListSheet
import com.mwbm.clearlist.feature.sharing.shareListViewModel
import com.mwbm.clearlist.feature.trip.AddToTripSheet
import com.mwbm.clearlist.feature.trip.BookingAddedToast
import com.mwbm.clearlist.feature.trip.BookingImportRoute
import com.mwbm.clearlist.feature.trip.BookingImportTarget
import com.mwbm.clearlist.feature.trip.InboxBookingChangeSheet
import com.mwbm.clearlist.feature.trip.ListOrTrip
import com.mwbm.clearlist.feature.trip.TripRoot
import kotlinx.coroutines.launch
import java.util.UUID
import com.mwbm.clearlist.feature.listdetail.R as ListDetailR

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
    val pictures by viewModel.pictures.collectAsStateWithLifecycle()
    val gate by viewModel.gate.collectAsStateWithLifecycle()
    val dark = theme.isDark(isSystemInDarkTheme())
    LaunchedEffect(dark) { onDarkModeChanged(dark) }
    // The grocery split's sheet (holiday plan M9.9): `:feature:bills` has it, `:feature:receipts` can't reach it, so the review asks for it
    // through here; Receipt details asks for it by `onSplit`.
    val grocerySplitHost = remember { GrocerySplitHost { request, onClosed -> GrocerySplitSheet(request, onClosed) } }
    CompositionLocalProvider(LocalItemPictures provides pictures) {
        ClearlistTheme(style = theme.style, darkMode = dark) {
            when (val current = gate) {
                Gate.SignIn -> SignInScreen(hiltViewModel(), onContinueWithoutSigningIn = viewModel::continueWithoutSigningIn)
                is Gate.Main ->
                    key(current.lease.generation) {
                        CompositionLocalProvider(LocalGrocerySplitHost provides grocerySplitHost) {
                            LaunchedEffect(current.lease.generation) { viewModel.accountShown(current.lease) }
                            val openListId by viewModel.openListId.collectAsStateWithLifecycle()
                            val notice by viewModel.joinNotice.collectAsStateWithLifecycle()
                            val recipeNotice by viewModel.recipeNotice.collectAsStateWithLifecycle()
                            val watchRefusal by viewModel.watchRefusal.collectAsStateWithLifecycle()
                            val pendingLink by viewModel.pendingLink.collectAsStateWithLifecycle()
                            val linkNotice by viewModel.linkNotice.collectAsStateWithLifecycle()
                            // The New List sheet while it shows: a new presentation each time it opens (iOS
                            // `showNewListSheet`), kept across Activity recreation. Home shows its own Archive sheet.
                            var newListPresentation by rememberSaveable { mutableStateOf<String?>(null) }
                            // The folder a new list goes into, when its page asked for the list.
                            var newListFolder by rememberSaveable { mutableStateOf<String?>(null) }
                            val onNewList = {
                                newListFolder = null
                                newListPresentation = UUID.randomUUID().toString()
                            }
                            // New Project while it shows: the group it goes into ("" for none) and the showing's key.
                            var newProject by rememberSaveable { mutableStateOf<String?>(null) }
                            val onNewProject = { group: UUID? -> newProject = "${group ?: ""}|${UUID.randomUUID()}" }
                            // Why a new project stayed outside its group (iOS `GroupPage.errorText`).
                            var projectNotice by rememberSaveable { mutableStateOf<String?>(null) }
                            // Settings while it shows (iOS `showSettings`, ViewsHomeView.swift:352-354), from Home's toolbar.
                            var settingsShown by rememberSaveable { mutableStateOf(false) }
                            // The Smart Inbox's sheet (iOS `showInbox`, ViewsHomeView.swift:51), opened from its toolbar icon, which shows
                            // once smart filing is on or the inbox holds something.
                            var inboxShown by rememberSaveable { mutableStateOf(false) }
                            val inboxChrome by hiltViewModel<InboxChromeViewModel>().chrome.collectAsStateWithLifecycle()
                            val homeInbox =
                                remember(inboxChrome) {
                                    HomeInbox(inboxChrome.shown, inboxChrome.badge, inboxChrome.value) {
                                        inboxShown =
                                            true
                                    }
                                }
                            val navController = rememberNavController()
                            val v2 by viewModel.v2.collectAsStateWithLifecycle()
                            val resources = LocalResources.current
                            // Decided once, and kept: the graph's start never moves under a running app.
                            val startHome = rememberSaveable { viewModel.launchTab() == ShellTab.HOME }
                            // The template whose screen asked to start a list from it (its banner's Start List).
                            var templateStartId by rememberSaveable { mutableStateOf<String?>(null) }
                            // The group Share Group opens the share sheet for (a group's root shares as a list does, docs/groups/DESIGN.md D7).
                            var shareGroupId by remember { mutableStateOf<UUID?>(null) }
                            // The receipt scanner while it shows (iOS `showReceiptScanner` on Analytics and Receipts): a new
                            // showing each time it opens.
                            var receiptScan by rememberSaveable { mutableStateOf<String?>(null) }
                            val onScanReceipt = { receiptScan = UUID.randomUUID().toString() }
                            // Split a Bill on Receipts (iOS `showBillScanner` there), the personal bills (its Bills row), and a saved
                            // bill's claim screen, which opens once the scanner has closed (holiday plan M7).
                            var billScan by rememberSaveable { mutableStateOf<String?>(null) }
                            var personalBills by rememberSaveable { mutableStateOf(false) }
                            var savedBill by rememberSaveable { mutableStateOf<String?>(null) }
                            var openedBill by rememberSaveable { mutableStateOf<String?>(null) }
                            // Buy Again while it shows (iOS `showBuyAgain` on Home and on a receipt's screen), over whichever tab
                            // opened it.
                            var buyAgain by rememberSaveable(stateSaver = BuyAgainRequest.Saver) { mutableStateOf<BuyAgainRequest?>(null) }
                            // The grocery split sheet over Receipt details (iOS `splitRequest` there), kept over a configuration change; the
                            // review's is shown by the review itself.
                            val splitShowing = hiltViewModel<GrocerySplitShowing>()
                            val grocerySplit = splitShowing.request(current.lease.generation)
                            // Export Data while it shows (iOS `showExportSheet` on Analytics): a new showing each time it opens.
                            var export by rememberSaveable { mutableStateOf<String?>(null) }
                            // An archived trip, opened from the Archive: its screens with nothing to change (iOS `ArchivedListDetailView`).
                            var archivedTrip by rememberSaveable { mutableStateOf<String?>(null) }
                            // A list asked for from outside (a notification's tap, a widget, a link, a shortcut) is what the
                            // person wants to see. These sheets are windows of their own over every screen, so the list would
                            // open behind whichever was up: they go first. (iOS pushes the list under its sheet: Settings stays
                            // up over it until closed, while New List goes, docs/ios-reference/notification-tap.)
                            // A tapped Smart Inbox alert (iOS `openInboxRequest`, ViewsHomeView.swift:390): the sheet opens, once.
                            val inboxRequest by viewModel.openInbox.collectAsStateWithLifecycle()
                            val closeSheets = {
                                settingsShown = false
                                inboxShown = false
                                newListPresentation = null
                                newProject = null
                                templateStartId = null
                                receiptScan = null
                                billScan = null
                                openedBill = null
                                buyAgain = null
                                export = null
                            }
                            LaunchedEffect(inboxRequest) {
                                if (inboxRequest != null) {
                                    closeSheets()
                                    inboxShown = true
                                    viewModel.inboxOpened()
                                }
                            }
                            // The widget links that open a surface rather than a list (docs/widgets/DESIGN.md W21): the receipt
                            // scanner, the Smart Inbox (only once smart filing is on, as iOS), and a group's page (the router has
                            // already checked the account can read it).
                            val scannerLink by viewModel.openReceiptScanner.collectAsStateWithLifecycle()
                            val inboxLink by viewModel.openInboxLink.collectAsStateWithLifecycle()
                            val groupLink by viewModel.openGroupId.collectAsStateWithLifecycle()
                            LaunchedEffect(scannerLink) {
                                if (scannerLink) {
                                    closeSheets()
                                    ShellTab.LISTS.select(navController)
                                    onScanReceipt()
                                    viewModel.widgetLinkHandled(AppSetting.OPEN_RECEIPT_SCANNER)
                                }
                            }
                            LaunchedEffect(inboxLink, inboxChrome.shown) {
                                if (inboxLink) {
                                    if (inboxChrome.shown) {
                                        closeSheets()
                                        ShellTab.LISTS.select(navController)
                                        inboxShown = true
                                    }
                                    viewModel.widgetLinkHandled(AppSetting.OPEN_INBOX)
                                }
                            }
                            val todayLink by viewModel.openToday.collectAsStateWithLifecycle()
                            LaunchedEffect(todayLink) {
                                if (todayLink) {
                                    closeSheets()
                                    ShellTab.HOME.select(navController)
                                    viewModel.widgetLinkHandled(AppSetting.OPEN_TODAY)
                                }
                            }
                            LaunchedEffect(groupLink) {
                                if (groupLink.isNotEmpty()) {
                                    closeSheets()
                                    ShellTab.GROUPS.select(navController)
                                    navController.navigate(GroupsGroupRoute(groupLink)) { launchSingleTop = true }
                                    viewModel.widgetLinkHandled(AppSetting.OPEN_GROUP_ID)
                                }
                            }
                            val openRecipe = { id: UUID, name: String?, servings: Int? ->
                                navController.navigate(RecipePageRoute(id.toString(), name.orEmpty(), servings ?: 0)) {
                                    launchSingleTop =
                                        true
                                }
                            }
                            val openGroup = { id: UUID, route: Any ->
                                viewModel.opened(id)
                                navController.navigate(route) { launchSingleTop = true }
                            }
                            // V2: "Ask ClearList…" from a list, a project or a launcher shortcut. Nothing here sends a question. V1 never
                            // makes the view model, so it never asks the server whether Ask is there.
                            val ask = if (v2) hiltViewModel<AskViewModel>(key = "shell-ask") else null
                            // Where "Add as Item Instead" goes: the list or project Ask was opened on; "" for a shortcut.
                            var askTarget by rememberSaveable { mutableStateOf("") }
                            val askOffered = ask?.offered?.collectAsStateWithLifecycle()?.value == true
                            val openAsk: (UUID) -> (() -> Unit)? = { id ->
                                ask?.takeIf { askOffered }?.let { model ->
                                    {
                                        askTarget = id.toString()
                                        model.openOn(id)
                                    }
                                }
                            }
                            val askLink by viewModel.askLink.collectAsStateWithLifecycle()
                            LaunchedEffect(askLink, ask) {
                                val words = askLink ?: return@LaunchedEffect
                                if (ask != null) {
                                    closeSheets()
                                    askTarget = ""
                                    ask.openShortcut(words)
                                }
                                viewModel.askLinkHandled()
                            }
                            // Cooking covers the app (iOS's full-screen cover): nothing under it is read or touched.
                            val cookingRequest by viewModel.cooking.collectAsStateWithLifecycle()
                            val cooking = cookingRequest.takeIf { v2 }
                            LaunchedEffect(cooking?.id) { if (cooking != null) closeSheets() }
                            val cookingBar: @Composable () -> Unit = {
                                CookingBar(hiltViewModel<CookingBarViewModel>(), viewModel::openCooking)
                            }
                            // V2's camera and add button, for the screens whose modules don't know the Smart Inbox.
                            val smartCapture = remember { InboxSmartCapture { settingsShown = true } }
                            CompositionLocalProvider(LocalSmartCapture provides smartCapture.takeIf { v2 }) {
                                MainShell(
                                    navController = navController,
                                    modifier = if (cooking != null) Modifier.clearAndSetSemantics {} else Modifier,
                                    cookingBar = cookingBar.takeIf { v2 },
                                    openListId = openListId,
                                    onNewList = onNewList,
                                    startHome = startHome,
                                    onOpened = viewModel::opened,
                                    dashboard = { openList, goToLists, tabBar ->
                                        DashboardScreen(
                                            hiltViewModel<DashboardViewModel>(),
                                            hiltViewModel<HomeViewModel>(),
                                            hiltViewModel<AskViewModel>(),
                                            onOpenList = openList,
                                            onOpenSettings = { settingsShown = true },
                                            onGoToLists = goToLists,
                                            tabBar = tabBar,
                                            inbox = homeInbox,
                                            onGoToGroups = { ShellTab.GROUPS.select(navController) },
                                            onShare = { shareGroupId = it },
                                            onOpenRecipe = { openRecipe(it, null, null) },
                                            balancesSheet = { id, shared, onDismiss ->
                                                BalancesSheet(BalanceScope.list(id, shared), onDismiss)
                                            },
                                            askReview = { review, onSaved, onDismiss -> AskReviewSheet(review, onSaved, onDismiss) },
                                            onOpenReceipts = { opening ->
                                                val receipt = opening.receiptId
                                                navController.navigate(
                                                    if (receipt ==
                                                        null
                                                    ) {
                                                        ReceiptsRoute(opening.search)
                                                    } else {
                                                        ReceiptRoute(receipt.toString())
                                                    },
                                                ) { launchSingleTop = true }
                                            },
                                        )
                                    },
                                    groups = { tabBar ->
                                        GroupsHomeScreen(
                                            hiltViewModel<GroupsHomeViewModel>(),
                                            onOpenGroup = { openGroup(it, GroupsGroupRoute(it.toString())) },
                                            tabBar = tabBar,
                                            onOpenProject = {
                                                viewModel.opened(it)
                                                navController.openList(it)
                                            },
                                            onNewProject = { onNewProject(null) }.takeIf { v2 },
                                            onShare = { shareGroupId = it },
                                        )
                                    },
                                    insights = { section, openReceipts, openBasketTracker, onBack ->
                                        val analytics = hiltViewModel<AnalyticsViewModel>()
                                        // The section asked for, once: the person's own pick stays after that.
                                        var chosen by rememberSaveable { mutableStateOf(false) }
                                        LaunchedEffect(analytics) {
                                            if (!chosen) {
                                                AnalyticsSection.entries.firstOrNull { it.raw == section }?.let(
                                                    analytics::selectSection,
                                                )
                                            }
                                            chosen = true
                                        }
                                        AnalyticsScreen(
                                            analytics,
                                            onOpenReceipts = openReceipts,
                                            onScanReceipt = onScanReceipt,
                                            tabBar = {},
                                            onExport = { export = UUID.randomUUID().toString() },
                                            onOpenBasketTracker = openBasketTracker,
                                            onBack = onBack,
                                        )
                                    },
                                    home = { openList, tabBar ->
                                        val home = hiltViewModel<HomeViewModel>()
                                        HomeScreen(
                                            home,
                                            onOpenList = { openList(it.id) },
                                            // There is no Analytics tab: Lists' search finds Insights.
                                            onShowInsights = { navController.navigate(InsightsRoute()) { launchSingleTop = true } },
                                            onNewList = onNewList,
                                            tabBar = tabBar,
                                            onShowSettings = { settingsShown = true },
                                            inbox = homeInbox,
                                            onOpenArchivedTrip = { archivedTrip = it.toString() },
                                            onShowRecipes =
                                                {
                                                    navController.navigate(
                                                        RecipesRoute,
                                                    ) { launchSingleTop = true }
                                                }.takeIf { v2 },
                                            onShowReceipts =
                                                {
                                                    navController.navigate(
                                                        ReceiptsRoute(),
                                                    ) { launchSingleTop = true }
                                                }.takeIf { v2 },
                                            // Into the list Home offers it for (iOS `firstGroceryList`, less any list waiting out a delete).
                                            onBuyAgain = {
                                                home.state.value.content.primaryWritableList
                                                    ?.let { buyAgain = BuyAgainRequest.FromHome(it.id) }
                                            },
                                        )
                                    },
                                    group = { route, folders, onBack ->
                                        RouteId(route, onBack) { groupId ->
                                            val openList = { id: UUID ->
                                                viewModel.opened(id)
                                                navController.openList(id)
                                            }
                                            ListRowsHost(hiltViewModel<HomeViewModel>(folders), onOpenList = { openList(it.id) }) { rows ->
                                                GroupScreen(
                                                    groupId,
                                                    onClose = onBack,
                                                    onNewList = {
                                                        onNewList()
                                                        newListFolder = groupId.toString()
                                                    },
                                                    onShare = { shareGroupId = it },
                                                    folders = hiltViewModel<GroupsHomeViewModel>(folders),
                                                    listRows = rows,
                                                    onNewProject = { onNewProject(groupId) }.takeIf { v2 },
                                                    activitySheet = { entries, onDismiss -> ActivityFeedSheet(entries, onDismiss) },
                                                )
                                            }
                                        }
                                    },
                                    list = { route, onBack ->
                                        // Home opens lists by their UUID.
                                        RouteId(route, onBack) { listId ->
                                            // A trip or a stop opens the trip's screens on the trip's root (iOS `openListColumn`,
                                            // ViewsHomeView.swift:243-252); any other list its own.
                                            val listOrTrip: @Composable () -> Unit = {
                                                ListOrTrip(
                                                    listId,
                                                    trip = { rootId ->
                                                        TripRoot(
                                                            rootId,
                                                            onBack = onBack,
                                                            // The bill screens of a trip's nodes (seams review S1); a stop's bills are its own list's.
                                                            billScanner = { id, shared, onSaved, onDismiss ->
                                                                BillScanner(BillScope(id, shared), onDismiss, { onSaved(it.id) })
                                                            },
                                                            billsSheet = { id, shared, lists, onDismiss ->
                                                                BillsSheet(BillScope(id, shared), onDismiss, lists, tripRoot = rootId)
                                                            },
                                                            billSheet = { billId, id, shared, onDismiss ->
                                                                BillClaimSheet(BillRef(billId, id, shared), onDismiss)
                                                            },
                                                            // Balances over the whole trip, Add Expense on its root, and a tapped payment's route (M8 §9.2, §9.10).
                                                            balancesSheet = { root, shared, focus, onDismiss ->
                                                                TripBalancesSheet(root, shared, onDismiss, focus)
                                                            },
                                                            expenseSheet = { id, shared, onDismiss ->
                                                                QuickExpenseSheet(QuickExpenseRequest(id, shared), onDismiss)
                                                            },
                                                            settlementRoute = { ids, onOpen -> SettlementAlertEffect(ids, true, onOpen) },
                                                            v2 = v2,
                                                            checklist = { id, onClose -> TripChecklist(id, onClose) },
                                                            onOpenCopy = {
                                                                viewModel.opened(it)
                                                                navController.pushList(it)
                                                            },
                                                        )
                                                    },
                                                    list = {
                                                        ListDetailScreen(
                                                            hiltViewModel<ListDetailViewModel, ListDetailViewModel.Factory> {
                                                                it.create(
                                                                    listId,
                                                                )
                                                            },
                                                            onBack = onBack,
                                                            onStartFromTemplate = { templateStartId = listId.toString() },
                                                            onViewInsights = {
                                                                navController.navigate(InsightsRoute(AnalyticsSection.SPENDING.raw))
                                                            },
                                                            onAsk = openAsk(listId),
                                                            // Its prompt is over the template, where a shake does nothing (iOS `templateStart`).
                                                            callerPresenting = templateStartId == listId.toString(),
                                                            runningLow = { id, add -> if (v2) RunningLowHints(id, add) },
                                                            addToTripSheet = { id, onDismiss -> AddToTripSheet(id, onDismiss) },
                                                            billScanner = { id, shared, onSaved, onDismiss ->
                                                                BillScanner(BillScope(id, shared), onDismiss, { onSaved(it.id) })
                                                            },
                                                            billsSheet = {
                                                                id,
                                                                shared,
                                                                onDismiss,
                                                                ->
                                                                BillsSheet(BillScope(id, shared), onDismiss)
                                                            },
                                                            balancesSheet = { id, shared, focus, onDismiss ->
                                                                BalancesSheet(BalanceScope.list(id, shared), onDismiss, focus)
                                                            },
                                                            expenseSheet = { id, shared, onDismiss ->
                                                                QuickExpenseSheet(QuickExpenseRequest(id, shared), onDismiss)
                                                            },
                                                            settlementRoute = {
                                                                id,
                                                                onOpen,
                                                                ->
                                                                SettlementAlertEffect(listOf(id), true, onOpen)
                                                            },
                                                            billSheet = {
                                                                billId,
                                                                id,
                                                                shared,
                                                                onDismiss,
                                                                ->
                                                                BillClaimSheet(BillRef(billId, id, shared), onDismiss)
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                            if (v2) {
                                                ProjectDestination(
                                                    listId,
                                                    onBack = onBack,
                                                    onOpenList = {
                                                        viewModel.opened(it)
                                                        navController.pushList(it)
                                                    },
                                                    onShare = { shareGroupId = it },
                                                    onOpenRecipe = openRecipe,
                                                    reviewsDinner = true,
                                                    onAsk = openAsk(listId),
                                                    content = listOrTrip,
                                                )
                                            } else {
                                                listOrTrip()
                                            }
                                        }
                                    },
                                    recipes = { onBack ->
                                        RecipeLibraryScreen(
                                            onBack = onBack,
                                            onOpenRecipe = { openRecipe(it, null, null) },
                                            onOpenPlan = {
                                                viewModel.opened(it)
                                                navController.pushList(it)
                                            },
                                            onOpenInbox = { inboxShown = true }.takeIf { inboxChrome.shown },
                                        )
                                    },
                                    recipe = { route, onBack ->
                                        RouteId(route.recipeId, onBack) { recipeId ->
                                            RecipeScreen(
                                                recipeId,
                                                onBack = onBack,
                                                sharedName = route.name.ifEmpty { null },
                                                servings = route.servings.takeIf { it > 0 },
                                                // Pushed, so Back returns to the recipe it was suggested on.
                                                onOpenRecipe = { navController.navigate(RecipePageRoute(it.toString(), "", 0)) },
                                            )
                                        }
                                    },
                                    listsTab = { homeEntry, openList ->
                                        val home = hiltViewModel<HomeViewModel>(homeEntry)
                                        ListsTabEffects(home) { id ->
                                            closeSheets()
                                            openList(id)
                                        }
                                    },
                                    sheets = { entry, openList ->
                                        // The "Start List" prompt over the template's screen; Start opens the new list in its place
                                        // (iOS sets `openListID`, ViewsListDetailView.swift:518).
                                        shareGroupId?.let { id ->
                                            ShareListSheet(
                                                shareListViewModel(id),
                                                onDismiss = { shareGroupId = null },
                                                onLeave = { shareGroupId = null },
                                            )
                                        }
                                        templateStartId?.let(Ids::parse)?.let { templateId ->
                                            StartFromTemplatePrompt(
                                                hiltViewModel<HomeViewModel>(entry),
                                                templateId,
                                                onStarted = { openList(it.id) },
                                                onDismiss = { templateStartId = null },
                                            )
                                        }
                                        // Settings over Home, with a view model of its own made from Home's entry.
                                        if (settingsShown) {
                                            SettingsSheet(
                                                settingsViewModel(entry),
                                                onDismiss = { settingsShown = false },
                                                onOpenInsights = {
                                                    settingsShown = false
                                                    navController.navigate(InsightsRoute()) { launchSingleTop = true }
                                                },
                                            )
                                        }
                                        // A list or trip opens on Home once the sheet has closed; a receipt on the Analytics tab, over Receipts.
                                        if (inboxShown) {
                                            InboxSheetHost(
                                                InboxOpeners(
                                                    openList = openList,
                                                    openReceipt = { id ->
                                                        // Insights opens over this tab, with Receipts above it.
                                                        navController.navigate(InsightsRoute()) { launchSingleTop = true }
                                                        navController.navigate(ReceiptsRoute()) { launchSingleTop = true }
                                                        navController.navigate(ReceiptRoute(id.toString())) { launchSingleTop = true }
                                                    },
                                                    openRecipe = { id: UUID -> openRecipe(id, null, null) }.takeIf { v2 },
                                                    bookingSheet = inboxBookingSheet.takeIf { v2 },
                                                    learnedRules = inboxLearnedRules.takeIf { v2 },
                                                ),
                                                onDismiss = { inboxShown = false },
                                                viewModel = hiltViewModel(entry),
                                            )
                                        }
                                        // Over whatever the Lists tab shows, so it can slide away over the list it opens.
                                        newListPresentation?.let { presentation ->
                                            val filing = hiltViewModel<HomeViewModel>(entry)
                                            val scope = rememberCoroutineScope()
                                            NewListSheet(
                                                hiltViewModel<NewListViewModel>(entry),
                                                presentation,
                                                onOpenList = { list ->
                                                    val folder = newListFolder?.let(Ids::parse)
                                                    if (folder == null) {
                                                        openList(list.id)
                                                    } else {
                                                        // It opens once it is in the folder.
                                                        scope.launch {
                                                            filing.fileNewList(list, folder)
                                                            openList(list.id)
                                                        }
                                                    }
                                                },
                                                onDismiss = { newListPresentation = null },
                                            )
                                        }
                                    },
                                    // The Basket Tracker (M11f, its Insights card shown once a basket exists, as iOS's is).
                                    basketTracker = { openBasket, onBack ->
                                        BasketTrackerScreen(
                                            hiltViewModel<BasketTrackerViewModel>(),
                                            onBack = onBack,
                                            onOpenBasket = openBasket,
                                        )
                                    },
                                    basket = { route, onBack ->
                                        // Baskets open by their UUID.
                                        RouteId(route, onBack) { basketId ->
                                            BasketDetailScreen(
                                                hiltViewModel<BasketDetailViewModel, BasketDetailViewModel.Factory> { it.create(basketId) },
                                                onBack = onBack,
                                            )
                                        }
                                    },
                                    receipts = { search, openReceipt, onBack ->
                                        val receipts = hiltViewModel<ReceiptsViewModel>()
                                        // The words asked for, once: what the person types stays after that.
                                        var searched by rememberSaveable { mutableStateOf(false) }
                                        LaunchedEffect(receipts) {
                                            if (!searched && search.isNotEmpty()) receipts.search(search)
                                            searched = true
                                        }
                                        ReceiptsScreen(
                                            receipts,
                                            onBack = onBack,
                                            onOpenReceipt = openReceipt,
                                            onScanReceipt = onScanReceipt,
                                            onSplitBill = { billScan = UUID.randomUUID().toString() },
                                            onOpenBills = { personalBills = true },
                                        )
                                    },
                                    receipt = { route, onBack ->
                                        // Receipts open by their UUID.
                                        RouteId(route, onBack) { receiptId ->
                                            ReceiptDetailScreen(
                                                hiltViewModel<ReceiptDetailViewModel, ReceiptDetailViewModel.Factory> {
                                                    it.create(
                                                        receiptId,
                                                    )
                                                },
                                                onBack = onBack,
                                                onBuyAgain = { buyAgain = BuyAgainRequest.FromReceipt(it.id) },
                                                onSplit = { splitShowing.show(current.lease.generation, it) },
                                            )
                                        }
                                    },
                                )
                            }
                            archivedTrip?.let(Ids::parse)?.let { id ->
                                key(id) {
                                    TripRoot(
                                        id,
                                        onBack = { archivedTrip = null },
                                        readOnly = true,
                                        v2 = v2,
                                        checklist = { list, onClose -> TripChecklist(list, onClose) },
                                    )
                                }
                            }
                            // ClearList V2: "Added to <place> · Undo" after the Smart Inbox files something, over the app (the inbox's sheet
                            // shows its own). The box takes no touches.
                            if (v2 && cooking == null) {
                                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.BottomCenter) {
                                    InboxFiledNoticeHost(Modifier.padding(bottom = FILED_NOTICE_BOTTOM))
                                }
                            }
                            // Over whichever tab opened it, as iOS's sheet covers the tab bar. A receipt read ends in its review,
                            // where it's saved (M11c).
                            receiptScan?.let { showing ->
                                key(showing) {
                                    ReceiptScanner(onDismiss = { receiptScan = null })
                                }
                            }
                            // Over whichever tab opened it, as iOS's sheets cover the tab bar.
                            billScan?.let { showing ->
                                key(showing) {
                                    BillScanner(
                                        BillScope(null, false),
                                        onDismiss = {
                                            billScan = null
                                            savedBill?.let { openedBill = it }
                                            savedBill = null
                                        },
                                        onBillSaved = { savedBill = it.encode() },
                                    )
                                }
                            }
                            if (personalBills) {
                                Box(Modifier.fillMaxSize()) { PersonalBillsScreen(onBack = { personalBills = false }) }
                            }
                            openedBill?.let(BillRef::decode)?.let { ref ->
                                key(ref) { BillClaimSheet(ref, onDismiss = { openedBill = null }) }
                            }
                            buyAgain?.let { request -> key(request) { BuyAgainSheet(request, onDismiss = { buyAgain = null }) } }
                            grocerySplit?.let { request -> key(request) { GrocerySplitSheet(request, onClosed = splitShowing::closed) } }
                            export?.let { showing -> key(showing) { ExportSheet(onDismiss = { export = null }) } }
                            newProject?.let { showing ->
                                val group = Ids.parse(showing.substringBefore('|'))
                                key(showing) {
                                    ProjectSheet(
                                        projectSheetViewModel(null, group, showing),
                                        onDismiss = { newProject = null },
                                        onCreated = { made ->
                                            val problem = made.groupProblem
                                            if (problem == null) {
                                                viewModel.opened(made.id)
                                                navController.openList(made.id)
                                            } else {
                                                projectNotice =
                                                    resources.getString(ListDetailR.string.project_outside_group, made.name, problem)
                                            }
                                        },
                                    )
                                }
                            }
                            projectNotice?.let {
                                OkAlert(stringResource(ListDetailR.string.project_new_title), it, onDismiss = { projectNotice = null })
                            }
                            notice?.let { JoinNoticeDialog(it, onDismiss = viewModel::dismissJoinNotice) }
                            pendingLink?.let { pending ->
                                LinkConfirmationDialog(
                                    summary = pending.summary,
                                    confirmLabel = LinkConfirmationCopy.button(pending),
                                    onConfirm = { viewModel.confirmPendingLink(pending) },
                                    onCancel = viewModel::cancelPendingLink,
                                )
                            }
                            linkNotice?.let { notice ->
                                val body =
                                    when (notice) {
                                        LinkWriteNotice.LIST_MISSING -> R.string.list_not_on_device
                                        LinkWriteNotice.VIEW_ONLY -> R.string.list_view_only
                                        LinkWriteNotice.LOOKUP_FAILED -> R.string.list_link_failed
                                    }
                                OkAlert(
                                    stringResource(R.string.list_not_on_device_title),
                                    stringResource(body),
                                    onDismiss = viewModel::dismissLinkNotice,
                                )
                            }
                            recipeNotice?.let { RecipeNoticeDialog(it, onDismiss = viewModel::dismissRecipeNotice) }
                            watchRefusal?.let { WatchRefusalDialog(it, onDismiss = viewModel::watchRefusalSeen) }
                            ShortcutReplies(viewModel)
                            DisplayNamePromptHost(viewModel.joinNamePrompter)
                            SharedBookingHost(viewModel)
                            if (ask != null) {
                                ShellAsk(
                                    ask,
                                    target = Ids.parse(askTarget),
                                    onOpenList = {
                                        viewModel.opened(it)
                                        navController.openList(it)
                                    },
                                )
                            }
                            if (cooking != null) {
                                CookingHost(hiltViewModel<CookingViewModel>(), cooking, viewModel::closeCooking)
                            }
                        }
                    }
            }
        }
    }
}

/** Ask ClearList opened from outside Home: its sheet, and the card's review screens. */
@Composable
private fun ShellAsk(
    ask: AskViewModel,
    target: UUID?,
    onOpenList: (UUID) -> Unit,
) {
    val home = hiltViewModel<HomeViewModel>()
    val state by home.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ask.refresh() }
    AskPresenter(
        ask,
        onOpenList = onOpenList,
        onAddAsItem = { text -> (target ?: state.content.primaryWritableList?.id)?.let { ask.add(text, it) } },
        review = { review, onSaved, onDismiss -> AskReviewSheet(review, onSaved, onDismiss) },
    )
}

/**
 * A booking another app shared (M9b design §1.12; iOS ContentView's `pendingBooking` sheet): its Import Booking screen over the
 * tabs, whether the share target opened the app with it or it was waiting when the app started. Discard or Add finish it (the
 * next waiting one comes up); "Keep for Later" puts it off until the app next starts. "Added 3 plans to Spring tour" shows over
 * whatever is behind, for a few seconds.
 */
@Composable
private fun SharedBookingHost(viewModel: ShellViewModel) {
    val shared by viewModel.sharedBooking.collectAsStateWithLifecycle()
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { viewModel.drainBookingInbox() }
    shared?.let { id ->
        key(id) {
            BookingImportRoute(
                BookingImportTarget.Shared(id),
                onAdded = { toast = it },
                onDismiss = { viewModel.bookingClosed() },
                onKeepForLater = { viewModel.bookingClosed(keepForLater = true) },
            )
        }
    }
    toast?.let { message ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            BookingAddedToast(message, Modifier.padding(horizontal = 16.dp, vertical = 72.dp)) { toast = null }
        }
    }
}

/** The screen for the UUID [route] names; a route naming anything else closes at once ([onBack]). */
@Composable
private fun RouteId(
    route: String,
    onBack: () -> Unit,
    content: @Composable (UUID) -> Unit,
) {
    when (val id = Ids.parse(route)) {
        null -> LaunchedEffect(route) { onBack() }
        else -> content(id)
    }
}

/**
 * What runs while the Lists tab shows, whichever of its screens is on top: Home opens the lists it is asked to
 * (`clearlist.openListID`, ViewsHomeView.swift:364-377) through [openRequested], and leaving the foreground ends a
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
    val here = currentDestination
    val list = id.toString()
    when {
        // Over a folder, Back returns to the folder.
        here?.hasRoute<GroupsGroupRoute>() == true -> navigate(GroupsListRoute(list))
        ShellTab.HOME.contains(here) -> navigate(DashboardListRoute(list)) { popUpTo<DashboardRoute>() }
        ShellTab.GROUPS.contains(here) -> navigate(GroupsListRoute(list)) { popUpTo<GroupsRoute>() }
        else -> navigate(ListRoute(list)) { popUpTo<HomeRoute>() }
    }
}

/** Pushes a list over the one on screen (a project's linked list), so Back returns to it. */
private fun NavHostController.pushList(id: UUID) {
    val here = currentDestination
    val list = id.toString()
    when {
        ShellTab.HOME.contains(here) -> navigate(DashboardListRoute(list))
        ShellTab.GROUPS.contains(here) -> navigate(GroupsListRoute(list))
        else -> navigate(ListRoute(list))
    }
}

/** Clear of the tab bar. */
private val FILED_NOTICE_BOTTOM = 88.dp

private val inboxBookingSheet: @Composable (InboxBookingRequest, InboxBookingAnswering, (Boolean) -> Unit) -> Unit =
    { request, answering, closed -> InboxBookingChangeSheet(request, answering, closed) }

private val inboxLearnedRules: @Composable (() -> Unit) -> Unit = { onBack -> LearnedRulesPage(onBack) }

/**
 * The two tabs, each with its own back stack (iOS `ContentView`'s `TabView`, ContentView.swift:66-84). Native keeps
 * the system tab bar on every screen but a list, which hides it as iOS's does (`.toolbar(.hidden, for: .tabBar)`,
 * ViewsListDetailView.swift:395); the other styles draw their own on each tab's first screen only. Changing
 * style changes only the bar: both tabs keep their screens. A list Home is asked to open ([openListId]) brings the
 * Lists tab forward (ContentView.swift:230-233).
 *
 * [home] draws the Lists tab's first screen, given how to open a list and the style tab bar to draw, which it tells
 * whether there are lists (New list shows only then). [list] draws a pushed list from its route's id, given how to
 * close it. [listsTab] runs while the Lists tab shows, with Home's back stack entry (Home's view model lives there).
 * [receipts] draws Receipts, given how to open a receipt and how to close; [receipt] a receipt from its
 * route's id; [basketTracker] the Basket Tracker, given how to open a basket and how to close; [basket] a basket from
 * its route's id. [recipes] and [recipe] draw ClearList V2's recipe library and a recipe's page.
 */
@Composable
fun MainShell(
    navController: NavHostController,
    openListId: String,
    onNewList: () -> Unit,
    modifier: Modifier = Modifier,
    /** The app opened on Home. */
    startHome: Boolean = false,
    /** The way back to what is cooking, above the tabs; it draws nothing when nothing is. */
    cookingBar: (@Composable () -> Unit)? = null,
    onOpened: (UUID) -> Unit = {},
    dashboard: @Composable (openList: (UUID) -> Unit, goToLists: () -> Unit, tabBar: @Composable () -> Unit) -> Unit =
        { _, _, tabBar -> AnalyticsPlaceholder(tabBar) },
    groups: @Composable (tabBar: @Composable () -> Unit) -> Unit = { tabBar -> AnalyticsPlaceholder(tabBar) },
    insights: @Composable (
        section: String,
        openReceipts: () -> Unit,
        openBasketTracker: () -> Unit,
        onBack: () -> Unit,
    ) -> Unit = { _, _, _, _ -> ReceiptsPlaceholder() },
    /** The sheets that open over a tab, with its first screen's entry: V1's only while Lists shows. */
    sheets: @Composable (entry: NavBackStackEntry, openList: (UUID) -> Unit) -> Unit = { _, _ -> },
    home: @Composable (openList: (UUID) -> Unit, tabBar: @Composable (hasAnyLists: Boolean) -> Unit) -> Unit,
    list: @Composable (listId: String, onBack: () -> Unit) -> Unit = { _, _ -> ListPlaceholder() },
    /** [folders] is the Folders tab's entry: its view models outlive the folder's page, so an action goes on after it closes. */
    group: @Composable (groupId: String, folders: NavBackStackEntry, onBack: () -> Unit) -> Unit = { _, _, _ -> ListPlaceholder() },
    listsTab: @Composable (home: NavBackStackEntry, openList: (UUID) -> Unit) -> Unit = { _, _ -> },
    recipes: @Composable (onBack: () -> Unit) -> Unit = { ListPlaceholder() },
    recipe: @Composable (route: RecipePageRoute, onBack: () -> Unit) -> Unit = { _, _ -> ListPlaceholder() },
    receipts: @Composable (search: String, openReceipt: (UUID) -> Unit, onBack: () -> Unit) -> Unit =
        { _, _, _ -> ReceiptsPlaceholder() },
    receipt: @Composable (receiptId: String, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
    basketTracker: @Composable (openBasket: (UUID) -> Unit, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
    basket: @Composable (basketId: String, onBack: () -> Unit) -> Unit = { _, _ -> ReceiptsPlaceholder() },
) {
    val usesSystemTabBar = ClearlistTheme.metrics.usesSystemTabBar
    val backStack by navController.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val tabs = ShellTab.BAR
    // Insights, Receipts and the Basket Tracker over a V2 tab belong to none of the three: the one under them stays selected.
    val onTab = tabs.firstOrNull { it.contains(destination) }
    var lastTab by rememberSaveable { mutableStateOf(if (startHome) ShellTab.HOME else ShellTab.LISTS) }
    if (onTab != null) lastTab = onTab
    val selected = onTab ?: lastTab.takeIf { it in tabs } ?: ShellTab.LISTS
    LaunchedEffect(openListId) { if (openListId.isNotEmpty()) ShellTab.LISTS.select(navController) }
    // Read inside the destinations, so the graph itself never changes and no back stack is reset.
    val homeScreen by rememberUpdatedState(home)
    val listScreen by rememberUpdatedState(list)
    val groupScreen by rememberUpdatedState(group)
    val receiptsScreen by rememberUpdatedState(receipts)
    val receiptScreen by rememberUpdatedState(receipt)
    val basketTrackerScreen by rememberUpdatedState(basketTracker)
    val basketScreen by rememberUpdatedState(basket)
    val newList by rememberUpdatedState(onNewList)
    val dashboardScreen by rememberUpdatedState(dashboard)
    val groupsScreen by rememberUpdatedState(groups)
    val insightsScreen by rememberUpdatedState(insights)
    val recipesScreen by rememberUpdatedState(recipes)
    val recipeScreen by rememberUpdatedState(recipe)
    // A wide window has V2's tabs in a rail, beside the open list too, and holds its screens to a readable width.
    val windowWidth =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width
                .toDp()
        }
    val wide = windowWidth >= RAIL_MIN_WIDTH
    val rail by rememberUpdatedState(wide)
    val cooking by rememberUpdatedState(cookingBar)
    val opened by rememberUpdatedState(onOpened)
    val select = remember(navController) { { tab: ShellTab -> tab.select(navController) } }
    val openList =
        remember(navController) {
            { id: UUID ->
                opened(id)
                navController.openList(id)
            }
        }
    if (selected == ShellTab.LISTS) {
        val homeEntry = remember(backStack) { runCatching { navController.getBackStackEntry<HomeRoute>() }.getOrNull() }
        homeEntry?.let { listsTab(it, openList) }
    }
    val entry = remember(backStack, selected) { runCatching { navController.getBackStackEntry(selected.root) }.getOrNull() }
    entry?.let { sheets(it, openList) }

    val railShown = wide && onTab != null
    val reselect = { tab: ShellTab -> tab.popToRoot(navController) }

    Row(modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
        if (railShown) ShellRail(selected, onSelect = select, onReselect = reselect, tabs = tabs)
        Scaffold(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    // The rail stands where the system's side insets are.
                    .then(
                        if (railShown) {
                            Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                        } else {
                            Modifier
                        },
                    ),
            containerColor = ClearlistTheme.colors.canvas,
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (railShown) {
                    Column {
                        cookingBar?.invoke()
                        // No bar pads the screens clear of the system's: this does.
                        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                } else if (usesSystemTabBar && !isList(destination) && onTab != null) {
                    Column {
                        cookingBar?.invoke()
                        SystemTabBar(selected, onSelect = select, onReselect = reselect, tabs = tabs)
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = if (startHome) DashboardTab else ListsTab,
                modifier =
                    Modifier
                        .padding(padding)
                        .consumeWindowInsets(padding)
                        .then(
                            if (wide) {
                                Modifier
                                    .fillMaxSize()
                                    .wrapContentWidth()
                                    .widthIn(max = RAIL_CONTENT_WIDTH)
                                    .fillMaxWidth()
                            } else {
                                Modifier
                            },
                        ),
                // iOS switches tabs at once; pushes get their slide with the screens they show (M7).
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
            ) {
                navigation<ListsTab>(startDestination = HomeRoute) {
                    composable<HomeRoute> {
                        homeScreen(openList) { hasAnyLists ->
                            // ViewsHomeView.swift:513-514: New list once there are lists, except in Compact (it's in the list).
                            val offersNewList = hasAnyLists && ClearlistTheme.style != ClearlistStyle.COMPACT
                            StyleTabBarIfDrawn(
                                ShellTab.LISTS,
                                select,
                                rail,
                                onNewList =
                                    {
                                        newList()
                                    }.takeIf { offersNewList },
                                cooking = cooking.takeIf { !rail },
                            )
                        }
                    }
                    composable<ListRoute> { entry ->
                        listScreen(entry.toRoute<ListRoute>().listId, navController.closer(entry))
                    }
                }
                navigation<DashboardTab>(startDestination = DashboardRoute) {
                    composable<DashboardRoute> {
                        dashboardScreen(openList, { ShellTab.LISTS.select(navController) }) {
                            StyleTabBarIfDrawn(ShellTab.HOME, select, rail, onNewList = null, cooking = cooking.takeIf { !rail })
                        }
                    }
                    composable<DashboardListRoute> { entry ->
                        listScreen(entry.toRoute<DashboardListRoute>().listId, navController.closer(entry))
                    }
                }
                navigation<GroupsTab>(startDestination = GroupsRoute) {
                    composable<GroupsRoute> {
                        groupsScreen {
                            StyleTabBarIfDrawn(
                                ShellTab.GROUPS,
                                select,
                                rail,
                                onNewList = null,
                                cooking = cooking.takeIf { !rail },
                            )
                        }
                    }
                    composable<GroupsListRoute> { entry ->
                        listScreen(entry.toRoute<GroupsListRoute>().listId, navController.closer(entry))
                    }
                    composable<GroupsGroupRoute> { entry ->
                        val folders = remember(entry) { navController.getBackStackEntry<GroupsRoute>() }
                        groupScreen(entry.toRoute<GroupsGroupRoute>().groupId, folders, navController.closer(entry))
                    }
                }
                composable<RecipesRoute> { entry -> recipesScreen(navController.closer(entry)) }
                composable<RecipePageRoute> { entry -> recipeScreen(entry.toRoute<RecipePageRoute>(), navController.closer(entry)) }
                composable<InsightsRoute> { entry ->
                    insightsScreen(
                        entry.toRoute<InsightsRoute>().section,
                        { navController.navigate(ReceiptsRoute()) { launchSingleTop = true } },
                        { navController.navigate(BasketTrackerRoute) { launchSingleTop = true } },
                        navController.closer(entry),
                    )
                }
                composable<ReceiptsRoute> { entry ->
                    receiptsScreen(
                        entry.toRoute<ReceiptsRoute>().search,
                        { id -> navController.navigate(ReceiptRoute(id.toString())) { launchSingleTop = true } },
                        navController.closer(entry),
                    )
                }
                composable<ReceiptRoute> { entry ->
                    receiptScreen(entry.toRoute<ReceiptRoute>().receiptId, navController.closer(entry))
                }
                composable<BasketTrackerRoute> { entry ->
                    basketTrackerScreen(
                        { id -> navController.navigate(BasketRoute(id.toString())) { launchSingleTop = true } },
                        navController.closer(entry),
                    )
                }
                composable<BasketRoute> { entry ->
                    basketScreen(entry.toRoute<BasketRoute>().basketId, navController.closer(entry))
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
    /** The rail has the tabs: only New list is left for the foot. */
    rail: Boolean,
    onNewList: (() -> Unit)?,
    /** The bar back to what is cooking, above the tabs. */
    cooking: (@Composable () -> Unit)? = null,
) {
    if (!ClearlistTheme.metrics.usesSystemTabBar && (!rail || onNewList != null)) {
        cooking?.invoke()
        StyleTabBar(
            tab.styleTab,
            onSelect = { onSelect(shellTab(it)) },
            modifier = Modifier.fillMaxWidth(),
            onNewList = onNewList,
            tabs = if (rail) emptyList() else ClearlistTab.BAR,
        )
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

/**
 * Pops [entry] only while it's the screen on top, so a screen that goes as Back is pressed (a list, receipt or basket
 * deleted, say) isn't popped twice.
 */
private fun NavHostController.closer(entry: NavBackStackEntry): () -> Unit = { if (currentBackStackEntry == entry) popBackStack() }

/** A title, a message and OK: the alerts the shell shows. */
@Composable
private fun OkAlert(
    title: String,
    message: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** A shortcut's reply: the intent's title, iOS's words, and OK. */
@Composable
fun ShortcutReplyDialog(
    reply: ShortcutReply,
    onDismiss: () -> Unit,
) = OkAlert(reply.title, reply.message, onDismiss)

/** "Couldn't Import Recipe" with its reason and OK (ContentView.swift:240-247, :634, :648). */
@Composable
fun RecipeNoticeDialog(
    notice: RecipeLinkNotice,
    onDismiss: () -> Unit,
) = OkAlert(stringResource(R.string.recipe_import_failed_title), notice.message, onDismiss)

/** "Couldn't Save Changes" with why the phone refused a watch's tick, and OK (ContentView.swift:248-254). */
@Composable
fun WatchRefusalDialog(
    message: String,
    onDismiss: () -> Unit,
) = OkAlert(stringResource(R.string.watch_refused_title), message, onDismiss)

/**
 * What a link will do, with the action's verb and Cancel. Back and a tap outside cancel, and no list data is
 * written. The verb ignores a touch while the window is obscured. The title uses the theme's scalable type and
 * truncates. TalkBack reads the sentence and each button.
 */
@Composable
fun LinkConfirmationDialog(
    summary: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                summary,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .pointerInteropFilter { event -> obscuredTouch(event.flags) }
                        .semantics { contentDescription = confirmLabel },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onCancel, Modifier.semantics { contentDescription = LinkConfirmationCopy.CANCEL }) {
                Text(LinkConfirmationCopy.CANCEL)
            }
        },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true),
    )
}

/** A touch while this window is covered, fully or in part. The verb button consumes it and does not confirm. */
internal fun obscuredTouch(flags: Int): Boolean {
    val mask = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
    return flags and mask != 0
}

/** "Couldn't Join List" with its reason and OK (ContentView.swift:240-247). */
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
    OkAlert(stringResource(R.string.join_failed_title), message, onDismiss)
}

/** A checklist of a trip, opened from the trip's hub (V2; iOS pushes its `ListDetailView`). */
@Composable
private fun TripChecklist(
    listId: UUID,
    onBack: () -> Unit,
) {
    ListDetailScreen(
        hiltViewModel<ListDetailViewModel, ListDetailViewModel.Factory>(key = "trip-checklist/$listId") { it.create(listId) },
        onBack = onBack,
    )
}
