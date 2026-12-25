package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.number
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** ios/ClearlistTests/CookTimerVectors.json, and two timers' alerts (iOS `CookTimerTests`). */
class CookTimerVectorsTest {
    private fun cases(section: String) = VectorCases.read("CookTimerVectors.json", section).also { check(it.isNotEmpty()) }

    private fun state(
        payload: CookPayload,
        events: List<CookEvent> = emptyList(),
    ) = CookSessionState(
        payload,
        startedAt = 1_000,
        cooks = listOf("me"),
        me = "me",
        events = events,
        anchor = CookAnchor(1_000, CookClock(1_000, 0, "")),
    )

    private fun payload(steps: List<RecipeDocument.Step>) =
        CookPayload.stepByStep(listOf(CookingDish(RecipeDocument(title = "Tomato Pasta", steps = steps))))

    @Test
    fun `each step has its timer and what it is for`() {
        for (case in cases("steps")) {
            val text = case.text("text")!!
            assertEquals(case.getValue("times").jsonArray.map { it.jsonPrimitive.int }, CookPayload.timers(text), text)
            val minutes = case["minutes"]?.jsonPrimitive?.intOrNull
            val payload = payload(listOf(RecipeDocument.Step(id = "1", text = text, minutes = minutes, handsOn = true)))
            val timer = case.getValue("timer").jsonPrimitive.intOrNull
            assertEquals(timer, payload.steps.first().minutes, text)
            assertFalse(state(payload).isScheduled, "nothing to fill in, no schedule")
            assertEquals(case.text("label"), CookAlertText.label(text, timer), text)
        }
    }

    @Test
    fun `a timer is made longer or shorter`() {
        for (case in cases("changes")) {
            val step = CookPayload.Step("a/1", "a", "Simmer", case.number("minutes").toInt(), null, emptyList(), emptyList())
            val status = CookPlan.Status.entries.first { it.name.lowercase() == case.text("status") }
            val at = CookPlan.StepState("a/1", status, remaining = case["remaining"]?.jsonPrimitive?.intOrNull?.toLong())
            val state = state(CookPayload(serveAt = 0, equipment = emptyMap(), dishes = emptyList(), steps = listOf(step)))
            assertEquals(case.number("expect").toInt(), state.timer(at, case.number("change").toInt()), case.text("name"))
        }
    }

    @Test
    fun `timers run on and their alerts say what they are for`() {
        val steps = listOf("Simmer the tomatoes for 10 minutes.", "Boil the spaghetti for 12 minutes.", "Chop the basil.")
        val payload = payload(steps.mapIndexed { index, text -> RecipeDocument.Step(id = "${index + 1}", text = text) })
        val events =
            listOf(
                CookEvent("e1", "started", "a/1", 1_000, "me"),
                CookEvent("e2", "started", "a/2", 1_060, "me"),
                CookEvent("e3", "finished", "a/3", 1_070, "me"),
            )
        assertEquals(
            listOf(
                CookAlert("clearlist.cook.a/1", 500, "Time's up: Simmer the tomatoes", "Tomato Pasta. Check the food."),
                CookAlert("clearlist.cook.a/2", 680, "Time's up: Boil the spaghetti", "Tomato Pasta. Check the food."),
            ),
            CookAlert.wanted(state(payload, events), 1_100),
        )
    }
}
