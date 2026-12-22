package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Optimise my day (holiday plan M9 item 5, docs/plans/designs/M9a-now-next-map-optimise.md §4; iOS UtilitiesDayOptimise.swift):
// the order of a day's untimed plans that takes the least travel, within the positions they already hold. Pure: a day's plans
// in DayOrder and a matrix of travel times in; the new order and the time saved out. Also the straight-line estimate that
// fills a matrix's gaps and the plan of which `eta` calls to make for the rest. Both platforms follow the design's Appendix A
// reference implementation and give the same answers on the shared vectors (ios/ClearlistTests/OptimiseVectors.json,
// DayOptimiseTest). Times are whole seconds, as Long; no floating point outside [TravelEstimate.meters].

/**
 * A plan of the day as the optimiser reads it (iOS `OptimisePlan`, UtilitiesDayOptimise.swift:20-30). [end] is the plan's end
 * (planEnd), the departure of the leg leaving it; [mode] is that leg's mode, `TravelMode.effective(travelModeToNext, default)`,
 * which moves with the plan.
 */
public data class OptimisePlan(
    val id: String,
    val point: TravelPoint?,
    val start: Long?,
    val end: Long?,
    val checked: Boolean,
    val crossedOut: Boolean,
    val mode: TravelMode,
)

/** A leg from one plan to another, by id; "from>to" in the vectors. */
public data class OptimisePair(
    val from: String,
    val to: String,
)

/** iOS `DayOptimise` (UtilitiesDayOptimise.swift:40-). */
public object DayOptimise {
    /** Up to this many movable plans, every order is tried. */
    public const val BRUTE_FORCE_LIMIT: Int = 8

    /** "Optimise Day" is offered for 2 to this many movable plans. */
    public const val MAX_MOVABLE: Int = 20

    /** A new order is worth applying when it saves at least this many seconds. */
    public const val MIN_SAVING: Long = 60

    /** 2-opt stops after this many improvements. */
    public const val MAX_PASSES: Int = 1000

    /** Untimed plans that have a place and are still to do: the ones that move. */
    public fun isMovable(plan: OptimisePlan): Boolean = plan.start == null && plan.point != null && !plan.checked && !plan.crossedOut

    /** The plans the walk stops at. Placeless and crossed-out plans are transparent: the walk goes past them. */
    public fun isWaypoint(plan: OptimisePlan): Boolean = plan.point != null && !plan.crossedOut

    /** 2 ≤ movable plans ≤ [MAX_MOVABLE]. */
    public fun isEligible(plans: List<OptimisePlan>): Boolean = plans.count(::isMovable) in 2..MAX_MOVABLE

    /**
     * §4.3: the pairs the cost can read, sorted by (from's index, to's index). For each two consecutive waypoints: slot → slot
     * needs every ordered pair of distinct movable plans, fixed → slot (fixed, m) and slot → fixed (m, fixed) for every movable
     * m, and fixed → fixed nothing.
     */
    public fun neededPairs(plans: List<OptimisePlan>): List<OptimisePair> {
        val walk = Walk(plans)
        val count = plans.size
        val needed = HashSet<Int>()
        for (index in 0 until walk.stops.size - 1) {
            val u = walk.stops[index]
            val v = walk.stops[index + 1]
            when {
                u is Stop.Slot && v is Stop.Slot ->
                    for (a in walk.movables) for (b in walk.movables) if (a != b) needed.add(a * count + b)
                u is Stop.Fixed && v is Stop.Slot -> for (m in walk.movables) needed.add(u.index * count + m)
                u is Stop.Slot && v is Stop.Fixed -> for (m in walk.movables) needed.add(m * count + v.index)
                else -> Unit
            }
        }
        return needed.sorted().map { OptimisePair(plans[it / count].id, plans[it % count].id) }
    }

    /**
     * The travel of the day with the movable plans in [assignment] (index i: the i-th movable position; value: the movable
     * plan's place in the current order). The sum of `matrix[a→b]` over consecutive waypoints where a or b is movable; the path
     * is open. A pair the matrix lacks counts 0.
     */
    public fun cost(
        plans: List<OptimisePlan>,
        assignment: List<Int>,
        matrix: Map<OptimisePair, Long>,
    ): Long {
        val walk = Walk(plans)
        return walk.cost(assignment.toIntArray(), walk.seconds(matrix))
    }

