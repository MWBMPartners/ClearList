package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.BookingDraft
import com.mwbm.clearlist.core.featureslogic.BookingReview
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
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
            // The Stop Details save itself (the name kept), so the proposal applies exactly what the sheet does.
            val items = lists.associate { it.id to store.items(it.key) }
            val place = dates.place ?: EventPlace.effective(root)
            TripDetails.save(repository, root, null, place, dates.firstDay, dates.lastDay, lists, items, deviceZone())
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
     * [drafts]' plans on [stop]: each with every draft field set through its `ServerBounds` rule (iOS `addImported`), its day
     * normalised without re-flowing. Returns how many were added. Add Stay writes its check-in and check-out here too (F5 §3).
     */
    public suspend fun addPlans(
        stop: ClearList,
        drafts: List<BookingDraft>,
    ): Int = repository.addPlansInOrder(stop, drafts) { draft, all -> importedPlan(draft, all, clock()) }.size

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

/** [draft] as a plan of a stop that holds [existing]: null for a blank name. Its place in the day's order is the last. */
internal fun importedPlan(
    draft: BookingDraft,
    existing: List<ListItem>,
    now: Instant,
    id: UUID = UUID.randomUUID(),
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
        id = id,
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
        createdAt = now,
    )
}

/**
 * The plan [make] gives for each of [source], on [stop] in one write (null: none for that one): each day's order is normalised,
 * nothing re-flowed. [make] sees the plans already there, the ones made before it included.
 */
internal suspend fun <T> ListRepository.addPlansInOrder(
    stop: ClearList,
    source: Iterable<T>,
    make: (T, List<ListItem>) -> ListItem?,
): List<ListItem> {
    var before: List<ListItem> = emptyList()
    var renumbered: List<ListItem> = emptyList()
    val added =
        addItems(stop) { _, existing ->
            before = existing
            var all = existing
            val made = ArrayList<ListItem>()
            for (from in source) {
                val item = make(from, all) ?: continue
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
        if (old.sortOrder != plan.sortOrder) editItem(stop, plan.id) { it.copy(sortOrder = plan.sortOrder) }
    }
    return added
}
