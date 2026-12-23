package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.LiveFlipClock
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripCountdown
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripToday
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.WeatherConditions
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.platform.openLink
import com.mwbm.clearlist.feature.listdetail.WeatherDaySheet
import com.mwbm.clearlist.feature.listdetail.WeatherStrip
import com.mwbm.clearlist.feature.listdetail.longPressMenu
import java.util.UUID

/**
 * The trip overview (iOS `TripOverviewView`, ViewsTripOverviewView.swift:12-115; `trip-overview`): the header with the flip-clock
 * countdown and the weather, a vertical timeline of stop cards (sub-stops smaller, indented 24 dp), Add Stop for the owner, and
 * the plans that sit in no stop.
 */
@Composable
internal fun TripOverview(
    node: ClearList,
    state: TripState,
    actions: TripActions,
    nodeActions: TripNodeActions,
    reordering: Boolean,
    onOpenStop: (UUID) -> Unit,
    onOpenDetail: (stop: UUID, item: UUID) -> Unit,
    modifier: Modifier = Modifier,
) {
    val access = state.access
    val accent = ClearlistTheme.tokens.listBaseColor(node.accentColorHex)
    val stops = state.children(node.id)
    val plans = TripPlanEdits.plans(state.items(node.id)).sortedWith(compareBy({ it.sortOrder }, { it.id.toString() }))
    val hubCards = LocalTripHubCards.current
    LazyColumn(
        modifier.fillMaxSize().testTag("trip-overview"),
        contentPadding =
            androidx.compose.foundation.layout
                .PaddingValues(horizontal = 16.dp, vertical = 0.dp),
    ) {
        item(key = "header") { TripHeader(node, state, actions, accent, onOpenStop) }
        if (hubCards != null) item(key = "trip-hub") { hubCards(Modifier.padding(bottom = 12.dp)) }
        stops.forEach { stop ->
            item(key = "stop-${stop.id}") {
                TimelineRow(
                    stop,
                    0.dp,
                    state,
                    accent,
                    access,
                    reordering,
                    stops.first().id == stop.id,
                    stops.last().id == stop.id,
                    actions,
                    nodeActions,
                    onOpenStop,
                )
            }
            val subs = state.children(stop.id)
            subs.forEach { sub ->
                item(key = "stop-${sub.id}") {
                    TimelineRow(
                        sub,
                        SUB_STOP_INDENT,
                        state,
                        accent,
                        access,
                        reordering,
                        subs.first().id == sub.id,
                        subs.last().id == sub.id,
                        actions,
                        nodeActions,
                        onOpenStop,
                    )
                }
            }
        }
        item(key = "add") {
            if (access.showsAddStop && !reordering && TripTree.canAddChild(node, state.lists)) {
                Row(
                    Modifier
                        .heightIn(min = 48.dp)
                        .padding(top = 4.dp)
                        .testTag("trip-add-stop")
                        .semantics(mergeDescendants = true) { role = Role.Button }
                        .clickable { nodeActions.addStop(node) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Symbol("plus.circle.fill", 20f, accent)
                    // On a stop's own overview these are its sub-stops, as its card's menu calls them.
                    BasicText(
                        stringResource(if (node.isStop) R.string.trip_add_substop else R.string.trip_add_stop),
                        style = appText(17f, accent, FontWeight.SemiBold),
                    )
                }
            } else if (access.showsOwnerOnlyNote) {
                BasicText(
                    stringResource(R.string.trip_owner_only),
                    Modifier.padding(top = 8.dp).testTag("trip-owner-only"),
                    style = appText(13f, ClearlistTheme.colors.textSecondary),
                )
            }
        }
        if (plans.isNotEmpty()) {
            item(key = "not-in-stop") {
                BasicText(
                    stringResource(R.string.trip_not_in_stop),
                    Modifier.padding(top = 20.dp, bottom = 6.dp).testTag("trip-not-in-stop").semantics { heading() },
                    style = appText(15f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold),
                )
            }
            plans.forEach { item ->
                item(key = "plan-${item.id}") {
                    PlanCard(
                        item,
                        state.zone(node),
                        state.deviceZone,
                        accent,
                        access,
                        planActions(node, item, state, actions) { onOpenDetail(node.id, item.id) },
                        state.crossOutGesture,
                        Modifier.padding(bottom = 8.dp),
                    )
                }
            }
        }
        item(key = "end") {
            androidx.compose.foundation.layout
                .Spacer(Modifier.height(24.dp))
        }
    }
}

private val SUB_STOP_INDENT = 24.dp

// Header

/**
 * The header (iOS `TripHeader`, :112-172; `trip-header`): the node's name, its span, the flip-clock countdown before departure
 * ("until the trip", `trip-countdown`) or "Day n of total" during it (`trip-progress`), and the weather summary (`trip-weather`).
 * During the trip, when a stop is on today, "Day n of total" leads to it: "Today in Rome" under it, one tap (`trip-today`, F2 §2.3).
 */
@Composable
private fun TripHeader(
    node: ClearList,
    state: TripState,
    actions: TripActions,
    accent: Color,
    onOpenStop: (UUID) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val zone = state.zone(node)
    val tripDays = state.tripDays()
    val first = tripDays.firstOrNull()
    val target = TripCountdown.target(first, state.startsOnFirstDay(first), zone)
    val now = LocalTripNow.current()
    val phase = TripCountdown.phase(target, tripDays, TripTime.localDate(now, zone), now)
    var weatherDay by remember { mutableStateOf<WeatherDay?>(null) }
    val context = LocalContext.current
    val dark = ClearlistTheme.tokens.darkMode
    val ui = state.weatherUi(node)
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp).semantics {
            testTag = "trip-header"
        },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(node.name, Modifier.semantics { heading() }, style = appText(28f, colors.text, FontWeight.Bold))
        if (first != null) BasicText(TripText.dayRange(first, tripDays.last()), style = appText(15f, colors.textSecondary))
        when (phase) {
            is TripCountdown.Phase.Before ->
                Column(Modifier.testTag("trip-countdown"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LiveFlipClock(phase.target, accent, clock = LocalTripNow.current)
                    BasicText(stringResource(R.string.trip_countdown_label), style = appText(13f, colors.textSecondary))
                }
            is TripCountdown.Phase.During -> {
                val progress = stringResource(R.string.trip_progress, phase.day, phase.total)
                val today = TripToday.stop(node.id, state.lists, now, state.deviceZone)
                if (today != null) {
                    TodayRow(progress, today) { onOpenStop(today.id) }
                } else {
                    BasicText(progress, Modifier.testTag("trip-progress"), style = appText(17f, colors.text, FontWeight.SemiBold))
                }
            }
            TripCountdown.Phase.After -> Unit
        }
        if (ui != null) {
            Box(Modifier.testTag("trip-weather")) {
                WeatherStrip(
                    ui,
                    accent,
                    dark,
                    { request, isDark -> actions.loadWeatherFor(request, isDark) },
                    { context.openLink(it) },
                    onSelect = { weatherDay = it },
                    deviceZone = state.deviceZone,
                    now = state.now,
                )
            }
        }
    }
    val selected = weatherDay
    if (selected != null && ui != null) {
        WeatherDaySheet(
            selected,
            ui,
            dark,
            hours = { request, date -> actions.weatherHours(request, date) },
            openLink = { context.openLink(it) },
            onDismiss = { weatherDay = null },
        )
    }
}