    /**
     * The legs [cost] adds up for [assignment], in day order: consecutive waypoints with a movable end. The matrix builder reads
     * them for its flags (§4.3: an order "uses estimates" when one of its legs is an estimate).
     */
    public fun legs(
        plans: List<OptimisePlan>,
        assignment: List<Int>,
    ): List<OptimisePair> {
        val walk = Walk(plans)
        val slots = assignment.toIntArray()
        return walk.legFrom.indices.map { leg ->
            OptimisePair(plans[walk.plan(walk.legFrom[leg], slots)].id, plans[walk.plan(walk.legTo[leg], slots)].id)
        }
    }

    public enum class Method(
        public val raw: String,
    ) {
        BRUTE_FORCE("bruteForce"),
        HEURISTIC("heuristic"),
    }

    /**
     * [order] is the whole day's ids in the new order, fixed plans in place; [before] and [after] the travel of the current
     * order and of the new one, and [saved] the difference (never negative), in seconds.
     */
    public data class Result(
        val order: List<String>,
        val assignment: List<Int>,
        val before: Long,
        val after: Long,
        val saved: Long,
        val method: Method,
    )

    /**
     * The order with the least travel. Up to [BRUTE_FORCE_LIMIT] movable plans, every order (a tie keeps the lexicographically
     * smallest assignment, so the current order); above, repeated nearest neighbour then best-improvement 2-opt. Precondition:
     * the matrix covers [neededPairs] (the matrix builder fills every gap with an estimate); if it doesn't, the current order is
     * kept.
     */
    public fun solve(
        plans: List<OptimisePlan>,
        matrix: Map<OptimisePair, Long>,
    ): Result {
        val walk = Walk(plans)
        val seconds = walk.seconds(matrix)
        val k = walk.movables.size
        val identity = IntArray(k) { it }
        val before = walk.cost(identity, seconds)
        var best = Best(identity, before)
        val method = if (k <= BRUTE_FORCE_LIMIT) Method.BRUTE_FORCE else Method.HEURISTIC
        if (neededPairs(plans).all { it in matrix }) {
            best =
                when (method) {
                    Method.BRUTE_FORCE -> bruteForce(walk, seconds, best)
                    Method.HEURISTIC -> twoOpt(walk, seconds, nearestNeighbour(walk, seconds, best))
                }
        }
        return Result(
            order = walk.arrange(best.assignment).map { plans[it].id },
            assignment = best.assignment.toList(),
            before = before,
            after = best.cost,
            saved = before - best.cost,
            method = method,
        )
    }

    public fun isWorthApplying(result: Result): Boolean = result.saved >= MIN_SAVING

    /** §4.4: `sortOrder` = the index in [order], for each plan whose value changes (by id). */
    public fun sortOrders(
        order: List<String>,
        current: Map<String, Int>,
    ): Map<String, Int> {
        val changed = LinkedHashMap<String, Int>()
        order.forEachIndexed { index, id -> if (current[id] != index) changed[id] = index }
        return changed
    }

    /**
     * §4.4: [items] (a stop's) with the plans on [day] in [order]: each takes its index there as its sort order, written only
     * where it changes, for `TripViewModel.write`. Times are untouched, so `DayOrder.normalize` leaves the day as it is.
     */
    public fun applyOrder(
        items: List<ListItem>,
        day: String,
        order: List<String>,
    ): List<ListItem> {
        val current = TripPlanEdits.plans(items).filter { it.dayDate == day }.associate { it.id.toString() to it.sortOrder }
        val changed = sortOrders(order, current)
        return items.map { item ->
            val sortOrder = changed[item.id.toString()]
            if (item.dayDate == day && sortOrder != null) item.copy(sortOrder = sortOrder) else item
        }
    }

    // Search

    private class Best(
        val assignment: IntArray,
        val cost: Long,
    )

