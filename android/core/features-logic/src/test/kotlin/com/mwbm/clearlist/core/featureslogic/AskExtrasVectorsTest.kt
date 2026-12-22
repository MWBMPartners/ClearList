package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ios/ClearlistTests/AskExtrasVectors.json through [AskFollowUp], [AskTopic] and [BookingMove]. */
class AskExtrasVectorsTest {
    private val all = Json.parseToJsonElement(IosSources.read("ClearlistTests/AskExtrasVectors.json")).jsonObject

    private fun rows(value: JsonElement?): List<JsonObject> = value!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content

    private fun JsonElement?.strings(): List<String>? =
        if (this == null ||
            this is JsonNull
        ) {
            null
        } else {
            jsonArray.map { it.jsonPrimitive.content }
        }

    @Test
    fun `follow ups`() {
        val cases = rows(all["followUp"])
        assertTrue(cases.isNotEmpty())
        for (row in cases) {
            val repeated = row["earlierRepeat"] as? JsonArray
            val earlier =
                repeated?.let { it[0].jsonPrimitive.content.repeat(it[1].jsonPrimitive.int) } ?: row.string("earlier")
            val out = AskFollowUp.command(earlier, row.string("follow"))
            assertEquals(row.string("text"), out.text)
            assertEquals(row.getValue("includes").jsonPrimitive.boolean, out.includesEarlier)
        }
    }

    @Test
    fun `off topic`() {
        for (row in rows(all["offTopic"])) {
            val question = row.string("question")
            val off = AskTopic.isClearlyOff(question, row["names"].strings().orEmpty())
            assertEquals(row.getValue("off").jsonPrimitive.boolean, off, question)
        }
    }

    @Test
    fun `booking moves`() {
        val moves = all.getValue("bookingMove").jsonObject
        val things =
            rows(moves["things"]).map {
                BookingMove.Thing(it.string("id"), it.string("name"), it.string("place"), it.getValue("booked").jsonPrimitive.boolean)
            }
        val trips = rows(moves["trips"]).map { BookingMove.Trip(it.string("id"), it.string("name")) }
        for (row in rows(moves["cases"])) {
            val match = BookingMove.read(row.string("text"), things, trips)
            assertEquals(row["items"].strings(), match?.items, row.string("name"))
            assertEquals(row["trips"].strings(), match?.trips, row.string("name"))
        }
    }

    @Test
    fun `every screen has two or three suggestions and none is called off topic`() {
        for (screen in AskSuggestions.Screen.entries) {
            val all = AskSuggestions.forScreen(screen)
            assertTrue(all.size in 2..3, screen.name)
            for (words in all) assertFalse(AskTopic.isClearlyOff(words, emptyList()), words)
        }
    }
}