/**
 * "Day 3 of 7" over "Today in Rome", with a chevron: one tap from the overview to today's stop (F2 §2.3; iOS `TripHeader`'s
 * `trip-today` link). Read as one button, "Day 3 of 7, Today in Rome", TalkBack offering "open today's stop" (iOS's hint
 * "Opens today's stop").
 */
@Composable
private fun TodayRow(
    progress: String,
    stop: ClearList,
    onOpen: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val todayIn = stringResource(R.string.trip_today_in, stop.name)
    val hint = stringResource(R.string.trip_today_hint)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .clickable(role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .clearAndSetSemantics {
                testTag = "trip-today"
                contentDescription = "$progress, $todayIn"
                role = Role.Button
                onClick(hint) {
                    onOpen()
                    true
                }
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(progress, style = appText(17f, colors.text, FontWeight.SemiBold))
            BasicText(todayIn, style = appText(15f, colors.textSecondary))
        }
        Symbol("chevron.right", 13f, colors.textTertiary)
    }
}

// Timeline

/** A stop's card on the timeline: a 10 dp dot, a 2 dp rule at 30% accent, and the card (iOS `timelineRow`, :55-70). */
@Composable
private fun TimelineRow(
    stop: ClearList,
    indent: androidx.compose.ui.unit.Dp,
    state: TripState,
    accent: Color,
    access: TripAccess,
    reordering: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    actions: TripActions,
    nodeActions: TripNodeActions,
    onOpenStop: (UUID) -> Unit,
) {
    Row(Modifier.padding(start = indent, bottom = 12.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(10.dp).fillMaxHeight().clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.padding(top = 20.dp).size(10.dp).background(accent, CircleShape))
            Box(Modifier.width(2.dp).weight(1f).background(accent.copy(alpha = 0.3f)))
        }
        StopCard(stop, state, access, reordering, isFirst, isLast, actions, nodeActions, onOpenStop, Modifier.weight(1f))
    }
}

/**
 * A stop's card (iOS `StopCard`, :174-330; `stop-card-<uuid>`): the name, the dates, up to four weather symbols with highs (only for
 * stops under way or starting within 14 days), "12 plans" and "2 stops". Tap opens the stop; the owner's long-press menu edits, adds a
 * sub-stop, moves, moves out or deletes it. Reordering swaps the tap for up and down buttons.
 */
