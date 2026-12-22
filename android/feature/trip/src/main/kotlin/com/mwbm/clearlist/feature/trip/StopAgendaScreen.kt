package com.mwbm.clearlist.feature.trip

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberReduceMotion
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.DayMap
import com.mwbm.clearlist.core.featureslogic.IdeaSuggestions
import com.mwbm.clearlist.core.featureslogic.ItemActor
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.featureslogic.StopAgendaSelection
import com.mwbm.clearlist.core.featureslogic.TravelGaps
import com.mwbm.clearlist.core.featureslogic.TripAddBar
import com.mwbm.clearlist.core.featureslogic.TripAiPlacement
import com.mwbm.clearlist.core.featureslogic.TripAiRow
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripStart
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripToday
import com.mwbm.clearlist.core.featureslogic.WeatherText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.platform.openLink
import com.mwbm.clearlist.feature.listdetail.WeatherAttributionRow
import kotlinx.coroutines.launch
import java.util.UUID

/** What a node's cards and menus ask its screen to do (iOS `TripNodeActions`, ViewsTripRootView.swift:195-200). */
internal class TripNodeActions(
    val addStop: (ClearList) -> Unit,
    val editStop: (ClearList) -> Unit,
    /** F5 §3 (docs/plans/designs/F5-trip-setup.md): a hotel and its nights. */
    val addStay: (ClearList) -> Unit,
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

    /** Now and next at the top of today (F4 §1). */
    data class NowNext(
        val day: String,
    ) : AgendaRow {
        override val key: String = "now-next-$day"
    }

    /** The Ideas section's AI drafts get their own small label (AI trips A2). */
    data object AiIdeasHeader : AgendaRow {
        override val key: String = "ai-ideas"
    }

    /** An AI draft, in Ideas or on a day among the plans (AI trips A2). */
    data class AiDraft(
        val draft: TripAiSuggestion,
    ) : AgendaRow {
        override val key: String = "ai-draft-${draft.id}"
    }

    /** Accept Day, Discard Remaining and Undo Discard above a day's drafts (AI trips A2). */
    data class AiDayActions(
        val day: String,
    ) : AgendaRow {
        override val key: String = "ai-day-$day"
    }

    /** An empty day's ideas, one tap from it (F4 §3). */
    data class DayIdeas(
        val day: String,
        val ideas: List<ListItem>,
    ) : AgendaRow {
        override val key: String = "day-ideas-$day"
    }
}

/** What the screen shows, kept as a string so it survives a recreated screen (and a pushed Day screen). */
private fun encode(selection: StopAgendaSelection?): String =
    when (selection) {
        null -> ""
        StopAgendaSelection.Ideas -> "ideas"
        StopAgendaSelection.All -> "all"
        is StopAgendaSelection.Day -> "day:${selection.day}"
    }

private fun decode(text: String): StopAgendaSelection? =
    when {
        text == "ideas" -> StopAgendaSelection.Ideas
        text == "all" -> StopAgendaSelection.All
        text.startsWith("day:") -> StopAgendaSelection.Day(text.removePrefix("day:"))
        else -> null
    }

/**
 * The rows [view] shows: the Ideas (also on a stop without days), one day, or the Ideas then every day (All). [today] starts with Now
 * and next (F4 §1); a single empty day offers [offered], the ideas picked for it (F4 §3), which All doesn't repeat under each day.
 * Empty Ideas say what they are for only to someone who can drag one onto a day ([ideasTip], iOS `ideasBody`).
 */
