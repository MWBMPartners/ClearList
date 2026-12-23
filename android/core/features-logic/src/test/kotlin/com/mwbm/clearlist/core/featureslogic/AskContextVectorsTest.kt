package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.AskContext.Outcome
import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/AskContextVectors.json through [AskContext], as ios/scripts/check-ask-context.sh reads it. */
class AskContextVectorsTest {
    private val contexts =
        Json
            .parseToJsonElement(IosSources.read("ClearlistTests/AskContextVectors.json"))
            .jsonObject
            .getValue("contexts")
            .jsonObject

    @Test
    fun `every ask context vector`() {
        val cases = VectorCases.read("AskContextVectors.json")
        assertTrue(cases.size >= 30)
        val differences =
            cases.mapNotNull { case ->
                val expected = case.obj("expected")
                val actual = encode(AskContext.pick(input(case)))
                if (actual == expected) null else "${case.text("name")}: expected $expected, got $actual"
            }
        assertEquals(emptyList(), differences)
    }

    @Test
    fun `what goes stays within the server's limits`() {
        val items = List(200) { AskContext.Item("i$it", "🍕 word ".repeat(40), note = "note; ".repeat(90)) }
        val trip = AskContext.Place("t", AskContext.Kind.TRIP, "Grand tour")
        val legs = List(40) { AskContext.Place("leg$it", AskContext.Kind.TRIP, "Leg $it", parentId = "t", items = items) }
        val outcome = AskContext.pick(AskContext.Input("What do the notes on my grand tour say?", listOf(trip) + legs))
        val plan = (outcome as Outcome.Send).plan
        assertTrue(plan.records.size <= 30 && plan.records.all { it.lines.size <= 100 })
        assertTrue(plan.records.flatMap { it.lines }.all { it.length in 1..300 })
        assertTrue(plan.records.sumOf { it.title.length + it.lines.sumOf(String::length) } <= 16_000)
        assertTrue(plan.leftOut > 0)
    }

    private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull ?: false

    private fun input(case: JsonObject): AskContext.Input =
        AskContext.Input(
            question = case.text("question")!!,
            places =
                contexts
                    .getValue(case.text("context")!!)
                    .jsonObject
                    .objects("places")
                    .map(::place),
            openId = case.text("open"),
            pickedIds = case["picked"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
        )

    private fun place(p: JsonObject): AskContext.Place =
        AskContext.Place(
            id = p.text("id")!!,
            kind = AskContext.Kind.entries.first { it.id == p.text("kind") },
            name = p.text("name")!!,
            revision = p.text("revision") ?: "1",
            shared = p.flag("shared"),
            isPrivate = p.flag("private"),
            unread = p.flag("unread"),
            parentId = p.text("parent"),
            start = p.text("start"),
            end = p.text("end"),
            destination = p.text("destination"),
            items = p.objects("items").map(::item),
            people = p.objects("people").map { AskContext.Person(it.text("id")!!, it.text("name")!!) },
        )

    private fun item(i: JsonObject): AskContext.Item =
        AskContext.Item(
            id = i.text("id")!!,
            name = i.text("name")!!,
            revision = i.text("revision") ?: "1",
            done = i.flag("done"),
            due = i.text("due"),
            day = i.text("day"),
            time = i.text("time"),
            assignee = i.text("assignee"),
            note = i.text("note"),
            price = i.text("price"),
            bookingRef = i.text("ref"),
            address = i.text("address"),
        )

    private fun encode(outcome: Outcome): JsonObject =
        when (outcome) {
            is Outcome.Send ->
                json(
                    "send" to outcome.plan.records.map(::record),
                    "picked" to outcome.plan.picked,
                    "shows" to outcome.plan.shows,
                    "leftOut" to outcome.plan.leftOut,
                )
            is Outcome.Which -> json("which" to outcome.ask.id, "options" to outcome.options)
            is Outcome.No -> json("no" to outcome.refusal.id)
        }

    private fun record(r: AskContext.Record): JsonObject =
        json(
            "ref" to r.ref,
            "type" to r.type,
            "id" to r.id,
            "revision" to r.revision,
            "shared" to r.shared,
            "title" to r.title,
            "lines" to r.lines,
        )
}
