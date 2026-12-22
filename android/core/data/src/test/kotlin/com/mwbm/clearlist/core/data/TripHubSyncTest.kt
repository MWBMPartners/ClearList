package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.PermanentListCycle
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.featureslogic.cancelBy
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.featureslogic.withCancelBy
import com.mwbm.clearlist.core.featureslogic.withTripBudget
import com.mwbm.clearlist.core.featureslogic.withTripTravellers
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.SyncedTrip
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the trip hub stores (20261228100000; docs/API_CONTRACT.md §18): rows and patches without its fields are V1's, its
 * fields sync and clear, and a row that doesn't name one leaves it. Ports of iOS `TripHubSyncTests`.
 */
class TripHubSyncTest {
    private val listId = UUID.randomUUID()

    private fun row(
        item: ListItem,
        soleWriter: Boolean = false,
    ) = SupabaseRows.item(item, listId, "u", soleWriter)

    private fun row(
        list: ClearList,
        soleWriter: Boolean = false,
    ) = SupabaseRows.list(list, "u", soleWriter = soleWriter)

    private fun remoteItem(row: Map<String, JsonElement>): RemoteListItem =
        SyncJson.decodeFromString(JsonObject(row + ("updated_at" to JsonPrimitive("2026-12-28T10:00:00Z"))).toString())

    private fun remote(
        row: Map<String, JsonElement>,
        leavingOut: Set<String> = emptySet(),
    ): SyncedListMetadata {
        val full = LIST_COLUMNS.associateWith { JsonNull } + mapOf("updated_at" to JsonPrimitive("2026-12-28T10:00:00Z")) + row
        return SyncedListMetadata.from(SyncJson.decodeFromString<RemoteList>(JsonObject(full - leavingOut).toString()))
    }

    private fun ListMetadataJournal.pull(
        list: ClearList,
        remote: SyncedListMetadata,
    ) = receive(remote, SyncedListMetadata.from(list), list.id).applyTo(list)

    @Test
    fun `without its fields every row and patch is V1's`() {
        val item = ListItem(name = "Milk")
        for (sole in listOf(false, true)) assertTrue("cancel_by" !in row(item, sole))
        for (list in listOf(tripList(), ClearList(name = "Shop"))) {
            for (sole in listOf(false, true)) assertTrue(LIST_COLUMNS.none { it in row(list, sole) })
            val renamed = SyncedListMetadata.from(list.copy(name = "Renamed"))
            assertEquals(setOf("name"), renamed.changes(SyncedListMetadata.from(list)).keys)
            // Taking away what it never had marks nothing.
            assertEquals(list, list.withTripTravellers(null).withTripBudget(null))
        }
        // Only a trip has them: a plain list that was one sends none.
        assertTrue("travellers" !in row(ClearList(name = "Was a trip", travellers = 2)))
    }

    @Test
    fun `a cancel-by date is sent whole, cleared, and kept when unreadable`() {
        val item = ListItem(name = "Hotel")
        val said = BookingSaid(BookingFacts(type = "hotel", place = "Rome"), 5)
        val booked = item.withCancelBy(StoredCancelBy.parse(DEADLINE)).copy(bookingSaidJson = said.text)
        // What the confirmation said never leaves the device.
        val patch = SyncedItemFields.from(booked).changes(SyncedItemFields.from(item))
        assertEquals(mapOf<String, JsonElement>("cancel_by" to JsonPrimitive(DEADLINE)), patch.toMap())
        val sole = row(booked, soleWriter = true)
        assertEquals(JsonPrimitive(DEADLINE), sole["cancel_by"])
        assertTrue(sole.values.none { "facts" in it.toString() })
        // A zone this device doesn't know: kept as it came, and shown as none.
        val mars = "2027-04-20 18:00 Mars/Olympus"
        val received = SyncedItemFields.from(remoteItem(sole + ("cancel_by" to JsonPrimitive(mars))), booked).applyTo(booked)
        assertEquals(mars, received.cancelByText)
        assertNull(received.cancelBy)
        assertEquals(said, received.bookingSaid)
        // Taken away: a null for the PATCH, and on the owner's own row.
        val cleared = received.withCancelBy(null)
        assertEquals(JsonNull, SyncedItemFields.from(cleared).changes(SyncedItemFields.from(received))["cancel_by"])
        assertEquals(JsonNull, row(cleared, soleWriter = true)["cancel_by"])
        assertTrue("cancel_by" !in row(cleared))
        // Not the server's shape: never sent.
        for (bad in listOf(
            "soon",
            "2027-04-20",
            "$DEADLINE\n",
            "2027-04-20 18:00 Europe/Rome guessed",
        )) {
            assertNull(ServerBounds.cancelBy(bad))
        }
        // A copy keeps both, as it keeps the reference.
        val copy = PermanentListCycle.copyOf(booked)
        assertEquals(booked.cancelByText to booked.bookingSaidJson, copy.cancelByText to copy.bookingSaidJson)
        // A journal from before it.
        val fields = SyncedItemFields.from(item)
        val journal = SyncJson.encodeToJsonElement(SyncedItemFields.serializer(), fields) as JsonObject
        assertEquals(fields, SyncJson.decodeFromJsonElement(SyncedItemFields.serializer(), JsonObject(journal - "cancelBy")))
    }

