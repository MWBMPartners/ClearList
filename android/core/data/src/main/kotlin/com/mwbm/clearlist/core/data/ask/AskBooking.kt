package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.featureslogic.AskStep
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.BookingMove
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.assigned
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AskBound
import com.mwbm.clearlist.core.sync.ItemFactsWire
import kotlinx.coroutines.flow.first
import java.util.UUID

// "Move my theatre booking into the London trip" (ClearList V2 G4; BRIEF journey E; iOS ServicesAskBooking.swift): a proposal
// on this device, moved only when the person taps, with an undo. No network and no model. Words are OWNER REVIEW.

/** The card that offers the move, or null when the words aren't that. */
public fun AskActions.bookingMove(
    records: AskRecords,
    text: String,
): AskCommandCard? {
    // Only lists this person may take an item from and trips they may add to.
    val trips = records.lists.filter { it.isTripNode && !it.isStop && canEdit(it) }
    val things =
        records.lists.filter { canEdit(it) && !it.isProject }.flatMap { list ->
            records.items(list).filter { !it.isCrossedOut && engine.canRemove(it, list) }.map { item ->
                val booked =
                    !item.bookingRef.isNullOrEmpty() || item.bookingSaidJson != null || item.startAt != null || item.dayDate != null
                BookingMove.Thing(AskActions.id(item.id), item.name, AskActions.id(list.treeRootId), booked)
            }
        }
    val match = BookingMove.read(text, things, trips.map { BookingMove.Trip(AskActions.id(it.id), it.name) }) ?: return null

    val buttons = mutableListOf<AskCommandCard.Button>()
    val rows = mutableListOf<AskCommandCard.Row>()
    val single = match.items.size == 1 && match.trips.size == 1
    for (itemId in match.items) {
        for (tripId in match.trips) {
            val (item, list) = records.item(itemId) ?: continue
            val trip = records.list(tripId) ?: continue
            if (buttons.size >= BookingMove.MAX_CHOICES || list.treeRootId == trip.id) continue
            val press = AskCommandCard.Press.MoveBooking(itemId, tripId)
            if (single) {
                rows += AskCommandCard.Row(AskText.of(AskWord.BOOKING_NOW_ON, item.name, list.name), list.id)
                moveNotice(
                    item,
                    list,
                    trip,
                    people(trip, records).any { it.id == item.assigneeKey },
                )?.let { rows += AskCommandCard.Row(it) }
                buttons += AskCommandCard.Button(AskText(AskWord.BOOKING_MOVE), press, prominent = true)
            } else {
                var label = AskText.of(AskWord.BOOKING_FROM, item.name, list.name)
                if (match.trips.size > 1) label = AskText.of(AskWord.BOOKING_TO, label, trip.name)
                if (trip.isSharedRemotely) label = AskText.of(AskWord.BOOKING_SHARED, label)
                buttons += AskCommandCard.Button(label, press)
            }
        }
    }
    if (buttons.isEmpty()) return null
    val title =
        if (single) {
            AskText.of(AskWord.BOOKING_TITLE, records.list(match.trips[0])?.name ?: AskText(AskWord.BOOKING_THE_TRIP))
        } else {
            AskText(AskWord.BOOKING_WHICH)
        }
    return AskCommandCard(title, rows, buttons, text = text)
}

/**
 * The item as it goes to another list: what [moveBooking] copies, and so what the notice names, one description for both.
 * Everything a booking holds goes; only what belongs to the list it was on stays there.
 */
internal fun travelling(item: ListItem): ListItem =
    item.copy(
        assignedTo = null,
        assignedToUserId = null,
        crossedOutAt = null,
        crossedOutBy = null,
        mealJson = null,
        mealShoppingJson = null,
        addedBy = null,
        addedByUserId = null,
        checkedByUserId = null,
        tickPendingBy = null,
        tickPendingAt = null,
        tickPendingName = null,
        travelModeToNext = null,
        extensionToggleSequences = emptyMap(),
    )

/** What of it the others on a shared list will see, in words. [person]: who has it goes too. */
private fun shown(
    item: ListItem,
    person: Boolean,
): List<AskText> {
    val goes = travelling(item)
    return listOfNotNull(
        AskWord.BOOKING_REFERENCE.takeIf { !goes.bookingRef.isNullOrEmpty() },
        AskWord.BOOKING_NOTE.takeIf { !goes.notes.isNullOrEmpty() },
        AskWord.BOOKING_PRICE.takeIf { goes.costMinor != null || goes.estimatedPrice != null },
        AskWord.BOOKING_LINK.takeIf { goes.link != null },
        AskWord.BOOKING_DETAILS.takeIf { ItemFactsWire.forList(goes.factsJson) != null },
        AskWord.BOOKING_TIMES.takeIf { goes.startAt != null || goes.endAt != null || goes.dayDate != null },
        AskWord.BOOKING_PLACE.takeIf { goes.place != null },
        AskWord.BOOKING_CANCEL_BY.takeIf { !goes.cancelByText.isNullOrEmpty() },
        AskWord.BOOKING_REMINDER.takeIf { goes.dueDate != null },
        AskWord.BOOKING_RECIPE.takeIf { !goes.recipeSource.isNullOrEmpty() },
        AskWord.BOOKING_PERSON.takeIf { person },
    ).map { AskText(it) }
}

