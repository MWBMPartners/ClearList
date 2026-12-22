package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.inbox.InboxPlanRecord
import com.mwbm.clearlist.core.featureslogic.BookedPlan
import com.mwbm.clearlist.core.featureslogic.BookingEdit
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingFieldChange
import com.mwbm.clearlist.core.featureslogic.BookingPlan
import com.mwbm.clearlist.core.featureslogic.BookingPlanInput
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.NamedId
import com.mwbm.clearlist.core.featureslogic.StayAcceptance
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.StayPlanNames
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.core.featureslogic.TripCopy
import com.mwbm.clearlist.core.featureslogic.TripCopyItemDraft
import com.mwbm.clearlist.core.featureslogic.TripCopyListDraft
import com.mwbm.clearlist.core.featureslogic.TripCopyName
import com.mwbm.clearlist.core.featureslogic.TripCopyPlace
import com.mwbm.clearlist.core.featureslogic.TripCopyResult
import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.featureslogic.withCancelBy
import com.mwbm.clearlist.core.featureslogic.withTripBudget
import com.mwbm.clearlist.core.featureslogic.withTripTravellers
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** What the preview shows and Copy writes. */
public data class TripCopyPreview(
    val result: TripCopyResult,
    /** Copied names that still hold a booking reference: point them out before the copy is made. */
    val namesWithReferences: List<TripCopyName>,
)

/** A new message about a booking against its plan. For a stay, `item` is its check-in plan ([checkIn]). */
public object TripBookings {
    /** The check-in plan of the stay a check-out plan ends, else the plan itself. */
    public fun checkIn(
        item: ListItem,
        trip: TripHubFacts,
    ): ListItem {
        val day = item.dayDate
        if (day == null || !item.name.startsWith(StayPlanNames.CHECK_OUT)) return item
        val name = StayPlanNames.CHECK_IN + item.name.removePrefix(StayPlanNames.CHECK_OUT)
        return others(item, trip).filter { it.name == name && (it.dayDate ?: "9999") < day }.maxByOrNull { it.dayDate.orEmpty() } ?: item
    }

    /** The check-out plan that ends this check-in's stay. */
    public fun checkOut(
        item: ListItem,
        trip: TripHubFacts,
    ): ListItem? {
        val day = item.dayDate
        if (day == null || !item.name.startsWith(StayPlanNames.CHECK_IN)) return null
        val name = StayPlanNames.CHECK_OUT + item.name.removePrefix(StayPlanNames.CHECK_IN)
        return others(item, trip).filter { it.name == name && it.dayDate.orEmpty() > day }.minByOrNull { it.dayDate.orEmpty() }
    }

    /**
     * The plan and what the message says, for `BookingPlan.compare`. [said] is what the last one said, from the inbox (its
     * `booking` and `sent_at`, §15.1); null reads what this device kept.
     */
    public fun input(
        item: ListItem,
        trip: TripHubFacts,
        captured: BookingFacts,
        sentAt: Long?,
        said: BookingSaid? = null,
        cancels: Boolean = false,
        zoneAssumed: Boolean = false,
    ): BookingPlanInput {
        val last = said ?: item.bookingSaid
        return BookingPlanInput(
            plan = read(item, trip),
            zone = zone(item, trip).id,
            captured = captured,
            said = last?.facts,
            saidAt = last?.sentAt,
            capturedAt = sentAt,
            cancelled = item.isCrossedOut,
            cancels = cancels,
            zoneAssumed = zoneAssumed,
        )
    }

    public fun read(
        item: ListItem,
        trip: TripHubFacts,
    ): BookedPlan {
        val out = checkOut(item, trip)
        val until = InboxPlanRecord.untilDay(item.notes)
        val end = if (out != null) out.startAt else item.endAt ?: item.planEnd.takeIf { item.durationMinutes != null }
        return BookedPlan(
            name = item.name,
            day = item.dayDate,
            start = item.startAt?.epochSecond,
            end = end?.epochSecond,
            endDay = if (out == null) until else out.dayDate.takeIf { end == null },
            endIsOwnPlan = out != null,
            hasNotes = !item.notes.isNullOrEmpty() && until == null,
            place = item.place?.name,
            bookingRef = item.bookingRef,
            costMinor = item.costMinor,
            currency = item.currency,
            cancelBy = item.cancelByText?.ifEmpty { null },
        )
    }

