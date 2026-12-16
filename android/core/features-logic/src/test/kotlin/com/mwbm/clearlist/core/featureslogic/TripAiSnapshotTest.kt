package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The snapshot rules the vectors don't spell out (AI trips A1; iOS `TripAITests` snapshot cases, ClearlistTests/TripAITests.swift,
 * under the same names): what is cut, left out and inherited. `TripAiSnapshotVectorsTest` runs the shared vectors. These run on ART
 * too (`:compat:device`), where zone ids, date maths and number formats come from Android's own libraries.
 */
class TripAiSnapshotTest {
    private val tripId = UUID.fromString("00000000-0000-4000-a000-000000000001")
    private val draftId = UUID.fromString("00000000-0000-4000-c000-000000000001")

    private fun at(text: String): Instant = SupabaseTimestamp.parse(text)!!

    @Test
    fun `snapshot cuts names at two hundred scalars and accepts only named zones`() {
        val cut = TripAiSnapshot.cut("a".repeat(199) + "😀tail", 200)
        assertTrue(cut.codePointCount(0, cut.length) == 200 && cut.endsWith("😀"))
        // A family emoji is several scalars: the cut falls inside it, as Postgres and iOS scalars do.
        val family = "b".repeat(198) + "👨‍👩‍👧"
        assertEquals(200, TripAiSnapshot.cut(family, 200).let { it.codePointCount(0, it.length) })
        assertTrue("Europe/Paris" in TripAiSnapshot.knownZones && "GMT+9" !in TripAiSnapshot.knownZones)
        assertFalse("Mars/Olympus" in TripAiSnapshot.knownZones)
        val offset = TripAiSnapshot.place(Place("Tokyo", null, 35.68, 139.65, null, "GMT+9"))
        assertNull(offset?.tz, "an offset form never counts as a zone")
        assertEquals("Asia/Tokyo", TripAiSnapshot.place(Place("Tokyo", null, 35.68, 139.65, "I123", "Asia/Tokyo"))?.tz)
    }

    @Test
    fun `snapshot leaves out notes booking references costs links and assignees`() {
        val trip =
            ClearList(
                id = tripId,
                name = "Berlin",
                layout = TripLayout.ITINERARY,
                place = Place("Berlin", null, 52.52, 13.405, "ISECRETMAPS", "Europe/Berlin"),
            )
        val plan =
            ListItem(
                id = draftId,
                name = "Philharmonie",
                notes = "Door code 4521",
                bookingRef = "ABC123",
                costMinor = 9500,
                currency = "EUR",
                link = "https://example.com/tickets",
                assignedTo = "Sam",
                addedBy = "Jo",
                place = Place("Philharmonie", null, 52.5, 13.3, "IABC123", null),
                startAt = Instant.ofEpochSecond(1_800_000_000),
            )
        val snapshot = TripAiSnapshot.make(trip, listOf(trip), mapOf(trip.id to listOf(plan)))
        val text = snapshot.toString()
        for (secret in listOf(
            "Door code",
            "4521",
            "ABC123",
            "9500",
            "EUR",
            "example.com",
            "Sam",
            "Jo",
            "ISECRETMAPS",
            "IABC123",
            "mapsId",
            "notes",
        )) {
            assertFalse(secret in text, "$secret must not be uploaded")
        }
        val plans = snapshot.getValue("plans").jsonArray.map { it.jsonObject }
        assertEquals(
            setOf("id", "listId", "name", "dayDate", "startAt", "endAt", "durationMinutes", "place", "travelMode", "booked"),
            plans[0].keys,
        )
        assertEquals(true, plans[0].getValue("booked").jsonPrimitive.boolean)
        val nodes = snapshot.getValue("nodes").jsonArray.map { it.jsonObject }
        assertEquals(setOf("id", "parentId", "name", "zone", "startDate", "endDate", "place"), nodes[0].keys)
        assertEquals(setOf("name", "address", "lat", "lng", "tz"), nodes[0].getValue("place").jsonObject.keys)
    }

