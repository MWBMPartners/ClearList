package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Immutable
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.MatrixRun
import com.mwbm.clearlist.core.data.OptimiseUndo
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripDayLink
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.WeatherConditions
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.feature.listdetail.ListBills
import com.mwbm.clearlist.feature.listdetail.WeatherUi
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Where the trip's screens are: a node's overview or agenda, or one day of a stop (iOS `TripRoute`, ViewsTripRootView.swift:14-17). */
public sealed interface TripRoute {
    public data class Node(
        val id: UUID,
    ) : TripRoute

    public data class Day(
        val stop: UUID,
        val day: String,
    ) : TripRoute

    /** A packing or other checklist of the trip, opened from the hub (V2; iOS pushes `ListDetailView`). */
    public data class Checklist(
        val id: UUID,
    ) : TripRoute

    public companion object {
        /** A route as saved across a recreation. */
        public fun encode(route: TripRoute): String =
            when (route) {
                is Node -> "n:${route.id}"
                is Day -> "d:${route.stop}|${route.day}"
                is Checklist -> "l:${route.id}"
            }

        public fun decode(text: String): TripRoute? =
            try {
                when {
                    text.startsWith("n:") -> Node(UUID.fromString(text.substring(2)))
                    text.startsWith("d:") -> text.substring(2).split("|").let { Day(UUID.fromString(it[0]), it[1]) }
                    text.startsWith("l:") -> Checklist(UUID.fromString(text.substring(2)))
                    else -> null
                }
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

/**
 * Opens the day a link or a "Leave in 10 min" reminder named (iOS `TripDayLinkOpener`, ViewsTripRootView.swift:58-116; holiday plan M9a
 * §2.8): `clearlist.openTripDay` = `<stop>|<day>`. When the stop is in this trip its Day screen is pushed once and the key cleared; a key
 * that isn't valid is cleared; and one naming another trip's stop is left for that trip.
 */
internal object TripDayLinkOpener {
    sealed interface Resolution {
        data class Open(
            val stop: UUID,
            val day: String,
        ) : Resolution

        /** Not a valid key. */
        data object Clear : Resolution

        /** Another trip's stop (or nothing stored): left for its own screen. */
        data object Keep : Resolution
    }

    fun resolve(
        stored: String,
        stops: Set<UUID>,
    ): Resolution {
        if (stored.isEmpty()) return Resolution.Keep
        val target = TripDayLink.parseStored(stored)
        val stop = target?.let { Ids.parse(it.stopId) } ?: return Resolution.Clear
        return if (stop in stops) Resolution.Open(stop, target.day) else Resolution.Keep
    }
}

/** What Undo restores, and what it says (iOS `TripPlanEdits.Undo`, shown by `TripUndoToast`). */
public typealias TripUndo = TripPlanEdits.Undo

/**
 * The Optimise Day sheet's state (iOS `OptimiseDaySheet`'s `run` and `showChanged`): loading while [run] is null, then the solved
 * order; [changed] shows "The Day Changed" after "Use This Order" found the day different from when the run read it.
 */
public data class OptimiseUi(
    val stopId: UUID,
    val day: String,
    val run: MatrixRun? = null,
    val changed: Boolean = false,
)

/** A message the trip's screen shows in an alert ("Couldn't Move the Stop"). */
public enum class TripAlert {
    /** A shared trip's stop moves out online only. */
    MOVE_OUT_OFFLINE,

    /** The server keeps a stop that holds bills in its trip (seams review S3). */
    MOVE_OUT_HAS_BILLS,
}

/**
 * The trip's bills as its screens offer them (seams review S1; iOS `TripNodeContent.billItems` and `TripNodeBills`,
 * ViewsTripRootView.swift): each node's More ▸ Scan Bill and Bills (n) and its pick banner ([TripBills]' rules over the node's
 * scope), and each list's own bills for the Bills list's sections. A shared trip's are the server's, a personal one's this
 * device's.
 */
@Immutable
public data class TripBillsState(
    /** Each node's menu items and banner, by node id. */
    val byNode: Map<UUID, ListBills> = emptyMap(),
    /** Each list's own bills, newest first, by list id. */
    val byList: Map<UUID, List<BillSnapshot>> = emptyMap(),
) {
    /** [nodeId]'s More ▸ Scan Bill and Bills (n) (its own and its stops'), and its pick banner. */
    public fun of(nodeId: UUID): ListBills = byNode[nodeId] ?: ListBills()

    /** One list's own bills. */
    public fun bills(listId: UUID): List<BillSnapshot> = byList[listId].orEmpty()
}

/** A notification's bill to open: on [nodeId], a list of this trip (iOS `TripNodeBills.openRequestedBill`, ViewsTripRootView.swift). */
public data class RequestedBill(
    val nodeId: UUID,
    val billId: UUID,
)

/**
 * What More ▸ Mute Alerts / Unmute Alerts answered on a trip (iOS `TripNodeContent.setAlertsMuted`'s toasts, ViewsTripRootView.swift):
 * "Alerts muted for this trip", "Alerts back on for this trip", or "Couldn't change alerts. Check your connection."
 */
public enum class TripMuteResult { MUTED, ALERTS_ON, FAILED }

/** What an added stop asks the screen to follow up with (iOS `StopSaveResult`, ViewsStopDetailsSheet.swift:20-25). */
public data class FirstStopPrompt(
    val stopId: UUID,
    val stopName: String,
    val fromId: UUID,
)

/** The stop sheet's form, as saved (iOS `StopDetailsSheet.save`, :183-197). */
public data class StopForm(
    val name: String,
    val place: Place?,
    val firstDay: String?,
    val lastDay: String?,
    /** F6 §2 (docs/plans/designs/F6-stay-finds-its-leg.md): the leg a stay goes in, when the hotel or the Stop row chose it. */
    val stayLeg: UUID? = null,
    /**
     * F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): each stop suggestion the sheet resolved, kept as offered or
     * changed, counted on this device once the stay is added (iOS `stayResolutions`).
     */
    val suggestions: List<Pair<SuggestionTally.Kind, Boolean>> = emptyList(),
)

/**
 * What the trip's screens read (iOS `TripTreeReader`'s lists plus the `@Query`/`@AppStorage` values the views use): the
 * trip's lists and their plans, forecasts, the settings that shape the cards, and what sits over them.
 */
@Immutable
public data class TripState(
    val rootId: UUID,
    /** False until the tree has been read once. */
    val loaded: Boolean = true,
    val lists: List<ClearList> = emptyList(),
    /** Each list's plans, by list id. */
    val items: Map<UUID, List<ListItem>> = emptyMap(),
    /** The weather held for each node's place and range (the strip's inputs, M4), by list id. */
    val weatherUis: Map<UUID, WeatherUi> = emptyMap(),
    val fahrenheit: Boolean = false,
    val shiftLater: Boolean = true,
    val crossOutGesture: CrossOutGesture = CrossOutGesture.DOUBLE_TAP,
    /** Settings ▸ Lists ▸ Default Travel Mode: the mode of a gap whose earlier plan sets none (M6). */
    val defaultTravelMode: TravelMode = TravelMode.WALK,
    /** The travel times the gap rows read (M6); null where none are fetched. */
    val travel: TravelEtaStore? = null,
    /** Bumped when an answer changes, so the rows that read [travel] redraw. */
    val travelRevision: Int = 0,
    /** An archived trip reads as its screens with nothing to change (M5 design 6.3). */
    val readOnly: Boolean = false,
    val canFindPlace: Boolean = false,
    val placeSearch: PlaceSearch.State = PlaceSearch.State(),
    val undo: TripUndo? = null,
    /** The Optimise Day sheet while it is open (M9a); null when it isn't. */
    val optimise: OptimiseUi? = null,
    /** What the Day screen's Undo toast after "Use This Order" restores, for 5 seconds. */
    val optimiseUndo: OptimiseUndo? = null,
    val firstStopPrompt: FirstStopPrompt? = null,
    val alert: TripAlert? = null,
    val activity: List<ActivityEntry> = emptyList(),
    /** The ideas board's votes (M9c): which stops show them and each stop's tallies. */
    val votes: TripVotes = TripVotes(),
    /** AI suggestions (AI trips A2): the trip's state when they show at all, else nothing. */
    val ai: TripAiUi = TripAiUi(),
    /** The trip was deleted, left or moved out: the screen closes. */
    val isGone: Boolean = false,
    /** The device's clock and zone, as the screens read "today", "now" and "your time". */
    val now: Instant = Instant.now(),
    val deviceZone: ZoneId = ZoneId.systemDefault(),
) {
    public fun list(id: UUID): ClearList? = lists.firstOrNull { it.id == id }

    public val root: ClearList? get() = lists.firstOrNull { it.id == rootId }

    public fun items(id: UUID): List<ListItem> = items[id].orEmpty()

    // The tree's answers are read by every row of every recomposition, from one immutable state: worked out once, on first read.
    // A node that isn't the one held under its id (an edited copy) is worked out afresh, as the tree would.
    private val index: Map<UUID, ClearList> by lazy(LazyThreadSafetyMode.PUBLICATION) { TripTree.index(lists) }

    private val childrenByParent: Map<UUID, List<ClearList>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        lists
            .filter { it.parentListId != null && it.parentListId != it.id }
            .groupBy { it.parentListId!! }
            .mapValues { (parent, group) -> TripTree.children(parent, group) }
    }

    private val zones: Map<UUID, ZoneId> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        index.mapValues { (_, node) -> TripTree.zone(node, index, deviceZone) }
    }

    private val daysById: Map<UUID, List<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        index.mapValues { (_, node) -> TripTree.days(node, index, deviceZone) }
    }