private fun agendaRows(
    view: StopAgendaSelection?,
    ideas: List<ListItem>,
    items: List<ListItem>,
    days: List<String>,
    tripDays: List<String>,
    today: String,
    offered: List<ListItem>,
    ideasTip: Boolean,
    /** The stop's visible AI drafts (AI trips A2): the untimed ones go to Ideas, the timed ones among their day's plans. */
    drafts: List<TripAiSuggestion> = emptyList(),
): List<AgendaRow> =
    buildList {
        if (view == null || view == StopAgendaSelection.Ideas || view == StopAgendaSelection.All) {
            add(AgendaRow.IdeasHeader)
            if (ideas.isEmpty() && ideasTip) add(AgendaRow.IdeasEmpty)
            ideas.forEach { add(AgendaRow.Plan(it, true)) }
            // AI suggestions with no time (or a day this stop no longer has), under their own label (iOS `ideasBody`).
            val suggestions = TripAiPlacement.ideaDrafts(drafts, days)
            if (suggestions.isNotEmpty()) {
                add(AgendaRow.AiIdeasHeader)
                TripAiPlacement.rows(emptyList(), suggestions, null).forEach { row ->
                    if (row is TripAiRow.Draft) add(AgendaRow.AiDraft(row.draft))
                }
            }
        }
        val shown =
            when (view) {
                is StopAgendaSelection.Day -> listOf(view.day)
                StopAgendaSelection.All -> days
                else -> emptyList()
            }
        shown.forEach { day ->
            add(AgendaRow.DayHeader(day, TripTime.dayNumber(day, tripDays) ?: 1))
            val plans = TripPlanEdits.plans(items, day)
            // Only a live plan with a time can be now or next (`TripNowNext.compute`), so other days get no empty row and gap.
            if (day == today && plans.any { it.startAt != null && !it.isCrossedOut }) add(AgendaRow.NowNext(day))
            val timedDrafts = drafts.any { it.dayDate == day && it.startAt != null }
            if (plans.isEmpty() && !timedDrafts) add(AgendaRow.DayEmpty(day))
            if (timedDrafts) add(AgendaRow.AiDayActions(day))
            if (plans.isEmpty() && view is StopAgendaSelection.Day && offered.isNotEmpty()) add(AgendaRow.DayIdeas(day, offered))
            val gapTo = TravelGaps.pairs(plans.map(TripPlanEdits::travelPlan)).associate { it.from to it.to }
            val byId = plans.associateBy { it.id.toString() }
            TripAiPlacement.rows(plans.map(TripPlanEdits::timedPlan), drafts, day).forEach { row ->
                when (row) {
                    is TripAiRow.Draft -> add(AgendaRow.AiDraft(row.draft))
                    is TripAiRow.Plan ->
                        byId[row.id]?.let { plan ->
                            add(AgendaRow.Plan(plan, false))
                            gapTo[plan.id.toString()]?.let(byId::get)?.let { next -> add(AgendaRow.Gap(plan, next)) }
                        }
                }
            }
        }
    }

