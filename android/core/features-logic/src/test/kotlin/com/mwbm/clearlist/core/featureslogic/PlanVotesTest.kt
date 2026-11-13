package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** Ports of iOS PlanVotesTests (ClearlistTests/PlanVotesTests.swift) over the shared IdeaOrderVectors.json. */
class PlanVotesTest {
    private val root: JsonObject by lazy {
        val stream = checkNotNull(PlanVotesTest::class.java.classLoader.getResourceAsStream("IdeaOrderVectors.json"))
        Json.parseToJsonElement(stream.use { it.readBytes().decodeToString() }).jsonObject
    }
    private val prefix get() = root.getValue("idPrefix").jsonPrimitive.content

    private fun id(short: String) = prefix + "0".repeat(maxOf(0, 12 - short.length)) + short

    private fun JsonElement.str() = jsonPrimitive.content

    private fun rows(key: String): List<JsonObject> = root.getValue(key).jsonArray.map { it.jsonObject }

    @Test
    fun `ideas sort by votes then sort order then ID`() {
        val cases = rows("order")
        assertEquals(5, cases.size)
        for (c in cases) {
            val slots =
                c.getValue("ideas").jsonArray.map {
                    val o = it.jsonObject
                    IdeaSlot(
                        id(o.getValue("id").str()),
                        o.getValue("sortOrder").jsonPrimitive.int,
                        o.getValue("crossedOut").jsonPrimitive.boolean,
                    )
                }
            val tallies =
                (c.getValue("tallies") as? JsonObject)?.entries?.associate { id(it.key) to VoteTally(it.value.jsonPrimitive.int, false) }
            val expected = (c.getValue("expected") as JsonArray).map { id(it.str()) }
            val name = c.getValue("name").str()
            assertEquals(expected, IdeaOrder.sorted(slots, tallies), name)
            // The input order never matters.
            assertEquals(expected, IdeaOrder.sorted(slots.reversed(), tallies), "$name, reversed")
        }
    }

    @Test
    fun `IDs order bytewise in lowercase`() {
        val slots =
            listOf("B0000000-0000-4000-8000-000000000000", "a0000000-0000-4000-8000-000000000000", "10000000-0000-4000-8000-000000000000")
                .map { IdeaSlot(it, 0, false) }
        assertEquals(
            listOf("10000000-0000-4000-8000-000000000000", "a0000000-0000-4000-8000-000000000000", "B0000000-0000-4000-8000-000000000000"),
            IdeaOrder.sorted(slots, null),
        )
    }

    @Test
    fun `personal trips keep their ideas order`() {
        var items = listOf(3, 1, 1, 0, 2, 1).mapIndexed { i, order -> ListItem(name = "Idea $i", sortOrder = order) }
        // M5's order: sort order, then the id.
        val m5 = TripPlanEdits.plans(items).sortedWith(compareBy<ListItem>({ it.sortOrder }, { it.id.toString() })).map { it.id }
        assertEquals(6, m5.size)
        assertEquals(m5, TripPlanEdits.ideas(items, emptyList()).map { it.id })
        // Crossing out changes nothing without tallies.
        items = items.map { if (it.sortOrder == 0) it.copy(crossedOutAt = Instant.EPOCH) else it }
        assertEquals(m5, TripPlanEdits.ideas(items, emptyList()).map { it.id })
        // With tallies the votes lead.
        val favourite: UUID = m5.last()
        val ordered = TripPlanEdits.ideas(items, emptyList(), mapOf(favourite to VoteTally(2, false)))
        assertEquals(favourite, ordered.first().id)
        assertEquals(m5.dropLast(1), ordered.drop(1).map { it.id })
    }

    @Test
    fun `tally counts server rows and my pending vote`() {
        val v = root.getValue("tallies").jsonObject
        val serverRows =
            v.getValue("rows").jsonArray.map {
                val o = it.jsonObject
                VoteRow(id(o.getValue("item").str()), id(o.getValue("user").str()), o.getValue("voted").jsonPrimitive.boolean)
            }
        for (c in v.getValue("cases").jsonArray.map { it.jsonObject }) {
            val pending =
                c
                    .getValue("pending")
                    .jsonObject.entries
                    .associate { id(it.key) to it.value.jsonPrimitive.boolean }
            val expected =
                c.getValue("expected").jsonObject.entries.associate {
                    val t = it.value.jsonObject
                    id(it.key) to VoteTally(t.getValue("count").jsonPrimitive.int, t.getValue("mine").jsonPrimitive.boolean)
                }
            assertEquals(expected, VoteTallies.make(serverRows, pending, id(v.getValue("me").str())), c.getValue("name").str())
        }
        // Ids compare in lowercase, and a person counts once.
        val doubled = VoteTallies.make(listOf(VoteRow("A", "U", true), VoteRow("a", "u", true)), emptyMap(), "x")
        assertEquals(mapOf("a" to VoteTally(1, false)), doubled)
    }

    @Test
    fun `vote text reads count and mine`() {
        for (t in rows("text")) {
            val tally = VoteTally(t.getValue("count").jsonPrimitive.int, t.getValue("mine").jsonPrimitive.boolean)
            assertEquals(t.getValue("expected").str(), VoteText.value(tally))
        }
    }
}
