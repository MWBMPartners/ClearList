package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.OptimiseEdits
import com.mwbm.clearlist.core.data.OptimiseUndo
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.TravelCache
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.data.TravelMatrix
import com.mwbm.clearlist.core.data.TravelQuota
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.PlanTextParser
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TripAiSnapshot
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.feature.listdetail.WeatherUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

/**
 * The seeded "Spring tour" (iOS `UITestTripSeed`) as the screens read it, at the time of iOS's captures: Thursday 12 November 2026,
 * 05:21 in London, three days before the trip, with a canned forecast for both stops ([TripSeed] for the data).
 */
internal object TripGallery {
    val NOW: Instant = Instant.parse("2026-11-12T05:21:00Z")
    const val TODAY: String = "2026-11-12"
    val LONDON: ZoneId = ZoneId.of("Europe/London")
    val seed: TripSeed.Seeded = TripSeed.build(TODAY, NOW)
    val travelSeed: TripSeed.Seeded = TripSeed.build(TODAY, NOW, travel = true)

    fun day(offset: Int): String = TripSeed.day(TODAY, offset)

    /** The ids of M9c's other people (iOS `UITestTripSeed` rows: users ...b1, b2, b3) and of the account itself (...a1). */
    const val VOTES_ME: String = "00000000-0000-4000-8000-0000000000a1"

    /**
     * The seed of iOS's `-clearlist.uiTestSeedVotes` (ServicesTripSeed.swift, M9c §A8.2): the London stop gets "Camden Market" (sort
     * order 2) and a crossed-out "Old idea" (3) beside Borough Market (0) and the Thames walk (1); two other people voted for Camden
     * Market and three for the crossed-out one (which weighs 0). [shared] makes every list a shared one this account has [role] on;
     * without it the trip stays personal (the votes are still handed to the store, and nothing may show).
     */
    class VotesSeed(
        val seeded: TripSeed.Seeded,
        val votes: TripVotes,
    ) {
        val london: ClearList get() = seeded.londonStop

        fun item(name: String): ListItem = seeded.items.getValue(london.id).first { it.name == name }

        /** The votes with this account's own on [name], which [others] other people have voted for too. */
        fun withMyVote(
            name: String,
            others: Int,
        ): TripVotes =
            votes.copy(tallies = votes.tallies + (london.id to (votes.tallies(london.id) + (item(name).id to VoteTally(others + 1, true)))))
    }

    fun votesSeed(
        role: com.mwbm.clearlist.core.model.ShareRole = com.mwbm.clearlist.core.model.ShareRole.EDITOR,
        shared: Boolean = true,
    ): VotesSeed {
        val base = seed
        val london = base.londonStop
        val borough = base.items.getValue(london.id).first { it.name == "Borough Market" }
        val camden =
            borough.copy(
                id = UUID.nameUUIDFromBytes("clearlist-trip-seed/plan/Camden Market".toByteArray()),
                name = "Camden Market",
                sortOrder = 2,
            )
        val old =
            borough.copy(
                id = UUID.nameUUIDFromBytes("clearlist-trip-seed/plan/Old idea".toByteArray()),
                name = "Old idea",
                sortOrder = 3,
                crossedOutAt = NOW,
            )
        val lists =
            base.lists.map {
                if (shared) it.copy(isSharedRemotely = true, sharedAccountScope = "uitest-votes", shareRole = role) else it
            }
        val seeded = TripSeed.Seeded(lists, base.items + (london.id to base.items.getValue(london.id) + camden + old))
        val votes =
            TripVotes(
                shown = if (shared) setOf(london.id) else emptySet(),
                tallies = mapOf(london.id to mapOf(camden.id to VoteTally(2, false), old.id to VoteTally(3, false))),
            )
        return VotesSeed(seeded, votes)
    }

    private val attribution =
        WeatherAttribution(
            "Apple Weather",
            "https://example.invalid/light.png",
            "https://example.invalid/dark.png",
            "https://example.invalid/legal",
        )