/**
 * A stop's screen (iOS `StopAgendaView`, ViewsStopAgendaView.swift:95-340; `stop-agenda`; F1 §1): a strip of Ideas, day and All chips
 * pinned above the agenda. It opens on one day; Ideas shows the ideas, All the continuous agenda (Ideas first, then a sticky header
 * per day), where the day in view only steers the add bar. Plans drag onto a day header, a day chip, the Ideas chip or the Ideas header
 * (every drag has the card's menu and TalkBack actions), and the add bar adds to what the selection shows.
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
) {
    val access = state.access
    val days = state.days(node)
    val tripDays = state.tripDays()
    val items = state.items(node.id)
    val zone = state.zone(node)
    val accent = ClearlistTheme.tokens.listBaseColor(node.accentColorHex)
    val weather = state.weather(node)
    // The ideas board's votes (M9c §A6; iOS `StopAgendaView.showsVotes`, `agenda`): a shared trip's Idea cards, by votes first.
    val showsVotes = state.showsVotes(node)
    val tallies = if (showsVotes) state.votes.tallies(node.id) else null
    val ideas = TripPlanEdits.ideas(items, days, tallies)
    // An empty day's chips (F4 §3): the first three live ideas, for people who can edit (iOS `daySection`'s `offered`).
    val offered = if (access.canEdit) IdeaSuggestions.pick("", ideas) else emptyList()
    val byVotes = showsVotes && ideas.any { !it.isCrossedOut && state.votes.tally(node.id, it.id).count > 0 }
    val reduceMotion = rememberReduceMotion()
    // Today in the stop's zone (F1 §1.3; iOS `today`), never the phone's.
    val today = TripTime.localDate(state.now, zone)
    // What the screen shows: opened on a day each time the screen is created, kept across a pushed Day screen, and reconciled with
    // the days that exist (iOS `selection`, `current`).
    var stored by rememberSaveable(node.id) { mutableStateOf(encode(StopAgendaSelection.opening(days, today))) }
    val current = StopAgendaSelection.reconciled(decode(stored), days, today)
    LaunchedEffect(days) { stored = encode(current) }
    // The day in view while All scrolls steers only the add bar (iOS `dayInView`, `firstHeaderBelowTop`).
    var dayInView by remember { mutableStateOf<String?>(null) }
    var ideasAtTop by remember { mutableStateOf(true) }
    var text by remember { mutableStateOf("") }
    // F2 §1.2: a trip just made in New List gives its add bar the keyboard, once (iOS `focusAddBar`).
    var focusAddBar by remember(node.id) { mutableStateOf(false) }
    val asking = rememberCoroutineScope()
    LaunchedEffect(node.id) { if (TripStart.takeFresh(node.id)) focusAddBar = true }
    val context = LocalContext.current
    // AI suggestions (AI trips A2; iOS `.tripAIVisible`): the trip's state is read and polled while this screen shows.
    TripAiVisibility(actions.ai)
    val drafts = remember(state.ai.state, node.id) { state.ai.drafts(node.id) }
    LaunchedEffect(node.id, state.wantsWeather(node), state.days(node)) { actions.loadWeather(node.id) }
    // Votes (iOS `.task(id: node.id)` through `StopAgendaVotes.opens`): the cached ones show, then they're pulled.
    LaunchedEffect(node.id, state.readOnly) { if (!state.readOnly) actions.votesShown(node.id) }
    // A chip tap; a drop onto a chip never comes here, so it leaves the selection alone (iOS `select`).
    val select: (StopAgendaSelection) -> Unit = { new ->
        if (new != current) {
            if (new == StopAgendaSelection.All) {
                ideasAtTop = true
                dayInView = null
            }
            stored = encode(new)
        }
    }
    val planActions: (
        ListItem,
        Boolean,
    ) -> PlanActions = { item, _ -> planActions(node, item, state, actions) { onOpenDetail(node.id, item.id) } }
    Column(modifier.fillMaxSize().testTag("stop-agenda")) {
        if (current != null) {
            DayStrip(
                days,
                current,
                ideas.size,
                weather,
                access.allowsDrag,
                select,
                onOpenDay,
                { payloads, day -> actions.drop(node.id, payloads, day) },
            )
        }
        // The zone note (or the zone-less note) under the day strip; also on a stop without days (M9b §3.4).
        state.zoneBanner(node, LocalTripNow.current())?.let { banner ->
            TripZoneNote(banner, { nodeActions.editStop(node) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Box(Modifier.weight(1f)) {
            // A short cross-fade between views, none with Reduce Motion (iOS `.transition(.opacity)`, `select`).
            val showView: @Composable (StopAgendaSelection?) -> Unit = { view ->
                AgendaList(
                    node,
                    state,
                    actions,
                    nodeActions,
                    view,
                    // Worked out once per change of what it reads, never per scroll: the day in view (`dayInView`, `ideasAtTop`) is
                    // written by the list's scroll and read below by the add bar, and must not take the drafts' placement with it.
                    remember(view, ideas, items, days, tripDays, today, offered, state.access.allowsDrag, drafts) {
                        agendaRows(view, ideas, items, days, tripDays, today, offered, ideasTip = state.access.allowsDrag, drafts = drafts)
                    },
                    ideas.size,
                    byVotes,
                    showsVotes,
                    accent,
                    weather,
                    zone,
                    onOpenDay,
                    planActions,
                    reduceMotion,
                    context,
                ) { day, atTop ->
                    dayInView = day
                    ideasAtTop = atTop
                }
            }
            // The hub's "Add an Idea": the add bar on Ideas, with the keyboard (iOS `addIdea`).
            val addIdea: () -> Unit = {
                if (current != null) select(StopAgendaSelection.Ideas)
                asking.launch {
                    focusAddBar = false
                    withFrameNanos {}
                    focusAddBar = true
                }
            }
            CompositionLocalProvider(LocalHubAddIdea provides addIdea.takeIf { access.showsAddBar }) {
                if (reduceMotion) {
                    showView(current)
                } else {
                    Crossfade(current, animationSpec = tween(CROSSFADE_MILLIS), label = "stop-view") { showView(it) }
                }
            }
        }
        if (access.showsAddBar) {
            // The day the bar adds to is the day its idea suggestions go to (F2 §3; iOS `StopAgendaAddBar`): none in Ideas.
            val target = TripAddBar.targetDay(current, days, dayInView, ideasAtTop)
            val typed = IdeaSuggestions.typed(text)
            val shown = if (target == null) emptyList() else IdeaSuggestions.pick(typed.query, ideas)
            PlanAddBar(
                text,
                { text = it },
                TripAddBar.placeholder(current, days, dayInView, ideasAtTop),
                "add-plan",
                accent,
                ideas = shown,
                ideaDay = target,
                onPickIdea = { idea ->
                    if (target != null) {
                        actions.planIdea(node.id, idea.id, target, typed.startMinute)
                        text = ""
                    }
                },
                focusRequest = focusAddBar,
            ) {
                val added = actions.addPlan(node.id, text, target, null)
                if (added) text = ""
                added
            }
        }
    }
}

private const val CROSSFADE_MILLIS = 150

/** One view's rows in a list of its own, so each view starts at the top (iOS `.id(view)`). In All it reports the day in view. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AgendaList(
    node: ClearList,
    state: TripState,
    actions: TripActions,
    nodeActions: TripNodeActions,
    view: StopAgendaSelection?,
    rows: List<AgendaRow>,
    ideaCount: Int,
    byVotes: Boolean,
    showsVotes: Boolean,
    accent: Color,
    weather: Map<String, TripText.DayWeather>,
    zone: java.time.ZoneId,
    onOpenDay: (String) -> Unit,
    planActions: (ListItem, Boolean) -> PlanActions,
    reduceMotion: Boolean,
    context: android.content.Context,
    onTop: (day: String?, ideasAtTop: Boolean) -> Unit,
) {
    val access = state.access
    val days = state.days(node)
    val listState = rememberLazyListState()
    val haptics = rememberClearlistHaptics()
    val hubCards = LocalTripHubCards.current
    // The hub is above the rows, so the row on top is found past it.
    val above = if (hubCards != null) 1 else 0
    if (view == StopAgendaSelection.All) {
        val firstDayIndex = rows.indexOfFirst { it is AgendaRow.DayHeader }
        LaunchedEffect(rows, above) {
            snapshotFlow { listState.firstVisibleItemIndex }.collect { first ->
                val index = first - above
                val day =
                    rows
                        .take(index + 1)
                        .filterIsInstance<AgendaRow.DayHeader>()
                        .lastOrNull()
                        ?.day
                onTop(day, firstDayIndex < 0 || index < firstDayIndex)
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // V2 only, and only on a trip without stops.
        if (hubCards != null) item(key = "trip-hub") { hubCards(Modifier.padding(horizontal = 16.dp)) }
        // One card, and only for someone who can add the dates: an empty trip's card already offers them (iOS `agenda`).
        if (access.canShape) {
            if (isEmptyTrip(node, state, days)) {
                item(key = "empty") { EmptyTripCard(nodeActions, node) }
            } else if (days.isEmpty()) {
                item(key = "no-dates") { NoDatesCard(onAddDates = { nodeActions.editStop(node) }) }
            }
        }
        rows.forEach { row ->
            when (row) {
                AgendaRow.IdeasHeader ->
                    stickyHeader(key = row.key) {
                        IdeasHeader(
                            ideaCount,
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
                AgendaRow.AiIdeasHeader -> item(key = row.key) { TripAiIdeasHeader(Modifier.padding(horizontal = 16.dp)) }
                is AgendaRow.AiDraft -> item(key = row.key) { TripAiDraftRow(row.draft, state, zone, accent) }
                is AgendaRow.AiDayActions -> item(key = row.key) { TripAiDayActions(state, node.id, row.day, accent) }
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
                            style = appText(15f, ClearlistTheme.colors.textSecondary),
                        )
                    }
                is AgendaRow.NowNext ->
                    item(key = row.key) {
                        val plans = TripPlanEdits.plans(state.items(node.id), row.day)
                        NowNextBanner(
                            plans.map(TripPlanEdits::timedPlan),
                            zone,
                            Modifier.padding(horizontal = 16.dp),
                            pins = DayMap.pins(plans.map(::dayMapPlan), state.defaultTravelMode),
                        )
                    }
                is AgendaRow.DayIdeas ->
                    item(key = row.key) {
                        IdeaSuggestionRow(
                            row.ideas,
                            row.day,
                            accent,
                            tag = "day-ideas-${row.day}",
                            chipTag = "day-idea-${row.day}-",
                        ) { idea ->
                            haptics(ClearlistHaptic.SUCCESS)
                            actions.planIdea(node.id, idea.id, row.day, null)
                        }
                    }
            }
        }
        // Apple's mark and "Other data sources" under the days whose weather the chips and headers show: WeatherKit's attribution
        // rule is wherever its data is shown (iOS `WeatherAttributionRow(attribution:).padding(.top, 8)`,
        // ViewsStopAgendaView.swift `agenda`; M9b T11). The Ideas view doesn't show it.
        if (view is StopAgendaSelection.Day || view == StopAgendaSelection.All) {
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
        }
        item(key = "end") { Spacer(Modifier.height(8.dp)) }
    }
}

/** The actions a plan card takes on [stop]'s plans (iOS `TripPlanOps.actions`, ViewsTripRootView.swift:178-190). */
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
        movesAsCopy =
            state.root?.let { root ->
                root.isSharedRemotely &&
                    !ItemRules.canRemove(
                        item,
                        ItemActor(null, root.shareRole ?: ShareRole.EDITOR, root.shareRole == ShareRole.OWNER),
                        root.rules,
                    )
            } ==
                true,
        moveEarlier = if (TripPlanEdits.canShift(items, item.id, -1)) ({ actions.shift(stop.id, item.id, -1) }) else null,
        moveLater = if (TripPlanEdits.canShift(items, item.id, 1)) ({ actions.shift(stop.id, item.id, 1) }) else null,
        // F2 §4.1: a plan on a day sets its time from the card; an idea's time stays in Item Details.
        setTime = if (item.dayDate == null) null else ({ actions.setTime(stop.id, item.id, it) }),
        today = TripToday.day(state.days(stop), state.zone(stop), state.now),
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

