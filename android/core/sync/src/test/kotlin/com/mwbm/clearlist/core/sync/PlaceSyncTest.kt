package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.EventRange
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Places and date ranges on a list's event (holiday plan M4, docs/plans/designs/M4-places-weather.md §1 and the
 * Addendum): the "a place counts only while the text names it" rule, the end's rules, the two merge groups and their
 * wire rules. Ports of iOS `PlaceTests` (ClearlistTests/PlaceTests.swift), under the same names.
 */
class PlaceSyncTest {
    private val sagrada =
        Place(
            name = "Sagrada Família",
            address = "Carrer de Mallorca, 401, Barcelona, Spain",
            latitude = 41.403629,
            longitude = 2.174356,
            appleMapsId = "I6FD7B6A1B8C2D3E4",
            timeZoneId = "Europe/Madrid",
        )

    private fun utc(text: String) = Instant.parse(text)

    private fun list(name: String = "Barcelona") = ClearList(name = name, listType = ListType.PACKING)

    /** A `grocery_lists` row as PostgREST sends it, with [extra] columns appended (PlaceTests.swift:28-34). */
    private fun remoteList(extra: String = ""): RemoteList =
        SyncJson.decodeFromString(
            RemoteList.serializer(),
            """{"id":"${UUID.randomUUID()}","user_id":"${UUID.randomUUID()}","name":"Barcelona","emoji":"🏖️",""" +
                """"list_type":"packing","accent_color_hex":"#FF9500","updated_at":"2026-11-07T09:00:00.123456+00:00"$extra}""",
        )

    private fun fields(list: ClearList) = SyncedListMetadata.from(list)

    private fun fields(remote: RemoteList) = SyncedListMetadata.from(remote)

    /** Port of iOS `PlaceTests.aStructuredPlaceCountsOnlyWhileTheTextNamesIt` (PlaceTests.swift:105-148). */
    @Test
    fun `a structured place counts only while the text names it`() {
        var list = list().copy(place = sagrada)
        assertNull(EventPlace.effective(list)) // no text
        list = list.copy(eventPlace = sagrada.name)
        assertEquals(sagrada, EventPlace.effective(list))
        assertEquals("Europe/Madrid", list.place?.timeZoneId)

        // An older build edits or clears the text: the place no longer counts.
        list = list.copy(eventPlace = "Sagrada Familia")
        assertNull(EventPlace.effective(list))
        list = list.copy(eventPlace = null)
        assertNull(EventPlace.effective(list))
        // Canonically equal isn't equal: the server compares scalars.
        list = list.copy(eventPlace = "Sagrada Fami\u0301lia")
        assertEquals(Normalizer.normalize(sagrada.name, Normalizer.Form.NFD), Normalizer.normalize(list.eventPlace, Normalizer.Form.NFD))
        assertNull(EventPlace.effective(list))

        // A raw place outside the bounds never counts.
        list = list.copy(eventPlace = sagrada.name, place = sagrada.copy(latitude = 95.0))
        assertNull(EventPlace.effective(list))

        // Fitting keeps the pair a pair.
        list =
            list
                .copy(place = Place(name = " Park Güell ", latitude = 41.41449251, longitude = 2.15269731), eventPlace = " Park Güell ")
                .fitServerBounds()
        assertEquals("Park Güell", list.eventPlace)
        assertEquals("Park Güell", list.place?.name)
        assertEquals(41.414493, list.place?.latitude)
        assertEquals("Park Güell", EventPlace.effective(list)?.name)
        // ...and drops a place that can't be bounded, keeping the text.
        list = list.copy(place = list.place!!.copy(longitude = 200.0)).fitServerBounds()
        assertNull(list.place)
        assertEquals("Park Güell", list.eventPlace)
        // Clearing the place clears all six fields (one value on Android; ClearListDaoTest checks the six columns).
        assertNull(fields(list.copy(place = null)).place)
    }

    @Test
    fun `a place the text no longer names is never sent`() {
        val stale = list().copy(place = sagrada, eventPlace = "Sagrada Familia")
        assertNull(fields(stale).place)
        assertEquals("Sagrada Familia", fields(stale).eventPlace)
        assertEquals(SyncedPlace.from(sagrada), fields(list().copy(place = sagrada, eventPlace = sagrada.name)).place)
    }