    /** The forecast the iOS capture shows: London 17°, 18°, 14° (cloud, sun with rain, sun), Paris 15° and 16°. */
    fun weather(
        lists: List<ClearList>,
        updated: Instant? = null,
    ): Map<UUID, WeatherUi> =
        lists
            .mapNotNull { list ->
                val place = list.place ?: return@mapNotNull null
                val days = TripTree.days(list, lists, LONDON).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val conditions =
                    if (list.name ==
                        TripSeed.PARIS_NAME
                    ) {
                        listOf("SunShowers" to 15.0, "Rain" to 16.0)
                    } else {
                        listOf(
                            "Cloudy" to 17.0,
                            "SunShowers" to 18.0,
                            "Clear" to 14.0,
                        )
                    }
                val forecast =
                    WeatherForecast(
                        place.timeZoneId.orEmpty(),
                        days.zip(conditions) { date, (condition, high) -> WeatherDay(date, false, condition, high, high - 6, 20) },
                        attribution,
                        3_600,
                    )
                list.id to
                    WeatherUi(
                        WeatherRequest(place.latitude, place.longitude, place.timeZoneId, days.first(), days.last()),
                        place.name,
                        forecast,
                        TODAY,
                        null,
                        null,
                        false,
                        updated = updated,
                    )
            }.toMap()

    /** A trip with nothing in it yet: what New List ▸ Trip makes. */
    fun emptyTrip(): TripSeed.Seeded {
        val root =
            ClearList(
                id = UUID.nameUUIDFromBytes("empty-trip".toByteArray()),
                name = "UI Trip",
                emoji = "🧭",
                layout = TripLayout.ITINERARY,
                accentColorHex = "#2DD4BF",
                createdAt = NOW,
                updatedAt = NOW,
            )
        return TripSeed.Seeded(listOf(root), mapOf(root.id to emptyList()))
    }
}

/**
 * A trip's screens over values held in memory, its actions the pure rules the view model runs ([TripPlanEdits]), so a Compose test
 * drives the screens end to end without a database. The view model itself is tested over Room in `TripViewModelRoomTest`.
 */
