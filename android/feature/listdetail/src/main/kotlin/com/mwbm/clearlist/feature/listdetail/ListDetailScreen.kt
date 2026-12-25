package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.catalog.SuggestionBankItem
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.OpenFacts
import com.mwbm.clearlist.core.data.OpenOutcome
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.outcome
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListDetailBackground
import com.mwbm.clearlist.core.designsystem.ListDetailMetrics
import com.mwbm.clearlist.core.designsystem.component.AiHintBanner
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.LocalSmartCapture
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SmartCapture
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.detailStatus
import com.mwbm.clearlist.core.designsystem.component.detailValue
import com.mwbm.clearlist.core.designsystem.component.glass
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import com.mwbm.clearlist.core.featureslogic.BoughtTogether
import com.mwbm.clearlist.core.featureslogic.EventForm
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListDetailFilter
import com.mwbm.clearlist.core.featureslogic.ListDetails
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShakeSuggest
import com.mwbm.clearlist.core.featureslogic.TripStart
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.CaptureOrigin
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.platform.AskForNotifications
import com.mwbm.clearlist.core.platform.ListenForShakes
import com.mwbm.clearlist.core.platform.openLink
import com.mwbm.clearlist.core.platform.rememberMicrophoneAccess
import com.mwbm.clearlist.feature.barcode.BarcodeScanner
import com.mwbm.clearlist.feature.groups.HistoryPage
import com.mwbm.clearlist.feature.groups.ListRulesPage
import com.mwbm.clearlist.feature.groups.ListRulesState
import com.mwbm.clearlist.feature.groups.PendingTickRowState
import com.mwbm.clearlist.feature.groups.PendingTicksBanner
import com.mwbm.clearlist.feature.groups.PendingTicksSheet
import com.mwbm.clearlist.feature.itemdetail.ItemDetailSheet
import com.mwbm.clearlist.feature.itemdetail.itemDetailViewModel
import com.mwbm.clearlist.feature.receipts.OcrScanSheet
import com.mwbm.clearlist.feature.receipts.ReceiptScanner
import com.mwbm.clearlist.feature.sharing.ActivityFeedSheet
import com.mwbm.clearlist.feature.sharing.ShareListSheet
import com.mwbm.clearlist.feature.sharing.shareListViewModel
import com.mwbm.clearlist.feature.shopping.StartShopping
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import com.mwbm.clearlist.feature.groups.R as GroupsR

/**
 * What the screen's controls do. The view model's writes, and the features later milestones bring, each null (and
 * its control not drawn, as iOS hides what a list can't do) until its screen exists: starting a list from a template
 * (M7g); the screen opens Item Details, Share List, Start Shopping, the activity feed, the Event sheet and the barcode
 * and text scanners itself. The add bar's voice and text-scan buttons show as iOS always shows them, doing nothing
 * without [onVoiceInput] and [onScanText]. [onVoiceInput] is the mic once the microphone is allowed (the screen asks for
 * it first).
 */
@Immutable
public class ListDetailActions(
    public val onBack: () -> Unit = {},
    public val toggle: (itemId: UUID) -> Unit = {},
    /** Cross Out / Restore on a row (double tap, the menu or a TalkBack action). */
    public val toggleCrossOut: (itemId: UUID) -> Unit = {},
    public val reorder: (category: AisleCategory, shown: List<UUID>, from: Int, to: Int) -> Unit = { _, _, _, _ -> },
    public val setSortOrder: (ItemSortOrder) -> Unit = {},
    public val setReordering: (Boolean) -> Unit = {},
    public val setCollectedExpanded: (Boolean) -> Unit = {},
    public val clearCollected: () -> Unit = {},
    public val saveBudget: (text: String) -> Unit = {},
    public val removeBudget: () -> Unit = {},
    /** More ▸ "Rename" (not on a view-only copy): "Rename List"'s Save, trimmed; a blank name changes nothing. */
    public val renameList: ((name: String) -> Unit)? = null,
    /** The people filter bar's choice (iOS `personFilter`). */
    public val setFilter: (PersonFilter) -> Unit = {},
    /** Gives an item to someone, or to nobody with null (the row's person button, its menu). */
    public val assign: (itemId: UUID, person: AssignablePerson?) -> Unit = { _, _ -> },
    /** "Add" in the Someone Else alert: the named person (added to the household if new) gets the item; false if nobody did. */
    public val assignToSomeoneElse: (itemId: UUID, name: String) -> Boolean = { _, _ -> false },
    /** "Clear" in "Clear Who's Getting What?". */
    public val clearAssignments: () -> Unit = {},
    /** "Share Out N Items": each item the plan names goes to its person. */
    public val shareOut: (plan: Map<UUID, AssignablePerson>) -> Unit = {},
    /** "Add" in Share Out's Add Someone: someone without the app joins the household. */
    public val addPerson: (name: String) -> Unit = {},
    /** More ▸ "Take Turns": everyone's items move on to the next person, with its toast. */
    public val takeTurns: () -> Unit = {},
    /**
     * Adds from the panel: the typed text, an autocomplete suggestion (with its aisle) or the usual amount; false
     * when nothing was added (the text is then kept).
     */
    public val addItem: (name: String, category: AisleCategory?, amount: AmountDefault?) -> Boolean = { _, _, _ -> false },
    /** The add bar's submit, which reads an amount typed with the name (F3 §1); false when nothing was added. */
    public val addTyped: (text: String) -> Boolean = { addItem(it, null, null) },
    /** The add bar's text changed from the first to the second; a multi-item paste returns its names for Bulk Add. */
    public val typed: (old: String, new: String) -> List<String>? = { _, _ -> null },
    public val addReceiptVariant: (name: String) -> Boolean = { false },
    public val addBoughtTogether: (BoughtTogether.Suggestion) -> Boolean = { false },
    public val dismissBoughtTogether: () -> Unit = {},
    public val quickAdd: (QuickAddChip) -> Unit = {},
    public val addFromBank: (SuggestionBankItem) -> Unit = {},
    public val addBulk: (names: List<String>) -> Unit = {},
    /** Swipe left or the menu's Delete, with the four-second Undo; false when nothing was deleted. */
    public val onDeleteItem: ((ListItem) -> Boolean)? = null,
    /** An admin approves or rejects waiting ticks, or the ticker withdraws one (docs/groups/DESIGN.md D33). */
    public val onReviewTicks: ((List<UUID>, ReviewAction) -> Unit)? = null,
    /** More ▸ Done and removed: the history of removed items, with restore (§5.3 9). Shared lists only. */
    public val onOpenHistory: (() -> Unit)? = null,
    /** The banner's Review: the sheet of waiting ticks (§5.3 8). */
    public val onOpenReview: (() -> Unit)? = null,
    /** More ▸ List Rules (§5.3 7). Shared lists only. */
    public val onOpenRules: (() -> Unit)? = null,
    public val undoDelete: () -> Unit = {},
    public val onShare: (() -> Unit)? = null,
    public val onStartShopping: (() -> Unit)? = null,
    public val onOpenItem: ((ListItem) -> Unit)? = null,
    /** The row menu's Rename and the link toast's Rename button: Item Details with the name selected (null: none offered). */
    public val onRenameItem: ((ListItem) -> Unit)? = null,
    public val onStartFromTemplate: (() -> Unit)? = null,
    /** More's "Save Copy as Template", with its toast. */
    public val onSaveCopyAsTemplate: (() -> Unit)? = null,
    /** More ▸ "Make This a Trip" (iOS `makeTrip`): null where the list can't become one. */
    public val onMakeTrip: (() -> Unit)? = null,
    /** More ▸ "Add to Trip…" (iOS `showAddToTrip`): a personal list only. */
    public val onAddToTrip: (() -> Unit)? = null,
    /** The Event sheet is showing: a shared list's replies are read again (iOS the sheet's `loadReplies`). */
    public val eventShown: () -> Unit = {},
    /** A change in Schedule & Reminders: the list as stored and the time give the list to write. */
    public val editSchedule: (change: (list: ClearList, now: Instant) -> ClearList) -> Unit = {},
    /** The Event sheet's Done or Remove Event Details, with its form. */
    public val saveEvent: (EventForm) -> Unit = {},
    /** "Your Reply" on a shared list's event; null takes it back. */
    public val replyToEvent: (RsvpStatus?) -> Unit = {},
    /** "Open in Maps": the place, in a maps app. */
    public val openMaps: (place: String) -> Unit = {},
    /** "Open in Maps" for a place picked on the map: its coordinate and name. */
    public val openPlaceInMaps: (Place) -> Unit = {},
    /** Find a Place's text changed: searched after the pause. */
    public val placeQuery: (String) -> Unit = {},
    /** A suggestion tapped in Find a Place: the place it resolves to, or null. */
    public val resolvePlace: suspend (PlaceSearch.Suggestion) -> Place? = { null },
    /** The weather strip is on screen for this request in this appearance (true: dark): the forecast, then Apple's mark. */
    public val loadWeather: suspend (WeatherRequest, Boolean) -> Unit = { _, _ -> },
    /** One forecast day's hours for the day sheet. */
    public val weatherHours: suspend (WeatherRequest, String) -> List<WeatherHour>? = { _, _ -> null },
    /** "Other data sources": Apple's legal page (https only). */
    public val openLink: (String) -> Unit = {},
    /** More ▸ "Activity" on a shared list: the activity feed. */
    public val onOpenActivity: (() -> Unit)? = null,
    /** More ▸ "Mute Alerts" (true) or "Unmute Alerts" (false) on a shared list, answered by a toast. */
    public val setAlertsMuted: ((Boolean) -> Unit)? = null,
    /** More ▸ "Import Recipe" (not on a view-only copy): the Import Recipe sheet. */
    public val onImportRecipe: (() -> Unit)? = null,
    /** More ▸ "Scan Receipt" (a grocery list, not a view-only copy): the receipt scanner, checking off on this list. */
    public val onScanReceipt: (() -> Unit)? = null,
    /** Icon & Colour's kinds (not on a view-only copy): the list's icon, its type kept. With [setListColour], More offers the sheet. */
    public val setListKind: ((ListKind) -> Unit)? = null,
    /** Icon & Colour's colours: the list's accent. */
    public val setListColour: ((String) -> Unit)? = null,
    /** The AI hint's Dismiss Tip. */
    public val dismissAiHint: () -> Unit = {},
    public val onVoiceInput: (() -> Unit)? = null,
    /**
     * The phone was shaken, with typing to undo in the add bar ([addBarBusy]) or something over the screen
     * ([presenting]); true when it counted ("Forgotten something?" may follow).
     */
    public val shaken: (addBarBusy: Boolean, presenting: Boolean) -> Boolean = { _, _ -> false },
    /** A chip of "Forgotten something?", by its place; false when nothing was added. */
    public val addShakeSuggestion: (index: Int) -> Boolean = { false },
    /** "Forgotten something?" went (Dismiss, Done, a drag, Back). */
    public val dismissShake: () -> Unit = {},
    /** The add bar's camera, "Scan text with camera": Scan List. */
    public val onScanText: (() -> Unit)? = null,
    public val onScanBarcode: (() -> Unit)? = null,
    /** More ▸ "Scan Bill" (holiday plan M7): the bill scanner for this list. */
    public val onScanBill: (() -> Unit)? = null,
    /** V2, a grocery list only: More ▸ View Insights. */
    public val onViewInsights: (() -> Unit)? = null,
    /** V2: More ▸ "Ask ClearList…", with this list chosen. */
    public val onAsk: (() -> Unit)? = null,
    /** More ▸ "Bills (n)": the list's bills. */
    public val onOpenBills: (() -> Unit)? = null,
    /** More ▸ "Add Expense" (holiday plan M8): a quick expense on this list. */
    public val onAddExpense: (() -> Unit)? = null,
    /** More ▸ "Balances": who owes whom on this list. */
    public val onOpenBalances: (() -> Unit)? = null,
    /** The pick banner's Pick: that bill's claim screen. */
    public val onPickBill: (UUID) -> Unit = {},
    /** The pick banner's close button. */
    public val dismissBillPick: (UUID) -> Unit = {},
)

