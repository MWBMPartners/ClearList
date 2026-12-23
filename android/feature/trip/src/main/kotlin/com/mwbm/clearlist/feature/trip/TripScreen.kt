package com.mwbm.clearlist.feature.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.MessageToast
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TripAiSheetRules
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripCopy
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripToday
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.feature.itemdetail.LocalPlanExtraRows
import com.mwbm.clearlist.feature.listdetail.BillListName
import com.mwbm.clearlist.feature.listdetail.BillPickBanner
import com.mwbm.clearlist.feature.listdetail.ListBills
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.util.UUID

/** Everything the trip's screens ask of their view model (iOS `TripPlanOps` and the sheets' saves). Defaults do nothing. */
internal class TripActions(
    val toggleCheck: (stop: UUID, item: UUID) -> Unit = { _, _ -> },
    val toggleCrossOut: (stop: UUID, item: UUID) -> Unit = { _, _ -> },
    val delete: (stop: UUID, item: UUID) -> Unit = { _, _ -> },
    val moveToDay: (stop: UUID, item: UUID, day: String?) -> Unit = { _, _, _ -> },
    /** F2 §4.1: a plan's start as a minute of its day; null clears it. */
    val setTime: (stop: UUID, item: UUID, minute: Int?) -> Unit = { _, _, _ -> },
    /** F2 §3.3: an idea suggestion's tap, the idea onto the day (at the typed minute, if any). */
    val planIdea: (stop: UUID, item: UUID, day: String, minute: Int?) -> Unit = { _, _, _, _ -> },
    val moveToStop: (from: UUID, item: UUID, to: UUID) -> Unit = { _, _, _ -> },
    val shift: (stop: UUID, item: UUID, delta: Int) -> Unit = { _, _, _ -> },
    val reorder: (stop: UUID, day: String, item: UUID, index: Int) -> Unit = { _, _, _, _ -> },
    val drop: (stop: UUID, payloads: List<String>, day: String?) -> Boolean = { _, _, _ -> false },
    val addPlan: (stop: UUID, text: String, day: String?, minute: Int?) -> Boolean = { _, _, _, _ -> false },
    val addStop: (parent: UUID, form: StopForm) -> Unit = { _, _ -> },
    val saveStop: (node: UUID, form: StopForm) -> Unit = { _, _ -> },
    /** F5 §3: Add Stay's check-in and check-out on a stop. */
    val addStay: (stop: UUID, form: StopForm) -> Unit = { _, _ -> },
    val movePlansIntoFirstStop: () -> Unit = {},
    val keepPlansInTrip: () -> Unit = {},
    val undoShrink: () -> Unit = {},
    val dismissUndo: () -> Unit = {},
    /** Optimise Day (M9a): open the sheet on a stop's day, "Use This Order", close it, and the toast's Undo. */
    val optimise: (stop: UUID, day: String) -> Unit = { _, _ -> },
    val applyOptimised: () -> Unit = {},
    val closeOptimise: () -> Unit = {},
    val undoOptimise: () -> Unit = {},
    val deleteStop: (UUID) -> Unit = {},
    val moveOut: (UUID) -> Unit = {},
    val dismissAlert: () -> Unit = {},
    val move: (stop: UUID, up: Boolean) -> Unit = { _, _ -> },
    val turnBack: (UUID) -> Unit = {},
    val setShiftLater: (Boolean) -> Unit = {},
    val loadWeather: suspend (UUID) -> Unit = {},
    val loadWeatherFor: suspend (WeatherRequest, Boolean) -> Unit = { _, _ -> },
    val weatherHours: suspend (WeatherRequest, String) -> List<WeatherHour>? = { _, _ -> null },
    /** Find a Place's text, and the point it looks near first (F7 §3: Add Stay's leg), or null. */
    val placeQuery: (String, TravelPoint?) -> Unit = { _, _ -> },
    val resolvePlace: suspend (com.mwbm.clearlist.core.data.PlaceSearch.Suggestion) -> Place? = { null },
    /** A gap row on screen asks for its travel time under its slot (`<from>|<to>`); leaving takes the request back (M6). */
    val wantTravel: (slot: String, request: com.mwbm.clearlist.core.featureslogic.TravelRequest) -> Unit = { _, _ -> },
    val unwantTravel: (slot: String, request: com.mwbm.clearlist.core.featureslogic.TravelRequest) -> Unit = { _, _ -> },
    val setTravelMode: (stop: UUID, item: UUID, mode: com.mwbm.clearlist.core.featureslogic.TravelMode) -> Unit = { _, _, _ -> },
    /** Export to Calendar / Export Day to Calendar (M9b §2): the file written, or nothing to export, or a failure. */
    val exportCalendar: suspend (TripCalendar.Scope) -> TripCalendarShare.Outcome = { TripCalendarShare.Outcome.Nothing },
    /** A node's screen appeared: its scope's bills are pulled (seams review S1). */
    val billsShown: (node: UUID) -> Unit = {},
    /** A stop's screen appeared: its votes are shown from the cache and pulled (M9c). */
    val votesShown: (stop: UUID) -> Unit = {},
    /** An Idea card's vote button: this account's vote on the plan, true to vote and false to take it back (M9c). */
    val setVote: (stop: UUID, item: UUID, voted: Boolean) -> Unit = { _, _, _ -> },
    /** The pick banner's close button. */
    val dismissBillPick: (bill: UUID) -> Unit = {},
    /** More ▸ Mute Alerts (true) or Unmute Alerts (false), whichever node it's asked on (seams review S2). */
    val setAlertsMuted: (Boolean) -> Unit = {},
    /** The mute toast went. */
    val dismissMuteResult: () -> Unit = {},
    /** AI suggestions (AI trips A2): polling while a trip screen shows, and the decisions on a draft. */
    val ai: TripAiActions = TripAiActions(),
)

/** What the trip's screens read of its bills and alerts beyond [TripState] (seams review S1, S2). */
internal data class TripBillsUi(
    val bills: TripBillsState = TripBillsState(),
    val alertsMuted: Boolean = false,
    val muteResult: TripMuteResult? = null,
)

