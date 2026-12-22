package com.mwbm.clearlist.core.featureslogic

/**
 * ClearList V2 Phase 6 (docs/clearlist-v2/BRIEF.md §2.7, journey C): the preparation schedule worked back from the serving
 * time, and where a cooking session stands given what people have tapped. Times are seconds since 1970 as integers, handed
 * in by the caller: nothing here reads a clock. A timer is the moment it ends; a step is done only when a person says so.
 * A port of iOS `CookPlan` (UtilitiesCookPlan.swift); the shared vectors are iOS's ClearlistTests/CookPlanVectors.json
 * (CookPlanVectorsTest).
 */
public object CookPlan {
    public const val MAX_STEPS: Int = 200
    public const val MAX_COOKS: Int = 20
    public const val MAX_EQUIPMENT: Int = 100

    /** A week. */
    public const val MAX_MINUTES: Int = 10_080
    public const val MAX_TIME: Long = 100_000_000_000L

    /**
     * [handsOn] false is a waiting step (baking, resting) that needs no cook. [equipment] has one entry per unit held for
     * the whole step: ["oven"], or ["hob", "hob"].
     */
    public data class Step(
        public val id: String,
        public val minutes: Int,
        public val handsOn: Boolean,
        public val after: List<String> = emptyList(),
        public val equipment: List<String> = emptyList(),
        public val dish: String = "",
    )

    /** [notBefore] is the earliest anyone can start, usually now. */
    public data class Input(
        public val steps: List<Step>,
        public val cooks: List<String>,
        public val serveAt: Long,
        public val notBefore: Long,
        public val equipment: Map<String, Int> = emptyMap(),
    )

    public sealed interface Failure {
        public data object TooManySteps : Failure

        public data object TooManyCooks : Failure

        public data object NoCooks : Failure

        public data object BadTime : Failure

        public data class DuplicateCook(
            public val cook: String,
        ) : Failure

        public data class BadEquipmentCount(
            public val equipment: String,
        ) : Failure

        public data object EmptyStepId : Failure

        public data class DuplicateStep(
            public val step: String,
        ) : Failure

        public data class BadDuration(
            public val step: String,
        ) : Failure

        /** No such equipment, or the step needs more than there is. */
        public data class ImpossibleEquipment(
            public val step: String,
            public val equipment: String,
        ) : Failure

        public data class MissingDependency(
            public val step: String,
            public val dependency: String,
        ) : Failure

        /** The steps that wait on each other, in the order given. */
        public data class Cycle(
            public val steps: List<String>,
        ) : Failure
    }

    /** [cook] is a suggestion; null for a waiting step. */
    public data class Planned(
        public val id: String,
        public val start: Long,
        public val end: Long,
        public val cook: String?,
    )

    /**
     * [steps] are in the order the steps were given. [lateBy] is the seconds past the serving time, 0 when it can be met;
     * durations are never shortened to meet it.
     */
    public data class Plan(
        public val steps: List<Planned>,
        public val start: Long,
        public val finish: Long,
        public val lateBy: Long,
    )

    public sealed interface Outcome {
        public data class Planned(
            public val plan: Plan,
        ) : Outcome

        public data class Refused(
            public val failure: Failure,
        ) : Outcome
    }

    // Scheduling

