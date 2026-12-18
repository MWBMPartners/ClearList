package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.DayMap
import com.mwbm.clearlist.core.featureslogic.DayMapLayout
import com.mwbm.clearlist.core.featureslogic.DayMapPin
import com.mwbm.clearlist.core.featureslogic.IdeaSuggestions
import com.mwbm.clearlist.core.featureslogic.TravelGaps
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripAiPlacement
import com.mwbm.clearlist.core.featureslogic.TripAiRow
import com.mwbm.clearlist.core.featureslogic.TripDayRows
import com.mwbm.clearlist.core.featureslogic.TripNowNext
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The Day screen's body: one page per day of [stop] (iOS `TripDayContent` pages and `DayPage`, ViewsTripDayView.swift:55-215). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TripDayPages(
    stop: ClearList,
    days: List<String>,
    pager: androidx.compose.foundation.pager.PagerState,
    state: TripState,
    actions: TripActions,
    onOpenDetail: (stop: UUID, item: UUID) -> Unit,
    modifier: Modifier = Modifier,
    /** The zone-less note's "Add a Place": opens the stop's details. */
    editPlace: () -> Unit = {},
) {
    // AI suggestions (AI trips A2; iOS `.tripAIVisible`): the trip's state is read and polled while the Day screen shows.
    TripAiVisibility(actions.ai)
    HorizontalPager(pager, modifier.fillMaxSize().testTag("trip-day"), key = { days[it] }) { page ->
        // Only the page on screen asks for travel times: a neighbouring page doesn't fetch ahead (iOS `isCurrent`).
        DayPage(stop, days[page], state, actions, onOpenDetail, active = pager.currentPage == page, editPlace = editPlace)
    }
}

