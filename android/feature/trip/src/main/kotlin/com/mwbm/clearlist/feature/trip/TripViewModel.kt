package com.mwbm.clearlist.feature.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.featureslogic.PlanTextParser
import com.mwbm.clearlist.core.featureslogic.TemperaturePreference
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import com.mwbm.clearlist.feature.analytics.ExportFiles
import com.mwbm.clearlist.feature.listdetail.WeatherUi
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * A trip's screens on their data (iOS `TripRootView`, `TripPlanOps` and the sheets' saves, ViewsTripRootView.swift,
 * ViewsStopDetailsSheet.swift; holiday plan M5 design §6.3): the tree's lists and plans followed from the store, the
 * forecasts and settings the cards read, and every edit the cards, menus and sheets ask for, computed by the pure
 * [TripPlanEdits] and stored through [ListRepository] and [TripRepository] (which tell the sync engine). While it shows,
 * the trip's channel is subscribed to (iOS `subscribe(to:)` on appear).
 */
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
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(rootId: UUID): TripViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val zone: ZoneId get() = deviceZone.current()
        private val undo = MutableStateFlow<TripUndo?>(null)
        private val prompt = MutableStateFlow<FirstStopPrompt?>(null)
        private val alert = MutableStateFlow<TripAlert?>(null)
        private var undoTimer: Job? = null
        private val readOnlyFlow = MutableStateFlow(false)
        private var readOnly: Boolean
            get() = readOnlyFlow.value
            set(value) {
                readOnlyFlow.value = value
            }

        private val tree = store.observeTree(rootId, scope)
        private val plans = store.observeTreeItems(rootId, scope)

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
                combine(undo, prompt, alert, readOnlyFlow, ::Overlay),
                combine(
                    settings.flow(AppSetting.DEFAULT_TRAVEL_MODE),
                    travel.revision,
                    zoneChanges.changes().onStart { emit(Unit) },
                    ::Triple,
                ),
            ) { (lists, items), (shiftLater, gesture, unit), (_, search, activity), overlay, (travelMode, travelRevision, _) ->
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
                    firstStopPrompt = overlay.prompt,
                    alert = overlay.alert,
                    activity = activity[byId[rootId]?.id ?: rootId].orEmpty(),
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

        /** "Move to Day…", a drop on a header or chip, "Move to Ideas" (iOS `moveToDay`). */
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

        /** A drop's payload: each plan of this stop it names moves to [day]; true when one did (iOS `drop`, ViewsStopAgendaView.swift:340-351). */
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

        /** "Move to Stop…": a copy in the target (its day kept when the target has it) and a delete, then the target's day re-flowed. */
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
            val place = findPlace(query) ?: return
            repository.editItem(stop, itemId) { TripPlanEdits.applyLateLookup(it, place, query) }
        }

        private suspend fun findPlace(query: String): Place? {
            places.setQuery(query)
            val suggestion =
                withTimeoutOrNull(LOOKUP_SECONDS.seconds) {
                    var found: PlaceSearch.Suggestion? = null
                    while (found == null) {
                        found =
                            places.state.value.suggestions
                                .firstOrNull()
                        if (found == null) delay(POLL_MILLIS)
                    }
                    found
                } ?: return null
            return places.resolve(suggestion)
        }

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
            val lists = current.lists
            val oldDays = current.days(node)
            val oldZone = current.zone(node)
            val oldStart = node.eventDate
            val oldEnd = node.eventEndDate
            val bounded = with(ServerBounds) { place(form.place) }
            val name = form.name.trim().takeIf { it.isNotEmpty() && it != node.name } ?: node.name
            val withPlace = node.copy(name = name, eventPlace = bounded?.name, place = bounded)
            val newZone = TripTree.zone(withPlace, lists.map { if (it.id == nodeId) withPlace else it }, zone)
            val first = form.firstDay
            val start = if (first != null) TripTime.noon(first, newZone) else null
            val last = form.lastDay
            val end = if (first != null && last != null && last > first) TripTime.noon(last, newZone) else null
            val updated = withPlace.copy(eventDate = start, eventEndDate = end)
            viewModelScope.launch {
                repository.editList(node) {
                    it.copy(
                        name = updated.name,
                        eventPlace = updated.eventPlace,
                        place = updated.place,
                        eventDate = start,
                        eventEndDate = end,
                    )
                }
                var items = current.items
                var latest = lists.map { if (it.id == nodeId) updated else it }
                if (oldZone.id != newZone.id) {
                    val moved = TripPlanEdits.rezone(updated, latest, items, oldZone, newZone)
                    for (list in moved.lists) {
                        repository.editList(list) { it.copy(eventDate = list.eventDate, eventEndDate = list.eventEndDate) }
                    }
                    latest = latest.map { l -> moved.lists.firstOrNull { it.id == l.id } ?: l }
                    for ((listId, rezoned) in moved.items) {
                        val list = latest.firstOrNull { it.id == listId } ?: continue
                        write(list, items[listId].orEmpty(), rezoned)
                    }
                    items = items + moved.items
                }
                val newDays = TripTree.days(updated, latest, zone)
                val shrunk = TripPlanEdits.shrink(updated, items[nodeId].orEmpty(), oldDays, newDays, oldStart, oldEnd)
                if (shrunk != null) {
                    write(updated, items[nodeId].orEmpty(), shrunk.items)
                    show(shrunk.undo)
                }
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

        public fun deleteStop(stopId: UUID) {
            val stop = stop(stopId) ?: return
            viewModelScope.launch { trips.deleteStop(stop) }
        }

        /** "Move Out" on a stop; a shared trip's needs the network. */
        public fun moveOut(stopId: UUID) {
            val stop = stop(stopId) ?: return
            viewModelScope.launch {
                try {
                    trips.moveOutOfTrip(stop)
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

        public fun placeQuery(text: String) {
            places.setQuery(text)
        }

        public suspend fun resolvePlace(suggestion: PlaceSearch.Suggestion): Place? = places.resolve(suggestion)

        private companion object {
            const val UNDO_SECONDS = 5
            const val LOOKUP_SECONDS = 8
            const val POLL_MILLIS = 200L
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
)