/**
 * The strip of chips, pinned above the agenda (iOS `DayStrip`, :437-486; `day-strip`): Ideas, one chip per day, then All. Exactly one is
 * selected. Every chip takes the tallest chip's height with its content centred (the iOS strip's chips differ by a few points;
 * F1 conductor note).
 */
@Composable
private fun DayStrip(
    days: List<String>,
    selection: StopAgendaSelection,
    ideaCount: Int,
    weather: Map<String, TripText.DayWeather>,
    canDrop: Boolean,
    onSelect: (StopAgendaSelection) -> Unit,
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
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StripChip(
            caption = stringResource(R.string.stop_ideas),
            big = StripBig.Text("$ideaCount"),
            symbol = "lightbulb",
            isSelected = selection == StopAgendaSelection.Ideas,
            canDrop = canDrop,
            label = stringResource(R.string.stop_ideas_label, ideaCount),
            hint = stringResource(R.string.stop_chip_ideas_hint),
            tag = "day-chip-ideas",
            onSelect = { onSelect(StopAgendaSelection.Ideas) },
            onDrop = { onDrop(it, null) },
        )
        days.forEach { day ->
            DayChip(day, selection == StopAgendaSelection.Day(day), weather[day], canDrop, { onSelect(StopAgendaSelection.Day(day)) }, {
                onOpen(day)
            }) { onDrop(it, day) }
        }
        StripChip(
            caption = stringResource(R.string.stop_chip_all),
            big = StripBig.Symbol("list.bullet"),
            symbol = null,
            isSelected = selection == StopAgendaSelection.All,
            canDrop = false,
            label = stringResource(R.string.stop_chip_all_label),
            hint = stringResource(R.string.stop_chip_all_hint),
            tag = "day-chip-all",
            onSelect = { onSelect(StopAgendaSelection.All) },
            onDrop = { false },
        )
    }
}

