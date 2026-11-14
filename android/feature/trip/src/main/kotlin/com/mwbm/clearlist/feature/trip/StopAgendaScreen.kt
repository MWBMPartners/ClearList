package com.mwbm.clearlist.feature.trip

import android.content.ClipData
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.rememberReduceMotion
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.featureslogic.TravelGaps
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripAddBar
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.WeatherText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.openLink
import com.mwbm.clearlist.feature.listdetail.WeatherAttributionRow
import kotlinx.coroutines.launch
import java.util.UUID

/** What a node's cards and menus ask its screen to do (iOS `TripNodeActions`, ViewsTripRootView.swift:136-141). */
internal class TripNodeActions(
    val addStop: (ClearList) -> Unit,
    val editStop: (ClearList) -> Unit,
    val deleteStop: (ClearList) -> Unit,
    val moveOut: (ClearList) -> Unit,
)

/** One row of the agenda, in order: Ideas first, then a header and plans per day. */
private sealed interface AgendaRow {
    val key: String

    data object IdeasHeader : AgendaRow {
        override val key: String = "ideas"
    }

    data class Plan(
        val item: ListItem,
        val idea: Boolean,
    ) : AgendaRow {
        override val key: String = "plan-${item.id}"
    }

    /** The travel gap from [from] to the next live plan [to] (M6). */
    data class Gap(
        val from: ListItem,
        val to: ListItem,
    ) : AgendaRow {
        override val key: String = "gap-${from.id}"
    }

    data object IdeasEmpty : AgendaRow {
        override val key: String = "ideas-empty"
    }

    data class DayHeader(
        val day: String,
        val number: Int,
    ) : AgendaRow {
        override val key: String = "day-$day"
    }

    data class DayEmpty(
        val day: String,
    ) : AgendaRow {
        override val key: String = "empty-$day"
    }
}