@Composable
private fun StopCard(
    stop: ClearList,
    state: TripState,
    access: TripAccess,
    reordering: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    actions: TripActions,
    nodeActions: TripNodeActions,
    onOpenStop: (UUID) -> Unit,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    val uuid = stop.id.toString().lowercase()
    val days = state.days(stop)
    val planCount = state.planCount(stop)
    val subStops = state.children(stop.id).size
    val dates = days.firstOrNull()?.let { TripText.dayRange(it, days.last()) }
    val label =
        buildList {
            add(stop.name)
            dates?.let(::add)
            add(TripText.planCount(planCount))
            if (subStops > 0) add(TripText.stopCount(subStops))
        }.joinToString(", ")
    val hint = stringResource(R.string.stop_card_hint)
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(stop.id, state.wantsWeather(stop), days) { if (state.wantsWeather(stop)) actions.loadWeather(stop.id) }
    val weather = if (state.wantsWeather(stop)) state.cardWeather(stop) else emptyList()
    val menu = stopMenu(stop, state, isFirst, isLast, actions, nodeActions)
    val card: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(12.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(stop.name, style = appText(17f, colors.text, FontWeight.SemiBold))
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (dates != null) BasicText(dates, style = appText(15f, colors.textSecondary))
                WeatherRow(weather, state)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(TripText.planCount(planCount), style = appText(13f, colors.textSecondary))
                if (subStops > 0) {
                    BasicText("·", style = appText(13f, colors.textSecondary))
                    BasicText(TripText.stopCount(subStops), style = appText(13f, colors.textSecondary))
                }
            }
        }
    }
    if (reordering) {
        Row(modifier.testTag("stop-card-$uuid"), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { card() }
            Column {
                ReorderButton("arrow.up", stringResource(R.string.trip_move_stop_up, stop.name), !isFirst) { actions.move(stop.id, true) }
                ReorderButton(
                    "arrow.down",
                    stringResource(R.string.trip_move_stop_down, stop.name),
                    !isLast,
                ) { actions.move(stop.id, false) }
            }
        }
    } else {
        Box(modifier) {
            Box(
                Modifier
                    .longPressMenu(access.showsStopMenu && menu.isNotEmpty()) { menuOpen = true }
                    .clearAndSetSemantics {
                        testTag = "stop-card-$uuid"
                        contentDescription = label
                        role = Role.Button
                        onClick(hint) {
                            onOpenStop(stop.id)
                            true
                        }
                    }.clickable { onOpenStop(stop.id) },
            ) { card() }
            ContextMenu(menuOpen, { menuOpen = false }, menu)
        }
    }
}

@Composable
private fun ReorderButton(
    symbol: String,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Box(
        Modifier
            .size(48.dp)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, 17f, if (enabled) colors.text else colors.textTertiary) }
}

@Composable
private fun WeatherRow(
    days: List<WeatherDay>,
    state: TripState,
) {
    val colors = ClearlistTheme.colors
    if (days.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        days.forEach { day ->
            val symbol = WeatherConditions.symbol(day.condition)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(symbol, 14f, weatherTint(symbol))
                BasicText(
                    com.mwbm.clearlist.core.featureslogic.TemperatureText
                        .degrees(day.highC, state.fahrenheit),
                    style = appNumber(12f, colors.textSecondary, FontWeight.Medium),
                )
            }
        }
    }
}

/** The stop card's menu (iOS `StopCard.menu`), named as the stop's own More menu names the same actions; Delete last and alone. */
@Composable
private fun stopMenu(
    stop: ClearList,
    state: TripState,
    isFirst: Boolean,
    isLast: Boolean,
    actions: TripActions,
    nodeActions: TripNodeActions,
): List<MenuEntry> {
    val details = stringResource(R.string.stop_details_menu)
    val addSub = stringResource(R.string.trip_add_substop_menu)
    val addStay = stringResource(R.string.trip_add_stay)
    val up = stringResource(R.string.trip_move_up)
    val down = stringResource(R.string.trip_move_down)
    val out = stringResource(R.string.trip_move_out)
    val delete = stringResource(R.string.trip_delete_stop)
    val subStops = state.children(stop.id).size
    return buildList {
        add(MenuEntry(details, "info.circle") { nodeActions.editStop(stop) })
        if (state.offersStay(stop)) add(MenuEntry(addStay, "bed.double") { nodeActions.addStay(stop) })
        if (TripTree.canAddChild(stop, state.lists)) add(MenuEntry(addSub, "plus") { nodeActions.addStop(stop) })
        // Moving, a section of its own (iOS `Section`).
        if (!isFirst) add(MenuEntry(up, "arrow.up", divided = true) { actions.move(stop.id, true) })
        if (!isLast) add(MenuEntry(down, "arrow.down", divided = isFirst) { actions.move(stop.id, false) })
        if (subStops == 0) {
            add(MenuEntry(out, "rectangle.portrait.and.arrow.right", divided = isFirst && isLast) { nodeActions.moveOut(stop) })
        }
        add(MenuEntry(delete, "trash", destructive = true, divided = true) { nodeActions.deleteStop(stop) })
    }
}