    @Test
    fun `two people's edits merge field by field`() {
        val journal = ListMetadataJournal()
        val list = assertNotNull(tripList().withTripTravellers(2).withTripBudget(TripHubMoney(100_000, "EUR"))).copy(stayDraftJson = "a")
        val server = row(list)
        assertTrue(server.keys.containsAll(LIST_COLUMNS))
        journal.pull(list, remote(server))
        // Here: three travellers. There: another budget and draft.
        val theirs =
            server +
                mapOf(
                    "project_budget_minor" to JsonPrimitive(90_000),
                    "project_budget_currency" to JsonPrimitive("GBP"),
                    "stay_draft" to JsonPrimitive("b"),
                )
        val merged = journal.pull(list.withTripTravellers(3), remote(theirs))
        assertEquals(3, merged.travellers)
        assertEquals(TripHubMoney(90_000, "GBP"), merged.tripBudget)
        assertEquals("b", merged.stayDraftJson)
        val entry = assertNotNull(journal.pending[list.id.toString()])
        assertEquals(mapOf<String, JsonElement>("travellers" to JsonPrimitive(3)), entry.fields.changes(entry.baseline).toMap())
        // Someone takes the budget away: it goes here too.
        val none = mapOf("travellers" to JsonPrimitive(3), "project_budget_minor" to JsonNull, "project_budget_currency" to JsonNull)
        assertNull(journal.pull(merged, remote(theirs + none)).tripBudget)
        assertTrue(journal.pending.isEmpty())
    }

    @Test
    fun `a row that doesn't name a field leaves it`() {
        val journal = ListMetadataJournal()
        val list = tripList().withTripTravellers(2).copy(stayDraftJson = "draft")
        journal.pull(list, remote(row(list)))
        // Realtime leaves out a long draft that didn't change.
        val row = row(list) + ("name" to JsonPrimitive("Rome"))
        val renamed = journal.pull(list, remote(row, setOf("stay_draft")))
        assertEquals(list.copy(name = "Rome"), renamed)
        assertTrue(journal.pending.isEmpty())
        assertEquals(SyncedTrip(travellers = 2, stayDraft = "draft"), journal.acknowledged[list.id.toString()]?.trip)
        // A server without the columns.
        assertEquals(renamed, journal.pull(renamed, remote(row, LIST_COLUMNS)))
        assertTrue(journal.pending.isEmpty())
        // The first pull after an update, with nothing acknowledged yet.
        assertEquals(renamed, ListMetadataJournal().pull(renamed, remote(row, setOf("stay_draft"))))
        // A journal from before them.
        val fields = SyncedListMetadata.from(tripList())
        val before = SyncJson.encodeToJsonElement(SyncedListMetadata.serializer(), fields) as JsonObject
        assertEquals(fields, SyncJson.decodeFromJsonElement(SyncedListMetadata.serializer(), JsonObject(before - "trip")))
    }

    @Test
    fun `cleared fields are cleared on the owner's own row`() {
        val had = assertNotNull(tripList().withTripTravellers(2).withTripBudget(TripHubMoney(5, "EUR"))).copy(stayDraftJson = "draft")
        val cleared = assertNotNull(had.withTripTravellers(null).withTripBudget(null)).copy(stayDraftJson = "")
        val nulls = LIST_COLUMNS.associateWith { JsonNull }
        assertEquals(nulls, row(cleared, soleWriter = true).filterKeys { it in LIST_COLUMNS })
        assertEquals(nulls, SyncedListMetadata.from(cleared).changes(SyncedListMetadata.from(had)).toMap())
        // A shared list's full row can land on another member's: no nulls.
        assertTrue(LIST_COLUMNS.none { it in row(cleared) })
        // The next pull doesn't undo the marks.
        assertEquals(cleared, SyncedListMetadata.from(cleared).applyTo(cleared))
        // Out of bounds: refused.
        assertNull(had.withTripBudget(TripHubMoney(-1, "GBP")))
        assertNull(had.withTripBudget(TripHubMoney(1, "pounds")))
    }

    private companion object {
        const val DEADLINE = "2027-04-20 18:00 Europe/Rome assumed"
        val LIST_COLUMNS = setOf("travellers", "stay_draft", "project_budget_minor", "project_budget_currency")
    }
}