/**
 * A list's screen (iOS `ListDetailView`), on its view model: shown, a shared list holds its realtime channel; once
 * the list has gone (deleted, left, or another device removed it) the screen closes with [onBack]. Leaving it, or
 * the app leaving the foreground, ends a deleted item's Undo window (iOS `onDisappear` and `scenePhase`).
 * [onStartFromTemplate] is a template banner's Start List (the caller asks for a name and opens the new list). A
 * row's tap, or its menu's View Details, opens Item Details over it (iOS `.sheet(item: $detailItem)`), [itemDetail]
 * by default; Share (or Manage) and the header's people open Share List ([shareSheet], iOS `showShareListSheet`),
 * More ▸ Activity the list's activity feed ([activitySheet], iOS `showActivityFeed`), which follows new entries
 * while it shows, and Start Shopping its sheet, then shopping mode for the person filter in force ([shopping], iOS
 * `showCombineSheet`), and the add bar's barcode button the scanner ([barcodeScanner], iOS `showBarcodeScanner`), whose
 * product is added with its aisle. The add bar's camera opens Scan List ([textScanner], iOS `showScanSheet`), whose
 * chosen lines are added as Bulk Add's are, with the success haptic (iOS `processBulkAdd`). More ▸ Import Recipe opens
 * [recipeImport] (iOS `showRecipeImport`), and on a grocery list More ▸ Scan Receipt the receipt scanner for this list
 * ([receiptScanner], iOS `showReceiptScanner` with `ReceiptScannerView(targetList: list)`), whose review checks off
 * this list's items.
 */