/** One day: Now and next, the rows on a time rail, free-time and overlap notes (iOS `DayPage`, :125-215; `day-page-<date>`). */
@Composable
private fun DayPage(
    stop: ClearList,
    day: String,
    state: TripState,
    actions: TripActions,
    onOpenDetail: (stop: UUID, item: UUID) -> Unit,
    active: Boolean,
    editPlace: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val access = state.access
    val zone = state.zone(stop)
    val accent = ClearlistTheme.tokens.listBaseColor(stop.accentColorHex)
    val plans = TripPlanEdits.plans(state.items(stop.id), day)
    val rows = plans.map(TripPlanEdits::rowPlan)
    val overlaps = TripDayRows.overlaps(rows)
    val free = TripDayRows.freeTime(rows)
    // The next live plan of each plan with a gap: a crossed-out plan between is skipped, as the rules do (iOS `gapTo`).
    val gapTo = TravelGaps.pairs(plans.map(TripPlanEdits::travelPlan)).associate { it.from to it.to }
    val byId = plans.associateBy { it.id.toString() }
    // AI drafts of this stop (AI trips A2): worked out once per change of the state, never per scroll or pager move.
    val drafts = remember(state.ai.state, stop.id) { state.ai.drafts(stop.id) }
    val timedDrafts = drafts.any { it.dayDate == day && it.startAt != null }
    val aiRows = remember(plans, drafts, day) { TripAiPlacement.rows(plans.map(TripPlanEdits::timedPlan), drafts, day) }
    val railWidth = with(LocalDensity.current) { RAIL_SP.sp.toDp() }
    val now = LocalTripNow.current()
    val leavePrompt = LocalLeavePrompt.current
    val haptics = rememberClearlistHaptics()
    LazyColumn(
        Modifier.fillMaxSize().testTag("day-page-$day"),
        contentPadding =
            androidx.compose.foundation.layout
                .PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        // The zone note is the first row, above "Now and next" (iOS `DayPage`, ViewsTripDayView.swift:207-211).
        state.zoneBanner(stop, now)?.let { banner ->
            item(key = "zone-note") { TripZoneNote(banner, editPlace, Modifier.padding(bottom = 4.dp)) }
        }
        if (TripTime.localDate(now, zone) == day) {
            // "Know when to leave": the first row, above Now and next, on the page on screen only (iOS `isCurrent`).
            if (active) {
                item(key = "leave-prompt") { leavePrompt(LeavePromptRule.hasUpcomingTimedPlan(plans, now)) }
            }
            item(key = "now-next") {
                NowNextBanner(
                    plans.map(TripPlanEdits::timedPlan),
                    zone,
                    Modifier.padding(bottom = 8.dp),
                    pins = DayMap.pins(plans.map(::dayMapPlan), state.defaultTravelMode),
                )
            }
        }
        if (plans.isEmpty()) {
            item(key = "empty") {
                BasicText(
                    stringResource(R.string.day_empty),
                    Modifier.padding(vertical = 8.dp).testTag("day-empty-$day"),
                    style = appText(15f, colors.textSecondary),
                )
            }
            // F4 §3: up to three of the stop's ideas, one tap from this day, for people who can edit (iOS `DayPage`).
            val offered =
                if (access.canEdit) IdeaSuggestions.pick("", TripPlanEdits.ideas(state.items(stop.id), state.days(stop))) else emptyList()
            if (offered.isNotEmpty()) {
                item(key = "day-ideas") {
                    IdeaSuggestionRow(offered, day, accent, tag = "day-ideas-$day", chipTag = "day-idea-$day-", inset = 0.dp) { idea ->
                        haptics(ClearlistHaptic.SUCCESS)
                        actions.planIdea(stop.id, idea.id, day, null)
                    }
                }
            }
        }
        // The stop's AI drafts: Accept Day and the rest above the day's timed ones, each among the plans by time (AI trips A2).
        if (timedDrafts) {
            item(key = "ai-day-actions") { TripAiDayActions(state, stop.id, day, accent, inset = 0.dp) }
        }
        items(aiRows, key = { row ->
            when (row) {
                is TripAiRow.Draft -> "ai-draft-${row.draft.id}"
                is TripAiRow.Plan -> "plan-${row.id}"
            }
        }) { row ->
            if (row is TripAiRow.Draft) {
                TripAiDraftRow(row.draft, state, zone, accent, inset = 0.dp)
                return@items
            }
            val item = byId[(row as TripAiRow.Plan).id] ?: return@items
            val index = plans.indexOf(item)
            val planActions = planActions(stop, item, state, actions) { onOpenDetail(stop.id, item.id) }
            val done = stringResource(if (item.isChecked) R.string.swipe_not_done else R.string.swipe_done)
            val delete = stringResource(R.string.plan_delete)
            val ideas = stringResource(R.string.plan_move_to_ideas)
            val system = ClearlistTheme.tokens.system
            Column(
                Modifier.planDropTarget(access.canEdit, {}) { payloads ->
                    val dragged = payloads.firstNotNullOfOrNull(com.mwbm.clearlist.core.featureslogic.PlanDrag::plan)
                    val from = plans.indexOfFirst { it.id == dragged }
                    if (dragged != null && from >= 0 && from != index) {
                        actions.reorder(stop.id, day, dragged, index)
                        true
                    } else {
                        false
                    }
                },
            ) {
                // A full swipe would collide with the pager's page swipe: the rows' swipes only reveal their buttons.
                SwipeActionsRow(
                    leading =
                        if (access.canEdit) {
                            listOf(
                                SwipeAction(
                                    done,
                                    if (item.isChecked) "arrow.uturn.backward" else "checkmark.circle.fill",
                                    if (item.isChecked) system.blue else system.green,
                                ) {
                                    actions.toggleCheck(stop.id, item.id)
                                },
                            )
                        } else {
                            emptyList()
                        },
                    trailing =
                        if (access.canEdit) {
                            listOf(
                                SwipeAction(delete, "trash", system.red) { actions.delete(stop.id, item.id) },
                                SwipeAction(ideas, "lightbulb", system.orange) { actions.moveToDay(stop.id, item.id, null) },
                            )
                        } else {
                            emptyList()
                        },
                    allowsFullSwipeLeading = false,
                    allowsFullSwipeTrailing = false,
                ) {
                    PlanRailRow(item, zone, state.deviceZone, accent, access, railWidth, overlaps[item.id.toString()], planActions, state)
                }
                free[item.id.toString()]?.let { minutes -> FreeTimeRow(item.id, minutes, railWidth) }
                gapTo[item.id.toString()]?.let(byId::get)?.let { next ->
                    TravelGapRow(item, next, stop, zone, state, actions, leading = railWidth + RAIL_GAP_LEADING, active = active)
                }
            }
        }
        item(key = "end") { Spacer(Modifier.height(8.dp)) }
    }
}

private const val RAIL_SP = 56f

/** The dot's 10 dp and the two 8 dp gaps beside it: where the cards start, so a gap row lines up with them (iOS `railWidth + 26`). */
private val RAIL_GAP_LEADING = 26.dp

/**
 * A plan on the time rail (iOS `PlanRailRow`, :217-275; `plan-<uuid>` on the card): the start (15 semibold) and end (13) on the
 * leading side, a 10 dp dot (hollow for an untimed plan) and a 2 dp rule at 30% accent joining the rows, then the card. A card that
 * starts before the previous timed plan ends says "Overlaps ..." in orange (`plan-overlap-<uuid>`).
 */
