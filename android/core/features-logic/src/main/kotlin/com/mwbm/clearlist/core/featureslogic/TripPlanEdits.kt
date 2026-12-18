package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The edits the trip screens make to plans (holiday plan M5, docs/plans/designs/M5-trips.md §6.3, §7), a port of iOS's
 * `TripPlanEdits` (ServicesTripPlanEdits.swift). The rules are the pure [Reflow], [DayOrder] and [StopRange]; this reads
 * a stop's items into slots and returns the stop's items again with only the fields that change written, so the
 * caller stores (and syncs) the ones that differ. Android keeps the model immutable where iOS mutates in place.
 */
public object TripPlanEdits {
    // Reading

    /** The stop's live plans, each id once. */
    public fun plans(items: List<ListItem>): List<ListItem> = items.distinctBy { it.id }

    /** The plans on [day], in [DayOrder] (sort order, with timed plans chronological and untimed ones keeping place). */
    public fun plans(
        items: List<ListItem>,
        day: String,
    ): List<ListItem> {
        val onDay = plans(items).filter { it.dayDate == day }
        val byId = onDay.associateBy { it.id.toString() }
        return DayOrder.normalize(onDay.map(::slot)).mapNotNull { byId[it.id] }
    }

    /**
     * Ideas: plans without a day, or on a day the stop no longer has. Without [tallies] (a personal trip, or votes unavailable)
     * by sort order; with them, by votes first ([IdeaOrder]). Tallies are keyed by lowercase id (iOS `TripPlanEdits.ideas`,
     * ServicesTripPlanEdits.swift:35-44).
     */
    public fun ideas(
        items: List<ListItem>,
        days: List<String>,
        tallies: Map<UUID, VoteTally>? = null,
    ): List<ListItem> {
        val known = days.toSet()
        val candidates = plans(items).filter { it.dayDate?.let { day -> day !in known } ?: true }
        val byId = HashMap<String, ListItem>()
        for (item in candidates) byId.getOrPut(item.id.toString().lowercase()) { item }
        val keyed = tallies?.entries?.associate { it.key.toString().lowercase() to it.value }
        val order =
            IdeaOrder.sorted(
                candidates.map { IdeaSlot(it.id.toString().lowercase(), it.sortOrder, it.isCrossedOut) },
                keyed,
            )
        return order.mapNotNull { byId[it] }
    }

    public fun slot(item: ListItem): PlanSlot =
        PlanSlot(
            id = item.id.toString(),
            sortOrder = item.sortOrder,
            start = item.startAt?.epochSecond,
            end = item.endAt?.epochSecond,
            duration = item.durationMinutes,
            crossedOut = item.isCrossedOut,
        )

    public fun rowPlan(item: ListItem): DayRowPlan {
        val s = slot(item)
        return DayRowPlan(item.id.toString(), item.name, s.start, s.planEnd, s.crossedOut)
    }

    /** A plan as the travel gap rules read it (iOS `TripPlanEdits.travelPlan`, M6). */
    public fun travelPlan(item: ListItem): TravelPlan =
        TravelPlan(
            item.id.toString(),
            item.place?.let { TravelPoint(it.latitude, it.longitude) },
            item.startAt?.epochSecond,
            item.planEnd?.epochSecond,
            item.isCrossedOut,
            item.travelModeToNext == TravelMode.NO_GAP,
        )

    public fun timedPlan(item: ListItem): TimedPlan =
        TimedPlan(item.id.toString(), item.name, item.startAt, item.planEnd, item.isCrossedOut)

    // Writing

    /** Writes the slots' sort order and times to the day's items, only where they differ. */
    private fun write(
        items: List<ListItem>,
        slots: List<PlanSlot>,
        changed: List<String>,
    ): List<ListItem> {
        val bySlot = slots.associateBy { it.id }
        val changedIds = changed.toSet()
        return items.map { item ->
            // Untouched plans keep their stored times, sub-second parts included.
            if (item.id.toString() !in changedIds) return@map item
            val slot = bySlot[item.id.toString()] ?: return@map item
            item.copy(
                sortOrder = slot.sortOrder,
                startAt = slot.start?.let(Instant::ofEpochSecond),
                endAt = slot.end?.let(Instant::ofEpochSecond),
            )
        }
    }

    private fun onDay(
        items: List<ListItem>,
        day: String,
    ): Pair<List<ListItem>, List<PlanSlot>> {
        val day = plans(items).filter { it.dayDate == day }
        return day to day.map(::slot)
    }

    /** Replaces [changed] in [items] by id. */
    private fun replace(
        items: List<ListItem>,
        changed: List<ListItem>,
    ): List<ListItem> {
        val byId = changed.associateBy { it.id }
        return items.map { byId[it.id] ?: it }
    }

