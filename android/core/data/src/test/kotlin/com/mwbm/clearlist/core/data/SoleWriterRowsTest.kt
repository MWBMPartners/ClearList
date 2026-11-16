package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.sync.ItemAttribution
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `SoleWriterRowsTests` (ios/ClearlistTests/SoleWriterRowsTests.swift): the rows only their owner writes,
 * the personal backup and the first share (API_CONTRACT §5.2, §8, invariant 15; SYNC_SPEC §2.4), share ids, so each sends
 * every optional column, null when unset, and a value cleared after a backup can't survive on the server and come back
 * once the list is shared. A shared list's other full rows still leave unset columns out. No network: [Server] is
 * PostgREST's merge-duplicates upsert over a map.
 */
class SoleWriterRowsTest {
    /**
     * Two tables as a merge-duplicates upsert leaves them: an existing row keeps every column the body leaves out. Rows go
     * in column groups, as `SupabaseRest.upsertListRows` / `upsertListItemRows` send them.
     */
    private class Server {
        val lists = mutableMapOf<String, Map<String, JsonElement>>()
        val items = mutableMapOf<String, Map<String, JsonElement>>()

        /** What the personal backup sends for [list]. */
        fun backUp(
            list: ClearList,
            listItems: List<ListItem>,
        ) {
            val snapshot = PersonalBackup.Snapshot.of(list, listItems, "user-1")
            upsert(listOf(snapshot.list), lists)
            upsert(snapshot.items, items)
        }

        /** What `shareList` sends for [list]: its row, then every item's first push. */
        fun share(
            list: ClearList,
            listItems: List<ListItem>,
        ) {
            upsert(listOf(SupabaseRows.list(list, "user-1", soleWriter = true)), lists)
            upsert(listItems.map { ItemAttribution.firstPushRow(it, list.id, "user-1", "Xavier", soleWriter = true).second }, items)
        }

        fun item(item: ListItem): Map<String, JsonElement> = items[item.id.toString()].orEmpty()

        fun list(list: ClearList): Map<String, JsonElement> = lists[list.id.toString()].orEmpty()

        private fun upsert(
            bodies: List<JsonObject>,
            table: MutableMap<String, Map<String, JsonElement>>,
        ) {
            for (group in SupabaseRows.columnGroups(bodies)) {
                assertEquals(1, group.map { it.keys }.toSet().size)
                for (body in group) {
                    val id =
                        body
                            .getValue("id")
                            .jsonPrimitive.content
                            .lowercase()
                    table[id] = table[id].orEmpty() + body + ("updated_at" to JsonPrimitive("2026-11-07T10:00:00Z"))
                }
            }
        }
    }

    /** The row as the next pull reads it. */
    private fun remoteItem(row: Map<String, JsonElement>): RemoteListItem = SyncJson.decodeFromString(JsonObject(row).toString())

    private fun remoteList(row: Map<String, JsonElement>): RemoteList = SyncJson.decodeFromString(JsonObject(row).toString())