/** What changes for other people, said before the tap. */
private fun moveNotice(
    item: ListItem,
    from: ClearList,
    to: ClearList,
    person: Boolean,
): AskText? {
    if (to.isSharedRemotely) {
        val goes = shown(item, person)
        return if (goes.isEmpty()) {
            AskText.of(AskWord.BOOKING_OTHERS_SEE, to.name)
        } else {
            AskText.of(AskWord.BOOKING_OTHERS_SEE_WITH, to.name, goes)
        }
    }
    return AskText.of(AskWord.BOOKING_OTHERS_STOP, from.name).takeIf { from.isSharedRemotely }
}

/** Moves the item as the person said. The same item isn't kept in both places. */
public suspend fun AskActions.moveBooking(
    itemId: String,
    tripId: String,
): AskApplied {
    val records = read()
    val found = records.item(itemId)
    val trip = records.list(tripId)
    if (found == null || trip == null || !trip.isTripNode) return closed("not_found")
    val (item, source) = found
    if (!canEdit(source) || !canEdit(trip) || !engine.canRemove(item, source) || !mayAdd(trip)) return closed("refused")
    val zone = TripTree.zone(trip, records.lists, deviceZone())
    val day =
        item.dayDate
            ?: item.startAt?.let { TripTime.localDate(it, zone) }
            ?: item.dueDate?.let { TripTime.localDate(it, deviceZone()) }
    val inTrip = day != null && day in TripTree.tripDays(trip.id, records.lists, deviceZone())
    val moved = copy(item, source, trip, day.takeIf { inTrip }) ?: return closed("refused")
    val movedId = AskActions.id(moved.id)
    val movedRevision = revisionOfItem(movedId)
    val sourceId = AskActions.id(source.id)
    // The original as it was, for Undo: the copy in the trip has left some of it behind.
    val photo = store.observePhoto(source.key, item.id).first()
    repository.moveShown(item.id, moved.id)
    repository.deleteItem(source, item.id)
    val word = if (day != null && !inTrip) AskWord.BOOKING_MOVED_NO_DAY else AskWord.BOOKING_MOVED
    return AskApplied.Done(
        AskChange(AskText.of(word, moved.name, trip.name), trip.id, undo = {
            val later = read()
            val now = later.item(movedId)
            val back = later.list(sourceId)
            when {
                now == null || back == null || AskActions.id(now.second.id) != tripId || revisionOfItem(movedId) != movedRevision ->
                    AskText(AskWord.CHANGED_SINCE)
                !canEdit(back) || !canEdit(now.second) || !engine.canRemove(now.first, now.second) || !mayAdd(back) ->
                    AskStep.undone("refused", 0)
                else -> {
                    val restored = add(item.copy(id = UUID.randomUUID()), photo, back)
                    if (restored == null) {
                        AskStep.undone("refused", 0)
                    } else {
                        repository.moveShown(now.first.id, restored.id)
                        repository.deleteItem(now.second, now.first.id)
                        AskText(AskWord.UNDONE)
                    }
                }
            }
        }),
    )
}

private fun closed(state: String): AskApplied = AskApplied.Closed((AskStep.from(state) as AskStep.Closed).message)

private suspend fun AskActions.revisionOfItem(id: String): String? = revision(AskBound("item", id, "", false), read())

/** The item with everything a booking holds. Who has it goes only between places that person is on. */
private suspend fun AskActions.copy(
    item: ListItem,
    source: ClearList,
    target: ClearList,
    day: String?,
): ListItem? {
    val photo = store.observePhoto(source.key, item.id).first()
    val person = people(target, read()).firstOrNull { it.id == item.assigneeKey }
    val made = travelling(item).copy(id = UUID.randomUUID(), dayDate = day)
    return add(if (person == null) made else made.assigned(person), photo, target, atEnd = true)
}

private suspend fun AskActions.add(
    item: ListItem,
    photo: ByteArray?,
    target: ClearList,
    atEnd: Boolean = false,
): ListItem? {
    val added =
        repository
            .addItems(target) { _, items ->
                listOf(if (atEnd) item.copy(sortOrder = ListDetail.nextSortOrder(items)) else item)
            }.firstOrNull() ?: return null
    if (photo != null) repository.setPhoto(target, added.id, photo)
    return added
}
