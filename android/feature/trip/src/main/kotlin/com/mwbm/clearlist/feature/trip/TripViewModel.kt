package com.mwbm.clearlist.feature.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BookingWriter
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.OptimiseEdits
import com.mwbm.clearlist.core.data.OptimiseUndo
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.SharedListError
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SuggestionTallyStore
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.data.TravelMatrix
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.data.TripDetails
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.featureslogic.PlanTextParser
import com.mwbm.clearlist.core.featureslogic.TemperaturePreference
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripAiPlacement
import com.mwbm.clearlist.core.featureslogic.TripAiSnapshot
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import com.mwbm.clearlist.feature.analytics.ExportFiles
import com.mwbm.clearlist.feature.listdetail.BillPick
import com.mwbm.clearlist.feature.listdetail.ListBills
import com.mwbm.clearlist.feature.listdetail.ListBillsSource
import com.mwbm.clearlist.feature.listdetail.WeatherUi
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.time.Clock
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/**
 * A trip's screens on their data (iOS `TripRootView`, `TripPlanOps` and the sheets' saves, ViewsTripRootView.swift,
 * ViewsStopDetailsSheet.swift; holiday plan M5 design §6.3): the tree's lists and plans followed from the store, the
 * forecasts and settings the cards read, and every edit the cards, menus and sheets ask for, computed by the pure
 * [TripPlanEdits] and stored through [ListRepository] and [TripRepository] (which tell the sync engine). While it shows,
 * the trip's channel is subscribed to (iOS `subscribe(to:)` on appear). It also holds what the trip's bill and alert menus read
 * ([bills], [requestedBill], [alertsMuted]; seams review S1-S2), for every node of the tree.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = TripViewModel.Factory::class)
public class TripViewModel
    @AssistedInject
    constructor(
        @Assisted private val rootId: UUID,
        private val store: ListStore,
        private val repository: ListRepository,
        private val trips: TripRepository,
        private val engine: SharedListSyncEngine,
        private val weather: WeatherStore,
        private val places: PlaceSearch,
        private val travel: TravelEtaStore,
        private val settings: AppSettings,
        auth: AuthClient,
        /** Instants only: the app's clock is UTC, so its zone is never the phone's. */
        private val clock: Clock,
        /** The phone's zone, for "today", "your time" and the zone note (M9b §3.3). */
        private val deviceZone: DeviceZone,
        /** When the phone's zone changes, the state reads it again. */
        private val zoneChanges: DeviceZoneChanges,
        /** Where the calendar file is written (M9b §2.5). */
        private val exportFiles: ExportFiles,
        private val billsSource: ListBillsSource,
        private val votesSource: TripVotesSource,
        private val aiSource: TripAiSource,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(rootId: UUID): TripViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId?.lowercase()

        /** Server steps closing the screen doesn't cancel, as iOS's `Task`s outlive the view (ListDetailViewModel's `work`). */
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val zone: ZoneId get() = deviceZone.current()
        private val undo = MutableStateFlow<TripUndo?>(null)
        private val prompt = MutableStateFlow<FirstStopPrompt?>(null)
        private val alert = MutableStateFlow<TripAlert?>(null)
        private var undoTimer: Job? = null
        private val optimiseOverlay = MutableStateFlow(OptimiseOverlay())
        private var optimiseJob: Job? = null
        private var optimiseUndoTimer: Job? = null
        private val readOnlyFlow = MutableStateFlow(false)
        private var readOnly: Boolean
            get() = readOnlyFlow.value
            set(value) {
                readOnlyFlow.value = value
            }

        private val tree = store.observeTree(rootId, scope)
        private val plans = store.observeTreeItems(rootId, scope)

        /**
         * Each shared list's votes (M9c §A4/§A6): whether its Idea cards show them (the store's `showsVotes`) and its tallies. Read again
         * when a list's sharing or role changes (the store re-reads availability and the cache on its own).
         */
        private val votes: Flow<TripVotes> =
            tree
                .distinctUntilChanged { old, new -> voteShape(old) == voteShape(new) }
                .flatMapLatest { lists ->
                    val shared = lists.filter { it.isSharedRemotely }.map { it.id }.distinct()
                    if (shared.isEmpty()) {
                        flowOf(TripVotes())
                    } else {
                        combine(
                            shared.map { id ->
                                combine(
                                    votesSource.showsVotes(id),
                                    votesSource.tallies(id),
                                ) { shows, tallies -> Triple(id, shows, tallies) }
                            },
                        ) { rows ->
                            TripVotes(
                                shown = rows.filter { it.second }.mapTo(HashSet()) { it.first },
                                tallies = rows.associate { it.first to it.third },
                            )
                        }
                    }
                }

        private fun voteShape(lists: List<ClearList>): List<Any?> = lists.map { listOf(it.id, it.isSharedRemotely, it.shareRole) }

        /**
         * The trip's AI state when AI suggestions show at all (iOS `TripAIScreen.state`: the probe says present and the state is
         * available, or it already holds drafts to show), and whether an action is under way.
         */
        private val aiUi: Flow<TripAiUi> =
            combine(aiSource.isAvailable, aiSource.state(rootId), aiSource.isBusy(rootId)) { available, held, busy ->
                TripAiUi(held?.takeIf { TripAiPlacement.shows(available, it) }, busy, available, aiSource.isSignedIn)
            }.distinctUntilChanged()

        private val extras: Flow<Pair<TripVotes, TripAiUi>> = combine(votes, aiUi, ::Pair)

        public val state: StateFlow<TripState> =
            combine(
                combine(tree, plans, ::Pair),
                combine(
                    settings.flow(AppSetting.SHIFT_LATER_PLANS),
                    settings.flow(AppSetting.CROSS_OUT_GESTURE),
                    settings.flow(AppSetting.TEMPERATURE_UNIT),
                    ::Triple,
                ),
                combine(weather.replies, places.state, engine.activity, ::Triple),
                combine(undo, prompt, alert, readOnlyFlow, optimiseOverlay, ::Overlay),
                combine(
                    settings.flow(AppSetting.DEFAULT_TRAVEL_MODE),
                    travel.revision,
                    zoneChanges.changes().onStart { emit(Unit) },
                    extras,
                ) { travelMode, travelRevision, _, (votes, ai) -> Triple(travelMode, travelRevision, votes to ai) },
            ) { (lists, items), (shiftLater, gesture, unit), (_, search, activity), overlay, (travelMode, travelRevision, voteAndAi) ->
                val (votes, ai) = voteAndAi
                val byId = lists.associateBy { it.id }
                val uis =
                    lists
                        .mapNotNull { list ->
                            val request = WeatherRequest.forList(list, clock.instant(), zone) ?: return@mapNotNull null
                            val forecast = weather.forecast(request)
                            val attribution = forecast?.attribution
                            list.id to
                                WeatherUi(
                                    request,
                                    EventPlace.effective(list)?.name.orEmpty(),
                                    forecast,
                                    weather.today(request),
                                    attribution?.let { weather.mark(it, dark = false) },
                                    attribution?.let { weather.mark(it, dark = true) },
                                    unit.resolved(TemperaturePreference.prefersFahrenheit(Locale.getDefault(Locale.Category.FORMAT))),
                                    updated = weather.updatedAt(request),
                                )
                        }.toMap()
                TripState(
                    rootId = rootId,
                    loaded = true,
                    lists = lists,
                    items = items,
                    weatherUis = uis,
                    fahrenheit = unit.resolved(TemperaturePreference.prefersFahrenheit(Locale.getDefault(Locale.Category.FORMAT))),
                    shiftLater = shiftLater,
                    crossOutGesture = gesture,
                    defaultTravelMode = travelMode,
                    travel = travel,
                    travelRevision = travelRevision,
                    readOnly = overlay.readOnly,
                    canFindPlace = places.isAvailable,
                    placeSearch = search,
                    undo = overlay.undo,
                    optimise = overlay.optimise.sheet,
                    optimiseUndo = overlay.optimise.undo,
                    firstStopPrompt = overlay.prompt,
                    alert = overlay.alert,
                    activity = activity[byId[rootId]?.id ?: rootId].orEmpty(),
                    votes = votes,
                    ai = ai,
                    isGone = lists.none { it.id == rootId },
                    now = clock.instant(),
                    deviceZone = zone,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, TripState(rootId, loaded = false))

        /** The trip's screen is up: its realtime channel is subscribed to (an archived, read-only trip isn't). */
        public fun shown(readOnly: Boolean = false) {
            this.readOnly = readOnly
            if (readOnly) return
            viewModelScope.launch {
                store
                    .observeTree(rootId, scope)
                    .first()
                    .firstOrNull { it.id == rootId }
                    ?.let(engine::subscribe)
            }
        }

        public fun hidden() {
            if (!readOnly) engine.unsubscribe(rootId)
        }

        private fun stop(id: UUID): ClearList? = state.value.list(id)

        // Plans

        /** Writes what [changed] differs in from the stored plans of [stop]: only those items, as one edit each. */
        private suspend fun write(
            stop: ClearList,
            before: List<ListItem>,
            changed: List<ListItem>,
        ) {
            val old = before.associateBy { it.id }
            for (item in changed) {
                if (old[item.id] == item) continue
                repository.editItem(stop, item.id) { it.withPlanFieldsOf(item) }
            }
        }

        /** The check (iOS `TripPlanOps.toggleCheck`). */
        public fun toggleCheck(
            stopId: UUID,
            itemId: UUID,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            viewModelScope.launch { repository.toggle(stop, itemId) }
        }

        /** Cross Out / Restore (iOS `toggleCrossOut`): never on a collected plan. */
        public fun toggleCrossOut(
            stopId: UUID,
            itemId: UUID,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            viewModelScope.launch { repository.toggleCrossedOut(stop, itemId) }
        }

        public fun delete(
            stopId: UUID,
            itemId: UUID,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            viewModelScope.launch { repository.deleteItem(stop, itemId) }
        }

        /** "Move to Day", a drop on a header or chip, "Move to Ideas" (iOS `moveToDay`). */
        public fun moveToDay(
            stopId: UUID,
            itemId: UUID,
            day: String?,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            val current = state.value
            val before = current.items(stopId)
            val after = TripPlanEdits.move(before, itemId, day, current.zone(stop), current.shiftLater)
            viewModelScope.launch { write(stop, before, after) }
        }

        /**
         * A plan's start from the card's time or "Set Time…" (F2 §4.1; iOS `TripPlanOps.setTime`): a minute of its day in the
         * stop's zone, or null to clear it, by the rule Item Details uses (`TripPlanEdits.setTime`).
         */
        public fun setTime(
            stopId: UUID,
            itemId: UUID,
            minute: Int?,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            val current = state.value
            val before = current.items(stopId)
            val after = TripPlanEdits.setTime(before, itemId, minute, current.zone(stop), current.shiftLater)
            viewModelScope.launch { write(stop, before, after) }
        }

        /**
         * An idea suggestion tapped above a day's add bar (F2 §3.3; iOS `TripPlanOps.planIdea`): the idea moves to [day],
         * keeping its remembered time of day, and takes [minute] when the bar's text had a time. One write.
         */
        public fun planIdea(
            stopId: UUID,
            itemId: UUID,
            day: String,
            minute: Int?,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            val current = state.value
            val zone = current.zone(stop)
            val before = current.items(stopId)
            val moved = TripPlanEdits.move(before, itemId, day, zone, current.shiftLater)
            val after = if (minute != null) TripPlanEdits.setTime(moved, itemId, minute, zone, current.shiftLater) else moved
            viewModelScope.launch { write(stop, before, after) }
        }

        /** A drop's payload: each plan of this stop it names moves to [day]; true when one did (iOS `drop`, ViewsStopAgendaView.swift:418-429). */
        public fun drop(
            stopId: UUID,
            payloads: List<String>,
            day: String?,
        ): Boolean {
            if (!state.value.access.allowsDrag) return false
            val here =
                state.value
                    .items(stopId)
                    .map { it.id }
                    .toSet()
            val ids = payloads.mapNotNull(PlanDrag::plan).filter { it in here }
            ids.forEach { moveToDay(stopId, it, day) }
            return ids.isNotEmpty()
        }

        /** Move Earlier / Move Later (iOS `TripPlanEdits.shift`). */
        public fun shift(
            stopId: UUID,
            itemId: UUID,
            delta: Int,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            val current = state.value
            val before = current.items(stopId)
            val after = TripPlanEdits.shift(before, itemId, delta, current.zone(stop), current.shiftLater)
            viewModelScope.launch { write(stop, before, after) }
        }

        /** A card dropped on another takes its place (iOS `DayPage.reorder`, §7.3). */
        public fun reorder(
            stopId: UUID,
            day: String,
            itemId: UUID,
            index: Int,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            val current = state.value
            val before = current.items(stopId)
            val after = TripPlanEdits.reorder(before, day, itemId, index, current.zone(stop), current.shiftLater)
            viewModelScope.launch { write(stop, before, after) }
        }

        /** "Move to Stop": a copy in the target (its day kept when the target has it) and a delete, then the target's day re-flowed. */
        public fun moveToStop(
            fromId: UUID,
            itemId: UUID,
            toId: UUID,
        ) {
            val current = state.value
            val from = current.list(fromId) ?: return
            val to = current.list(toId)?.takeIf { it.id != fromId } ?: return
            val item = current.items(fromId).firstOrNull { it.id == itemId } ?: return
            val keep = item.dayDate?.takeIf { it in current.days(to) }
            viewModelScope.launch { movePlan(item, from, to, keep) }
        }

        private suspend fun movePlan(
            item: ListItem,
            from: ClearList,
            to: ClearList,
            day: String?,
        ) {
            val copy = trips.movePlan(item, from, to, day) ?: return
            val target = copy.dayDate ?: return
            val latest = store.observeTreeItems(rootId, scope).first()[to.id].orEmpty()
            val zone = TripTree.zone(to, state.value.lists, zone)
            val after = TripPlanEdits.reflow(latest, target, copy.id, null, zone, state.value.shiftLater).items
            write(to, latest, after)
        }

        /** The add bar (iOS `TripAddPlan.submit`): parsed on the device, inserted at once, its place looked up after, never blocking. */
        public fun addPlan(
            stopId: UUID,
            text: String,
            day: String?,
            fallbackMinute: Int? = null,
        ): Boolean {
            val stop = stop(stopId) ?: return false
            val current = state.value
            if (!current.access.canEdit) return false
            // A dragged plan's payload isn't a plan name.
            if (PlanDrag.plan(text.trim()) != null) return false
            val draft = PlanTextParser.parse(text, Locale.getDefault()) ?: return false
            val days = current.days(stop)
            val zone = current.zone(stop)
            val before = current.items(stopId)
            val added =
                TripPlanEdits.addPlan(draft, fallbackMinute, day, before, days, zone, null, clock.instant(), current.shiftLater)
                    ?: return false
            viewModelScope.launch {
                repository.addItem(stop, added.plan)
                write(stop, before + added.plan, added.items)
                val query = draft.placeQuery
                if (query != null) lateLookup(stop, added.plan.id, query)
            }
            return true
        }

        /** The late place lookup: fills a plan whose place is still nil and whose note is still "📍 query" (iOS `applyLateLookup`). */
        private suspend fun lateLookup(
            stop: ClearList,
            itemId: UUID,
            query: String,
        ) {
            if (!places.isAvailable) return
            val place = findPlace(query, EventPlace.effective(stop)) ?: return
            repository.editItem(stop, itemId) { TripPlanEdits.applyLateLookup(it, place, query) }
        }

        /**
         * The search centred on the stop's place, given up after [LOOKUP_SECONDS] (iOS `PlanPlaceResolver.resolve(query, near:)`
         * with the stop's `effectivePlace`, its 5 s `timeout`; M5 design §6): an answer after that is not used.
         */
        private suspend fun findPlace(
            query: String,
            near: Place?,
        ): Place? = withTimeoutOrNull(LOOKUP_SECONDS.seconds) { places.lookup(query, near) }

        // Stops

        /** Add Stop (iOS `StopDetailsSheet.save`, add mode); asks about the node's own plans when this is its first stop. */
        public fun addStop(
            parentId: UUID,
            form: StopForm,
        ) {
            val parent = stop(parentId) ?: return
            val current = state.value
            val hadPlans = current.children(parentId).isEmpty() && current.items(parentId).isNotEmpty()
            viewModelScope.launch {
                val stop = trips.addStop(form.name, form.place, form.firstDay, form.lastDay, parent) ?: return@launch
                if (hadPlans) prompt.value = FirstStopPrompt(stop.id, stop.name, parent.id)
            }
        }

        /**
         * Add Stay (F5 §3, docs/plans/designs/F5-trip-setup.md; iOS `StopDetailsSheet.saveStay`): the hotel's check-in at 15:00 on
         * the first night and check-out at 11:00 on the last, in the stop's zone, named as booking import names them and written
         * through its writer (bounds and day order alike). Nothing without a name or a night inside the stop's days. F8 §3: the
         * sheet's stop suggestions are counted on this device once it is written; nothing is sent.
         */
        public fun addStay(
            stopId: UUID,
            form: StopForm,
        ) {
            val current = state.value
            val stop = current.list(stopId) ?: return
            val first = form.firstDay ?: return
            val last = form.lastDay ?: return
            if (!TripStay.canAdd(DateRangePick(first, last), current.days(stop))) return
            val drafts = TripStay.drafts(form.name, form.place, first, last, current.zone(stop), stop.id.toString().lowercase(Locale.ROOT))
            if (drafts.isEmpty()) return
            viewModelScope.launch {
                BookingWriter(repository, trips, store, deviceZone::current, clock::instant).addPlans(stop, drafts)
                SuggestionTallyStore.record(settings, form.suggestions)
            }
        }

        /** "Move Plans": the trip's own plans into the first stop, each day kept when the stop has it, else Ideas. */
        public fun movePlansIntoFirstStop() {
            val asked = prompt.value ?: return
            prompt.value = null
            val current = state.value
            val from = current.list(asked.fromId) ?: return
            val to = current.list(asked.stopId) ?: return
            val days = current.days(to)
            viewModelScope.launch {
                for (item in current.items(from.id)) movePlan(item, from, to, item.dayDate?.takeIf { it in days })
            }
        }

        public fun keepPlansInTrip() {
            prompt.value = null
        }

        /**
         * Trip Details / Stop Details, Done (iOS `StopDetailsSheet.saveEdit`, :199-225): the name, the place with the range at local
         * noon in its zone, plans re-stored in the new zone when it changed, and plans on lost days moved to Ideas, with Undo.
         */
        public fun saveStop(
            nodeId: UUID,
            form: StopForm,
        ) {
            val current = state.value
            val node = current.list(nodeId) ?: return
            val name = form.name.trim().takeIf { it.isNotEmpty() && it != node.name } ?: node.name
            viewModelScope.launch {
                // One zone for the old and the new range: the state's (a zone change the state hasn't read yet can't rezone a
                // trip with no place).
                TripDetails
                    .save(repository, node, name, form.place, form.firstDay, form.lastDay, current.lists, current.items, current.deviceZone)
                    ?.let(::show)
            }
        }

        private fun show(value: TripUndo) {
            undoTimer?.cancel()
            undo.value = value
            undoTimer =
                viewModelScope.launch {
                    delay(UNDO_SECONDS.seconds)
                    undo.value = null
                }
        }

        public fun undoShrink() {
            val value = undo.value ?: return
            dismissUndo()
            val current = state.value
            val stop = current.list(value.stopId) ?: return
            val restored = TripPlanEdits.undo(value, stop, current.items(stop.id)) ?: return
            viewModelScope.launch {
                repository.editList(stop) { it.copy(eventDate = value.eventDate, eventEndDate = value.eventEndDate) }
                write(stop, current.items(stop.id), restored.second)
            }
        }

        public fun dismissUndo() {
            undoTimer?.cancel()
            undo.value = null
        }

        // Optimise Day (M9a design section 4.4; iOS `OptimiseDaySheet`, `DayOptimiseEdits`)

        /**
         * The sheet opened on [day] of a stop: the day's plans are read now, the travel times checked (cache, the `places` function, then
         * straight-line estimates) and the quickest order solved; [TripState.optimise] is loading until then. Closing the sheet
         * ([closeOptimise]) cancels the fetching.
         */
        public fun optimise(
            stopId: UUID,
            day: String,
        ) {
            val stop = stop(stopId) ?: return
            val current = state.value
            if (!current.access.canEdit) return
            val plans = OptimiseEdits.plans(current.items(stopId), day, current.defaultTravelMode)
            val zone = current.zone(stop)
            optimiseJob?.cancel()
            optimiseOverlay.update { it.copy(sheet = OptimiseUi(stopId, day)) }
            val job =
                viewModelScope.launch {
                    val run = TravelMatrix.run(plans, zone, travel)
                    optimiseOverlay.update { it.copy(sheet = OptimiseUi(stopId, day, run)) }
                }
            optimiseJob = job
        }

        /** Cancel, Keep Current Order, Done, or the alert's OK: the sheet goes and its fetching stops. */
        public fun closeOptimise() {
            optimiseJob?.cancel()
            optimiseJob = null
            optimiseOverlay.update { it.copy(sheet = null) }
        }

        /**
         * "Use This Order": the day is read again, and unless its movable plans or a fixed plan's place changed (then nothing is written
         * and [OptimiseUi.changed] shows "The Day Changed") each plan whose sort order differs is written, as a reorder is, so a shared
         * trip syncs it; the sheet closes and the Undo toast shows for 5 seconds.
         */
        public fun applyOptimised() {
            val sheet = optimiseOverlay.value.sheet ?: return
            val run = sheet.run ?: return
            val stop = stop(sheet.stopId) ?: return
            val current = state.value
            if (!current.access.canEdit) return
            val before = current.items(stop.id)
            when (val outcome = OptimiseEdits.apply(run, stop.id, sheet.day, before, current.defaultTravelMode)) {
                OptimiseEdits.Outcome.DayChanged -> optimiseOverlay.update { it.copy(sheet = sheet.copy(changed = true)) }
                is OptimiseEdits.Outcome.Applied -> {
                    closeOptimise()
                    showOptimiseUndo(outcome.undo)
                    viewModelScope.launch { write(stop, before, outcome.items) }
                }
            }
        }

        private fun showOptimiseUndo(value: OptimiseUndo) {
            optimiseUndoTimer?.cancel()
            optimiseOverlay.update { it.copy(undo = value) }
            optimiseUndoTimer =
                viewModelScope.launch {
                    delay(UNDO_SECONDS.seconds)
                    optimiseOverlay.update { it.copy(undo = null) }
                }
        }

        /** The toast's Undo: the old sort orders go back for the plans still on that day, then the day is normalised. */
        public fun undoOptimise() {
            val value = optimiseOverlay.value.undo ?: return
            dismissOptimiseUndo()
            val stop = stop(value.stopId) ?: return
            val before = state.value.items(stop.id)
            val restored = OptimiseEdits.undo(value, before).first
            viewModelScope.launch { write(stop, before, restored) }
        }

        public fun dismissOptimiseUndo() {
            optimiseUndoTimer?.cancel()
            optimiseOverlay.update { it.copy(undo = null) }
        }

        public fun deleteStop(stopId: UUID) {
            val stop = stop(stopId) ?: return
            viewModelScope.launch { trips.deleteStop(stop) }
        }

        /** "Move Out" on a stop; a shared trip's needs the network, and one holding bills stays (seams review S3). */
        public fun moveOut(stopId: UUID) {
            val stop = stop(stopId) ?: return
            viewModelScope.launch {
                try {
                    trips.moveOutOfTrip(stop)
                } catch (_: SharedListError.StopHasBills) {
                    alert.value = TripAlert.MOVE_OUT_HAS_BILLS
                } catch (_: Exception) {
                    alert.value = TripAlert.MOVE_OUT_OFFLINE
                }
            }
        }

        public fun dismissAlert() {
            alert.value = null
        }

        public fun move(
            stopId: UUID,
            up: Boolean,
        ) {
            val stop = stop(stopId) ?: return
            viewModelScope.launch { trips.move(stop, up) }
        }

        public fun turnBack(nodeId: UUID) {
            val node = stop(nodeId) ?: return
            viewModelScope.launch { trips.turnBackIntoList(node) }
        }

        public fun setShiftLaterPlans(on: Boolean) {
            viewModelScope.launch { settings.set(AppSetting.SHIFT_LATER_PLANS, on) }
        }

        // Bills on any node of the trip (seams review S1; iOS `TripNodeContent.billItems` and `TripNodeBills`, ViewsTripRootView.swift)

        /**
         * Each node's More ▸ Scan Bill and Bills (n) and its pick banner ([TripBills]' rules over the node's scope: the node and
         * everything below it), and each list's own bills, again after every change: a shared trip's bills are the server's
         * ([com.mwbm.clearlist.core.data.SharedBills], riding on the trip's channel), a personal one's this device's
         * ([com.mwbm.clearlist.core.data.PersonalBillStore]). An archived (read-only) trip offers no Scan Bill and no banner.
         */
        public val bills: StateFlow<TripBillsState> =
            combine(tree, readOnlyFlow, ::Pair)
                .distinctUntilChanged { old, new -> billShape(old) == billShape(new) }
                .flatMapLatest { (lists, readOnly) ->
                    if (lists.isEmpty()) {
                        flowOf(TripBillsState())
                    } else {
                        val perList =
                            lists.map { list ->
                                combine(
                                    billsSource.bills(list.id, list.isSharedRemotely),
                                    billsSource.canCreate(list.id, list.isSharedRemotely),
                                    billsSource.offersExpense(list.id, list.isSharedRemotely),
                                    billsSource.settlementCount(list.id, list.isSharedRemotely),
                                ) { held, canCreate, expenseGate, settlements ->
                                    ListBillsRow(
                                        list.id,
                                        held,
                                        canCreate,
                                        expenseGate,
                                        settlements,
                                    )
                                }
                            }
                        combine(combine(perList) { it.toList() }, billsSource.dismissed) { rows, dismissed ->
                            billsState(lists, readOnly, rows, dismissed)
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.Eagerly, TripBillsState())

        /** What the bills depend on of the tree: its lists' places in it and their sharing, and whether the trip is archived. */
        private fun billShape(value: Pair<List<ClearList>, Boolean>): List<Any?> =
            value.first.map { listOf(it.id, it.parentListId, it.sortOrderInParent, it.isSharedRemotely, it.shareRole, it.isTemplate) } +
                value.second

        /** One list's bills and what More's entries read of it. */
        private data class ListBillsRow(
            val id: UUID,
            val held: List<BillSnapshot>,
            val canCreate: Boolean,
            val expenseGate: Boolean,
            val settlements: Int,
        )

        private fun billsState(
            lists: List<ClearList>,
            readOnly: Boolean,
            rows: List<ListBillsRow>,
            dismissed: Set<UUID>,
        ): TripBillsState {
            val byList = rows.associate { it.id to it.held }
            val creatable = rows.filter { it.canCreate }.mapTo(HashSet()) { it.id }
            val expenseGate = rows.filter { it.expenseGate }.mapTo(HashSet()) { it.id }
            val settled = rows.filter { it.settlements > 0 }.mapTo(HashSet()) { it.id }
            val held = { id: UUID -> byList[id].orEmpty() }
            val root = lists.firstOrNull { it.id == rootId }
            val access =
                if (readOnly) {
                    TripAccess(
                        canShape = false,
                        canEdit = false,
                    )
                } else {
                    TripAccess(root?.isSharedRemotely == true, root?.shareRole?.raw)
                }
            val byNode =
                lists.associate { node ->
                    val scope = TripBills.scope(node, lists)
                    node.id to
                        ListBills(
                            count = TripBills.count(scope, held),
                            offersScan = TripBills.showsScan(node, access, readOnly, sharedCanCreate = node.id in creatable),
                            // Add Expense where Scan Bill is, once the server has balances on a shared trip (iOS `expense`, :425-428).
                            offersExpense =
                                TripBills.showsScan(node, access, readOnly, sharedCanCreate = node.id in creatable) &&
                                    node.id in expenseGate,
                            // The trip has payments, so Balances is worth opening even with no bill left (iOS `hasSettlements`).
                            hasSettlements = settled.isNotEmpty(),
                            pick =
                                if (node.isSharedRemotely && !readOnly) {
                                    TripBills.billToPick(scope, held, billsSource.myUserId, dismissed)?.let { BillPick(it.id, it.merchant) }
                                } else {
                                    null
                                },
                        )
                }
            return TripBillsState(byNode, byList)
        }

        /**
         * A node's screen (the overview or a stop's agenda) appeared: on a shared trip, the cached bills of its scope (the node and
         * everything below it) show at once, then they're pulled in one go, unless the trip's channel pull has started since (iOS
         * `.task(id: node.id) { SharedBills.shared.open(listIDs: scope.map(\.id)) }`). Without it, offline or before the server
         * answers, the node has no "Bills (n)" and no pick banner. The trip's channel pulls every live list's bills as it opens.
         */
        public fun billsShown(nodeId: UUID) {
            if (readOnly) return
            viewModelScope.launch {
                val lists = tree.first()
                val node = lists.firstOrNull { it.id == nodeId }?.takeIf { it.isSharedRemotely } ?: return@launch
                billsSource.open(TripBills.scope(node, lists).map { it.id })
            }
        }

        /**
         * A stop's screen appeared: its cached votes show at once, then they're pulled (once, if the trip's channel hasn't) and what
         * waits is sent (iOS `.task(id: node.id)` through `StopAgendaVotes.opens`, ViewsStopAgendaView.swift:209, :693-695). Only a
         * shared list has votes, so a personal one isn't asked (iOS checks its trip's root, which a stop's sharing follows).
         */
        public fun votesShown(nodeId: UUID) {
            if (readOnly) return
            viewModelScope.launch {
                tree
                    .first()
                    .firstOrNull { it.id == nodeId }
                    ?.takeIf { it.isSharedRemotely }
                    ?.let { votesSource.open(listOf(it.id)) }
            }
        }

        /**
         * A vote button's tap (iOS `StopAgendaView.vote(for:)`, :290-294): [voted] is the opposite of what the button showed. Only where the
         * card shows votes ([TripState.showsVotes]); the store sends it once the plan is on the server.
         */
        public fun setVote(
            stopId: UUID,
            itemId: UUID,
            voted: Boolean,
        ) {
            val current = state.value
            val stop = current.list(stopId) ?: return
            if (!current.showsVotes(stop)) return
            viewModelScope.launch { votesSource.setVote(voted, itemId, stopId) }
        }

        /**
         * A trip screen appeared (or the app came back to the foreground): the trip's AI state is polled, one poller however many
         * screens ask, and read once now (iOS `TripAIVisibility.begin`).
         */
        public fun aiBegin() {
            aiSource.startPolling(rootId)
            viewModelScope.launch { aiSource.open(rootId) }
        }

        public fun aiEnd() {
            aiSource.stopPolling(rootId)
        }

        /**
         * A decision on the trip's drafts (iOS `TripAIDraftRow.run`): the store does it online and holds the state it leaves; a
         * local trip's snapshot goes with an accept or an edit. The server step outlives the screen, as iOS's `Task` does. A refusal
         * has made the store read the state again; `checks_required` is the question to put to the person.
         */
        internal suspend fun aiPerform(action: TripAiAction): TripAiResult =
            work
                .async {
                    val outcome = aiSource.perform(action, rootId) { aiSnapshot() }
                    TripAiResult.of(action, outcome, if (outcome == null) aiSource.error(rootId) else null)
                }.await()

        /**
         * What the Suggest Itinerary sheet reads (iOS `TripAISheet.init`): the trip as a snapshot, whether a shared trip still has unsent
         * plans, a member's name; its server steps run on [work], so closing the sheet doesn't cancel them.
         */
        internal fun aiSheetPorts(): TripAiSheetPorts =
            TripAiSheetPorts(
                source = aiSource,
                snapshot = {
                    val current = state.value
                    val root = current.root ?: error("a trip with no root")
                    TripAiSnapshot.snapshot(root, current.lists, current.items)
                },
                hasUnsent = {
                    val current = state.value
                    val root = current.root
                    root != null &&
                        root.isSharedRemotely &&
                        TripTree.tree(root.id, current.lists).any { engine.hasUnsentItems(it.id) }
                },
                memberName = { id ->
                    val wanted = TripAiStamp.lower(id)
                    engine.members.value[rootId]
                        .orEmpty()
                        .firstOrNull { it.userId.lowercase() == wanted }
                        ?.displayName
                },
                launch = { block -> work.launch { block() } },
            )

        private fun aiSnapshot(): JsonObject? {
            val current = state.value
            val root = current.root ?: return null
            return TripAiSnapshot.make(root, current.lists, current.items)
        }

        /** The pick banner's close button: hidden for that bill for good (iOS `BillBannerStore.dismiss`). */
        public fun dismissBillPick(bill: UUID) {
            viewModelScope.launch { billsSource.dismiss(bill) }
        }

        private val requestedBills = Channel<RequestedBill>(Channel.BUFFERED)

        /**
         * A notification tap's bill (`clearlist.openBillID`, stored by the alert's link) on any list of this trip, once it has
         * loaded: the screen opens its claim screen on that node, going there first when another is shown
         * ([TripBills.alertRoute]: open or push). Each arrives once. A bill of a list outside the trip is left for that list's
         * screen; one that never arrives in [REQUESTED_BILL_POLLS] looks is forgotten (iOS `TripNodeBills.openRequestedBill`,
         * ViewsTripRootView.swift; ListDetailViewModel's for a plain list).
         */
        public val requestedBill: Flow<RequestedBill> = requestedBills.receiveAsFlow()

        init {
            viewModelScope.launch {
                billsSource.openBillId.collectLatest { text ->
                    val id = Ids.parse(text) ?: return@collectLatest
                    // Only a shared trip's bills send alerts.
                    if (tree.first().none { it.isSharedRemotely }) return@collectLatest
                    repeat(REQUESTED_BILL_POLLS) {
                        billsSource.sharedBill(id)?.let { bill ->
                            val nodeId = bill.listId ?: return@collectLatest
                            if (tree.first().none { it.id == nodeId }) return@collectLatest
                            billsSource.clearOpenBill()
                            requestedBills.send(RequestedBill(nodeId, id))
                            return@collectLatest
                        }
                        delay(REQUESTED_BILL_POLL_MILLIS)
                    }
                    if (billsSource.sharedBill(id) == null) billsSource.clearOpenBill()
                }
            }
        }

        // The day a link or reminder named (M9a §2.8)

        private val openTripDayRequest = MutableStateFlow<Pair<UUID, String>?>(null)
        private var consumingOpenTripDay = false

        /**
         * The trip day a Now and next tap named (`clearlist.openTripDay`, stored by the link or the reminder's tap before the list itself
         * opens) when its stop is in this trip: the screen pushes it once and calls [consumeOpenTripDay]. A key that isn't valid is cleared
         * here; one naming another trip's stop is left for that trip ([TripDayLinkOpener]; iOS `TripDayLinkOpener`).
         */
        public val openTripDay: StateFlow<Pair<UUID, String>?> = openTripDayRequest.asStateFlow()

        /** The screen took [openTripDay]: it is cleared, and the stored key with it. */
        public fun consumeOpenTripDay() {
            consumingOpenTripDay = true
            openTripDayRequest.value = null
            viewModelScope.launch {
                settings.set(AppSetting.OPEN_TRIP_DAY, "")
                consumingOpenTripDay = false
            }
        }

        init {
            viewModelScope.launch {
                combine(settings.flow(AppSetting.OPEN_TRIP_DAY), tree, ::Pair).collect { (stored, lists) ->
                    when (val resolution = TripDayLinkOpener.resolve(stored, lists.mapTo(HashSet()) { it.id })) {
                        is TripDayLinkOpener.Resolution.Open ->
                            if (!consumingOpenTripDay) openTripDayRequest.value = resolution.stop to resolution.day
                        TripDayLinkOpener.Resolution.Clear -> settings.set(AppSetting.OPEN_TRIP_DAY, "")
                        TripDayLinkOpener.Resolution.Keep -> if (!consumingOpenTripDay) openTripDayRequest.value = null
                    }
                }
            }
        }

        // Alerts (seams review S2; iOS `TripNodeContent.alertsMuted` and `setAlertsMuted`, ViewsTripRootView.swift)

        /**
         * Whether this account muted the trip's alerts: its own row among the members of the tree's root, where mutes are kept
         * and read for every node (the server reads a trip's mutes on its root only). The trip's channel reads the root's
         * members as it opens.
         */
        public val alertsMuted: StateFlow<Boolean> =
            engine.members
                .map { members -> SharedListSyncEngine.isMuted(members[engine.memberListId(rootId)].orEmpty(), myUserId) }
                .distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, false)

        private val muteResultFlow = MutableStateFlow<TripMuteResult?>(null)

        /** What the last Mute or Unmute answered, for the screen's toast; [dismissMuteResult] once shown. */
        public val muteResult: StateFlow<TripMuteResult?> = muteResultFlow.asStateFlow()

        /**
         * More ▸ "Mute Alerts" / "Unmute Alerts" on a shared trip (any member, a viewer too), always through the tree's root, from
         * whichever node it's asked on: asks the server, reads the root's members again ([alertsMuted]), then says how it went.
         * The request finishes even if the screen goes.
         */
        public fun setAlertsMuted(muted: Boolean) {
            if (readOnly) return
            val root = state.value.root?.takeIf { it.isSharedRemotely && it.shareRole != ShareRole.REVOKED } ?: return
            work.launch {
                muteResultFlow.value =
                    try {
                        engine.setAlertsMuted(root.id, muted) // the engine sends the root's id for any list of the tree
                        if (muted) TripMuteResult.MUTED else TripMuteResult.ALERTS_ON
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        TripMuteResult.FAILED
                    }
            }
        }

        public fun dismissMuteResult() {
            muteResultFlow.value = null
        }

        // Travel time between plans (M6)

        /** A gap row on screen asks for its travel time (iOS `TravelETAStore.want`): debounced, batched and never fetched ahead. */
        public fun wantTravel(
            slot: String,
            request: TravelRequest,
        ) {
            travel.want(slot, request)
        }

        /** The row left the screen: its request goes unless it has already been sent. */
        public fun unwantTravel(
            slot: String,
            request: TravelRequest,
        ) {
            travel.unwant(slot, request)
        }

        /** The gap's menu: the mode is stored on the earlier plan (`travelModeToNext`), which syncs (iOS `TravelGapSlot.set`). */
        public fun setTravelMode(
            stopId: UUID,
            itemId: UUID,
            mode: TravelMode,
        ) {
            val stop = stop(stopId) ?: return
            if (!state.value.access.canEdit) return
            val current = state.value.items(stopId).firstOrNull { it.id == itemId } ?: return
            if (current.travelModeToNext == mode.raw) return
            viewModelScope.launch { repository.editItem(stop, itemId) { it.copy(travelModeToNext = mode.raw) } }
        }

        // Calendar export (M9b §2)

        /**
         * Export to Calendar / Export Day to Calendar: the trip as it is now (the stored plans, read as the screens read them),
         * written as `<name>.ics`. [TripCalendarShare.Outcome.Nothing] writes no file; a write that fails is
         * [TripCalendarShare.Outcome.Failed].
         */
        internal suspend fun exportCalendar(scope: TripCalendar.Scope): TripCalendarShare.Outcome {
            val current = state.value
            val root = current.root ?: return TripCalendarShare.Outcome.Nothing
            val snapshot = TripCalendarShare.snapshot(root, current.lists, current.items, zone, clock.instant())
            return TripCalendarShare.export(snapshot, scope, exportFiles)
        }

        // Weather and places

        /** The card's or agenda's forecast request, loaded once and again when the place or range changes. */
        public suspend fun loadWeather(nodeId: UUID) {
            val node = state.value.list(nodeId) ?: return
            WeatherRequest.forList(node, clock.instant(), zone)?.let { weather.load(it) }
        }

        public suspend fun loadWeatherFor(
            request: WeatherRequest,
            dark: Boolean,
        ) {
            weather.load(request)
            weather.forecast(request)?.attribution?.let { weather.loadMark(it, dark) }
        }

        public suspend fun weatherHours(
            request: WeatherRequest,
            date: String,
        ): List<WeatherHour>? = weather.hours(request, date)

        /** Find a Place's text; [near] centres the search on a point (F7 §3: Add Stay's leg). */
        public fun placeQuery(
            text: String,
            near: TravelPoint? = null,
        ) {
            places.setQuery(text, near)
        }

        public suspend fun resolvePlace(suggestion: PlaceSearch.Suggestion): Place? = places.resolve(suggestion)

        private companion object {
            const val UNDO_SECONDS = 5
            const val LOOKUP_SECONDS = 5

            /** A notification's bill is waited for 20 s: 40 looks, half a second apart (iOS `openRequestedBill`). */
            const val REQUESTED_BILL_POLLS = 40
            const val REQUESTED_BILL_POLL_MILLIS = 500L
        }
    }

/** [item]'s plan fields on this item (the ones the plan edits change), keeping everything else as stored. */
internal fun ListItem.withPlanFieldsOf(item: ListItem): ListItem =
    copy(
        sortOrder = item.sortOrder,
        startAt = item.startAt,
        endAt = item.endAt,
        durationMinutes = item.durationMinutes,
        dayDate = item.dayDate,
    )

/** What sits over the trip's screens, as one value. */
private data class Overlay(
    val undo: TripUndo?,
    val prompt: FirstStopPrompt?,
    val alert: TripAlert?,
    val readOnly: Boolean,
    val optimise: OptimiseOverlay,
)

/** The Optimise Day sheet and the toast that undoes it. */
private data class OptimiseOverlay(
    val sheet: OptimiseUi? = null,
    val undo: OptimiseUndo? = null,
)
