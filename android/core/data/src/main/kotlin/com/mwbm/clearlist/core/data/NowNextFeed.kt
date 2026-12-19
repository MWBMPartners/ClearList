package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.NowNext
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextTrip
import com.mwbm.clearlist.core.featureslogic.TravelGaps
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import java.time.ZoneId
import java.util.UUID

/** The leg into a plan, as the Day screen's gap row would ask for it (iOS `NowNextLeg`, ServicesNowNext.swift:67-72). */
public data class NowNextLeg(
    /** `now-next|<from>|<to>`: the M6 store's slot. */
    val slot: String,
    val request: TravelRequest,
)

/**
 * What Now and next knows (iOS `NowNextCollection`, ServicesNowNext.swift:74-81): the timed plans of the account's live trips, the trips'
 * names, the legs that could be asked for, and each stop's zone. [NowNextNotices] and the widget read it.
 */
public data class NowNextData(
    val plans: List<NowNextPlan> = emptyList(),
    /** By the root's lowercase id. */
    val trips: Map<String, NowNextTrip> = emptyMap(),
    /** By plan id. */
    val legs: Map<String, NowNextLeg> = emptyMap(),
    /** By stop id. */
    val zones: Map<String, ZoneId> = emptyMap(),
)

/**
 * The timed plans of the account's live trips with their cached travel times (iOS `NowNextCollector`, ServicesNowNext.swift:83-137;
 * holiday plan M9a §2.2): [data] is rebuilt when a trip or plan changes, a travel answer arrives ([TravelEtaStore.revision]), the
 * default travel mode changes or the account does. Archived trips, templates, another account's shared trips and Ideas never appear;
 * a stale travel value is used and none gives no travel time. [collect] is the pure part.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public class NowNextFeed(
    private val trees: (scope: String) -> Flow<List<TripTreeRows>>,
    private val accountScope: Flow<String>,
    private val travel: TravelEtaStore,
    private val defaultMode: Flow<TravelMode>,
    /** The signed-in account's id, lowercase, or null. Read at each collection (the account can change). */
    private val myUserId: () -> String?,
    /** The zone a trip without a place reads in. Read each time: the device's zone can change. */
    private val fallbackZone: () -> ZoneId = ZoneId::systemDefault,
) {
    public val data: Flow<NowNextData> =
        combine(
            accountScope.distinctUntilChanged().flatMapLatest { trees(it) },
            travel.revision,
            defaultMode,
        ) { rows, _, mode ->
            collect(rows, mode, myUserId(), fallbackZone(), travel::value)
        }

    /** The data as it stands now. */
    public suspend fun current(): NowNextData = data.first()

    public companion object {
        /**
         * Reads each trip: its nodes in tree order, each node's days, each day's plans in day order; a plan with a start becomes a
         * [NowNextPlan] (an Idea is never read, because only day sections are walked).
         */
        public fun collect(
            rows: List<TripTreeRows>,
            defaultMode: TravelMode,
            myUserId: String?,
            fallbackZone: ZoneId,
            valueOf: (TravelRequest) -> TravelValue?,
        ): NowNextData {
            val plans = ArrayList<NowNextPlan>()
            val trips = LinkedHashMap<String, NowNextTrip>()
            val legs = LinkedHashMap<String, NowNextLeg>()
            val zones = LinkedHashMap<String, ZoneId>()
            val seen = HashSet<UUID>()
            for (tree in rows) {
                val lists = tree.lists.distinctBy { it.id }
                for (root in lists.filter(::isLiveRoot)) {
                    if (!seen.add(root.id)) continue
                    val rootId = root.id.toString().lowercase()
                    trips[rootId] = NowNextTrip(root.name, root.emoji, root.accentColorHex)
                    for (node in TripTree.tree(root.id, lists)) {
                        val zone = TripTree.zone(node, lists, fallbackZone)
                        val nodeId = node.id.toString().lowercase()
                        zones[nodeId] = zone
                        val items = tree.items[node.id].orEmpty()
                        val days = TripTree.days(node, lists, fallbackZone)
                        for (day in days) {
                            val onDay = TripPlanEdits.plans(items, day)
                            val byId = onDay.associateBy { it.id.toString() }
                            val legInto = TravelGaps.pairs(onDay.map(TripPlanEdits::travelPlan)).associate { it.to to it.from }
                            for (item in onDay) {
                                val start = item.startAt ?: continue
                                val planId = item.id.toString().lowercase()
                                var plan =
                                    NowNextPlan(
                                        id = planId,
                                        tripId = rootId,
                                        stopId = nodeId,
                                        day = day,
                                        name = item.name,
                                        placeName = item.place?.name,
                                        hasCoordinates = item.place != null,
                                        start = start.epochSecond,
                                        zoneId = zone.id,
                                        checked = item.isChecked,
                                        crossedOut = item.isCrossedOut,
                                        onDay = item.dayDate in days,
                                        remindsHere =
                                            NowNext.remindsHere(root.isSharedRemotely, item.assigneeKey, item.assignedToUserId, myUserId),
                                    )
                                val from = legInto[item.id.toString()]?.let(byId::get)
                                val request = from?.let { TravelRequests.gap(it, item, zone, defaultMode) }
                                if (from != null && request != null) {
                                    legs[planId] = NowNextLeg("now-next|${from.id.toString().lowercase()}|$planId", request)
                                    valueOf(request)?.seconds?.let { seconds ->
                                        plan = plan.copy(travelSeconds = seconds, travelMode = request.mode)
                                    }
                                }
                                plans += plan
                            }
                        }
                    }
                }
            }
            return NowNextData(plans, trips, legs, zones)
        }

        private fun isLiveRoot(list: ClearList): Boolean =
            list.isItinerary && list.parentListId == null && !list.isArchived && !list.isTemplate
    }
}

/**
 * The legs of the first [NowNext.LEGS_TO_ASK] upcoming plans within [NowNext.LEG_HORIZON] that have a leg and no value yet, through the
 * M6 store (its budgets, back-off and one-second debounce; iOS `NowNextService.askForLegs`, ServicesNowNext.swift:424-444). Foreground
 * only: the caller checks. Returns the legs it asked for.
 */
public fun NowNextData.askForLegs(
    now: Long,
    store: TravelEtaStore,
): List<NowNextLeg> {
    val asked =
        NowNext.legsWorthAsking(plans, now).mapNotNull { plan -> if (plan.travelSeconds == null) legs[plan.id] else null }
    for (leg in asked) store.want(leg.slot, leg.request)
    return asked
}
