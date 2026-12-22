package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.inbox.InboxActionReply
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// Filing a chosen destination (docs/API_CONTRACT.md §15; iOS ServicesInboxDestinationFiling.swift), the applier's half of a
// choice. It writes through the same records, ledger and marker as every other inbox action (InboxApplier's header), so Undo
// and "exactly once" work as before. The calendar is not written here: the phone's calendar app does that.

/** The chosen place can't take the item; [reason] is one of `inbox_release`'s. */
internal class InboxChoiceRefusal(
    val reason: String,
) : Exception(reason)

/** The `inbox_ack_choice` refusals that say the item was decided again meanwhile. */
private val DECIDED_AGAIN =
    setOf(
        InboxApiError.Hint.INVALID_STATE,
        InboxApiError.Hint.NOT_CHOSEN,
        InboxApiError.Hint.NOT_FOUND,
        InboxApiError.Hint.CLAIMED,
        InboxApiError.Hint.ALREADY_APPLIED,
    )

/**
 * Files a chosen action (`applying`, leased to this device) where the person said, and acknowledges it. With no place chosen
 * (the calendar alone) nothing is filed here.
 */
public suspend fun InboxApplier.fileChoice(row: InboxActionRow): InboxApplyResult {
    fun done(outcome: InboxApplyOutcome) = InboxApplyResult(row.uuid, outcome)
    val account = scope()
    if (account == ClearList.GUEST_SCOPE || row.accountScope != account) {
        return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT))
    }
    val destination = row.chosen
    if (destination == null || row.state != "applying" || row.claimDevice?.let(Ids::parse) != deviceId()) {
        return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPROVED))
    }
    if (destination.kind == null) return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPLICABLE))
    val journal = InboxChoiceJournal(prefs, account)

    var written = InboxApplier.Written()
    if (!hasMarker(row.uuid, account)) {
        written =
            try {
                writeChoice(row, destination, journal.entry(row.uuid)?.list?.let(Ids::parse), account)
            } catch (e: CancellationException) {
                throw e
            } catch (e: InboxChoiceRefusal) {
                return release(row, e.reason)
            } catch (e: Exception) {
                return release(row, "failed")
            }
    }
    val applied = written.fingerprints.ifEmpty { InboxAppliedLedger(prefs, account).recorded(row.uuid) ?: emptyMap() }
    journal.update(row.uuid) { it.copy(applied = applied, unsent = true) }
    val reply = sendAck(row.uuid)
    return InboxApplyResult(
        row.uuid,
        InboxApplyOutcome.Applied(written.created, written.duplicates, reply != null, emptyList()),
        reply,
    )
}

/** Hands the choice back: the item is asked again, with the reason. */
public suspend fun InboxApplier.release(
    row: InboxActionRow,
    reason: String,
): InboxApplyResult {
    val account = scope()
    return try {
        val reply = api.release(row.uuid, deviceId(), reason)
        if (scope() != account) return InboxApplyResult(row.uuid, InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT))
        InboxChoiceJournal(prefs, account).clear(row.uuid)
        InboxApplyResult(row.uuid, InboxApplyOutcome.SentToReview, reply)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        InboxApplyResult(row.uuid, InboxApplyOutcome.Failed(InboxApiError.from(e)))
    }
}

/**
 * Sends what the journal still owes the server for [action]. Null when nothing went (it is tried again later). A refusal that
 * says the item was decided again meanwhile drops it; the records stay.
 */
public suspend fun InboxApplier.sendAck(action: UUID): InboxActionReply? {
    val account = scope()
    val journal = InboxChoiceJournal(prefs, account)
    val entry = journal.entry(action)
    if (account == ClearList.GUEST_SCOPE || entry == null || !entry.unsent) return null
    return try {
        val reply = api.ackChoice(action, deviceId(), entry.applied, entry.calendar)
        if (scope() != account) return null
        journal.update(action) { it.copy(unsent = false) }
        reply
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        val error = InboxApiError.from(e)
        if (error is InboxApiError.Refused && error.hint in DECIDED_AGAIN) journal.clear(action)
        null
    }
}

/** The records, the ledger and the marker. */
private suspend fun InboxApplier.writeChoice(
    row: InboxActionRow,
    destination: Destination,
    inGroup: UUID?,
    account: String,
): InboxApplier.Written {
    val places = places(account)

    fun target(): ClearList =
        when (val found = places.target(destination, inGroup)) {
            is InboxPlaces.Target.Into -> found.list
            is InboxPlaces.Target.Unavailable -> throw InboxChoiceRefusal(found.reason)
        }
    val written =
        when (row.kind) {
            "trip.add_plans" -> {
                val payload = InboxPayloads.trip(row.plansPayload)
                val here = existingIds(payload.planIds, allItems(account))
                val skip = payload.planIds.indices.filterTo(HashSet()) { payload.planIds[it] in here }
                when (destination.kind) {
                    "newTrip" -> newTripFor(row, payload, skip, places)
                    "trip" -> addToTrip(target(), payload, skip, places, account, keepsSameReference(row.uuid))
                    else -> addEntries(payload, target(), skip)
                }
            }
            "list.add_link" -> writeLink(InboxPayloads.link(row.applyPayload), target(), allItems(account))
            "list.add_items" -> {
                val payload = InboxPayloads.items(row.applyPayload)
                val items = allItems(account)
                writeItems(payload, target(), items, existingIds(payload.itemIds, items))
            }
            ITEM_SAVE_KIND, ITEM_SET_DETAILS_KIND -> {
                val kept =
                    if (destination.kind ==
                        "keep"
                    ) {
                        keptList(account, InboxHomesStore(prefs, account).of(row.uuid)?.keptName)
                    } else {
                        null
                    }
                writeItemAction(row.kind, row.applyPayload, { kept ?: target() }, account, row.uuid)
            }
            else -> throw InboxChoiceRefusal("failed")
        }
    val ledger = InboxAppliedLedger(prefs, account)
    ledger.set(written.fingerprints.ifEmpty { ledger.recorded(row.uuid) ?: emptyMap() }, row.uuid)
    addMarker(row.uuid, account)
    return written
}

