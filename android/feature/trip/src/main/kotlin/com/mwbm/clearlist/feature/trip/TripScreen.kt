package com.mwbm.clearlist.feature.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.feature.listdetail.ContextMenu
import com.mwbm.clearlist.feature.listdetail.MenuEntry
import java.util.UUID

/** Everything the trip's screens ask of their view model (iOS `TripPlanOps` and the sheets' saves). Defaults do nothing. */
internal class TripActions(
    val toggleCheck: (stop: UUID, item: UUID) -> Unit = { _, _ -> },
    val toggleCrossOut: (stop: UUID, item: UUID) -> Unit = { _, _ -> },
    val delete: (stop: UUID, item: UUID) -> Unit = { _, _ -> },
    val moveToDay: (stop: UUID, item: UUID, day: String?) -> Unit = { _, _, _ -> },
    val moveToStop: (from: UUID, item: UUID, to: UUID) -> Unit = { _, _, _ -> },
    val shift: (stop: UUID, item: UUID, delta: Int) -> Unit = { _, _, _ -> },
    val reorder: (stop: UUID, day: String, item: UUID, index: Int) -> Unit = { _, _, _, _ -> },
    val drop: (stop: UUID, payloads: List<String>, day: String?) -> Boolean = { _, _, _ -> false },
    val addPlan: (stop: UUID, text: String, day: String?, minute: Int?) -> Boolean = { _, _, _, _ -> false },
    val addStop: (parent: UUID, form: StopForm) -> Unit = { _, _ -> },
    val saveStop: (node: UUID, form: StopForm) -> Unit = { _, _ -> },
    val movePlansIntoFirstStop: () -> Unit = {},
    val keepPlansInTrip: () -> Unit = {},
    val undoShrink: () -> Unit = {},
    val dismissUndo: () -> Unit = {},
    val deleteStop: (UUID) -> Unit = {},
    val moveOut: (UUID) -> Unit = {},
    val dismissAlert: () -> Unit = {},
    val move: (stop: UUID, up: Boolean) -> Unit = { _, _ -> },
    val turnBack: (UUID) -> Unit = {},
    val setShiftLater: (Boolean) -> Unit = {},
    val loadWeather: suspend (UUID) -> Unit = {},
    val loadWeatherFor: suspend (WeatherRequest, Boolean) -> Unit = { _, _ -> },
    val weatherHours: suspend (WeatherRequest, String) -> List<WeatherHour>? = { _, _ -> null },
    val placeQuery: (String) -> Unit = {},
    val resolvePlace: suspend (com.mwbm.clearlist.core.data.PlaceSearch.Suggestion) -> Place? = { null },
    /** A gap row on screen asks for its travel time under its slot (`<from>|<to>`); leaving takes the request back (M6). */
    val wantTravel: (slot: String, request: com.mwbm.clearlist.core.featureslogic.TravelRequest) -> Unit = { _, _ -> },
    val unwantTravel: (slot: String, request: com.mwbm.clearlist.core.featureslogic.TravelRequest) -> Unit = { _, _ -> },
    val setTravelMode: (stop: UUID, item: UUID, mode: com.mwbm.clearlist.core.featureslogic.TravelMode) -> Unit = { _, _, _ -> },
    /** Export to Calendar / Export Day to Calendar (M9b §2): the file written, or nothing to export, or a failure. */
    val exportCalendar: suspend (TripCalendar.Scope) -> TripCalendarShare.Outcome = { TripCalendarShare.Outcome.Nothing },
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
) {
    var saved by rememberSaveable { mutableStateOf(initialRoutes.joinToString(ROUTE_SEPARATOR) { TripRoute.encode(it) }) }
    val routes = saved.split(ROUTE_SEPARATOR).mapNotNull(TripRoute::decode).ifEmpty { listOf(TripRoute.Node(state.rootId)) }
    val route = routes.last()
    val pop = { saved = routes.dropLast(1).joinToString(ROUTE_SEPARATOR) { TripRoute.encode(it) } }
    val push: (TripRoute) -> Unit = { saved = (routes + it).joinToString(ROUTE_SEPARATOR) { r -> TripRoute.encode(r) } }
    BackHandler(enabled = routes.size > 1) { pop() }
    val leave by rememberUpdatedState(onBack)
    LaunchedEffect(state.isGone, state.loaded) { if (state.loaded && state.isGone) leave() }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    val colors = ClearlistTheme.colors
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
                )
            is TripRoute.Day ->
                TripDayScreen(route.stop, route.day, state, actions, onBack = pop, onOpenDetail = { stop, item -> detail = "$stop|$item" })
        }
        detail?.split("|")?.takeIf { it.size == 2 }?.let { ids ->
            val list = UUID.fromString(ids[0])
            val item = UUID.fromString(ids[1])
            androidx.compose.runtime.key(item) { itemDetail(list, item, !state.access.canEdit) { detail = null } }
        }
    }
}