@Composable
public fun ListDetailScreen(
    viewModel: ListDetailViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onStartFromTemplate: (() -> Unit)? = null,
    /** More ▸ View Insights on a grocery list, while V2 is on (null otherwise). */
    onViewInsights: (() -> Unit)? = null,
    /** More ▸ "Ask ClearList…", while V2 offers it (null otherwise). */
    onAsk: (() -> Unit)? = null,
    itemDetail: @Composable (
        listId: UUID,
        itemId: UUID,
        renaming: Boolean,
        deleteWithUndo: (ListItem) -> Boolean,
        onDismiss: () -> Unit,
    ) -> Unit =
        { listId, itemId, renaming, deleteWithUndo, onDismiss ->
            ItemDetailSheet(itemDetailViewModel(listId, itemId), onDismiss, startsRenaming = renaming, deleteWithUndo = deleteWithUndo)
        },
    shareSheet: @Composable (listId: UUID, onDismiss: () -> Unit, onLeave: () -> Unit) -> Unit = { listId, onDismiss, onLeave ->
        ShareListSheet(shareListViewModel(listId), onDismiss, onLeave)
    },
    activitySheet: @Composable (entries: List<ActivityEntry>, onDismiss: () -> Unit) -> Unit = { entries, onDismiss ->
        ActivityFeedSheet(entries, onDismiss)
    },
    shopping: @Composable (listId: UUID, filter: PersonFilter, onDismiss: () -> Unit) -> Unit = { listId, filter, onDismiss ->
        StartShopping(listId, filter, onDismiss)
    },
    barcodeScanner: @Composable (onScanned: (BarcodeProduct) -> Unit, onDismiss: () -> Unit) -> Unit = { onScanned, onDismiss ->
        BarcodeScanner(onScanned, onDismiss)
    },
    recipeImport: @Composable (listId: UUID, onDismiss: () -> Unit) -> Unit = { listId, onDismiss ->
        RecipeImportSheet(recipeImportViewModel(listId), onDismiss)
    },
    textScanner: @Composable (
        accent: Color,
        onAdd: (names: List<String>) -> Unit,
        onDismiss: () -> Unit,
    ) -> Unit = { accent, onAdd, onDismiss ->
        OcrScanSheet(accent, onAdd, onDismiss)
    },
    receiptScanner: @Composable (listId: UUID, onDismiss: () -> Unit) -> Unit = { listId, onDismiss ->
        ReceiptScanner(onDismiss, targetListId = listId)
    },
    /** More ▸ Add to Trip… (iOS `AddToTripSheet`, ViewsAddToTripSheet.swift): the caller supplies the sheet. */
    addToTripSheet: @Composable (listId: UUID, onDismiss: () -> Unit) -> Unit = { _, _ -> },
    /**
     * More ▸ Scan Bill (iOS `ReceiptScannerView(targetList:, purpose: .bill, onBillSaved:)`): the bill scanner for the list;
     * [onBillSaved] hands over the saved bill, whose claim screen opens once the scanner has closed.
     */
    billScanner: @Composable (listId: UUID, shared: Boolean, onBillSaved: (UUID) -> Unit, onDismiss: () -> Unit) -> Unit =
        { _, _, _, _ -> },
    /** More ▸ Bills (n) (iOS `BillsListView(scope: .list(list))`). */
    billsSheet: @Composable (listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _ -> },
    /** More ▸ Balances (iOS `BalancesView(scope: .list(list), focus:)`); [focus] is a tapped alert's payment. */
    balancesSheet: @Composable (listId: UUID, shared: Boolean, focus: UUID?, onDismiss: () -> Unit) -> Unit = { _, _, _, _ -> },
    /** More ▸ Add Expense (iOS `QuickExpenseSheet(list:)`). */
    expenseSheet: @Composable (listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _ -> },
    /**
     * The route a tapped payment alert takes (iOS `BalanceSheets.openRequestedPayment`): for this shared list, once its payments
     * have loaded, [onOpen] gets the payment to focus.
     */
    settlementRoute: @Composable (listId: UUID, onOpen: (focus: UUID) -> Unit) -> Unit = { _, _ -> },
    /** A bill's claim screen (iOS `BillClaimView(ref:)`): the pick banner's Pick, a saved bill, a notification's. */
    billSheet: @Composable (billId: UUID, listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _, _ -> },
    /** The caller shows something over this screen (the template's Start List prompt): a shake does nothing. */
    callerPresenting: Boolean = false,
    /** V2's running-low hints on a grocery list (BRIEF §2.3); [add] puts the named item on this list. Nothing for V1. */
    runningLow: @Composable (listId: UUID, add: (String) -> Boolean) -> Unit = { _, _ -> },
) {
    val baseState by viewModel.state.collectAsStateWithLifecycle()
    val itemRules by viewModel.itemRules.collectAsStateWithLifecycle()
    val state = remember(baseState, itemRules) { baseState.copy(itemRules = itemRules) }
    val bills by viewModel.bills.collectAsStateWithLifecycle()
    val shakeSheet by viewModel.shake.collectAsStateWithLifecycle()
    val listensForShakes by viewModel.listensForShakes.collectAsStateWithLifecycle()
    val aiHint by viewModel.aiHint.collectAsStateWithLifecycle()
    val activity by viewModel.activity.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val panel by viewModel.addPanel.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) {
        viewModel.shown()
        onDispose { viewModel.hidden() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        viewModel.commitPendingDelete()
        // iOS stops dictation once the app isn't active; what was heard is still added.
        viewModel.stopDictation()
    }
    val back by rememberUpdatedState(onBack)
    LaunchedEffect(state.isGone) { if (state.isGone) back() }
    // F3 §17 (iOS `focusAddBar`): a list just made in New List gives its add bar the keyboard, once, after the screen's
    // entrance settles (as a new trip's agenda does, F2 §1.2).
    var focusAddBar by remember { mutableStateOf(false) }
    val openedId = state.content?.list?.id
    LaunchedEffect(openedId) {
        if (openedId != null && TripStart.takeFresh(openedId)) {
            delay(FRESH_FOCUS_DELAY_MILLIS)
            focusAddBar = true
        }
    }
    // A shared list asks once for permission to post notifications: who gave you what, who collected what, and due
    // reminders (iOS `.task(id: list.isSharedRemotely)`, ViewsListDetailView.swift:560-564).
    AskForNotifications(state.content?.list?.isSharedRemotely == true)
    // The item whose details are open (iOS `detailItem`); it closes once the item has gone.
    var detailItemId by rememberSaveable { mutableStateOf<String?>(null) }
    // The item Item Details opens for renaming, name focused and selected (iOS `renameItemID`); cleared when it closes.
    var renameItemId by rememberSaveable { mutableStateOf<String?>(null) }
    val screenReaderOn = rememberScreenReaderOn()
    LaunchedEffect(screenReaderOn) { viewModel.setScreenReaderOn(screenReaderOn) }
    // The list Share List is open for (iOS `showShareListSheet`), as it was when opened: Stop Sharing gives the list a
    // new id, which the sheet follows itself.
    var sharingListId by rememberSaveable { mutableStateOf<String?>(null) }
    // More ▸ Activity (iOS `showActivityFeed`).
    var showingActivity by rememberSaveable { mutableStateOf(false) }
    // More ▸ Done and removed, List Rules, and the review of waiting ticks (docs/groups/DESIGN.md §5.3 7-9).
    var showingHistory by rememberSaveable { mutableStateOf(false) }
    var showingRules by rememberSaveable { mutableStateOf(false) }
    var showingReview by rememberSaveable { mutableStateOf(false) }
    // The list Start Shopping is under way for (iOS `showCombineSheet`, then `showShoppingMode`), as it was when tapped.
    var shoppingListId by rememberSaveable { mutableStateOf<String?>(null) }
    // The add bar's barcode button (iOS `showBarcodeScanner`).
    var scanningBarcode by rememberSaveable { mutableStateOf(false) }
    // The add bar's camera, Scan text with camera (iOS `showScanSheet`).
    var scanningText by rememberSaveable { mutableStateOf(false) }
    // More ▸ Add to Trip… (iOS `showAddToTrip`), for the list as it was when opened.
    var addingToTripId by rememberSaveable { mutableStateOf<String?>(null) }
    val tripScope = rememberCoroutineScope()
    val tripHaptics = rememberClearlistHaptics()
    // More ▸ Make This a Trip (iOS `makeTrip`): the success haptic once it changed.
    val makeTrip: () -> Unit = { tripScope.launch { if (viewModel.makeTrip()) tripHaptics(ClearlistHaptic.SUCCESS) } }
    // More ▸ Import Recipe (iOS `showRecipeImport`), for the list as it was when opened.
    var importingRecipeFor by rememberSaveable { mutableStateOf<String?>(null) }
    // More ▸ Scan Receipt (iOS `showReceiptScanner`), for the list as it was when opened.
    var scanningReceiptFor by rememberSaveable { mutableStateOf<String?>(null) }
    // More ▸ Scan Bill, Bills (n) and a bill's claim screen (iOS `showBillScanner`, `showBills`, `openBill`, `pendingBill`).
    var scanningBillFor by rememberSaveable { mutableStateOf<String?>(null) }
    var showingBillsFor by rememberSaveable { mutableStateOf<String?>(null) }
    // More ▸ Add Expense and Balances, and the payment a tapped alert named (iOS `showExpense`, `showBalances`, `BalanceSheets.focus`).
    var addingExpenseFor by rememberSaveable { mutableStateOf<String?>(null) }
    var showingBalancesFor by rememberSaveable { mutableStateOf<String?>(null) }
    var balancesFocus by rememberSaveable { mutableStateOf<String?>(null) }
    var openBill by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBill by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) { viewModel.requestedBill.collect { openBill = it.toString() } }
    val currentListId by rememberUpdatedState(state.content?.list?.id)
    val currentFilter by rememberUpdatedState(state.content?.filter ?: PersonFilter.Everyone)
    // What a widget link asked of this list (add, shop, review; docs/widgets/DESIGN.md W21), once the screen has settled.
    val openFacts by rememberUpdatedState(state)
    LaunchedEffect(viewModel) {
        viewModel.openActions.collect { action ->
            // After the screen's entrance settles: a focus or a sheet asked for during a transition is dropped (iOS waits 500 ms).
            delay(OPEN_ACTION_DELAY_MILLIS)
            val content = openFacts.content ?: return@collect
            val list = content.list
            val rules = openFacts.itemRules
            val facts =
                OpenFacts(
                    isViewOnly = content.isReadOnly,
                    canAdd = !rules.enforced || ItemRules.canAdd(rules.actor, rules.rules),
                    isGrocery = list.listType == ListType.GROCERY,
                    isTemplate = list.isTemplate,
                    itemsLeft = content.items.count { it.isOpen },
                    isSharedRemotely = list.isSharedRemotely,
                    canReview = ItemRules.canReview(rules.actor),
                )
            when (action.outcome(facts)) {
                OpenOutcome.FOCUS_ADD -> focusAddBar = true
                OpenOutcome.REFUSE_ADD -> viewModel.showAddRefusal()
                OpenOutcome.OPEN_SHOPPING -> shoppingListId = list.id.toString()
                OpenOutcome.OPEN_REVIEW -> showingReview = true
                OpenOutcome.NOTHING -> Unit
            }
        }
    }
    val actions =
        remember(viewModel) {
            ListDetailActions(
                onBack = { back() },
                toggle = viewModel::toggle,
                toggleCrossOut = viewModel::toggleCrossOut,
                reorder = viewModel::reorder,
                setSortOrder = viewModel::setSortOrder,
                setReordering = viewModel::setReordering,
                setCollectedExpanded = viewModel::setCollectedExpanded,
                clearCollected = viewModel::clearCollected,
                saveBudget = { viewModel.saveBudget(it) },
                removeBudget = viewModel::removeBudget,
                renameList = viewModel::renameList,
                setFilter = viewModel::setFilter,
                assign = viewModel::assign,
                assignToSomeoneElse = viewModel::assignToSomeoneElse,
                clearAssignments = viewModel::clearAssignments,
                shareOut = viewModel::shareOut,
                addPerson = viewModel::addPerson,
                takeTurns = viewModel::takeTurns,
                addItem = viewModel::addItem,
                addTyped = viewModel::addTyped,
                typed = viewModel::typed,
                addReceiptVariant = viewModel::addReceiptVariant,
                addBoughtTogether = viewModel::addBoughtTogether,
                dismissBoughtTogether = viewModel::dismissBoughtTogether,
                quickAdd = viewModel::quickAdd,
                addFromBank = viewModel::addFromBank,
                addBulk = viewModel::addBulk,
                onDeleteItem = viewModel::deleteItem,
                onReviewTicks = viewModel::reviewTicks,
                onOpenHistory = {
                    showingHistory = true
                    viewModel.openHistory()
                },
                onOpenRules = { showingRules = true },
                onOpenReview = { showingReview = true },
                undoDelete = viewModel::undoDelete,
                onOpenItem = { detailItemId = it.id.toString() },
                onRenameItem = { item ->
                    if (viewModel.rename(item)) {
                        renameItemId = item.id.toString()
                        detailItemId = item.id.toString()
                    }
                },
                onShare = { currentListId?.let { sharingListId = it.toString() } },
                onStartShopping = { currentListId?.let { shoppingListId = it.toString() } },
                onStartFromTemplate = onStartFromTemplate,
                onSaveCopyAsTemplate = viewModel::saveCopyAsTemplate,
                onMakeTrip = { makeTrip() },
                onAddToTrip = { currentListId?.let { addingToTripId = it.toString() } },
                onOpenActivity = { showingActivity = true },
                setAlertsMuted = viewModel::setAlertsMuted,
                eventShown = viewModel::eventShown,
                editSchedule = viewModel::editSchedule,
                saveEvent = viewModel::saveEvent,
                replyToEvent = viewModel::replyToEvent,
                openMaps = { place -> context.openMaps(place) },
                openPlaceInMaps = { place -> context.openPlaceInMaps(place) },
                placeQuery = viewModel::placeQuery,
                resolvePlace = viewModel::resolvePlace,
                loadWeather = viewModel::loadWeather,
                weatherHours = viewModel::weatherHours,
                openLink = { url -> context.openLink(url) },
                onVoiceInput = viewModel::toggleDictation,
                shaken = viewModel::shaken,
                addShakeSuggestion = viewModel::addShakeSuggestion,
                dismissShake = viewModel::shakeDismissed,
                onScanBarcode = { scanningBarcode = true },
                onScanText = { scanningText = true },
                onImportRecipe = { currentListId?.let { importingRecipeFor = it.toString() } },
                onScanReceipt = { currentListId?.let { scanningReceiptFor = it.toString() } },
                onScanBill = { currentListId?.let { scanningBillFor = it.toString() } },
                onViewInsights = onViewInsights,
                onAsk = onAsk,
                onOpenBills = { currentListId?.let { showingBillsFor = it.toString() } },
                onAddExpense = { currentListId?.let { addingExpenseFor = it.toString() } },
                onOpenBalances = { currentListId?.let { showingBalancesFor = it.toString() } },
                onPickBill = { openBill = it.toString() },
                dismissBillPick = viewModel::dismissBillPick,
                setListKind = viewModel::setKind,
                setListColour = viewModel::setColour,
                dismissAiHint = viewModel::dismissAiHint,
            )
        }
    // What this screen and its caller put over the list itself (iOS `isPresentingSomething`'s detail item, share sheet,
    // activity feed, shopping, the scanners, Import Recipe and the template prompt), where a shake does nothing.
    val presentingOver =
        detailItemId != null ||
            sharingListId != null ||
            showingActivity ||
            shoppingListId != null ||
            scanningBarcode ||
            scanningText ||
            scanningReceiptFor != null ||
            scanningBillFor != null ||
            showingBillsFor != null ||
            addingExpenseFor != null ||
            showingBalancesFor != null ||
            openBill != null ||
            importingRecipeFor != null ||
            addingToTripId != null ||
            callerPresenting
    var editingPurpose by rememberSaveable { mutableStateOf(false) }
    var editingReminders by rememberSaveable { mutableStateOf(false) }
    val smart =
        remember(viewModel) { ListSmartEntry(viewModel.extras, viewModel.whenWhere, { editingReminders = true }) { editingPurpose = true } }
            .takeIf { LocalSmartCapture.current != null }
    CompositionLocalProvider(LocalListSmart provides smart) {
        ListDetailScreen(
            state,
            actions,
            modifier,
            panel = panel,
            addedItems = viewModel.addedItems,
            voice = viewModel.voice,
            linkAdded = viewModel.linkAdded,
            shakeSheet = shakeSheet,
            listensForShakes = listensForShakes,
            presentingOver = presentingOver,
            initialFocus = focusAddBar && state.content?.isReadOnly == false,
            aiHint = aiHint,
            runningLow = { currentListId?.let { id -> runningLow(id) { viewModel.addItem(it) } } },
            bills = bills,
        )
    }
    val purposeContent = state.content
    if (editingPurpose && smart != null && purposeContent != null) {
        PurposeSheet(purposeContent.list, purposeContent.items, smart.extras, access = {
            ListAccessSection(purposeContent.list)
        }, isSeenByAi = isSeenByAi(purposeContent.list)) {
            editingPurpose = false
        }
    }
    if (editingReminders && smart != null && purposeContent != null) {
        ListRemindersSheet(smart.whenWhere, purposeContent.list.treeRootId) { editingReminders = false }
    }
    val listId = state.content?.list?.id
    val itemId = detailItemId?.let(UUID::fromString)
    if (listId != null && itemId != null) {
        key(itemId) {
            // Item Details' Delete Item goes the swipe's way, with the list's Undo toast (iOS `onDelete`).
            itemDetail(listId, itemId, renameItemId == itemId.toString(), viewModel::deleteItem) {
                detailItemId = null
                renameItemId = null
            }
        }
    }
    // Leaving the list (or it going) closes its screen too (iOS `ShareListSheet(list:onLeave: { dismiss() })`).
    sharingListId?.let(UUID::fromString)?.let { sharing ->
        key(sharing) { shareSheet(sharing, { sharingListId = null }) { back() } }
    }
    if (showingActivity) activitySheet(activity) { showingActivity = false }
    if (showingHistory || showingRules || showingReview) {
        // Each is a full page over the list: a box of its own, so they stack on it however the caller lays its screens out.
        Box(Modifier.fillMaxSize()) {
            state.content?.let { content ->
                GroupSheets(
                    viewModel,
                    state,
                    content,
                    showingHistory,
                    showingRules,
                    showingReview,
                    closeHistory = { showingHistory = false },
                    closeRules = { showingRules = false },
                    closeReview = { showingReview = false },
                )
            }
        }
    }
    addingToTripId?.let(UUID::fromString)?.let { adding -> key(adding) { addToTripSheet(adding) { addingToTripId = null } } }
    shoppingListId?.let(UUID::fromString)?.let { shoppingId ->
        key(shoppingId) { shopping(shoppingId, currentFilter) { shoppingListId = null } }
    }
    val haptics = rememberClearlistHaptics()
    // The product found is added as a typed item is, with the success haptic (iOS `addItem`, ViewsListDetailView.swift:
    // 540-542, :1343-1346).
    if (scanningBarcode) barcodeScanner({ if (viewModel.addScanned(it)) haptics(ClearlistHaptic.SUCCESS) }) { scanningBarcode = false }
    val list = state.content?.list
    if (scanningText && list != null) {
        textScanner(
            listAccent(list),
            { names ->
                viewModel.addBulk(names)
                haptics(ClearlistHaptic.SUCCESS)
            },
        ) { scanningText = false }
    }
    importingRecipeFor?.let(UUID::fromString)?.let { recipeListId ->
        key(recipeListId) { recipeImport(recipeListId) { importingRecipeFor = null } }
    }
    scanningReceiptFor?.let(UUID::fromString)?.let { receiptListId ->
        key(receiptListId) { receiptScanner(receiptListId) { scanningReceiptFor = null } }
    }
    val shared = state.content?.list?.isSharedRemotely == true
    scanningBillFor?.let(UUID::fromString)?.let { billListId ->
        key(billListId) {
            billScanner(billListId, shared, { pendingBill = it.toString() }) {
                scanningBillFor = null
                // A just-saved bill's claim screen opens once the scanner has closed (iOS `openPending`).
                pendingBill?.let { saved -> openBill = saved }
                pendingBill = null
            }
        }
    }
    showingBillsFor?.let(UUID::fromString)?.let { billsListId ->
        key(billsListId) { billsSheet(billsListId, shared) { showingBillsFor = null } }
    }
    addingExpenseFor?.let(UUID::fromString)?.let { expenseListId ->
        key(expenseListId) { expenseSheet(expenseListId, shared) { addingExpenseFor = null } }
    }
    showingBalancesFor?.let(UUID::fromString)?.let { balancesListId ->
        key(balancesListId) {
            balancesSheet(balancesListId, shared, balancesFocus?.let(UUID::fromString)) {
                showingBalancesFor = null
                balancesFocus = null
            }
        }
    }
    if (listId != null && shared) {
        settlementRoute(listId) { focus ->
            balancesFocus = focus.toString()
            showingBalancesFor = listId.toString()
        }
    }
    val billOpen = openBill?.let(UUID::fromString)
    if (listId != null && billOpen != null) key(billOpen) { billSheet(billOpen, listId, shared) { openBill = null } }
}