    /** What a reflow produced: the stop's items again and the plan the walk stopped at, if any. */
    public data class Reflowed(
        val items: List<ListItem>,
        val stoppedAt: String?,
    )

    /** §7.2: after [changed] took its new times on [day] ([before]: its span there before, null if it just arrived). */
    public fun reflow(
        items: List<ListItem>,
        day: String,
        changed: UUID,
        before: PlanSpan?,
        zone: ZoneId,
        enabled: Boolean,
    ): Reflowed {
        val (dayItems, slots) = onDay(items, day)
        val result = Reflow.apply(slots, changed.toString(), before, enabled, zone)
        return Reflowed(replace(items, write(dayItems, result.slots, result.changed)), result.stoppedAt)
    }

    /** Normalises the order of a day (after something left it). */
    public fun normalize(
        items: List<ListItem>,
        day: String,
    ): List<ListItem> {
        val (dayItems, slots) = onDay(items, day)
        val after = DayOrder.normalize(slots)
        return replace(items, write(dayItems, after, Reflow.changedIds(slots, after)))
    }

    /** §7.3: the plan takes [index] among the day's plans. */
    public fun reorder(
        items: List<ListItem>,
        day: String,
        moving: UUID,
        index: Int,
        zone: ZoneId,
        enabled: Boolean,
    ): List<ListItem> {
        val (dayItems, slots) = onDay(items, day)
        val result = Reflow.reorder(slots, moving.toString(), index, enabled, zone)
        return replace(items, write(dayItems, result.slots, result.changed))
    }

    /** Move Earlier / Move Later: the plan takes the place [delta] (±1) away among its day's plans; [items] unchanged at the ends or without a day. */
    public fun shift(
        items: List<ListItem>,
        plan: UUID,
        delta: Int,
        zone: ZoneId,
        enabled: Boolean,
    ): List<ListItem> {
        val day = items.firstOrNull { it.id == plan }?.dayDate ?: return items
        val onDay = plans(items, day)
        val index = onDay.indexOfFirst { it.id == plan }
        if (index < 0 || index + delta !in onDay.indices) return items
        return reorder(items, day, plan, index + delta, zone, enabled)
    }

    /** Whether [shift] by [delta] would move the plan. */
    public fun canShift(
        items: List<ListItem>,
        plan: UUID,
        delta: Int,
    ): Boolean {
        val day = items.firstOrNull { it.id == plan }?.dayDate ?: return false
        val index = plans(items, day).indexOfFirst { it.id == plan }
        return index >= 0 && index + delta in plans(items, day).indices
    }

    /**
     * [notes] without its first "📍 query" line (the add bar's placeholder note), so the person's own lines stay; with
     * [query], only that exact line goes. Empty notes read as null (iOS `removingPlaceLine`).
     */
    public fun removingPlaceLine(
        notes: String?,
        query: String? = null,
    ): String? {
        notes ?: return null
        val lines = notes.split("\n").toMutableList()
        val first = lines.firstOrNull()
        if (first != null && first.startsWith("📍 ") && (query == null || first == "📍 $query")) lines.removeAt(0)
        val rest = lines.joinToString("\n")
        return if (rest.isBlank()) null else rest
    }

    /** The late place lookup lands only on a plan still without a place, and replaces only the "📍 query" line (iOS `applyLateLookup`). */
    public fun applyLateLookup(
        item: ListItem,
        place: Place,
        query: String,
    ): ListItem =
        if (item.place !=
            null
        ) {
            item
        } else {
            item.copy(place = ServerBounds.place(place), notes = removingPlaceLine(item.notes, query))
        }

    /** §7.2: moves a plan of the stop to [day] (null: Ideas), keeping its time of day. The source day only normalises. */
    public fun move(
        items: List<ListItem>,
        plan: UUID,
        day: String?,
        zone: ZoneId,
        enabled: Boolean,
    ): List<ListItem> {
        val current = items.firstOrNull { it.id == plan } ?: return items
        val source = current.dayDate
        if (source == day) return items
        var result: List<ListItem>
        if (day != null) {
            var moved = current.copy(dayDate = day)
            val start = current.startAt
            if (start != null) {
                TripTime.moveTime(start, zone, day, zone)?.let { new ->
                    moved = moved.copy(startAt = new, endAt = current.endAt?.let { new.plusSeconds(it.epochSecond - start.epochSecond) })
                }
            }
            val others = plans(items).filter { it.dayDate == day && it.id != plan }
            moved = moved.copy(sortOrder = (others.maxOfOrNull { it.sortOrder } ?: -1) + 1)
            result = replace(items, listOf(moved))
            result = reflow(result, day, plan, null, zone, enabled).items
        } else {
            val others = ideas(items, emptyList()).filter { it.id != plan }
            result = replace(items, listOf(current.copy(dayDate = null, sortOrder = (others.maxOfOrNull { it.sortOrder } ?: -1) + 1)))
        }
        if (source != null) result = normalize(result, source)
        return result
    }