/**
 * A stop's screen (iOS `StopAgendaView`, ViewsStopAgendaView.swift:95-340; `stop-agenda`): a day strip pinned above one
 * continuous agenda, Ideas first, then a sticky header per day. Plans drag onto a day header, a chip or the Ideas header
 * (every drag has the card's menu and TalkBack actions), and the add bar adds to the day in view (or to Ideas). The selected chip
 * follows the topmost visible day header, but a chip tap wins until the person scrolls.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StopAgenda(
    node: ClearList,
    state: TripState,
    actions: TripActions,
    nodeActions: TripNodeActions,
    onOpenDay: (String) -> Unit,
    onOpenDetail: (stop: UUID, item: UUID) -> Unit,
    modifier: Modifier = Modifier,
    initialSelectedDay: String? = null,
) {
    val access = state.access
    val days = state.days(node)
    val tripDays = state.tripDays()
    val items = state.items(node.id)
    val zone = state.zone(node)
    val accent = ClearlistTheme.tokens.listBaseColor(node.accentColorHex)
    val weather = state.weather(node)
    val context = LocalContext.current
    // The ideas board's votes (M9c §A6; iOS `StopAgendaView.showsVotes`, `agenda`): a shared trip's Idea cards, by votes first.
    val showsVotes = state.showsVotes(node)
    val tallies = if (showsVotes) state.votes.tallies(node.id) else null
    val ideas = TripPlanEdits.ideas(items, days, tallies)
    val byVotes = showsVotes && ideas.any { !it.isCrossedOut && state.votes.tally(node.id, it.id).count > 0 }
    val rows =
        remember(items, days, tripDays, tallies) {
            buildList {
                add(AgendaRow.IdeasHeader)
                if (ideas.isEmpty()) add(AgendaRow.IdeasEmpty)
                ideas.forEach { add(AgendaRow.Plan(it, true)) }
                days.forEach { day ->
                    add(AgendaRow.DayHeader(day, TripTime.dayNumber(day, tripDays) ?: 1))
                    val plans = TripPlanEdits.plans(items, day)
                    if (plans.isEmpty()) add(AgendaRow.DayEmpty(day))
                    val gapTo = TravelGaps.pairs(plans.map(TripPlanEdits::travelPlan)).associate { it.from to it.to }
                    val byId = plans.associateBy { it.id.toString() }
                    plans.forEach { plan ->
                        add(AgendaRow.Plan(plan, false))
                        gapTo[plan.id.toString()]?.let(byId::get)?.let { next -> add(AgendaRow.Gap(plan, next)) }
                    }
                }
            }
        }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    // A chip tap's selection stands until the person scrolls the agenda themselves.
    var pinned by remember { mutableStateOf(initialSelectedDay) }
    val firstDayIndex = rows.indexOfFirst { it is AgendaRow.DayHeader }
    val topDay by remember(rows) {
        derivedStateOf {
            rows
                .take(listState.firstVisibleItemIndex + 1)
                .filterIsInstance<AgendaRow.DayHeader>()
                .lastOrNull()
                ?.day
        }
    }
    val ideasAtTop by remember(rows) { derivedStateOf { firstDayIndex < 0 || listState.firstVisibleItemIndex < firstDayIndex } }
    val selectedDay = pinned ?: topDay ?: days.firstOrNull()
    val ideasAtTopNow = ideasAtTop && pinned == null
    var text by remember { mutableStateOf("") }
    LaunchedEffect(node.id, state.wantsWeather(node), state.days(node)) { actions.loadWeather(node.id) }
    // Votes (iOS `.task(id: node.id)` through `StopAgendaVotes.opens`): the cached ones show, then they're pulled.
    LaunchedEffect(node.id, state.readOnly) { if (!state.readOnly) actions.votesShown(node.id) }
    val select: (String) -> Unit = { day ->
        pinned = day
        val index = rows.indexOfFirst { it is AgendaRow.DayHeader && it.day == day }
        if (index >= 0) {
            scope.launch { if (reduceMotion) listState.scrollToItem(index) else listState.animateScrollToItem(index) }
        }
    }
    val planActions: (
        ListItem,
        Boolean,
    ) -> PlanActions = { item, _ -> planActions(node, item, state, actions) { onOpenDetail(node.id, item.id) } }
    Column(modifier.fillMaxSize().testTag("stop-agenda")) {
        if (days.isNotEmpty()) {
            DayStrip(
                days,
                selectedDay,
                weather,
                access.allowsDrag,
                select,
                onOpenDay,
            ) { payloads, day -> actions.drop(node.id, payloads, day) }
        }
        // The zone note (or the zone-less note) under the day strip; also on a stop without days (M9b §3.4).
        state.zoneBanner(node, LocalTripNow.current())?.let { banner ->
            TripZoneNote(banner, { nodeActions.editStop(node) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        LazyColumn(
            Modifier
                .weight(1f)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.any { it.pressed }) pinned = null
                        }
                    }
                },
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (days.isEmpty()) item(key = "no-dates") { NoDatesCard(access, onAddDates = { nodeActions.editStop(node) }) }
            if (isEmptyTrip(node, state, days)) item(key = "empty") { EmptyTripCard(access, nodeActions, node) }
            rows.forEach { row ->
                when (row) {
                    AgendaRow.IdeasHeader ->
                        stickyHeader(key = row.key) {
                            IdeasHeader(
                                ideas.size,
                                byVotes,
                                accent,
                                access.allowsDrag,
                            ) { payloads -> actions.drop(node.id, payloads, null) }
                        }
                    AgendaRow.IdeasEmpty ->
                        item(key = row.key) {
                            BasicText(
                                stringResource(R.string.stop_ideas_empty),
                                Modifier.padding(horizontal = 16.dp),
                                style = appText(13f, ClearlistTheme.colors.textSecondary),
                            )
                        }
                    is AgendaRow.Plan ->
                        item(key = row.key) {
                            // An Idea card shows a vote while votes are shown and it isn't crossed out (iOS `card(_:idea:showsVotes:)`).
                            val vote =
                                if (row.idea && showsVotes && !row.item.isCrossedOut) {
                                    val tally = state.votes.tally(node.id, row.item.id)
                                    PlanVoteUi(tally.count, tally.mine) { actions.setVote(node.id, row.item.id, !tally.mine) }
                                } else {
                                    null
                                }
                            PlanCard(
                                row.item,
                                zone,
                                state.deviceZone,
                                accent,
                                access,
                                planActions(row.item, row.idea),
                                state.crossOutGesture,
                                // A re-sort moves the cards (iOS `.animation(.snappy)`, none with Reduce Motion).
                                Modifier.padding(horizontal = 16.dp).then(if (reduceMotion) Modifier else Modifier.animateItem()),
                                isIdea = row.idea,
                                vote = vote,
                            )
                        }
                    is AgendaRow.Gap -> item(key = row.key) { TravelGapRow(row.from, row.to, node, zone, state, actions) }
                    is AgendaRow.DayHeader ->
                        stickyHeader(key = row.key) {
                            DayHeader(row.number, row.day, weather[row.day], access.allowsDrag, { onOpenDay(row.day) }) { payloads ->
                                actions.drop(node.id, payloads, row.day)
                            }
                        }
                    is AgendaRow.DayEmpty ->
                        item(key = row.key) {
                            BasicText(
                                stringResource(R.string.day_empty),
                                Modifier.padding(horizontal = 16.dp).testTag("day-empty-${row.day}"),
                                style = appText(13f, ClearlistTheme.colors.textSecondary),
                            )
                        }
                }
            }
            // Apple's mark and "Other data sources" under the days whose weather the chips and headers show: WeatherKit's attribution
            // rule is wherever its data is shown (iOS `WeatherAttributionRow(attribution:).padding(.top, 8)`,
            // ViewsStopAgendaView.swift:264-265; M9b T11).
            val weatherUi = state.weatherUi(node)
            weatherUi?.forecast?.attribution?.takeIf { weather.isNotEmpty() }?.let { attribution ->
                item(key = "weather-attribution") {
                    Box(Modifier.padding(top = 8.dp)) {
                        WeatherAttributionRow(attribution, weatherUi.mark(ClearlistTheme.tokens.darkMode)) { context.openLink(it) }
                    }
                }
            }
            // "Updated 14:05" when the forecast the day chips show is no longer fresh (iOS `StopWeather.updated`, M9b T7a).
            weatherUi?.updated?.takeIf { weather.isNotEmpty() }?.let { updated ->
                item(key = "weather-updated") {
                    BasicText(
                        WeatherText.updated(updated, state.now, state.deviceZone),
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("weather-updated"),
                        style = appText(13f, ClearlistTheme.colors.textTertiary),
                    )
                }
            }
            item(key = "end") { Spacer(Modifier.height(8.dp)) }
        }
        if (access.showsAddBar) {
            PlanAddBar(
                text,
                { text = it },
                TripAddBar.placeholder(selectedDay, days, ideasAtTopNow),
                "add-plan",
                accent,
            ) {
                val target = TripAddBar.targetDay(selectedDay, days, ideasAtTopNow)
                if (actions.addPlan(node.id, text, target, null)) text = ""
            }
        }
    }
}

/** The actions a plan card takes on [stop]'s plans (iOS `TripPlanOps.actions`, ViewsTripRootView.swift:119-131). */
internal fun planActions(
    stop: ClearList,
    item: ListItem,
    state: TripState,
    actions: TripActions,
    open: () -> Unit,
): PlanActions {
    val items = state.items(stop.id)
    return PlanActions(
        open = open,
        toggleCheck = { actions.toggleCheck(stop.id, item.id) },
        toggleCrossOut = { actions.toggleCrossOut(stop.id, item.id) },
        moveToDay = { actions.moveToDay(stop.id, item.id, it) },
        moveToIdeas = { actions.moveToDay(stop.id, item.id, null) },
        moveToStop = { actions.moveToStop(stop.id, item.id, it.id) },
        delete = { actions.delete(stop.id, item.id) },
        days = state.days(stop),
        stops = state.otherStops(stop),
        moveEarlier = if (TripPlanEdits.canShift(items, item.id, -1)) ({ actions.shift(stop.id, item.id, -1) }) else null,
        moveLater = if (TripPlanEdits.canShift(items, item.id, 1)) ({ actions.shift(stop.id, item.id, 1) }) else null,
    )
}