private sealed interface StripBig {
    data class Text(
        val text: String,
    ) : StripBig

    data class Symbol(
        val name: String,
    ) : StripBig
}

/** Scrolls the strip to a chip once it is the selected one (iOS `DayStrip`'s `scrollTo(anchor: .center)`). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.bringIntoViewWhenSelected(isSelected: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(isSelected) { if (isSelected) requester.bringIntoView() }
    return bringIntoViewRequester(requester)
}

/** The Ideas and All chips: the day chip's three slots (caption, big line, small symbol); Ideas is a drop target (iOS `StripChip`, :489-548). */
@Composable
private fun StripChip(
    caption: String,
    big: StripBig,
    symbol: String?,
    isSelected: Boolean,
    canDrop: Boolean,
    label: String,
    hint: String,
    tag: String,
    onSelect: () -> Unit,
    onDrop: (List<String>) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    val accent = colors.accent
    var targeted by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val symbolBox = with(density) { 16.sp.toDp() * SYMBOL_BOX }
    Column(
        Modifier
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(
                if (isSelected) {
                    colors.accentFill
                } else if (targeted) {
                    accent.copy(alpha = 0.3f)
                } else {
                    accent.copy(alpha = 0.1f)
                },
                RoundedCornerShape(12.dp),
            ).planDropTarget(canDrop, { targeted = it }, onDrop)
            .clickable(onClickLabel = hint, onClick = onSelect)
            .bringIntoViewWhenSelected(isSelected)
            .clearAndSetSemantics {
                testTag = tag
                contentDescription = label
                role = Role.Button
                selected = isSelected
                onClick(hint) {
                    onSelect()
                    true
                }
            }.padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        // Selected: the style's filled accent with its own ink (white on Tint's or Ledger's light dark-mode accent was 1.1–1.2:1).
        BasicText(
            caption,
            style = appText(12f, if (isSelected) colors.onAccentFill else colors.textSecondary, FontWeight.SemiBold),
            maxLines = 1,
        )
        val bigColor = if (isSelected) colors.onAccentFill else colors.text
        when (big) {
            is StripBig.Text -> BasicText(big.text, style = appNumber(20f, bigColor, FontWeight.SemiBold), maxLines = 1)
            is StripBig.Symbol -> Symbol(big.name, 20f, bigColor)
        }
        if (symbol != null) {
            Symbol(symbol, 16f, if (isSelected) colors.onAccentFill else colors.textSecondary)
        } else {
            Spacer(Modifier.requiredSize(symbolBox))
        }
    }
}

