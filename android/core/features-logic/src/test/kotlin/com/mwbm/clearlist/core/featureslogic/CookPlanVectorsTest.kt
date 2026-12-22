package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every case of iOS's ClearlistTests/CookPlanVectors.json, which iOS runs in `check-recipes.sh`, through `CookPlan`. */
class CookPlanVectorsTest {
    private val root = Json.parseToJsonElement(IosSources.read("ClearlistTests/CookPlanVectors.json")).jsonObject

    private fun cases(
        group: String,
        count: Int,
    ): List<JsonObject> {
        val cases = root.getValue(group).jsonArray.map { it.jsonObject }
        assertEquals(count, cases.size, group)
        return cases
    }

    private fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.contentOrNull

    private fun JsonObject.flag(key: String): Boolean = get(key)?.jsonPrimitive?.boolean ?: false

    private fun JsonObject.number(key: String): Long? = get(key)?.jsonPrimitive?.long

    private fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun input(c: JsonObject): CookPlan.Input {
        val generate = c.number("generate")
        val steps =
            if (generate != null) {
                (0 until generate).map { CookPlan.Step("s$it", 1, true) }
            } else {
                c.getValue("steps").jsonArray.map {
                    val s = it.jsonObject
                    CookPlan.Step(
                        s.text("id")!!,
                        s.getValue("minutes").jsonPrimitive.int,
                        s.flag("handsOn"),
                        s.strings("after"),
                        s.strings("equipment"),
                    )
                }
            }
        return CookPlan.Input(
            steps = steps,
            cooks = c.strings("cooks"),
            serveAt = c.number("serveAt")!! * 60,
            notBefore = c.number("notBefore")!! * 60,
            equipment = c.getValue("equipment").jsonObject.mapValues { it.value.jsonPrimitive.int },
        )
    }

    private fun describe(failure: CookPlan.Failure): List<String> =
        when (failure) {
            CookPlan.Failure.TooManySteps -> listOf("tooManySteps")
            CookPlan.Failure.TooManyCooks -> listOf("tooManyCooks")
            CookPlan.Failure.NoCooks -> listOf("noCooks")
            CookPlan.Failure.BadTime -> listOf("badTime")
            CookPlan.Failure.EmptyStepId -> listOf("emptyStepID")
            is CookPlan.Failure.DuplicateCook -> listOf("duplicateCook", failure.cook)
            is CookPlan.Failure.BadEquipmentCount -> listOf("badEquipmentCount", failure.equipment)
            is CookPlan.Failure.DuplicateStep -> listOf("duplicateStep", failure.step)
            is CookPlan.Failure.BadDuration -> listOf("badDuration", failure.step)
            is CookPlan.Failure.ImpossibleEquipment -> listOf("impossibleEquipment", failure.step, failure.equipment)
            is CookPlan.Failure.MissingDependency -> listOf("missingDependency", failure.step, failure.dependency)
            is CookPlan.Failure.Cycle -> listOf("cycle") + failure.steps
        }

    private fun check(c: JsonObject) {
        val name = c.text("case")
        val expect = c.getValue("expect").jsonObject
        val input = input(c)
        val outcome = CookPlan.plan(input)
        val error = expect.text("error")
        if (error != null) {
            val expected =
                listOfNotNull(error, expect.text("id"), expect.text("other")) +
                    (if ("ids" in expect) expect.strings("ids") else emptyList())
            assertEquals(expected, describe(assertIs<CookPlan.Outcome.Refused>(outcome, name).failure), name)
            return
        }
        val plan = assertIs<CookPlan.Outcome.Planned>(outcome, name).plan
        assertEquals(
            listOf("start", "finish", "lateBy").map { expect.number(it)!! * 60 },
            listOf(plan.start, plan.finish, plan.lateBy),
            name,
        )
        checkPlan(input, plan, name.orEmpty())
        val steps = expect["steps"]?.jsonObject ?: return
        assertEquals(steps.size, plan.steps.size, name)
        for (step in plan.steps) {
            val e = steps.getValue(step.id) as JsonArray
            val expected = Triple(e[0].jsonPrimitive.long * 60, e[1].jsonPrimitive.long * 60, e[2].jsonPrimitive.contentOrNull)
            assertEquals(expected, Triple(step.start, step.end, step.cook), "$name: ${step.id}")
        }
    }

    @Test
    fun plans() {
        cases("plans", 50).forEach(::check)
    }

    private fun event(e: JsonArray): CookPlan.Event {
        val kind = CookPlan.EventKind.valueOf(e[0].jsonPrimitive.content.uppercase())
        return CookPlan.Event(kind, e[1].jsonPrimitive.content, e[2].jsonPrimitive.long, e[3].jsonPrimitive.content)
    }