/** The bill screens, as the app supplies them (iOS `BillSheets`): the scanner onto a list, the bills over a trip's scope, a bill's claim. */
internal class TripBillSlots(
    val scanner: @Composable (listId: UUID, shared: Boolean, onBillSaved: (UUID) -> Unit, onDismiss: () -> Unit) -> Unit =
        { _, _, _, _ -> },
    val bills: @Composable (listId: UUID, shared: Boolean, lists: List<BillListName>, onDismiss: () -> Unit) -> Unit = { _, _, _, _ -> },
    val bill: @Composable (billId: UUID, listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _, _ -> },
    /** More ▸ Balances: always the whole trip, from its root (iOS `BalancesView(scope: .trip(rootID:), focus:)`). */
    val balances: (@Composable (rootId: UUID, shared: Boolean, focus: UUID?, onDismiss: () -> Unit) -> Unit)? = null,
    /** More ▸ Add Expense: the expense goes on the trip's root (iOS `QuickExpenseSheet(list: node)`). */
    val expense: (@Composable (listId: UUID, shared: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    /** The route a tapped payment alert takes, over the whole tree (iOS `BalanceSheets.routeListIDs`). */
    val route: @Composable (listIds: List<UUID>, onOpen: (focus: UUID) -> Unit) -> Unit = { _, _ -> },
)

/**
 * A trip (iOS `TripRootView`, ViewsTripRootView.swift): its overview, a stop's agenda and a day, one at a time, with the toolbar
 * and sheets every node shares. A node with live stops shows its overview, one without its agenda, so a trip without stops
 * behaves as one stop. The routes are kept here (not in the app's navigation graph) so Back leaves the trip as iOS's
 * enclosing stack does: each Back closes a screen of the trip, the last one leaves it.
 *
 * [itemDetail] is Item Details over a plan, [shareSheet] Share List over the trip's root, [activitySheet] the tree's feed.
 */
@Composable
internal fun TripScreen(
    state: TripState,
    actions: TripActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialRoutes: List<TripRoute> = emptyList(),
    itemDetail: @Composable (listId: UUID, itemId: UUID, readOnly: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _, _ -> },
    shareSheet: @Composable (rootId: UUID, onDismiss: () -> Unit, onLeave: () -> Unit) -> Unit = { _, _, _ -> },
    activitySheet: @Composable (entries: List<ActivityEntry>, onDismiss: () -> Unit) -> Unit = { _, _ -> },
    bookingImport: @Composable (rootId: UUID, onAdded: (String) -> Unit, onDismiss: () -> Unit) -> Unit = { _, _, _ -> },
    initialSheet: TripSheet? = null,
    billsUi: TripBillsUi = TripBillsUi(),
    billSlots: TripBillSlots = TripBillSlots(),
    requestedBills: Flow<RequestedBill> = emptyFlow(),
    /** A capture's: More is open as the screen draws. */
    initialMenuOpen: Boolean = false,
    /** The day a link or a "Leave in 10 min" tap named, once its stop is known to be in this trip ([TripViewModel.openTripDay]). */
    openTripDay: Pair<UUID, String>? = null,
    /** [openTripDay] was pushed. */
    onOpenTripDayTaken: () -> Unit = {},
    /** V2's trip hub and its sheets; null with V2 off, which leaves the trip's screens as V1 draws them. */
    hub: TripHubScreenState? = null,
    /** A checklist of the trip, opened from the hub. */
    checklist: @Composable (listId: UUID, onBack: () -> Unit) -> Unit = { _, _ -> },
    /** "Open the Copy" after copying a trip. */
    onOpenCopy: (UUID) -> Unit = {},
) {
    var saved by rememberSaveable { mutableStateOf(initialRoutes.joinToString(ROUTE_SEPARATOR) { TripRoute.encode(it) }) }
    val routes = saved.split(ROUTE_SEPARATOR).mapNotNull(TripRoute::decode).ifEmpty { listOf(TripRoute.Node(state.rootId)) }
    val route = routes.last()
    // A stop's agenda keeps its saved state (what it shows, where its lists are scrolled) under a pushed Day screen, as iOS's
    // navigation stack keeps `StopAgendaView`'s state, and drops it once the stop itself is closed: each visit opens day by day
    // (F1 §1.3). Only the top route is composed, so without this the agenda would open afresh after every Day screen.
    val stopStates = rememberSaveableStateHolder()
    val pop = {
        (routes.last() as? TripRoute.Node)?.let { stopStates.removeState(it.id.toString()) }
        saved = routes.dropLast(1).joinToString(ROUTE_SEPARATOR) { TripRoute.encode(it) }
    }
    val push: (TripRoute) -> Unit = { saved = (routes + it).joinToString(ROUTE_SEPARATOR) { r -> TripRoute.encode(r) } }
    BackHandler(enabled = routes.size > 1) { pop() }
    // A notification's bill (iOS `TripNodeBills.openRequestedBill`): the screen on top opens it, or the trip's list that has it is
    // pushed first and opens it itself (`TripBills.alertRoute`). "node|bill" until that screen has taken it.
    var requested by rememberSaveable { mutableStateOf<String?>(null) }
    val takeRequest by rememberUpdatedState { asked: RequestedBill ->
        val top = routes.last()
        val shown =
            state.list(
                when (top) {
                    is TripRoute.Day -> top.stop // a day's screen is its stop's
                    is TripRoute.Node -> top.id
                    is TripRoute.Checklist -> top.id
                },
            )
        val target = state.list(asked.nodeId)
        if (shown != null && target != null) {
            val below = routes.takeWhile { it is TripRoute.Node }
            when (TripBills.alertRoute(asked.nodeId, shown, state.lists)) {
                TripBills.AlertRoute.Ignore -> Unit
                TripBills.AlertRoute.Open -> {
                    requested = "${asked.nodeId}|${asked.billId}"
                    saved = below.joinToString(ROUTE_SEPARATOR) { TripRoute.encode(it) }
                }
                is TripBills.AlertRoute.Push -> {
                    requested = "${asked.nodeId}|${asked.billId}"
                    saved = (below + TripRoute.Node(asked.nodeId)).joinToString(ROUTE_SEPARATOR) { TripRoute.encode(it) }
                }
            }
        }
    }
    LaunchedEffect(requestedBills) { requestedBills.collect { takeRequest(it) } }
    // A Now and next tap's day (iOS `TripDayLinkOpener`'s `navigationDestination(item:)`): pushed once, on top of wherever the trip is.
    val takeDay by rememberUpdatedState { asked: Pair<UUID, String> ->
        if ((routes.last() as? TripRoute.Day)?.let { it.stop == asked.first && it.day == asked.second } != true) {
            push(TripRoute.Day(asked.first, asked.second))
        }
        onOpenTripDayTaken()
    }
    LaunchedEffect(openTripDay, state.loaded) { if (state.loaded) openTripDay?.let { takeDay(it) } }
    // F2 §2.2 (iOS `TripTodayOpener`): a trip opened during it goes straight to today's stop, whose agenda opens on today. Once
    // per trip screen: Back returns to the overview, which doesn't push again. Never for a read-only trip, when a day link is
    // waiting (it decides where the trip opens), or when the screen opened deeper than the overview.
    var todayDecided by rememberSaveable { mutableStateOf(false) }
    // The clock the overview's "Day 3 of 7" reads, so the trip opens on the stop its Today row names.
    val tripNow = LocalTripNow.current
    val openToday by rememberUpdatedState {
        if (!todayDecided) {
            // Decided once, on the first load (the whole tree loads together): a stop added later, such as a trip's first stop
            // proposed on today, is never pushed over the screen the person is using.
            todayDecided = true
            if (!state.readOnly && openTripDay == null && routes == listOf(TripRoute.Node(state.rootId))) {
                TripToday.stop(state.rootId, state.lists, tripNow(), state.deviceZone)?.let { push(TripRoute.Node(it.id)) }
            }
        }
    }
    LaunchedEffect(state.loaded) { if (state.loaded) openToday() }
    val leave by rememberUpdatedState(onBack)
    LaunchedEffect(state.isGone, state.loaded) { if (state.loaded && state.isGone) leave() }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    // V2's hub sheets, each with the account that opened it: what another account had open is dropped.
    var hubSheet by rememberSaveable { mutableStateOf<String?>(null) }
    var comparing by rememberSaveable { mutableStateOf<String?>(null) }
    var hubFailed by rememberSaveable { mutableStateOf(false) }
    val hubAccount = hub?.ui?.account
    LaunchedEffect(hubAccount) {
        if (hubAccount != null) {
            if (hubSheet?.startsWith("$hubAccount|") == false) hubSheet = null
            if (comparing?.startsWith("$hubAccount|") == false) comparing = null
        }
    }
    val hubScope = rememberCoroutineScope()
    val openHubSheet: (HubSheetKind) -> Unit = { kind -> hubSheet = "${hubAccount.orEmpty()}|${kind.name}" }
    val colors = ClearlistTheme.colors
    // AI suggestions' questions (the edit sheet, "Accept Anyway", a refusal) are this screen's, over whichever route is on top.
    val aiScope = rememberCoroutineScope()
    val ai = remember(actions.ai, aiScope) { TripAiController(actions.ai, aiScope) }
    val planRows: (@Composable (UUID) -> Unit)? =
        hub?.let { shown ->
            { item ->
                BookingPlanRows(item, shown.ui, shown.actions, state.access.canEdit) { comparing = "${shown.ui.account}|$item" }
            }
        }
    CompositionLocalProvider(LocalTripAi provides ai, LocalPlanExtraRows provides planRows) {
        Box(modifier.fillMaxSize().background(colors.canvas)) {
            when (route) {
                is TripRoute.Node ->
                    TripNodeScreen(
                        route.id,
                        state,
                        actions,
                        onBack = { if (routes.size > 1) pop() else leave() },
                        onOpenStop = { push(TripRoute.Node(it)) },
                        onOpenDay = { stop, day -> push(TripRoute.Day(stop, day)) },
                        onOpenDetail = { stop, item -> detail = "$stop|$item" },
                        onLeaveTrip = { leave() },
                        shareSheet = shareSheet,
                        activitySheet = activitySheet,
                        bookingImport = bookingImport,
                        initialSheet = initialSheet,
                        billsUi = billsUi,
                        billSlots = billSlots,
                        requested = requested,
                        onRequestTaken = { requested = null },
                        initialMenuOpen = initialMenuOpen,
                        stopStates = stopStates,
                        hub = hub,
                        hubTaps =
                            TripHubTaps(
                                openPlan = { list, item -> detail = "$list|$item" },
                                openList = {
                                    hubFailed = false
                                    push(TripRoute.Checklist(it))
                                },
                                editFacts = { openHubSheet(HubSheetKind.FACTS) },
                                addPacking = {
                                    hubFailed = false
                                    hub?.let { shown -> hubScope.launch { hubFailed = !shown.actions.addPacking() } }
                                },
                                stay = { openHubSheet(HubSheetKind.STAY) },
                                copy = { openHubSheet(HubSheetKind.COPY) },
                            ),
                        hubError = stringResource(R.string.trip_hub_packing_failed).takeIf { hubFailed },
                    )
                is TripRoute.Day ->
                    TripDayScreen(route.stop, route.day, state, actions, onBack = pop, onOpenDetail = {
                        stop,
                        item,
                        ->
                        detail = "$stop|$item"
                    })
                is TripRoute.Checklist -> checklist(route.id, pop)
            }
            detail?.split("|")?.takeIf { it.size == 2 }?.let { ids ->
                val list = UUID.fromString(ids[0])
                val item = UUID.fromString(ids[1])
                androidx.compose.runtime.key(item) { itemDetail(list, item, !state.access.canEdit) { detail = null } }
            }
            if (hub != null) {
                when (hubSheet?.substringAfter('|')?.takeIf { hubSheet?.startsWith("$hubAccount|") == true }) {
                    HubSheetKind.FACTS.name -> TripFactsSheet(hub.ui, hub.actions) { hubSheet = null }
                    HubSheetKind.STAY.name ->
                        StaySheet(
                            hub.ui,
                            state.access.canEdit,
                            StayPlaceSearch(state.placeSearch, actions.placeQuery, actions.resolvePlace),
                            hub.actions,
                        ) { hubSheet = null }
                    HubSheetKind.COPY.name -> TripCopySheet(hub.ui, hub.actions, onOpenCopy) { hubSheet = null }
                }
                comparing?.takeIf { it.startsWith("$hubAccount|") }?.let { asked ->
                    val item = UUID.fromString(asked.substringAfter('|'))
                    BookingChangeSheet(item, hub.ui, state.access.canEdit, hub.actions) { comparing = null }
                }
            }
            TripAiDialogs(state, ai)
        }
    }
}

private const val ROUTE_SEPARATOR = ";"

/** V2's sheets over the trip hub. */
internal enum class HubSheetKind { FACTS, STAY, COPY }

/** The sheets and dialogs over a node that a test can open directly. */
internal enum class TripSheet { ADD_STOP, EDIT_STOP, ADD_STAY }

/** The trip hub's cards on the node being shown, or null: its overview and agenda put them first. */
internal val LocalTripHubCards = compositionLocalOf<(@Composable (Modifier) -> Unit)?> { null }

/** One node of the trip: its chrome (toolbar, More menu, undo toast, sheets and dialogs) around the overview or the agenda. */
@Composable
private fun TripNodeScreen(
    nodeId: UUID,
    state: TripState,
    actions: TripActions,
    onBack: () -> Unit,
    onOpenStop: (UUID) -> Unit,
    onOpenDay: (stop: UUID, day: String) -> Unit,
    onOpenDetail: (stop: UUID, item: UUID) -> Unit,
    onLeaveTrip: () -> Unit,
    shareSheet: @Composable (rootId: UUID, onDismiss: () -> Unit, onLeave: () -> Unit) -> Unit,
    activitySheet: @Composable (entries: List<ActivityEntry>, onDismiss: () -> Unit) -> Unit,
    bookingImport: @Composable (rootId: UUID, onAdded: (String) -> Unit, onDismiss: () -> Unit) -> Unit,
    initialSheet: TripSheet?,
    billsUi: TripBillsUi,
    billSlots: TripBillSlots,
    requested: String?,
    onRequestTaken: () -> Unit,
    initialMenuOpen: Boolean,
    stopStates: SaveableStateHolder,
    hub: TripHubScreenState?,
    hubTaps: TripHubTaps,
    hubError: String?,
) {
    val node = state.list(nodeId)
    if (node == null) {
        Box(Modifier.fillMaxSize())
        return
    }
    val billsOfNode = billsUi.bills.of(node.id)
    // Bills (seams review S1): its scope's bills are pulled when the screen appears (iOS `.task(id: node.id)`).
    LaunchedEffect(node.id) { actions.billsShown(node.id) }
    var scanningBill by rememberSaveable { mutableStateOf(false) }
    var showBills by rememberSaveable { mutableStateOf(false) }
    var addingExpense by rememberSaveable { mutableStateOf(false) }
    var showBalances by rememberSaveable { mutableStateOf(false) }
    var balancesFocus by rememberSaveable { mutableStateOf<String?>(null) }
    var openBill by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBill by rememberSaveable { mutableStateOf<String?>(null) }
    // A notification's bill on this node (or the one pushed for it) opens its claim screen.
    LaunchedEffect(requested) {
        val parts = requested?.split("|")?.takeIf { it.size == 2 } ?: return@LaunchedEffect
        if (parts[0] == node.id.toString()) {
            openBill = parts[1]
            onRequestTaken()
        }
    }
    // The mute's toast goes after 2.5 s (iOS `show(toast:)`).
    LaunchedEffect(billsUi.muteResult) {
        if (billsUi.muteResult != null) {
            kotlinx.coroutines.delay(TOAST_MILLIS)
            actions.dismissMuteResult()
        }
    }
    val root = state.root ?: node
    val access = state.access
    val children = state.children(node.id)
    var sheet by rememberSaveable { mutableStateOf(initialSheet?.name) }
    var sheetTarget by rememberSaveable { mutableStateOf(node.id.toString()) }
    var reordering by rememberSaveable { mutableStateOf(false) }
    var showShare by rememberSaveable { mutableStateOf(false) }
    var showAi by rememberSaveable { mutableStateOf(false) }
    var showActivity by rememberSaveable { mutableStateOf(false) }
    var showImportBooking by rememberSaveable { mutableStateOf(false) }
    var bookingToast by remember { mutableStateOf<String?>(null) }
    // F7 §4: after a stay is added, the leg the next one would go in, offered with Add Next Stay for a few seconds (iOS
    // `nextStay`).
    var nextStay by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(nextStay) {
        if (nextStay != null) {
            kotlinx.coroutines.delay(NEXT_STAY_MILLIS)
            nextStay = null
        }
    }
    var exportScope by remember { mutableStateOf<TripCalendar.Scope?>(null) }
    var stopToDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var stopToMoveOut by rememberSaveable { mutableStateOf<String?>(null) }
    val nodeActions =
        TripNodeActions(
            addStop = {
                sheetTarget = it.id.toString()
                sheet = TripSheet.ADD_STOP.name
            },
            editStop = {
                sheetTarget = it.id.toString()
                sheet = TripSheet.EDIT_STOP.name
            },
            addStay = {
                sheetTarget = it.id.toString()
                sheet = TripSheet.ADD_STAY.name
            },
            deleteStop = { stopToDelete = it.id.toString() },
            moveOut = { stopToMoveOut = it.id.toString() },
        )
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            TripTopBar(
                node.name,
                onBack,
                trailing = {
                    if (reordering) {
                        BasicText(
                            stringResource(R.string.trip_reorder_done),
                            Modifier
                                .clickable(role = Role.Button) { reordering = false }
                                .padding(horizontal = 8.dp, vertical = 12.dp)
                                .testTag("trip-reorder-done"),
                            style = appText(17f, ClearlistTheme.colors.accent, FontWeight.SemiBold),
                        )
                    } else if (!state.readOnly) {
                        // The list's Share button: its symbol, and its words with the trip's noun.
                        StyleIconButton(
                            if (root.isSharedRemotely) "person.2" else "square.and.arrow.up",
                            stringResource(if (root.isSharedRemotely) R.string.trip_manage_share else R.string.trip_share),
                            { showShare = true },
                            Modifier.testTag("trip-share"),
                        )
                        // Owner or admin on a server that has it, signed in: nothing otherwise (AI trips A3; iOS `TripAIButton`).
                        if (actions.ai.sheet != null &&
                            TripAiSheetRules.showsSparkle(state.ai.signedIn, state.ai.isAvailable, state.ai.state, state.readOnly)
                        ) {
                            StyleIconButton(
                                "sparkles",
                                stringResource(R.string.ai_sheet_generate),
                                { showAi = true },
                                Modifier.testTag("trip-ai-generate"),
                            )
                        }
                        MoreMenu(
                            node,
                            root,
                            state,
                            actions,
                            nodeActions,
                            billsOfNode,
                            billsUi.alertsMuted,
                            onReorder = { reordering = true },
                            onShowActivity = { showActivity = true },
                            onImportBooking = { showImportBooking = true },
                            onExportCalendar = { exportScope = TripCalendar.Scope.Trip },
                            onScanBill = { scanningBill = true },
                            onShowBills = { showBills = true },
                            onAddExpense = billSlots.expense?.let { { addingExpense = true } },
                            onShowBalances = billSlots.balances?.let { { showBalances = true } },
                            readOnly = state.readOnly,
                            initialOpen = initialMenuOpen,
                        )
                    }
                },
            )
            // Over the node's scope, above its agenda or overview (iOS `safeAreaInset(edge: .top)`).
            billsOfNode.pick?.let { pick ->
                BillPickBanner(
                    pick,
                    ClearlistTheme.tokens.listBaseColor(node.accentColorHex),
                    onPick = { openBill = pick.id.toString() },
                    onDismiss = { actions.dismissBillPick(pick.id) },
                )
            }
            // V2's hub, at the top of the trip's own screen only.
            val showsHub = hub != null && node.id == state.rootId && node.isItinerary && !node.isStop
            // A trip whose only lists are checklists (a packing list, say) keeps its agenda and add bar; the hub lists them.
            val onlyChecklists =
                showsHub &&
                    children.all {
                        TripCopy.isChecklist(it.listType.raw, it.isItinerary, node.listType.raw) &&
                            it.eventDate == null &&
                            EventPlace.effective(it) == null
                    }
            val hubCards: (@Composable (Modifier) -> Unit)? =
                hub?.takeIf { showsHub && it.ui.facts != null }?.let { shown ->
                    val taps =
                        TripHubTaps(
                            hubTaps.openPlan,
                            hubTaps.openList,
                            { nodeActions.editStop(node) },
                            hubTaps.editFacts,
                            hubTaps.addPacking,
                            hubTaps.stay,
                            hubTaps.copy,
                        )
                    val cards: @Composable (Modifier) -> Unit = { TripHubCards(shown.ui, state.access, taps, it, hubError) }
                    cards
                }
            Box(Modifier.weight(1f)) {
                CompositionLocalProvider(LocalTripHubCards provides hubCards) {
                    if (children.isEmpty() || onlyChecklists) {
                        // Kept under a pushed Day screen, dropped when the stop is closed ([TripScreen]'s `stopStates`).
                        stopStates.SaveableStateProvider(node.id.toString()) {
                            StopAgenda(node, state, actions, nodeActions, { day -> onOpenDay(node.id, day) }, onOpenDetail)
                        }
                    } else {
                        TripOverview(node, state, actions, nodeActions, reordering, onOpenStop, onOpenDetail)
                    }
                }
                bookingToast?.let { message ->
                    BookingAddedToast(message, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 16.dp)) {
                        bookingToast = null
                    }
                }
                val toast = billsUi.muteResult
                val offered = nextStay
                if (state.undo != null) {
                    TripUndoToast(
                        state.undo.message,
                        actions.undoShrink,
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 72.dp),
                        symbol = "lightbulb",
                    )
                } else if (offered != null) {
                    // F7 §4: a suggestion, never a step: it goes by itself, and Add Stay opens on the trip, which suggests
                    // the next leg with nights left (`TripStay.Pick.opening`).
                    TripUndoToast(
                        stringResource(R.string.trip_next_stay_message, offered),
                        {
                            nextStay = null
                            sheetTarget = (TripTree.root(node, state.lists) ?: node).id.toString()
                            sheet = TripSheet.ADD_STAY.name
                        },
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 72.dp),
                        symbol = "bed.double",
                        action = stringResource(R.string.trip_next_stay),
                        actionTag = "trip-next-stay",
                    )
                } else if (toast != null) {
                    TripToast(
                        stringResource(
                            when (toast) {
                                TripMuteResult.MUTED -> R.string.trip_alerts_muted
                                TripMuteResult.ALERTS_ON -> R.string.trip_alerts_on
                                TripMuteResult.FAILED -> R.string.trip_alerts_failed
                            },
                        ),
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 72.dp),
                        symbol = if (toast == TripMuteResult.FAILED) "exclamationmark.triangle" else "checkmark.circle.fill",
                    )
                }
            }
        }
        // The Suggest Itinerary sheet; "Edit Details" on a stop opens that stop's editor over it (drawn after it, so on top).
        val aiPorts = actions.ai.sheet
        if (showAi && aiPorts != null) {
            key(node.id) {
                TripAiSheetHost(
                    aiPorts,
                    root.id,
                    node.id.takeIf { node.isStop },
                    lists = state.lists to state.items,
                    onFixStop = {
                        sheetTarget = it.toString()
                        sheet = TripSheet.EDIT_STOP.name
                    },
                    onDismiss = { showAi = false },
                )
            }
        }
        val target = state.list(UUID.fromString(sheetTarget))
        when (sheet) {
            TripSheet.ADD_STOP.name ->
                target?.let { parent ->
                    StopDetailsSheet(
                        StopDetailsMode.Add(parent),
                        state,
                        onSave = { actions.addStop(parent.id, it) },
                        onDismiss = { sheet = null },
                        placeQuery = actions.placeQuery,
                        resolvePlace = actions.resolvePlace,
                    )
                }
            TripSheet.EDIT_STOP.name ->
                target?.let { edited ->
                    StopDetailsSheet(
                        StopDetailsMode.Edit(edited),
                        state,
                        onSave = { actions.saveStop(edited.id, it) },
                        onDismiss = { sheet = null },
                        placeQuery = actions.placeQuery,
                        resolvePlace = actions.resolvePlace,
                    )
                }
            TripSheet.ADD_STAY.name ->
                target?.let { stop ->
                    StopDetailsSheet(
                        StopDetailsMode.Stay(stop),
                        state,
                        // F6 §2: in the leg the hotel or the Stop row chose, wherever the sheet was opened.
                        onSave = { form ->
                            val leg = form.stayLeg ?: stop.id
                            actions.addStay(leg, form)
                            // F7 §4: offer the next stay where Add Stay on the trip would suggest it, counting this one.
                            val legs = state.stayLegs(TripTree.root(stop, state.lists) ?: stop).map { state.stayLeg(it) }
                            nextStay = form.lastDay?.let { TripStay.nextLeg(form.name, leg.toString(), it, legs) }?.name
                        },
                        onDismiss = { sheet = null },
                        placeQuery = actions.placeQuery,
                        resolvePlace = actions.resolvePlace,
                    )
                }
        }
        if (showShare) {
            shareSheet(root.id, { showShare = false }) {
                showShare = false
                onLeaveTrip()
            }
        }
        if (showActivity) activitySheet(state.activity) { showActivity = false }
        TripCalendarExporter(exportScope, { exportScope = null }, actions)
        // Import Booking…: always into the whole trip (iOS `showImportBooking`, ViewsTripRootView.swift:451).
        if (showImportBooking) {
            bookingImport(root.id, { bookingToast = it }, { showImportBooking = false })
        }
        // Scan Bill puts the bill on this node; its claim screen opens once the scanner has closed (iOS `BillSheets`).
        val shared = node.isSharedRemotely
        if (scanningBill) {
            key(node.id) {
                billSlots.scanner(node.id, shared, { pendingBill = it.toString() }) {
                    scanningBill = false
                    pendingBill?.let { openBill = it }
                    pendingBill = null
                }
            }
        }
        if (showBills) {
            // The sheet lists the scope's bills by list: a section headed by its name per list that has bills when the node has
            // sub-stops ([TripBills.sections]; the sheet's view model builds them from the scope's lists).
            val scope = TripBills.scope(node, state.lists).map { BillListName(it.id, it.name) }.distinctBy { it.id }
            key(node.id) { billSlots.bills(node.id, shared, scope) { showBills = false } }
        }
        // Add Expense puts the expense on the trip's root; Balances is always the whole trip (iOS `BalanceSheets(scope: .trip(rootID:))`).
        val rootId = node.treeRootId
        if (addingExpense) billSlots.expense?.let { expense -> key(rootId) { expense(rootId, shared) { addingExpense = false } } }
        if (showBalances) {
            billSlots.balances?.let { balances ->
                key(rootId) {
                    balances(rootId, shared, balancesFocus?.let(UUID::fromString)) {
                        showBalances = false
                        balancesFocus = null
                    }
                }
            }
        }
        if (shared && !state.readOnly) {
            billSlots.route(state.lists.let { TripTree.tree(rootId, it) }.map { it.id }) { focus ->
                balancesFocus = focus.toString()
                showBalances = true
            }
        }
        openBill?.let(UUID::fromString)?.let { billId ->
            val listId =
                billsUi.bills.byList.entries
                    .firstOrNull { (_, held) -> held.any { it.id == billId } }
                    ?.key ?: node.id
            key(billId) { billSlots.bill(billId, listId, shared) { openBill = null } }
        }
        stopToDelete?.let { UUID.fromString(it) }?.let(state::list)?.let { stop ->
            Prompt(
                stringResource(R.string.trip_delete_stop_title, stop.name),
                onDismiss = { stopToDelete = null },
                buttons = {
                    PromptButton(stringResource(R.string.trip_cancel), { stopToDelete = null }, bold = true)
                    PromptButton(
                        stringResource(R.string.trip_delete_stop),
                        {
                            stopToDelete = null
                            actions.deleteStop(stop.id)
                        },
                        color = ClearlistTheme.tokens.system.red,
                    )
                },
            ) {
                PromptMessage(
                    stringResource(if (root.isSharedRemotely) R.string.trip_delete_stop_shared else R.string.trip_delete_stop_personal),
                )
            }
        }
        stopToMoveOut?.let { UUID.fromString(it) }?.let(state::list)?.let { stop ->
            Prompt(
                stringResource(R.string.trip_move_out),
                onDismiss = { stopToMoveOut = null },
                buttons = {
                    PromptButton(stringResource(R.string.trip_cancel), { stopToMoveOut = null }, bold = true)
                    PromptButton(
                        stringResource(R.string.trip_move_out_confirm),
                        {
                            stopToMoveOut = null
                            actions.moveOut(stop.id)
                        },
                    )
                },
            ) { PromptMessage(stringResource(R.string.trip_move_out_message, stop.name)) }
        }
        state.alert?.let { alert ->
            Prompt(
                stringResource(R.string.trip_move_out_failed_title),
                onDismiss = actions.dismissAlert,
                buttons = { PromptButton(stringResource(R.string.trip_ok), actions.dismissAlert, bold = true) },
            ) {
                PromptMessage(
                    stringResource(
                        when (alert) {
                            TripAlert.MOVE_OUT_OFFLINE -> R.string.trip_move_out_offline
                            TripAlert.MOVE_OUT_HAS_BILLS -> R.string.trip_move_out_has_bills
                        },
                    ),
                )
            }
        }
        state.firstStopPrompt?.let { asked ->
            Prompt(
                stringResource(R.string.trip_first_stop_title, asked.stopName),
                onDismiss = actions.keepPlansInTrip,
                buttons = {
                    PromptButton(stringResource(R.string.trip_first_stop_keep), actions.keepPlansInTrip, bold = true)
                    PromptButton(stringResource(R.string.trip_first_stop_move), actions.movePlansIntoFirstStop)
                },
            ) {}
        }
    }
}

