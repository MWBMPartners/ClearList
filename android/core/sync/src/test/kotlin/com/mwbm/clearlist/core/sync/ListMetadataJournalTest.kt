package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.Place
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The list-metadata journal on disk across app versions (SYNC_SPEC §5.2). */
class ListMetadataJournalTest {
    /**
     * Port of iOS `PlaceTests.journalEntriesWithoutPlacesStillDecode` (ClearlistTests/PlaceTests.swift:395-415): a journal
     * written before M4 (as `SyncJson` stored it) decodes with no end and no place, and sends only its own columns; one
     * with them round-trips.
     */
    @Test
    fun `journal entries without places still decode`() {
        val id = UUID.randomUUID()
        val older =
            """{"pending":{"$id":{"fields":{"name":"Party","emoji":"🎉","accentColorHex":"#FF2D55",""" +
                """"eventAt":1795165200,"eventPlace":"Hall"},"baseline":{"name":"Party","emoji":"🎉","accentColorHex":"#FF2D55"},""" +
                """"revision":"${UUID.randomUUID()}"}},"acknowledged":{"$id":{"name":"Party","emoji":"🎉","accentColorHex":"#FF2D55"}}}"""
        val journal = SyncJson.decodeFromString(ListMetadataJournal.serializer(), older)
        val entry = assertNotNull(journal.pending[id.toString()])
        assertNull(entry.fields.eventEndAt)
        assertNull(entry.fields.place)
        assertEquals("Hall", entry.fields.eventPlace)
        assertEquals(setOf("event_at", "event_place"), entry.fields.changes(entry.baseline).keys)

        // And a journal with them round-trips.
        val sagrada =
            Place(
                name = "Sagrada Família",
                address = "Carrer de Mallorca, 401, Barcelona, Spain",
                latitude = 41.403629,
                longitude = 2.174356,
                appleMapsId = "I6FD7B6A1B8C2D3E4",
                timeZoneId = "Europe/Madrid",
            )
        val fields = entry.fields.copy(eventEndAt = 1_795_165_200L + 86_400, place = SyncedPlace.from(sagrada))
        val decoded =
            SyncJson.decodeFromString(
                SyncedListMetadata.serializer(),
                SyncJson.encodeToString(SyncedListMetadata.serializer(), fields),
            )
        assertEquals(fields, decoded)
        val written = SyncJson.encodeToString(ListMetadataJournal.serializer(), journal)
        assertEquals(entry, SyncJson.decodeFromString(ListMetadataJournal.serializer(), written).pending[id.toString()])
    }
}