    @Test
    fun `the live state`() {
        val base = root.getValue("livePlan").jsonObject
        check(base)
        val input = input(base)
        val plan = assertIs<CookPlan.Outcome.Planned>(CookPlan.plan(input)).plan
        for (c in cases("live", 40)) {
            val name = c.text("case")
            val events = c.getValue("events").jsonArray.map { event(it.jsonArray) }
            val got = CookPlan.live(input, plan, events, c.number("now")!!)
            for ((id, value) in c.getValue("steps").jsonObject) {
                val e = value.jsonObject
                val expected =
                    CookPlan.StepState(
                        id = id,
                        status = CookPlan.Status.entries.first { it.id == e.text("status") },
                        endsAt = e.number("endsAt"),
                        remaining = e.number("remaining"),
                        by = e.text("by"),
                        doneAt = e.number("doneAt"),
                        overdue = e.flag("overdue"),
                        lateToStart = e.flag("late"),
                    )
                assertEquals(expected, got.steps.first { it.id == id }, "$name: $id")
            }
            for ((id, value) in c["cooks"]?.jsonObject ?: JsonObject(emptyMap())) {
                val cook = got.cooks.first { it.id == id }
                assertEquals(value.jsonArray.map { it.jsonPrimitive.contentOrNull }, listOf(cook.current, cook.next), "$name: $id")
            }
            if ("waiting" in c) assertEquals(c.strings("waiting"), got.readyWaiting, name)
        }
    }

    /** No schedule may break its own rules, whatever the graph. */
    private fun checkPlan(
        input: CookPlan.Input,
        plan: CookPlan.Plan,
        name: String,
    ) {
        val byId = plan.steps.associateBy { it.id }
        assertEquals(input.steps.map { it.id }, plan.steps.map { it.id }, name)
        assertTrue(plan.start >= input.notBefore && plan.finish == input.serveAt + plan.lateBy, "$name: window")
        if (plan.steps.isNotEmpty()) assertEquals(plan.start, plan.steps.minOf { it.start }, name)
        val pairs = input.steps.zip(plan.steps)
        for ((step, planned) in pairs) {
            assertEquals(step.minutes * 60L, planned.end - planned.start, "$name: ${step.id} was resized")
            assertTrue(planned.end <= plan.finish, "$name: ${step.id} ends after the finish")
            assertEquals(step.handsOn, planned.cook != null, "$name: ${step.id} cook")
            for (before in step.after) assertTrue(byId.getValue(before).end <= planned.start, "$name: ${step.id} before $before")
            val now = pairs.filter { it.second.start <= planned.start && it.second.end > planned.start }
            val cooks = now.mapNotNull { it.second.cook }
            assertEquals(cooks.size, cooks.toSet().size, "$name: a cook does two things")
            for ((equipment, count) in input.equipment) {
                val used = now.sumOf { pair -> pair.first.equipment.count { it == equipment } }
                assertTrue(used <= count, "$name: $equipment over-booked")
            }
        }
    }

    /** The same generated plans and events as iOS's `check-recipes.sh`. */
    @Test
    fun `generated plans keep their own rules`() {
        var seed = 2027uL

        fun random(below: Int): Int {
            seed = seed * 6_364_136_223_846_793_005uL + 1_442_695_040_888_963_407uL
            return ((seed shr 33) % below.toULong()).toInt()
        }
        for (run in 0 until 400) {
            val cooks = (0 until 1 + random(3)).map { "c$it" }
            val oven = 1 + random(2)
            val hob = 2 + random(3)
            val steps =
                (0 until 1 + random(14)).map { i ->
                    val needs =
                        listOf(emptyList(), emptyList(), listOf("oven"), listOf("hob"), listOf("hob", "hob"), listOf("oven", "hob"))
                    val equipment = needs[random(6)]
                    val after = (0 until i).filter { random(5) == 0 }.map { "s$it" }
                    val minutes = 1 + random(40)
                    CookPlan.Step("s$i", minutes, random(3) > 0, after, equipment)
                }
            val input =
                CookPlan.Input(steps, cooks, 60_000, if (run % 2 == 0) 0 else 59_000, mapOf("oven" to oven, "hob" to hob))
            val outcome = CookPlan.plan(input)
            val plan = assertIs<CookPlan.Outcome.Planned>(outcome, "run $run").plan
            checkPlan(input, plan, "run $run")
            assertEquals(outcome, CookPlan.plan(input))
            val events =
                (0 until random(20)).map {
                    val kind = CookPlan.EventKind.entries[random(5)]
                    val step = "s${random(steps.size)}"
                    val at = 57_000L + random(8) * 500
                    CookPlan.Event(kind, step, at, cooks[random(cooks.size)])
                }
            val live = CookPlan.live(input, plan, events, 61_000)
            assertEquals(live, CookPlan.live(input, plan, events.reversed() + events, 61_000), "run $run")
            for (state in live.steps.filter { it.status == CookPlan.Status.DONE }) {
                assertTrue(events.any { it.kind == CookPlan.EventKind.FINISHED && it.step == state.id }, "run $run")
            }
        }
    }
}