/** The bar: Back, the node's name, and [trailing] (iOS `navigationTitle` and `toolbar`). */
@Composable
internal fun TripTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StyleIconButton("chevron.left", stringResource(R.string.list_back), onBack, Modifier.testTag("trip-back"))
        BasicText(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = appText(17f, colors.text, FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

/**
 * More (iOS `moreMenu`, ViewsTripRootView.swift; `trip-more`), in iOS's sections: Trip Details or Stop Details (`trip-details`),
 * Import Booking… (`trip-import-booking`), Add Stay… (`trip-add-stay`), Add Stop, Reorder Stops and Shift Later Plans (a switch);
 * Scan Bill, Add Expense (`trip-add-expense`), Bills (n) and Balances (`trip-balances`); Activity and Mute Alerts (`trip-mute`) on a
 * shared trip and Export to Calendar (`trip-export-calendar`); Turn Back into a List (`trip-turn-back`) or Move Out of Trip
 * (`trip-move-out`); and Delete Stop, last and alone.
 */
@Composable
private fun MoreMenu(
    node: ClearList,
    root: ClearList,
    state: TripState,
    actions: TripActions,
    nodeActions: TripNodeActions,
    bills: ListBills,
    alertsMuted: Boolean,
    onReorder: () -> Unit,
    onShowActivity: () -> Unit,
    onImportBooking: () -> Unit,
    onExportCalendar: () -> Unit,
    onScanBill: () -> Unit,
    onShowBills: () -> Unit,
    onAddExpense: (() -> Unit)?,
    onShowBalances: (() -> Unit)?,
    readOnly: Boolean,
    initialOpen: Boolean,
) {
    var open by remember { mutableStateOf(initialOpen) }
    val access = state.access
    val children = state.children(node.id)
    val details = stringResource(if (node.isStop) R.string.stop_details_menu else R.string.trip_details_menu)
    val importBooking = stringResource(R.string.booking_import_menu)
    val addStay = stringResource(R.string.trip_add_stay)
    // A stop's own stops are its sub-stops, as its card's menu calls them.
    val addStop = stringResource(if (node.isStop) R.string.trip_add_substop_menu else R.string.trip_add_stop_menu)
    val reorder = stringResource(R.string.trip_reorder_stops)
    val shift = stringResource(R.string.settings_shift_later)
    val activity = stringResource(R.string.trip_activity)
    val exportCalendar = stringResource(R.string.trip_export_calendar)
    val turnBack = stringResource(R.string.trip_turn_back)
    val moveOut = stringResource(R.string.trip_move_out)
    val delete = stringResource(R.string.trip_delete_stop)
    val scanBill = stringResource(R.string.trip_scan_bill)
    val billsTitle = stringResource(R.string.trip_bills, bills.count)
    val addExpenseTitle = stringResource(R.string.trip_add_expense)
    val balancesTitle = stringResource(R.string.trip_balances)
    val mute = stringResource(if (alertsMuted) R.string.trip_unmute_alerts else R.string.trip_mute_alerts)
    val entries =
        buildList {
            // Editors reach the details too (the server keeps the shape to the owner).
            if (access.canEdit) add(MenuEntry(details, "info.circle", tag = "trip-details") { nodeActions.editStop(node) })
            // Import Booking… (M9b §1.2): right after the details, on every node, for anyone who can edit.
            if (access.canEdit) add(MenuEntry(importBooking, "envelope", tag = "trip-import-booking", onClick = onImportBooking))
            // F5 §3: a hotel and its nights, on a node without stops that has a night; F6 §2: on a node with one below too.
            if (access.canEdit && state.offersStay(node)) {
                add(MenuEntry(addStay, "bed.double", tag = "trip-add-stay") { nodeActions.addStay(node) })
            }
            if (access.canShape) {
                if (TripTree.canAddChild(node, state.lists)) add(MenuEntry(addStop, "plus") { nodeActions.addStop(node) })
                if (children.size > 1) add(MenuEntry(reorder, "arrow.up.arrow.down.circle", onClick = onReorder))
            }
            add(
                MenuEntry(shift, "arrow.right.to.line", checked = state.shiftLater, tag = "trip-shift-later") {
                    actions.setShiftLater(!state.shiftLater)
                },
            )
            // Scan Bill (onto this node) and Bills (n) (its and its stops'), one section (iOS `billItems`, :403-424).
            val scan = bills.offersScan
            val expense = bills.offersExpense && onAddExpense != null
            val listed = bills.count > 0
            val balances = onShowBalances != null && !readOnly && (listed || bills.hasSettlements)
            if (scan) add(MenuEntry(scanBill, "person.2.crop.square.stack", divided = true, tag = "list-scan-bill", onClick = onScanBill))
            if (expense) {
                add(
                    MenuEntry(addExpenseTitle, "plus.circle", divided = !scan, tag = "trip-add-expense") { onAddExpense() },
                )
            }
            if (listed) {
                add(MenuEntry(billsTitle, "list.bullet.rectangle", divided = !scan && !expense, tag = "list-bills", onClick = onShowBills))
            }
            if (balances) {
                add(
                    MenuEntry(
                        balancesTitle,
                        "arrow.left.arrow.right",
                        divided = !scan && !expense && !listed,
                        tag = "trip-balances",
                    ) { onShowBalances() },
                )
            }
            // Share and export, a section of their own.
            if (root.isSharedRemotely) {
                add(MenuEntry(activity, "clock.arrow.circlepath", divided = true, onClick = onShowActivity))
                add(
                    MenuEntry(mute, if (alertsMuted) "bell" else "bell.slash", tag = "trip-mute") { actions.setAlertsMuted(!alertsMuted) },
                )
            }
            // Export to Calendar (M9b §2.1): after Activity, for every role (the More menu itself is hidden when the trip is read-only).
            add(
                MenuEntry(exportCalendar, "calendar.badge.plus", divided = !root.isSharedRemotely, tag = "trip-export-calendar") {
                    onExportCalendar()
                },
            )
            // The trip itself: the owner's changes to its shape, then Delete last and alone.
            if (access.canShape) {
                if (!node.isStop &&
                    children.isEmpty()
                ) {
                    add(MenuEntry(turnBack, "list.bullet", divided = true, tag = "trip-turn-back") { actions.turnBack(node.id) })
                }
                if (node.isStop && children.isEmpty()) {
                    add(
                        MenuEntry(moveOut, "rectangle.portrait.and.arrow.right", divided = true, tag = "trip-move-out") {
                            nodeActions.moveOut(node)
                        },
                    )
                }
                if (node.isStop) add(MenuEntry(delete, "trash", destructive = true, divided = true) { nodeActions.deleteStop(node) })
            }
        }
    Box {
        StyleIconButton("ellipsis", stringResource(R.string.trip_more), { open = true }, Modifier.testTag("trip-more"))
        ContextMenu(open, { open = false }, entries)
    }
}

/**
 * "Alerts muted for this trip" (iOS `TripToast`, ViewsTripRootView.swift; `trip-toast`): the app's one toast, a tick, or a warning
 * when alerts couldn't change.
 */
@Composable
internal fun TripToast(
    message: String,
    modifier: Modifier = Modifier,
    symbol: String = "checkmark.circle.fill",
) {
    MessageToast(message, modifier.testTag("trip-toast"), symbol)
}

/** How long the trip's toast shows (iOS `show(toast:)`). */
private const val TOAST_MILLIS = 2500L

/** How long Add Next Stay is offered (iOS `offerNextStay`): a second longer than Undo, for the leg's name. */
private const val NEXT_STAY_MILLIS = 6_000L

/**
 * "Moved 3 plans to Ideas" with Undo (iOS `TripUndoToast`, ViewsTripRootView.swift; `trip-undo-message`, `trip-undo`), drawn as the
 * app's one toast ([com.mwbm.clearlist.core.designsystem.component.UndoBar]'s look: [symbol], the message, the action in the brand
 * colour, on a floating surface card). TalkBack hears "… Undo available.", as VoiceOver does. F7 §4: "Stay added. Next: Cape Town"
 * with Add Next Stay (`trip-next-stay`), in the same design.
 */
@Composable
internal fun TripUndoToast(
    message: String,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: String = "arrow.uturn.backward",
    action: String = stringResource(R.string.trip_undo),
    actionTag: String = "trip-undo",
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(16.dp)
    val announcement = stringResource(R.string.trip_toast_available, message, action)
    Row(
        modifier
            .fillMaxWidth()
            .dropShadow(shape, Shadow(radius = 12.dp, color = Color.Black.copy(alpha = 0.15f), offset = DpOffset(0.dp, 4.dp)))
            .background(colors.surface, shape)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, AppFont.size(tokens.style, AppTextStyle.BODY), colors.textSecondary)
        BasicText(
            message,
            Modifier.weight(1f).semantics {
                contentDescription = announcement
                liveRegion = LiveRegionMode.Polite
                testTag = "trip-undo-message"
            },
            style = AppFont.app(tokens.style, AppTextStyle.SUBHEADLINE, FontWeight.Medium).copy(color = colors.text),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // SwiftUI's Spacer(minLength: 8) before the button, inside HStack(spacing: 12).
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onUndo)
                .testTag(actionTag),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(action, style = AppFont.app(tokens.style, AppTextStyle.SUBHEADLINE, FontWeight.Bold).copy(color = tokens.brand))
        }
    }
}

