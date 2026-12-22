package com.mwbm.clearlist.feature.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.AnalyticsText
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit
import com.mwbm.clearlist.core.network.ShareLinks
import com.mwbm.clearlist.core.platform.AndroidCalendarEvents
import com.mwbm.clearlist.core.platform.AndroidLocationAccess
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.platform.LocalNotificationPrompt
import com.mwbm.clearlist.core.platform.NotificationAccess
import com.mwbm.clearlist.feature.analytics.ExportSheet
import com.mwbm.clearlist.feature.auth.SignInSheet
import kotlinx.coroutines.launch

/** What Settings' controls do. The view model answers the settings and the account; the screen, what leaves the app. */
@Immutable
public class SettingsActions(
    public val setStyle: (AppStyle) -> Unit = {},
    public val setV2Shell: (Boolean) -> Unit = {},
    public val setStartScreen: (StartScreen) -> Unit = {},
    public val withdrawAsk: () -> Unit = {},
    public val setColorScheme: (AppColorScheme) -> Unit = {},
    public val setDefaultAccent: (String) -> Unit = {},
    public val setCurrency: (String) -> Unit = {},
    public val setSwitch: (AppSetting<Boolean>, Boolean) -> Unit = { _, _ -> },
    public val setDefaultListType: (ListType) -> Unit = {},
    public val setCrossOutGesture: (CrossOutGesture) -> Unit = {},
    public val setTemperatureUnit: (TemperatureUnit) -> Unit = {},
    public val setDefaultTravelMode: (TravelMode) -> Unit = {},
    public val editName: (String) -> Unit = {},
    public val saveName: () -> Unit = {},
    /** Sign Out, once confirmed. */
    public val signOut: () -> Unit = {},
    /** "Back up unassigned personal lists?" ▸ Back Up to This Account. */
    public val backUpUnassignedLists: () -> Unit = {},
    /** Signed out: the sign-in sheet over Settings. */
    public val signIn: () -> Unit = {},
    /** About ▸ Share ClearList: the Android share sheet with "Shop together with ClearList:" and the app's link. */
    public val shareApp: () -> Unit = {},
    /** About ▸ Send Feedback: an email to feedback@clearlist.app. */
    public val sendFeedback: () -> Unit = {},
    /** Shared List Alerts ▸ "Items Given to Me". */
    public val setItemsGiven: (Boolean) -> Unit = {},
    /** Shared List Alerts ▸ "Items Others Collect". */
    public val setItemsCollected: (Boolean) -> Unit = {},
    /** The calendar refusal's "Open Settings": Android's settings page for the app. */
    public val openAppSettings: () -> Unit = {},
    /** "Turn On Notifications": Android asks (13+); "… in Settings": Android's notification settings for the app. */
    public val turnOnNotifications: () -> Unit = {},
    /** "Reset Learned Route?" ▸ Reset: forgets the store's route (its stored name). */
    public val resetRoute: (String) -> Unit = {},
    /** "Clear Purchase History?" ▸ Clear. */
    public val clearHistory: () -> Unit = {},
    /** Data ▸ Export Spending…: Export Spending over Settings. */
    public val exportSpending: () -> Unit = {},
    /** Data ▸ Export All Lists (Text): the lists as text, then the Android share sheet with it. */
    public val exportLists: () -> Unit = {},
    /** Receipt AI ▸ the Anthropic key field changed. */
    public val editKey: (String) -> Unit = {},
    /** Receipt AI ▸ Save Key. */
    public val saveKey: () -> Unit = {},
    /** Receipt AI ▸ the field's clear button: empties it and removes the saved key. */
    public val clearKey: () -> Unit = {},
    /** Receipt AI ▸ Forget AI Scan Choice: the AI notice shows again before the next scan. */
    public val forgetAiChoice: () -> Unit = {},
    /** A web page in the browser: About ▸ Privacy Policy, and Credits ▸ a library's licence named only by its terms' address. */
    public val openLink: (String) -> Unit = {},
    /** Travel ▸ Scan Calendar Now. */
    public val scanCalendar: () -> Unit = {},
    /** "Calendar Scan Complete" ▸ OK. */
    public val dismissTravelScan: () -> Unit = {},
)