/**
 * The screen for [state] and its add [panel]: the toolbar, the style's header and banners, the items, and the add
 * panel or viewer footer, with the panel's sheets over it. The `initial…` arguments open things at once for
 * screenshots.
 */
@Composable
internal fun ListDetailScreen(
    state: ListDetailState,
    actions: ListDetailActions,
    modifier: Modifier = Modifier,
    panel: AddPanelState = AddPanelState(),
    addedItems: Flow<UUID> = emptyFlow(),
    /** What dictation asks of the screen: empty the add bar, the error haptic, the microphone alert. */
    voice: Flow<VoiceEvent> = emptyFlow(),
    /** A pasted link became an item: the bar empties and keeps the keyboard up, with the success haptic. */
    linkAdded: Flow<Unit> = emptyFlow(),
    /** "Forgotten something?" after a shake, or none. */
    shakeSheet: ShakeSuggest.Sheet? = null,
    /** Shakes are read (a grocery list the user can add to, with Shake to Suggest on). */
    listensForShakes: Boolean = false,
    /** Something the caller shows is over the list (Item Details, Share List, shopping …). */
    presentingOver: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    initialMenuOpen: Boolean = false,
    initialSortMenuOpen: Boolean = false,
    initialText: String = "",
    initialFocus: Boolean = false,
    initialSheet: AddSheet? = null,
    /** Share Out open at once, with these choices. */
    initialShareOut: ShareOutChoices? = null,
    /** The Event sheet open at once, at this detent. */
    initialEventSheet: SheetDetent? = null,
    /** The Event sheet opens on Find a Place. */
    initialPlaceSearch: Boolean = false,
    /** The day sheet of this weather date opens at once. */
    initialWeatherDay: String? = null,
    /** "Microphone Access Required" up at once. */
    initialMicAlert: Boolean = false,
    /** Schedule & Reminders open at once. */
    initialSchedule: Boolean = false,
    /** Icon & Colour open at once. */
    initialLookSheet: Boolean = false,
    /** The AI hint under the header (AI & Automation on, not dismissed). */
    aiHint: Boolean = false,
    /** Scan Bill, Bills (n) and the pick banner. */
    bills: ListBills = ListBills(),
    /** V2's running-low hints, under the banners. */
    runningLow: @Composable () -> Unit = {},
) {
    val tokens = ClearlistTheme.tokens
    val content = state.content
    if (content == null) {
        Box(modifier.fillMaxSize().background(tokens.colors.canvas))
        return
    }
    val haptics = rememberClearlistHaptics()
    // Each toast arrives with the success haptic, as iOS's `showTemplateToast` plays it.
    LaunchedEffect(state.toast) { if (state.toast != null) haptics(ClearlistHaptic.SUCCESS) }
    var askingBudget by remember { mutableStateOf(false) }
    // More ▸ Rename (iOS `showRename`).
    var renaming by rememberSaveable { mutableStateOf(false) }
    var askingClear by remember { mutableStateOf(false) }
    var askingClearAssignments by remember { mutableStateOf(false) }
    // The item "Someone Else…" was picked for (iOS `itemForNewPerson`).
    var someoneElseFor by remember { mutableStateOf<UUID?>(null) }
    // More ▸ Share Out Items… (iOS `showShareOut`).
    var sharingOut by remember { mutableStateOf(initialShareOut) }
    // The event card's tap, or More ▸ Add Event Details / Event Details (iOS `showEventSheet`).
    var showingEvent by rememberSaveable { mutableStateOf(initialEventSheet != null) }
    // The weather day whose sheet is open (iOS `weatherDay`), by its date.
    var weatherDay by rememberSaveable { mutableStateOf<String?>(initialWeatherDay) }
    // More ▸ Schedule & Reminders (iOS `showScheduleSheet`).
    var showingSchedule by rememberSaveable { mutableStateOf(initialSchedule) }
    // More ▸ Icon & Colour (iOS `showLookSheet`).
    var showingLook by rememberSaveable { mutableStateOf(initialLookSheet) }
    var sheet by remember { mutableStateOf(initialSheet) }
    var text by rememberSaveable { mutableStateOf(initialText) }
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    if (initialFocus) LaunchedEffect(Unit) { focusRequester.requestFocus() }
    // V2: what has passed or expired is folded away below. Only what is shown changes.
    val dated = LocalListSmart.current != null && !content.list.isTemplate
    var passedExpanded by rememberSaveable { mutableStateOf(false) }
    val extras = LocalListSmart.current?.extras
    val kept by remember(extras) { extras?.keptFacts() ?: flowOf(emptyMap()) }.collectAsState(emptyMap())
    val passed = remember(content, dated, kept) { if (dated) passedItems(content, kept) else emptySet() }
    // V2: ordered or narrowed by a detail, as chosen in the menu. Only what is shown changes.
    val order = detailOrder(content, state.currencyCode)
    val entries =
        remember(content, state.isCollectedExpanded, state.isReordering, passed, passedExpanded, order) {
            ListEntry.of(content, state.isCollectedExpanded, state.isReordering, passed, passedExpanded, order)
        }
    ScrollToAdded(addedItems, entries, listState)
    ShowFromTopOnFilterChange(content.filter, listState)

    // Every change of the text goes to the panel; a paste of several items opens Bulk Add instead.
    val setText: (String) -> Unit = { new ->
        val old = text
        text = new
        actions.typed(old, new)?.let { names ->
            text = ""
            sheet = AddSheet.Bulk(names)
        }
    }
    // Added: the text clears and the keyboard stays up for the next item (iOS `add`).
    val added = {
        haptics(ClearlistHaptic.SUCCESS)
        setText("")
        focusRequester.requestFocus()
    }
    // Dictation (iOS `AddItemPanel`): while the mic records, the bar shows what's been heard; dictated items arrive with
    // the success haptic; once added the bar empties; a start that fails is the error haptic; a refused microphone is
    // "Microphone Access Required".
    var askingMic by rememberSaveable { mutableStateOf(initialMicAlert) }
    LaunchedEffect(panel.transcript) { if (panel.isRecording) setText(panel.transcript) }
    LaunchedEffect(panel.voiceAdded) { if (panel.voiceAdded != null) haptics(ClearlistHaptic.SUCCESS) }
    val currentSetText by rememberUpdatedState(setText)
    // A link became an item (iOS `AddItemPanel.addLink`, ViewsListDetailView.swift:2799-2806): like any add, but the field was
    // disabled while it waited, so the keyboard is asked back once it's enabled again.
    LaunchedEffect(linkAdded) {
        linkAdded.collect {
            haptics(ClearlistHaptic.SUCCESS)
            currentSetText("")
            withFrameNanos {}
            focusRequester.requestFocus()
        }
    }
    LaunchedEffect(voice) {
        voice.collect { event ->
            when (event) {
                VoiceEvent.CLEARED -> currentSetText("")
                VoiceEvent.FAILED -> haptics(ClearlistHaptic.ERROR)
                VoiceEvent.NOT_ALLOWED -> askingMic = true
            }
        }
    }
    val dictate by rememberUpdatedState(actions.onVoiceInput)
    val askForMicrophone = rememberMicrophoneAccess(onAllowed = { dictate?.invoke() }, onRefused = { askingMic = true })
    val recording by rememberUpdatedState(panel.isRecording)
    // A shake (iOS `.onShake`): only while nothing is over the list, as iOS's `isPresentingSomething` guard has it.
    val presenting =
        presentingOver ||
            sheet != null ||
            sharingOut != null ||
            showingEvent ||
            weatherDay != null ||
            showingSchedule ||
            showingLook ||
            askingBudget ||
            renaming ||
            askingClear ||
            askingClearAssignments ||
            someoneElseFor != null ||
            askingMic ||
            shakeSheet != null
    val shake by rememberUpdatedState { actions.shaken(focused && text.isNotEmpty(), presenting) }
    ListenForShakes(listensForShakes && !presenting) { if (shake()) haptics(ClearlistHaptic.MEDIUM) }
    val input =
        AddBarInput(
            text = text,
            focused = focused,
            focusRequester = focusRequester,
            onTextChange = setText,
            onFocusChange = { focused = it },
            onAdd = { name, category, amount -> if (actions.addItem(name, category, amount)) added() },
            onSubmit = { if (actions.addTyped(text)) added() },
            onAddReceiptVariant = { if (actions.addReceiptVariant(it)) added() },
            onAddBoughtTogether = { if (actions.addBoughtTogether(it)) haptics(ClearlistHaptic.SUCCESS) },
            onMore = { sheet = AddSheet.More },
            // Stopping needs no microphone; starting asks for it first (iOS `voice.start()`).
            onMicTap = { if (recording) dictate?.invoke() else askForMicrophone() },
        )

    val tint = tokens.metrics.listDetail.background == ListDetailBackground.LIST_WASH
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(screenBackground(content.list)).statusBarsPadding()) {
            TopBar(
                content,
                state.isReordering,
                state.currencyCode,
                state.alertsMuted,
                actions,
                bills,
                onSetBudget = { askingBudget = true },
                onRename = { renaming = true },
                onClearCollected = { askingClear = true },
                onClearAssignments = { askingClearAssignments = true },
                onShareOut = { sharingOut = ShareOutChoices() },
                onOpenEvent = { showingEvent = true },
                onOpenSchedule = { showingSchedule = true },
                onOpenLook = { showingLook = true },
                initialMenuOpen = initialMenuOpen,
                initialSortMenuOpen = initialSortMenuOpen,
            )
            val smart = LocalListSmart.current
            ListDetailHeader(content, actions.onShare?.takeIf { smart?.extras?.isKept(content.list) != true })
            if (smart != null && !content.isReadOnly && smart.extras.isKept(content.list)) {
                KeptSection(content.list, content.items, smart.kept)
            }
            // iOS `AIHintBanner` (ViewsListDetailView.swift:436-442): Siri's words, Android's assistant (an owner decision). The
            // phrase adds to the grocery list, so only a grocery list this user can add to shows it.
            val list = content.list
            if (aiHint && list.listType == ListType.GROCERY && !list.isTemplate && !content.isReadOnly) {
                AiHintBanner(stringResource(R.string.ai_hint_list), actions.dismissAiHint)
            }
            if (content.showsTemplateBanner) TemplateBanner(content, actions.onStartFromTemplate)
            content.budgetBanner?.let { banner ->
                BudgetBannerRow(banner, content.list, state.currencyCode, onTap = { askingBudget = true })
                // V2: the budget card leads to Insights' spending view, as the More menu does (receipts carry no list).
                if (banner.hasBudget && list.listType == ListType.GROCERY && !list.isTemplate) {
                    actions.onViewInsights?.let { BudgetInsightsLink(banner, it) }
                }
            }
            // Ticks waiting for an admin (docs/groups/DESIGN.md D33): the admin's banner with Review.
            val waitingTicks = content.items.count { it.isTickPending }
            if (state.itemRules.enforced && waitingTicks > 0 && ItemRules.canReview(state.itemRules.actor)) {
                PendingTicksBanner(waitingTicks, onReview = { actions.onOpenReview?.invoke() })
            }
            content.shoppingNowText?.let { ShoppingNowBanner(it) }
            if (list.listType == ListType.GROCERY && !list.isTemplate && !content.isReadOnly) runningLow()
            bills.pick?.let { pick ->
                BillPickBanner(pick, listAccent(content.list), { actions.onPickBill(pick.id) }, { actions.dismissBillPick(pick.id) })
            }
            if (content.showsEventCard) EventCard(content.list, content.rsvpSummary(state.eventReplies)) { showingEvent = true }
            // The weather under the event card (iOS `WeatherStrip`, ViewsListDetailView.swift:462-464).
            state.weather?.let { weather ->
                WeatherStrip(
                    weather,
                    listAccent(content.list),
                    tokens.darkMode,
                    actions.loadWeather,
                    actions.openLink,
                    deviceZone = LocalZone.current(),
                    now = LocalNow.current(),
                ) {
                    weatherDay = it.date
                }
            }
            if (content.showsPeopleFilter) PeopleFilterBar(content, actions.setFilter)
            val body: @Composable (Modifier) -> Unit = { bodyModifier ->
                if (content.isEmpty) {
                    EmptyState(content, bodyModifier)
                } else {
                    ItemsList(
                        state,
                        content,
                        entries,
                        actions,
                        listState,
                        onRequestClear = { askingClear = true },
                        modifier = bodyModifier,
                        onSomeoneElse = { someoneElseFor = it.id },
                        passedExpanded = passedExpanded,
                        onTogglePassed = { passedExpanded = !passedExpanded },
                    )
                }
            }
            val bottom: @Composable () -> Unit = {
                BottomBar(
                    content,
                    state.pendingDelete,
                    state.toast,
                    state.linkToastItem,
                    panel,
                    input,
                    actions,
                )
            }
            if (tint) {
                // Tint sets the items on a sheet with rounded top corners over the list's wash; the sheet runs on under
                // the add bar (iOS `TintSheet`).
                val sheet = RoundedCornerShape(topStart = ListDetailMetrics.TintSheetRadius, topEnd = ListDetailMetrics.TintSheetRadius)
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = ListDetailMetrics.TintSheetInset)
                        .clip(sheet)
                        .background(tokens.colors.surface, sheet),
                ) {
                    body(Modifier.weight(1f).padding(top = 8.dp))
                    bottom()
                }
            } else {
                body(Modifier.weight(1f))
                bottom()
            }
        }
        val accent = listAccent(content.list)
        when (val open = sheet) {
            AddSheet.More ->
                QuickAddMoreSheet(
                    content.list.listType,
                    panel.moreSections,
                    accent,
                    onAdd = actions.addFromBank,
                    onDismiss = { sheet = null },
                )
            is AddSheet.Bulk ->
                BulkAddSheet(
                    open,
                    accent,
                    onAdd = { names ->
                        actions.addBulk(names)
                        haptics(ClearlistHaptic.SUCCESS)
                    },
                    onDismiss = { sheet = null },
                )
            null -> Unit
        }
        sharingOut?.let { choices ->
            ShareOutSheet(
                content,
                onShareOut = actions.shareOut,
                onAddPerson = actions.addPerson,
                onDismiss = { sharingOut = null },
                initial = choices,
            )
        }
        if (showingEvent) {
            EventSheet(
                content.list,
                content.people,
                state.eventReplies,
                state.eventReplyFailed,
                actions,
                onDismiss = { showingEvent = false },
                initialDetent = initialEventSheet ?: SheetDetent.Medium,
                placeSearch = state.placeSearch,
                canFindPlace = state.canFindPlace,
                initialPlaceSearch = initialPlaceSearch,
            )
        }
        val weather = state.weather
        val pickedDay = weather?.forecast?.days?.firstOrNull { it.date == weatherDay }
        if (weather != null && pickedDay != null) {
            WeatherDaySheet(
                pickedDay,
                weather,
                tokens.darkMode,
                actions.weatherHours,
                actions.openLink,
                onDismiss = { weatherDay = null },
            )
        }
        if (showingSchedule) {
            ScheduleSheet(content.list, onChange = actions.editSchedule, onDismiss = { showingSchedule = false })
        }
        shakeSheet?.let { suggestions ->
            ShakeSheet(
                suggestions,
                accent,
                onAdd = { index -> if (actions.addShakeSuggestion(index)) haptics(ClearlistHaptic.SUCCESS) },
                onDismiss = actions.dismissShake,
            )
        }
        val pickKind = actions.setListKind
        val pickColour = actions.setListColour
        if (showingLook && pickKind != null && pickColour != null) {
            ListLookSheet(content.list, pickKind, pickColour, onDismiss = { showingLook = false })
        }
    }

    if (askingBudget) {
        BudgetAlert(
            initial =
                content.list.budget
                    ?.let { String.format(Locale.ROOT, "%.2f", it) }
                    .orEmpty(),
            hasBudget = content.list.budget != null,
            onSave = actions.saveBudget,
            onRemove = actions.removeBudget,
            onDismiss = { askingBudget = false },
        )
    }
    val rename = actions.renameList
    if (renaming && rename != null) {
        RenameListAlert(content.list.name, content.list.isTemplate, onSave = rename, onDismiss = { renaming = false })
    }
    someoneElseFor?.let { itemId ->
        // Giving it out plays the light haptic, as the person button's own choices do (iOS `assign`, :1466-1470).
        SomeoneElseAlert(
            onAdd = { name -> if (actions.assignToSomeoneElse(itemId, name)) haptics(ClearlistHaptic.LIGHT) },
            onDismiss = { someoneElseFor = null },
        )
    }
    if (askingMic) MicAccessAlert(onDismiss = { askingMic = false })
    if (askingClearAssignments) {
        ClearAssignmentsAlert(onConfirm = actions.clearAssignments, onDismiss = { askingClearAssignments = false })
    }
    if (askingClear) {
        ClearCollectedAlert(
            count = content.collectedCount,
            isShared = content.list.isSharedRemotely,
            isProject = content.list.isProject,
            onConfirm = {
                haptics(ClearlistHaptic.SUCCESS)
                actions.clearCollected()
            },
            onDismiss = { askingClear = false },
        )
    }
}