    @Test
    fun `snapshot zones inherit and never use the device zone`() {
        val saved = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        try {
            // No zone anywhere: no days, whatever zone this device is in.
            val bare =
                ClearList(
                    name = "Bare",
                    layout = TripLayout.ITINERARY,
                    eventDate = Instant.ofEpochSecond(1_800_000_000),
                    eventEndDate = Instant.ofEpochSecond(1_800_000_000 + 86_400),
                )
            val stop =
                ClearList(
                    name = "Stop",
                    layout = TripLayout.ITINERARY,
                    parentListId = bare.id,
                    rootListId = bare.id,
                    eventDate = Instant.ofEpochSecond(1_800_000_000),
                )
            var snapshot = TripAiSnapshot.snapshot(bare, listOf(bare, stop), emptyMap())
            assertTrue(snapshot.nodes.all { it.zone == null && it.startDate == null && it.endDate == null })
            // A named zone on the root reaches a stop with no place, and the stop's days read in it.
            val auckland = bare.copy(place = Place("Auckland", null, -36.85, 174.76, null, "Pacific/Auckland"))
            snapshot = TripAiSnapshot.snapshot(auckland, listOf(auckland, stop), emptyMap())
            val inherited = assertNotNull(snapshot.nodes.firstOrNull { it.id == stop.id })
            assertTrue(inherited.zone == "Pacific/Auckland" && inherited.startDate == "2027-01-15" && inherited.place == null)
            // An offset form is no zone: the stop inherits instead.
            val tokyoStop = stop.copy(place = Place("Tokyo", null, 35.68, 139.65, null, "GMT+9"))
            snapshot = TripAiSnapshot.snapshot(auckland, listOf(auckland, tokyoStop), emptyMap())
            val kept = assertNotNull(snapshot.nodes.firstOrNull { it.id == stop.id })
            assertEquals("Pacific/Auckland", kept.zone)
            assertEquals("Tokyo", kept.place?.name)
            assertNull(kept.place?.tz)
            // The server's own check on an upload: zone == place.tz ?? the parent's zone.
            for (node in snapshot.nodes) {
                val parentZone = snapshot.nodes.firstOrNull { it.id == node.parentId }?.zone
                assertEquals(node.place?.tz ?: parentZone, node.zone)
            }
        } finally {
            TimeZone.setDefault(saved)
        }
    }

    @Test
    fun `crossed out plans are left out and ticked ones kept`() {
        val trip = ClearList(name = "Lisbon", layout = TripLayout.ITINERARY)
        val crossed = Instant.ofEpochSecond(1_800_000_000)
        val plans =
            listOf(
                ListItem(name = "Tram 28"),
                ListItem(name = "Fado night", crossedOutAt = crossed),
                ListItem(name = "Pastéis", isChecked = true),
                ListItem(name = "Ticked and crossed", isChecked = true, crossedOutAt = crossed),
            )
        val names = TripAiSnapshot.snapshot(trip, listOf(trip), mapOf(trip.id to plans)).plans.map { it.name }
        assertEquals(setOf("Tram 28", "Pastéis", "Ticked and crossed"), names.toSet())
    }

    @Test
    fun `the snapshot gives the same answer on ART`() {
        // One answer on the JDK and on ART: the zones the platform knows by name, the local dates in them, and the preview's numbers.
        for (zone in listOf("Europe/Paris", "Pacific/Auckland", "America/New_York", "Asia/Kolkata", "Asia/Tokyo", "UTC", "Etc/GMT+9")) {
            assertTrue(zone in TripAiSnapshot.knownZones, zone)
        }
        for (zone in listOf("GMT+9", "UTC+01:00", "+09:00", "Mars/Olympus", "")) assertFalse(zone in TripAiSnapshot.knownZones, zone)
        val node =
            ClearList(
                id = tripId,
                name = "Kolkata",
                layout = TripLayout.ITINERARY,
                place = Place("Kolkata", null, 22.5726, 88.3639, null, "Asia/Kolkata"),
                // 2027-01-15T20:00:00Z is already the 16th at UTC+05:30.
                eventDate = at("2027-01-15T20:00:00Z"),
                eventEndDate = at("2027-01-17T20:00:00Z"),
            )
        val node0 = TripAiSnapshot.snapshot(node, listOf(node), emptyMap()).nodes.single()
        assertEquals("2027-01-16", node0.startDate)
        assertEquals("2027-01-18", node0.endDate)
        val row = TripAiSnapshot.preview(TripAiSnapshot.snapshot(node, listOf(node), emptyMap()), tripId).single()
        assertEquals("2027-01-16 – 2027-01-18 · Kolkata (22.5726, 88.3639)", row.detail)
        assertEquals(
            "2027-01-15T08:00:00Z",
            com.mwbm.clearlist.core.common.TripAiStamp
                .string(Instant.ofEpochSecond(1_800_000_000, 999_999_999)),
        )
    }
}