    /** Port of iOS `PlaceTests.eventEndDropsWithoutAStartOrBeforeIt` (PlaceTests.swift:150-174). */
    @Test
    fun `event end drops without a start or before it`() {
        val start = utc("2026-11-20T09:00:00Z")
        assertNull(ServerBounds.eventEnd(null, start))
        assertNull(ServerBounds.eventEnd(start, null))
        assertNull(ServerBounds.eventEnd(start.minusSeconds(1), start))
        assertEquals(start, ServerBounds.eventEnd(start, start))
        // Whole seconds, as stored: a later sub-second start in the same second still keeps the end.
        assertNotNull(ServerBounds.eventEnd(start.plusMillis(200), start.plusMillis(700)))
        val end = start.plusSeconds(3 * 86_400)
        assertEquals(end, ServerBounds.eventEnd(end, start))
        assertNull(ServerBounds.eventEnd(utc("4001-01-01T00:00:00Z"), start))

        var list = list().copy(eventEndDate = end)
        assertNull(EventRange.effectiveEnd(list)) // no start
        assertNull(fields(list).eventEndAt)
        list = list.copy(eventDate = start)
        assertEquals(end, EventRange.effectiveEnd(list))
        assertEquals(1_795_165_200L + 3 * 86_400, fields(list).eventEndAt)
        // An older build moves the start past the end: the end no longer counts, and fitting drops it.
        list = list.copy(eventDate = end.plusSeconds(60))
        assertNull(EventRange.effectiveEnd(list))
        assertNull(list.fitServerBounds().eventEndDate)
    }