/**
 * A new item scrolls into view above the add bar (iOS `scrollTo(id, anchor: .bottom)` after an add), once it's in
 * the list.
 */
@Composable
private fun ScrollToAdded(
    addedItems: Flow<UUID>,
    entries: List<ListEntry>,
    listState: LazyListState,
) {
    val current by rememberUpdatedState(entries)
    LaunchedEffect(addedItems, listState) {
        addedItems.collect { id ->
            val index = snapshotFlow { current.indexOfFirst { it.key == id } }.first { it >= 0 }
            val info = listState.layoutInfo
            val shown = info.visibleItemsInfo.firstOrNull { it.index == index }
            val fullyShown = shown != null && shown.offset >= 0 && shown.offset + shown.size <= info.viewportEndOffset
            if (!fullyShown) {
                listState.animateScrollToItem(index)
                val row =
                    listState.layoutInfo.visibleItemsInfo
                        .firstOrNull { it.index == index }
                        ?.size ?: 0
                // Bring it down to the bottom of the list, as iOS anchors it there.
                listState.animateScrollBy(-(listState.layoutInfo.viewportEndOffset - row).toFloat().coerceAtLeast(0f))
            }
        }
    }
}

/**
 * The list shows from the top when the people filter changes, as iOS's `List` does. A LazyColumn would keep its first
 * row where it was (Sam's first aisle, say, low on the whole list), leaving the rows above it scrolled off.
 */