/**
 * One day (iOS `DayChip`, :552-607; `day-chip-<date>`): the weekday, the day number and the day's weather symbol, the selected one
 * on the accent. A tap shows the day; a long press opens it. One element for TalkBack: "Sunday 2 June, Clear, high 22°",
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
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(
                if (isSelected) {
                    colors.accentFill
                } else if (targeted) {
                    accent.copy(alpha = 0.3f)
                } else {
                    accent.copy(alpha = 0.1f)
                },
                RoundedCornerShape(12.dp),
            ).planDropTarget(canDrop, { targeted = it }, onDrop)
            .combinedClickable(onClickLabel = hint, onClick = onSelect, onLongClickLabel = openAction, onLongClick = onOpen)
            .bringIntoViewWhenSelected(isSelected)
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
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        BasicText(
            TripText.weekday(day),
            style = appText(12f, if (isSelected) colors.onAccentFill else colors.textSecondary, FontWeight.SemiBold),
            maxLines = 1,
        )
        BasicText(
            TripText.dayOfMonth(day),
            style = appNumber(20f, if (isSelected) colors.onAccentFill else colors.text, FontWeight.SemiBold),
            maxLines = 1,
        )
        if (weather != null) {
            // The symbol on the selected chip is in the accent's ink; elsewhere its own colour (visible on the pale chip).
            Symbol(weather.symbol, 16f, if (isSelected) colors.onAccentFill else weatherTint(weather.symbol))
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
private fun NoDatesCard(onAddDates: () -> Unit) {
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
        OutlinedButton(
            onAddDates,
            Modifier.testTag("stop-add-dates"),
        ) { Text(stringResource(R.string.stop_add_dates), color = colors.accent) }
    }
}

/** The empty trip's card: where and when (iOS `emptyCard`, :292-316; `trip-empty`). */
@Composable
private fun EmptyTripCard(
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

// Add bar

/**
 * The add bar's field in the lists' style, for plans (iOS `PlanAddBar`): a plus, a field with its placeholder, and a trailing
 * slot (the Day screen's time button). Done on the keyboard submits: [onSubmit] says whether a plan was added, and only then
 * does the field keep the keyboard for the next one (F5 §4, docs/plans/designs/F5-trip-setup.md); Done on an empty bar lets go
 * of the field and the keyboard, as iOS's Return ends editing. While the field has focus and the bar adds to a day
 * ([ideaDay]), [ideas] (already picked by `IdeaSuggestions`) sit right above it, one tap from that day (F2 §3). [focusRequest]
 * gives the field the keyboard (F2 §1.2: a trip just made in New List).
 */
@Composable
internal fun PlanAddBar(
    text: String,
    onText: (String) -> Unit,
    placeholder: String,
    tag: String,
    accent: Color,
    trailing: @Composable () -> Unit = {},
    ideas: List<ListItem> = emptyList(),
    ideaDay: String? = null,
    onPickIdea: (ListItem) -> Unit = {},
    focusRequest: Boolean = false,
    onSubmit: () -> Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(if (tokens.style == com.mwbm.clearlist.core.designsystem.ClearlistStyle.COMPACT) 12.dp else 100.dp)
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    LaunchedEffect(focusRequest) {
        if (focusRequest) {
            // After the screen's push settles, as iOS waits before asking.
            kotlinx.coroutines.delay(FOCUS_DELAY_MILLIS)
            requester.requestFocus()
        }
    }
    val haptics = rememberClearlistHaptics()
    val showsIdeas = focused && ideaDay != null && ideas.isNotEmpty()
    val reduceMotion = rememberReduceMotion()
    Column(Modifier.fillMaxWidth().background(colors.canvas)) {
        val row: @Composable () -> Unit = {
            if (ideaDay != null) {
                IdeaSuggestionRow(ideas, ideaDay, accent) { idea ->
                    haptics(ClearlistHaptic.SUCCESS)
                    onPickIdea(idea)
                }
            }
        }
        if (reduceMotion) {
            if (showsIdeas) row()
        } else {
            AnimatedVisibility(showsIdeas, enter = fadeIn(tween(IDEAS_FADE_MILLIS)), exit = fadeOut(tween(IDEAS_FADE_MILLIS))) { row() }
        }
        PlanAddField(text, onText, placeholder, tag, accent, shape, trailing, requester, { focused = it }, onSubmit)
    }
}

/** The bar's field itself (iOS `PlanAddBar.field`). */
@Composable
private fun PlanAddField(
    text: String,
    onText: (String) -> Unit,
    placeholder: String,
    tag: String,
    accent: Color,
    shape: RoundedCornerShape,
    trailing: @Composable () -> Unit,
    requester: FocusRequester,
    onFocused: (Boolean) -> Unit,
    onSubmit: () -> Boolean,
) {
    val colors = ClearlistTheme.colors
    val focusManager = LocalFocusManager.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                // The placeholder's paragraph takes its direction from its words, as iOS's does: in a right-to-left layout an
                // English "Add a plan to 15 Nov…" laid out right to left broke before "Nov…" and lost it to maxLines.
                if (text.isEmpty()) {
                    BasicText(
                        placeholder,
                        style = appText(16f, colors.textTertiary).copy(textDirection = TextDirection.Content),
                        maxLines = 1,
                    )
                }
                androidx.compose.foundation.text.BasicTextField(
                    text,
                    onText,
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(requester)
                        .onFocusChanged { onFocused(it.isFocused) }
                        .testTag(tag),
                    textStyle = appText(16f, colors.text),
                    singleLine = true,
                    cursorBrush =
                        androidx.compose.ui.graphics
                            .SolidColor(accent),
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = ImeAction.Done,
                            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                        ),
                    // A handler of its own replaces Done's default (hiding the keyboard), so the field keeps it after a plan
                    // is added; when nothing was, the field lets go of focus and the keyboard, as iOS's Return ends editing
                    // (the idea chips, shown while it has focus, go too).
                    keyboardActions = KeyboardActions(onDone = { if (!onSubmit()) focusManager.clearFocus() }),
                )
            }
            trailing()
        }
    }
}

