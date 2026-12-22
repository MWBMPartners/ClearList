package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/DinnerPlanVectors.json through [DinnerPlan]. */
class DinnerPlanVectorsTest {
    private val all = Json.parseToJsonElement(IosSources.read("ClearlistTests/DinnerPlanVectors.json")).jsonObject

    private fun rows(value: JsonElement?): List<JsonObject> = value?.jsonArray?.map { it.jsonObject }.orEmpty()

    private fun JsonObject.present(name: String): JsonElement? = get(name)?.takeIf { it !is JsonNull }

    private fun JsonObject.string(name: String): String? = present(name)?.jsonPrimitive?.content

    private fun JsonObject.number(name: String): Long? = present(name)?.jsonPrimitive?.longOrNull

    private fun strings(value: JsonElement?): List<String> = value!!.jsonArray.map { it.jsonPrimitive.content }

    private fun JsonObject.saved() = present("saved")?.jsonPrimitive?.booleanOrNull ?: false

    private fun draft(value: JsonElement?): DinnerDraft {
        val o = value!!.jsonObject
        return DinnerDraft(
            currency = o.string("currency")!!,
            title = o.string("title")!!,
            day = o.string("day"),
            time = o.string("time"),
            guests = o.present("guests")?.jsonPrimitive?.intOrNull,
            budgetMinor = o.number("budget"),
            dishes = rows(o["dishes"]).map { DinnerDraft.Dish(it.string("id")!!, it.string("name")!!, it.saved(), it.string("who")) },
            shopping = rows(o["shopping"]).map { DinnerDraft.Buy(it.string("id")!!, it.string("name")!!, it.saved(), it.number("price")) },
            jobs =
                rows(o["jobs"]).map {
                    DinnerDraft.Job(
                        it.string("id")!!,
                        it.string("name")!!,
                        it.saved(),
                        it.present("daysBefore")?.jsonPrimitive?.int ?: 0,
                        it.string("time"),
                        it.string("who"),
                    )
                },
        )
    }

    @Test
    fun `preparation lines`() {
        for (row in rows(all["jobLines"])) {
            val job = DinnerPlan.job(row.string("line")!!, "j")
            assertEquals(row.string("name"), job.name)
            assertEquals(row.string("time"), job.time, job.name)
        }
    }

    @Test
    fun merging() {
        for (row in rows(all["merge"])) {
            val out = DinnerPlan.merge(draft(row["into"]), draft(row["add"]))
            assertEquals(row.string("title"), out.title)
            assertEquals(row.string("day"), out.day)
            assertEquals(row.string("time"), out.time)
            assertEquals(row.present("guests")?.jsonPrimitive?.int, out.guests)
            assertEquals(row.number("budget"), out.budgetMinor)
            assertEquals(strings(row["dishes"]), out.dishes.map { it.name })
            assertEquals(strings(row["shopping"]), out.shopping.map { it.name })
            assertEquals(strings(row["jobs"]), out.jobs.map { it.name })
        }
    }

    @Test
    fun money() {
        for (row in rows(all["money"])) {
            val sum = DinnerPlan.money(draft(row["draft"]))
            assertEquals(row.getValue("planned").jsonPrimitive.long, sum.planned)
            assertEquals(row.getValue("unpriced").jsonPrimitive.int, sum.unpriced)
            assertEquals(row.number("left"), sum.left)
        }
    }

    @Test
    fun problems() {
        for (row in rows(all["problems"])) {
            assertEquals(strings(row["problems"]), DinnerPlan.problems(draft(row["draft"])).map { it.raw })
        }
    }

    @Test
    fun changes() {
        for (row in rows(all["changes"])) {
            val name = row.string("name")
            val out = DinnerPlan.changes(draft(row["from"]), draft(row["to"]))
            assertEquals(row.getValue("empty").jsonPrimitive.boolean, out.isEmpty, name)
            if (out.isEmpty) continue
            assertEquals(row.getValue("title").jsonPrimitive.boolean, out.title, name)
            assertEquals(row.getValue("date").jsonPrimitive.boolean, out.date, name)
            assertEquals(row.getValue("budget").jsonPrimitive.boolean, out.budget, name)
            assertEquals(strings(row["newDishes"]), out.dishes.map { it.name }, name)
            assertEquals(strings(row["newShopping"]), out.shopping.map { it.name }, name)
            assertEquals(strings(row["newJobs"]), out.jobs.map { it.name }, name)
            val expected = rows(row["edits"]).associateBy { it.string("id")!! }
            assertEquals(expected.keys, out.edits.map { it.id }.toSet(), name)
            for (edit in out.edits) {
                val want = expected.getValue(edit.id)
                assertEquals(want.string("name"), edit.name, name)
                assertEquals("who" in want, edit.setsWho, name)
                assertEquals(want.string("who"), edit.who, name)
                assertEquals("due" in want, edit.setsDue, name)
                val due = want.present("due")?.jsonObject
                assertEquals(due?.let { DinnerPlan.Due(it.getValue("daysBefore").jsonPrimitive.int, it.string("time")!!) }, edit.due, name)
                assertEquals("price" in want, edit.setsPrice, name)
                assertEquals(want.number("price"), edit.priceMinor, name)
            }
        }
    }
}