    /** Port of iOS `PlaceTests.endsMoreThan366DaysAfterTheStartAreDropped` (PlaceTests.swift:176-197; Addendum 1). */
    @Test
    fun `ends more than 366 days after the start are dropped`() {
        val start = utc("2026-11-20T09:00:00Z")
        val longest = start.plusSeconds(366L * 86_400)
        assertEquals(longest, ServerBounds.eventEnd(longest, start))
        assertNull(ServerBounds.eventEnd(longest.plusSeconds(1), start))
        assertEquals(366L * 86_400, ServerBounds.eventEndSeconds(366L * 86_400, 0))
        assertNull(ServerBounds.eventEndSeconds(366L * 86_400 + 1, 0))

        // Never sent, and fitted away.
        val list = list("Gap year").copy(eventDate = start, eventEndDate = longest.plusSeconds(1))
        assertNull(fields(list).eventEndAt)
        assertFalse("event_end_at" in fields(list).eventFields())
        assertNull(EventRange.effectiveEnd(list))
        assertNull(list.fitServerBounds().eventEndDate)

        // A remote end that far out reads as none.
        val remote = remoteList(""","event_at":"2026-11-20T09:00:00+00:00","event_end_at":"2027-11-22T09:00:00+00:00"""")
        assertNull(fields(remote).eventEndAt)
    }

    /** Port of iOS `PlaceTests.infiniteTimestampsReadAsAbsent` (PlaceTests.swift:199-216; Addendum 2). */
    @Test
    fun `infinite timestamps read as absent`() {
        for (word in listOf("infinity", "-infinity", "Infinity", "+infinity", " INFINITY ")) {
            assertNull(SupabaseTimestamp.parse(word), word)
        }
        assertNotNull(SupabaseTimestamp.parse("2026-11-20T09:00:00+00:00"))
        val remote = remoteList(""","event_at":"infinity","event_end_at":"-infinity","event_place":"Hall"""")
        val fields = fields(remote)
        assertNull(fields.eventAt)
        assertNull(fields.eventEndAt)
        assertEquals("Hall", fields.eventPlace)
        // An infinite end with a real start is no end either.
        val open = remoteList(""","event_at":"2026-11-20T09:00:00+00:00","event_end_at":"infinity"""")
        assertEquals(1_795_165_200L, fields(open).eventAt)
        assertNull(fields(open).eventEndAt)
        val applied = fields.applyTo(list().copy(eventDate = utc("2026-11-20T09:00:00Z"), eventEndDate = utc("2026-11-23T09:00:00Z")))
        assertNull(applied.eventDate)
        assertNull(applied.eventEndDate)
    }

    /** Port of iOS `PlaceTests.placeAndDatesSyncAsGroupsOnlyOnceSet` (PlaceTests.swift:220-296). */
    @Test
    fun `place and dates sync as groups only once set`() {
        var list = list().copy(eventDate = utc("2026-11-20T09:00:00Z"), eventPlace = "Barcelona")
        val plain = fields(list)
        // Never set: no end and no place columns, in full rows or first pushes.
        assertEquals(setOf("event_at", "event_place"), plain.eventFields().keys)
        assertTrue(
            plain
                .changes(null)
                .keys
                .intersect(setOf("event_end_at", "place_name", "place_lat"))
                .isEmpty(),
        )

        // A date move on a list that never had an end sends the start alone.
        list = list.copy(eventDate = utc("2026-11-21T09:00:00Z"))
        val moved = fields(list)
        assertEquals(setOf("event_at"), moved.changes(plain).keys)
        // A text edit on a list that never had a place sends the text alone.
        list = list.copy(eventPlace = "Barcelona, Spain")
        val renamed = fields(list)
        assertEquals(setOf("event_place"), renamed.changes(moved).keys)

        // An end and a place: each group travels whole.
        list = list.copy(eventEndDate = utc("2026-11-23T18:00:00Z"))
        val dated = fields(list)
        val dates = dated.changes(renamed)
        assertEquals(setOf("event_at", "event_end_at"), dates.keys)
        assertEquals(JsonPrimitive("2026-11-21T09:00:00Z"), dates["event_at"])
        assertEquals(JsonPrimitive("2026-11-23T18:00:00Z"), dates["event_end_at"])

        val noAddress = sagrada.copy(address = null, appleMapsId = null)
        list = list.copy(place = noAddress, eventPlace = noAddress.name)
        val placed = fields(list)
        val pick = placed.changes(dated)
        assertEquals(setOf("event_place", "place_name", "place_lat", "place_lng", "place_address", "place_maps_id", "place_tz"), pick.keys)
        assertEquals(JsonPrimitive("Sagrada Família"), pick["event_place"])
        assertEquals(JsonPrimitive("Sagrada Família"), pick["place_name"])
        assertEquals(JsonPrimitive(41.403629), pick["place_lat"])
        assertEquals(JsonPrimitive(2.174356), pick["place_lng"])
        assertEquals(JsonNull, pick["place_address"])
        assertEquals(JsonNull, pick["place_maps_id"])
        assertEquals(JsonPrimitive("Europe/Madrid"), pick["place_tz"])

        // Full rows carry both groups once set (missing optionals as null).
        val row = SupabaseRows.list(list, userId = null)
        assertEquals(JsonPrimitive("2026-11-23T18:00:00Z"), row["event_end_at"])
        assertEquals(JsonPrimitive("Sagrada Família"), row["place_name"])
        assertEquals(JsonNull, row["place_address"])
        assertEquals(
            setOf(
                "event_at",
                "event_end_at",
                "event_place",
                "place_name",
                "place_lat",
                "place_lng",
                "place_address",
                "place_maps_id",
                "place_tz",
            ),
            placed.eventFields().keys,
        )

        // Only the end moves: the start goes with it.
        list = list.copy(eventEndDate = utc("2026-11-24T18:00:00Z"))
        val longer = fields(list)
        assertEquals(setOf("event_at", "event_end_at"), longer.changes(placed).keys)
        // Clearing the end sends an explicit null.
        list = list.copy(eventEndDate = null)
        val ended = fields(list)
        assertEquals(JsonNull, ended.changes(longer)["event_end_at"])
        assertEquals(JsonPrimitive("2026-11-21T09:00:00Z"), ended.changes(longer)["event_at"])
        // Removing the place sends all six as null, with the text.
        list = list.copy(place = null, eventPlace = null)
        val removed = fields(list)
        val clear = removed.changes(ended)
        assertEquals(JsonNull, clear["event_place"])
        for (column in listOf("place_name", "place_lat", "place_lng", "place_address", "place_maps_id", "place_tz")) {
            assertEquals(JsonNull, clear[column], column)
        }
        // A rename alone never touches the event groups.
        list = list.copy(name = "Barça")
        assertEquals(setOf("name"), fields(list).changes(removed).keys)
        // The applied fields come back as the same snapshot.
        val copy = placed.applyTo(list("Copy"))
        assertEquals(placed.eventEndAt, fields(copy).eventEndAt)
        assertEquals(placed.place?.toPlace(), copy.place)
        assertEquals(placed.eventPlace, copy.eventPlace)
        assertEquals(placed.place?.toPlace(), EventPlace.effective(copy))
    }

    /** Port of iOS `PlaceTests.placeGroupMergesAsAWhole` (PlaceTests.swift:298-337). */
    @Test
    fun `place group merges as a whole`() {
        val list = list().copy(eventDate = utc("2026-11-20T09:00:00Z"), eventPlace = "Barcelona")
        val baseline = fields(list)

        // Here: the text edited (no place). There: a place picked. The local group wins whole.
        val local = fields(list.copy(eventPlace = "Barcelona old town"))
        val remote = baseline.copy(eventPlace = sagrada.name, place = SyncedPlace.from(sagrada))
        val merged = remote.merging(local, baseline)
        assertEquals("Barcelona old town", merged.eventPlace)
        assertNull(merged.place)

        // Here: an end. There: a new start. The local dates win whole.
        val withEnd = baseline.copy(eventEndAt = baseline.eventAt!! + 3 * 86_400)
        val moved = baseline.copy(eventAt = baseline.eventAt + 7 * 86_400)
        val dates = moved.merging(withEnd, baseline)
        assertEquals(baseline.eventAt, dates.eventAt)
        assertEquals(withEnd.eventEndAt, dates.eventEndAt)

        // Untouched groups take the server's: its place pick lands with its text.
        val pick = remote.merging(withEnd, baseline)
        assertEquals(sagrada.name, pick.eventPlace)
        assertEquals(SyncedPlace.from(sagrada), pick.place)
        assertEquals(withEnd.eventEndAt, pick.eventEndAt)

        // Through the journal: the pending edit is sent as its whole group.
        val journal = ListMetadataJournal()
        journal.receive(baseline, baseline, list.id)
        journal.record(local, list.id)
        journal.receive(remote, local, list.id)
        val patch = journal.pending[list.id.toString()]?.let { it.fields.changes(it.baseline) } ?: JsonObject(emptyMap())
        assertEquals(JsonPrimitive("Barcelona old town"), patch["event_place"])
        assertEquals(JsonNull, patch["place_name"])
    }

    /** Port of iOS `PlaceTests.remoteListsCarryPlacesAndOlderServersSendNone` (PlaceTests.swift:339-366). */
    @Test
    fun `remote lists carry places and older servers send none`() {
        val full =
            remoteList(
                ""","event_at":"2026-11-20T09:00:00+00:00","event_end_at":"2026-11-23T18:00:00.000000+00:00",""" +
                    """"event_place":"Sagrada Família","place_name":"Sagrada Família","place_address":"Carrer de Mallorca, 401",""" +
                    """"place_lat":41.403629,"place_lng":2.174356,"place_maps_id":"I6FD7B6A1B8C2D3E4","place_tz":"Europe/Madrid"""",
            )
        val fields = fields(full)
        assertEquals(1_795_165_200L, fields.eventAt)
        assertEquals(1_795_165_200L + 3 * 86_400 + 9 * 3600, fields.eventEndAt)
        assertEquals(sagrada.copy(address = "Carrer de Mallorca, 401"), fields.place?.toPlace())
        val list = fields.applyTo(list())
        assertEquals("Europe/Madrid", EventPlace.effective(list)?.timeZoneId)
        assertEquals(utc("2026-11-23T18:00:00Z"), EventRange.effectiveEnd(list))

        // A server before 20261107140000, explicit nulls, a half place and an end before the start: none.
        val older = fields(remoteList(""","event_at":"2026-11-20T09:00:00+00:00","event_place":"Hall""""))
        assertNull(older.eventEndAt)
        assertNull(older.place)
        assertNull(fields(remoteList(""","event_end_at":null,"place_name":null,"place_lat":null,"place_lng":null,"place_tz":null""")).place)
        assertNull(fields(remoteList(""","event_place":"Hall","place_name":"Hall","place_lat":51.5""")).place)
        assertNull(fields(remoteList(""","event_at":"2026-11-20T09:00:00Z","event_end_at":"2026-11-19T09:00:00Z"""")).eventEndAt)
        assertNull(fields(remoteList(""","event_end_at":"2026-11-19T09:00:00Z"""")).eventEndAt)
    }

    /** Port of iOS `PlaceTests.remotePlacesAreBoundedSoTheyDontEcho` (PlaceTests.swift:368-393). */
    @Test
    fun `remote places are bounded so they don't echo`() {
        var list = list()
        val journal = ListMetadataJournal()
        list = journal.receive(fields(remoteList()), fields(list), list.id).applyTo(list)
        journal.record(fields(list), list.id)
        assertTrue(journal.pending.isEmpty())

        // Another writer stored 8 decimals and a Maps ID this app drops: bounded on receive, so applying it is no edit.
        val precise =
            remoteList(
                ""","event_place":"Sagrada Família","place_name":"Sagrada Família","place_lat":41.40362949,"place_lng":2.17435551,""" +
                    """"place_maps_id":"bad id","place_tz":"Europe/Madrid"""",
            )
        val fields = fields(precise)
        assertEquals(41.403629, fields.place?.latitude)
        assertEquals(2.174356, fields.place?.longitude)
        assertNull(fields.place?.appleMapsId)
        assertEquals("Europe/Madrid", fields.place?.timeZoneId)
        list = journal.receive(fields, fields(list), list.id).applyTo(list)
        assertEquals(41.403629, list.place?.latitude)
        journal.record(fields(list), list.id)
        list = list.fitServerBounds()
        journal.record(fields(list), list.id)
        assertTrue(journal.pending.isEmpty())
        assertEquals("Sagrada Família", EventPlace.effective(list)?.name)
    }
}
