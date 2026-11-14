package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.DayOptimise
import com.mwbm.clearlist.core.featureslogic.MatrixPlan
import com.mwbm.clearlist.core.featureslogic.OptimisePair
import com.mwbm.clearlist.core.featureslogic.OptimisePlan
import com.mwbm.clearlist.core.featureslogic.TravelEstimate
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.model.ListItem
import java.time.ZoneId
import java.util.UUID

/**
 * What one Optimise run found (iOS `OptimiseRun`, ServicesDayOptimise.swift): the plans as they were read, the solved [result], whether
 * the order shown (or the current one) rests on a straight-line estimate ([usesEstimates]) and whether every needed time is one
 * ([allEstimated]), and how many `eta` calls it made ([calls]).
 */
public data class MatrixRun(
    val plans: List<OptimisePlan>,
    val result: DayOptimise.Result,
    val usesEstimates: Boolean,
    val allEstimated: Boolean,
    val calls: Int,
)

/**
 * The travel-time matrix of a day and its solution (holiday plan M9a design section 4.3; iOS `DayOptimiseRunner.run`): for each pair the
 * day's cost can read, the M6 cache first (by the gap row's own request, so the two features share entries; a cached "no route" counts as
 * missing), then the first 12 chunks of up to 10 destinations through [TravelEtaStore.fetchMatrix] within 15 seconds, then the
 * straight-line estimate for whatever is still missing, flagged. With no [store] (nothing to fetch with) it is the cache-less, estimates-only
 * run.
 */
public object TravelMatrix {
    /** The fetching of one run stops this long after it starts. */
    public const val DEADLINE_MS: Long = 15_000

    public suspend fun run(
        plans: List<OptimisePlan>,
        zone: ZoneId,
        store: TravelEtaStore?,
    ): MatrixRun {
        val deadline = (store?.elapsedMs ?: 0L) + DEADLINE_MS
        val callsBefore = store?.calls ?: 0
        val needed = DayOptimise.neededPairs(plans)
        val byId = plans.associateBy { it.id }

        // 1. The M6 cache, by the gap row's own request.
        fun request(pair: OptimisePair): TravelRequest? {
            val from = byId[pair.from] ?: return null
            val a = from.point ?: return null
            val b = byId[pair.to]?.point ?: return null
            return TravelRequests.of(a, b, from.mode, from.end, zone)
        }
        val matrix = HashMap<OptimisePair, Long>()
        val missing = ArrayList<OptimisePair>()
        for (pair in needed) {
            val seconds = request(pair)?.let { store?.value(it)?.seconds }
            if (seconds != null) matrix[pair] = seconds else missing += pair
        }

        // 2. `eta` calls for the rest: the first 12 chunks of at most 10 destinations, nearest first, chunk-major.
        if (store != null && missing.isNotEmpty()) {
            val batches =
                MatrixPlan.batches(plans, missing).send.map { batch ->
                    batch.to.mapNotNull { to -> request(OptimisePair(batch.origin, to)) }
                }
            val fetched = store.fetchMatrix(batches, deadline)
            for (pair in missing) {
                val seconds = request(pair)?.let { fetched[it.key] }
                if (seconds != null) matrix[pair] = seconds
            }
        }

        // 3. Straight-line estimates for anything still missing (never fetched, no route, or past the limits).
        val estimated = HashSet<OptimisePair>()
        for (pair in needed) {
            if (pair in matrix) continue
            val from = byId[pair.from] ?: continue
            val a = from.point ?: continue
            val b = byId[pair.to]?.point ?: continue
            matrix[pair] = TravelEstimate.seconds(a, b, from.mode)
            estimated += pair
        }

        val result = DayOptimise.solve(plans, matrix)
        val identity = result.assignment.indices.toList()
        val legs = (DayOptimise.legs(plans, identity) + DayOptimise.legs(plans, result.assignment)).toSet()
        return MatrixRun(
            plans = plans,
            result = result,
            usesEstimates = legs.any { it in estimated },
            allEstimated = needed.isNotEmpty() && needed.all { it in estimated },
            calls = (store?.calls ?: 0) - callsBefore,
        )
    }
}