/**
 * "Added 3 plans to Spring tour" (iOS `BookingAddedToast`, ViewsBookingImportView.swift:302; `booking-added`): over the screen that
 * presented Import Booking. It goes by itself after five seconds, and has no Undo (deleting the plans is the undo).
 */
@Composable
public fun BookingAddedToast(
    message: String,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
) {
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(message) {
        kotlinx.coroutines.delay(BOOKING_TOAST_MILLIS)
        done()
    }
    // The app's one toast (iOS `ToastBar`): a tick and the message, read as one element as it arrives.
    MessageToast(message, modifier.testTag("booking-added"))
}

private const val BOOKING_TOAST_MILLIS = 5_000L

/**
 * The Day screen (iOS `TripDayView`, ViewsTripDayView.swift:34-140; `trip-day`): a page per day, swiped or stepped with Previous Day and
 * Next Day (`day-previous`, `day-next`, off at the ends), titled "Day 2 · Sun 2 Jun", with the quick add bar below.
 */
@Composable
private fun TripDayScreen(
    stopId: UUID,
    initialDay: String,
    state: TripState,
    actions: TripActions,
    onBack: () -> Unit,
    onOpenDetail: (stop: UUID, item: UUID) -> Unit,
) {
    val stop = state.list(stopId)
    if (stop == null) {
        Box(Modifier.fillMaxSize())
        return
    }
    val days = state.days(stop)
    val tripDays = state.tripDays()
    if (days.isEmpty()) {
        Box(Modifier.fillMaxSize())
        return
    }
    val pager = rememberDayPager(days, initialDay)
    val step = rememberStepper(pager)
    val current = days[pager.currentPage.coerceIn(days.indices)]
    val accent = ClearlistTheme.tokens.listBaseColor(stop.accentColorHex)
    val title = TripText.dayTitle(TripTime.dayNumber(current, tripDays) ?: 1, current)
    val zone = state.zone(stop)
    val startsOpen = LocalDayMapOpen.current
    var showMap by rememberSaveable { mutableStateOf(startsOpen) }
    val now = LocalTripNow.current()
    var exportScope by remember { mutableStateOf<TripCalendar.Scope?>(null) }
    var dayMenuOpen by remember { mutableStateOf(false) }
    var editingStop by rememberSaveable { mutableStateOf(false) }
    // Leaving the screen with the Optimise sheet open (Back, a link) stops its fetching.
    DisposableEffect(stop.id) { onDispose { actions.closeOptimise() } }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            TripTopBar(title, onBack, trailing = {
                // The Day map (M9a; iOS ViewsTripDayView.swift `buttons`): only when the day has a placed plan that isn't crossed out.
                if (showsDayMapButton(state, stop, current)) {
                    StyleIconButton("map", stringResource(R.string.day_map), { showMap = true }, Modifier.testTag("day-map"))
                }
                // More (iOS ViewsTripDayView.swift `buttons`, `day-more`): Optimise Day… (M9a) and Export Day to Calendar (M9b), so
                // the bar keeps Map and the day arrows. A day that can't be optimised would leave the menu one item, so there Export
                // Day to Calendar is a button of its own, one tap. Hidden when read-only, where neither applies.
                if (!state.readOnly) {
                    val optimiseTitle = stringResource(R.string.optimise_day_menu)
                    val exportTitle = stringResource(R.string.day_export_calendar)
                    val exportDay = { exportScope = TripCalendar.Scope.Day(stop.id, current) }
                    if (showsOptimiseButton(state, stop, current, now)) {
                        val dayEntries =
                            listOf(
                                MenuEntry(optimiseTitle, "wand.and.stars", tag = "day-optimise") { actions.optimise(stop.id, current) },
                                MenuEntry(exportTitle, "calendar.badge.plus", tag = "day-export-calendar", onClick = exportDay),
                            )
                        Box {
                            StyleIconButton(
                                "ellipsis",
                                stringResource(R.string.trip_more),
                                { dayMenuOpen = true },
                                Modifier.testTag("day-more"),
                            )
                            ContextMenu(dayMenuOpen, { dayMenuOpen = false }, dayEntries)
                        }
                    } else {
                        StyleIconButton(
                            "calendar.badge.plus",
                            stringResource(R.string.day_export_calendar),
                            exportDay,
                            Modifier.testTag("day-export-calendar"),
                        )
                    }
                }
                StepButton("chevron.left", stringResource(R.string.day_previous), "day-previous", pager.currentPage > 0) { step(-1) }
                StepButton("chevron.right", stringResource(R.string.day_next), "day-next", pager.currentPage < days.size - 1) { step(1) }
            })
            TripDayPages(stop, days, pager, state, actions, onOpenDetail, Modifier.weight(1f), editPlace = { editingStop = true })
            TripCalendarExporter(exportScope, { exportScope = null }, actions)
            if (state.access.showsAddBar) {
                DayQuickAddBar(
                    stop,
                    current,
                    zone,
                    accent,
                    ideas = TripPlanEdits.ideas(state.items(stop.id), days),
                    onPickIdea = { idea, minute -> actions.planIdea(stop.id, idea.id, current, minute) },
                ) { text, minute -> actions.addPlan(stop.id, text, current, minute) }
            }
        }
        if (showMap) DayMapSheet(stop, state, current) { showMap = false }
        state.optimise?.takeIf { it.stopId == stop.id }?.let { ui ->
            OptimiseSheet(ui, stop, state, onApply = actions.applyOptimised, onClose = actions.closeOptimise)
        }
        // After "Use This Order": what it saves, with Undo, for 5 seconds (iOS `TripUndoToast`; the shrink toast's place and timing).
        state.optimiseUndo?.takeIf { it.stopId == stop.id }?.let { undo ->
            TripUndoToast(
                stringResource(R.string.optimise_undo_message, TripText.duration((undo.saved / SECONDS_PER_MINUTE).toInt())),
                actions.undoOptimise,
                Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 72.dp),
            )
        }
    }
    // The zone-less note's "Add a Place": the stop's details, as iOS opens StopDetailsSheet(.edit) from the Day screen.
    if (editingStop) {
        StopDetailsSheet(
            StopDetailsMode.Edit(stop),
            state,
            onSave = { actions.saveStop(stop.id, it) },
            onDismiss = { editingStop = false },
            placeQuery = actions.placeQuery,
            resolvePlace = actions.resolvePlace,
        )
    }
}

/** Previous Day / Next Day: off, dimmed and unreadable as a button, at the ends. */
@Composable
private fun StepButton(
    symbol: String,
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    StyleIconButton(
        symbol,
        label,
        { if (enabled) onClick() },
        Modifier
            .testTag(tag)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .semantics { if (!enabled) disabled() },
    )
}

private const val DISABLED_ALPHA = 0.38f
private const val SECONDS_PER_MINUTE = 60L