/** "Kept for later" (§19.7), made the first time it is needed; a renamed one keeps its name. */
private suspend fun InboxApplier.keptList(
    account: String,
    name: String?,
): ClearList {
    val id = keptListId(account)
    return allLists(account).firstOrNull { it.id == id }
        ?: repository.createList(ClearList(id = id, name = name ?: "Kept for later", emoji = "\uD83D\uDCCC"))
}

/** The places read now. */
public suspend fun InboxApplier.places(account: String): InboxPlaces = InboxPlaces(allLists(account), account, canAdd, zone())

private suspend fun InboxApplier.newTripFor(
    row: InboxActionRow,
    payload: InboxTripPayload,
    skip: Set<Int>,
    places: InboxPlaces,
): InboxApplier.Written {
    val written = InboxApplier.Written()
    if (skip.size == payload.plans.size) {
        written.duplicates = skip.size
        return written
    }
    val ledger = InboxAppliedLedger(prefs, places.scope)
    val recorded = ledger.recorded(row.uuid).orEmpty()
    // A trip this action made before it was stopped (the trip is written first): the plans go into it, never a second one.
    val made = places.lists.firstOrNull { it.isItinerary && it.id.toString() in recorded }
    val trip =
        made ?: newTrip(payload, idTaken = places.lists.any { it.id == payload.tripId }).let { draft ->
            // `event.create` proposes no trip: it is named after its first plan.
            val named = if (payload.newTrip == null) draft.copy(name = payload.plans.first().title) else draft
            repository.createList(named).also { ledger.set(mapOf(it.id.toString() to InboxFingerprint.trip(it)), row.uuid) }
        }
    written.created = 1
    if (payload.tripId == trip.id) written.fingerprints[trip.id.toString()] = InboxFingerprint.trip(trip)
    record(written, addPlans(trip, payload, skip, TripTree.zone(trip, places.lists + trip, zone()), written))
    return written
}

private suspend fun InboxApplier.addToTrip(
    trip: ClearList,
    payload: InboxTripPayload,
    skip: Set<Int>,
    places: InboxPlaces,
    account: String,
    keepsSameReference: Boolean,
): InboxApplier.Written {
    val written = InboxApplier.Written()
    // A booking already on this trip under its reference is not added again.
    val items = allItems(account)
    val references =
        TripTree
            .tree(trip.id, places.lists)
            .flatMap { items[it.key].orEmpty() }
            .mapNotNullTo(HashSet()) { item -> item.bookingRef?.let(InboxTripMatcher::normalizedReference) }
    val left = HashSet(skip)
    for ((index, plan) in payload.plans.withIndex()) {
        val reference = plan.reference?.let(InboxTripMatcher::normalizedReference)
        if (!keepsSameReference && !reference.isNullOrEmpty() && reference in references) left += index
    }
    record(written, addPlans(trip, payload, left, TripTree.zone(trip, places.lists, zone()), written))
    return written
}

private fun record(
    written: InboxApplier.Written,
    added: List<ListItem>,
) {
    for (item in added) {
        written.fingerprints[item.id.toString()] = InboxFingerprint.plan(item)
        written.created += 1
    }
}

/** Bookings as items on a list or a project, which shows no times of its own, so the day and time go in the notes. */
private suspend fun InboxApplier.addEntries(
    payload: InboxTripPayload,
    list: ClearList,
    skip: Set<Int>,
): InboxApplier.Written {
    val written = InboxApplier.Written()
    written.duplicates = skip.size
    val zone = zone()
    val added =
        repository.addItems(list) { _, existing ->
            var order = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
            var all = existing
            payload.plans.mapIndexedNotNull { index, plan ->
                if (index in skip) return@mapIndexedNotNull null
                val item = makePlan(plan, payload.planIds[index], all, zone) ?: return@mapIndexedNotNull null
                var moment = item.dayDate?.let(::dayText)
                val start = item.startAt
                if (start != null && moment != null) moment = "$moment at ${TIME.format(start.atZone(zone))}"
                val notes = listOfNotNull(moment, item.notes).joinToString(". ").ifEmpty { null }
                val entry =
                    item.copy(sortOrder = order, notes = notes?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) })
                order += 1
                all = all + entry
                entry
            }
        }
    record(written, added)
    return written
}

private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.UK)
private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

/** "2027-03-05" as "5 Mar 2027". */
private fun dayText(day: String): String? = TripTime.parseDay(day)?.format(DAY)
