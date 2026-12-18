package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.featureslogic.TripAiSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.coroutines.test.runTest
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * The snapshot a local trip uploads, over Room rows (AI trips A1; iOS `snapshotMatchesTheSharedVectorsThroughTheModels`,
 * ClearlistTests/TripAITests.swift: the same 11 cases of `ios/ClearlistTests/TripAISnapshotVectors.json` through the stored
 * models): each case's live rows are saved in Room as a local trip's and read back as the app reads them before it builds the snapshot.
 */
@RunWith(AndroidJUnit4::class)
class TripAiSnapshotOverRoomTest : DatabaseTest() {
    private val store by lazy { RoomSharedListStore(db) }

    private fun sameJson(
        a: JsonElement,
        b: JsonElement,
    ): Boolean =
        when {
            a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { sameJson(a.getValue(it), b.getValue(it)) }
            a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
            a is JsonPrimitive && b is JsonPrimitive && a !is JsonNull && b !is JsonNull && !a.isString && !b.isString ->
                a.booleanOrNull?.let { it == b.booleanOrNull }
                    ?: (b.booleanOrNull == null && BigDecimal(a.content).compareTo(BigDecimal(b.content)) == 0)
            else -> a == b
        }

    private fun text(
        o: JsonObject,
        key: String,
    ): String? = o[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun at(value: String?): Instant? = value?.let(SupabaseTimestamp::parse)

    private fun placeOf(value: JsonElement?): Place? {
        val p = value as? JsonObject ?: return null
        return Place(
            name = text(p, "name")!!,
            address = text(p, "address"),
            latitude = p.getValue("lat").jsonPrimitive.double,
            longitude = p.getValue("lng").jsonPrimitive.double,
            appleMapsId = text(p, "mapsId"),
            timeZoneId = text(p, "tz"),
        )
    }

    @Test
    fun `the snapshot over Room rows matches the shared vectors`() =
        runTest {
            val cases =
                Json
                    .parseToJsonElement(IosSources.read("ClearlistTests/TripAISnapshotVectors.json"))
                    .jsonObject
                    .getValue("cases")
                    .jsonArray
                    .map { it.jsonObject }
            assertTrue(cases.size == 11)
            for (case in cases) {
                val trip = UUID.fromString(text(case, "trip"))
                // A deleted row isn't on the device at all.
                val lists =
                    case
                        .getValue("lists")
                        .jsonArray
                        .map { it.jsonObject }
                        .filter { !it.getValue("deleted").jsonPrimitive.boolean }
                for (l in lists) {
                    val parent = text(l, "parentId")?.let(UUID::fromString)
                    store.saveList(
                        ClearList(
                            id = UUID.fromString(text(l, "id")),
                            name = text(l, "name")!!,
                            layout = TripLayout.ITINERARY,
                            eventDate = at(text(l, "eventAt")),
                            eventEndDate = at(text(l, "eventEndAt")),
                            place = placeOf(l["place"]),
                            parentListId = parent,
                            rootListId = if (parent == null) null else trip,
                            createdAt = Fixtures.T0,
                            updatedAt = Fixtures.T0,
                        ),
                    )
                }
                val liveLists = lists.map { UUID.fromString(text(it, "id")) }.toSet()
                for (p in case.getValue("plans").jsonArray.map { it.jsonObject }) {
                    val listId = UUID.fromString(text(p, "listId"))
                    if (p.getValue("deleted").jsonPrimitive.boolean || listId !in liveLists) continue
                    store.saveItem(
                        listId,
                        ListItem(
                            id = UUID.fromString(text(p, "id")),
                            name = text(p, "name")!!,
                            dayDate = text(p, "dayDate"),
                            startAt = at(text(p, "startAt")),
                            endAt = at(text(p, "endAt")),
                            durationMinutes = p["durationMinutes"]?.jsonPrimitive?.intOrNull,
                            place = placeOf(p["place"]),
                            travelModeToNext = text(p, "travelMode"),
                            bookingRef = if (p["bookingRef"] is JsonPrimitive && p["bookingRef"] !is JsonNull) "REF123" else null,
                            isChecked = p.getValue("checked").jsonPrimitive.boolean,
                            crossedOutAt =
                                if (p
                                        .getValue(
                                            "crossedOut",
                                        ).jsonPrimitive.boolean
                                ) {
                                    Instant.ofEpochSecond(1_800_000_000)
                                } else {
                                    null
                                },
                            createdAt = Fixtures.T0,
                        ),
                        ACCOUNT_A,
                    )
                }
                val tree = store.listsInTree(trip, ACCOUNT_A)
                val root = tree.firstOrNull { it.id == trip } ?: tree.first()
                val items = tree.associate { it.id to store.items(it.id, ACCOUNT_A) }
                assertTrue(
                    "Room rows: ${text(case, "name")}",
                    sameJson(TripAiSnapshot.make(root, tree, items), case.getValue("expected")),
                )
            }
        }
}