@Composable
private fun PlanRailRow(
    item: ListItem,
    zone: ZoneId,
    deviceZone: ZoneId,
    accent: Color,
    access: TripAccess,
    railWidth: Dp,
    overlap: String?,
    actions: PlanActions,
    state: TripState,
) {
    val colors = ClearlistTheme.colors
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            Modifier.width(railWidth).padding(top = 14.dp).clearAndSetSemantics {},
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val start = item.startAt
            if (start != null) {
                BasicText(TripText.time(start, zone), style = appNumber(15f, colors.text, FontWeight.SemiBold))
                val end = item.planEnd
                if (end != null && end != start) BasicText(TripText.time(end, zone), style = appNumber(13f, colors.textSecondary))
                TripText.yourTime(start, zone, deviceZone)?.let { BasicText(it, style = appText(11f, colors.textTertiary)) }
            }
        }
        Column(Modifier.width(10.dp).fillMaxHeight().clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .padding(top = 20.dp)
                    .size(10.dp)
                    .then(
                        if (item.startAt != null) {
                            Modifier.background(accent, CircleShape)
                        } else {
                            Modifier.drawBehind {
                                drawCircle(
                                    accent,
                                    radius = size.minDimension / 2 - 1.dp.toPx(),
                                    style = Stroke(2.dp.toPx()),
                                )
                            }
                        },
                    ),
            )
            Box(Modifier.width(2.dp).weight(1f).background(accent.copy(alpha = 0.3f)))
        }
        Column(Modifier.weight(1f).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PlanCard(item, zone, deviceZone, accent, access, actions, state.crossOutGesture)
            if (overlap != null) {
                BasicText(
                    overlap,
                    Modifier.padding(start = 6.dp).testTag("plan-overlap-${item.id.toString().lowercase()}"),
                    style = appText(12f, WarningText.color(), FontWeight.Medium),
                )
            }
        }
    }
}

/** "1 h 30 min free" between two plans (iOS `FreeTimeRow`, :277-297; `day-free-<uuid>`). */
@Composable
private fun FreeTimeRow(
    id: UUID,
    minutes: Int,
    railWidth: Dp,
) {
    val colors = ClearlistTheme.colors
    val text = stringResource(R.string.day_free_time, TripText.duration(minutes))
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { testTag = "day-free-${id.toString().lowercase()}" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(railWidth))
        Box(Modifier.width(10.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(2.dp).height(24.dp).background(colors.textSecondary.copy(alpha = 0.3f)))
        }
        BasicText(text, style = appText(13f, colors.textSecondary))
    }
}

/**
 * "Now · Tower of London · until 12:00" and "Next · Dinner · 19:00", on today only, ticking each minute (iOS `NowNextBanner`): on the
 * Day screen and at the top of today in the stop's agenda (F4 §1). When the "Next" plan has a place among [pins] (`DayMap.pins`),
 * Directions (`now-next-directions`) opens Google Maps there from where you are, by the leg's mode, as the Day map's Directions does
 * (F4 §2). The lines are one element and Directions another; at the largest text sizes it goes under them.
 */
@Composable
internal fun NowNextBanner(
    plans: List<com.mwbm.clearlist.core.featureslogic.TimedPlan>,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    pins: List<DayMapPin> = emptyList(),
) {
    val colors = ClearlistTheme.colors
    val clock = LocalTripNow.current
    val now by produceState(clock()) {
        while (true) {
            value = clock()
            delay(MINUTE_MILLIS - clock().toEpochMilli() % MINUTE_MILLIS)
        }
    }
    val result = TripNowNext.compute(plans, now)
    val nowLine = result.current?.let { TripNowNext.nowLine(it, zone) }
    val nextLine = result.next?.let { TripNowNext.nextLine(it, zone) }
    if (nowLine == null && nextLine == null) return
    val target = TripNowNext.directions(result, pins)
    val lines: @Composable (Modifier) -> Unit = { linesModifier ->
        Column(linesModifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (nowLine != null) BasicText(nowLine, style = appText(15f, colors.text, FontWeight.SemiBold))
            if (nextLine != null) BasicText(nextLine, style = appText(15f, if (nowLine == null) colors.text else colors.textSecondary))
        }
    }
    val card =
        modifier
            .fillMaxWidth()
            .background(colors.accent.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .padding(12.dp)
            .testTag("day-now-next")
    if (target == null) {
        lines(card)
    } else if (DayMapLayout.isAccessible(LocalDensity.current.fontScale)) {
        Column(card, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lines(Modifier.fillMaxWidth())
            DirectionsButton(target)
        }
    } else {
        Row(card, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            lines(Modifier.weight(1f))
            DirectionsButton(target)
        }
    }
}

/** "Directions" in a capsule, 48 dp tall: the accent symbol, then the words (iOS `NowNextBanner.directionsButton`, F4 §2). */
@Composable
private fun DirectionsButton(pin: DayMapPin) {
    val colors = ClearlistTheme.colors
    val opener = LocalDayMapOpener.current ?: rememberDayMapOpener()
    val label = stringResource(R.string.now_next_directions_to, pin.name)
    val shape = RoundedCornerShape(24.dp)
    val open = { opener.openMaps(DayMap.googleMaps(pin.point, pin.modeIn)) }
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(colors.surface, shape)
            .clickable(role = Role.Button, onClick = open)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                testTag = "now-next-directions"
                onClick {
                    open()
                    true
                }
            }.padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("arrow.triangle.turn.up.right.diamond", 15f, colors.accent)
        BasicText(stringResource(R.string.now_next_directions), style = appText(15f, colors.text, FontWeight.SemiBold))
    }
}