private fun isEmptyTrip(
    node: ClearList,
    state: TripState,
    days: List<String>,
): Boolean =
    !node.isStop &&
        state.children(node.id).isEmpty() &&
        days.isEmpty() &&
        com.mwbm.clearlist.core.featureslogic.EventPlace
            .effective(node) == null &&
        state.items(node.id).isEmpty()

// Day strip

/** The day chips, pinned above the agenda (iOS `DayStrip`, :355-384; `day-strip`). */
@Composable
private fun DayStrip(
    days: List<String>,
    selected: String?,
    weather: Map<String, TripText.DayWeather>,
    canDrop: Boolean,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDrop: (List<String>, String?) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    val scroll = rememberScrollState()
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .testTag("day-strip")
            .horizontalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        days.forEach { day -> DayChip(day, day == selected, weather[day], canDrop, { onSelect(day) }, { onOpen(day) }) { onDrop(it, day) } }
    }
}

/**
 * One day (iOS `DayChip`, :386-449; `day-chip-<date>`): the weekday, the day number and the day's weather symbol, the selected one
 * on the accent. A tap scrolls to the day; a long press opens it. One element for TalkBack: "Sunday 2 June, Clear, high 22°",
 * with Open Day as its other action.
 */
@Composable
private fun DayChip(
    day: String,
    isSelected: Boolean,
    weather: TripText.DayWeather?,
    canDrop: Boolean,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
    onDrop: (List<String>) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    val accent = colors.accent
    var targeted by remember { mutableStateOf(false) }
    val label = TripText.dayLabel(day, weather)
    val hint = stringResource(R.string.day_chip_hint)
    val openAction = stringResource(R.string.day_open_action)
    val density = LocalDensity.current
    val symbolBox = with(density) { 16.sp.toDp() * SYMBOL_BOX }
    Column(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(
                if (isSelected) {
                    accent
                } else if (targeted) {
                    accent.copy(alpha = 0.3f)
                } else {
                    accent.copy(alpha = 0.1f)
                },
                RoundedCornerShape(12.dp),
            ).planDropTarget(canDrop, { targeted = it }, onDrop)
            .combinedClickable(onClickLabel = hint, onClick = onSelect, onLongClickLabel = openAction, onLongClick = onOpen)
            .clearAndSetSemantics {
                testTag = "day-chip-$day"
                contentDescription = label
                role = Role.Button
                selected = isSelected
                onClick(hint) {
                    onSelect()
                    true
                }
                customActions = listOf(CustomAccessibilityAction(openAction) { true.also { onOpen() } })
            }.padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        BasicText(
            TripText.weekday(day),
            style = appText(12f, if (isSelected) Color.White else colors.textSecondary, FontWeight.SemiBold),
            maxLines = 1,
        )
        BasicText(
            TripText.dayOfMonth(day),
            style = appNumber(20f, if (isSelected) Color.White else colors.text, FontWeight.SemiBold),
            maxLines = 1,
        )
        if (weather != null) {
            // The symbol on the selected chip is white on the accent; elsewhere its own colour (visible on the pale chip).
            Symbol(weather.symbol, 16f, if (isSelected) Color.White else weatherTint(weather.symbol))
        } else {
            Spacer(Modifier.requiredSize(symbolBox))
        }
    }
}

