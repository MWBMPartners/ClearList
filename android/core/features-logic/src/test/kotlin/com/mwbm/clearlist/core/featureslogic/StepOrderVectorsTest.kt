package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/StepOrderVectors.json through [StepOrder], and what the editor's fields save (iOS `StepOrderTests`). */
class StepOrderVectorsTest {
    private fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun JsonObject.number(key: String): Int = getValue(key).jsonPrimitive.int

    private fun rows(
        case: JsonObject,
        key: String = "rows",
    ) = case.objects(key).map { row ->
        StepOrder.Row(row.text("id")!!, row["after"]?.takeIf { it != JsonNull }?.let { row.strings("after") })
    }

    private fun cases(section: String) = VectorCases.read(FILE, section).also { check(it.isNotEmpty()) }

    @Test
    fun `what each step waits for`() {
        for (case in cases("looks")) {
            val rows = rows(case)
            val index = case.number("index")
            val name = case.text("name")
            assertEquals(case.strings("waits"), StepOrder.waits(rows, index), name)
            assertEquals(case.strings("before").toSet(), StepOrder.before(rows, index), name)
            assertEquals(case.getValue("sideBySide").jsonPrimitive.boolean, StepOrder.isSideBySide(rows, index), name)
            assertEquals(case.strings("suggestion"), StepOrder.suggestion(rows, index), name)
        }
    }

    @Test
    fun `changes to the steps`() {
        for (case in cases("changes")) {
            val rows = rows(case)
            val index = case.number("index")
            val name = case.text("name")
            val result =
                when (case.text("op")) {
                    "move" -> {
                        val to = case.number("to")
                        val blocked = StepOrder.blocked(rows, index, to)
                        val expected = case["blocked"]?.let { case.strings("blocked").map(String::toInt) }
                        assertEquals(expected, blocked?.let { listOf(it.later, it.earlier) }, name)
                        StepOrder.moved(rows, index, to) ?: rows
                    }
                    "remove" -> StepOrder.removing(rows, index)
                    "toggle" -> StepOrder.toggled(rows, index, case.text("id")!!)
                    "sideBySide" -> StepOrder.settingSideBySide(rows, index, case.getValue("on").jsonPrimitive.boolean)
                    "accept" -> StepOrder.accepting(rows, index)
                    else -> error("unknown op in $name")
                }
            assertEquals(rows(case, "expect"), result, name)
        }
    }

    @Test
    fun `nothing can wait in a circle`() {
        val random = Random(7)
        var rows = (0 until 8).map { StepOrder.Row("$it") }
        var next = 8
        repeat(2000) {
            val i = random.nextInt(rows.size)
            val j = random.nextInt(rows.size)
            rows =
                when (random.nextInt(5)) {
                    0 -> StepOrder.moved(rows, i, j) ?: rows
                    1 -> StepOrder.toggled(rows, i, rows[j].id)
                    2 -> StepOrder.settingSideBySide(rows, i, random.nextBoolean())
                    3 -> StepOrder.accepting(rows, i)
                    else -> StepOrder.removing(rows, i) + StepOrder.Row("${next++}")
                }
            val seen = HashSet<String>()
            for (row in rows) {
                assertTrue(row.after.orEmpty().all { it in seen })
                seen += row.id
            }
        }
    }

    @Test
    fun `the editor saves what was chosen and keeps it through moves and removals`() {
        var form =
            RecipeForm(
                title = "Pasta",
                steps = listOf(RecipeForm.Step("Boil water"), RecipeForm.Step("Chop onions"), RecipeForm.Step("Cook pasta")),
            )
        form = form.withSteps(StepOrder.settingSideBySide(form.stepRows, 1, true))
        form = form.withSteps(StepOrder.accepting(form.stepRows, 2))
        val saved = form.document(RecipeDocument())!!
        val ids = saved.steps.map { it.id }
        assertEquals(listOf(null, emptyList(), listOf(ids[0], ids[1])), saved.steps.map { it.after })
        // Read back and saved again, nothing changes.
        assertEquals(saved, RecipeForm.of(saved).document(saved))

        var again = RecipeForm.of(saved)
        again = again.withSteps(StepOrder.moved(again.stepRows, 1, 0)!!)
        assertEquals(listOf(emptyList(), null, listOf(ids[0], ids[1])), again.document(saved)!!.steps.map { it.after })
        // A step emptied of its words goes as a removed one does.
        again = RecipeForm.of(saved)
        again = again.copy(steps = again.steps.mapIndexed { i, step -> if (i == 1) step.copy(text = " ") else step })
        assertEquals(listOf(null, listOf(ids[0])), again.document(saved)!!.steps.map { it.after })
    }

    private companion object {
        const val FILE = "StepOrderVectors.json"
    }
}
