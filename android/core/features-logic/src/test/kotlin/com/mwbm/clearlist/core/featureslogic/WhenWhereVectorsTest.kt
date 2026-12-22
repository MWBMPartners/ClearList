package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/WhenWhereVectors.json through [ReminderPlan] and [CapturePlace]; WhenWhereTests.swift does the same. */
class WhenWhereVectorsTest {
    private val vectors: JsonObject =
        Json.parseToJsonElement(IosSources.read("ClearlistTests/WhenWhereVectors.json")).jsonObject

    private fun cases(key: String) = vectors.getValue(key).jsonArray.map { it.jsonObject }

    private fun JsonObject.expected(): JsonElement = getValue("expected")

    private fun reminders(case: JsonObject): List<ItemReminder> = Json.decodeFromJsonElement(case.getValue("reminders"))

    private fun longs(element: JsonElement) = element.jsonObject.mapValues { it.value.jsonPrimitive.long }

    private fun facts(case: JsonObject) = (ItemFacts.read(case.getValue("facts").toString()) as ItemFacts.Reading.Facts).facts

    @Test
    fun `every shared case`() {
        for (t in cases("without")) {
            val out =
                ReminderPlan.without(
                    reminders(t),
                    t.getValue("others").jsonArray.map { it.jsonPrimitive.long },
                    t.getValue("hasCancelBy").jsonPrimitive.boolean,
                    ZoneId.of(t.getValue("zone").jsonPrimitive.content),
                )
            assertEquals(t.expected().jsonArray.map { it.jsonPrimitive.content }, out.map { it.id }, t["name"].toString())
        }
        for (t in cases("undelivered")) {
            val out = ReminderPlan.undelivered(reminders(t), longs(t.getValue("ledger")), t.getValue("now").jsonPrimitive.long)
            assertEquals(t.expected().jsonArray.map { it.jsonPrimitive.content }, out.map { it.id }, t["name"].toString())
        }
        for (t in cases("ledger")) {
            val out =
                ReminderPlan.ledger(longs(t.getValue("old")), longs(t.getValue("scheduled")), t.getValue("now").jsonPrimitive.long)
            assertEquals(longs(t.expected()), out, t["name"].toString())
        }
        for (t in cases("usable")) {
            val fix: PlaceMatch.Fix = Json.decodeFromJsonElement(t.getValue("fix"))
            val usable = CapturePlace.usable(fix, t.getValue("takenAt").jsonPrimitive.long)
            assertEquals(t.expected().jsonPrimitive.boolean, usable, t["name"].toString())
        }
        for (t in cases("degrees")) {
            assertEquals(t.expected().jsonPrimitive.content, CapturePlace.degrees(t.getValue("value").jsonPrimitive.double))
        }
        for (t in cases("searchName")) {
            val expected =
                t
                    .expected()
                    .takeIf { it != JsonNull }
                    ?.jsonPrimitive
                    ?.content
            assertEquals(expected, CapturePlace.searchName(facts(t), t.getValue("title").jsonPrimitive.content), t["name"].toString())
        }
        for (t in cases("poster")) {
            assertEquals(t.expected().jsonPrimitive.boolean, CapturePlace.isPoster(facts(t)), t["name"].toString())
        }
    }
}
