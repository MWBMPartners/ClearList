package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.Collections
import java.util.UUID

/**
 * Which stop is today's (F2 §2.1, docs/plans/designs/F2-fewer-taps-itineraries.md; iOS `TripToday`,
 * UtilitiesTripToday.swift): the stop a trip opens on, and the target of the overview's Today row; and the day "Move to
 * Today" moves a plan to (§9.1).
 */
public object TripToday {
    /**
     * Among the trip's stops and sub-stops (not the root), those whose days ([TripTree.days], in the stop's own zone)
     * hold today's date in that zone. Of those, the deepest (a sub-stop beats its stop). Of equally deep ones, the first in
     * the overview's order (each stop, then its sub-stops). Null when the trip has no stops or none is on today.
     */
    public fun stop(
        rootId: UUID,
        lists: List<ClearList>,
        now: Instant,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ClearList? {
        val byId = TripTree.index(lists)
        val seen = hashSetOf(rootId)
        var best: ClearList? = null
        var bestDepth = 0

        fun visit(
            parent: UUID,
            depth: Int,
        ) {
            if (depth > TripLayout.MAX_DEPTH) return
            for (child in TripTree.children(parent, lists)) {
                if (!seen.add(child.id)) continue
                val today = TripTime.localDate(now, TripTree.zone(child, byId, fallback))
                if (depth > bestDepth && today in TripTree.days(child, byId, fallback)) {
                    best = child
                    bestDepth = depth
                }
                visit(child.id, depth + 1)
            }
        }
        // The root is depth 1, its stops 2 and their sub-stops 3 (TripTree.depth).
        visit(rootId, 2)
        return best
    }

    /**
     * Today's date in [zone] (a stop's zone) when it's one of [days] (that stop's days), else null: the day "Move to Today"
     * moves a plan to (F2 §9.1; iOS `TripToday.day(in:zone:now:)`).
     */
    public fun day(
        days: List<String>,
        zone: ZoneId,
        now: Instant,
    ): String? = TripTime.localDate(now, zone).takeIf { it in days }
}

/**
 * A trip or list just made in New List (F2 §1.2, F3 §17; iOS `TripStart`, UtilitiesTripToday.swift): its agenda (a trip)
 * or its own screen (any other list) focuses the add bar the first time it appears, so the first plan or item is typed
 * with no tap. In memory only, never stored, and taken once.
 */
public object TripStart {
    private val fresh: MutableSet<UUID> = Collections.synchronizedSet(HashSet())

    /** Marks [id] as a trip or list made a moment ago. */
    public fun markFresh(id: UUID) {
        fresh.add(id)
    }

    /** True once for a trip or list [markFresh] marked, which clears the mark; false after that and for any other. */
    public fun takeFresh(id: UUID): Boolean = fresh.remove(id)
}