    /** iOS `soleWriterRowsSendEveryOptionalColumnAndSharedRowsOnlyWhatIsSet` (SoleWriterRowsTests.swift:76-118). */
    @Test
    fun `sole writer rows send every optional column and shared rows only what is set`() {
        val list = ClearList(name = "Groceries")
        val item = ListItem(name = "Milk")
        val shared = SupabaseRows.item(item, list.id, "user-1")
        val sole = SupabaseRows.item(item, list.id, "user-1", soleWriter = true)
        // M5 adds the plan columns (20261107150000), which ROLLOUT pushes before the apps ship trips (SoleWriterRowsTests.swift `soleWriterRowsSendEveryOptionalColumnAndSharedRowsOnlyWhatIsSet`).
        val optional =
            listOf(
                "assignee_id",
                "assignee_name",
                "due_at",
                "link",
                "crossed_out_at",
                "crossed_out_by",
                "start_at",
                "end_at",
                "duration_minutes",
                "day_date",
                "place_name",
                "place_address",
                "place_lat",
                "place_lng",
                "place_maps_id",
                "place_tz",
                "booking_ref",
                "cost_minor",
                "currency",
                "travel_mode_to_next",
                // M9e adds the link price group (20261107200100), which ROLLOUT pushes before either app ships.
                "link_price_minor",
                "link_price_currency",
                "link_price_at",
                "link_price_key",
            )
        assertEquals(optional, SyncedItemFields.OPTIONAL_COLUMNS)
        for (column in optional) {
            assertFalse(column in shared, column)
            assertEquals(JsonNull, sole[column], column)
        }
        // Nothing else changes, and no server-owned column is sent.
        assertEquals(shared.keys, sole.keys - optional.toSet())
        for (key in listOf("updated_at", "created_at", "version", "last_modified_by", "last_modified_at", "deleted_at")) {
            assertNull(sole[key], key)
        }
        // A set value is the value, as in the shared row.
        val crossed = SupabaseRows.item(item.copy(link = KETTLE).withCrossedOut(true, null, NINE_AM), list.id, "user-1", soleWriter = true)
        assertEquals(JsonPrimitive(KETTLE), crossed["link"])
        assertEquals(JsonPrimitive("2026-11-07T09:00:00Z"), crossed["crossed_out_at"])
        assertEquals(JsonNull, crossed["crossed_out_by"])
        assertEquals(JsonNull, crossed["due_at"])
        assertEquals(JsonNull, crossed["assignee_id"])

        // The list row: every event column, null when unset; the shared row none.
        val listRow = SupabaseRows.list(list, "user-1", soleWriter = true)
        for (column in EVENT_COLUMNS) {
            assertEquals(JsonNull, listRow[column], column)
            assertFalse(column in SupabaseRows.list(list, "user-1"), column)
        }
        val dated = list.copy(eventDate = NINE_AM)
        assertEquals(JsonPrimitive("2026-11-07T09:00:00Z"), SupabaseRows.list(dated, "user-1", soleWriter = true)["event_at"])
        // Every one of a sole writer's rows has the same keys: one bulk body.
        assertEquals(listRow.keys, SupabaseRows.list(dated, "user-1", soleWriter = true).keys)
    }

    /**
     * iOS `aCrossOutRestoredBeforeSharingIsNotCrossedOutOnTheServer` (SoleWriterRowsTests.swift:120-161), the M2 review's
     * scenario: crossed out on a personal list, backed up, restored, then shared. Before, the backup and the first share
     * left the pair out, the stale `crossed_out_at` survived, and the sharer's next pull (its baseline was the local copy)
     * brought it back for every member.
     */
    @Test
    fun `a cross out restored before sharing is not crossed out on the server`() {
        val list = ClearList(name = "Groceries")
        val server = Server()

        var milk = ListItem(name = "Milk").toggledCrossedOut(list, "Xavier", NINE_AM)
        // The app was foregrounded.
        server.backUp(list, listOf(milk))
        assertEquals(JsonPrimitive("2026-11-07T09:00:00Z"), server.item(milk)["crossed_out_at"])
        milk = milk.toggledCrossedOut(list, "Xavier", NINE_AM.plusSeconds(60))
        assertFalse(milk.isCrossedOut)

        // Shared before the next backup: the first share clears it.
        server.share(list, listOf(milk))
        assertEquals(JsonNull, server.item(milk)["crossed_out_at"])
        assertEquals(JsonNull, server.item(milk)["crossed_out_by"])
        // The sharer's baseline is what it sent; the next pull keeps it restored.
        val baseline = SyncedItemFields.from(milk)
        val pulled = SyncedItemFields.from(remoteItem(server.item(milk)), fallback = milk)
        val merged = pulled.merging(SyncedItemFields.from(milk), since = baseline)
        assertNull(merged.crossedOutAt)
        assertNull(merged.crossedOutBy)
        val applied = merged.applyTo(milk)
        assertFalse(applied.isCrossedOut)
        assertTrue(applied.isOpen)

        // A backup after the restore clears it too, before any share.
        val bread = ListItem(name = "Bread").withCrossedOut(true, null, NINE_AM)
        server.backUp(list, listOf(milk, bread))
        server.backUp(list, listOf(milk, bread.withCrossOutCleared()))
        assertEquals(JsonNull, server.item(bread)["crossed_out_at"])
    }

