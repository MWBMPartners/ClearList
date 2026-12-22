package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test

/** ios/ClearlistTests/ItemDatesVectors.json through [ItemDates]; UniversalAnswers.swift answers the same way. */
class ItemDatesVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("ItemDatesVectors.json", 60, ::answer)
    }

    /** `now` and `since` are "2027-05-04T10:00Z"; so are the answers' times. */
    internal fun answer(o: JsonObject): JsonObject {
        val zone = ZoneId.of(o.text("zone") ?: "Europe/London")
        val now = epoch(o.text("now")!!)
        val facts = UniversalVectors.facts(o["facts"])!!
        val reminders =
            ItemDates.reminders(
                item = o.text("item") ?: "i",
                facts = facts,
                settings = o["settings"]?.let { Json.decodeFromJsonElement<ReminderSettings>(it) } ?: ReminderSettings(),
                since = o.text("since")?.let(::epoch) ?: now,
                now = now,
                zone = zone,
                override = o["override"]?.let { Json.decodeFromJsonElement<ReminderOverride>(it) },
                closed = o["closed"]?.jsonPrimitive?.boolean ?: false,
            )
        return json(
            "state" to UniversalVectors.encode(ItemDates.state(facts, now, zone)),
            "ids" to reminders.map { it.id },
            "times" to reminders.map { Instant.ofEpochSecond(it.at).toString().take(16) + "Z" },
            "kinds" to reminders.map { it.kind },
            "reminders" to reminders.map { UniversalVectors.encode(it) },
        )
    }

    private fun epoch(text: String): Long = Instant.parse(text.removeSuffix("Z") + ":00Z").epochSecond
}