internal class TripHarness(
    seeded: TripSeed.Seeded = TripGallery.seed,
    private val withWeather: Boolean = true,
    /** When the forecast the screens show was fetched, if it is no longer fresh ("Updated 14:05"). */
    private val weatherUpdated: Instant? = null,
    /** The travel seed (places on more plans, a crossed-out picnic, a dinner) with a stub ETA source and its clock at 08:00 on the first day. */
    private val withTravel: Boolean = false,
    /** Optimise Day with nothing to fetch with (signed out, or Maps not configured): the run is the cache-less estimates-only one. */
    private val optimiseEstimatesOnly: Boolean = false,
    /** Optimise Day stays on "Checking travel times…": the run never comes back (the loading state, and Cancel cancelling it). */
    private val optimiseLoads: Boolean = false,
    /** The ideas board's votes the screens read (M9c); the actions below keep this account's vote in it as the store does. */
    initialVotes: TripVotes = TripVotes(),
    /** AI suggestions (AI trips A2): the state the screens read (null: nothing shows). Decisions answer as the server does ([TripAiGallery.after]). */
    initialAi: TripAiState? = null,
) {
    var aiState by mutableStateOf(initialAi)
    var aiBusy by mutableStateOf(false)

    /** What the probe answered, and whether the person is signed in (the sparkle needs both; AI trips A3). */
    var aiAvailable by mutableStateOf<Boolean?>(if (initialAi != null) true else null)
    var aiSignedIn by mutableStateOf(true)

    /** The Suggest Itinerary sheet's source: answers as the server does and mirrors what it holds onto [aiState]. */
    val aiSource = FakeTripAi(initialAi).also { source -> source.mirror = { aiState = it } }

    /** Whether the trip still has unsent plans (the sheet waits), and the members' names for another admin's run. */
    var aiUnsent = false
    val aiNames = mutableMapOf<UUID, String>()
    var aiBegins = 0
    var aiEnds = 0

    /** Whether an accepted draft of a local trip becomes a plan, as [com.mwbm.clearlist.core.data.TripAiLocalApply] makes it (AI trips A4). */
    var aiApplies = false

    private fun applyAccepted(state: TripAiState) {
        for (draft in state.suggestions) {
            val id = draft.acceptedItemId ?: continue
            if (draft.status != "accepted" || items.values.any { all -> all.any { it.id == id } }) continue
            val here = items[draft.listId].orEmpty()
            val plan =
                ListItem(
                    id = id,
                    name = draft.name,
                    sortOrder = (here.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                    dayDate = draft.dayDate,
                    startAt = draft.startAt,
                    endAt = draft.endAt,
                )
            items = items + (draft.listId to here + plan)
        }
    }

    /** The decisions the screens made, in order. */
    val aiActions = mutableListOf<TripAiAction>()

    /** A result for the next decisions instead of the server's (`checks_required`, a refusal): given the action, null to answer as the server does. */
    var aiScript: (TripAiAction) -> TripAiResult? = { null }
    var votes by mutableStateOf(initialVotes)
    val votesShownFor = mutableListOf<UUID>()
    var lists by mutableStateOf(seeded.lists)
    var items by mutableStateOf(seeded.items)
    var undo by mutableStateOf<TripUndo?>(null)
    var optimise by mutableStateOf<OptimiseUi?>(null)
    var optimiseUndo by mutableStateOf<OptimiseUndo?>(null)
    var shiftLater by mutableStateOf(true)
    var readOnly by mutableStateOf(false)
    var alert by mutableStateOf<TripAlert?>(null)

    /** Whether Find a Place is offered (the places client is configured); off unless a test turns it on. */
    var canFindPlace by mutableStateOf(false)

    /** Find a Place's canned search (iOS `UITestPlaceSeed`): the places whose names hold the query, and what it shows. */
    var places: List<Place> = emptyList()
    var placeSearch by mutableStateOf(PlaceSearch.State())

    /** The point the last search looked near (F7 §3). */
    var placeNear: com.mwbm.clearlist.core.featureslogic.TravelPoint? = null

    /** F8 §3: the stop suggestions each added stay resolved, as its form carried them to be counted. */
    val staySuggestions = mutableListOf<List<Pair<com.mwbm.clearlist.core.featureslogic.SuggestionTally.Kind, Boolean>>>()

    /** The phone's zone, as the screens read it (London unless a test moves the phone). */
    var deviceZone by mutableStateOf(TripGallery.LONDON)

    /** What an export gives, and the scopes it was asked for. */
    var exportOutcome: TripCalendarShare.Outcome = TripCalendarShare.Outcome.Nothing
    val exports = mutableListOf<com.mwbm.clearlist.core.featureslogic.TripCalendar.Scope>()
    val calls = mutableListOf<String>()

    /** The travel requests the gap rows made and took back: "want <from>|<to>", "unwant <from>|<to>". */
    val wants = mutableListOf<String>()
    var defaultTravelMode by mutableStateOf(TravelMode.WALK)
    private var travelRevision by mutableStateOf(0)

    /** The stub store's clock: a test moves it to move "now" for the gap rows. */
    val travelClock = TravelStub.Clock()
    private val travelStore: TravelEtaStore? = if (withTravel) TravelStub.store(travelClock) else null
    val travelCalls: Int get() = travelStore?.calls ?: 0
    val root: ClearList get() = lists.first { it.parentListId == null }

    val state: TripState
        get() =
            TripState(
                rootId = root.id,
                lists = lists,
                items = items,
                weatherUis = if (withWeather) TripGallery.weather(lists, weatherUpdated) else emptyMap(),
                shiftLater = shiftLater,
                defaultTravelMode = defaultTravelMode,
                travel = travelStore,
                travelRevision = travelRevision,
                readOnly = readOnly,
                votes = votes,
                ai = TripAiUi(aiState, aiBusy, aiAvailable, aiSignedIn),
                undo = undo,
                optimise = optimise,
                optimiseUndo = optimiseUndo,
                alert = alert,
                canFindPlace = canFindPlace,
                placeSearch = placeSearch,
                now = TripGallery.NOW,
                deviceZone = deviceZone,
            )

    private fun zone(stop: UUID) = state.zone(lists.first { it.id == stop })

    private fun update(
        stop: UUID,
        change: (List<ListItem>) -> List<ListItem>,
    ) {
        items = items + (stop to change(items[stop].orEmpty()))
    }

    val actions =
        TripActions(
            toggleCheck = { stop, item ->
                calls += "check $item"
                update(stop) { all -> all.map { if (it.id == item) it.copy(isChecked = !it.isChecked) else it } }
            },
            moveToDay = { stop, item, day ->
                calls += "move $item $day"
                update(stop) { TripPlanEdits.move(it, item, day, zone(stop), shiftLater) }
            },
            setTime = { stop, item, minute ->
                calls += "time $item $minute"
                update(stop) { TripPlanEdits.setTime(it, item, minute, zone(stop), shiftLater) }
            },
            planIdea = { stop, item, day, minute ->
                calls += "plan idea $item $day $minute"
                update(stop) { all ->
                    val moved = TripPlanEdits.move(all, item, day, zone(stop), shiftLater)
                    if (minute != null) TripPlanEdits.setTime(moved, item, minute, zone(stop), shiftLater) else moved
                }
            },
            drop = { stop, payloads, day ->
                val here = items[stop].orEmpty().map { it.id }.toSet()
                val ids = payloads.mapNotNull(com.mwbm.clearlist.core.featureslogic.PlanDrag::plan).filter { it in here }
                ids.forEach { id -> update(stop) { TripPlanEdits.move(it, id, day, zone(stop), shiftLater) } }
                ids.isNotEmpty()
            },
            ai =
                TripAiActions(
                    begin = { aiBegins++ },
                    end = { aiEnds++ },
                    sheet =
                        TripAiSheetPorts(
                            source = aiSource,
                            snapshot = { TripAiSnapshot.snapshot(root, lists, items) },
                            hasUnsent = { aiUnsent },
                            memberName = { aiNames[it] },
                            // The server steps run to their end at once, as a view model's scope would: nothing here waits.
                            launch = { block -> runBlocking { block() } },
                            now = { TripAiGallery.SERVER_TIME },
                            pollInterval = 1.seconds,
                        ),
                    perform = { action ->
                        aiActions += action
                        aiScript(action) ?: run {
                            val held = aiState
                            if (held == null) {
                                TripAiResult.Skipped
                            } else {
                                aiState = TripAiGallery.after(held, action).first
                                if (aiApplies && action is TripAiAction.Accept) applyAccepted(aiState!!)
                                TripAiResult.Done
                            }
                        }
                    },
                ),
            votesShown = { votesShownFor += it },
            setVote = { stop, item, voted ->
                calls += "vote $item $voted"
                val held = votes.tallies(stop)
                val tally = votes.tally(stop, item)
                val next =
                    when {
                        voted && !tally.mine -> VoteTally(tally.count + 1, true)
                        !voted && tally.mine -> VoteTally(tally.count - 1, false)
                        else -> tally
                    }
                votes = votes.copy(tallies = votes.tallies + (stop to (held + (item to next))))
            },
            shift = { stop, item, delta -> update(stop) { TripPlanEdits.shift(it, item, delta, zone(stop), shiftLater) } },
            reorder = { stop, day, item, index -> update(stop) { TripPlanEdits.reorder(it, day, item, index, zone(stop), shiftLater) } },
            addPlan = { stop, text, day, minute ->
                val draft = PlanTextParser.parse(text, Locale.UK)
                val current = state
                val node = lists.first { it.id == stop }
                val added =
                    draft?.let {
                        TripPlanEdits.addPlan(
                            it,
                            minute,
                            day,
                            items[stop].orEmpty(),
                            current.days(node),
                            zone(stop),
                            null,
                            TripGallery.NOW,
                            shiftLater,
                        )
                    }
                if (added != null) update(stop) { added.items }
                added != null
            },
            addStop = { parent, form ->
                calls += "addStop ${form.name}"
                val parentList = lists.first { it.id == parent }
                val stop =
                    com.mwbm.clearlist.core.featureslogic.TripTreeEdits.addStop(
                        form.name,
                        form.place,
                        form.firstDay,
                        form.lastDay,
                        parentList,
                        lists,
                        TripGallery.NOW,
                        TripGallery.LONDON,
                    )
                if (stop != null) {
                    lists = lists + stop
                    items = items + (stop.id to emptyList())
                }
            },
            saveStop = { nodeId, form ->
                val node = lists.first { it.id == nodeId }
                val oldDays = state.days(node)
                val zone = zone(nodeId)
                val start = form.firstDay?.let { TripTime.noon(it, zone) }
                val end =
                    if (form.firstDay != null &&
                        form.lastDay != null &&
                        form.lastDay > form.firstDay
                    ) {
                        TripTime.noon(form.lastDay, zone)
                    } else {
                        null
                    }
                val updated = node.copy(name = form.name.ifBlank { node.name }, eventDate = start, eventEndDate = end)
                lists = lists.map { if (it.id == nodeId) updated else it }
                val shrunk =
                    TripPlanEdits.shrink(
                        updated,
                        items[nodeId].orEmpty(),
                        oldDays,
                        state.days(updated),
                        node.eventDate,
                        node.eventEndDate,
                    )
                if (shrunk != null) {
                    items = items + (nodeId to shrunk.items)
                    undo = shrunk.undo
                }
            },
            placeQuery = { query, near ->
                placeNear = near
                val found = places.filter { query.isNotBlank() && it.name.contains(query.trim(), ignoreCase = true) }
                val suggestions = found.mapIndexed { index, place -> PlaceSearch.Suggestion(index, place.name, place.address.orEmpty()) }
                placeSearch = PlaceSearch.State(query, suggestions)
            },
            resolvePlace = { suggestion -> places.firstOrNull { it.name == suggestion.title } },
            addStay = { stop, form ->
                calls += "addStay ${form.name} ${form.firstDay} ${form.lastDay}"
                staySuggestions.add(form.suggestions)
                val first = form.firstDay
                val last = form.lastDay
                if (first != null && last != null) {
                    val drafts = TripStay.drafts(form.name, form.place, first, last, zone(stop), stop.toString())
                    update(stop) { existing ->
                        existing +
                            drafts.mapIndexed { index, draft ->
                                ListItem(
                                    name = draft.name,
                                    emoji = "",
                                    sortOrder = existing.size + index,
                                    dayDate = draft.dayDate,
                                    startAt = draft.start?.let(Instant::ofEpochSecond),
                                    place = draft.place,
                                    createdAt = TripGallery.NOW,
                                )
                            }
                    }
                }
            },
            undoShrink = {
                val value = undo
                if (value != null) {
                    val stop = lists.first { it.id == value.stopId }
                    TripPlanEdits.undo(value, stop, items[stop.id].orEmpty())?.let { (restoredStop, restored) ->
                        lists = lists.map { if (it.id == stop.id) restoredStop else it }
                        items = items + (stop.id to restored)
                    }
                    undo = null
                }
            },
            optimise = { stop, day ->
                calls += "optimise $day"
                optimise = OptimiseUi(stop, day)
                if (!optimiseLoads) {
                    val plans = OptimiseEdits.plans(items[stop].orEmpty(), day, defaultTravelMode)
                    val run = runBlocking { TravelMatrix.run(plans, zone(stop), if (optimiseEstimatesOnly) null else travelStore) }
                    optimise = OptimiseUi(stop, day, run)
                }
            },
            applyOptimised = {
                val sheet = optimise
                val run = sheet?.run
                if (sheet != null && run != null) {
                    when (
                        val outcome =
                            OptimiseEdits.apply(
                                run,
                                sheet.stopId,
                                sheet.day,
                                items[sheet.stopId].orEmpty(),
                                defaultTravelMode,
                            )
                    ) {
                        OptimiseEdits.Outcome.DayChanged -> optimise = sheet.copy(changed = true)
                        is OptimiseEdits.Outcome.Applied -> {
                            calls += "optimise applied ${outcome.written.size}"
                            items = items + (sheet.stopId to outcome.items)
                            optimise = null
                            optimiseUndo = outcome.undo
                        }
                    }
                }
            },
            closeOptimise = {
                calls += "optimise closed"
                optimise = null
            },
            undoOptimise = {
                val value = optimiseUndo
                if (value != null) {
                    calls += "optimise undone"
                    items = items + (value.stopId to OptimiseEdits.undo(value, items[value.stopId].orEmpty()).first)
                    optimiseUndo = null
                }
            },
            setShiftLater = { shiftLater = it },
            dismissAlert = { alert = null },
            wantTravel = { slot, request ->
                wants += "want $slot"
                travelStore?.want(slot, request)
                travelRevision = travelStore?.revision?.value ?: 0
            },
            unwantTravel = { slot, request ->
                wants += "unwant $slot"
                travelStore?.unwant(slot, request)
            },
            exportCalendar = { scope ->
                exports += scope
                exportOutcome
            },
            setTravelMode = { stop, item, mode ->
                calls += "travel $item ${mode.raw}"
                update(stop) { all -> all.map { if (it.id == item) it.copy(travelModeToNext = mode.raw) else it } }
            },
        )
}

/** The screen as the screenshots draw it: under a phone's status bar (Robolectric draws no system bars), sheets and prompts in place. */
@Composable
internal fun TripFrame(
    style: ClearlistStyle = ClearlistStyle.NATIVE,
    dark: Boolean = false,
    rtl: Boolean = false,
    content: @Composable () -> Unit,
) {
    ClearlistTheme(style = style, darkMode = dark) {
        CompositionLocalProvider(
            LocalTripNow provides { TripGallery.NOW },
            LocalStopSheetDetent provides com.mwbm.clearlist.core.designsystem.component.SheetDetent.Large,
            LocalSheetWindow provides inPlaceSheetWindow(62.dp),
            LocalPromptWindow provides InPlacePrompts,
            // The Day map draws its stand-in, so no test or screenshot loads MapLibre, a style or a tile.
            LocalDayMapRenderer provides RouteSchematic(),
            androidx.compose.ui.platform.LocalLayoutDirection provides
                if (rtl) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr,
        ) {
            Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                Spacer(Modifier.fillMaxWidth().height(62.dp))
                content()
            }
        }
    }
}