/**
 * Settings' view model for one showing of the sheet: it lives in a store of the sheet's own, cleared when the sheet
 * leaves (iOS's sheet state, such as a display name typed but not saved, goes with the sheet), made by [parent]'s
 * factory (Hilt's, from the back stack entry).
 */
@Composable
public fun settingsViewModel(parent: ViewModelStoreOwner): SettingsViewModel {
    val owner = remember(parent) { SheetViewModelStoreOwner(parent) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return hiltViewModel<SettingsViewModel>(owner)
}

/**
 * A pushed page's own view model (Loyalty Cards, Household), in a store of the page's own made with the screen's
 * factory and extras, cleared once the page has gone (iOS's pushed view and its `@Query` go together).
 */
@Composable
internal inline fun <reified T : ViewModel> pageViewModel(): T {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Settings' pages need a ViewModelStoreOwner" }
    val owner = remember(parent) { SheetViewModelStoreOwner(parent) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return hiltViewModel<T>(owner)
}

/** A sheet's own view model store, made with its screen's factory and extras. */
internal class SheetViewModelStoreOwner(
    private val parent: ViewModelStoreOwner,
) : ViewModelStoreOwner,
    HasDefaultViewModelProviderFactory {
    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelProviderFactory ?: ViewModelProvider.NewInstanceFactory()

    override val defaultViewModelCreationExtras: CreationExtras
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
}

/** The screens inside the Settings sheet's navigation stack (iOS `NavigationStack` pushes). */
internal enum class SettingsPage {
    MAIN,
    CURRENCY,

    /** About ▸ Credits. */
    CREDITS,

    /** Credits ▸ Open-Source Libraries (Android's own). */
    LIBRARIES,

    /** A licence's text, from Credits or a library. */
    LICENSE,

    /** Features ▸ Loyalty Cards. */
    LOYALTY_CARDS,

    /** Features ▸ Household. */
    HOUSEHOLD,

    /** Features ▸ Store Locations. */
    STORE_LOCATIONS,

    /** AI & Automation ▸ AI Shortcuts Pack. */
    AI_SHORTCUTS,

    /** Smart Inbox ▸ Learned Rules. */
    INBOX_RULES,

    /** Smart Inbox ▸ Capture Shortcuts. */
    INBOX_SHORTCUTS,
    ;

    /** The stack that shows this page: from Settings, through Credits for its own pages. */
    val stack: List<SettingsPage>
        get() =
            when (this) {
                MAIN -> listOf(MAIN)
                CURRENCY, CREDITS, LOYALTY_CARDS, HOUSEHOLD, STORE_LOCATIONS, AI_SHORTCUTS, INBOX_RULES, INBOX_SHORTCUTS ->
                    listOf(
                        MAIN,
                        this,
                    )
                LIBRARIES, LICENSE -> listOf(MAIN, CREDITS, this)
            }
}

/**
 * The pages Settings pushes that keep their own data (each its own view model, made as it's pushed): the app's, unless
 * tests and screenshots give pages of their own.
 */
@Immutable
internal class SettingsSubpages(
    val loyaltyCards: @Composable (onBack: () -> Unit) -> Unit = { onBack -> LoyaltyCardsRoute(onBack) },
    val household: @Composable (onBack: () -> Unit) -> Unit = { onBack -> HouseholdRoute(onBack) },
    val storeLocations: @Composable (onBack: () -> Unit) -> Unit = { onBack -> StoreLocationsRoute(onBack) },
    /** Account ▸ Delete Account's sheet over Settings. */
    val deleteAccount: @Composable (onDismiss: () -> Unit) -> Unit = { onDismiss -> DeleteAccountRoute(onDismiss) },
    /** AI & Automation ▸ AI Shortcuts Pack. */
    val aiShortcuts: @Composable (onBack: () -> Unit) -> Unit = { onBack -> AiShortcutsRoute(onBack) },
    /** Payments (signed in only; M8 §9.8), after Shared List Alerts: its own view model, so tests and screenshots give none. */
    val payments: @Composable (signedIn: Boolean) -> FormSection? = { null },
    /** Smart Inbox (signed in only; A-04), after Payments: its own view model and dialogs, so tests and screenshots give none. */
    val inbox: @Composable (signedIn: Boolean, onRules: () -> Unit, onShortcuts: () -> Unit) -> FormSection? = { _, _, _ -> null },
    /** Account ▸ Download My Data (signed in only): its own view model and share sheet, so tests and screenshots give none. */
    val download: @Composable (signedIn: Boolean) -> AccountDownload = { AccountDownload() },
    /** Smart Inbox ▸ Learned Rules. */
    val inboxRules: @Composable (onBack: () -> Unit) -> Unit = { onBack -> InboxRulesRoute(onBack) },
    /** Smart Inbox ▸ Capture Shortcuts. */
    val inboxShortcuts: @Composable (onBack: () -> Unit) -> Unit = { onBack -> InboxCaptureHelpPage(onBack) },
)

/**
 * Settings (iOS `SettingsView`, ViewsSettingsView.swift), as a sheet over Home at the large detent with "Done" on
 * glass: every row writes its setting at once, so a new style restyles the app (Settings with it) while it's still
 * open. Signed out, Account ▸ Sign In opens the sign-in sheet over it; signing in or out rebuilds the app for the
 * account, which closes Settings, as on iOS. Done, a drag, the dim or Back close it ([onDismiss], once it has gone);
 * Back first leaves the Currency picker.
 */
@Composable
public fun SettingsSheet(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
    /** Features ▸ Insights (V2): the app closes Settings and opens Insights. */
    onOpenInsights: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val message = stringResource(R.string.settings_share_app_message)
    // Where notifications stand, read again each time Settings comes back (from Android's settings, say): allowed
    // there, this device registers for alerts as iOS's `enable` does once they're authorised. Shared lists' own channel
    // turned off counts as off.
    val prompt = LocalNotificationPrompt.current
    val alerts = ClearlistNotifications.SHARED_LISTS
    var access by remember { mutableStateOf(ClearlistNotifications.access(context, prompt?.hasAsked ?: true, alerts)) }
    // Leave Reminders' footnote: notifications refused for Clearlist, or the Leave reminders channel turned off (iOS `.denied`).
    var leaveRefused by remember { mutableStateOf(leaveRemindersRefused(context, prompt?.hasAsked ?: true)) }
    val readAccess = {
        val now = ClearlistNotifications.access(context, prompt?.hasAsked ?: true, alerts)
        if (now == NotificationAccess.ALLOWED && access != NotificationAccess.ALLOWED) viewModel.notificationsAllowed()
        access = now
        leaveRefused = leaveRemindersRefused(context, prompt?.hasAsked ?: true)
    }
    // Calendar access (iOS `hasCalendarAccess`), read again as Settings comes back and once the prompt is answered.
    var calendarAccess by remember { mutableStateOf(AndroidCalendarEvents.hasAccess(context)) }
    LifecycleResumeEffect(Unit) {
        readAccess()
        calendarAccess = AndroidCalendarEvents.hasAccess(context)
        onPauseOrDispose {}
    }
    val askCalendar =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            calendarAccess = AndroidCalendarEvents.hasAccess(context)
        }
    val calendarReadable by rememberUpdatedState(calendarAccess)
    val askToPost =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            prompt?.answered(allowed)
            access = ClearlistNotifications.access(context, prompt?.hasAsked ?: true, alerts)
        }
    val shareSheet = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    var signingIn by rememberSaveable { mutableStateOf(false) }
    var exportingSpending by rememberSaveable { mutableStateOf(false) }
    // Export All Lists' text, once made: the share sheet as plain text (iOS `ShareSheetView(items: [text])`), once.
    LaunchedEffect(state.data.listsExport) {
        state.data.listsExport?.let { text ->
            viewModel.listsExportShared()
            shareSheet.launch(
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null),
            )
        }
    }
    val actions =
        remember(viewModel, context, message) {
            SettingsActions(
                forgetAiChoice = viewModel::forgetAiChoice,
                setStyle = viewModel::setStyle,
                setV2Shell = viewModel::setV2Shell,
                withdrawAsk = viewModel::withdrawAsk,
                setStartScreen = viewModel::setStartScreen,
                setColorScheme = viewModel::setColorScheme,
                setDefaultAccent = viewModel::setDefaultAccent,
                setCurrency = viewModel::setCurrency,
                setSwitch = { setting, on ->
                    viewModel.setSwitch(setting, on)
                    // iOS asks for the calendar when Calendar Scanning is turned on without access (ViewsSettingsView.swift:715-721).
                    if (setting == AppSetting.TRAVEL_DETECTION_ENABLED && on && !calendarReadable) {
                        askCalendar.launch(Manifest.permission.READ_CALENDAR)
                    }
                },
                openAppSettings = {
                    try {
                        context.startActivity(AndroidLocationAccess.settingsIntent(context))
                    } catch (_: ActivityNotFoundException) {
                        // No settings app to open.
                    }
                },
                setDefaultListType = viewModel::setDefaultListType,
                setCrossOutGesture = viewModel::setCrossOutGesture,
                setTemperatureUnit = viewModel::setTemperatureUnit,
                setDefaultTravelMode = viewModel::setDefaultTravelMode,
                editName = viewModel::editName,
                saveName = viewModel::saveName,
                signOut = viewModel::signOut,
                backUpUnassignedLists = viewModel::backUpUnassignedLists,
                signIn = { signingIn = true },
                shareApp = {
                    // iOS `OutgoingShare.present(urlString:message:)`: the message, then the link on its own line, as text.
                    val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$message\n${ShareLinks.APP}")
                    shareSheet.launch(Intent.createChooser(text, null))
                },
                sendFeedback = { context.open(Intent(Intent.ACTION_SENDTO, viewModel.feedbackMail().toUri())) },
                setItemsGiven = viewModel::setItemsGiven,
                setItemsCollected = viewModel::setItemsCollected,
                resetRoute = viewModel::resetRoute,
                clearHistory = viewModel::clearHistory,
                exportSpending = { exportingSpending = true },
                exportLists = viewModel::exportLists,
                editKey = viewModel::editKey,
                saveKey = viewModel::saveKey,
                clearKey = viewModel::clearKey,
                openLink = { url -> context.open(Intent(Intent.ACTION_VIEW, url.toUri())) },
                scanCalendar = viewModel::scanCalendarNow,
                dismissTravelScan = viewModel::travelScanSeen,
                turnOnNotifications = {
                    // iOS prompts while undetermined, else opens the app's settings (ViewsComponentsListAlertsSection.swift:21-31).
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && prompt != null && !prompt.hasAsked) {
                        prompt.asking()
                        askToPost.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        context.open(ClearlistNotifications.settingsIntent(context, alerts))
                    }
                },
            )
        }
    SettingsSheet(
        state,
        actions,
        appVersion(),
        onDismiss,
        onOpenInsights = onOpenInsights,
        notificationAccess = access,
        calendarAccess = calendarAccess,
        leaveRemindersRefused = leaveRefused,
        subpages =
            SettingsSubpages(
                payments = { signedIn -> rememberPaymentLinksSection(signedIn) },
                inbox = { signedIn, onRules, onShortcuts -> rememberInboxSettingsSection(signedIn, onRules, onShortcuts) },
                download = { signedIn -> rememberAccountDownload(signedIn) ?: AccountDownload() },
            ),
    )
    // The sign-in sheet over Settings (iOS `AuthView()`); signing in rebuilds the app for the account.
    if (signingIn) SignInSheet(hiltViewModel(), onDismiss = { signingIn = false })
    // Data ▸ Export Spending…: M11g's Export Spending over Settings (iOS `ExportSheet()`).
    if (exportingSpending) ExportSheet(onDismiss = { exportingSpending = false })
}