    public fun validate(input: Input): Failure? {
        if (input.steps.size > MAX_STEPS) return Failure.TooManySteps
        if (input.cooks.size > MAX_COOKS) return Failure.TooManyCooks
        if (listOf(input.serveAt, input.notBefore).any { it < -MAX_TIME || it > MAX_TIME }) return Failure.BadTime
        val cooks = mutableSetOf<String>()
        for (cook in input.cooks) if (!cooks.add(cook)) return Failure.DuplicateCook(cook)
        for (name in input.equipment.keys.sortedWith(codePointOrder)) {
            if (input.equipment.getValue(name) !in 0..MAX_EQUIPMENT) return Failure.BadEquipmentCount(name)
        }
        val ids = mutableSetOf<String>()
        for (step in input.steps) {
            if (step.id.isEmpty()) return Failure.EmptyStepId
            if (!ids.add(step.id)) return Failure.DuplicateStep(step.id)
            if (step.minutes !in 1..MAX_MINUTES) return Failure.BadDuration(step.id)
            val needed = mutableMapOf<String, Int>()
            for (name in step.equipment) {
                val units = (needed[name] ?: 0) + 1
                needed[name] = units
                if (units > (input.equipment[name] ?: 0)) return Failure.ImpossibleEquipment(step.id, name)
            }
            if (step.handsOn && input.cooks.isEmpty()) return Failure.NoCooks
        }
        for (step in input.steps) {
            for (dependency in step.after) {
                if (dependency !in ids) return Failure.MissingDependency(step.id, dependency)
            }
        }
        // Peel off steps with nothing left before them, then nothing left after them; what remains is in a cycle.
        val left = ids.toMutableSet()
        var changed = true
        while (changed) {
            changed = false
            for (step in input.steps) {
                if (step.id !in left) continue
                val before = step.after.any { it in left }
                val followed = input.steps.any { it.id in left && step.id in it.after }
                if (!before || !followed) {
                    left.remove(step.id)
                    changed = true
                }
            }
        }
        if (left.isNotEmpty()) return Failure.Cycle(input.steps.map { it.id }.filter { it in left })
        return null
    }

    /**
     * The schedule that ends at the serving time, each step as late as it can be. A cook does one hands-on step at a time and
     * equipment is never over-booked. When that can't start by `notBefore`, the plan starts there instead and says how late it
     * finishes. A good order found by rule, not proof of the shortest one possible.
     */
    public fun plan(input: Input): Outcome {
        validate(input)?.let { return Outcome.Refused(it) }
        val index = input.steps.withIndex().associate { (i, step) -> step.id to i }
        val before =
            input.steps.map { step ->
                step.after
                    .mapNotNull { index[it] }
                    .distinct()
                    .sorted()
            }
        val after = List(input.steps.size) { mutableListOf<Int>() }
        before.forEachIndexed { i, list -> list.forEach { after[it].add(i) } }
        // Backwards from the end first; the forwards order is used only when it is strictly shorter.
        var best = schedule(input, waitsFor = after, then = before)
        var mirrored = true
        val forwards = schedule(input, waitsFor = before, then = after)
        if (forwards.length < best.length) {
            best = forwards
            mirrored = false
        }
        val length = best.length
        val late = maxOf(0L, input.notBefore + length - input.serveAt)
        val finish = input.serveAt + late
        val start = finish - length
        val planned =
            input.steps.mapIndexed { i, step ->
                val from = best.from[i]
                val duration = step.minutes * 60L
                val begins = if (mirrored) finish - from - duration else start + from
                Planned(step.id, begins, begins + duration, best.cook[i]?.let { input.cooks[it] })
            }
        return Outcome.Planned(Plan(planned, start, finish, late))
    }

    /** [from] is the seconds from the end this run starts at. */
    private class Schedule(
        val from: LongArray,
        val cook: Array<Int?>,
        var length: Long,
    )

