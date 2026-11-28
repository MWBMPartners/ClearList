package com.mwbm.clearlist.core.featureslogic

import java.time.ZoneId

/**
 * One plan on a day, as the re-flow rules see it (iOS `PlanSlot`, UtilitiesReflow.swift). Times are epoch seconds,
 * [duration] is minutes.
 */
public data class PlanSlot(
    val id: String,
    val sortOrder: Int,
    val start: Long?,
    val end: Long? = null,
    val duration: Int? = null,
    val crossedOut: Boolean = false,
) {
    /** `end ?: start + duration x 60 ?: start`; null for an untimed plan. */
    public val planEnd: Long?
        get() = start?.let { s -> end ?: duration?.let { s + it * 60L } ?: s }
}

/** A plan's `(start, planEnd)` on the day before a change. */
public data class PlanSpan(
    val start: Long,
    val end: Long,
)

/** iOS `DayOrder`: the order of a day's plans (design §7.1). */
public object DayOrder {
    /** `(sortOrder, id)` */
    public val bySortOrder: Comparator<PlanSlot> = compareBy<PlanSlot>({ it.sortOrder }, { it.id })

    /** `(start, sortOrder, id)`, for timed plans (untimed ones last). */
    public val byStart: Comparator<PlanSlot> = compareBy<PlanSlot>({ it.start ?: Long.MAX_VALUE }, { it.sortOrder }, { it.id })

    /** Timed plans read chronologically and untimed plans keep their positions; `sortOrder` becomes the position. */
    public fun normalize(day: List<PlanSlot>): List<PlanSlot> {
        val ordered = day.sortedWith(bySortOrder).toMutableList()
        val positions = ordered.indices.filter { ordered[it].start != null }
        val timed = positions.map { ordered[it] }.sortedWith(byStart)
        positions.zip(timed).forEach { (position, slot) -> ordered[position] = slot }
        return ordered.mapIndexed { index, slot -> slot.copy(sortOrder = index) }
    }
}

/** iOS `Reflow` (design §7.2, §7.3). */
public object Reflow {
    /**
     * A day after a change: the slots in order, the ids whose slot differs from the input (the ones to write back), and
     * the plan the shift stopped at because it would have crossed midnight (it shows "Overlaps ...").
     */
    public data class Result(
        val slots: List<PlanSlot>,
        val changed: List<String>,
        val stoppedAt: String? = null,
    )

    /**
     * §7.2. [day] holds the plans of the day with [changed] already carrying its new times; [before] is its
     * `(start, planEnd)` on this day before the change, null when it has just arrived. [zone] is the stop's, to tell when
     * a shift would reach another local date.
     */
    public fun apply(
        day: List<PlanSlot>,
        changed: String,
        before: PlanSpan?,
        enabled: Boolean,
        zone: ZoneId,
    ): Result {
        val work = day.toMutableList()
        var stoppedAt: String? = null
        val pi = work.indexOfFirst { it.id == changed }
        val plan = work.getOrNull(pi)
        val pStart = plan?.start
        val pEnd = plan?.planEnd
        if (enabled && plan != null && pStart != null && pEnd != null && !plan.crossedOut) {
            val later =
                work.indices
                    .filter { it != pi && !work[it].crossedOut && (work[it].start ?: Long.MIN_VALUE) >= pStart && work[it].start != null }
                    .sortedWith { a, b -> DayOrder.byStart.compare(work[a], work[b]) }
            val firstStart = later.firstOrNull()?.let { work[it].start }
            if (firstStart != null) {
                val shift = if (before != null && before.start == pStart && pEnd > before.end) pEnd - before.end else pEnd - firstStart
                if (shift > 0) stoppedAt = shiftLater(work, later, pEnd, shift, zone)
            }
        }
        val slots = DayOrder.normalize(work)
        return Result(slots, changedIds(day, slots), stoppedAt)
    }