    /**
     * Every permutation of 0 until k (Heap's algorithm); the lowest cost wins, and among equal costs the lexicographically
     * smallest permutation, so the enumeration order doesn't matter and a tie keeps the identity.
     */
    private fun bruteForce(
        walk: Walk,
        seconds: LongArray,
        start: Best,
    ): Best {
        var best = start
        val k = start.assignment.size
        val permutation = IntArray(k) { it }
        val counters = IntArray(k)

        fun consider() {
            val cost = walk.cost(permutation, seconds)
            if (cost < best.cost || (cost == best.cost && lexicographicallyLess(permutation, best.assignment))) {
                best = Best(permutation.copyOf(), cost)
            }
        }
        consider()
        var index = 1
        while (index < k) {
            if (counters[index] < index) {
                val other = if (index % 2 == 0) 0 else counters[index]
                permutation[other] = permutation[index].also { permutation[index] = permutation[other] }
                consider()
                counters[index] += 1
                index = 1
            } else {
                counters[index] = 0
                index += 1
            }
        }
        return best
    }

    private fun lexicographicallyLess(
        a: IntArray,
        b: IntArray,
    ): Boolean {
        for (index in a.indices) if (a[index] != b[index]) return a[index] < b[index]
        return false
    }

    /**
     * Repeated nearest neighbour: from each start s, each next slot takes the unused movable plan nearest the waypoint just
     * before it (ties to the smallest), and a strictly cheaper result replaces the best, so ties prefer the identity, then the
     * smaller s.
     */
    private fun nearestNeighbour(
        walk: Walk,
        seconds: LongArray,
        start: Best,
    ): Best {
        var best = start
        val k = walk.movables.size
        for (first in 0 until k) {
            val assignment = IntArray(k)
            assignment[0] = first
            val used = BooleanArray(k)
            used[first] = true
            for (slot in 1 until k) {
                // The waypoint just before the slot: the plan in the slot before when the two are adjacent among waypoints,
                // else the fixed plan between them (a slot ≥ 1 always has one or the other).
                val before = (walk.slotPredecessor[slot] as? Stop.Fixed)?.index ?: walk.movables[assignment[slot - 1]]
                var pick = -1
                var pickCost = Long.MAX_VALUE
                for (movable in 0 until k) {
                    if (used[movable]) continue
                    val cost = seconds[before * walk.count + walk.movables[movable]].takeIf { it != NONE } ?: 0L
                    if (cost < pickCost) {
                        pick = movable
                        pickCost = cost
                    }
                }
                assignment[slot] = pick
                used[pick] = true
            }
            val cost = walk.cost(assignment, seconds)
            if (cost < best.cost) best = Best(assignment, cost)
        }
        return best
    }

    /**
     * Best-improvement 2-opt: each pass costs every reversal of slots i..j in full (so asymmetric times are right) and applies
     * the first one with the largest gain > 0, so ties go to the smallest (i, j); it stops when nothing gains, or after
     * [MAX_PASSES].
     */
    private fun twoOpt(
        walk: Walk,
        seconds: LongArray,
        start: Best,
    ): Best {
        var best = start
        val k = start.assignment.size
        for (pass in 0 until MAX_PASSES) {
            var move: IntArray? = null
            var gain = 0L
            for (i in 0 until k - 1) {
                for (j in i + 1 until k) {
                    val candidate = best.assignment.copyOf()
                    candidate.reverse(i, j + 1)
                    val candidateGain = best.cost - walk.cost(candidate, seconds)
                    if (candidateGain > gain) {
                        gain = candidateGain
                        move = candidate
                    }
                }
            }
            if (move == null) break
            best = Best(move, best.cost - gain)
        }
        return best
    }

    /** A waypoint: a slot (the i-th movable position) or a fixed plan (its day index). */
    private sealed interface Stop {
        data class Slot(
            val slot: Int,
        ) : Stop

        data class Fixed(
            val index: Int,
        ) : Stop
    }

    /** No time in [Walk.seconds]. */
    private const val NONE = -1L