@Composable
private fun ShowFromTopOnFilterChange(
    filter: PersonFilter,
    listState: LazyListState,
) {
    val shown = remember { arrayOf(filter) }
    // Before the next layout, which would otherwise place the rows by the kept row.
    SideEffect {
        if (shown[0] != filter) {
            shown[0] = filter
            listState.requestScrollToItem(0)
        }
    }
}

/**
 * The toolbar (iOS `toolbarContent`, ViewsListDetailView.swift:900-953): back, Compact's title, then Share (or
 * Manage) and More in the style's ink (Native's accent, Tint's list ink, the others' text; Soft sits each on a white
 * circle, Native groups them on one); in edit mode, Done.
 */
@Composable
private fun TopBar(
    content: ListDetailContent,
    isReordering: Boolean,
    currencyCode: String,
    alertsMuted: Boolean,
    actions: ListDetailActions,
    bills: ListBills,
    onSetBudget: () -> Unit,
    onRename: () -> Unit,
    onClearCollected: () -> Unit,
    onClearAssignments: () -> Unit,
    onShareOut: () -> Unit,
    onOpenEvent: () -> Unit,
    onOpenSchedule: () -> Unit,
    onOpenLook: () -> Unit,
    initialMenuOpen: Boolean,
    initialSortMenuOpen: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val style = tokens.style
    val tint =
        when (style) {
            ClearlistStyle.NATIVE -> colors.accent
            ClearlistStyle.TINT -> tokens.listColors(content.list.accentColorHex).ink
            else -> colors.text
        }
    Row(Modifier.fillMaxWidth().height(TOOLBAR_HEIGHT).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassButton(
            Modifier,
            label = stringResource(R.string.list_back),
            onClick = actions.onBack,
        ) {
            Image(
                painterResource(R.drawable.ic_list_back),
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                colorFilter = ColorFilter.tint(colors.text),
            )
        }
        // The bar's middle, where Compact sets the title (iOS's principal item, between the buttons).
        Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            if (style == ClearlistStyle.COMPACT) {
                BasicText(
                    content.list.name,
                    style = appText(18f, colors.text, FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (style == ClearlistStyle.SOFT) 8.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isReordering) {
                BasicText(
                    stringResource(R.string.list_done),
                    Modifier
                        .clickable(role = Role.Button) { actions.setReordering(false) }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    style = appText(17f, tint, FontWeight.SemiBold),
                )
            } else {
                // V2's "Add from Photo or File" on this list; nothing with V2 off.
                if (!content.isReadOnly && !content.list.isTemplate) SmartCapture(CaptureOrigin.of(content.list))
                // "Kept for later" is never offered for sharing (§19.7).
                val kept = LocalListSmart.current?.extras?.isKept(content.list) == true
                val share = actions.onShare?.takeIf { !content.list.isTemplate && !kept }
                val shareLabel = stringResource(if (content.list.isSharedRemotely) R.string.list_manage_share else R.string.list_share)
                val shareSymbol = if (content.list.isSharedRemotely) "person.2" else "square.and.arrow.up"
                val more: @Composable () -> Unit = {
                    MoreMenu(
                        content,
                        tint,
                        currencyCode,
                        alertsMuted,
                        actions,
                        bills,
                        onSetBudget,
                        onRename,
                        onClearCollected,
                        onClearAssignments,
                        onShareOut,
                        onOpenEvent,
                        onOpenSchedule,
                        onOpenLook,
                        initialMenuOpen,
                        initialSortMenuOpen,
                    )
                }
                if (style == ClearlistStyle.NATIVE) {
                    // iOS 26 groups Native's toolbar buttons on one glass capsule; 4 apart, each has 48 dp to touch
                    // (Compose reaches 2 dp past a 44 dp button, docs/ACCESSIBILITY.md).
                    Row(Modifier.glass(RoundedCornerShape(50)), horizontalArrangement = Arrangement.spacedBy(TOOLBAR_GAP)) {
                        share?.let { ToolbarIcon(shareSymbol, shareLabel, tint, onClick = it) }
                        more()
                    }
                } else {
                    share?.let { ToolbarIcon(shareSymbol, shareLabel, tint, circled = style == ClearlistStyle.SOFT, onClick = it) }
                    more()
                }
            }
        }
    }
}

/**
 * More (iOS `moreMenu`, ViewsListDetailView.swift:1183-1346): Sort By and Reorder Items, Rename, Icon & Colour, Import
 * Recipe, Scan Receipt (a grocery list) and Set or Edit Budget (not on a view-only copy), Schedule & Reminders ("On" under
 * it once set) and Add Event Details or Event Details (not on a template or a view-only copy), Share Out Items… (off with
 * nothing left to get) and Take Turns (once two people have items), Save Copy as Template (not on a template), and
 * on a shared list (a viewer's and a revoked copy's too) Activity and Mute or Unmute Alerts; then, last and on their own,
 * Clear Collected and Clear Who's Getting What (once anything is someone's).
 */
@Composable
private fun MoreMenu(
    content: ListDetailContent,
    tint: Color,
    currencyCode: String,
    alertsMuted: Boolean,
    actions: ListDetailActions,
    bills: ListBills,
    onSetBudget: () -> Unit,
    onRename: () -> Unit,
    onClearCollected: () -> Unit,
    onClearAssignments: () -> Unit,
    onShareOut: () -> Unit,
    onOpenEvent: () -> Unit,
    onOpenSchedule: () -> Unit,
    onOpenLook: () -> Unit,
    initialMenuOpen: Boolean,
    initialSortMenuOpen: Boolean,
) {
    var open by remember { mutableStateOf(initialMenuOpen) }
    var sorting by remember { mutableStateOf(initialSortMenuOpen) }
    // Where in "Details" the menu is: null outside it.
    var detailPage by remember { mutableStateOf<DetailPage?>(null) }
    val currency = CurrencyFormat.symbolName(currencyCode)
    // "Details" (V2 A12): offered once an item has details of its own.
    val smart = LocalListSmart.current?.takeIf { content.items.any { !it.factsJson.isNullOrEmpty() } }
    val detailsTitle = stringResource(R.string.menu_details)
    val detailMenu =
        if (smart != null && detailPage != null) {
            detailEntries(smart, content, currencyCode, detailPage ?: DetailPage.Top) { detailPage = it }
        } else {
            null
        }
    val sortTitle = stringResource(R.string.menu_sort_by)
    val reminders =
        LocalListSmart.current?.editReminders.takeIf { !content.list.isTemplate && content.items.any { !it.factsJson.isNullOrEmpty() } }
    val remindersLabel = stringResource(R.string.menu_date_reminders)
    val purpose = LocalListSmart.current?.takeIf { it.extras.offersPurpose(content.list) }?.editPurpose
    val purposeLabel = stringResource(R.string.purpose_menu)
    val entries =
        if (detailMenu != null) {
            detailMenu.entries
        } else if (sorting) {
            listOf(MenuEntry(sortTitle, "chevron.up") { sorting = false }) +
                ItemSortOrder.entries.map { order ->
                    MenuEntry(order.label, null, checked = order == content.sortOrder, divided = order == ItemSortOrder.entries.first()) {
                        actions.setSortOrder(order)
                    }
                }
        } else {
            buildList {
                add(MenuEntry(sortTitle, "arrow.up.arrow.down", subtitle = content.sortOrder.label) { sorting = true })
                if (smart != null) {
                    add(MenuEntry(detailsTitle, "list.bullet.rectangle", tag = "list-details") { detailPage = DetailPage.Top })
                }
                if (content.offersReorder) {
                    add(
                        MenuEntry(stringResource(R.string.menu_reorder), "arrow.up.arrow.down.circle") {
                            actions.setReordering(true)
                        },
                    )
                }
                // Rename, Icon & Colour, Import Recipe, Scan Receipt and the budget, one section, not on a view-only copy.
                val lookStart = size
                if (!content.isReadOnly) {
                    if (actions.renameList != null) {
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_rename_list),
                                "pencil",
                                divided = true,
                                tag = "list-rename",
                                onClick = onRename,
                            ),
                        )
                    }
                    if (actions.setListKind != null && actions.setListColour != null) {
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_icon_colour),
                                ListIcon.symbol(content.list.emoji, content.list.listType),
                                divided = size == lookStart,
                                onClick = onOpenLook,
                            ),
                        )
                    }
                    actions.onImportRecipe?.let { open ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_import_recipe),
                                "fork.knife",
                                divided = size == lookStart,
                                onClick = open,
                            ),
                        )
                    }
                    actions.onScanReceipt?.takeIf { content.offersScanReceipt }?.let { open ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_scan_receipt),
                                "doc.text.viewfinder",
                                divided = size == lookStart,
                                onClick = open,
                            ),
                        )
                    }
                }
                if (content.offersBudget) {
                    val title = stringResource(if (content.list.budget == null) R.string.menu_set_budget else R.string.menu_edit_budget)
                    add(MenuEntry(title, currency, divided = size == lookStart, onClick = onSetBudget))
                }
                // V2: spending is reached from the list it is about (ViewsListDetailView.swift:1301-1307).
                actions.onViewInsights?.takeIf { content.list.listType == ListType.GROCERY && !content.list.isTemplate }?.let { open ->
                    add(
                        MenuEntry(
                            stringResource(R.string.menu_view_insights),
                            "chart.bar",
                            divided = true,
                            tag = "list-insights",
                            onClick = open,
                        ),
                    )
                }
                actions.onAsk?.takeIf { !content.list.isTemplate }?.let { ask ->
                    add(
                        MenuEntry(
                            stringResource(R.string.ask_about_this),
                            "bubble.left.and.text.bubble.right",
                            divided = true,
                            tag = "list-ask",
                            onClick = ask,
                        ),
                    )
                }
                // Scan Bill and Bills (n), one section (iOS :1204-1219; templates have none).
                val scanBill = actions.onScanBill?.takeIf { bills.offersScan }
                val addExpense = actions.onAddExpense?.takeIf { bills.offersExpense }
                val openBills = actions.onOpenBills?.takeIf { bills.count > 0 }
                val openBalances = actions.onOpenBalances?.takeIf { bills.count > 0 || bills.hasSettlements }
                if ((scanBill != null || addExpense != null || openBills != null || openBalances != null) && !content.list.isTemplate) {
                    var first = true
                    scanBill?.let { run ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_scan_bill),
                                "person.2.crop.square.stack",
                                divided = true,
                                tag = "list-scan-bill",
                                onClick = run,
                            ),
                        )
                        first = false
                    }
                    addExpense?.let { run ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_add_expense),
                                "plus.circle",
                                divided = first,
                                tag = "list-add-expense",
                                onClick = run,
                            ),
                        )
                        first = false
                    }
                    openBills?.let { run ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_bills, bills.count),
                                "list.bullet.rectangle",
                                divided = first,
                                tag = "list-bills",
                                onClick = run,
                            ),
                        )
                        first = false
                    }
                    openBalances?.let { run ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_balances),
                                "arrow.left.arrow.right",
                                divided = first,
                                tag = "list-balances",
                                onClick = run,
                            ),
                        )
                    }
                }
                // Schedule & Reminders and the event, one section.
                if (content.offersSchedule) {
                    val on = if (content.hasSchedule) stringResource(R.string.menu_schedule_on) else null
                    add(
                        MenuEntry(
                            stringResource(R.string.menu_schedule),
                            "bell.badge",
                            divided = true,
                            subtitle = on,
                            onClick = onOpenSchedule,
                        ),
                    )
                }
                // Each person's own, so someone who can only view may set them.
                reminders?.let { add(MenuEntry(remindersLabel, "calendar.badge.clock", divided = true, onClick = it)) }
                if (purpose != null) {
                    add(MenuEntry(purposeLabel, "tag", divided = true, onClick = purpose))
                }
                if (content.offersEventDetails) {
                    val title = stringResource(if (content.hasEventDetails) R.string.menu_event else R.string.menu_add_event)
                    add(MenuEntry(title, "calendar", divided = !content.offersSchedule, onClick = onOpenEvent))
                }
                // Who's getting what: Share Out and Take Turns, one section (its Clear is with the clears, last).
                if (content.offersShareOut) {
                    add(
                        MenuEntry(
                            stringResource(R.string.menu_share_out),
                            "person.2.badge.gearshape",
                            divided = true,
                            enabled = content.sharesOut,
                            onClick = onShareOut,
                        ),
                    )
                }
                if (content.takeTurnsPlan != null) {
                    add(MenuEntry(stringResource(R.string.menu_take_turns), "arrow.triangle.2.circlepath", onClick = actions.takeTurns))
                }
                // "Make This a Trip" and "Add to Trip…" (ViewsListDetailView.swift:1278-1291, `tripActionsShown`, `addToTripShown`).
                val list = content.list
                val makeTrip = actions.onMakeTrip
                if (makeTrip != null &&
                    !content.isReadOnly &&
                    !list.isTemplate &&
                    !list.isArchived &&
                    !list.isPermanent &&
                    list.recurrence == RecurrenceFrequency.OFF &&
                    list.canShapeTree &&
                    !list.isTripNode &&
                    // The server refuses a trip in a folder it shares (D46).
                    !(list.isGrouped && list.isSharedRemotely)
                ) {
                    add(
                        MenuEntry(
                            stringResource(R.string.list_make_trip),
                            "signpost.right.and.left",
                            divided = true,
                            tag = "list-make-trip",
                            onClick = makeTrip,
                        ),
                    )
                    actions.onAddToTrip?.takeIf { !list.isSharedRemotely }?.let { open ->
                        add(MenuEntry(stringResource(R.string.list_add_to_trip), "suitcase", tag = "list-add-to-trip", onClick = open))
                    }
                }
                // A list with items saves a copy; a template starts a list from its banner's Start List, in plain sight.
                val sectionStart = size
                val saveCopy = actions.onSaveCopyAsTemplate
                if (!content.list.isTemplate && saveCopy != null && !content.isEmpty) {
                    add(MenuEntry(stringResource(R.string.menu_save_as_template), "doc.on.doc", divided = true, onClick = saveCopy))
                }
                // The same section on a shared list: its feed, and this member's alerts.
                if (content.list.isSharedRemotely) {
                    actions.onOpenActivity?.let { open ->
                        add(
                            MenuEntry(
                                stringResource(R.string.menu_activity),
                                "clock.arrow.circlepath",
                                divided = size == sectionStart,
                                onClick = open,
                            ),
                        )
                    }
                    // Removed items are kept for 30 days and restorable (docs/groups/DESIGN.md D18); the rules are the owner's to set.
                    actions.onOpenHistory?.let { open ->
                        add(MenuEntry(stringResource(GroupsR.string.history_title), "arrow.uturn.backward.circle", onClick = open))
                    }
                    actions.onOpenRules?.let { open ->
                        add(MenuEntry(stringResource(GroupsR.string.rules_title), "slider.horizontal.3", onClick = open))
                    }
                    actions.setAlertsMuted?.let { setMuted ->
                        add(
                            MenuEntry(
                                stringResource(if (alertsMuted) R.string.menu_unmute_alerts else R.string.menu_mute_alerts),
                                if (alertsMuted) "bell" else "bell.slash",
                                divided = size == sectionStart,
                            ) { setMuted(!alertsMuted) },
                        )
                    }
                }
                // The clears, last and on their own (ViewsListDetailView.swift:1325-1340): each asks first.
                val clearsStart = size
                if (content.offersClearCollected) {
                    add(
                        MenuEntry(
                            stringResource(R.string.menu_clear_collected, content.collectedCount),
                            "checkmark.circle.badge.xmark",
                            divided = true,
                            destructive = true,
                            onClick = onClearCollected,
                        ),
                    )
                }
                if (content.offersClearAssignments) {
                    add(
                        MenuEntry(
                            stringResource(R.string.menu_clear_assignments),
                            "person.crop.circle.badge.xmark",
                            divided = size == clearsStart,
                            destructive = true,
                            onClick = onClearAssignments,
                        ),
                    )
                }
            }
        }
    Box {
        ToolbarIcon("ellipsis", stringResource(R.string.list_more), tint, circled = ClearlistTheme.style == ClearlistStyle.SOFT) {
            open =
                true
        }
        ContextMenu(
            open,
            onDismiss = {
                open = false
                sorting = false
                detailPage = null
            },
            entries = entries,
            closesOnPick = { entry ->
                entry.title != sortTitle && entry.tag != "list-details" && detailMenu?.stays?.contains(entry) != true
            },
        )
    }
}