private const val SYMBOL_BOX = 1.25f

// Headers

/** The Ideas header: "Ideas" and its count, a drop target for "Move to Ideas" (iOS `ideasHeader`, :271-290; `stop-ideas`). */
@Composable
private fun IdeasHeader(
    count: Int,
    byVotes: Boolean,
    accent: Color,
    canDrop: Boolean,
    onDrop: (List<String>) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    var targeted by remember { mutableStateOf(false) }
    val label = stringResource(if (byVotes) R.string.stop_ideas_label_by_votes else R.string.stop_ideas_label, count)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (targeted) accent.copy(alpha = 0.2f) else colors.canvas)
            .planDropTarget(canDrop, { targeted = it }, onDrop)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clearAndSetSemantics {
                testTag = "stop-ideas"
                contentDescription = label
                heading()
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(stringResource(R.string.stop_ideas), style = appText(15f, colors.text, FontWeight.SemiBold))
        BasicText("$count", style = appText(15f, colors.textSecondary))
        if (byVotes) {
            // As on iOS, the header is one element, so this tag is in the code but not in the semantics tree: tests read the label.
            Spacer(Modifier.weight(1f))
            BasicText(
                stringResource(R.string.stop_ideas_by_votes),
                Modifier.testTag("stop-ideas-sorted"),
                style = appText(13f, colors.textSecondary),
            )
        }
    }
}

/**
 * A day's sticky header (iOS `DayHeader`, :451-507): "Day 2 · Sun 2 Jun", the day's weather symbol and high, and the open button
 * (`day-open-<date>`, "Open Day 2"), on the surface so rows scroll under it; a drop target. A header for TalkBack: "Day 2, Sunday 2
 * June, Clear, high 22°".
 */
@Composable
private fun DayHeader(
    number: Int,
    day: String,
    weather: TripText.DayWeather?,
    canDrop: Boolean,
    onOpen: () -> Unit,
    onDrop: (List<String>) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    var targeted by remember { mutableStateOf(false) }
    val label = TripText.dayHeaderLabel(number, day, weather)
    val open = stringResource(R.string.day_open, number)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (targeted) colors.accent.copy(alpha = 0.25f) else colors.surface)
            .planDropTarget(canDrop, { targeted = it }, onDrop)
            .padding(start = 16.dp, end = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The weather drops to a second line when the title leaves no room for it (large text).
        androidx.compose.foundation.layout.FlowRow(
            Modifier
                .weight(1f)
                .padding(vertical = 8.dp)
                .clearAndSetSemantics {
                    testTag = "day-header-$day"
                    contentDescription = label
                    heading()
                },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(TripText.dayTitle(number, day), style = appText(15f, colors.text, FontWeight.SemiBold))
            if (weather != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("·", style = appText(15f, colors.textSecondary))
                    Symbol(weather.symbol, 15f, weatherTint(weather.symbol))
                    BasicText(weather.high, style = appNumber(15f, colors.textSecondary))
                }
            }
        }
        Box(
            Modifier
                .size(48.dp)
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics {
                    testTag = "day-open-$day"
                    contentDescription = open
                },
            contentAlignment = Alignment.Center,
        ) { Symbol("chevron.right.circle", 22f, colors.text) }
    }
}