    internal fun stop(
        item: ListItem,
        trip: TripHubFacts,
    ): ClearList? = trip.lists.firstOrNull { list -> trip.plans(list).any { it.id == item.id } }

    internal fun zone(
        item: ListItem,
        trip: TripHubFacts,
    ): ZoneId = trip.zone(stop(item, trip) ?: trip.root)

    /** The other live plans of the trip. */
    private fun others(
        item: ListItem,
        trip: TripHubFacts,
    ) = trip.lists.flatMap(trip::plans).filter { it.id != item.id && !it.isCrossedOut }
}

/**
 * The trip hub's storage (V2 P7-1 to P7-4; docs/clearlist-v2/ARCHITECTURE.md A11, API_CONTRACT §18; iOS
 * ServicesTripHub.swift): reads a trip's lists into the facts the pure rules take and writes back what the person accepted.
 * Screens call this and nothing else. Each write reads the trip as stored now and is one transaction: all of it or nothing.
 * Null or false, with nothing changed, for a view-only copy or a trip that has gone. Only V2 screens may call it. Use from
 * the main thread, where the engine is confined.
 */
public class TripHubRepository(
    private val store: SharedListStore,
    /** The items of a copy that have a photo ([ListStore.observeItemIdsWithPhotos]): the copy leaves photos out and says so. */
    private val photos: (ListKey) -> Flow<Set<UUID>>,
    private val engine: SharedListSyncEngine,
    private val auth: AuthClient,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** [ListRepository.editItem], for the cost of a linked row. */
    private val price: suspend (ClearList, UUID, (ListItem) -> ListItem) -> Any? = { _, _, _ -> null },
) {
    private val scope: String get() = auth.accountScope

    /** The trip as stored now: what `TripHub.make`, `StayPlanner` and [TripBookings] are given. */
    public suspend fun facts(rootId: UUID): TripHubFacts? {
        val lists = store.listsInTree(rootId, scope)
        val root = lists.firstOrNull { it.id == rootId } ?: return null
        return TripHubFacts(root, lists, lists.associate { it.id to store.items(it.id, scope) }, zone())
    }

    /** How many people go, 1 to 99; null takes the number away. */
    public suspend fun setTravellers(
        rootId: UUID,
        count: Int?,
    ): Boolean = edit(rootId) { root = root.withTripTravellers(count) } != null

    /** False when the amount or the currency is out of bounds; null takes the budget away. */
    public suspend fun setBudget(
        rootId: UUID,
        budget: TripHubMoney?,
    ): Boolean = edit(rootId) { root.withTripBudget(budget)?.also { root = it } } != null

    /**
     * Adds a packing list to the trip. Null when this person can't shape the trip, it is full, or it is of type packing
     * itself. An existing list joins through [TripRepository.moveIntoTrip] and keeps its type.
     */
    public suspend fun addPackingList(rootId: UUID): ClearList? =
        engine.localEdit {
            val trip = facts(rootId)?.takeIf { it.root.listType != ListType.PACKING } ?: return@localEdit null
            val list =
                TripTreeEdits
                    .addStop("Packing", null, null, null, trip.root, trip.lists, clock(), zone())
                    ?.copy(listType = ListType.PACKING, emoji = "🧳")
                    ?.stored() ?: return@localEdit null
            store.saveList(list)
            engine.treeListAdded(list)
            list
        }

    // Bookings

    /**
     * Writes the [changes] the person accepted, each only where the plan still holds the value it replaces. The person's other
     * plans are not moved. [place] is the new place looked up: a plan here can't hold a place without its position, so without
     * it a new place is among `kept` and the old one stays. [remembers] keeps what the message said on the plan: false when
     * the inbox filed it, as the inbox keeps its own.
     */
    public suspend fun acceptBooking(
        rootId: UUID,
        itemId: UUID,
        changes: List<BookingFieldChange>,
        input: BookingPlanInput,
        place: Place? = null,
        remembers: Boolean,
    ): BookingEdit? =
        edit(rootId) {
            val item = item(itemId) ?: return@edit null
            val end = TripBookings.checkOut(item, trip)
            val named = changes.filter { it.field != "place" || ServerBounds.place(place) != null }
            val edit =
                BookingPlan.accept(named, input.copy(plan = TripBookings.read(item, trip), cancelled = item.isCrossedOut)).let {
                    if (named.size == changes.size) it else it.copy(kept = it.kept + "place")
                }
            write(edit, item, end, place)
            if (remembers) update(itemId) { it.copy(bookingSaidJson = BookingSaid(input.captured, input.capturedAt).text) }
            edit
        }

    /** Keeps what a message said on the plan, once everything it asked about that plan is answered. */
    public suspend fun rememberBooking(
        rootId: UUID,
        itemId: UUID,
        said: BookingSaid,
    ): Boolean =
        edit(rootId) {
            item(itemId) ?: return@edit null
            update(itemId) { it.copy(bookingSaidJson = said.text) }
        } != null

    /** A booking's cancel-by date as the person typed it; null takes it away. */
    public suspend fun setCancelBy(
        rootId: UUID,
        itemId: UUID,
        cancelBy: StoredCancelBy?,
    ): Boolean =
        edit(rootId) {
            item(itemId) ?: return@edit null
            update(itemId) { it.withCancelBy(cancelBy) }
        } != null

    /** The booking was cancelled: its plans are crossed out, never deleted. A plan already ticked is left. */
    public suspend fun cancelBooking(
        rootId: UUID,
        itemId: UUID,
    ): Boolean =
        edit(rootId) {
            val item = item(itemId) ?: return@edit null
            val by = engine.myName.takeIf { root.isSharedRemotely }
            for (plan in listOfNotNull(item, TripBookings.checkOut(item, trip))) {
                if (!plan.isCrossedOut) update(plan.id) { it.withCrossedOut(true, by, clock()) }
            }
        } != null

    private fun Edit.write(
        edit: BookingEdit,
        item: ListItem,
        end: ListItem?,
        place: Place?,
    ) {
        val plan = edit.plan
        val applied = edit.applied.toSet()
        if ("number" in applied) update(item.id) { it.copy(name = plan.name) }
        if ("place" in applied && place != null) {
            // A stay's check-out goes with it, while it is still at the same place.
            for (stay in listOfNotNull(item, end?.takeIf { it.place?.name == item.place?.name })) {
                update(stay.id) { it.copy(place = ServerBounds.place(place.copy(name = plan.place ?: place.name))) }
            }
        }
        if ("cost" in applied) update(item.id) { it.copy(costMinor = plan.costMinor, currency = plan.currency) }
        if ("cancelBy" in applied) update(item.id) { it.copy(cancelByText = plan.cancelBy) }
        if (end != null) {
            if ("end" in applied) {
                val day = plan.end?.let { TripTime.localDate(it, TripBookings.zone(end, trip)) } ?: plan.endDay
                move(end.id, plan.end, null, day)
            }
            if ("start" in applied) move(item.id, plan.start, item.endAt?.epochSecond, plan.day)
        } else if ("start" in applied || "end" in applied) {
            move(item.id, plan.start, plan.end, plan.day)
            if ("end" in applied && !plan.hasNotes) update(item.id) { it.copy(notes = plan.endDay?.let { day -> "Until $day" }) }
        }
    }

    /** The new times; on a new day the plan goes last among the untimed. Nothing else on either day moves in time. */
    private fun Edit.move(
        id: UUID,
        start: Long?,
        end: Long?,
        day: String?,
    ) {
        val (stopId, item) = find(id) ?: return
        val all = items.getValue(stopId)
        val order =
            if (day == null || day == item.dayDate) {
                item.sortOrder
            } else {
                (TripPlanEdits.plans(all).filter { it.dayDate == day && it.id != id }.maxOfOrNull { it.sortOrder } ?: -1) + 1
            }
        update(id) {
            it.copy(
                // A kept instant is unchanged, its part of a second with it.
                startAt = if (start == it.startAt?.epochSecond) it.startAt else start?.let(Instant::ofEpochSecond),
                endAt = if (end == it.endAt?.epochSecond) it.endAt else end?.let(Instant::ofEpochSecond),
                durationMinutes = it.durationMinutes.takeIf { end == null },
                dayDate = day,
                sortOrder = order,
            )
        }
        for (changed in setOfNotNull(item.dayDate, day)) items[stopId] = TripPlanEdits.normalize(items.getValue(stopId), changed)
    }

    // Copying a finished trip

    /**
     * [token] is made once, when the preview opens, and kept while it is open: the copy's ids come from it, so Copy tapped
     * twice, or again after a crash, finds the trip already made. [votes] are the items' votes, by id.
     */
    public suspend fun copyPreview(
        rootId: UUID,
        newStartDay: String,
        parts: List<String>,
        token: UUID,
        members: Int = 0,
        bills: Int = 0,
        votes: Map<UUID, Int> = emptyMap(),
    ): TripCopyPreview? {
        val trip = facts(rootId) ?: return null
        val withPhotos = trip.lists.flatMap { photos(it.key).first() }.toSet()
        val input = trip.copyInput(newStartDay, parts, clock(), members, bills, votes, withPhotos)
        var next = 0
        val result =
            TripCopy.plan(input) {
                next += 1
                NamedId.uuid("clearlist.tripcopy.$token.$next").toString()
            }
        return TripCopyPreview(result, TripCopy.namesWithReferences(input, result))
    }

    /**
     * Makes the copy of [sourceId]: one new personal trip, or nothing. The trip already made comes back as it is. Null for a
     * refused preview.
     */
    public suspend fun copy(
        result: TripCopyResult,
        sourceId: UUID,
    ): ClearList? =
        engine.localEdit {
            val first = result.lists.firstOrNull()?.takeIf { result.status == "ok" } ?: return@localEdit null
            store.list(UUID.fromString(first.id), scope)?.let { return@localEdit it }
            val colours = store.listsInTree(sourceId, scope).associate { it.id.toString() to it.accentColorHex }
            val now = clock()
            val lists = mutableListOf<ClearList>()
            val items = LinkedHashMap<UUID, List<ListItem>>()
            for (draft in result.lists) {
                val list = list(draft, colours[draft.sourceID], lists, now)
                lists += list
                items[list.id] = draft.items.map { item(it, now).fitServerBounds() }
            }
            store.saveTree(lists, items, scope)
            lists.forEach(engine::listEdited)
            lists.first()
        }

    /** [above] are the copy's lists made so far, the root first. */
    private fun list(
        draft: TripCopyListDraft,
        colour: String?,
        above: List<ClearList>,
        now: Instant,
    ): ClearList {
        val bare =
            ClearList(
                id = UUID.fromString(draft.id),
                name = draft.name,
                listType = ListType.fromRaw(draft.type),
                layout = TripLayout.ITINERARY.takeIf { draft.itinerary },
                eventPlace = draft.place?.name,
                place = draft.place?.let(::place),
                createdAt = now,
                updatedAt = now,
            ).let { it.copy(emoji = draft.emoji ?: it.emoji, accentColorHex = colour ?: it.accentColorHex) }
        val root = above.firstOrNull()
        val list =
            if (root == null) {
                val account = if (auth.isAuthenticated) scope else ClearList.UNASSIGNED_SCOPE
                val bound = bare.copy(backupAccountScope = account)
                bound.withTripBudget(TripHubMoney(draft.budgetMinor, draft.currency)) ?: bound
            } else {
                val child =
                    bare.copy(
                        parentListId = draft.parentID?.let(UUID::fromString) ?: root.id,
                        rootListId = root.id,
                        sortOrderInParent = ServerBounds.sortOrderInParent(draft.order),
                    )
                TripTreeEdits.inheritSharing(child.filedUnderTrip(), root)
            }
        val zone = TripTree.zone(list, above + list, zone())
        val firstDay = draft.firstDay?.let { TripTime.noon(it, zone) }
        return list
            .copy(eventDate = firstDay, eventEndDate = draft.lastDay?.takeIf { firstDay != null }?.let { TripTime.noon(it, zone) })
            .fitServerBounds()
    }

    private fun item(
        draft: TripCopyItemDraft,
        now: Instant,
    ) = ListItem(
        id = UUID.fromString(draft.id),
        name = draft.name,
        emoji = draft.emoji.orEmpty(),
        quantity = draft.quantity ?: 1.0,
        unit = draft.unit ?: "each",
        category = AisleCategory.fromRaw(draft.category) ?: AisleCategory.OTHER,
        notes = draft.notes,
        link = draft.link,
        dayDate = draft.day,
        startAt = draft.start?.let(Instant::ofEpochSecond),
        endAt = draft.end?.let(Instant::ofEpochSecond),
        durationMinutes = draft.durationMinutes,
        travelModeToNext = draft.travelModeToNext,
        place = draft.place?.let(::place),
        sortOrder = draft.sortOrder ?: 0,
        dueDate = draft.due?.let(Instant::ofEpochSecond),
        createdAt = now,
    )

    private fun place(place: TripCopyPlace): Place? {
        val latitude = place.latitude ?: return null
        val longitude = place.longitude ?: return null
        return ServerBounds.place(Place(place.name, place.address, latitude, longitude, null, place.zone))
    }

    // Where to stay

    /**
     * Stores the draft, or null to take it away. False, with nothing changed, when it isn't valid or a newer app wrote the
     * one that is there.
     */
    public suspend fun saveStayDraft(
        rootId: UUID,
        draft: StayDraft?,
    ): Boolean {
        val text = if (draft == null) null else draft.text ?: return false
        return edit(rootId) {
            if (StayDraft.read(root.stayDraftJson) == StayDraft.Reading.Newer) return@edit null
            root = if (text == null) root.withoutStayDraft() else root.copy(stayDraftJson = text)
        } != null
    }

    /**
     * Writes the draft's stays as plans, and [days] (activity id to day, from the option on screen; empty for the stays alone)
     * for activities that have none, then takes the draft away. A plan already made from this draft isn't made again. Null
     * when there is no draft this version can read.
     */
    public suspend fun acceptStay(
        rootId: UUID,
        days: Map<String, String> = emptyMap(),
    ): StayAcceptance? =
        edit(rootId) {
            val draft = (StayDraft.read(root.stayDraftJson) as? StayDraft.Reading.Draft)?.draft ?: return@edit null
            val acceptance = draft.accept(trip.stayTrip(), days)
            if (acceptance.status != "ok") return@edit acceptance
            val nodes = trip.nodes.associateBy { it.id.toString() }
            for (stay in acceptance.stays) {
                val node = nodes.getValue(stay.node)
                val base = draft.bases.first { it.id == stay.base }
                val place = Place(base.name, base.address, base.lat, base.lng, null, base.zone)
                val plans = TripStay.drafts(base.name, place, stay.checkIn, stay.checkOut, trip.zone(node), stay.node)
                for ((plan, id) in plans.zip(listOf(stay.checkInID, stay.checkOutID))) {
                    if (find(UUID.fromString(id)) != null) continue
                    val all = items.getValue(node.id)
                    val made = importedPlan(plan, all, clock(), UUID.fromString(id)) ?: continue
                    items[node.id] = made.dayDate?.let { TripPlanEdits.normalize(all + made, it) } ?: (all + made)
                }
            }
            for (write in acceptance.days) {
                val (stopId, item) = find(UUID.fromString(write.item)) ?: continue
                val stop = trip.lists.first { it.id == stopId }
                items[stopId] = TripPlanEdits.move(items.getValue(stopId), item.id, write.day, trip.zone(stop), enabled = false)
            }
            root = root.withoutStayDraft()
            acceptance
        }

    private fun ClearList.withoutStayDraft() = if (stayDraftJson == null) this else copy(stayDraftJson = "")

    // One write

    /** A trip being changed: what [items] and [root] hold when the change returns is what is stored. */
    private class Edit(
        val trip: TripHubFacts,
    ) {
        var root: ClearList = trip.root
        val before: Map<UUID, List<ListItem>> = trip.lists.associate { it.id to trip.plans(it) }
        val items: MutableMap<UUID, List<ListItem>> = before.toMutableMap()

        fun find(id: UUID): Pair<UUID, ListItem>? =
            items.firstNotNullOfOrNull { (list, plans) -> plans.firstOrNull { it.id == id }?.let { list to it } }

        fun item(id: UUID): ListItem? = find(id)?.second

        /** New prices on linked rows, taken off them: each goes to its item. */
        fun takeLinkedPrices(): List<Pair<ClearList, ListItem>> {
            val taken = mutableListOf<Pair<ClearList, ListItem>>()
            for (list in trip.lists.filterNot { it.isSharedRemotely }) {
                val rows = items[list.id] ?: continue
                val held = before.getValue(list.id).associateBy { it.id }
                items[list.id] =
                    rows.map { row ->
                        val old = held[row.id]
                        if (row.sameItemId == null || old == null || row.withPricesOf(old) == row) return@map row
                        taken += list to row
                        row.withPricesOf(old)
                    }
            }
            return taken
        }

        fun update(
            id: UUID,
            change: (ListItem) -> ListItem,
        ) {
            val (list, _) = find(id) ?: return
            items[list] = items.getValue(list).map { if (it.id == id) change(it) else it }
        }
    }

    /** Null, with nothing written, when [change] returns null. */
    private suspend fun <T> edit(
        rootId: UUID,
        change: suspend Edit.() -> T?,
    ): T? {
        val linked = mutableListOf<Pair<ClearList, ListItem>>()
        val written =
            engine.localEdit {
                val trip = facts(rootId)?.takeIf { !it.root.isSharedViewer } ?: return@localEdit null
                val edit = Edit(trip)
                val result = edit.change() ?: return@localEdit null
                linked += edit.takeLinkedPrices()
                val changed =
                    edit.items
                        .mapValues { (list, plans) ->
                            val before = edit.before.getValue(list).associateBy { it.id }
                            plans.filter { before[it.id] != it }.map { if (trip.root.isSharedRemotely) it.fitServerBounds() else it }
                        }.filterValues { it.isNotEmpty() }
                val now = clock()
                val lists =
                    trip.lists
                        .map { if (it.id == rootId) edit.root else it }
                        .filter { it.id in changed || (it.id == rootId && it != trip.root) }
                        .map { it.copy(updatedAt = now).stored() }
                if (lists.isEmpty()) return@localEdit result
                store.saveTree(lists, changed, scope)
                for (list in lists) {
                    val known =
                        edit.before
                            .getValue(list.id)
                            .map { it.id }
                            .toSet()
                    for (item in changed[list.id].orEmpty()) {
                        if (item.id in
                            known
                        ) {
                            engine.itemEdited(item, list)
                        } else {
                            engine.itemAdded(item, list)
                        }
                    }
                    engine.listEdited(list)
                }
                result
            }
        // Outside that turn of the engine's: each takes its own.
        for ((list, row) in linked) price(list, row.id) { it.withPricesOf(row) }
        return written
    }

    private fun ClearList.stored(): ClearList = if (isSharedRemotely) fitServerBounds() else this
}
