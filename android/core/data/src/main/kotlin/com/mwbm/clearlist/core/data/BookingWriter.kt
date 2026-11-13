package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.BookingDraft
import com.mwbm.clearlist.core.featureslogic.BookingReview
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** What Add did (iOS `BookingAddResult`). */
public data class BookingAddResult(
    val added: Int,
    val tripName: String,
    val rootId: UUID,
)

/**
 * Applies a reviewed import to a trip (M9b design §1.10; iOS `BookingWriter`): the accepted trip dates (the Stop Details
 * save), the accepted new stops in order of first day, then the included plans, each stop's in one repository write. They go
 * through the normal trip edits, so a shared trip syncs them as any edit. Imported plans never re-flow the person's other
 * plans (D10), and `source` stays `manual` (API_CONTRACT §7.5).
 */
public class BookingWriter(
    private val repository: ListRepository,
    private val trips: TripRepository,
    private val store: ListStore,
    private val deviceZone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) {
    /**
     * Writes [review]. [rootId] is the existing trip, or null for "New Trip", which is created here (named for the trip-dates
     * city, else "Trip") and always takes the trip dates. Null, with nothing written, when there's nothing to add or the
     * trip has gone.
     */
    public suspend fun apply(
        review: BookingReview,
        rootId: UUID?,
    ): BookingAddResult? {
        if (!review.canAdd) return null
        val drafts = review.drafts.filter { it.included }
        val existing = rootId != null
        var root: ClearList
        var lists: List<ClearList>
        if (rootId != null) {
            lists = trips.tree(rootId)
            root = lists.firstOrNull { it.id == rootId } ?: return null
        } else {
            root = repository.createList(newTrip(review.tripDates?.city ?: "Trip"))
            lists = listOf(root)
        }
        // Trip dates.
        val dates = review.tripDates
        if (dates != null && (!existing || review.acceptsTripDates)) {
            saveDetails(root, dates.place ?: EventPlace.effective(root), dates.firstDay, dates.lastDay, lists)
            lists = trips.tree(root.id)
            root = lists.firstOrNull { it.id == root.id } ?: root
        }
        // New stops, in order of first day.
        val created = HashMap<Int, ClearList>()
        val accepted =
            review.stops.indices
                .filter { review.acceptsStop(it) }
                .sortedWith(compareBy({ review.stops[it].firstDay }, { it }))
        for (index in accepted) {
            val proposal = review.stops[index]
            val stop = trips.addStop(proposal.name, proposal.place, proposal.firstDay, proposal.lastDay, root) ?: continue
            created[index] = stop
            lists = lists + stop
        }
        // Plans, each stop's in one write.
        val byStop = LinkedHashMap<UUID, MutableList<BookingDraft>>()
        for (draft in drafts) {
            val stop =
                when (val target = draft.target) {
                    is BookingTarget.Node -> lists.firstOrNull { it.id.toString().lowercase(Locale.ROOT) == target.id } ?: root
                    is BookingTarget.NewStop -> created[target.index] ?: root
                    BookingTarget.NotInStop -> root
                }
            byStop.getOrPut(stop.id) { mutableListOf() } += draft
        }
        var added = 0
        for ((stopId, stopDrafts) in byStop) {
            val stop = lists.firstOrNull { it.id == stopId } ?: continue
            added += addPlans(stop, stopDrafts)
        }
        return BookingAddResult(added, root.name, root.id)
    }

    /**
     * [draft]'s plans on [stop]: each with every draft field set through its `ServerBounds` rule (iOS `addImported`), its day
     * normalised without re-flowing. Returns how many were added.
     */
    private suspend fun addPlans(
        stop: ClearList,
        drafts: List<BookingDraft>,
    ): Int {
        var renumbered: List<ListItem> = emptyList()
        var before: List<ListItem> = emptyList()
        val written =
            repository.addItems(stop) { _, existing ->
                before = existing
                var all = existing
                val made = ArrayList<ListItem>()
                for (draft in drafts) {
                    val item = item(draft, all) ?: continue
                    all = all + item
                    made += item
                    item.dayDate?.let { all = TripPlanEdits.normalize(all, it) }
                }
                renumbered = all
                // Only the new plans are written here: they carry their final order.
                made.map { plan -> all.first { it.id == plan.id } }
            }
        // A day's other plans may take a new place in the order; only their order changes (no time moves).
        val byId = before.associateBy { it.id }
        for (plan in renumbered) {
            val old = byId[plan.id] ?: continue
            if (old.sortOrder != plan.sortOrder) repository.editItem(stop, plan.id) { it.copy(sortOrder = plan.sortOrder) }
        }
        return written.size
    }

    private fun item(
        draft: BookingDraft,
        existing: List<ListItem>,
    ): ListItem? {
        val name = SwiftText.trimmed(ServerBounds.text(SwiftText.trimmed(draft.name), ServerBounds.NAME_LENGTH))
        if (name.isEmpty()) return null
        val day = ServerBounds.dayDate(draft.dayDate)
        val times = ServerBounds.planTimes(draft.start, draft.end, null)
        val cost = ServerBounds.cost(draft.costMinor, draft.currency)
        val notes =
            draft.notes?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) }?.takeIf { SwiftText.trimmed(it).isNotEmpty() }
        var order = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
        if (day != null) order = (existing.filter { it.dayDate == day }.maxOfOrNull { it.sortOrder } ?: -1) + 1
        return ListItem(
            name = name,
            emoji = "",
            sortOrder = order,
            dayDate = day,
            startAt = times.first?.let(Instant::ofEpochSecond),
            endAt = times.second?.let(Instant::ofEpochSecond),
            place = ServerBounds.place(draft.place),
            bookingRef = ServerBounds.bookingRef(draft.bookingRef),
            costMinor = cost?.first,
            currency = cost?.second,
            notes = notes,
            travelModeToNext = draft.travelModeToNext,
            createdAt = clock(),
        )
    }

    /**
     * The Stop Details / Trip Details save (iOS `TripPlanEdits.saveDetails`; the same edit as `TripViewModel.saveStop`, so the
     * trip-dates proposal applies exactly what the sheet does): the name kept, the place pair, the range at local noon in the
     * node's (new) zone, `rezone` when the zone changed and `shrink` for days the new range lacks.
     */
    private suspend fun saveDetails(
        node: ClearList,
        place: Place?,
        firstDay: String?,
        lastDay: String?,
        lists: List<ClearList>,
    ) {
        val zone = deviceZone()
        val items = lists.associate { it.id to store.items(it.key) }
        val oldDays = TripTree.days(node, lists, zone)
        val oldZone = TripTree.zone(node, lists, zone)
        val oldStart = node.eventDate
        val oldEnd = node.eventEndDate
        val bounded = ServerBounds.place(place)
        val withPlace = node.copy(eventPlace = bounded?.name, place = bounded)
        val newZone = TripTree.zone(withPlace, lists.map { if (it.id == node.id) withPlace else it }, zone)
        val start = if (firstDay != null) TripTime.noon(firstDay, newZone) else null
        val end = if (firstDay != null && lastDay != null && lastDay > firstDay) TripTime.noon(lastDay, newZone) else null
        val updated = withPlace.copy(eventDate = start, eventEndDate = end)
        repository.editList(node) { it.copy(eventPlace = updated.eventPlace, place = updated.place, eventDate = start, eventEndDate = end) }
        var latest = lists.map { if (it.id == node.id) updated else it }
        var current = items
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
            current = items + moved.items
        }
        val newDays = TripTree.days(updated, latest, zone)
        val shrunk = TripPlanEdits.shrink(updated, current[node.id].orEmpty(), oldDays, newDays, oldStart, oldEnd)
        if (shrunk != null) write(updated, current[node.id].orEmpty(), shrunk.items)
    }

    /** Writes what [changed] differs in from the stored plans of [stop]: only those items, as one edit each. */
    private suspend fun write(
        stop: ClearList,
        before: List<ListItem>,
        changed: List<ListItem>,
    ) {
        val old = before.associateBy { it.id }
        for (item in changed) {
            if (old[item.id] == item) continue
            repository.editItem(stop, item.id) {
                it.copy(
                    sortOrder = item.sortOrder,
                    startAt = item.startAt,
                    endAt = item.endAt,
                    durationMinutes = item.durationMinutes,
                    dayDate = item.dayDate,
                )
            }
        }
    }

    /** A new trip, as the New List sheet's Trip kind makes it (M5 §6.2; iOS `TripTreeEdits.newTrip`): the itinerary layout. */
    private fun newTrip(name: String): ClearList {
        val kind = ListKind.all.first { it.id == "trip" }
        val now = clock()
        return ClearList(
            name = SwiftText.trimmed(ServerBounds.text(name, ServerBounds.NAME_LENGTH)).ifEmpty { "Trip" },
            emoji = kind.emoji,
            listType = kind.type,
            accentColorHex = kind.colorHex,
            layout = TripLayout.ITINERARY,
            createdAt = now,
            updatedAt = now,
        )
    }
}