/**
 * The sheet showing [state]. [version] is About ▸ Version's "1.0 (1)". [initialPage] (with [initialLicense] for a
 * licence's page), [scroll] and [currencyList] open it as screenshots need it.
 */
@Composable
internal fun SettingsSheet(
    state: SettingsState,
    actions: SettingsActions,
    version: String,
    onDismiss: () -> Unit,
    sheetState: ClearlistSheetState = rememberClearlistSheetState(listOf(SheetDetent.Large)),
    initialPage: SettingsPage = SettingsPage.MAIN,
    initialQuery: String = "",
    scroll: ScrollState = rememberScrollState(),
    currencyList: LazyListState = rememberLazyListState(),
    notificationAccess: NotificationAccess = NotificationAccess.ALLOWED,
    initialLicense: CreditsLicense? = null,
    subpages: SettingsSubpages = SettingsSubpages(),
    calendarAccess: Boolean = false,
    leaveRemindersRefused: Boolean = false,
    initialConfirmingDelete: Boolean = false,
    initialDeletingAccount: Boolean = false,
    initialConfirmingBackup: Boolean = false,
    onOpenInsights: () -> Unit = {},
) {
    // The navigation stack, and the licence its licence page shows.
    var pages by rememberSaveable { mutableStateOf(initialPage.stack) }
    var license by rememberSaveable { mutableStateOf(initialLicense?.key) }
    val push: (SettingsPage) -> Unit = { pages = pages + it }
    val pop: () -> Unit = { pages = pages.dropLast(1) }
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheetState.hide()
            dismissed()
        }
    }
    var confirmingSignOut by rememberSaveable { mutableStateOf(false) }
    // "Delete your Clearlist account permanently?", then the Delete Account sheet over Settings (:171-176, :239).
    var confirmingDelete by rememberSaveable { mutableStateOf(initialConfirmingDelete) }
    var deletingAccount by rememberSaveable { mutableStateOf(initialDeletingAccount) }
    // "Back up unassigned personal lists?" (:190-200).
    var confirmingBackup by rememberSaveable { mutableStateOf(initialConfirmingBackup) }
    // The route "Reset Learned Route?" asks about (its stored name), and "Clear Purchase History?".
    var resetting by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberClearlistHaptics()
    ClearlistBottomSheet(onDismissRequest = { dismissed() }, state = sheetState, containerColor = ClearlistTheme.colors.canvas) {
        BackHandler(enabled = pages.size > 1) { pop() }
        AnimatedContent(
            targetState = pages,
            transitionSpec = {
                // A push from the trailing edge, as a navigation stack does; back slides the other way.
                val forward = targetState.size > initialState.size
                slideInHorizontally(tween(PUSH_MILLIS)) { if (forward) it else -it / 3 } togetherWith
                    slideOutHorizontally(tween(PUSH_MILLIS)) { if (forward) -it / 3 else it }
            },
            label = "settings push",
        ) { stack ->
            when (stack.last()) {
                SettingsPage.MAIN ->
                    SettingsContent(
                        state,
                        actions,
                        version,
                        notificationAccess,
                        scroll,
                        calendarAccess = calendarAccess,
                        leaveRemindersRefused = leaveRemindersRefused,
                        onDone = close,
                        onOpenInsights = onOpenInsights,
                        onCurrency = {
                            query = ""
                            push(SettingsPage.CURRENCY)
                        },
                        onCredits = { push(SettingsPage.CREDITS) },
                        onSignOut = { confirmingSignOut = true },
                        onResetRoute = { resetting = it.storeName },
                        onClearHistory = { confirmingClear = true },
                        onLoyaltyCards = { push(SettingsPage.LOYALTY_CARDS) },
                        onHousehold = { push(SettingsPage.HOUSEHOLD) },
                        onStoreLocations = { push(SettingsPage.STORE_LOCATIONS) },
                        onDeleteAccount = { confirmingDelete = true },
                        onResumeDeletion = { deletingAccount = true },
                        onBackUpUnassigned = { confirmingBackup = true },
                        onAiShortcuts = { push(SettingsPage.AI_SHORTCUTS) },
                        onInboxRules = { push(SettingsPage.INBOX_RULES) },
                        onInboxShortcuts = { push(SettingsPage.INBOX_SHORTCUTS) },
                        subpages = subpages,
                    )
                SettingsPage.CURRENCY ->
                    CurrencyPicker(
                        selection = state.currencyCode,
                        query = query,
                        onQueryChange = { query = it },
                        onSelect = { code ->
                            actions.setCurrency(code)
                            pop()
                        },
                        onBack = pop,
                        listState = currencyList,
                    )
                SettingsPage.CREDITS ->
                    CreditsPage(
                        onBack = pop,
                        onOpen = { opened ->
                            license = opened.key
                            push(SettingsPage.LICENSE)
                        },
                        onLibraries = { push(SettingsPage.LIBRARIES) },
                    )
                SettingsPage.LIBRARIES ->
                    LibrariesPage(
                        rememberLibraries(),
                        onBack = pop,
                        onOpen = { opened ->
                            license = opened.key
                            push(SettingsPage.LICENSE)
                        },
                    )
                SettingsPage.LICENSE ->
                    license?.let(CreditsLicense::of)?.let { shown ->
                        LicensePage(shown, rememberLibraries(), onBack = pop, onOpenLink = actions.openLink)
                    }
                SettingsPage.LOYALTY_CARDS -> subpages.loyaltyCards(pop)
                SettingsPage.HOUSEHOLD -> subpages.household(pop)
                SettingsPage.STORE_LOCATIONS -> subpages.storeLocations(pop)
                SettingsPage.AI_SHORTCUTS -> subpages.aiShortcuts(pop)
                SettingsPage.INBOX_RULES -> subpages.inboxRules(pop)
                SettingsPage.INBOX_SHORTCUTS -> subpages.inboxShortcuts(pop)
            }
        }
    }
    if (confirmingSignOut) {
        // iOS's confirmation dialog: the step in red, and Cancel (ViewsSettingsView.swift:186-198).
        AlertDialog(
            onDismissRequest = { confirmingSignOut = false },
            title = { Text(stringResource(R.string.settings_sign_out_title)) },
            text = { Text(stringResource(R.string.settings_sign_out_message)) },
            confirmButton = {
                TextButton({
                    confirmingSignOut = false
                    actions.signOut()
                }) { Text(stringResource(R.string.settings_sign_out), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmingSignOut = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    if (confirmingDelete) {
        // iOS's confirmation dialog (:171-176): Delete Account in red, then the sheet; Cancel.
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.settings_delete_title)) },
            text = { Text(stringResource(R.string.settings_delete_message_google)) },
            confirmButton = {
                TextButton({
                    confirmingDelete = false
                    deletingAccount = true
                }) { Text(stringResource(R.string.settings_delete_account), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmingDelete = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    if (deletingAccount) subpages.deleteAccount { deletingAccount = false }
    if (confirmingBackup) {
        // iOS's confirmation dialog (:190-200): Back Up to This Account, Cancel.
        AlertDialog(
            onDismissRequest = { confirmingBackup = false },
            title = { Text(stringResource(R.string.settings_backup_title)) },
            text = { Text(stringResource(R.string.settings_backup_message)) },
            confirmButton = {
                TextButton({
                    confirmingBackup = false
                    actions.backUpUnassignedLists()
                }) { Text(stringResource(R.string.settings_backup_confirm)) }
            },
            dismissButton = { TextButton({ confirmingBackup = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    resetting?.let { storeName ->
        // iOS's alert (ViewsSettingsView.swift:518-530): Reset in red, Cancel.
        AlertDialog(
            onDismissRequest = { resetting = null },
            title = { Text(stringResource(R.string.settings_routes_reset_title)) },
            text = { Text(stringResource(R.string.settings_routes_reset_message, AnalyticsText.capitalized(storeName))) },
            confirmButton = {
                TextButton({
                    resetting = null
                    actions.resetRoute(storeName)
                }) { Text(stringResource(R.string.settings_routes_reset), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ resetting = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    state.travelScanFound?.let { found ->
        // iOS's alert (:728-732): how many new trips, and OK.
        AlertDialog(
            onDismissRequest = actions.dismissTravelScan,
            title = { Text(stringResource(R.string.settings_travel_scan_title)) },
            text = { Text(pluralStringResource(R.plurals.settings_travel_scan_found, found, found)) },
            confirmButton = { TextButton(actions.dismissTravelScan) { Text(stringResource(R.string.settings_ok)) } },
        )
    }
    if (confirmingClear) {
        // :240-245: Clear in red, Cancel; clearing plays the success haptic (:897).
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text(stringResource(R.string.settings_clear_history_title)) },
            text = {
                Text(pluralStringResource(R.plurals.settings_clear_history_message, state.data.historyCount, state.data.historyCount))
            },
            confirmButton = {
                TextButton({
                    confirmingClear = false
                    actions.clearHistory()
                    haptics(ClearlistHaptic.SUCCESS)
                }) { Text(stringResource(R.string.settings_clear), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmingClear = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** "Settings" and Done, then the form. */
@Composable
private fun SettingsContent(
    state: SettingsState,
    actions: SettingsActions,
    version: String,
    notificationAccess: NotificationAccess,
    scroll: ScrollState,
    calendarAccess: Boolean,
    leaveRemindersRefused: Boolean,
    onDone: () -> Unit,
    onCurrency: () -> Unit,
    onSignOut: () -> Unit,
    onResetRoute: (LearnedRoutes.Row) -> Unit,
    onClearHistory: () -> Unit,
    onCredits: () -> Unit,
    onOpenInsights: () -> Unit = {},
    onLoyaltyCards: () -> Unit,
    onHousehold: () -> Unit,
    onStoreLocations: () -> Unit,
    onDeleteAccount: () -> Unit,
    onResumeDeletion: () -> Unit,
    onBackUpUnassigned: () -> Unit,
    onAiShortcuts: () -> Unit,
    onInboxRules: () -> Unit,
    onInboxShortcuts: () -> Unit,
    subpages: SettingsSubpages,
) {
    val title = stringResource(R.string.settings_title)
    val payments = subpages.payments(state.alerts.isShown)
    val inbox = subpages.inbox(state.alerts.isShown, onInboxRules, onInboxShortcuts)
    val download = subpages.download(state.account.isSignedIn)
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, trailing = {
            SheetButton(stringResource(R.string.settings_done), sheetButtonText(), onClick = onDone)
        })
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            FormSections(
                settingsSections(
                    state,
                    actions,
                    version,
                    notificationAccess,
                    onCurrency,
                    onSignOut,
                    onResetRoute,
                    onClearHistory,
                    onCredits,
                    onLoyaltyCards,
                    onHousehold,
                    onStoreLocations,
                    onDeleteAccount,
                    onResumeDeletion,
                    onBackUpUnassigned,
                    onAiShortcuts,
                    calendarAccess,
                    leaveRemindersRefused,
                    payments,
                    inbox,
                    download,
                    onOpenInsights,
                ),
            )
            Spacer(Modifier.height(footInset() + 32.dp))
        }
    }
}

/** Notifications are refused for Leave Reminders (the app's, or its channel's): the footnote under the toggle (iOS `.denied`). */
private fun leaveRemindersRefused(
    context: Context,
    hasAsked: Boolean,
): Boolean = ClearlistNotifications.access(context, hasAsked, ClearlistNotifications.TRIP_LEAVE) == NotificationAccess.REFUSED

/** About ▸ Version: the app's version and build (iOS `CFBundleShortVersionString (CFBundleVersion)`), "—" when unknown. */
@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    val (name, build) =
        remember(context) {
            val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
            (info?.versionName ?: UNKNOWN) to (info?.let { PackageInfoCompat.getLongVersionCode(it).toString() } ?: UNKNOWN)
        }
    return stringResource(R.string.settings_version_value, name, build)
}

/** Opens [intent] in another app, or does nothing when there's none for it (no browser, no mail app). */
private fun Context.open(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // iOS's `Link` does nothing either when nothing can open it.
    }
}

/** iOS's Send Feedback link (ViewsSettingsView.swift:901); [SettingsViewModel.feedbackMail] adds the suggestion counts. */
internal const val FEEDBACK_MAIL: String = "mailto:feedback@clearlist.app?subject=ClearList%20Feedback"

private const val UNKNOWN = "—"
private const val PUSH_MILLIS = 350
