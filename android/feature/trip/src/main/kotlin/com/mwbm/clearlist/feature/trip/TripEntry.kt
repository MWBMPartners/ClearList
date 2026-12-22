package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.inbox.InboxBookingAnswering
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.feature.itemdetail.ItemDetailSheet
import com.mwbm.clearlist.feature.itemdetail.itemDetailViewModel
import com.mwbm.clearlist.feature.listdetail.BillListName
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import com.mwbm.clearlist.feature.sharing.ActivityFeedSheet
import com.mwbm.clearlist.feature.sharing.ShareListSheet
import com.mwbm.clearlist.feature.sharing.shareListViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

/** What opening a list should show (iOS `HomeView.openListColumn`, ViewsHomeView.swift:243-252). */
public sealed interface OpenedList {
    public data object Loading : OpenedList

    /** A plain list: its own screen. */
    public data object Plain : OpenedList

    /** A trip or one of its stops: the trip's screens, on the trip's root. */
    public data class Trip(
        val rootId: UUID,
    ) : OpenedList
}

/** Tells a list's screen from a trip's (`isTripNode`). */
@HiltViewModel
public class OpenedListViewModel
    @Inject
    constructor(
        private val store: ListStore,
        auth: AuthClient,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope

        public fun opened(id: UUID): Flow<OpenedList> =
            store.observeList(id, scope).map { list ->
                when {
                    list == null -> OpenedList.Plain
                    list.isTripNode -> OpenedList.Trip(list.treeRootId)
                    else -> OpenedList.Plain
                }
            }
    }

/**
 * Shows [trip] for a trip or a stop and [list] for any other list (iOS `list.isTripNode ? TripRootView(rootID: list.treeRootID) :
 * ListDetailView(list:)`), following the list as it changes: Make This a Trip turns its screen into the trip's, Turn Back into a
 * List the other way.
 */
@Composable
public fun ListOrTrip(
    listId: UUID,
    trip: @Composable (rootId: UUID) -> Unit,
    list: @Composable () -> Unit,
) {
    val model = hiltViewModel<OpenedListViewModel>()
    val opened by remember(listId) { model.opened(listId) }.collectAsStateWithLifecycle(OpenedList.Loading)
    when (val shown = opened) {
        OpenedList.Loading -> Unit
        OpenedList.Plain -> list()
        is OpenedList.Trip -> androidx.compose.runtime.key(shown.rootId) { trip(shown.rootId) }
    }
}

/**
 * A trip's screens on [rootId] (iOS `TripRootView`): the overview or agenda, days and sheets over the trip's view model. [readOnly] is an
 * archived trip's: nothing to change.
 */
