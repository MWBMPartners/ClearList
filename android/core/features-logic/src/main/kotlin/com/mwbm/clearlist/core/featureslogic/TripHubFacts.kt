package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

// What the trip hub stores on a trip and on a booked plan (V2 P7; ARCHITECTURE.md A11, API_CONTRACT §18), read into the
// facts the pure rules take. iOS ServicesTripHub.swift. `TripHubRepository` (`core/data`) does the writing.

/** How many people go on this trip, 1 to 99. */
public val ClearList.tripTravellers: Int? get() = travellers?.takeIf { it in 1..99 }

/** Within 1 to 99; null takes the number away, marked so that a personal trip's backup clears it too. */
public fun ClearList.withTripTravellers(count: Int?): ClearList =
    copy(travellers = count?.coerceIn(1, 99) ?: if (travellers == null) null else 0)

/** The trip's budget. */
public val ClearList.tripBudget: TripHubMoney?
    get() = budget(projectBudgetMinor, projectBudgetCurrency)?.let { TripHubMoney(it.first, it.second) }

/** Null when [budget] is out of bounds (`ServerBounds.cost`, more than nothing); a null budget takes it away. */
public fun ClearList.withTripBudget(budget: TripHubMoney?): ClearList? {
    if (budget == null) return copy(projectBudgetMinor = if (projectBudgetMinor == null) null else 0, projectBudgetCurrency = null)
    val (minor, currency) = budget(budget.minor, budget.currency) ?: return null
    return copy(projectBudgetMinor = minor, projectBudgetCurrency = currency)
}

private fun budget(
    minor: Long?,
    currency: String?,
) = ServerBounds.cost(minor, currency)?.takeIf { it.first > 0 }

/** A booked plan's last moment to cancel. */
public val ListItem.cancelBy: StoredCancelBy? get() = StoredCancelBy.parse(cancelByText)

public fun ListItem.withCancelBy(cancelBy: StoredCancelBy?): ListItem {
    val text = cancelBy?.text.orEmpty()
    return if (text == cancelByText.orEmpty()) this else copy(cancelByText = text)
}

/** What the last confirmation said, kept here only when the inbox doesn't. */
public val ListItem.bookingSaid: BookingSaid? get() = BookingSaid.parse(bookingSaidJson)

/**
 * A trip read once: [lists] are its root and stops, [items] their items by list, [fallback] the zone a trip without a place
 * reads in.
 */
