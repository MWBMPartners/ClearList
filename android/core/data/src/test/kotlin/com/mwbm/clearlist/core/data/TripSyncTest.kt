package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.isTreeRefusal
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.OfflineItemJournal
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.RemoteListShape
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.SyncedPlace
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val OWNER = "11111111-1111-1111-1111-111111111111"

private fun lower(id: UUID) = id.toString()

private fun instant(iso: String): Instant = SupabaseTimestamp.parse(iso)!!

private fun seconds(iso: String): Long = ServerBounds.epochSeconds(instant(iso))

/** A `grocery_lists` row of a tree as PostgREST sends it (iOS TripSyncTests.swift:33-44). */
internal fun treeRow(
    id: UUID,
    parent: UUID?,
    root: UUID?,
    deleted: Boolean = false,
    name: String = "Stop",
    extra: Map<String, JsonElement> = emptyMap(),
): RemoteList {
    val json =
        buildMap<String, JsonElement> {
            put("id", JsonPrimitive(lower(id)))
            put("user_id", JsonPrimitive(OWNER))
            put("name", JsonPrimitive(name))
            put("emoji", JsonPrimitive("🧭"))
            put("list_type", JsonPrimitive("general"))
            put("accent_color_hex", JsonPrimitive("#2DD4BF"))
            put("updated_at", JsonPrimitive("2026-11-12T10:00:00.123456+00:00"))
            put("layout", JsonPrimitive("itinerary"))
            parent?.let { put("parent_list_id", JsonPrimitive(lower(it))) }
            root?.let { put("root_list_id", JsonPrimitive(lower(it))) }
            if (deleted) put("deleted_at", JsonPrimitive("2026-11-12T09:00:00+00:00"))
            putAll(extra)
        }
    return SyncJson.decodeFromJsonElement(RemoteList.serializer(), JsonObject(json))
}

internal fun tripList(
    name: String = "Italy",
    shared: Boolean = false,
    role: ShareRole = ShareRole.OWNER,
): ClearList {
    val list = ClearList(name = name, emoji = "🧭", accentColorHex = "#2DD4BF", layout = TripLayout.ITINERARY, backupAccountScope = "acct")
    return if (shared) list.copy(isSharedRemotely = true, sharedAccountScope = "acct", shareRole = role, shareOwnerId = OWNER) else list
}

internal fun stopList(
    name: String = "Stop",
    under: ClearList,
    order: Int? = null,
): ClearList =
    TripTreeEdits.inheritSharing(
        ClearList(
            name = name,
            emoji = "🧭",
            layout = TripLayout.ITINERARY,
            parentListId = under.id,
            rootListId = under.treeRootId,
            sortOrderInParent = order,
        ).filedUnderTrip(),
        under,
    )

private val PLAN_KEYS =
    listOf(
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
    )