    /** iOS `aLinkDueDateOrAssigneeClearedBeforeSharingIsClearedOnTheServer` (SoleWriterRowsTests.swift:163-192). */
    @Test
    fun `a link due date or assignee cleared before sharing is cleared on the server`() {
        val list = ClearList(name = "Party")
        val cake = ListItem(name = "Cake", link = KETTLE, dueDate = NINE_AM, assignedTo = "Lily")
        val server = Server()
        server.backUp(list, listOf(cake))
        assertEquals(JsonPrimitive(KETTLE), server.item(cake)["link"])
        assertEquals(JsonPrimitive("2026-11-07T09:00:00Z"), server.item(cake)["due_at"])
        assertEquals(JsonPrimitive("Lily"), server.item(cake)["assignee_name"])

        val cleared = cake.copy(link = null, dueDate = null, assignedTo = null, assignedToUserId = null)
        server.share(list, listOf(cleared))
        for (column in listOf("link", "due_at", "assignee_id", "assignee_name")) {
            assertEquals(JsonNull, server.item(cake)[column], column)
        }
        val baseline = SyncedItemFields.from(cleared)
        val pulled = SyncedItemFields.from(remoteItem(server.item(cake)), fallback = cleared)
        val merged = pulled.merging(SyncedItemFields.from(cleared), since = baseline)
        assertNull(merged.link)
        assertNull(merged.dueAt)
        assertNull(merged.assigneeId)
        assertNull(merged.assigneeName)
        assertEquals(baseline, merged)
    }

    /** iOS `anEventClearedBeforeSharingIsClearedOnTheServer` (SoleWriterRowsTests.swift:255-285). */
    @Test
    fun `an event cleared before sharing is cleared on the server`() {
        val sagrada = Place("Sagrada Família", "C/ de Mallorca, 401", 41.403629, 2.174356, "I6FD7682FE7B8E2F2", "Europe/Madrid")
        val list =
            ClearList(
                name = "Barcelona",
                eventDate = NINE_AM,
                eventEndDate = NINE_AM.plusSeconds(3 * 86_400),
                eventPlace = sagrada.name,
                place = sagrada,
            )
        val server = Server()
        server.backUp(list, emptyList())
        assertEquals(JsonPrimitive("Sagrada Família"), server.list(list)["event_place"])
        assertEquals(JsonPrimitive("Sagrada Família"), server.list(list)["place_name"])
        assertEquals(JsonPrimitive("2026-11-07T09:00:00Z"), server.list(list)["event_at"])
        assertEquals(JsonPrimitive("2026-11-10T09:00:00Z"), server.list(list)["event_end_at"])

        val cleared = list.copy(eventDate = null, eventEndDate = null, eventPlace = null, place = null)
        server.share(cleared, emptyList())
        for (column in EVENT_COLUMNS) {
            assertEquals(JsonNull, server.list(list)[column], column)
        }
        // The sharer's baseline is what it sent (`shareList`); the next pull keeps it cleared.
        val sent = SyncedListMetadata.from(cleared)
        val pulled = SyncedListMetadata.from(remoteList(server.list(list)))
        assertEquals(sent, pulled)
        assertEquals(sent, pulled.merging(SyncedListMetadata.from(cleared), sent))
    }

    /** A cleared end date alone (M4): the start stays, so only `event_end_at` goes null on the server. */
    @Test
    fun `an end date cleared before sharing is cleared on the server`() {
        val list = ClearList(name = "Barcelona", eventDate = NINE_AM, eventEndDate = NINE_AM.plusSeconds(3 * 86_400))
        val server = Server()
        server.backUp(list, emptyList())
        server.share(list.copy(eventEndDate = null), emptyList())
        assertEquals(JsonNull, server.list(list)["event_end_at"])
        assertEquals(JsonPrimitive("2026-11-07T09:00:00Z"), server.list(list)["event_at"])
    }

    /** A cleared place alone (M4): all six `place_*` go null together, the text with them. */
    @Test
    fun `a place cleared before sharing is cleared on the server`() {
        val place = Place("Tate Modern", null, 51.5076, -0.0994, null, "Europe/London")
        val list = ClearList(name = "London", eventDate = NINE_AM, eventPlace = place.name, place = place)
        val server = Server()
        server.backUp(list, emptyList())
        assertEquals(JsonPrimitive("Europe/London"), server.list(list)["place_tz"])
        server.share(list.copy(eventPlace = null, place = null), emptyList())
        for (column in listOf("event_place", "place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz")) {
            assertEquals(JsonNull, server.list(list)[column], column)
        }
    }

    private companion object {
        /** Every event column a sole-writer list row carries (ServicesListMetadataJournal.swift:142-153). */
        val EVENT_COLUMNS =
            listOf(
                "event_at",
                "event_end_at",
                "event_place",
                "place_name",
                "place_address",
                "place_lat",
                "place_lng",
                "place_maps_id",
                "place_tz",
            )

        const val KETTLE = "https://www.johnlewis.com/kettle/p123"

        /** 2026-11-07T09:00:00Z. */
        val NINE_AM: Instant = Instant.ofEpochSecond(1_794_042_000)
    }
}