/**
 * Up to three ideas above a day's add bar (F2 §3.2; iOS `IdeaSuggestionRow`, `idea-suggestions`), and under an empty day (F4 §3):
 * `lightbulb` and the name in a capsule (`idea-suggestion-<uuid>`), read as "Plan Colosseum on Tue 16 Jun"; a tap plans the idea on
 * [day]. An empty day's row and chips have their own [tag] and [chipTag] (`day-ideas-<day>`, `day-idea-<day>-<uuid>`). [inset] is the
 * space before the first chip: none where the list already pads its rows (the Day screen).
 */
@Composable
internal fun IdeaSuggestionRow(
    ideas: List<ListItem>,
    day: String,
    accent: Color,
    tag: String = "idea-suggestions",
    chipTag: String = "idea-suggestion-",
    inset: Dp = 16.dp,
    onPick: (ListItem) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = inset)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (idea in ideas) {
            val label = TripText.planIdeaOn(idea.name, day, locale)
            Box(
                Modifier
                    .heightIn(min = MinTouch)
                    .clickable(role = Role.Button) { onPick(idea) }
                    .clearAndSetSemantics {
                        contentDescription = label
                        role = Role.Button
                        testTag = "$chipTag${idea.id.toString().lowercase()}"
                        onClick {
                            onPick(idea)
                            true
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    Modifier
                        .widthIn(max = 240.dp)
                        .background(colors.field, RoundedCornerShape(100.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol("lightbulb", 15f, accent)
                    BasicText(
                        idea.name,
                        style = appText(15f, colors.text, FontWeight.Medium),
                        // Two lines, as iOS: "Sagrada Família guided tour" isn't cut at the first (HOUSE_STYLE 15).
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private const val FOCUS_DELAY_MILLIS = 450L
private const val IDEAS_FADE_MILLIS = 150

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