    /**
     * The day as the cost reads it: the movable plans, the waypoints in day order, and the legs with a movable end. Plans are
     * named by their index in the day.
     */
    private class Walk(
        plans: List<OptimisePlan>,
    ) {
        val ids: List<String> = plans.map { it.id }
        val count: Int = plans.size

        /** The day indices of the movable plans, in day order. */
        val movables: IntArray

        /** The waypoints in day order. */
        val stops: List<Stop>

        /**
         * Consecutive waypoints with at least one slot, as two ends: a fixed plan's day index, or −1 − slot for a slot. Legs
         * between two fixed plans are the same in every order.
         */
        val legFrom: IntArray
        val legTo: IntArray

        /** Per slot, the waypoint just before it: null for none, a [Stop.Slot] for the slot before, else that fixed plan. */
        val slotPredecessor: List<Stop?>

        init {
            val movable = ArrayList<Int>()
            val waypoints = ArrayList<Stop>()
            val predecessors = ArrayList<Stop?>()
            plans.forEachIndexed { index, plan ->
                if (!isWaypoint(plan)) return@forEachIndexed
                if (isMovable(plan)) {
                    predecessors.add(waypoints.lastOrNull())
                    waypoints.add(Stop.Slot(movable.size))
                    movable.add(index)
                } else {
                    waypoints.add(Stop.Fixed(index))
                }
            }
            movables = movable.toIntArray()
            stops = waypoints
            slotPredecessor = predecessors
            val legs = stops.zipWithNext().filter { (u, v) -> !(u is Stop.Fixed && v is Stop.Fixed) }
            legFrom = legs.map { end(it.first) }.toIntArray()
            legTo = legs.map { end(it.second) }.toIntArray()
        }

        /** The matrix by day index (`from * count + to`), for every pair of waypoints; [NONE] where it has no time. */
        fun seconds(matrix: Map<OptimisePair, Long>): LongArray {
            val seconds = LongArray(count * count) { NONE }
            val waypoints = stops.map { if (it is Stop.Slot) movables[it.slot] else (it as Stop.Fixed).index }
            for (a in waypoints) {
                for (b in waypoints) {
                    if (a != b) matrix[OptimisePair(ids[a], ids[b])]?.let { seconds[a * count + b] = it }
                }
            }
            return seconds
        }

        /** The day indices in the order [assignment] makes: movable plans into the movable indices, the rest in place. */
        fun arrange(assignment: IntArray): List<Int> {
            val order = MutableList(count) { it }
            assignment.forEachIndexed { slot, movable -> order[movables[slot]] = movables[movable] }
            return order
        }

        /** The legs' times with the movable plans in [assignment]; a leg without a time counts 0. */
        fun cost(
            assignment: IntArray,
            seconds: LongArray,
        ): Long {
            var total = 0L
            for (leg in legFrom.indices) {
                val time = seconds[plan(legFrom[leg], assignment) * count + plan(legTo[leg], assignment)]
                if (time != NONE) total += time
            }
            return total
        }

        /** The day index at a leg's end: a fixed plan's own, else the plan [assignment] puts in the slot. */
        fun plan(
            end: Int,
            assignment: IntArray,
        ): Int = if (end >= 0) end else movables[assignment[-1 - end]]

        private fun end(stop: Stop): Int =
            when (stop) {
                is Stop.Slot -> -1 - stop.slot
                is Stop.Fixed -> stop.index
            }
    }
}

/**
 * The travel time when nothing better is known (iOS `TravelEstimate`, UtilitiesTravelPoint.swift): the great-circle distance with
 * a detour factor and a speed per mode. Long integers after the distance.
 */
public object TravelEstimate {
    public const val EARTH_RADIUS: Double = 6_371_000.0

    /** The haversine distance in whole metres, floor(R·c + 0.5). */
    public fun meters(
        from: TravelPoint,
        to: TravelPoint,
    ): Long {
        val dLat = radians(to.lat - from.lat)
        val dLng = radians(to.lng - from.lng)
        val sinLat = sin(dLat / 2)
        val sinLng = sin(dLng / 2)
        val h = sinLat * sinLat + cos(radians(from.lat)) * cos(radians(to.lat)) * sinLng * sinLng
        return wholeMeters(EARTH_RADIUS * 2 * asin(min(1.0, sqrt(h))))
    }

