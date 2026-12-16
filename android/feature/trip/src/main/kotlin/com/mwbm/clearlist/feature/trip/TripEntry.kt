package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.feature.itemdetail.ItemDetailSheet
import com.mwbm.clearlist.feature.itemdetail.itemDetailViewModel
import com.mwbm.clearlist.feature.listdetail.BillListName
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import com.mwbm.clearlist.feature.sharing.ActivityFeedSheet
import com.mwbm.clearlist.feature.sharing.ShareListSheet
import com.mwbm.clearlist.feature.sharing.TripAiViewModel
import com.mwbm.clearlist.feature.sharing.shareListViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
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
) {
    val model = hiltViewModel<TripViewModel, TripViewModel.Factory>(key = "trip/$rootId") { it.create(rootId) }
    val state by model.state.collectAsStateWithLifecycle()
    val aiModel = hiltViewModel<TripAiViewModel>(key = "trip-ai/$rootId")
    val aiState by aiModel.state.collectAsStateWithLifecycle()
    SideEffect {
        aiModel.snapshot = if (state.root?.isSharedRemotely == false) state.aiSnapshot() else null
        aiModel.afterChange = model::applyAiResult
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(aiModel, state.root != null, lifecycle) {
        if (state.root != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    aiModel.call(rootId.toString(), "state")
                    delay(15_000)
                }
            }
        }
    }
    DisposableEffect(model, readOnly) {
        model.shown(readOnly)
        onDispose { model.hidden() }
    }
    val actions = remember(model) { model.actions() }
    val bills by model.bills.collectAsStateWithLifecycle()
    val alertsMuted by model.alertsMuted.collectAsStateWithLifecycle()
    val muteResult by model.muteResult.collectAsStateWithLifecycle()
    val openTripDay by model.openTripDay.collectAsStateWithLifecycle()
    CompositionLocalProvider(
        LocalTripAi provides TripAiUi(aiState, aiModel, state),
        LocalLeavePrompt provides { upcoming -> LeavePromptHost(upcoming) },
    ) {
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
    )