    /** Shifts the [later] plans that start before the running end by [shift] seconds; the id it stopped at, if any. */
    private fun shiftLater(
        work: MutableList<PlanSlot>,
        later: List<Int>,
        planEnd: Long,
        shift: Long,
        zone: ZoneId,
    ): String? {
        var cursor = planEnd
        for (qi in later) {
            val q = work[qi]
            val qStart = q.start ?: break
            if (qStart >= cursor) break
            val newStart = qStart + shift
            if (TripTime.localDate(newStart, zone) != TripTime.localDate(qStart, zone)) return q.id
            work[qi] = q.copy(start = newStart, end = q.end?.let { it + shift })
            cursor = work[qi].planEnd ?: newStart
        }
        return null
    }

    /** §7.3. [index] is where the plan ends up among the day's plans (0 is the top). */
    public fun reorder(
        day: List<PlanSlot>,
        moving: String,
        index: Int,
        enabled: Boolean,
        zone: ZoneId,
    ): Result {
        val order = day.sortedWith(DayOrder.bySortOrder).toMutableList()
        val from = order.indexOfFirst { it.id == moving }
        if (from < 0) return normalized(day)
        val moved = order.removeAt(from)
        val at = index.coerceIn(0, order.size)
        order.add(at, moved)
        order.indices.forEach { order[it] = order[it].copy(sortOrder = it) }
        val plan = order[at]
        val planStart = plan.start ?: return normalized(order, day)

        fun counts(slot: PlanSlot) = slot.start != null && !slot.crossedOut
        val prev = order.subList(0, at).lastOrNull(::counts)
        val next = order.subList(at + 1, order.size).firstOrNull(::counts)
        val others = order.filterIndexed { i, slot -> i != at && slot.start != null }.mapNotNull { it.start }
        var newStart = prev?.planEnd ?: others.minOrNull() ?: planStart
        val nextStart = next?.start
        if (!enabled && nextStart != null) newStart = minOf(newStart, nextStart)
        val delta = newStart - planStart
        order[at] = plan.copy(start = newStart, end = plan.end?.let { it + delta })
        val result = apply(order, moving, null, enabled, zone)
        return Result(result.slots, changedIds(day, result.slots), result.stoppedAt)
    }

    private fun normalized(
        slots: List<PlanSlot>,
        original: List<PlanSlot> = slots,
    ): Result = DayOrder.normalize(slots).let { Result(it, changedIds(original, it)) }

    /** Ids whose slot in [after] differs from the same id in [before] (in [after]'s order). */
    public fun changedIds(
        before: List<PlanSlot>,
        after: List<PlanSlot>,
    ): List<String> {
        val old = before.groupBy { it.id }.mapValues { it.value.first() }
        return after.filter { old[it.id] != it }.map { it.id }
    }
}

/** iOS `StopRange` (design §7.4). */
public object StopRange {
    /** A plan's day, for [shrink]. */
    public data class PlanDay(
        val id: String,
        val dayDate: String?,
    )

    public data class Shrink(
        /** `oldDays - newDays`, in the old order. */
        val removedDays: List<String>,
        /** The plans whose `dayDate` is cleared (they go to Ideas, times kept), with the day they had, for Undo. */
        val moved: List<PlanDay>,
        /** "Moved n plan(s) to Ideas" when any moved, else null. */
        val toast: String?,
    )

    /** Every plan on a day the new range no longer has goes to Ideas. Growing a range moves nothing. */
    public fun shrink(
        oldDays: List<String>,
        newDays: List<String>,
        plans: List<PlanDay>,
    ): Shrink {
        val kept = newDays.toSet()
        val removed = oldDays.filter { it !in kept }
        val gone = removed.toSet()
        val moved = plans.filter { it.dayDate in gone }
        return Shrink(removed, moved, if (moved.isEmpty()) null else movedToIdeas(moved.size))
    }

    /** "Moved 1 plan to Ideas" / "Moved 3 plans to Ideas" (strings `stop_moved_to_ideas`, one and other). */
    public fun movedToIdeas(count: Int): String = if (count == 1) "Moved 1 plan to Ideas" else "Moved $count plans to Ideas"
}