@Composable
public fun TripRoot(
    rootId: UUID,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    /** More ▸ Scan Bill (iOS `ReceiptScannerView(targetList:, purpose: .bill)`): the scanner onto a list; [onBillSaved] gets the bill. */
    billScanner: @Composable (listId: UUID, shared: Boolean, onBillSaved: (UUID) -> Unit, onDismiss: () -> Unit) -> Unit =
        { _, _, _, _ -> },
    /** More ▸ Bills (n) (iOS `BillsListView(scope: .trip(node:, scope:))`): the bills of [lists], new ones onto [listId]. */
    billsSheet: @Composable (listId: UUID, shared: Boolean, lists: List<BillListName>, onDismiss: () -> Unit) -> Unit =
        { _, _, _, _ -> },
    /** A bill's claim screen (iOS `BillClaimView(ref:)`). */
    billSheet: @Composable (billId: UUID, listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _, _ -> },
    /** More ▸ Balances (iOS `BalancesView(scope: .trip(rootID:), focus:)`): the whole trip; [focus] is a tapped alert's payment. */
    balancesSheet: (@Composable (rootId: UUID, shared: Boolean, focus: UUID?, onDismiss: () -> Unit) -> Unit)? = null,
    /** More ▸ Add Expense (iOS `QuickExpenseSheet(list: node)`): the expense goes on the trip's root. */
    expenseSheet: (@Composable (listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    /** The route a tapped payment alert takes over the trip's lists (iOS `routeListIDs`). */
    settlementRoute: @Composable (listIds: List<UUID>, onOpen: (focus: UUID) -> Unit) -> Unit = { _, _ -> },
    /** The V2 shell is on: the trip hub and its sheets (V2 P7). */
    v2: Boolean = false,
    /** A checklist of the trip, opened from the hub. */
    checklist: @Composable (listId: UUID, onBack: () -> Unit) -> Unit = { _, _ -> },
    /** "Open the Copy" after copying a trip. */
    onOpenCopy: (UUID) -> Unit = {},
) {
    val model = hiltViewModel<TripViewModel, TripViewModel.Factory>(key = "trip/$rootId") { it.create(rootId) }
    val state by model.state.collectAsStateWithLifecycle()
    DisposableEffect(model, readOnly) {
        model.shown(readOnly)
        onDispose { model.hidden() }
    }
    val actions = remember(model) { model.actions() }
    val bills by model.bills.collectAsStateWithLifecycle()
    val alertsMuted by model.alertsMuted.collectAsStateWithLifecycle()
    val muteResult by model.muteResult.collectAsStateWithLifecycle()
    val openTripDay by model.openTripDay.collectAsStateWithLifecycle()
    val hub = if (v2) hubState(rootId) else null
    CompositionLocalProvider(LocalLeavePrompt provides { upcoming -> LeavePromptHost(upcoming) }) {
        TripScreen(
            state,
            actions,
            onBack,
            modifier,
            openTripDay = openTripDay,
            onOpenTripDayTaken = model::consumeOpenTripDay,
            billsUi = TripBillsUi(bills, alertsMuted, muteResult),
            billSlots = TripBillSlots(billScanner, billsSheet, billSheet, balancesSheet, expenseSheet, settlementRoute),
            requestedBills = model.requestedBill,
            hub = hub,
            checklist = checklist,
            onOpenCopy = onOpenCopy,
            itemDetail = { listId, itemId, readOnly, onDismiss ->
                ItemDetailSheet(
                    itemDetailViewModel(listId, itemId),
                    onDismiss,
                    forceReadOnly = readOnly,
                    planPlacePicker = { query, onPicked, onBackFromPicker ->
                        PlaceSearchPage(
                            state.placeSearch,
                            initialQuery = query,
                            onQuery = { actions.placeQuery(it, null) },
                            onResolve = actions.resolvePlace,
                            onPicked = onPicked,
                            onBack = onBackFromPicker,
                            backLabel = stringResource(R.string.trip_cancel),
                        )
                    },
                )
            },
            shareSheet = { root, onDismiss, onLeave -> ShareListSheet(shareListViewModel(root), onDismiss, onLeave) },
            activitySheet = { entries, onDismiss -> ActivityFeedSheet(entries, onDismiss) },
            bookingImport = { root, onAdded, onDismiss -> BookingImportRoute(BookingImportTarget.Trip(root), onAdded, onDismiss) },
        )
    }
}

/**
 * The Booking Changes sheet for a new message the Smart Inbox read about a booking already on a trip (V2 G1): the same
 * sheet as from the plan. [onClosed] says whether anything was accepted.
 */
@Composable
public fun InboxBookingChangeSheet(
    request: InboxBookingRequest,
    answering: InboxBookingAnswering,
    onClosed: (acted: Boolean) -> Unit,
) {
    val hub = hubState(request.rootId)
    val root = hub.ui.facts?.root ?: return
    BookingChangeSheet(request.itemId, hub.ui, !root.isSharedViewer, hub.actions, request, answering, onClosed) {}
}

@Composable
private fun hubState(rootId: UUID): TripHubScreenState {
    val model = hiltViewModel<TripHubViewModel, TripHubViewModel.Factory>(key = "trip-hub/$rootId") { it.create(rootId) }
    val ui by model.state.collectAsStateWithLifecycle()
    return TripHubScreenState(ui, model.actions)
}

/**
 * Import Booking (iOS `BookingImportView`, M9b design §1.11) for [target]: from a trip's More menu, or the shell's shared
 * booking. A new model for each showing, so a closed import's text and review never come back; [onAdded] gets "Added 3 plans to
 * Spring tour" for the screen that presented it to show.
 */
@Composable
public fun BookingImportRoute(
    target: BookingImportTarget,
    onAdded: (String) -> Unit,
    onDismiss: () -> Unit,
    onKeepForLater: () -> Unit = onDismiss,
) {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val model = hiltViewModel<BookingImportViewModel, BookingImportViewModel.Factory>(key = "booking/$showing") { it.create(target) }
    BookingImportScreen(model, onAdded, onDismiss, onKeepForLater)
}

/** The view model's operations as the screens' [TripActions]. */
internal fun TripViewModel.actions(): TripActions =
    TripActions(
        toggleCheck = ::toggleCheck,
        toggleCrossOut = ::toggleCrossOut,
        delete = ::delete,
        moveToDay = ::moveToDay,
        setTime = ::setTime,
        planIdea = ::planIdea,
        moveToStop = ::moveToStop,
        shift = ::shift,
        reorder = ::reorder,
        drop = ::drop,
        addPlan = { stop, text, day, minute -> addPlan(stop, text, day, minute) },
        addStop = ::addStop,
        saveStop = ::saveStop,
        addStay = ::addStay,
        movePlansIntoFirstStop = ::movePlansIntoFirstStop,
        keepPlansInTrip = ::keepPlansInTrip,
        undoShrink = ::undoShrink,
        dismissUndo = ::dismissUndo,
        optimise = ::optimise,
        applyOptimised = ::applyOptimised,
        closeOptimise = ::closeOptimise,
        undoOptimise = ::undoOptimise,
        deleteStop = ::deleteStop,
        moveOut = ::moveOut,
        dismissAlert = ::dismissAlert,
        move = ::move,
        turnBack = ::turnBack,
        setShiftLater = ::setShiftLaterPlans,
        loadWeather = ::loadWeather,
        loadWeatherFor = ::loadWeatherFor,
        weatherHours = ::weatherHours,
        placeQuery = ::placeQuery,
        resolvePlace = ::resolvePlace,
        wantTravel = ::wantTravel,
        unwantTravel = ::unwantTravel,
        setTravelMode = ::setTravelMode,
        exportCalendar = ::exportCalendar,
        billsShown = ::billsShown,
        votesShown = ::votesShown,
        setVote = ::setVote,
        dismissBillPick = ::dismissBillPick,
        setAlertsMuted = ::setAlertsMuted,
        dismissMuteResult = ::dismissMuteResult,
        ai = TripAiActions(::aiBegin, ::aiEnd, ::aiPerform, aiSheetPorts()),
    )