/**
 * The stub ETA source of the travel tests (iOS `UITestTravelSeed.StubProvider`, UtilitiesUITestSeeds.swift): times from the
 * straight-line distance, so the same pair always gives the same answer (walk 1.34 m/s; drive 6.7 m/s + 2 min; transit 5.5 m/s +
 * 5 min), behind the `places` client's shape, with the store's clock at 08:00 on the trip's first day.
 */
internal object TravelStub {
    /** 08:00 London (GMT in November) on the seed's first day. */
    val NOW: Instant = Instant.parse("${TripGallery.day(0)}T08:00:00Z")

    class Clock {
        var ms = 0L
    }

    fun store(clock: Clock): TravelEtaStore =
        TravelEtaStore(
            scope = CoroutineScope(Dispatchers.Unconfined),
            fetch = { body -> answer(body) },
            isSignedIn = { true },
            gate = null,
            cache = TravelCache(null),
            quota = TravelQuota(null),
            clock = { NOW.plusMillis(clock.ms) },
            monotonicMs = { clock.ms },
            sleep = { clock.ms += it },
            io = Dispatchers.Unconfined,
        )

    private fun point(json: JsonElement): Pair<Double, Double> =
        json.jsonObject.let { it.getValue("lat").jsonPrimitive.double to it.getValue("lng").jsonPrimitive.double }

    private fun answer(body: JsonObject): HttpResponse {
        val from = point(body.getValue("from"))
        val mode = body.getValue("mode").jsonPrimitive.content
        val etas =
            body.getValue("to").jsonArray.joinToString(",") { to ->
                val meters = distance(from, point(to))
                val seconds =
                    when (mode) {
                        "walk" -> meters / 1.34
                        "drive" -> meters / 6.7 + 120
                        else -> meters / 5.5 + 300
                    }
                """{"seconds":${Math.round(seconds)},"meters":${Math.round(meters)}}"""
            }
        return HttpResponse(200, """{"etas":[$etas]}""")
    }

    private fun distance(
        a: Pair<Double, Double>,
        b: Pair<Double, Double>,
    ): Double {
        val radius = 6_371_000.0
        val dLat = Math.toRadians(b.first - a.first)
        val dLng = Math.toRadians(b.second - a.second)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(a.first)) * cos(Math.toRadians(b.first)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * radius * asin(min(1.0, sqrt(h)))
    }
}
