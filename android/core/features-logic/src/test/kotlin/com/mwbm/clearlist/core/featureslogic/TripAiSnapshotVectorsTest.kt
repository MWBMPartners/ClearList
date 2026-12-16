package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shared snapshot vectors (AI trips A1; iOS `TripAITests` snapshot cases, ClearlistTests/TripAITests.swift, under the
 * same names): the shared vectors in `ios/ClearlistTests/TripAISnapshotVectors.json`, read from the iOS tree here, once over plain
 * rows and once through the models. A test of the build, not of the code (the iOS tree is not on a device): `TripAiSnapshotTest`
 * holds the rules that run on ART too.
 */
class TripAiSnapshotVectorsTest {
    private fun at(text: String): Instant = SupabaseTimestamp.parse(text)!!

    /** JSON compared as parsed values (numbers by value), never as text. */
    private fun sameJson(
        a: JsonElement,
        b: JsonElement,
    ): Boolean =
        when {
            a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { sameJson(a.getValue(it), b.getValue(it)) }
            a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
            a is JsonPrimitive && b is JsonPrimitive && a !is JsonNull && b !is JsonNull && !a.isString && !b.isString ->
                a.booleanOrNull != null &&
                    a.booleanOrNull == b.booleanOrNull ||
                    a.booleanOrNull == null &&
                    b.booleanOrNull == null &&
                    BigDecimal(a.content).compareTo(BigDecimal(b.content)) == 0
            else -> a == b
        }

    // The shared vectors

    private val vectors: List<JsonObject> by lazy {
        Json
            .parseToJsonElement(IosSources.read("ClearlistTests/TripAISnapshotVectors.json"))
            .jsonObject
            .getValue("cases")
            .jsonArray
            .map { it.jsonObject }
    }

    private fun placeOf(value: JsonElement?): Place? {
        val p = value as? JsonObject ?: return null
        return Place(
            name = p.getValue("name").jsonPrimitive.content,
            address = p["address"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
            latitude = p.getValue("lat").jsonPrimitive.double,
            longitude = p.getValue("lng").jsonPrimitive.double,
            appleMapsId = p["mapsId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
            timeZoneId = p["tz"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
        )
    }

    private fun text(
        o: JsonObject,
        key: String,
    ): String? = o[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun nodeRows(case: JsonObject): List<TripAiSnapshot.NodeRow> =
        case.getValue("lists").jsonArray.map { it.jsonObject }.map { l ->
            TripAiSnapshot.NodeRow(
                id = UUID.fromString(text(l, "id")),
                parentId = text(l, "parentId")?.let(UUID::fromString),
                name = text(l, "name")!!,
                eventAt = text(l, "eventAt")?.let(::at),
                eventEndAt = text(l, "eventEndAt")?.let(::at),
                place = placeOf(l["place"]),
                deleted = l.getValue("deleted").jsonPrimitive.boolean,
            )
        }

    private fun planRows(case: JsonObject): List<TripAiSnapshot.PlanRow> =
        case.getValue("plans").jsonArray.map { it.jsonObject }.map { p ->
            TripAiSnapshot.PlanRow(
                id = UUID.fromString(text(p, "id")),
                listId = UUID.fromString(text(p, "listId")),
                name = text(p, "name")!!,
                dayDate = text(p, "dayDate"),
                startAt = text(p, "startAt")?.let(::at),
                endAt = text(p, "endAt")?.let(::at),
                durationMinutes = p["durationMinutes"]?.jsonPrimitive?.intOrNull,
                place = placeOf(p["place"]),
                travelMode = text(p, "travelMode"),
                hasBooking = (p["bookingRef"] as? JsonPrimitive)?.let { it !is JsonNull && it.isString } == true,
                checked = p.getValue("checked").jsonPrimitive.boolean,
                crossedOut = p.getValue("crossedOut").jsonPrimitive.boolean,
                deleted = p.getValue("deleted").jsonPrimitive.boolean,
            )
        }

    /** The case's live rows as models (a deleted row isn't on the device at all). */
    private fun models(case: JsonObject): Triple<ClearList, List<ClearList>, Map<UUID, List<ListItem>>> {
        val trip = UUID.fromString(text(case, "trip"))
        val lists =
            nodeRows(case).filter { !it.deleted }.map { row ->
                ClearList(
                    id = row.id,
                    name = row.name,
                    layout = TripLayout.ITINERARY,
                    eventDate = row.eventAt,
                    eventEndDate = row.eventEndAt,
                    place = row.place,
                    parentListId = row.parentId,
                    rootListId = if (row.parentId == null) null else trip,
                )
            }
        val items =
            planRows(case).filter { !it.deleted }.groupBy({ it.listId }) { row ->
                ListItem(
                    id = row.id,
                    name = row.name,
                    dayDate = row.dayDate,
                    startAt = row.startAt,
                    endAt = row.endAt,
                    durationMinutes = row.durationMinutes,
                    place = row.place,
                    travelModeToNext = row.travelMode,
                    bookingRef = if (row.hasBooking) "REF123" else null,
                    isChecked = row.checked,
                    crossedOutAt = if (row.crossedOut) Instant.ofEpochSecond(1_800_000_000) else null,
                )
            }
        return Triple(lists.firstOrNull { it.id == trip } ?: lists[0], lists, items)
    }

    @Test
    fun `snapshot matches the shared vectors`() {
        assertEquals(11, vectors.size)
        for (case in vectors) {
            val trip = UUID.fromString(text(case, "trip"))
            val built = TripAiSnapshot.build(trip, nodeRows(case), planRows(case))
            assertTrue(sameJson(built.json, case.getValue("expected")), text(case, "name"))
        }
    }

    @Test
    fun `snapshot matches the shared vectors through the models`() {
        for (case in vectors) {
            val (root, lists, items) = models(case)
            // Rows that are deleted aren't on the device, so the models start from the live rows only.
            assertTrue(sameJson(TripAiSnapshot.make(root, lists, items), case.getValue("expected")), text(case, "name"))
        }
    }

    @Test
    fun `snapshot preview lists what is sent`() {
        val (root, lists, items) = models(vectors[5])
        val rows = TripAiSnapshot.preview(root, lists, items)
        assertTrue(rows.first().kind == TripAiSnapshot.PreviewRow.Kind.TRIP && rows.first().title == "Berlin")
        assertTrue(rows.first().detail?.contains("52.5200") == true)
        assertTrue(rows.any { it.kind == TripAiSnapshot.PreviewRow.Kind.PLAN && it.title == "Philharmonie" })
        assertTrue(rows.none { (it.detail ?: "").contains("ABC123") || (it.detail ?: "").contains("Door code") })
    }

    @Test
    fun `the vectors' numbers are read by value`() {
        assertTrue(sameJson(Json.parseToJsonElement("""{"a":1.0,"b":[2]}"""), Json.parseToJsonElement("""{"a":1,"b":[2.0]}""")))
        assertTrue(!sameJson(Json.parseToJsonElement("""{"a":1}"""), Json.parseToJsonElement("""{"a":2}""")))
    }
}