// Cards

@Composable
private fun NoDatesCard(
    access: TripAccess,
    onAddDates: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .background(colors.surface, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(stringResource(R.string.stop_no_dates), Modifier.weight(1f), style = appText(15f, colors.text))
        if (access.canShape) {
            OutlinedButton(
                onAddDates,
                Modifier.testTag("stop-add-dates"),
            ) { Text(stringResource(R.string.stop_add_dates), color = colors.accent) }
        }
    }
}

/** The empty trip's card: where and when (iOS `emptyCard`, :292-316; `trip-empty`). */
@Composable
private fun EmptyTripCard(
    access: TripAccess,
    nodeActions: TripNodeActions,
    node: ClearList,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .background(colors.surface, RoundedCornerShape(12.dp))
            .padding(12.dp)
            .semantics(mergeDescendants = false) { testTag = "trip-empty" },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(stringResource(R.string.trip_empty_title), style = appText(17f, colors.text, FontWeight.SemiBold))
        BasicText(stringResource(R.string.trip_empty_message), style = appText(15f, colors.textSecondary))
        if (access.canShape) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ nodeActions.editStop(node) }, Modifier.testTag("trip-add-details")) {
                    Text(stringResource(R.string.trip_add_details), color = colors.accent)
                }
                OutlinedButton({ nodeActions.addStop(node) }, Modifier.testTag("trip-add-stop")) {
                    Text(stringResource(R.string.trip_add_stop), color = colors.accent)
                }
            }
        }
    }
}

// Add bar

/**
 * The add bar's field in the lists' style, for plans (iOS `PlanAddBar`, :54-101): a plus, a field with its placeholder, and a trailing
 * slot (the Day screen's time button). Done on the keyboard submits.
 */
@Composable
internal fun PlanAddBar(
    text: String,
    onText: (String) -> Unit,
    placeholder: String,
    tag: String,
    accent: Color,
    trailing: @Composable () -> Unit = {},
    onSubmit: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(if (tokens.style == com.mwbm.clearlist.core.designsystem.ClearlistStyle.COMPACT) 12.dp else 100.dp)
    Box(Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(colors.field, shape)
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.padding(end = 2.dp), contentAlignment = Alignment.Center) { Symbol("plus", 17f, accent) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) BasicText(placeholder, style = appText(16f, colors.textTertiary), maxLines = 1)
                androidx.compose.foundation.text.BasicTextField(
                    text,
                    onText,
                    Modifier.fillMaxWidth().testTag(tag),
                    textStyle = appText(16f, colors.text),
                    singleLine = true,
                    cursorBrush =
                        androidx.compose.ui.graphics
                            .SolidColor(accent),
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                        ),
                    keyboardActions =
                        androidx.compose.foundation.text
                            .KeyboardActions(onDone = { onSubmit() }),
                )
            }
            trailing()
        }
    }
}

// Drag and drop

/**
 * A drop target for plans (iOS `.dropDestination(for: String.self)`): the text of a drag, [onDrop] receiving its lines (a plan's
 * payload is `clearlist-plan:<uuid>`); [onTarget] says while a drag is over it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.planDropTarget(
    enabled: Boolean,
    onTarget: (Boolean) -> Unit,
    onDrop: (List<String>) -> Boolean,
): Modifier {
    if (!enabled) return this
    val latestTarget by androidx.compose.runtime.rememberUpdatedState(onTarget)
    val latestDrop by androidx.compose.runtime.rememberUpdatedState(onDrop)
    val target =
        remember {
            object : DragAndDropTarget {
                override fun onEntered(event: DragAndDropEvent) = latestTarget(true)

                override fun onExited(event: DragAndDropEvent) = latestTarget(false)

                override fun onEnded(event: DragAndDropEvent) = latestTarget(false)

                override fun onDrop(event: DragAndDropEvent): Boolean {
                    latestTarget(false)
                    val clip: ClipData = event.toAndroidDragEvent().clipData ?: return false
                    val payloads = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }
                    return latestDrop(payloads.filter { PlanDrag.plan(it) != null })
                }
            }
        }
    return dragAndDropTarget(shouldStartDragAndDrop = { event -> event.mimeTypes().any { it.startsWith("text/") } }, target = target)
}