public class TripHubFacts(
    public val root: ClearList,
    lists: List<ClearList>,
    private val items: Map<UUID, List<ListItem>>,
    private val fallback: ZoneId = ZoneId.systemDefault(),
) {
    public val lists: List<ClearList> = TripTree.tree(root.id, lists)
    private val byId = TripTree.index(this.lists)

    public fun plans(list: ClearList): List<ListItem> = TripPlanEdits.plans(items[list.id].orEmpty())

    public fun zone(list: ClearList): ZoneId = TripTree.zone(list, byId, fallback)

    /** A list in the trip that is a checklist, not a stop: a packing, to-do, shopping or gift list ([TripCopy]'s rule). */
    public fun isChecklist(list: ClearList): Boolean =
        list.id != root.id && TripCopy.isChecklist(list.listType.raw, list.isItinerary, root.listType.raw)

    /** The trip and its stops, without its checklists. */
    public val nodes: List<ClearList> get() = lists.filter { !isChecklist(it) }

    /** The trip's packing lists. A trip that is itself of type packing has none: its stops look the same. */
    public val packingLists: List<ClearList> get() = lists.filter { it.listType == ListType.PACKING && isChecklist(it) }

    /** What is on those lists, crossed-out items aside; null without a packing list. */
    public val packing: TripHubPacking?
        get() {
            val packing = packingLists.ifEmpty { return null }.flatMap(::plans).filter { !it.isCrossedOut }
            return TripHubPacking(left = packing.count { it.isOpen }, total = packing.size)
        }

    /** The plans on days still to come that overlap ([TripDayRows]), for Home and the hub alike. */
    public fun clashes(now: Instant): List<HomeTripFact.Clash> =
        lists.flatMap { stop ->
            val today = HomeDays.text(now, zone(stop))
            TripTree.days(stop, byId, fallback).filter { it >= today }.flatMap { day ->
                val plans = TripPlanEdits.plans(items[stop.id].orEmpty(), day).filter { !it.isChecked }
                val names = plans.associate { it.id.toString() to it.name }
                TripDayRows.overlapping(plans.map(TripPlanEdits::rowPlan)).map { (id, other) ->
                    HomeTripFact.Clash(
                        stopID = stop.id.toString().lowercase(),
                        day = day,
                        planID = id.lowercase(),
                        planName = names[id].orEmpty(),
                        otherName = other,
                    )
                }
            }
        }

    /** What [SavedPlaces.rows] takes: the trip's and its stops' ideas, their plans with a place, and its checklists' items with a place. */
    public fun savedPlaces(): List<SavedPlaces.Entry> =
        lists.flatMap { list ->
            val checklist = isChecklist(list)
            val days = if (checklist) emptySet() else TripTree.days(list, byId, fallback).toSet()
            plans(list).mapNotNull { item ->
                val place = item.place
                val day = item.dayDate?.takeIf { it in days }
                val idea = !checklist && day == null
                if (!idea && place == null) return@mapNotNull null
                SavedPlaces.Entry(
                    id = item.id.toString(),
                    name = item.name,
                    placeName = place?.name,
                    lat = place?.latitude,
                    lng = place?.longitude,
                    mapsId = place?.appleMapsId,
                    day = day,
                    list = list.name.takeIf { checklist },
                    crossedOut = item.isCrossedOut,
                )
            }
        }

    /** What [TripHub.make] takes. [bills] are those the trip's bills list shows. */
    public fun input(
        now: Instant,
        bills: List<BillSnapshot> = emptyList(),
    ): TripHubInput {
        val days = TripTree.tripDays(root.id, lists, fallback)
        return TripHubInput(
            today = TripTime.localDate(now, zone(root)),
            now = now.epochSecond,
            startDay = days.firstOrNull(),
            endDay = days.lastOrNull(),
            // A checklist's items aren't plans, unless someone gave one a day or a booking reference.
            plans =
                lists
                    .flatMap { list -> plans(list).filter { !isChecklist(list) || it.dayDate != null || it.bookingRef != null } }
                    .map(::plan),
            clashes = clashes(now).map { TripHubClash(it.planID, it.day, it.planName, it.otherName) },
            packing = packing,
            budgets = listOfNotNull(root.tripBudget),
            bills = bills.map { TripHubMoney(BillMath.split(it.input)?.total, it.currency) },
        )
    }

    /** What [TripTravel.make] takes: the stops and the plans, each day read in its stop's zone. */
    public fun travel(now: Instant): TripTravelInput {
        val stops =
            nodes.filter { it.id != root.id }.map { stop ->
                val days = TripTree.days(stop, byId, fallback)
                TripTravelStop(stop.name, stop.place?.name, days.firstOrNull(), days.lastOrNull())
            }
        val travel =
            nodes.flatMap { stop ->
                val zone = zone(stop)
                plans(stop).map { item ->
                    TripTravelPlan(
                        id = item.id.toString(),
                        name = item.name,
                        kind = item.bookingSaid?.facts?.type,
                        day = item.dayDate,
                        start = item.startAt?.epochSecond,
                        endDay = item.endAt?.let { TripTime.localDate(it.epochSecond, zone) },
                        end = item.endAt?.epochSecond,
                        cancelled = item.isCrossedOut,
                    )
                }
            }
        return TripTravelInput(TripTime.localDate(now, zone(root)), stops, travel)
    }

    private fun plan(item: ListItem): TripHubPlan {
        val isStay = item.name.startsWith(StayPlanNames.CHECK_IN) || item.name.startsWith(StayPlanNames.CHECK_OUT)
        return TripHubPlan(
            id = item.id.toString(),
            name = item.name,
            day = item.dayDate,
            start = item.startAt?.epochSecond,
            booking = isStay || item.bookingSaid != null || item.cancelBy != null,
            bookingRef = item.bookingRef,
            hasPlace = item.place != null,
            done = item.isChecked,
            cancelled = item.isCrossedOut,
            cancelBy = item.cancelBy?.by?.text,
            costMinor = item.costMinor,
            currency = item.currency,
        )
    }

    /** The trip as a [StayDraft], [StayPlanner] and [StayDraft.accept] read it. */
    public fun stayTrip(): StayTrip {
        val ids = nodes.map { it.id }.toSet()
        return StayTrip(
            days = TripTree.tripDays(root.id, lists, fallback),
            nodes =
                nodes.map { node ->
                    StayTripNode(
                        id = node.id.toString(),
                        days = TripTree.days(node, byId, fallback),
                        hasStops = TripTree.children(node.id, lists).any { it.id in ids },
                    )
                },
            plans =
                nodes.flatMap { node ->
                    plans(node).map { item ->
                        val start = item.startAt
                        val length = item.endAt?.takeIf { start != null }?.let { ((it.epochSecond - start!!.epochSecond) / 60).toInt() }
                        StayTripPlan(
                            id = item.id.toString(),
                            node = node.id.toString(),
                            name = item.name,
                            day = item.dayDate,
                            minutes = item.durationMinutes ?: length,
                            lat = item.place?.latitude,
                            lng = item.place?.longitude,
                            cancelled = item.isCrossedOut,
                        )
                    }
                },
        )
    }

    /** What [TripCopy.plan] takes. [votes] are an item's votes, by its id, and [photos] the items that have one. */
    public fun copyInput(
        newStartDay: String,
        parts: List<String>,
        now: Instant,
        members: Int = 0,
        bills: Int = 0,
        votes: Map<UUID, Int> = emptyMap(),
        photos: Set<UUID> = emptySet(),
    ): TripCopyInput =
        TripCopyInput(
            rootID = root.id.toString(),
            newStartDay = newStartDay,
            deviceZone = fallback.id,
            now = now.epochSecond,
            parts = parts,
            lists = lists.map { read(it, votes, photos) },
            members = members,
            bills = bills,
        )

    private fun read(
        list: ClearList,
        votes: Map<UUID, Int>,
        photos: Set<UUID>,
    ): TripCopyList {
        val zone = zone(list)
        val budget = list.tripBudget
        return TripCopyList(
            id = list.id.toString(),
            name = list.name,
            parentID = list.parentListId?.toString(),
            emoji = list.emoji,
            type = list.listType.raw,
            itinerary = list.isItinerary,
            order = list.sortOrderInParent,
            place = EventPlace.effective(list)?.let(::read) ?: list.eventPlace?.takeIf { it.isNotEmpty() }?.let { TripCopyPlace(it) },
            firstDay = list.eventDate?.let { TripTime.localDate(it, zone) },
            lastDay = EventRange.effectiveEnd(list)?.let { TripTime.localDate(it, zone) },
            budgetMinor = budget?.minor,
            currency = budget?.currency,
            items = plans(list).map { read(it, votes[it.id] ?: 0, it.id in photos) },
        )
    }

    private fun read(
        item: ListItem,
        votes: Int,
        hasPhoto: Boolean,
    ) = TripCopyItem(
        id = item.id.toString(),
        name = item.name,
        emoji = item.emoji,
        quantity = item.quantity,
        unit = item.unit,
        category = item.category.raw,
        notes = item.notes,
        link = item.link,
        day = item.dayDate,
        start = item.startAt?.epochSecond,
        end = item.endAt?.epochSecond,
        durationMinutes = item.durationMinutes,
        travelModeToNext = item.travelModeToNext,
        place = item.place?.let(::read),
        sortOrder = item.sortOrder,
        due = item.dueDate?.epochSecond,
        bookingRef = item.bookingRef,
        costMinor = item.costMinor,
        attachments = if (hasPhoto) 1 else 0,
        assigned = item.assignedTo != null || item.assignedToUserId != null,
        ticked = item.isChecked,
        crossedOut = item.isCrossedOut,
        votes = votes,
    )

    private fun read(place: Place) =
        TripCopyPlace(place.name, place.address, place.latitude, place.longitude, place.timeZoneId, place.appleMapsId)
}