/** A page of the "Details" menu (iOS `ListDetailsMenu`'s submenus). */
private sealed interface DetailPage {
    data object Top : DetailPage

    data object Rows : DetailPage

    data object Sort : DetailPage

    data object Filter : DetailPage

    data class Values(
        val by: String,
    ) : DetailPage
}

/** [entries] to show, and those of them that open another page rather than close the menu. */
private class DetailMenu(
    val entries: List<MenuEntry>,
    val stays: Set<MenuEntry>,
)

@Composable
private fun detailEntries(
    smart: ListSmartEntry,
    content: ListDetailContent,
    currencyCode: String,
    page: DetailPage,
    goTo: (DetailPage?) -> Unit,
): DetailMenu {
    val list = content.list.id
    val priceName = stringResource(R.string.rows_price_name)
    val rows = smart.detailRows(list)
    val choice = smart.detailChoice(list)
    val filter = smart.detailFilter(list)
    val names = smart.extras.detailNames(content.items, priceName, currencyCode)
    val keys =
        listOf(
            ListDetails.STATUS to stringResource(R.string.detail_by_status),
            ListDetails.DATE to stringResource(R.string.detail_by_date),
        ) + names.map { ListDetails.FIELD + it to it }
    val stays = mutableSetOf<MenuEntry>()

    fun opens(
        title: String,
        to: DetailPage?,
        symbol: String? = null,
        subtitle: String? = null,
    ) = MenuEntry(title, symbol, subtitle = subtitle) { goTo(to) }.also(stays::add)

    val entries =
        when (page) {
            DetailPage.Top ->
                buildList {
                    add(opens(stringResource(R.string.menu_details), null, "chevron.up"))
                    add(opens(stringResource(R.string.menu_show_on_rows), DetailPage.Rows))
                    val order = keys.firstOrNull { it.first == choice.sort }?.second ?: stringResource(R.string.sort_list_order)
                    add(opens(stringResource(R.string.menu_sort_by_detail), DetailPage.Sort, subtitle = order))
                    if (choice.sort != null) {
                        add(
                            MenuEntry(stringResource(R.string.sort_reverse), null, checked = choice.descending) {
                                smart.sortByDetail(list, choice.sort, !choice.descending)
                                goTo(null)
                            },
                        )
                    }
                    add(opens(stringResource(R.string.menu_filter), DetailPage.Filter))
                    if (rows.isNotEmpty() || choice.sort != null || choice.descending || filter != null) {
                        add(
                            MenuEntry(stringResource(R.string.details_show_usual), null, divided = true, tag = "list-details-reset") {
                                smart.showAsUsual(list)
                                goTo(null)
                            },
                        )
                    }
                }
            DetailPage.Rows -> {
                val chosen = rows.map(ItemFacts::plain)
                listOf(opens(stringResource(R.string.menu_show_on_rows), DetailPage.Top, "chevron.up")) +
                    names.mapIndexed { index, name ->
                        MenuEntry(name, null, checked = ItemFacts.plain(name) in chosen, divided = index == 0) {
                            smart.toggleDetailRow(list, name)
                            goTo(null)
                        }
                    }
            }
            DetailPage.Sort -> {
                val order = listOf<Pair<String?, String>>(null to stringResource(R.string.sort_list_order)) + keys
                listOf(opens(stringResource(R.string.menu_sort_by_detail), DetailPage.Top, "chevron.up")) +
                    order.mapIndexed { index, (key, words) ->
                        MenuEntry(words, null, checked = key == choice.sort, divided = index == 0) {
                            smart.sortByDetail(list, key, choice.descending)
                            goTo(null)
                        }
                    }
            }
            DetailPage.Filter ->
                listOf(opens(stringResource(R.string.menu_filter), DetailPage.Top, "chevron.up")) +
                    keys.map { (key, words) -> opens(words, DetailPage.Values(key)) }
            is DetailPage.Values -> {
                val facts = content.items.map { smart.extras.compared(it, priceName, currencyCode) }
                val today = today()
                val locale = LocalConfiguration.current.locales[0]
                val values =
                    ListDetails.values(facts, page.by, today).map { one ->
                        val words =
                            when (val value = one.value) {
                                is ListDetails.Value.Status -> stringResource(detailStatus(value.status))
                                ListDetails.Value.NoDate -> stringResource(R.string.detail_no_date)
                                ListDetails.Value.ComingUp -> stringResource(R.string.detail_coming_up)
                                ListDetails.Value.Passed -> stringResource(R.string.detail_passed)
                                is ListDetails.Value.Field -> detailValue(value.field, locale)
                            }
                        val asked = ListDetailFilter(page.by, one.key)
                        MenuEntry(words, null, checked = filter == asked) {
                            smart.setDetailFilter(list, asked.takeIf { filter != asked })
                            goTo(null)
                        }
                    }
                val heading = keys.firstOrNull { it.first == page.by }?.second.orEmpty()
                listOf(opens(heading, DetailPage.Filter, "chevron.up")) + values
            }
        }
    return DetailMenu(entries, stays)
}

