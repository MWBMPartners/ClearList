package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/BookingShapeVectors.json through [BookingShape]. A test of the build: the iOS tree is not on a device. */
class BookingShapeVectorsTest {
    @Test
    fun `every booking shape vector`() {
        val cases = VectorCases.read("BookingShapeVectors.json")
        assertTrue(cases.size >= 70)
        val differences =
            cases.flatMap { case ->
                val result = BookingShape.classify(input(case.obj("input")!!))
                VectorCases.differences(case.getValue("expected"), encode(result), case.text("name")!!)
            }
        assertEquals(emptyList(), differences)
    }

    internal fun input(o: JsonObject): ShapeInput {
        fun moment(m: JsonObject) = ShapeMoment(m.text("date"), m.text("time"), m.text("zone"))

        fun place(p: JsonObject) = ShapePlace(p.text("name"), p.text("city"))
        return ShapeInput(
            type = o.text("type")!!,
            title = o.text("title"),
            start = o.obj("start")?.let(::moment),
            end = o.obj("end")?.let(::moment),
            place = o.obj("place")?.let(::place),
            endPlace = o.obj("endPlace")?.let(::place),
            trips =
                o.objects("trips").map { trip ->
                    val places = (trip["places"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
                    ShapeTrip(trip.text("id")!!, trip.text("start")!!, trip.text("end")!!, places)
                },
        )
    }

    internal fun encode(r: ShapeResult): JsonObject =
        json(
            "decision" to r.decision,
            "tripId" to r.tripId,
            "reason" to r.reason,
            "choices" to r.choices?.map { json("kind" to it.kind, "tripId" to it.tripId) },
            "calendar" to
                r.calendar?.let {
                    json(
                        "title" to it.title,
                        "startDate" to it.startDate,
                        "startTime" to it.startTime,
                        "startZone" to it.startZone,
                        "endDate" to it.endDate,
                        "endTime" to it.endTime,
                        "endZone" to it.endZone,
                        "place" to it.place,
                        "allDay" to it.allDay,
                        "endKnown" to it.endKnown,
                    )
                },
            "problems" to r.problems,
        )
}
