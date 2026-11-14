package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import java.time.ZoneId
import java.util.UUID

/**
 * The Stop Details / Trip Details save (iOS `TripPlanEdits.saveDetails`, ServicesTripPlanEdits.swift), in one place for the trip
 * screens' sheet (`TripViewModel.saveStop`) and Import Booking's trip dates (`BookingWriter`, M9b §1.10), so the proposal applies
 * exactly what the sheet does: the name, the place pair, the range at local noon in the node's (new) zone, `rezone` when the zone
 * changed (the plans and inheriting sub-stops keep their wall-clock times) and `shrink` for days the new range lacks.
 */
public object TripDetails {
    /**
     * Saves [node]'s details. [name] null keeps the stored name. [lists] and [items] are the tree as it was read, [deviceZone] the
     * phone's zone, for a trip with no place. Returns the shrink's undo when plans on dropped days went to Ideas, else null.
     */
    public suspend fun save(
        repository: ListRepository,
        node: ClearList,
        name: String?,
        place: Place?,
        firstDay: String?,
        lastDay: String?,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        deviceZone: ZoneId,
    ): TripPlanEdits.Undo? {
        val oldDays = TripTree.days(node, lists, deviceZone)
        val oldZone = TripTree.zone(node, lists, deviceZone)
        val oldStart = node.eventDate
        val oldEnd = node.eventEndDate
        val bounded = ServerBounds.place(place)
        val withPlace = node.copy(name = name ?: node.name, eventPlace = bounded?.name, place = bounded)
        val newZone = TripTree.zone(withPlace, lists.map { if (it.id == node.id) withPlace else it }, deviceZone)
        val start = if (firstDay != null) TripTime.noon(firstDay, newZone) else null
        val end = if (firstDay != null && lastDay != null && lastDay > firstDay) TripTime.noon(lastDay, newZone) else null
        val updated = withPlace.copy(eventDate = start, eventEndDate = end)
        repository.editList(node) {
            it.copy(name = name ?: it.name, eventPlace = updated.eventPlace, place = updated.place, eventDate = start, eventEndDate = end)
        }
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
                writePlanFields(repository, list, items[listId].orEmpty(), rezoned)
            }
            current = items + moved.items
        }
        val newDays = TripTree.days(updated, latest, deviceZone)
        val shrunk = TripPlanEdits.shrink(updated, current[node.id].orEmpty(), oldDays, newDays, oldStart, oldEnd) ?: return null
        writePlanFields(repository, updated, current[node.id].orEmpty(), shrunk.items)
        return shrunk.undo
    }

    /**
     * Writes the plan fields (order, times, duration, day) of the plans in [changed] that differ from [before], one edit each:
     * only what a trip edit moves, so another member's edit of a name or a note isn't overwritten.
     */
    public suspend fun writePlanFields(
        repository: ListRepository,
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
}
