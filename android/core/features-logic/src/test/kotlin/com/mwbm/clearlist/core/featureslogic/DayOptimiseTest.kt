package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** OptimiseVectors.json ([OptimiseVectors.JSON]), read as iOS's `OptimiseVectors` (DayOptimiseTests.swift) decodes it. */
private object OptimiseVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(OptimiseVectors.JSON).jsonObject }

    fun rows(key: String): List<JsonObject> = root.getValue(key).jsonArray.map { it.jsonObject }
}

private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

private fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.long

private fun JsonObject.optionalNumber(key: String): Long? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long

private fun JsonObject.flag(key: String): Boolean = getValue(key).jsonPrimitive.boolean

private fun JsonObject.texts(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

private fun JsonObject.counts(key: String): Map<String, Long> = getValue(key).jsonObject.mapValues { it.value.jsonPrimitive.long }

/** Where every plan with `"place": true` stands; the vectors give the times explicitly. */
private val HOME = TravelPoint(51.5, -0.1)

private fun plan(
    id: String,
    place: Boolean = true,
    start: Long? = null,
    checked: Boolean = false,
    crossedOut: Boolean = false,
): OptimisePlan = OptimisePlan(id, if (place) HOME else null, start, null, checked, crossedOut, TravelMode.WALK)

private fun plans(rows: JsonElement): List<OptimisePlan> =
    rows.jsonArray.map {
        val row = it.jsonObject
        plan(row.text("id"), row.flag("place"), row.optionalNumber("start"), row.flag("checked"), row.flag("crossedOut"))
    }

private fun key(pair: OptimisePair): String = "${pair.from}>${pair.to}"

private fun pair(key: String): OptimisePair = key.split(">").let { OptimisePair(it[0], it[1]) }

private fun matrix(rows: Map<String, Long>): Map<OptimisePair, Long> = rows.entries.associate { pair(it.key) to it.value }

// The generator (§4.7)

/** The property tests' generator, written identically in iOS's DayOptimiseTests: state = state × 1664525 + 1013904223 mod 2³². */
private class Lcg(
    private var state: Int,
) {
    /** The next state, read as unsigned. */
    fun next(): Long {
        state = state * 1_664_525 + 1_013_904_223
        return state.toLong() and 0xFFFF_FFFFL
    }
}

private class Instance(
    val k: Int,
    val plans: List<OptimisePlan>,
    val matrix: Map<OptimisePair, Long>,
)

/**
 * k = minK + rnd() % (maxK − minK + 1); F0 (timed) on an odd draw; m0…m(k−1); F1 (timed) on an odd draw; x (no place) on an
 * odd draw, at rnd() % (count + 1); then each needed pair, in order, 60 + rnd() % 3541 seconds.
 */
private fun instance(
    minK: Int,
    maxK: Int,
    seed: Long,
): Instance {
    val rnd = Lcg(seed.toInt())
    val k = minK + (rnd.next() % (maxK - minK + 1)).toInt()
    val day = mutableListOf<OptimisePlan>()
    if (rnd.next() % 2 == 1L) day.add(plan("F0", start = 1000))
    for (index in 0 until k) day.add(plan("m$index"))
    if (rnd.next() % 2 == 1L) day.add(plan("F1", start = 2000))
    if (rnd.next() % 2 == 1L) day.add((rnd.next() % (day.size + 1)).toInt(), plan("x", place = false))
    val times = LinkedHashMap<OptimisePair, Long>()
    for (pair in DayOptimise.neededPairs(day)) times[pair] = 60 + rnd.next() % 3541
    return Instance(k, day, times)
}

private class Solved(
    val seed: Long,
    val instance: Instance,
    val result: DayOptimise.Result,
)

private object Generated {
    val small: List<Solved> by lazy { (1L..200L).map { solved(2, 8, it) } }
    val large: List<Solved> by lazy { (1L..50L).map { solved(9, 16, it) } }
    val all: List<Solved> get() = small + large

    fun solved(
        minK: Int,
        maxK: Int,
        seed: Long,
    ): Solved {
        val day = instance(minK, maxK, seed)
        return Solved(seed, day, DayOptimise.solve(day.plans, day.matrix))
    }
}

/**
 * The cost and the brute-force search written again from the definition (§4.1, §4.2), not from the optimiser: the day arranged,
 * its waypoints kept, each leg with a movable end added; every permutation in lexicographic order.
 */
private class Independent(
    private val plans: List<OptimisePlan>,
    matrix: Map<OptimisePair, Long>,
) {
    private val isMovable = plans.map { it.start == null && it.point != null && !it.checked && !it.crossedOut }
    private val isWaypoint = plans.map { it.point != null && !it.crossedOut }
    private val movable = plans.indices.filter { isMovable[it] }.toIntArray()
    private val seconds = plans.map { a -> LongArray(plans.size) { b -> matrix[OptimisePair(a.id, plans[b].id)] ?: -1_000_000L } }

    fun cost(assignment: List<Int>): Long = cost(assignment.toIntArray())

    private fun cost(assignment: IntArray): Long {
        val day = IntArray(plans.size) { it }
        movable.forEachIndexed { slot, index -> day[index] = movable[assignment[slot]] }
        var total = 0L
        var previous = -1
        for (plan in day) {
            if (!isWaypoint[plan]) continue
            if (previous >= 0 && (isMovable[previous] || isMovable[plan])) total += seconds[previous][plan]
            previous = plan
        }
        return total
    }

    /**
     * The cheapest assignment, the lexicographically smallest among equals: the first found, as each position takes the
     * smallest unused value first.
     */
    fun search(): Pair<Long, List<Int>> {
        val k = movable.size
        val prefix = IntArray(k)
        val used = BooleanArray(k)
        var bestCost = Long.MAX_VALUE
        var best = IntArray(0)

        fun walk(depth: Int) {
            if (depth == k) {
                val total = cost(prefix)
                if (total < bestCost) {
                    bestCost = total
                    best = prefix.copyOf()
                }
                return
            }
            for (next in 0 until k) {
                if (used[next]) continue
                used[next] = true
                prefix[depth] = next
                walk(depth + 1)
                used[next] = false
            }
        }
        walk(0)
        return bestCost to best.toList()
    }
}

/**
 * Ports of iOS DayOptimiseTests (ClearlistTests/DayOptimiseTests.swift; design §5.3), under the same names, against the same
 * vectors (OptimiseVectors.json) and the same generated days. They run on ART through `:compat:device` too.
 */
class DayOptimiseTest {
    // Vectors

    /** iOS DayOptimiseTests.estimatesFollowTheVectors. */
    @Test
    fun `estimates follow the vectors`() {
        val rows = OptimiseVectorFile.rows("estimate")
        assertEquals(5, rows.size)
        for (row in rows) {
            val name = row.text("name")
            val from = row.getValue("from").jsonArray.let { TravelPoint(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
            val to = row.getValue("to").jsonArray.let { TravelPoint(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
            val meters = TravelEstimate.meters(from, to)
            assertEquals(row.number("meters"), meters, name)
            assertEquals(row.number("walk"), TravelEstimate.seconds(meters, TravelMode.WALK), name)
            assertEquals(row.number("drive"), TravelEstimate.seconds(meters, TravelMode.DRIVE), name)
            assertEquals(row.number("transit"), TravelEstimate.seconds(meters, TravelMode.TRANSIT), name)
            assertEquals(row.number("drive"), TravelEstimate.seconds(from, to, TravelMode.DRIVE), name)
        }
        val halves = OptimiseVectorFile.root.getValue("halves").jsonArray
        assertTrue(halves.isNotEmpty())
        for (row in halves) {
            val (distance, whole) = row.jsonArray.map { it.jsonPrimitive.double }
            assertEquals(whole.toLong(), TravelEstimate.wholeMeters(distance), "$distance")
        }
    }

    /** iOS DayOptimiseTests.neededPairsFollowTheVectors. */
    @Test
    fun `needed pairs follow the vectors`() {
        val rows = OptimiseVectorFile.rows("needed")
        assertEquals(6, rows.size)
        for (row in rows) {
            assertEquals(row.texts("pairs"), DayOptimise.neededPairs(plans(row.getValue("plans"))).map(::key), row.text("name"))
        }
    }

    /** iOS DayOptimiseTests.solveFollowsTheVectors. */
    @Test
    fun `solve follows the vectors`() {
        val rows = OptimiseVectorFile.rows("solve")
        assertEquals(14, rows.size)
        for (row in rows) {
            val name = row.text("name")
            val day = plans(row.getValue("plans"))
            val times = row.counts("matrix")
            assertEquals(times.keys.sorted(), DayOptimise.neededPairs(day).map(::key).sorted(), "$name: the matrix is the needed pairs")
            val result = DayOptimise.solve(day, matrix(times))
            assertEquals(row.texts("order"), result.order, name)
            assertEquals(row.getValue("assignment").jsonArray.map { it.jsonPrimitive.int }, result.assignment, name)
            assertEquals(row.number("before"), result.before, name)
            assertEquals(row.number("after"), result.after, name)
            assertEquals(row.number("saved"), result.saved, name)
            assertEquals(row.text("method"), result.method.raw, name)
            assertEquals(row.flag("worthApplying"), DayOptimise.isWorthApplying(result), name)
            assertEquals(row.number("after"), DayOptimise.cost(day, result.assignment, matrix(times)), name)
        }
    }

    /** iOS DayOptimiseTests.fetchPlanFollowsTheVectors. */
    @Test
    fun `fetch plan follows the vectors`() {
        val rows = OptimiseVectorFile.rows("fetchPlan")
        assertEquals(3, rows.size)
        for (row in rows) {
            val name = row.text("name")
            val day =
                row.getValue("plans").jsonArray.map {
                    val plan = it.jsonObject
                    val point =
                        plan["point"]?.takeUnless { p -> p is JsonNull }?.jsonArray?.let { p ->
                            TravelPoint(p[0].jsonPrimitive.double, p[1].jsonPrimitive.double)
                        }
                    OptimisePlan(
                        plan.text("id"),
                        point,
                        plan.optionalNumber("start"),
                        null,
                        plan.flag("checked"),
                        plan.flag("crossedOut"),
                        TravelMode.WALK,
                    )
                }
            val cached = row.texts("cached").toSet()
            val missing = DayOptimise.neededPairs(day).filter { key(it) !in cached }
            val maxCalls = row.optionalNumber("maxCalls")?.toInt()
            val maxDestinations = row.optionalNumber("maxDestinations")?.toInt()
            // Rows without limits use the defaults, so the constants are checked too.
            val plan =
                if (maxCalls != null && maxDestinations != null) {
                    MatrixPlan.batches(day, missing, maxCalls, maxDestinations)
                } else {
                    MatrixPlan.batches(day, missing)
                }
            assertEquals(rows(row, "send"), plan.send, name)
            assertEquals(rows(row, "estimate"), plan.estimate, name)
            // The order of the missing pairs doesn't matter, nor does a pair given twice.
            val shuffled =
                MatrixPlan.batches(
                    day,
                    (missing + missing).reversed(),
                    maxCalls ?: MatrixPlan.MAX_CALLS,
                    maxDestinations ?: MatrixPlan.MAX_DESTINATIONS,
                )
            assertEquals(plan, shuffled, name)
        }
    }

    private fun rows(
        row: JsonObject,
        key: String,
    ): List<MatrixPlan.Batch> =
        row.getValue(key).jsonArray.map {
            it.jsonObject.let { b ->
                MatrixPlan.Batch(b.text("origin"), b.texts("to"))
            }
        }

    /** iOS DayOptimiseTests.lcgFollowsTheVectors. */
    @Test
    fun `lcg follows the vectors`() {
        val lcg = OptimiseVectorFile.root.getValue("lcg").jsonObject
        val values = lcg.getValue("values").jsonArray.map { it.jsonPrimitive.long }
        val rnd = Lcg(lcg.number("seed").toInt())
        assertEquals(values, values.map { rnd.next() })
    }

    /** iOS DayOptimiseTests.generatedInstancesMatchTheCheckValues. */
    @Test
    fun `generated instances match the check values`() {
        val rows = OptimiseVectorFile.rows("generated")
        assertEquals(8, rows.size)
        for (row in rows) {
            val seed = row.number("seed")
            val day = instance(row.number("minK").toInt(), row.number("maxK").toInt(), seed)
            assertEquals(row.number("k").toInt(), day.k, "seed $seed")
            assertEquals(row.texts("plans"), day.plans.map { it.id }, "seed $seed")
            val result = DayOptimise.solve(day.plans, day.matrix)
            assertEquals(row.number("before"), result.before, "seed $seed")
            assertEquals(row.number("after"), result.after, "seed $seed")
            assertEquals(row.texts("order"), result.order, "seed $seed")
            assertEquals(row.text("method"), result.method.raw, "seed $seed")
        }
    }

    /** iOS DayOptimiseTests.sortOrdersFollowTheVectors. */
    @Test
    fun `sort orders follow the vectors`() {
        val rows = OptimiseVectorFile.rows("sortOrders")
        assertEquals(4, rows.size)
        for (row in rows) {
            val current = row.counts("current").mapValues { it.value.toInt() }
            val expected = row.counts("expect").mapValues { it.value.toInt() }
            assertEquals(expected, DayOptimise.sortOrders(row.texts("order"), current), row.text("name"))
        }
    }

    /** Android only: `TripViewModel.applyOptimised` writes the new order through `write(stop, before, after)` (§4.4). */
    @Test
    fun `apply order writes only the day's changed sort orders`() {
        fun item(
            short: String,
            day: String?,
            sortOrder: Int,
        ) = ListItem(id = UUID.fromString("00000000-0000-4000-8000-00000000000$short"), name = short, sortOrder = sortOrder, dayDate = day)
        val items =
            listOf(
                item("1", "2026-11-20", 0),
                item("2", "2026-11-20", 1),
                item("3", "2026-11-20", 2),
                item("4", "2026-11-21", 1),
                item("5", null, 2),
            )
        val order = listOf(items[2], items[1], items[0]).map { it.id.toString() }
        val after = DayOptimise.applyOrder(items, "2026-11-20", order)
        assertEquals(listOf(2, 1, 0, 1, 2), after.map { it.sortOrder })
        assertEquals(items.map { it.copy(sortOrder = 0) }, after.map { it.copy(sortOrder = 0) })
        // Plans on other days keep their values even when an id in the order names them.
        assertEquals(items, DayOptimise.applyOrder(items, "2026-11-20", items.take(3).map { it.id.toString() } + items[3].id.toString()))
        assertEquals(items, DayOptimise.applyOrder(items, "2026-11-20", items.take(3).map { it.id.toString() }))
    }

    // Rules

    /** iOS DayOptimiseTests.eligibleNeedsTwoToTwentyMovablePlans. */
    @Test
    fun `eligible needs two to twenty movable plans`() {
        val fixed =
            listOf(
                plan("timed", start = 1000),
                plan("done", checked = true),
                plan("crossed", crossedOut = true),
                plan("placeless", place = false),
            )

        fun day(movable: Int) = fixed + (0 until movable).map { plan("m$it") }
        assertFalse(DayOptimise.isEligible(day(1)))
        assertTrue(DayOptimise.isEligible(day(2)))
        assertTrue(DayOptimise.isEligible(day(20)))
        assertFalse(DayOptimise.isEligible(day(21)))
        assertTrue(fixed.none(DayOptimise::isMovable))
        assertTrue(DayOptimise.isWaypoint(plan("done", checked = true)) && DayOptimise.isWaypoint(plan("timed", start = 1000)))
        assertFalse(DayOptimise.isWaypoint(plan("crossed", crossedOut = true)) || DayOptimise.isWaypoint(plan("placeless", place = false)))
    }

    /** iOS DayOptimiseTests.costCountsOnlyLegsWithAMovableEnd. */
    @Test
    fun `cost counts only legs with a movable end`() {
        // A → B is the same in every order, so it isn't counted, even when the matrix has it.
        val day = listOf(plan("A", start = 1000), plan("B", start = 2000), plan("u1"), plan("u2"))
        val times = matrix(mapOf("A>B" to 5000L, "B>u1" to 100L, "B>u2" to 200L, "u1>u2" to 30L, "u2>u1" to 40L))
        assertEquals(130L, DayOptimise.cost(day, listOf(0, 1), times))
        assertEquals(240L, DayOptimise.cost(day, listOf(1, 0), times))
        val result = DayOptimise.solve(day, times)
        assertEquals(Triple(130L, 130L, listOf("A", "B", "u1", "u2")), Triple(result.before, result.after, result.order))
    }

    /** iOS DayOptimiseTests.legsAreWhatTheCostAddsUp. */
    @Test
    fun `legs are what the cost adds up`() {
        for (row in OptimiseVectorFile.rows("solve")) {
            val name = row.text("name")
            val day = plans(row.getValue("plans"))
            val times = matrix(row.counts("matrix"))
            val needed = DayOptimise.neededPairs(day).toSet()
            val k = day.count(DayOptimise::isMovable)
            val assignment = row.getValue("assignment").jsonArray.map { it.jsonPrimitive.int }
            assertEquals(k, assignment.size, name)
            for ((order, total) in listOf((0 until k).toList() to row.number("before"), assignment to row.number("after"))) {
                val legs = DayOptimise.legs(day, order)
                assertTrue(legs.all { it in needed }, name)
                assertEquals(total, legs.sumOf { times.getValue(it) }, name)
            }
        }
        // A → B is left out; a placeless plan is walked past.
        val day = listOf(plan("A", start = 1000), plan("B", start = 2000), plan("u1"), plan("x", place = false), plan("u2"))
        assertEquals(listOf("B>u2", "u2>u1"), DayOptimise.legs(day, listOf(1, 0)).map(::key))
    }

    /** iOS DayOptimiseTests.aMatrixMissingAPairKeepsTheCurrentOrder. */
    @Test
    fun `a matrix missing a pair keeps the current order`() {
        // Without A > u2 the swap would look free; the optimiser keeps the order instead.
        val day = listOf(plan("A", start = 1000), plan("u1"), plan("u2"), plan("B", start = 2000))
        val times = matrix(mapOf("A>u1" to 900L, "u1>u2" to 600L, "u2>u1" to 600L, "u1>B" to 300L, "u2>B" to 900L))
        val result = DayOptimise.solve(day, times)
        assertEquals(listOf("A", "u1", "u2", "B"), result.order)
        assertEquals(listOf(0, 1), result.assignment)
        assertEquals(0L, result.saved)
    }

    // Properties (§5.3)

    /** iOS DayOptimiseTests.resultIsAPermutationOfTheMovablePlans. */
    @Test
    fun `result is a permutation of the movable plans`() {
        for (solved in Generated.all) {
            val day = solved.instance.plans
            val result = solved.result
            val movable = day.indices.filter { DayOptimise.isMovable(day[it]) }
            assertEquals(solved.instance.k, movable.size)
            assertEquals((0 until solved.instance.k).toList(), result.assignment.sorted(), "seed ${solved.seed}")
            assertEquals(day.map { it.id }.sorted(), result.order.sorted(), "seed ${solved.seed}")
            movable.forEachIndexed { slot, index ->
                assertEquals(day[movable[result.assignment[slot]]].id, result.order[index], "seed ${solved.seed}")
            }
        }
    }

    /** iOS DayOptimiseTests.fixedPlansNeverMove. */
    @Test
    fun `fixed plans never move`() {
        for (solved in Generated.all) {
            solved.instance.plans.forEachIndexed { index, plan ->
                if (plan.start != null ||
                    plan.point == null
                ) {
                    assertEquals(plan.id, solved.result.order[index], "seed ${solved.seed}: ${plan.id}")
                }
            }
        }
    }

    /** iOS DayOptimiseTests.neverWorseThanTheCurrentOrder. */
    @Test
    fun `never worse than the current order`() {
        for (solved in Generated.all) {
            val check = Independent(solved.instance.plans, solved.instance.matrix)
            val result = solved.result
            assertTrue(result.after <= result.before, "seed ${solved.seed}")
            assertEquals(result.before, check.cost((0 until solved.instance.k).toList()), "seed ${solved.seed}")
            assertEquals(result.after, check.cost(result.assignment), "seed ${solved.seed}")
            assertEquals(result.after, DayOptimise.cost(solved.instance.plans, result.assignment, solved.instance.matrix))
        }
    }

    /** iOS DayOptimiseTests.savedIsBeforeMinusAfter. */
    @Test
    fun `saved is before minus after`() {
        for (solved in Generated.all) {
            val result = solved.result
            assertTrue(result.saved == result.before - result.after && result.saved >= 0, "seed ${solved.seed}")
            assertEquals(result.saved >= 60, DayOptimise.isWorthApplying(result), "seed ${solved.seed}")
            val method = if (solved.instance.k <= 8) DayOptimise.Method.BRUTE_FORCE else DayOptimise.Method.HEURISTIC
            assertEquals(method, result.method, "seed ${solved.seed}")
        }
    }

    /** iOS DayOptimiseTests.bruteForceMatchesAnIndependentSearch. */
    @Test
    fun `brute force matches an independent search`() {
        for (solved in Generated.small) {
            val (cost, assignment) = Independent(solved.instance.plans, solved.instance.matrix).search()
            assertEquals(cost, solved.result.after, "seed ${solved.seed}")
            assertEquals(assignment, solved.result.assignment, "seed ${solved.seed}")
            // Times of 60, 120 or 180 s make many orders tie: the smallest assignment of the cheapest wins.
            val coarse = solved.instance.matrix.mapValues { 60 + 60 * (it.value % 3) }
            val tied = Independent(solved.instance.plans, coarse).search()
            val result = DayOptimise.solve(solved.instance.plans, coarse)
            assertEquals(tied, result.after to result.assignment, "seed ${solved.seed}, coarse")
        }
    }

    /** iOS DayOptimiseTests.heuristicIsTwoOptLocallyOptimal. */
    @Test
    fun `heuristic is two opt locally optimal`() {
        for (solved in Generated.large) {
            val check = Independent(solved.instance.plans, solved.instance.matrix)
            val best = solved.result.assignment
            assertEquals(DayOptimise.Method.HEURISTIC, solved.result.method)
            for (i in 0 until best.size - 1) {
                for (j in i + 1 until best.size) {
                    val candidate = best.subList(0, i) + best.subList(i, j + 1).reversed() + best.subList(j + 1, best.size)
                    assertTrue(check.cost(candidate) >= solved.result.after, "seed ${solved.seed}: reversing $i..$j")
                }
            }
        }
    }

    /** iOS DayOptimiseTests.aTieKeepsTheCurrentOrder. */
    @Test
    fun `a tie keeps the current order`() {
        for (k in 2..12) {
            for ((first, last) in listOf(false to false, true to false, true to true)) {
                val day = (0 until k).map { plan("m$it") }.toMutableList()
                if (first) day.add(0, plan("F0", start = 1000))
                if (last) day.add(plan("F1", start = 2000))
                val times = DayOptimise.neededPairs(day).associateWith { 600L }
                val result = DayOptimise.solve(day, times)
                assertEquals((0 until k).toList(), result.assignment, "k $k")
                assertEquals(day.map { it.id }, result.order, "k $k")
                assertEquals(0L, result.saved, "k $k")
            }
        }
    }

    /** iOS DayOptimiseTests.sameInputSameOutput. */
    @Test
    fun `same input same output`() {
        for (solved in Generated.all) {
            val day = solved.instance.plans
            assertEquals(solved.result, DayOptimise.solve(day, solved.instance.matrix), "seed ${solved.seed}")
            val reversed = LinkedHashMap<OptimisePair, Long>()
            for (pair in DayOptimise.neededPairs(day).reversed()) reversed[pair] = solved.instance.matrix.getValue(pair)
            assertEquals(solved.result, DayOptimise.solve(day, reversed), "seed ${solved.seed}, reversed")
        }
    }

    /** iOS DayOptimiseTests.renamingPlansKeepsPositions. */
    @Test
    fun `renaming plans keeps positions`() {
        for (solved in Generated.all) {
            // New ids sort the other way round, so nothing may break a tie by id.
            val names =
                solved.instance.plans
                    .withIndex()
                    .associate { (index, plan) -> plan.id to "plan-${99 - index}" }
            val day = solved.instance.plans.map { it.copy(id = names.getValue(it.id)) }
            val times =
                solved.instance.matrix.entries.associate {
                    OptimisePair(names.getValue(it.key.from), names.getValue(it.key.to)) to
                        it.value
                }
            val result = DayOptimise.solve(day, times)
            assertEquals(solved.result.assignment, result.assignment, "seed ${solved.seed}")
            assertEquals(solved.result.order.map(names::getValue), result.order, "seed ${solved.seed}")
            assertEquals(solved.result.before to solved.result.after, result.before to result.after, "seed ${solved.seed}")
        }
    }
}