/** What Undo needs after "Use This Order": the old sort order of every plan on the day (iOS `OptimiseUndo`), by lowercase id. */
public data class OptimiseUndo(
    val stopId: UUID,
    val day: String,
    val sortOrders: Map<String, Int>,
    /** The seconds the new order saves, for the toast's "New order saves about 12 min". */
    val saved: Long,
)

/**
 * Reading a day for the optimiser, and applying and undoing its order (design section 4.4; iOS `DayOptimiseEdits`,
 * ServicesDayOptimise.swift). Pure: they give the stop's items after the edit, and `TripViewModel` writes the plans that differ.
 */
public object OptimiseEdits {
    /** The day's plans as the optimiser reads them, in day order; ids lowercase, the mode the leg leaving it takes (its own, else [defaultMode]). */
    public fun plans(
        items: List<ListItem>,
        day: String,
        defaultMode: TravelMode,
    ): List<OptimisePlan> =
        TripPlanEdits.plans(items, day).map { item ->
            OptimisePlan(
                id = item.id.toString().lowercase(),
                point = item.place?.let { TravelPoint(it.latitude, it.longitude) },
                start = item.startAt?.epochSecond,
                end = item.planEnd?.epochSecond,
                checked = item.isChecked,
                crossedOut = item.isCrossedOut,
                mode = TravelMode.effective(item.travelModeToNext, defaultMode),
            )
        }

    /** True when the day still has the same movable plans and every other plan at the same index. */
    public fun isUnchanged(
        before: List<OptimisePlan>,
        now: List<OptimisePlan>,
    ): Boolean {
        fun movable(plans: List<OptimisePlan>) = plans.filter(DayOptimise::isMovable).map { it.id }.toSet()

        fun fixed(plans: List<OptimisePlan>) =
            plans.withIndex().filter { !DayOptimise.isMovable(it.value) }.associate {
                it.value.id to
                    it.index
            }
        return movable(before) == movable(now) && fixed(before) == fixed(now)
    }

    /** The result of [apply]: the stop's items with the new sort orders and what Undo needs, or the day changed and nothing is to be written. */
    public sealed interface Outcome {
        public data class Applied(
            val items: List<ListItem>,
            val undo: OptimiseUndo,
            /** The ids of the plans whose sort order changed. */
            val written: List<String>,
        ) : Outcome

        public data object DayChanged : Outcome
    }

    /**
     * [run]'s order on [day] of the stop [stopId] whose items are [items] now: refused ([Outcome.DayChanged]) unless the movable set is
     * equal and every other plan keeps its index; else each plan takes its index in the order as its sort order, written only where it
     * changes, and no time moves (so nothing re-flows).
     */
    public fun apply(
        run: MatrixRun,
        stopId: UUID,
        day: String,
        items: List<ListItem>,
        defaultMode: TravelMode,
    ): Outcome {
        if (!isUnchanged(run.plans, plans(items, day, defaultMode))) return Outcome.DayChanged
        val current = sortOrders(items, day)
        val after = DayOptimise.applyOrder(items, day, run.result.order)
        val written = changed(items, after)
        return Outcome.Applied(after, OptimiseUndo(stopId, day, current, run.result.saved), written)
    }

    /**
     * Puts the old sort orders back for the plans still on the day, only where they differ, then normalises the day. [items] after the
     * undo, with the ids it wrote.
     */
    public fun undo(
        undo: OptimiseUndo,
        items: List<ListItem>,
    ): Pair<List<ListItem>, List<String>> {
        val restored =
            items.map { item ->
                val order = undo.sortOrders[item.id.toString()]
                if (item.dayDate == undo.day && order != null && item.sortOrder != order) item.copy(sortOrder = order) else item
            }
        val normalised = TripPlanEdits.normalize(restored, undo.day)
        return normalised to changed(items, normalised)
    }

    private fun sortOrders(
        items: List<ListItem>,
        day: String,
    ): Map<String, Int> = TripPlanEdits.plans(items).filter { it.dayDate == day }.associate { it.id.toString() to it.sortOrder }

    private fun changed(
        before: List<ListItem>,
        after: List<ListItem>,
    ): List<String> {
        val old = before.associateBy { it.id }
        return after.filter { old[it.id]?.sortOrder != it.sortOrder }.map { it.id.toString() }.sorted()
    }
}