private const val MINUTE_MILLIS = 60_000L

// Quick add

/**
 * The Day screen's add bar (iOS `DayQuickAddBar`, :322-371): a field (`day-add-plan`) and a time button (`day-add-time`) showing a
 * clock and "No Time" or the chosen time, which opens the plan card's time picker in the stop's zone, with "No Time" to clear (`day-add-any-time`)
 * and OK to take the time shown (`day-add-time-done`, iOS's Done). A time
 * parsed from the text wins over the picker. The plan goes on this day. While the field has focus, the stop's [ideas] matching
 * the text sit above it (F2 §3): a tap plans one on this day ([onPickIdea]) at the typed time, else the time button's.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DayQuickAddBar(
    stop: ClearList,
    day: String,
    zone: ZoneId,
    accent: Color,
    ideas: List<com.mwbm.clearlist.core.model.ListItem> = emptyList(),
    onPickIdea: (idea: com.mwbm.clearlist.core.model.ListItem, minute: Int?) -> Unit = { _, _ -> },
    onSubmit: (text: String, minute: Int?) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    var text by remember(stop.id) { mutableStateOf("") }
    var minute by remember(stop.id, day) { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf(false) }
    val use24Hour = rememberUse24Hour()
    val timeText = minute?.let { TripText.time(TripTime.instant(day, it, zone) ?: Instant.now(), zone, use24Hour = use24Hour) }
    val noTime = stringResource(R.string.plan_no_time)
    val label = stringResource(if (timeText == null) R.string.day_time_none else R.string.day_time_at, timeText.orEmpty())
    // F2 §3: the stop's ideas matching the text, one tap from this day.
    val typed = IdeaSuggestions.typed(text)
    val shown = IdeaSuggestions.pick(typed.query, ideas)
    val pickIdea: (com.mwbm.clearlist.core.model.ListItem) -> Unit = { idea ->
        onPickIdea(idea, typed.startMinute ?: minute)
        text = ""
        minute = null
    }
    val timeButton: @Composable () -> Unit = {
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { picking = true }
                .padding(horizontal = 10.dp)
                .semantics {
                    testTag = "day-add-time"
                    contentDescription = label
                },
            contentAlignment = Alignment.Center,
        ) {
            // The clock reads it as a control, not a state (iOS's `clock` before the time).
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Symbol("clock", 14f, colors.text)
                BasicText(timeText ?: noTime, style = appText(14f, colors.text, FontWeight.Medium))
            }
        }
    }
    PlanAddBar(
        text,
        { text = it },
        stringResource(R.string.day_add_plan),
        "day-add-plan",
        accent,
        trailing = timeButton,
        ideas = shown,
        ideaDay = day,
        onPickIdea = pickIdea,
    ) {
        val added = onSubmit(text, minute)
        if (added) {
            text = ""
            minute = null
        }
        added
    }
    if (picking) {
        val start = minute ?: DEFAULT_MINUTE
        val picker = rememberTimePickerState(start / 60, start % 60, use24Hour)
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(R.string.plan_time)) },
            text = { TimePicker(picker) },
            confirmButton = {
                TextButton(
                    {
                        minute = picker.hour * 60 + picker.minute
                        picking = false
                    },
                    Modifier.testTag("day-add-time-done"),
                ) { Text(stringResource(android.R.string.ok), color = accent) }
            },
            dismissButton = {
                TextButton(
                    {
                        minute = null
                        picking = false
                    },
                    Modifier.testTag("day-add-any-time"),
                ) { Text(noTime, color = accent) }
            },
        )
    }
}

private const val DEFAULT_MINUTE = 9 * 60

@Composable
internal fun rememberDayPager(
    days: List<String>,
    initialDay: String,
): androidx.compose.foundation.pager.PagerState {
    val start = days.indexOf(initialDay).coerceAtLeast(0)
    return rememberPagerState(start) { days.size }
}

/** Previous Day / Next Day: the page [delta] away, animated. */
@Composable
internal fun rememberStepper(pager: androidx.compose.foundation.pager.PagerState): (Int) -> Unit {
    val scope = rememberCoroutineScope()
    return { delta -> scope.launch { pager.animateScrollToPage((pager.currentPage + delta).coerceIn(0, pager.pageCount - 1)) } }
}