    /**
     * One pass along the graph from one end. [waitsFor] is what must be placed before a step, [then] what follows it. The
     * step with the longest chain still ahead of it goes first (ties: the order given), at the earliest time a cook and its
     * equipment are free.
     */
    private fun schedule(
        input: Input,
        waitsFor: List<List<Int>>,
        then: List<List<Int>>,
    ): Schedule {
        val n = input.steps.size
        val durations = LongArray(n) { input.steps[it].minutes * 60L }
        val chain = LongArray(n) { -1L }

        fun chainFrom(i: Int): Long {
            if (chain[i] < 0) chain[i] = durations[i] + (then[i].maxOfOrNull { chainFrom(it) } ?: 0L)
            return chain[i]
        }
        for (i in 0 until n) chainFrom(i)

        val result = Schedule(LongArray(n), arrayOfNulls(n), 0L)
        val placed = BooleanArray(n)
        val order = mutableListOf<Int>()
        val load = LongArray(input.cooks.size)
        repeat(n) {
            var pick = -1
            for (i in 0 until n) {
                if (placed[i] || !waitsFor[i].all { placed[it] }) continue
                if (pick < 0 || chain[i] > chain[pick]) pick = i
            }
            val step = input.steps[pick]
            val ready = waitsFor[pick].maxOfOrNull { result.from[it] + durations[it] } ?: 0L
            val ends = order.map { result.from[it] + durations[it] }.filter { it > ready }.sorted()
            val needed = step.equipment.groupingBy { it }.eachCount()
            // Always found: after the last end everything is free.
            for (time in listOf(ready) + ends) {
                val until = time + durations[pick]
                val overlapping = order.filter { result.from[it] < until && result.from[it] + durations[it] > time }
                var cook: Int? = null
                if (step.handsOn) {
                    val busy = overlapping.mapNotNull { result.cook[it] }.toSet()
                    // The least busy free cook, the earlier one on a tie.
                    for (c in input.cooks.indices) {
                        if (c !in busy && load[c] < (cook?.let { load[it] } ?: Long.MAX_VALUE)) cook = c
                    }
                    if (cook == null) continue
                }
                val moments = listOf(time) + overlapping.map { result.from[it] }.filter { it > time }
                val fits =
                    needed.all { (name, units) ->
                        moments.all { moment ->
                            var used = units
                            for (i in overlapping) {
                                if (result.from[i] <= moment && result.from[i] + durations[i] > moment) {
                                    used += input.steps[i].equipment.count { it == name }
                                }
                            }
                            used <= (input.equipment[name] ?: 0)
                        }
                    }
                if (!fits) continue
                result.from[pick] = time
                result.cook[pick] = cook
                cook?.let { load[it] += durations[pick] }
                result.length = maxOf(result.length, until)
                break
            }
            placed[pick] = true
            order.add(pick)
        }
        return result
    }

    // While cooking

    /** In the order events at the same second apply. */
    public enum class EventKind {
        STARTED,
        PAUSED,
        RESUMED,
        FINISHED,

        /**
         * Takes back "done": the step is what it was before, a running timer keeping its end. Stamped no earlier than the
         * `doneAt` it undoes, or it changes nothing.
         */
        REOPENED,
    }

    /** [by] is the cook who tapped. */
    public data class Event(
        public val kind: EventKind,
        public val step: String,
        public val at: Long,
        public val by: String,
    )

    public enum class Status(
        public val id: String,
    ) {
        /** Something before it isn't done. */
        BLOCKED("blocked"),
        READY("ready"),
        RUNNING("running"),
        PAUSED("paused"),
        DONE("done"),
    }

    /**
     * [endsAt] is the running timer's end; [remaining] the seconds left (stored while paused, worked out from [endsAt] while
     * running); [by] who started it, or who marked it done. [overdue]: running with its time up, so someone needs to look;
     * it is not done. [lateToStart]: ready, and the plan had it started by now.
     */
    public data class StepState(
        public val id: String,
        public val status: Status,
        public val endsAt: Long? = null,
        public val remaining: Long? = null,
        public val by: String? = null,
        public val doneAt: Long? = null,
        public val overdue: Boolean = false,
        public val lateToStart: Boolean = false,
    )

    /**
     * [current] is the hands-on step they started that isn't done, a running one before a paused one; [next] their next
     * suggested step that is ready.
     */
    public data class CookState(
        public val id: String,
        public val current: String?,
        public val next: String?,
    )

    /** [readyWaiting] are the ready waiting steps, which nobody is assigned, in planned order. */
    public data class Live(
        public val steps: List<StepState>,
        public val cooks: List<CookState>,
        public val readyWaiting: List<String>,
    )