    /**
     * F2 §4.1 (docs/plans/designs/F2-fewer-taps-itineraries.md; iOS `setTime`, ServicesTripPlanEdits.swift): [plan] starts
     * at [minute] (0..1439) of its day in [zone]; null clears its time. The one rule behind Item Details' Time switch and
     * Starts, the card's time and "Set Time…".
     * - A timed plan keeps its day and its end's offset, then its day re-flows (`before`: the old span).
     * - An untimed plan starts at [minute] on its day (in Ideas, on [anchorDay]: the time is remembered there), then its
     *   day re-flows as if it had just arrived.
     * - Null clears the start, the end and the duration, then normalises the day.
     */
    @Suppress("LongParameterList")
    public fun setTime(
        items: List<ListItem>,
        plan: UUID,
        minute: Int?,
        zone: ZoneId,
        enabled: Boolean,
        anchorDay: String? = null,
    ): List<ListItem> {
        val current = items.firstOrNull { it.id == plan } ?: return items
        val day = current.dayDate
        if (minute == null) {
            val untimed = replace(items, listOf(current.copy(startAt = null, endAt = null, durationMinutes = null)))
            return if (day != null) normalize(untimed, day) else untimed
        }
        val old = current.startAt
        if (old != null) {
            val before = if (day == null) null else PlanSpan(old.epochSecond, current.planEnd?.epochSecond ?: old.epochSecond)
            val start = TripTime.instant(TripTime.localDate(old, zone), minute, zone) ?: return items
            val end = current.endAt?.let { start.plusSeconds(maxOf(0L, it.epochSecond - old.epochSecond)) }
            val changed = replace(items, listOf(current.copy(startAt = start, endAt = end)))
            return if (day != null) reflow(changed, day, plan, before, zone, enabled).items else changed
        }
        val start = TripTime.instant(day ?: anchorDay ?: return items, minute, zone) ?: return items
        val changed = replace(items, listOf(current.copy(startAt = start)))
        return if (day != null) reflow(changed, day, plan, null, zone, enabled).items else changed
    }

    /** The stop's items with the new plan added, and the plan itself. */
    public data class Added(
        val items: List<ListItem>,
        val plan: ListItem,
    )

    /**
     * Adds a plan from the add bar (or the Day screen's quick add) and re-flows its day. `draft.startMinute` wins over
     * [fallbackMinute] (the time button). In Ideas a time is remembered on the stop's first day (else today). Null for a
     * blank name.
     */
    @Suppress("LongParameterList")
    public fun addPlan(
        draft: PlanDraft,
        fallbackMinute: Int? = null,
        day: String?,
        items: List<ListItem>,
        days: List<String>,
        zone: ZoneId,
        place: Place? = null,
        now: Instant = Instant.now(),
        enabled: Boolean = true,
        id: UUID = UUID.randomUUID(),
    ): Added? {
        val name = draft.name.trim()
        if (name.isEmpty()) return null
        var item = ListItem(id = id, name = name, sortOrder = (items.maxOfOrNull { it.sortOrder } ?: -1) + 1, createdAt = now)
        val minute = draft.startMinute ?: fallbackMinute
        if (day != null) item = item.copy(dayDate = ServerBounds.dayDate(day))
        if (minute != null) {
            val anchor = day ?: days.firstOrNull() ?: TripTime.localDate(now, zone)
            TripTime.instant(anchor, minute, zone)?.let { start ->
                item = item.copy(startAt = start, durationMinutes = draft.durationMinutes?.let { ServerBounds.duration(it) })
            }
        }
        if (place != null) item = item.copy(place = ServerBounds.place(place))
        if (draft.placeQuery != null && place == null) item = item.copy(notes = "📍 ${draft.placeQuery}")
        if (day != null) {
            val others = plans(items).filter { it.dayDate == day }
            item = item.copy(sortOrder = (others.maxOfOrNull { it.sortOrder } ?: -1) + 1)
        }
        var result = items + item
        if (day != null) {
            result =
                if (item.startAt != null) reflow(result, day, item.id, null, zone, enabled).items else normalize(result, day)
        }
        return Added(result, result.first { it.id == item.id })
    }

