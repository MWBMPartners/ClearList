package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/DestinationVectors.json through the suggestion, learning and calendar draft rules. */
class DestinationVectorsTest {
    @Test
    fun `every suggestion vector`() {
        check("suggest", 50) { encode(DestinationSuggest.suggest(suggestInput(it))) }
    }

    @Test
    fun `every learning vector`() {
        check("learning", 25, ::learn)
    }

    @Test
    fun `every calendar draft vector`() {
        check("calendar", 20) { input ->
            CalendarDraft
                .make(
                    CalendarDraftInput(
                        calendar = calendar(input.obj("calendar")!!),
                        deviceZone = input.text("deviceZone")!!,
                        fallbackTitle = input.text("fallbackTitle"),
                        reference = input.text("reference"),
                        includeReference = input.flag("includeReference") ?: false,
                    ),
                )?.let(::encode) ?: JsonNull
        }
    }

    @Test
    fun `unreadable learning state is empty`() {
        listOf("", "not json", "[]", """{"version":2,"entries":[]}""").forEach {
            assertEquals(DestinationLearningState(), DestinationLearningState.decode(it))
        }
    }

    private fun check(
        list: String,
        atLeast: Int,
        answer: (JsonObject) -> JsonElement,
    ) {
        val cases = VectorCases.read("DestinationVectors.json", list)
        assertTrue(cases.size >= atLeast)
        val differences =
            cases.flatMap { case ->
                VectorCases.differences(case.getValue("expected"), answer(case.obj("input")!!), case.text("name")!!)
            }
        assertEquals(emptyList(), differences)
    }

    /** The steps in order, the state saved and read back after each, as the app keeps it. */
    internal fun learn(input: JsonObject): JsonObject {
        var state = DestinationLearningState()
        for (step in input.objects("ops")) {
            val type = step.text("type").orEmpty()
            val sender = step.text("sender")
            val choice = step.obj("choice")?.let(::destination) ?: Destination(false)
            val day = step.text("day")?.let(CivilDate::day) ?: 0
            state =
                when (val op = step.text("op")) {
                    "record" -> DestinationLearning.record(state, type, sender, choice, day)
                    "undo" -> DestinationLearning.undo(state, type, sender, choice)
                    "correct" -> DestinationLearning.correct(state, type, sender, choice, destination(step.obj("to")!!), day)
                    "reset" -> DestinationLearning.reset(state, step.text("key")!!)
                    "resetAll" -> DestinationLearningState()
                    "prune" -> DestinationLearning.prune(state, step.objects("containers").map(::container))
                    else -> error("unknown step $op")
                }
            state = DestinationLearningState.decode(state.encode())
        }
        val rules = DestinationLearning.rules(state, CivilDate.day(input.text("today")!!)!!)
        return json(
            "rules" to
                rules.map {
                    json("key" to it.key, "by" to it.by, "choice" to encode(it.choice), "count" to it.count)
                },
            "keys" to state.entries.map { it.key }.sorted(),
        )
    }

    private fun JsonObject.flag(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull

    private fun destination(o: JsonObject) = Destination(o.flag("calendar")!!, o.text("kind"), o.text("id"))

    private fun container(o: JsonObject) =
        DestinationContainer(
            id = o.text("id")!!,
            name = o.text("name")!!,
            kind = o.text("kind")!!,
            groupId = o.text("groupId"),
            editable = o.flag("editable")!!,
            archived = o.flag("archived")!!,
            shared = o.flag("shared") ?: false,
            lastUsed = o["lastUsed"]?.jsonPrimitive?.longOrNull,
            lastDay = o.text("lastDay"),
        )

    internal fun calendar(o: JsonObject) =
        ShapeCalendar(
            title = o.text("title"),
            startDate = o.text("startDate")!!,
            startTime = o.text("startTime"),
            startZone = o.text("startZone"),
            endDate = o.text("endDate"),
            endTime = o.text("endTime"),
            endZone = o.text("endZone"),
            place = o.text("place"),
            allDay = o.flag("allDay")!!,
            endKnown = o.flag("endKnown")!!,
        )

    internal fun suggestInput(o: JsonObject) =
        DestinationInput(
            type = o.text("type")!!,
            title = o.text("title"),
            place = o.text("place"),
            sender = o.text("sender"),
            startDate = o.text("startDate"),
            shape =
                o.obj("shape")?.let { shape ->
                    ShapeResult(
                        decision = shape.text("decision")!!,
                        reason = shape.text("reason")!!,
                        tripId = shape.text("tripId"),
                        choices =
                            (shape["choices"] as? JsonArray)?.let {
                                shape.objects("choices").map { c -> ShapeChoice(c.text("kind")!!, c.text("tripId")) }
                            },
                        calendar = shape.obj("calendar")?.let(::calendar),
                    )
                },
            containers = o.objects("containers").map(::container),
            learning = o.obj("learning")?.let { DestinationLearningState.decode(it.toString()) },
            today = o.text("today")!!,
        )

    internal fun encode(d: Destination): JsonObject = json("calendar" to d.calendar, "kind" to d.kind, "id" to d.id)

    internal fun encode(r: DestinationResult): JsonObject =
        json(
            "suggestions" to
                r.suggestions.map {
                    json(
                        "calendar" to it.calendar,
                        "kind" to it.kind,
                        "id" to it.id,
                        "reason" to it.reason,
                        "count" to it.count,
                        "by" to it.by,
                        "field" to it.field,
                    )
                },
            "preselect" to r.preselect,
        )

    internal fun encode(d: CalendarDraft): JsonObject =
        json(
            "title" to d.title,
            "allDay" to d.allDay,
            "startDate" to d.startDate,
            "lastDate" to d.lastDate,
            "startZone" to d.startZone,
            "endZone" to d.endZone,
            "location" to d.location,
            "notes" to d.notes,
            "endAssumed" to d.endAssumed,
            "droppedTime" to d.droppedTime,
            "eventKitStart" to d.eventKitStart,
            "eventKitEnd" to d.eventKitEnd,
            "androidBegin" to d.androidBegin,
            "androidEnd" to d.androidEnd,
        )
}