    private val tripDaysCache: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        TripTime.tripDays(TripTree.tree(rootId, lists).map(::days))
    }

    public fun children(id: UUID): List<ClearList> = childrenByParent[id].orEmpty()

    public fun days(node: ClearList): List<String> =
        if (index[node.id] === node) daysById.getValue(node.id) else TripTree.days(node, index, deviceZone)

    public fun tripDays(): List<String> = tripDaysCache

    public fun zone(node: ClearList): ZoneId =
        if (index[node.id] === node) zones.getValue(node.id) else TripTree.zone(node, index, deviceZone)

    /** Who may do what (iOS `TripNodeContent.access`, ViewsTripRootView.swift:225-228). */
    public val access: TripAccess
        get() =
            if (readOnly) {
                TripAccess(canShape = false, canEdit = false)
            } else {
                root.let { TripAccess(it?.isSharedRemotely == true, it?.shareRole?.raw) }
            }

    /**
     * Whether [node]'s Idea cards carry votes (iOS `StopAgendaVotes.shows`, ViewsStopAgendaView.swift:680-683; M9c §A6): the trip
     * is shared and neither archived nor read-only, this account isn't revoked, and the store says to show them (a member, the
     * server has votes).
     */
    public fun showsVotes(node: ClearList): Boolean {
        if (readOnly) return false
        val root = root ?: return false
        return root.isSharedRemotely && !root.isArchived && root.shareRole != ShareRole.REVOKED && node.id in votes.shown
    }

    /** The stops a plan can move to: every other stop of the trip (iOS `TripPlanOps.actions`, :119-131). */
    public fun otherStops(stop: ClearList): List<ClearList> = TripTree.tree(rootId, lists).filter { it.id != stop.id && it.isStop }

    public fun planCount(node: ClearList): Int = TripTree.tree(node.id, lists).sumOf { items(it.id).size }

    /** [node]'s forecast for the days it has: the day's symbol, condition name and high (iOS `StopWeather`, ViewsStopAgendaView.swift:112-137). */
    public fun weatherUi(node: ClearList): WeatherUi? = weatherUis[node.id]

    public fun weather(node: ClearList): Map<String, TripText.DayWeather> {
        val forecast = weatherUis[node.id]?.forecast ?: return emptyMap()
        return forecast.days.associate { it.date to dayWeather(it) }
    }

    private fun dayWeather(day: WeatherDay): TripText.DayWeather =
        TripText.DayWeather(
            WeatherConditions.table[day.condition]?.name ?: day.condition,
            WeatherConditions.symbol(day.condition),
            com.mwbm.clearlist.core.featureslogic.TemperatureText
                .degrees(day.highC, fahrenheit),
        )

    /** The first days' forecast for a stop card (up to four of the stop's own days). */
    public fun cardWeather(node: ClearList): List<WeatherDay> {
        val forecast = weatherUis[node.id]?.forecast ?: return emptyList()
        val days = days(node).toSet()
        return forecast.days.filter { it.date in days }.take(CARD_WEATHER_DAYS)
    }

    /** Whether [node]'s weather is worth loading: only for stops under way or starting within 14 days (ViewsTripOverviewView.swift:201-208). */
    public fun wantsWeather(node: ClearList): Boolean {
        val days = days(node)
        val first = days.firstOrNull() ?: return false
        val last = days.last()
        val today = TripTime.localDate(now, zone(node))
        val soon =
            TripTime
                .parseDay(today)
                ?.plusDays(WEATHER_SOON_DAYS)
                ?.toString() ?: today
        return last >= today && first <= soon
    }

    /** The plans of [node] with a time on its first trip day, for the countdown (iOS `TripHeader`, :134-137). */
    public fun startsOnFirstDay(first: String?): List<Instant> =
        TripTree.tree(rootId, lists).flatMap { list -> items(list.id).filter { it.dayDate == first }.mapNotNull { it.startAt } }

    public companion object {
        internal const val CARD_WEATHER_DAYS: Int = 4
        internal const val WEATHER_SOON_DAYS: Long = 14
    }
}