    /** floor(x + 0.5): a half goes up. Never `Math.round` / `roundToLong`, so both platforms round the same doubles the same way. */
    internal fun wholeMeters(distance: Double): Long = floor(distance + 0.5).toLong()

    /** Walk: ×1.3 detour at 1.25 m/s. Drive: ×1.4 at 30 km/h, plus 2 min. Transit: ×1.3 at 15 km/h, plus 5 min. */
    public fun seconds(
        meters: Long,
        mode: TravelMode,
    ): Long =
        when (mode) {
            TravelMode.WALK -> (meters * 104 + 99) / 100
            TravelMode.DRIVE -> (meters * 168 + 999) / 1000 + 120
            TravelMode.TRANSIT -> (meters * 312 + 999) / 1000 + 300
        }

    public fun seconds(
        from: TravelPoint,
        to: TravelPoint,
        mode: TravelMode,
    ): Long = seconds(meters(from, to), mode)

    private fun radians(degrees: Double): Double = degrees * Math.PI / 180
}

/** Which `eta` calls to make for a matrix's missing pairs (iOS `MatrixPlan`, UtilitiesDayOptimise.swift; design §4.3). */
public object MatrixPlan {
    /** At most this many `eta` calls in one run. */
    public const val MAX_CALLS: Int = 12

    /** The Edge function's limit on destinations per call ([TravelBatcher.MAX_DESTINATIONS]). */
    public const val MAX_DESTINATIONS: Int = TravelBatcher.MAX_DESTINATIONS

    /** One `eta` call: from one plan to up to [MAX_DESTINATIONS] others, by id. Each origin has one mode and one departure. */
    public data class Batch(
        val origin: String,
        val to: List<String>,
    )

    /** The calls to [send], in order, and the rest, to [estimate]. */
    public data class Plan(
        val send: List<Batch>,
        val estimate: List<Batch>,
    )

    /**
     * The [missing] pairs as calls: grouped by origin, each origin's destinations nearest first (ties to the day order) in
     * chunks of [maxDestinations], every origin's first chunk (in day order) before any second chunk, and so on. The first
     * [maxCalls] chunks are sent; the rest are estimated. Pairs of plans that aren't in [plans] or have no place are left out.
     */
    public fun batches(
        plans: List<OptimisePlan>,
        missing: List<OptimisePair>,
        maxCalls: Int = MAX_CALLS,
        maxDestinations: Int = MAX_DESTINATIONS,
    ): Plan {
        val index = HashMap<String, Int>()
        plans.forEachIndexed { position, plan -> index[plan.id] = position }
        val destinations = HashMap<Int, MutableList<Int>>()
        for (pair in missing.distinct()) {
            val from = index[pair.from] ?: continue
            val to = index[pair.to] ?: continue
            if (plans[from].point == null || plans[to].point == null) continue
            destinations.getOrPut(from) { mutableListOf() }.add(to)
        }
        val size = maxOf(1, maxDestinations)
        val chunks = ArrayList<Chunk>()
        for ((origin, all) in destinations) {
            val from = plans[origin].point ?: continue
            val sorted =
                all
                    .mapNotNull { to -> plans[to].point?.let { TravelEstimate.meters(from, it) to to } }
                    .sortedWith(compareBy<Pair<Long, Int>>({ it.first }, { it.second }))
                    .map { it.second }
            sorted.chunked(size).forEachIndexed { chunk, to -> chunks.add(Chunk(chunk, origin, to)) }
        }
        chunks.sortWith(compareBy<Chunk>({ it.chunk }, { it.origin }))
        val batches = chunks.map { chunk -> Batch(plans[chunk.origin].id, chunk.to.map { plans[it].id }) }
        val cut = maxCalls.coerceIn(0, batches.size)
        return Plan(batches.subList(0, cut).toList(), batches.subList(cut, batches.size).toList())
    }

    private class Chunk(
        val chunk: Int,
        val origin: Int,
        val to: List<Int>,
    )
}