/** Between toolbar buttons drawn 44 dp, as iOS draws them: each then has Android's 48 dp to touch. */
private val TOOLBAR_GAP = 4.dp

/** A toolbar icon, 44 × 44 (Soft: on a white circle). */
@Composable
private fun ToolbarIcon(
    symbol: String,
    label: String,
    tint: Color,
    circled: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .then(if (circled) Modifier.background(ClearlistTheme.colors.surface, CircleShape) else Modifier)
            .clip(CircleShape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        // UIKit's toolbar glyphs are a size up from body text and heavier than Material's weight 400.
        Symbol(symbol, if (symbol == "ellipsis") 22f else 19f, tint, scales = false)
    }
}

/** The back button: iOS 26's glass circle. */
@Composable
private fun GlassButton(
    modifier: Modifier,
    label: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .size(44.dp)
            .glass(CircleShape)
            .clip(CircleShape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * More ▸ Rename (iOS `showRename`, F3 §3): "Rename List" with the name in a "List name" field, Save and Cancel, as the
 * long press on Lists has it (ViewsHomeView.swift:546-556); on a template, "Rename Template" and "Template name"
 * (ViewsListDetailView.swift:527-528). Return saves too.
 */
@Composable
private fun RenameListAlert(
    current: String,
    isTemplate: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(current) }
    val save = {
        onSave(name)
        onDismiss()
    }
    val heading = stringResource(if (isTemplate) R.string.rename_template_alert_title else R.string.rename_alert_title)
    val prompt = stringResource(if (isTemplate) R.string.rename_template_alert_field else R.string.rename_alert_field)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            OutlinedTextField(
                name,
                { name = it },
                placeholder = { Text(prompt) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.testTag(RENAME_LIST_FIELD_TAG),
            )
        },
        confirmButton = { TextButton(save) { Text(stringResource(R.string.rename_alert_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The "List name" field of More ▸ Rename. */
internal const val RENAME_LIST_FIELD_TAG: String = "list-rename-name"

/** A new list's add bar asks for the keyboard once its screen's push has settled (iOS `AddItemPanel`'s 450 ms). */
private const val FRESH_FOCUS_DELAY_MILLIS = 450L

/** A widget link's request waits for the screen's entrance to settle, as iOS's does (500 ms). */
private const val OPEN_ACTION_DELAY_MILLIS = 500L

/**
 * "Set Budget" (ViewsListDetailView.swift:496-517): the amount (iOS's decimal pad), Save, Remove Budget when there is
 * one, Cancel.
 */
@Composable
private fun BudgetAlert(
    initial: String,
    hasBudget: Boolean,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var amount by rememberSaveable { mutableStateOf(initial) }
    val red = ClearlistTheme.tokens.system.red
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.budget_alert_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.budget_alert_message))
                OutlinedTextField(
                    amount,
                    { amount = it },
                    placeholder = { Text(stringResource(R.string.budget_alert_field)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        },
        confirmButton = {
            TextButton({
                onSave(amount)
                onDismiss()
            }) { Text(stringResource(R.string.budget_alert_save)) }
        },
        dismissButton = {
            Row {
                if (hasBudget) {
                    TextButton({
                        onRemove()
                        onDismiss()
                    }) { Text(stringResource(R.string.budget_alert_remove), color = red) }
                }
                TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** "Clear Collected Items?" → "Clear 3 Collected" (ViewsListDetailView.swift:614-626), saying whether it's for everyone on the list. */
@Composable
private fun ClearCollectedAlert(
    count: Int,
    isShared: Boolean,
    isProject: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val red = ClearlistTheme.tokens.system.red
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.clear_collected_title)) },
        text = {
            val message = stringResource(if (isShared) R.string.clear_collected_shared else R.string.clear_collected_personal)
            val project = stringResource(R.string.project_clear_collected)
            Text(if (isProject) "$message $project" else message)
        },
        confirmButton = {
            TextButton({
                onConfirm()
                onDismiss()
            }) { Text(stringResource(R.string.clear_collected_confirm, count), color = red) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private val TOOLBAR_HEIGHT = 52.dp

/**
 * The pages the group features open over the list (docs/groups/DESIGN.md §5.3 7-9): the review of waiting ticks, "Done and removed",
 * and List Rules. Each is a full page over the list, closed by its Done.
 */
@Composable
private fun GroupSheets(
    viewModel: ListDetailViewModel,
    state: ListDetailState,
    content: ListDetailContent,
    history: Boolean,
    rules: Boolean,
    review: Boolean,
    closeHistory: () -> Unit,
    closeRules: () -> Unit,
    closeReview: () -> Unit,
) {
    if (review) {
        val me = state.itemRules.actor
        val waiting =
            content.items.filter { it.isTickPending }.map {
                PendingTickRowState(it.id, it.name, it.emoji, it.tickPendingName, isMine = ItemRules.canWithdraw(it, me))
            }
        PendingTicksSheet(
            waiting,
            canReview = ItemRules.canReview(me),
            onApprove = { viewModel.reviewTicks(listOf(it), ReviewAction.CONFIRM) },
            onReject = { viewModel.reviewTicks(listOf(it), ReviewAction.REJECT) },
            onWithdraw = { viewModel.reviewTicks(listOf(it), ReviewAction.WITHDRAW) },
            onApproveAll = { viewModel.reviewTicks(waiting.map { it.id }, ReviewAction.CONFIRM) },
            onDone = closeReview,
        )
    }
    if (history) {
        val shown by viewModel.history.collectAsStateWithLifecycle()
        shown?.let {
            HistoryPage(
                it,
                onDone = {
                    viewModel.closeHistory()
                    closeHistory()
                },
                onRestore = viewModel::restoreFromHistory,
                onEmpty = viewModel::emptyHistory,
            )
        }
    }
    if (rules) {
        val list = content.list
        ListRulesPage(
            ListRulesState(
                name = list.name,
                rules = list.rules,
                canEdit = list.shareRole == ShareRole.OWNER,
                ownerName = content.participants.firstOrNull { it.id.equals(list.shareOwnerId, ignoreCase = true) }?.name,
                followGroup = list.rulesFollowGroup.takeIf { list.isGrouped },
            ),
            onDone = closeRules,
            onPreset = { preset -> preset.rules?.let(viewModel::setRules) },
            onToggle = { toggle, on -> viewModel.setRules(toggle.set(list.rules, on)) },
            onCustomise = { viewModel.setRules(list.rules) },
            onReset = { viewModel.setRules(null) },
        )
    }
}

/** Null while the list is as usual, so nothing is worked out for it. */
@Composable
private fun detailOrder(
    content: ListDetailContent,
    currencyCode: String,
): DetailOrder? {
    val smart = LocalListSmart.current ?: return null
    val choice = smart.detailChoice(content.list.id)
    val filter = smart.detailFilter(content.list.id)
    if (choice.sort == null && filter == null) return null
    val priceName = stringResource(R.string.rows_price_name)
    val today = today()
    return remember(content, choice.sort, choice.descending, filter, priceName, currencyCode, today) {
        DetailOrder({ smart.extras.compared(it, priceName, currencyCode) }, choice, filter, today)
    }
}

@Composable
private fun today(): Int {
    val date = LocalNow.current().atZone(ZoneId.systemDefault()).toLocalDate()
    return date.toEpochDay().toInt()
}