// Five columns since list groups (docs/groups/DESIGN.md D15).
private val STRUCTURE_KEYS = setOf("layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "group_id")

/**
 * Trips in sync (holiday plan M5, docs/plans/designs/M5-trips.md §1.7, §4, §4.11): plan fields as merge groups, the
 * owner-only structure group, row batches parents first, the tree pull's plan, one realtime channel per tree, lifecycle
 * reaching every stop, refusals that snap back or detach, and the backup of trees. No network and no configured engine:
 * the decisions are pure ([TripTreeSync], the journals, the row builders). Ports of iOS `TripSyncTests`
 * (ClearlistTests/TripSyncTests.swift), under the same names. Android's models are immutable: where iOS reads a model an
 * edit mutated, these read the copy the edit returned.
 */
class TripSyncTest {
    private val rome = Place("Rome", "Lazio, Italy", 41.893, 12.483, null, "Europe/Rome")
    private val colosseum = Place("Colosseum", null, 41.890210, 12.492231, null, "Europe/Rome")

    private fun planKeysIn(body: JsonObject) = PLAN_KEYS.filter { it in body }.toSet()

    // Plan fields (§1.7)

    /** iOS `planFieldsSyncAsGroupsOnlyOnceSet` (TripSyncTests.swift:79-120). */
    @Test
    fun `plan fields sync as groups only once set`() {
        val item = ListItem(name = "Colosseum")
        val unset = SyncedItemFields.from(item).fullBodyFields()
        for (key in PLAN_KEYS) assertNull(unset[key], key)

        var body = SyncedItemFields.from(item.copy(dayDate = "2026-06-02")).fullBodyFields()
        assertEquals(JsonPrimitive("2026-06-02"), body["day_date"])
        assertEquals(JsonNull, body["start_at"])
        assertEquals(JsonNull, body["end_at"])
        assertEquals(JsonNull, body["duration_minutes"])
        assertEquals(setOf("start_at", "end_at", "duration_minutes", "day_date"), planKeysIn(body))

        body = SyncedItemFields.from(item.copy(startAt = instant("2026-06-02T08:30:00Z"), durationMinutes = 90)).fullBodyFields()
        assertEquals(JsonPrimitive("2026-06-02T08:30:00Z"), body["start_at"])
        assertEquals(JsonPrimitive(90), body["duration_minutes"])
        assertEquals(JsonNull, body["day_date"])

        body = SyncedItemFields.from(ListItem(name = "Lunch", place = colosseum)).fullBodyFields()
        assertEquals(setOf("place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz"), planKeysIn(body))
        assertEquals(JsonNull, body["place_address"])
        assertEquals(JsonPrimitive("Europe/Rome"), body["place_tz"])

        body = SyncedItemFields.from(ListItem(name = "Tickets", costMinor = 1_800, currency = "EUR")).fullBodyFields()
        assertEquals(setOf("cost_minor", "currency"), planKeysIn(body))
        assertEquals(JsonPrimitive(1_800L), body["cost_minor"])
        assertEquals(JsonPrimitive("EUR"), body["currency"])

        body = SyncedItemFields.from(ListItem(name = "Train", bookingRef = "PNR 7XK2", travelModeToNext = "walk")).fullBodyFields()
        assertEquals(setOf("booking_ref", "travel_mode_to_next"), planKeysIn(body))

        // A sole-writer row (first share, backup) names every one of them, null when unset.
        val sole = SupabaseRows.item(ListItem(name = "Milk"), UUID.randomUUID(), OWNER, soleWriter = true)
        for (key in PLAN_KEYS) assertEquals(JsonNull, sole[key], key)
    }

    /** iOS `planGroupsMergeAsWholes` (TripSyncTests.swift:122-158). */
    @Test
    fun `plan groups merge as wholes`() {
        val item =
            ListItem(
                name = "Colosseum",
                dayDate = "2026-06-02",
                startAt = instant("2026-06-02T08:30:00Z"),
                durationMinutes = 90,
                bookingRef = "AB12",
            )
        val base = SyncedItemFields.from(item)

        // Here: moved to 3 June, still 10:30 in Rome.
        val local = SyncedItemFields.from(item.copy(dayDate = "2026-06-03", startAt = instant("2026-06-03T08:30:00Z")))
        // Elsewhere, meanwhile: the time on 2 June changed.
        val remote = base.copy(startAt = seconds("2026-06-02T12:00:00Z"), durationMinutes = 60)
        val merged = remote.merging(local, base)
        assertEquals("2026-06-03", merged.dayDate)
        assertEquals(local.startAt, merged.startAt)
        assertEquals(90, merged.durationMinutes)
        assertEquals(setOf("start_at", "end_at", "duration_minutes", "day_date"), merged.changes(remote).keys)

        // A remote place pick applies beside a local booking edit.
        val placed = base.copy(place = SyncedPlace.from(colosseum))
        val booked = base.copy(bookingRef = "ZZ99")
        val both = placed.merging(booked, base)
        assertEquals(SyncedPlace.from(colosseum), both.place)
        assertEquals("ZZ99", both.bookingRef)
        assertEquals(listOf("booking_ref"), both.changes(placed).keys.sorted())

        // The cost pair merges whole: never one side's amount with the other's currency.
        val euros = base.copy(costMinor = 1_000, currency = "EUR")
        val pounds = base.copy(costMinor = 900, currency = "GBP")
        val cost = euros.merging(pounds, base)
        assertEquals(900L, cost.costMinor)
        assertEquals("GBP", cost.currency)
    }

    /** iOS `clearingAPlanGroupSendsExplicitNulls` (TripSyncTests.swift:160-184). */
    @Test
    fun `clearing a plan group sends explicit nulls`() {
        var item = ListItem(name = "Tickets", costMinor = 1_800, currency = "EUR", dayDate = "2026-06-02")
        val base = SyncedItemFields.from(item)
        item = item.copy(costMinor = null, currency = null)
        val patch = SyncedItemFields.from(item).changes(base)
        assertEquals(listOf("cost_minor", "currency"), patch.keys.sorted())
        assertEquals(JsonNull, patch["cost_minor"])
        assertEquals(JsonNull, patch["currency"])

        // Sending a plan to Ideas clears only the day; the group still goes whole.
        val ideas = SyncedItemFields.from(item)
        item = item.copy(dayDate = null)
        val toIdeas = SyncedItemFields.from(item).changes(ideas)
        assertEquals(setOf("start_at", "end_at", "duration_minutes", "day_date"), toIdeas.keys)
        assertTrue(toIdeas.values.all { it == JsonNull })
        // Clearing a place sends all six as null.
        item = item.copy(place = colosseum)
        val placed = SyncedItemFields.from(item)
        val cleared = SyncedItemFields.from(item.copy(place = null)).changes(placed)
        assertEquals(6, cleared.size)
        assertTrue(cleared.values.all { it == JsonNull })
    }

    /** iOS `remotePlanRowsAreBoundedSoTheyDontEcho` (TripSyncTests.swift:186-213). */
    @Test
    fun `remote plan rows are bounded so they don't echo`() {
        val long = "A".repeat(250)
        val json =
            """
            {"id":"${lower(
                UUID.randomUUID(),
            )}","list_id":"${lower(UUID.randomUUID())}","name":"Colosseum","emoji":"","quantity":1,"unit":"each",
             "category":"other","sort_order":0,"is_checked":false,"updated_at":"2026-11-12T10:00:00.123456+00:00",
             "start_at":"2026-06-02T08:30:00.654321+00:00","end_at":"2026-06-02T08:00:00+00:00","duration_minutes":90,
             "day_date":"2026-06-02","place_name":"Colosseum","place_lat":41.8902104567,"place_lng":12.4922312345,
             "place_tz":"Europe/Rome","place_maps_id":"bad id","booking_ref":"$long","cost_minor":1800,"currency":"eur",
             "travel_mode_to_next":"Walk"}
            """.trimIndent()
        val remote = SyncJson.decodeFromString(RemoteListItem.serializer(), json)
        val item = ListItem(name = "Colosseum")
        val incoming = SyncedItemFields.from(remote, item)
        assertEquals(seconds("2026-06-02T08:30:00Z"), incoming.startAt)
        assertNull(incoming.endAt) // an end before the start is dropped
        assertEquals(90, incoming.durationMinutes)
        assertEquals(41.89021, incoming.place?.latitude)
        assertEquals(12.492231, incoming.place?.longitude)
        assertNull(incoming.place?.appleMapsId)
        assertEquals(200, incoming.bookingRef?.let { it.codePointCount(0, it.length) })
        assertEquals(1_800L, incoming.costMinor)
        assertEquals("EUR", incoming.currency)
        assertNull(incoming.travelModeToNext)

        val local = SyncedItemFields.from(incoming.applyTo(item).fitServerBounds())
        assertEquals(incoming, local)
        assertTrue(local.changes(incoming).isEmpty())
        assertEquals(incoming, incoming.merging(local, incoming))
    }

    /**
     * iOS `journalEntriesWithoutPlanFieldsStillDecode` (TripSyncTests.swift:215-237): an `OfflineItemJournal` as M4 builds
     * wrote it (Android's own keys) decodes with no plan fields, and fields with them round-trip.
     */
    @Test
    fun `journal entries without plan fields still decode`() {
        val fields =
            """{"name":"Milk","emoji":"","quantity":1.0,"unit":"each","category":"dairy","isChecked":false,"sortOrder":0,""" +
                """"link":"https://example.com/milk","crossedOutAt":1794042000}"""
        val itemId = UUID.randomUUID()
        val listId = UUID.randomUUID()
        val json =
            """{"entries":{"$itemId":{"listId":"$listId","fields":$fields,"baseline":$fields,"revision":"${UUID.randomUUID()}"}},""" +
                """"acknowledged":{"$itemId":{"listId":"$listId","fields":$fields}},"deletions":{}}"""
        val journal = SyncJson.decodeFromString(OfflineItemJournal.serializer(), json)
        val entry = assertNotNull(journal.entries[itemId.toString()])
        assertNull(entry.fields.startAt)
        assertNull(entry.fields.dayDate)
        assertNull(entry.fields.place)
        assertNull(entry.fields.bookingRef)
        assertNull(entry.fields.costMinor)
        assertNull(entry.fields.travelModeToNext)
        assertEquals(1_794_042_000L, entry.fields.crossedOutAt)
        assertTrue(entry.fields.changes(assertNotNull(entry.baseline)).isEmpty())
        for (key in PLAN_KEYS) assertNull(entry.fields.fullBodyFields()[key], key)

        // And fields with them round-trip.
        val planned =
            entry.fields.copy(
                startAt = 1_780_389_000,
                dayDate = "2026-06-02",
                place = SyncedPlace.from(colosseum),
                bookingRef = "AB12",
                costMinor = 1_800,
                currency = "EUR",
                travelModeToNext = "walk",
            )
        assertEquals(
            planned,
            SyncJson.decodeFromString(SyncedItemFields.serializer(), SyncJson.encodeToString(SyncedItemFields.serializer(), planned)),
        )
    }

    /** iOS `olderServersSendNoPlanOrTreeFields` (TripSyncTests.swift:239-258). */
    @Test
    fun `older servers send no plan or tree fields`() {
        val item =
            SyncJson.decodeFromString(
                RemoteListItem.serializer(),
                """{"id":"${lower(
                    UUID.randomUUID(),
                )}","list_id":"${lower(UUID.randomUUID())}","name":"Eggs","quantity":1,"unit":"each",""" +
                    """"category":"dairy","sort_order":0,"is_checked":false,"updated_at":"2026-11-12T10:00:00+00:00"}""",
            )
        assertNull(item.startAt)
        assertNull(item.dayDate)
        assertNull(item.placeName)
        assertNull(item.costMinor)
        val fields = SyncedItemFields.from(item, ListItem(name = "Eggs"))
        for (key in PLAN_KEYS) assertNull(fields.fullBodyFields()[key], key)

        val list =
            SyncJson.decodeFromString(
                RemoteList.serializer(),
                """{"id":"${lower(UUID.randomUUID())}","user_id":"$OWNER","name":"Groceries","emoji":"🛒","list_type":"grocery",""" +
                    """"accent_color_hex":"#34C759","updated_at":"2026-11-12T10:00:00+00:00"}""",
            )
        assertNull(list.layout)
        assertNull(list.parentListId)
        assertNull(list.rootListId)
        assertNull(list.sortOrderInParent)
        val metadata = SyncedListMetadata.from(list)
        assertFalse(metadata.hasStructure)
        assertTrue(metadata.structureFields().isEmpty())
        // A plain list's row names no tree column, so a server without them still takes it.
        assertTrue(
            SupabaseRows
                .list(ClearList(name = "Groceries"), OWNER)
                .keys
                .intersect(STRUCTURE_KEYS)
                .isEmpty(),
        )
    }

    /** iOS `unknownLayoutsReadAsPlainLists` (TripSyncTests.swift:260-274). */
    @Test
    fun `unknown layouts read as plain lists`() {
        var list = ClearList(name = "Board", layout = "board")
        assertFalse(list.isItinerary)
        assertFalse(list.isTripNode)
        assertEquals("board", ServerBounds.layout("board"))
        list =
            SyncedListMetadata.from(treeRow(UUID.randomUUID(), null, null, extra = mapOf("layout" to JsonPrimitive("board")))).applyTo(list)
        assertEquals("board", list.layout)
        assertFalse(list.isItinerary)
        assertNull(
            SyncedListMetadata.from(treeRow(UUID.randomUUID(), null, null, extra = mapOf("layout" to JsonPrimitive("Board!")))).layout,
        )
        // A child with an unknown layout is still a stop.
        list = list.copy(parentListId = UUID.randomUUID())
        assertTrue(list.isTripNode && list.isStop)
        // Unknown list types still read as general.
        assertEquals(ListType.GENERAL, ListType.fromRaw("itinerary"))
    }

    // The structure group (§1.7, §4.6, §4.8)

    /** iOS `structureIsOwnerOnlyAndMembersTakeTheServers` (TripSyncTests.swift:278-310). */
    @Test
    fun `structure is owner only and members take the servers`() {
        val root = tripList(shared = true)
        val other = tripList("Spain", shared = true)
        val s1 = stopList(under = root, order = 0)
        val base = SyncedListMetadata.from(s1)
        val moved = SyncedListMetadata.from(s1.copy(parentListId = other.id, rootListId = other.id, name = "Roma"))
        assertEquals(setOf("name"), moved.changes(base, includeStructure = false).keys)
        assertEquals(setOf("name"), moved.changes(base).keys)
        val ownerPatch = moved.changes(base, includeStructure = true)
        assertEquals(STRUCTURE_KEYS + "name", ownerPatch.keys)
        assertEquals(JsonPrimitive(lower(other.id)), ownerPatch["parent_list_id"])
        assertEquals(JsonPrimitive(0), ownerPatch["sort_order_in_parent"])
        // A first push sends the group only once one is set.
        assertTrue(
            SyncedListMetadata
                .from(
                    ClearList(name = "Plain"),
                ).changes(null, includeStructure = true)
                .keys
                .intersect(STRUCTURE_KEYS)
                .isEmpty(),
        )

        // The owner's local reshape survives a pull that changed only the name.
        val remote = base.copy(name = "Rome")
        val ownerMerge = remote.merging(moved, base)
        assertEquals(lower(other.id), ownerMerge.parentListId)
        assertEquals("Roma", ownerMerge.name)
        // A member's copy takes the server's shape even with a local difference (as `applyRemoteList`).
        val memberMerge = remote.merging(moved.adoptingStructure(remote), base)
        assertTrue(memberMerge.hasSameStructure(remote))
        assertEquals("Roma", memberMerge.name)

        // Only the owner's (or a personal) row carries the shape.
        val editorCopy = stopList(under = tripList(shared = true, role = ShareRole.EDITOR))
        assertTrue(
            SupabaseRows
                .list(editorCopy, OWNER)
                .keys
                .intersect(STRUCTURE_KEYS)
                .isEmpty(),
        )
        val ownerRow = SupabaseRows.list(stopList(under = root), OWNER)
        assertTrue(ownerRow.keys.containsAll(STRUCTURE_KEYS))
        assertEquals(JsonPrimitive(true), ownerRow["is_archived"])
        assertEquals(JsonPrimitive(lower(root.id)), ownerRow["root_list_id"])
    }

    /** iOS `listJournalEntriesWithoutStructureStillDecode` (TripSyncTests.swift:312-339), with Android's journal keys. */
    @Test
    fun `list journal entries without structure still decode`() {
        val id = UUID.randomUUID()
        val older =
            """{"pending":{"$id":{"fields":{"name":"Rome","emoji":"🧭","accentColorHex":"#2DD4BF","eventAt":1780315200,""" +
                """"eventEndAt":1780574400},"baseline":{"name":"Roma","emoji":"🧭","accentColorHex":"#2DD4BF","eventAt":1780315200,""" +
                """"eventEndAt":1780574400},"revision":"${UUID.randomUUID()}"}},"acknowledged":{"$id":{"name":"Roma","emoji":"🧭",""" +
                """"accentColorHex":"#2DD4BF"}}}"""
        val journal = SyncJson.decodeFromString(ListMetadataJournal.serializer(), older)
        val entry = assertNotNull(journal.pending[id.toString()])
        assertFalse(entry.fields.hasStructure)
        assertEquals(setOf("name"), entry.fields.changes(entry.baseline, includeStructure = true).keys)
        assertTrue(journal.hasServerBaseline(id))

        // Seeded baselines are kept apart and round-trip; a pull confirms them.
        val seededId = UUID.randomUUID()
        journal.seedMissingBaseline(SyncedListMetadata(name = "Stop", emoji = "🧭", accentColorHex = "#2DD4BF"), seededId)
        assertFalse(journal.hasServerBaseline(seededId))

        fun roundTrip(of: ListMetadataJournal) =
            SyncJson.decodeFromString(ListMetadataJournal.serializer(), SyncJson.encodeToString(ListMetadataJournal.serializer(), of))
        val restored = roundTrip(journal)
        assertFalse(restored.hasServerBaseline(seededId))
        assertTrue(restored.hasServerBaseline(id))
        val server =
            SyncedListMetadata(
                name = "Stop",
                emoji = "🧭",
                accentColorHex = "#2DD4BF",
                layout = "itinerary",
                parentListId = lower(id),
                rootListId = lower(id),
                sortOrderInParent = 2,
            )
        restored.receive(server, server, seededId)
        assertTrue(restored.hasServerBaseline(seededId))
        assertEquals(server, roundTrip(restored).acknowledged[seededId.toString()])
    }

    /** iOS `listRowsGoParentsFirstThenByColumns` (TripSyncTests.swift:341-359). */
    @Test
    fun `list rows go parents first then by columns`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val c = UUID.randomUUID()
        val d = UUID.randomUUID()

        fun list(
            id: UUID,
            parent: UUID?,
            event: Boolean = false,
        ) = JsonObject(
            buildMap {
                put("id", JsonPrimitive(id.toString().uppercase()))
                put("name", JsonPrimitive("x"))
                parent?.let { put("parent_list_id", JsonPrimitive(lower(it))) }
                if (event) put("event_at", JsonPrimitive("2026-06-01T10:00:00Z"))
            },
        )

        fun ids(batches: List<List<JsonObject>>) = batches.map { batch -> batch.map { (it["id"] as JsonPrimitive).content } }
        val batches = SupabaseRows.listBatches(listOf(list(c, b, event = true), list(a, null), list(b, a), list(d, a, event = true)))
        assertEquals(listOf(a, b, d, c).map { listOf(it.toString().uppercase()) }, ids(batches))

        // A row whose parent isn't in the batch goes first (each layer by key set); plain rows group as before.
        val outside = SupabaseRows.listBatches(listOf(list(b, UUID.randomUUID()), list(c, b), list(d, null)))
        assertEquals(listOf(b, d, c).map { listOf(it.toString().uppercase()) }, ids(outside))
        val plain = listOf(list(a, null), list(b, null, event = true), list(c, null))
        assertEquals(SupabaseRows.columnGroups(plain).map { it.size }, SupabaseRows.listBatches(plain).map { it.size })
        assertTrue(SupabaseRows.listBatches(emptyList()).isEmpty())
    }

    // The tree pull (§4.4)

    /** iOS `aTreePullCreatesUpdatesRemovesAndUploads` (TripSyncTests.swift:363-405). */
    @Test
    fun `a tree pull creates updates removes and uploads`() {
        val root = tripList(shared = true)
        val kept = stopList("Kept", root)
        val tombstoned = stopList("Tombstoned", root)
        val sub = stopList("Sub", tombstoned)
        val known = stopList("Known", root)
        val fresh = stopList("Fresh", root)
        val lost = stopList("Lost", root).copy(parentListId = UUID.randomUUID()) // its parent is neither here nor in the pull
        val newId = UUID.randomUUID()
        val newChildId = UUID.randomUUID()
        val deadId = UUID.randomUUID()
        val remote =
            listOf(
                treeRow(newChildId, newId, root.id), // a child before its parent
                treeRow(kept.id, root.id, root.id, name = "Kept (renamed)"),
                treeRow(tombstoned.id, root.id, root.id, deleted = true),
                treeRow(newId, root.id, root.id),
                treeRow(deadId, root.id, root.id, deleted = true),
                treeRow(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()), // another tree's row
            )
        val local = listOf(root, kept, tombstoned, sub, known, fresh, lost)
        val baselines = setOf(kept.id, tombstoned.id, known.id)

        // A member's copy keeps only what the server has: anything absent goes, baseline or not.
        val member = TripTreeSync.plan(root.id, remote, local, baselines::contains, isOwner = false)
        assertEquals(listOf(lower(newId), lower(newChildId)), member.createIds)
        assertEquals(listOf(kept.id), member.updateIds)
        assertEquals(setOf(tombstoned.id, sub.id, known.id, fresh.id, lost.id), member.remove.toSet())
        assertTrue(member.remove.indexOf(sub.id) < member.remove.indexOf(tombstoned.id))
        assertTrue(member.upload.isEmpty() && member.detach.isEmpty())

        val ownerPlan = TripTreeSync.plan(root.id, remote, local, baselines::contains, isOwner = true)
        assertEquals(listOf(lower(newId), lower(newChildId)), ownerPlan.createIds)
        assertEquals(listOf(kept.id), ownerPlan.updateIds)
        assertEquals(setOf(tombstoned.id, sub.id), ownerPlan.remove.toSet())
        assertEquals(listOf(known.id), ownerPlan.detach) // moved away by another owner device: kept, as a personal list
        assertEquals(listOf(fresh.id), ownerPlan.upload) // offline add: the server never had it
        // Its parent neither here nor on the server: it hasn't arrived yet. Neither removed nor sent.
        assertFalse(lost.id in ownerPlan.remove || lost.id in ownerPlan.upload || lost.id in ownerPlan.detach)

        // One realtime row says nothing about the lists it doesn't name.
        val single =
            TripTreeSync.plan(
                root.id,
                listOf(treeRow(newId, root.id, root.id)),
                local,
                baselines::contains,
                isOwner = true,
                complete = false,
            )
        assertEquals(listOf(lower(newId)), single.createIds)
        assertTrue(single.remove.isEmpty() && single.upload.isEmpty() && single.detach.isEmpty())
        // Nothing to do for a pull that matches.
        assertTrue(TripTreeSync.plan(root.id, emptyList(), listOf(root), { true }, isOwner = true).isEmpty)
    }

    /** iOS `aStopThatArrivedThroughICloudIsAdoptedNotUploaded` (TripSyncTests.swift:407-430): a copy with only a seeded baseline. */
    @Test
    fun `a stop that arrived through iCloud is adopted not uploaded`() {
        val root = tripList(shared = true)
        val s = stopList("Rome", root)
        val journal = ListMetadataJournal()
        // It reached this device without a pull: the engine seeds an assumed baseline.
        journal.seedMissingBaseline(SyncedListMetadata.from(s), s.id)
        assertFalse(journal.hasServerBaseline(s.id))

        val remote = treeRow(s.id, root.id, root.id, name = "Roma", extra = mapOf("sort_order_in_parent" to JsonPrimitive(3)))
        val plan = TripTreeSync.plan(root.id, listOf(remote), listOf(root, s), journal::hasServerBaseline, isOwner = true)
        assertEquals(listOf(s.id), plan.updateIds)
        assertTrue(plan.upload.isEmpty() && plan.create.isEmpty())
        // The server wins: nothing local was edited since the copy arrived.
        val merged = journal.receive(SyncedListMetadata.from(remote), SyncedListMetadata.from(s), s.id)
        assertEquals(SyncedListMetadata.from(remote), merged)
        assertTrue(journal.pending.isEmpty())
        assertTrue(journal.hasServerBaseline(s.id))

        // Absent from the server and never seen there: the owner uploads it, never deletes it.
        val fresh = ListMetadataJournal()
        fresh.seedMissingBaseline(SyncedListMetadata.from(s), s.id)
        val absent = TripTreeSync.plan(root.id, emptyList(), listOf(root, s), fresh::hasServerBaseline, isOwner = true)
        assertEquals(listOf(s.id), absent.upload)
        assertTrue(absent.remove.isEmpty() && absent.detach.isEmpty())
    }

    /** iOS `membersNeverUploadStops` (TripSyncTests.swift:432-442). */
    @Test
    fun `members never upload stops`() {
        val root = tripList(shared = true, role = ShareRole.EDITOR)
        val s1 = stopList(under = root)
        val s2 = stopList(under = s1)
        // Without baselines (another device's copy, or after a demotion) they're removed, never sent.
        val plan = TripTreeSync.plan(root.id, emptyList(), listOf(root, s1, s2), { false }, isOwner = false)
        assertTrue(plan.upload.isEmpty() && plan.detach.isEmpty())
        assertEquals(listOf(s2.id, s1.id), plan.remove)
        val gone = TripTreeSync.plan(root.id, emptyList(), listOf(root, s1, s2), { true }, isOwner = false)
        assertEquals(listOf(s2.id, s1.id), gone.remove)
        assertTrue(gone.upload.isEmpty())
    }

    // Outbound and lifecycle (§4.6, §4.7)

    /** iOS `newStopsAreFiledAndInheritTheTripsSharing` (TripSyncTests.swift:446-482). */
    @Test
    fun `new stops are filed and inherit the trip's sharing`() {
        val london = ZoneId.of("Europe/London")
        val root = tripList(shared = true)
        val first = stopList("Florence", root, order = 4)
        val lists = listOf(root, first)
        val added = assertNotNull(TripTreeEdits.addStop("  ", rome, "2026-06-01", "2026-06-04", root, lists, fallback = london))
        assertEquals("Rome", added.name)
        assertEquals("Rome", added.eventPlace)
        assertEquals(ServerBounds.place(rome), added.place)
        assertEquals("Europe/Rome", EventPlace.effective(added)?.timeZoneId)
        assertTrue(added.isArchived)
        assertEquals("In a trip", added.archiveReason)
        assertEquals("itinerary", added.layout)
        assertEquals(root.id, added.parentListId)
        assertEquals(root.id, added.rootListId)
        assertEquals(5, added.sortOrderInParent)
        assertTrue(added.isSharedRemotely)
        assertEquals("acct", added.sharedAccountScope)
        assertEquals(ShareRole.OWNER, added.shareRole)
        assertEquals(OWNER, added.shareOwnerId)
        assertEquals("acct", added.backupAccountScope)
        // Its days are stored at local noon in Rome (CEST, UTC+2).
        assertEquals(instant("2026-06-01T10:00:00Z"), added.eventDate)
        assertEquals(instant("2026-06-04T10:00:00Z"), added.eventEndDate)
        assertEquals(listOf("2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04"), TripTree.days(added, lists + added, london))

        // A sub-stop inherits the stop's zone; a fourth level and a member's copy are refused.
        val sub = assertNotNull(TripTreeEdits.addStop("Trastevere", null, "2026-06-02", null, added, lists + added, fallback = london))
        assertEquals(root.id, sub.rootListId)
        assertEquals(added.id, sub.parentListId)
        assertEquals(0, sub.sortOrderInParent)
        assertEquals(instant("2026-06-02T10:00:00Z"), sub.eventDate)
        assertNull(sub.eventEndDate)
        assertNull(TripTreeEdits.addStop("Too deep", null, null, null, sub, lists + listOf(added, sub)))
        val membersTrip = tripList(shared = true, role = ShareRole.EDITOR)
        assertNull(TripTreeEdits.addStop("No", null, null, null, membersTrip, listOf(membersTrip)))
        // A trip holds at most 50 lists.
        val full = tripList()
        val fortyNine = (0 until 49).map { stopList("S$it", full) }
        assertNull(TripTreeEdits.addStop("Fifty-first", null, null, null, full, listOf(full) + fortyNine))
    }

    /** iOS `deletingAStopRemovesItsSubtreeAndQueuesOneTombstone` (TripSyncTests.swift:484-507). */
    @Test
    fun `deleting a stop removes its subtree and queues one tombstone`() {
        val root = tripList(shared = true)
        val s1 = stopList("S1", root, order = 0)
        val s2 = stopList("S2", root, order = 1)
        val t1 = stopList("T1", s1, order = 0)
        val t2 = stopList("T2", s1, order = 1)
        val lists = listOf(root, s1, s2, t1, t2)
        assertEquals(listOf(t2.id, t1.id, s1.id), TripTreeEdits.subtree(s1, lists).map { it.id })
        assertEquals(root.id, TripTreeEdits.subtree(root, lists).last().id)

        // `treeListsWillBeDeleted`'s decision: forget the subtree deepest first, one tombstone for the top, always.
        val at = instant("2026-11-12T09:30:00.250Z")
        val unit = TripTreeSync.unit(root.id, lists)
        val (forget, delete) = TripTreeSync.stopDelete(s1, unit, at)
        assertEquals(listOf(t2.id, t1.id, s1.id), forget)
        assertEquals(QueuedListDelete(lower(s1.id), "2026-11-12T09:30:00Z"), delete)
        assertEquals(lower(s2.id), TripTreeSync.stopDelete(s2, unit, at).second.listID)

        val queue = ListDeleteQueue()
        queue.enqueue(delete)
        queue.enqueue(QueuedListDelete(s1.id.toString().uppercase(), "2026-11-12T10:00:00Z"))
        assertEquals(listOf(delete), queue.listDeletes) // one per stop, the first instant kept
        queue.remove(s1.id.toString().uppercase())
        assertTrue(queue.listDeletes.isEmpty())
    }

    /** iOS `listDeletesPersistAndOlderQueuesDecode` (TripSyncTests.swift:509-525). */
    @Test
    fun `list deletes persist and older queues decode`() {
        val queue = ListDeleteQueue()
        queue.enqueue(QueuedListDelete(lower(UUID.randomUUID()), "2026-11-12T09:30:00Z"))
        queue.enqueue(QueuedListDelete(lower(UUID.randomUUID()), "2026-11-12T09:31:00Z"))
        val encoded = SyncJson.encodeToString(ListDeleteQueue.serializer(), queue)
        assertEquals(queue, SyncJson.decodeFromString(ListDeleteQueue.serializer(), encoded))
        assertTrue(SyncJson.decodeFromString(ListDeleteQueue.serializer(), "{}").listDeletes.isEmpty())

        // Any 2xx is done; 401, 408, 409, 429, 5xx and offline keep it; any other 4xx drops it.
        assertEquals(ListDeleteOutcome.DONE, TripTreeSync.listDeleteOutcome(null))
        for (status in listOf(
            401,
            408,
            409,
            429,
        )) {
            assertEquals(ListDeleteOutcome.KEEP, TripTreeSync.listDeleteOutcome(SupabaseError.Http(status, "")))
        }
        assertEquals(ListDeleteOutcome.KEEP, TripTreeSync.listDeleteOutcome(SupabaseError.Http(503, "")))
        assertEquals(ListDeleteOutcome.KEEP, TripTreeSync.listDeleteOutcome(IOException("offline")))
        assertEquals(ListDeleteOutcome.DROP, TripTreeSync.listDeleteOutcome(SupabaseError.Http(403, "")))
        assertEquals(ListDeleteOutcome.DROP, TripTreeSync.listDeleteOutcome(SupabaseError.Http(400, "")))
    }

    /** iOS `stopSharingReidentifiesTheWholeTreeAndKeepsItsShape` (TripSyncTests.swift:527-550). */
    @Test
    fun `stop sharing reidentifies the whole tree and keeps its shape`() {
        val root = tripList(shared = true)
        val s1 = stopList("S1", root, order = 0)
        val t1 = stopList("T1", s1)
        val s2 = stopList("S2", root, order = 1)
        val other = tripList("Spain", shared = true)
        val plan = ListItem(name = "Colosseum")
        val tree = TripTreeSync.unit(root.id, listOf(root, s1, t1, s2, other))
        assertEquals(listOf(root.id, s1.id, s2.id, t1.id), tree.map { it.id })

        val result = TripTreeEdits.reidentify(tree, { if (it == s1.id) listOf(plan.id) else emptyList() })
        assertEquals(5, result.ids.size)
        val (newRoot, newS1, newS2, newT1) = result.lists
        assertEquals(listOf(newRoot.id, newS1.id, newT1.id, newS2.id), listOf(root.id, s1.id, t1.id, s2.id).map { result.ids.getValue(it) })
        val newPlan = result.ids.getValue(plan.id)
        assertTrue(
            setOf(newRoot.id, newS1.id, newT1.id, newS2.id, newPlan).intersect(setOf(root.id, s1.id, t1.id, s2.id, plan.id)).isEmpty(),
        )
        // The shape is the same under the map.
        assertEquals(newRoot.id, newS1.parentListId)
        assertEquals(newRoot.id, newS1.rootListId)
        assertEquals(newRoot.id, newS2.parentListId)
        assertEquals(newS1.id, newT1.parentListId)
        assertEquals(newRoot.id, newT1.rootListId)
        assertNull(newRoot.parentListId)
        assertEquals(4, TripTree.tree(newRoot.id, result.lists).size)
    }

    /** iOS `revocationOfTheRootRevokesEveryStop` (TripSyncTests.swift:552-562). */
    @Test
    fun `revocation of the root revokes every stop`() {
        val root = tripList(shared = true, role = ShareRole.EDITOR)
        val s1 = stopList(under = root)
        val t1 = stopList(under = s1)
        val other = tripList("Spain", shared = true, role = ShareRole.EDITOR)
        val elsewhere = stopList(under = other)
        val tree = TripTreeSync.unit(root.id, listOf(root, s1, t1, other, elsewhere))
        assertEquals(listOf(root.id, s1.id, t1.id), tree.map { it.id })
        val (newRoot, newS1, newT1) = TripTreeSync.revoke(tree)
        assertTrue(listOf(newRoot, newS1, newT1).all { it.shareRole == ShareRole.REVOKED && it.isSharedViewer })
        assertTrue(newRoot.isArchived) // the trip shows in the Archive…
        assertEquals("In a trip", newS1.archiveReason) // …its stops under it
        assertEquals("In a trip", newT1.archiveReason)
        assertTrue(newS1.isArchived)
        assertEquals(ShareRole.EDITOR, other.shareRole)
        assertEquals(ShareRole.EDITOR, elsewhere.shareRole)
    }

    /** iOS `roleChangesOnTheRootReachEveryStop` (TripSyncTests.swift:564-588). */
    @Test
    fun `role changes on the root reach every stop`() {
        var root = tripList(shared = true, role = ShareRole.EDITOR)
        // Stops whose own role went stale, and a revoked one (rejoined trees adopt those anew).
        val s1 = stopList(under = root).copy(shareRole = ShareRole.VIEWER)
        val t1 = stopList(under = s1).copy(shareRole = ShareRole.OWNER)
        val s2 = stopList(under = root).copy(shareRole = ShareRole.REVOKED)
        val unit = TripTreeSync.unit(root.id, listOf(t1, root, s2, s1))
        val targets = TripTreeSync.roleTargets(root, unit)
        assertEquals(setOf(root.id, s1.id, t1.id), targets.map { it.id }.toSet())
        assertEquals(root.id, targets.first().id)
        // The engine's `setShareRole` for each: the root's role, whatever the stop held, and each copy's own change.
        assertEquals(listOf(root.id, s1.id, t1.id), targets.map { it.id })
        val changes = targets.map { TripTreeSync.setRole(ShareRole.VIEWER, it) }
        assertEquals(
            listOf(TripTreeSync.RoleChange.DEMOTED, TripTreeSync.RoleChange.NONE, TripTreeSync.RoleChange.DEMOTED),
            changes.map {
                it.second
            },
        )
        assertTrue(changes.all { it.first.shareRole == ShareRole.VIEWER })
        assertEquals(ShareRole.REVOKED, s2.shareRole)
        // Even a revoked root takes it (a rejoin).
        root = root.copy(shareRole = ShareRole.REVOKED)
        assertEquals(root.id, TripTreeSync.roleTargets(root, unit).first().id)
        // The decision each copy's `setShareRole` takes.
        assertEquals(TripTreeSync.RoleChange.DEMOTED, TripTreeSync.roleChange(ShareRole.EDITOR, ShareRole.VIEWER))
        assertEquals(TripTreeSync.RoleChange.DEMOTED, TripTreeSync.roleChange(ShareRole.EDITOR, ShareRole.REVOKED))
        assertEquals(TripTreeSync.RoleChange.PROMOTED, TripTreeSync.roleChange(ShareRole.VIEWER, ShareRole.EDITOR))
        assertEquals(TripTreeSync.RoleChange.PROMOTED, TripTreeSync.roleChange(null, ShareRole.EDITOR))
        assertEquals(TripTreeSync.RoleChange.NONE, TripTreeSync.roleChange(ShareRole.EDITOR, ShareRole.OWNER))
        assertEquals(TripTreeSync.RoleChange.NONE, TripTreeSync.roleChange(ShareRole.VIEWER, ShareRole.VIEWER))
    }

    // Realtime (§4.5)

    /** iOS `treeChannelsBindEveryLiveList` (TripSyncTests.swift:592-611). */
    @Test
    fun `tree channels bind every live list`() {
        val root = UUID.fromString("C0000000-0000-0000-0000-000000000000")
        val a = UUID.fromString("A0000000-0000-0000-0000-000000000000")
        val b = UUID.fromString("B0000000-0000-0000-0000-000000000000")
        val ids = "in.(a0000000-0000-0000-0000-000000000000,b0000000-0000-0000-0000-000000000000,c0000000-0000-0000-0000-000000000000)"
        assertEquals(
            listOf(
                RealtimePostgresBinding("*", "list_items", "list_id=$ids"),
                RealtimePostgresBinding("*", "grocery_lists", "id=eq.c0000000-0000-0000-0000-000000000000"),
                RealtimePostgresBinding("*", "grocery_lists", "root_list_id=eq.c0000000-0000-0000-0000-000000000000"),
                RealtimePostgresBinding("INSERT", "list_activity", "list_id=$ids"),
                RealtimePostgresBinding("*", "list_shares", "list_id=eq.c0000000-0000-0000-0000-000000000000"),
            ),
            TripTreeSync.bindings(root, listOf(root, b, a)),
        )
        // A list without stops keeps the single-list bindings, byte for byte.
        assertEquals(
            com.mwbm.clearlist.core.network.CoopChannel
                .bindings(root),
            TripTreeSync.bindings(root, listOf(root)),
        )
        assertEquals(TripTreeSync.bindings(root, listOf(root)), TripTreeSync.bindings(root, emptyList()))
    }

    /** iOS `treeChannelEventsRouteToTheirList` (TripSyncTests.swift:642-668). */
    @Test
    fun `tree channel events route to their list`() {
        val root = tripList(shared = true)
        val s1 = stopList(under = root)
        val otherRoot = UUID.randomUUID()
        val otherStop = UUID.randomUUID()
        val treeOf = mapOf(root.id to root.id, s1.id to root.id, otherStop to otherRoot)

        fun route(
            table: String,
            record: Map<String, String>,
        ) = TripTreeSync.route(table, JsonObject(record.mapValues { JsonPrimitive(it.value) }), root.id) { treeOf[it] }
        assertEquals(TreeRoute.Item(s1.id), route("list_items", mapOf("list_id" to lower(s1.id))))
        assertEquals(TreeRoute.Item(root.id), route("list_items", mapOf("list_id" to lower(root.id))))
        assertEquals(TreeRoute.Drop, route("list_items", mapOf("list_id" to lower(otherStop))))
        assertEquals(TreeRoute.Drop, route("list_items", emptyMap())) // a hard DELETE carries only the key
        assertEquals(TreeRoute.Root, route("grocery_lists", mapOf("id" to lower(root.id))))
        assertEquals(TreeRoute.TreeList, route("grocery_lists", mapOf("id" to lower(UUID.randomUUID()), "root_list_id" to lower(root.id))))
        assertEquals(TreeRoute.Drop, route("grocery_lists", mapOf("id" to lower(UUID.randomUUID()), "root_list_id" to lower(otherRoot))))
        assertEquals(TreeRoute.Activity, route("list_activity", mapOf("list_id" to lower(s1.id))))
        assertEquals(TreeRoute.Shares, route("list_shares", emptyMap()))

        // A stop inserted on another device: the single row's plan creates it.
        val newStop = treeRow(UUID.randomUUID(), root.id, root.id, name = "Naples")
        val plan = TripTreeSync.plan(root.id, listOf(newStop), listOf(root, s1), { true }, isOwner = false, complete = false)
        assertEquals(listOf(newStop.id.lowercase()), plan.createIds)
        assertTrue(plan.remove.isEmpty())
        // And its tombstone, later, removes it.
        val tombstone = treeRow(s1.id, root.id, root.id, deleted = true)
        val removed = TripTreeSync.plan(root.id, listOf(tombstone), listOf(root, s1), { true }, isOwner = false, complete = false)
        assertEquals(listOf(s1.id), removed.remove)
    }

    // Refusals (§4.6)

    /** iOS `aRefusedStructureEditSnapsBackAndSendsTheRest` (TripSyncTests.swift:672-721). */
    @Test
    fun `a refused structure edit snaps back and sends the rest`() {
        val root = tripList(shared = true)
        val other = tripList("Spain", shared = true)
        var s1 = stopList("Rome", root, order = 1)
        val key = s1.id.toString()
        val journal = ListMetadataJournal()
        val base = SyncedListMetadata.from(s1)
        journal.adopt(base, s1.id)
        journal.record(SyncedListMetadata.from(s1.copy(name = "Roma", parentListId = other.id, rootListId = other.id)), s1.id)
        val sent = assertNotNull(journal.pending[key])
        assertEquals(STRUCTURE_KEYS + "name", sent.fields.changes(sent.baseline, includeStructure = true).keys)

        // Refused (HTTP 400, 23514 clearlist_tree:): only the shape goes back; the name is still sent.
        val refusal = SupabaseError.http(400, """{"code":"23514","message":"clearlist_tree: a shared list can't become a stop"}""")
        assertTrue(refusal.isTreeRefusal)
        val next = assertNotNull(journal.dropStructure(s1.id))
        assertTrue(next.fields.hasSameStructure(base))
        assertEquals("Roma", next.fields.name)
        assertEquals(setOf("name"), next.fields.changes(next.baseline, includeStructure = true).keys)
        val sentShape = s1.copy(name = "Roma", parentListId = other.id, rootListId = other.id)
        s1 = TripTreeSync.refile(next.fields.applyStructure(sentShape), wasStop = true)
        assertEquals(root.id, s1.parentListId)
        assertEquals(root.id, s1.rootListId)
        assertTrue(s1.isArchived)
        journal.acknowledge(next, s1.id)
        assertTrue(journal.pending.isEmpty())
        // A refusal of nothing but the shape leaves nothing to send.
        journal.record(SyncedListMetadata.from(s1.copy(sortOrderInParent = 7)), s1.id)
        assertNull(journal.dropStructure(s1.id))
        assertTrue(journal.pending.isEmpty())

        // The server corrected the root it was sent: the stored shape becomes the baseline, nothing is re-sent.
        val sub = stopList("Trastevere", s1)
        val subKey = sub.id.toString()
        journal.adopt(SyncedListMetadata.from(sub), sub.id)
        journal.record(SyncedListMetadata.from(sub.copy(rootListId = s1.id)), sub.id) // a wrong root
        val wrong = assertNotNull(journal.pending[subKey])
        // A newer edit while the PATCH is in flight.
        journal.record(SyncedListMetadata.from(sub.copy(rootListId = s1.id, name = "Trastevere!")), sub.id)
        val stored = RemoteListShape(lower(sub.id), "itinerary", lower(s1.id), lower(root.id), null)
        val baseline = journal.acknowledge(wrong, sub.id, stored)
        assertEquals(lower(root.id), baseline.rootListId)
        assertEquals(lower(root.id), journal.acknowledged[subKey]?.rootListId)
        val newer = assertNotNull(journal.pending[subKey])
        assertEquals(lower(root.id), newer.fields.rootListId)
        assertEquals("Trastevere!", newer.fields.name)
        assertEquals(setOf("name"), newer.fields.changes(newer.baseline, includeStructure = true).keys)
    }

    /** iOS `aRefusedStopUploadDetachesItInsteadOfRetrying` (TripSyncTests.swift:723-746). */
    @Test
    fun `a refused stop upload detaches it instead of retrying`() {
        val body = """{"code":"23514","message":"clearlist_tree: trips go three levels deep","hint":"too_deep","details":null}"""
        assertEquals("too_deep", SupabaseError.treeRefusalHint(400, body))
        val check =
            """{"code":"23514","message":"new row for relation \"grocery_lists\" violates check constraint """ +
                """\"grocery_lists_tree_shape\""}"""
        assertNull(SupabaseError.treeRefusalHint(400, check))
        assertFalse(SupabaseError.http(400, """{"message":"new row violates check constraint"}""").isTreeRefusal)
        assertFalse(SupabaseError.http(403, """{"message":"Share the whole trip instead."}""").isTreeRefusal)
        assertNull(SupabaseError.treeRefusalHint(403, body))
        assertTrue(SupabaseError.http(400, body) is SupabaseError.TreeRefused)
        // A message that only looks like one isn't one (iOS `sharingRequest` prefixes it).
        assertFalse(SupabaseError.http(400, """{"code":"P0001","message":"clearlist_tree: no"}""").isTreeRefusal)

        val root = tripList(shared = true)
        val s1 = stopList("Rome", root, order = 2)
        val plan = ListItem(name = "Colosseum")
        val result = TripTreeSync.detach(listOf(s1), { if (it == s1.id) listOf(plan.id) else emptyList() })
        val detached = result.lists.single()
        assertNull(detached.parentListId)
        assertNull(detached.rootListId)
        assertNull(detached.sortOrderInParent)
        assertFalse(detached.isArchived)
        assertNull(detached.archiveReason)
        assertFalse(detached.isSharedRemotely)
        assertNull(detached.sharedAccountScope)
        assertNull(detached.shareRole)
        assertNull(detached.shareOwnerId)
        assertTrue(detached.id != s1.id && result.ids[s1.id] == detached.id)
        assertTrue(result.ids.getValue(plan.id) != plan.id)
        assertTrue(root.isSharedRemotely && root.shareRole == ShareRole.OWNER)
    }

    // Backup (§4.10)

    /** iOS `backupSendsStopsOfEligibleTripsParentsFirst` (TripSyncTests.swift:750-792). */
    @Test
    fun `backup sends stops of eligible trips parents first`() {
        val root = tripList()
        val s1 = stopList("S1", root, order = 0)
        val t1 = stopList("T1", s1)
        val s2 = stopList("S2", root, order = 1)
        val restored = stopList("Restored", root, order = 2).copy(isArchived = false) // an older iPhone restored it
        val foreign = tripList("Not mine").copy(backupAccountScope = "other")
        val foreignStop = stopList(under = foreign)
        val archived = ClearList(name = "Old", isArchived = true, backupAccountScope = "acct")
        val orphan = stopList("Orphan", tripList("Gone"))
        val plain = ClearList(name = "Groceries", backupAccountScope = "acct")
        val lists = listOf(plain, t1, root, s2, foreignStop, s1, archived, foreign, orphan, restored)

        val selected = PersonalBackup.backedUp(lists, "acct")
        assertEquals(setOf(plain.id, root.id, s1.id, s2.id, restored.id, t1.id), selected.map { it.id }.toSet())
        val rootIndex = selected.indexOfFirst { it.id == root.id }
        assertEquals(listOf(root.id, s1.id, s2.id, restored.id, t1.id), selected.drop(rootIndex).take(5).map { it.id })

        val rows = selected.map { PersonalBackup.Snapshot.of(it, emptyList(), OWNER).list }

        fun id(row: JsonObject) = (row["id"] as JsonPrimitive).content
        // Backup rows carry the tree's four columns only once set (finding 8); a stop stays filed.
        val plainRow = rows.first { id(it) == lower(plain.id) }
        assertTrue(plainRow.keys.intersect(STRUCTURE_KEYS).isEmpty())
        assertTrue(rows.filter { id(it) != lower(plain.id) }.all { it.keys.containsAll(STRUCTURE_KEYS) })
        // The first share still names all four, null when unset, so its row is reshaped.
        assertTrue(SupabaseRows.list(plain, OWNER, soleWriter = true).keys.containsAll(STRUCTURE_KEYS))
        val rootRow = rows.first { id(it) == lower(root.id) }
        assertEquals(JsonPrimitive("itinerary"), rootRow["layout"])
        assertEquals(JsonNull, rootRow["parent_list_id"])
        val s1Row = rows.first { id(it) == lower(s1.id) }
        assertEquals(JsonPrimitive(lower(root.id)), s1Row["parent_list_id"])
        assertEquals(JsonPrimitive(true), s1Row["is_archived"])
        val order = SupabaseRows.listBatches(rows).map { batch -> batch.map(::id) }

        fun depth(of: UUID) = order.indexOfFirst { lower(of) in it }
        assertTrue(depth(root.id) < depth(s1.id) && depth(s1.id) < depth(t1.id))
    }

    // Archive and alerts (§3.3, §4.6)

    /** iOS `orphanedStopsShowInTheArchive` (TripSyncTests.swift:796-807). */
    @Test
    fun `orphaned stops show in the archive`() {
        val root = tripList()
        val s1 = stopList(under = root)
        val t1 = stopList(under = s1)
        val missing = tripList("Deleted on an older iPhone")
        val orphan = stopList("Orphan", missing)
        val orphanChild = stopList("Orphan child", orphan)
        val archived = ClearList(name = "Old", isArchived = true)
        val lists = listOf(root, s1, t1, orphan, orphanChild, archived)
        assertEquals(setOf(orphan.id, orphanChild.id), TripTree.orphans(lists).map { it.id }.toSet())
        val shown = TripTree.archiveShown(lists.filter { it.isArchived }, lists)
        assertEquals(setOf(archived.id, orphan.id, orphanChild.id), shown.map { it.id }.toSet())
        assertFalse(shown.any { it.id == s1.id || it.id == t1.id })
    }

    /** iOS `activatedStopsStayFiled` (TripSyncTests.swift:809-817). */
    @Test
    fun `activated stops stay filed`() {
        val root = tripList(shared = true, role = ShareRole.EDITOR).copy(isArchived = true)
        val s1 = stopList(under = root).copy(shareRole = ShareRole.REVOKED)
        val shownRoot = SharedListSyncEngine.showActivatedCopy(root)
        val shownStop = SharedListSyncEngine.showActivatedCopy(s1)
        assertFalse(shownRoot.isArchived)
        assertNull(shownRoot.archiveReason)
        assertTrue(shownStop.isArchived)
        assertEquals("In a trip", shownStop.archiveReason)
    }

    /** iOS `collectedAlertsSkipTrips` (TripSyncTests.swift:819-833). */
    @Test
    fun `collected alerts skip trips`() {
        val plainList = ClearList(name = "Groceries")
        val item = ListItem(name = "Milk")
        val base = SyncedItemFields.from(item)
        val ticked = SyncedItemFields.from(item.withChecked(true, "Sam", Instant.now()))
        assertEquals(listOf(ListAlertKind.COLLECTED), SharedListSyncEngine.alerts(plainList, ticked, base, OWNER))
        val tripList = tripList(shared = true)
        val stop = stopList(under = tripList)
        assertTrue(SharedListSyncEngine.alerts(tripList, ticked, base, OWNER).isEmpty())
        assertTrue(SharedListSyncEngine.alerts(stop, ticked, base, OWNER).isEmpty())
        // Given still works for plans.
        val given = base.copy(assigneeId = "22222222-2222-2222-2222-222222222222")
        assertEquals(listOf(ListAlertKind.GIVEN), SharedListSyncEngine.alerts(stop, given, base, OWNER))
    }
}