    // Changing a stop's zone

    /**
     * The sub-stops whose zone follows [node]'s: each has no zone of its own, and neither has any stop between it and [node]
     * (a Paris stop under London keeps Paris time, and so do its sub-stops; iOS `inheritingDescendants`).
     */
    public fun inheritingDescendants(
        node: ClearList,
        lists: List<ClearList>,
    ): List<ClearList> {
        val byId = TripTree.index(lists)
        return TripTree.descendants(node.id, lists).filter { child ->
            var current: ClearList? = child
            repeat(TripLayout.MAX_DEPTH) {
                val list = current ?: return@filter false
                if (list.id == node.id) return@filter true
                if (TripTree.ownZone(list) != null) return@filter false
                current = list.parentListId?.let(byId::get)
            }
            false
        }
    }

    /** What changing the zone rewrote: the lists whose dates moved (sub-stops) and the plans (by list) whose times did. */
    public data class Rezoned(
        val lists: List<ClearList>,
        val items: Map<UUID, List<ListItem>>,
    )

    /**
     * Keeps wall-clock times when [node]'s zone changes from [from] to [to]: the plans of the stop, and the plans and dates
     * of the sub-stops that inherit its zone. The stop's own range was just stored in the new zone.
     */
    public fun rezone(
        node: ClearList,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        from: ZoneId,
        to: ZoneId,
    ): Rezoned {
        val changedLists = mutableListOf<ClearList>()
        val changedItems = linkedMapOf<UUID, List<ListItem>>()
        for (list in listOf(node) + inheritingDescendants(node, lists)) {
            if (list.id != node.id) {
                changedLists +=
                    list.copy(
                        eventDate = list.eventDate?.let { TripTime.rezone(it, from, to) } ?: list.eventDate,
                        eventEndDate = list.eventEndDate?.let { TripTime.rezone(it, from, to) } ?: list.eventEndDate,
                    )
            }
            val moved =
                items[list.id].orEmpty().map { item ->
                    val start = item.startAt ?: return@map item
                    val new = TripTime.rezone(start, from, to) ?: return@map item
                    item.copy(startAt = new, endAt = item.endAt?.let { new.plusSeconds(it.epochSecond - start.epochSecond) })
                }
            if (moved != items[list.id].orEmpty()) changedItems[list.id] = moved
        }
        return Rezoned(changedLists, changedItems)
    }

    // Shrinking a range (§7.4)

    /** What Undo restores: the old range and the days the moved plans had. */
    public data class Undo(
        val stopId: UUID,
        val eventDate: Instant?,
        val eventEndDate: Instant?,
        val moved: List<Pair<UUID, String>>,
        val message: String,
    )

    /** The stop's items after a shrink, and what Undo needs; null when nothing moved. */
    public data class Shrunk(
        val items: List<ListItem>,
        val undo: Undo,
    )

    /**
     * Plans on days the new range lacks go to Ideas, times kept. Call after the new range is written; null when nothing
     * moved.
     */
    public fun shrink(
        stop: ClearList,
        items: List<ListItem>,
        oldDays: List<String>,
        newDays: List<String>,
        oldStart: Instant?,
        oldEnd: Instant?,
    ): Shrunk? {
        val plans = plans(items)
        val result = StopRange.shrink(oldDays, newDays, plans.map { StopRange.PlanDay(it.id.toString(), it.dayDate) })
        val toast = result.toast ?: return null
        val moved = mutableListOf<Pair<UUID, String>>()
        var out = items
        for (entry in result.moved) {
            val item = plans.firstOrNull { it.id.toString() == entry.id } ?: continue
            val day = entry.dayDate ?: continue
            moved += item.id to day
            out = replace(out, listOf(item.copy(dayDate = null)))
        }
        return Shrunk(out, Undo(stop.id, oldStart, oldEnd, moved, toast))
    }

    /** Undo: the stop's old range back and the moved plans on their days again. */
    public fun undo(
        undo: Undo,
        stop: ClearList,
        items: List<ListItem>,
    ): Pair<ClearList, List<ListItem>>? {
        if (stop.id != undo.stopId) return null
        val days = undo.moved.toMap()
        return stop.copy(eventDate = undo.eventDate, eventEndDate = undo.eventEndDate) to
            items.map { item -> days[item.id]?.let { item.copy(dayDate = it) } ?: item }
    }
}

/** The setting behind "Shift Later Plans" (Settings ▸ Lists, and the trip's More menu); the value is `AppSetting.SHIFT_LATER_PLANS`. */
public object ShiftLaterPlans {
    public const val KEY: String = "clearlist.trip.shiftLaterPlans"
}