    /**
     * The same answer for the same events in any order, with repeats: they are replayed by time, kind and cook. A second
     * start or finish changes nothing, so the first tap wins; a finish needs no start. Reopening a step that isn't done
     * changes nothing either.
     */
    public fun live(
        input: Input,
        plan: Plan,
        events: List<Event>,
        now: Long,
    ): Live {
        // A wrong clock can't overflow the subtraction.
        val time = now.coerceIn(-MAX_TIME, MAX_TIME)
        val sorted = events.sortedWith(compareBy<Event> { it.at }.thenBy { it.kind }.thenBy(codePointOrder) { it.by })
        val states = mutableMapOf<String, StepState>()
        val startedBy = mutableMapOf<String, String>()
        val beforeDone = mutableMapOf<String, StepState?>()
        // The first of a repeated id, as iOS reads it.
        val durations = input.steps.asReversed().associate { it.id to it.minutes * 60L }
        for (event in sorted) {
            val duration = durations[event.step] ?: continue
            if (event.at < -MAX_TIME || event.at > MAX_TIME) continue
            val state = states[event.step]
            val status = state?.status
            when {
                event.kind == EventKind.STARTED && state == null -> {
                    states[event.step] = StepState(event.step, Status.RUNNING, endsAt = event.at + duration, by = event.by)
                    startedBy[event.step] = event.by
                }
                event.kind == EventKind.PAUSED && status == Status.RUNNING -> {
                    val left = maxOf(0L, (state.endsAt ?: event.at) - event.at)
                    states[event.step] = StepState(event.step, Status.PAUSED, remaining = left, by = state.by)
                }
                event.kind == EventKind.RESUMED && status == Status.PAUSED -> {
                    val ends = event.at + (state.remaining ?: 0L)
                    states[event.step] = StepState(event.step, Status.RUNNING, endsAt = ends, by = state.by)
                }
                event.kind == EventKind.FINISHED && status != Status.DONE -> {
                    beforeDone[event.step] = state
                    states[event.step] = StepState(event.step, Status.DONE, by = event.by, doneAt = event.at)
                }
                event.kind == EventKind.REOPENED && status == Status.DONE -> {
                    val before = beforeDone[event.step]
                    if (before != null) states[event.step] = before else states.remove(event.step)
                }
            }
        }
        val planned = plan.steps.asReversed().associateBy { it.id }
        val steps =
            input.steps.map { step ->
                val state = states[step.id]
                if (state != null) {
                    val endsAt = state.endsAt
                    if (state.status == Status.RUNNING && endsAt != null) {
                        state.copy(remaining = maxOf(0L, endsAt - time), overdue = time >= endsAt)
                    } else {
                        state
                    }
                } else {
                    val ready = step.after.all { states[it]?.status == Status.DONE }
                    StepState(
                        step.id,
                        if (ready) Status.READY else Status.BLOCKED,
                        lateToStart = ready && time > (planned[step.id]?.start ?: time),
                    )
                }
            }
        // Planned order, then the order given (the sort is stable).
        val inOrder = input.steps.indices.sortedBy { planned[input.steps[it].id]?.start ?: 0L }
        val cooks =
            input.cooks.map { cook ->
                val mine = inOrder.filter { input.steps[it].handsOn && startedBy[input.steps[it].id] == cook }
                val current =
                    mine.firstOrNull { steps[it].status == Status.RUNNING } ?: mine.firstOrNull { steps[it].status == Status.PAUSED }
                val next = inOrder.firstOrNull { steps[it].status == Status.READY && planned[input.steps[it].id]?.cook == cook }
                CookState(cook, current?.let { input.steps[it].id }, next?.let { input.steps[it].id })
            }
        val waiting = inOrder.filter { !input.steps[it].handsOn && steps[it].status == Status.READY }.map { input.steps[it].id }
        return Live(steps, cooks, waiting)
    }
}