private const val ROUTE_SEPARATOR = ";"

/** True: the More menu starts open, so a screenshot shows it without a tap (as [LocalTravelMenuOpen] does for a gap's). */
internal val LocalTripMoreMenuOpen = androidx.compose.runtime.compositionLocalOf { false }

/** The sheets and dialogs over a node that a test can open directly. */
internal enum class TripSheet { ADD_STOP, EDIT_STOP }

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
) {
    val node = state.list(nodeId)
    if (node == null) {
        Box(Modifier.fillMaxSize())
        return
    }
    val root = state.root ?: node
    val access = state.access
    val children = state.children(node.id)
    var sheet by rememberSaveable { mutableStateOf(initialSheet?.name) }
    var sheetTarget by rememberSaveable { mutableStateOf(node.id.toString()) }
    var reordering by rememberSaveable { mutableStateOf(false) }
    var showShare by rememberSaveable { mutableStateOf(false) }
    var showActivity by rememberSaveable { mutableStateOf(false) }
    var showImportBooking by rememberSaveable { mutableStateOf(false) }
    var bookingToast by remember { mutableStateOf<String?>(null) }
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
                        StyleIconButton(
                            "person.badge.plus",
                            stringResource(R.string.trip_share),
                            { showShare = true },
                            Modifier.testTag("trip-share"),
                        )
                        MoreMenu(
                            node,
                            root,
                            state,
                            actions,
                            nodeActions,
                            onReorder = { reordering = true },
                            onShowActivity = { showActivity = true },
                            onImportBooking = { showImportBooking = true },
                            onExportCalendar = { exportScope = TripCalendar.Scope.Trip },
                        )
                    }
                },
            )
            Box(Modifier.weight(1f)) {
                if (children.isEmpty()) {
                    StopAgenda(node, state, actions, nodeActions, { day -> onOpenDay(node.id, day) }, onOpenDetail)
                } else {
                    TripOverview(node, state, actions, nodeActions, reordering, onOpenStop, onOpenDetail)
                }
                bookingToast?.let { message ->
                    BookingAddedToast(message, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 16.dp)) {
                        bookingToast = null
                    }
                }
                state.undo?.let { undo ->
                    TripUndoToast(
                        undo.message,
                        actions.undoShrink,
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 72.dp),
                    )
                }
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
        }
        if (showShare) {
            shareSheet(root.id, { showShare = false }) {
                showShare = false
                onLeaveTrip()
            }
        }
        if (showActivity) activitySheet(state.activity) { showActivity = false }
        TripCalendarExporter(exportScope, { exportScope = null }, actions)
        // Import Booking…: always into the whole trip (iOS `showImportBooking`, ViewsTripRootView.swift:353).
        if (showImportBooking) {
            bookingImport(root.id, { bookingToast = it }, { showImportBooking = false })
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
        if (state.alert != null) {
            Prompt(
                stringResource(R.string.trip_move_out_failed_title),
                onDismiss = actions.dismissAlert,
                buttons = { PromptButton(stringResource(R.string.trip_ok), actions.dismissAlert, bold = true) },
            ) { PromptMessage(stringResource(R.string.trip_move_out_offline)) }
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
 * More (iOS `moreMenu`, ViewsTripRootView.swift:262-306; `trip-more`): Trip Details or Stop Details (`trip-details`), Import Booking…
 * (`trip-import-booking`), Add Stop, Reorder
 * Stops, Shift Later Plans (a switch), Activity on a shared trip, Export to Calendar (`trip-export-calendar`, ViewsTripRootView.swift:375),
 * Turn Back into a List (`trip-turn-back`), Move Out of Trip
 * (`trip-move-out`) and Delete Stop.
 */
@Composable
private fun MoreMenu(
    node: ClearList,
    root: ClearList,
    state: TripState,
    actions: TripActions,
    nodeActions: TripNodeActions,
    onReorder: () -> Unit,
    onShowActivity: () -> Unit,
    onImportBooking: () -> Unit,
    onExportCalendar: () -> Unit,
) {
    val startsOpen = LocalTripMoreMenuOpen.current
    var open by remember { mutableStateOf(startsOpen) }
    val access = state.access
    val children = state.children(node.id)
    val details = stringResource(if (node.isStop) R.string.stop_details else R.string.trip_details)
    val importBooking = stringResource(R.string.booking_import_menu)
    val addStop = stringResource(R.string.trip_add_stop)
    val reorder = stringResource(R.string.trip_reorder_stops)
    val shift = stringResource(R.string.settings_shift_later)
    val activity = stringResource(R.string.trip_activity)
    val exportCalendar = stringResource(R.string.trip_export_calendar)
    val turnBack = stringResource(R.string.trip_turn_back)
    val moveOut = stringResource(R.string.trip_move_out)
    val delete = stringResource(R.string.trip_delete_stop)
    val entries =
        buildList {
            // Editors reach the details too (the server keeps the shape to the owner).
            if (access.canEdit) add(MenuEntry(details, "info.circle", tag = "trip-details") { nodeActions.editStop(node) })
            // Import Booking… (M9b §1.2): right after the details, on every node, for anyone who can edit.
            if (access.canEdit) add(MenuEntry(importBooking, "envelope", tag = "trip-import-booking", onClick = onImportBooking))
            if (access.canShape) {
                if (TripTree.canAddChild(node, state.lists)) add(MenuEntry(addStop, "plus") { nodeActions.addStop(node) })
                if (children.size > 1) add(MenuEntry(reorder, "arrow.up.arrow.down.circle", onClick = onReorder))
            }
            add(
                MenuEntry(shift, "arrow.right.to.line", checked = state.shiftLater, tag = "trip-shift-later") {
                    actions.setShiftLater(!state.shiftLater)
                },
            )
            if (root.isSharedRemotely) add(MenuEntry(activity, "clock.arrow.circlepath", onClick = onShowActivity))
            // Export to Calendar (M9b §2.1): after Activity, for every role (the More menu itself is hidden when the trip is read-only).
            add(MenuEntry(exportCalendar, "calendar.badge.plus", tag = "trip-export-calendar", onClick = onExportCalendar))
            if (access.canShape) {
                if (!node.isStop &&
                    children.isEmpty()
                ) {
                    add(MenuEntry(turnBack, "list.bullet", tag = "trip-turn-back") { actions.turnBack(node.id) })
                }
                if (node.isStop && children.isEmpty()) {
                    add(MenuEntry(moveOut, "rectangle.portrait.and.arrow.right", tag = "trip-move-out") { nodeActions.moveOut(node) })
                }
                if (node.isStop) add(MenuEntry(delete, "trash", destructive = true) { nodeActions.deleteStop(node) })
            }
        }
    Box {
        StyleIconButton("ellipsis", stringResource(R.string.trip_more), { open = true }, Modifier.testTag("trip-more"))
        ContextMenu(open, { open = false }, entries)
    }
}

/** "Moved 3 plans to Ideas" with Undo (iOS `TripUndoToast`, :330-355; `trip-undo-message`, `trip-undo`). */
@Composable
internal fun TripUndoToast(
    message: String,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Row(
        modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(10.dp))
            .background(colors.surface, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BasicText(
            message,
            Modifier.weight(1f).semantics {
                liveRegion = LiveRegionMode.Polite
                testTag = "trip-undo-message"
            },
            style = appText(14f, colors.textSecondary),
            maxLines = 2,
        )
        BasicText(
            stringResource(R.string.trip_undo),
            Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onUndo)
                .wrapCenter()
                .testTag("trip-undo"),
            style = appText(14f, tokens.system.blue, FontWeight.SemiBold),
        )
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
    val colors = ClearlistTheme.tokens.colors
    Box(
        modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(10.dp))
            .background(colors.surface, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                testTag = "booking-added"
            },
    ) {
        // The booking's own words (a trip name) are shown as plain text.
        BasicText(message, style = appText(14f, colors.textSecondary), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private const val BOOKING_TOAST_MILLIS = 5_000L

private fun Modifier.wrapCenter(): Modifier = this.padding(vertical = 14.dp)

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
    var exportScope by remember { mutableStateOf<TripCalendar.Scope?>(null) }
    var editingStop by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        TripTopBar(title, onBack, trailing = {
            // Export Day to Calendar (iOS `day-export-calendar`, ViewsTripDayView.swift:112): before Previous and Next, hidden when read-only.
            if (!state.readOnly) {
                StyleIconButton(
                    "calendar.badge.plus",
                    stringResource(R.string.day_export_calendar),
                    { exportScope = TripCalendar.Scope.Day(stop.id, current) },
                    Modifier.testTag("day-export-calendar"),
                )
            }
            StepButton("chevron.left", stringResource(R.string.day_previous), "day-previous", pager.currentPage > 0) { step(-1) }
            StepButton("chevron.right", stringResource(R.string.day_next), "day-next", pager.currentPage < days.size - 1) { step(1) }
        })
        TripDayPages(stop, days, pager, state, actions, onOpenDetail, Modifier.weight(1f), editPlace = { editingStop = true })
        TripCalendarExporter(exportScope, { exportScope = null }, actions)
        if (state.access.showsAddBar) {
            DayQuickAddBar(stop, current, zone, accent) { text, minute -> actions.addPlan(stop.id, text, current, minute) }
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
