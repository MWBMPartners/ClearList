package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS FeatureAttributionTests and SupabaseRowsTests (item rows). */
class AttributionAndRowsTest {
    private val listId: UUID = UUID.randomUUID()

    private fun remote(
        addedBy: String? = null,
        createdAt: String? = null,
    ) = RemoteListItem(
        id = UUID.randomUUID().toString(),
        listId = listId.toString(),
        name = "Milk",
        emoji = "🥛",
        quantity = 1.0,
        unit = "each",
        category = "dairy",
        sortOrder = 0,
        isChecked = false,
        updatedAt = "2026-10-14T09:30:15Z",
        addedBy = addedBy,
        createdAt = createdAt,
    )

    @Test
    fun `item rows have identical keys so a bulk upsert keeps every column`() {
        val bare = SupabaseRows.item(ListItem(name = "Milk"), listId, "user-1")
        val full =
            SupabaseRows.item(
                ListItem(
                    name = "Eggs",
                    notes = "free range",
                    estimatedPrice = 2.5,
                    recipeSource = "Omelette",
                    isChecked = true,
                    checkedBy = "Sam",
                    checkedAt = Instant.ofEpochSecond(1_700_000_000),
                ),
                listId,
                "user-1",
            )
        assertEquals(bare.keys, full.keys)
        assertTrue(
            bare.keys.containsAll(
                listOf(
                    "id",
                    "list_id",
                    "user_id",
                    "name",
                    "emoji",
                    "quantity",
                    "unit",
                    "category",
                    "is_checked",
                    "source",
                    "sort_order",
                    "notes",
                    "price",
                    "recipe_source",
                    "checked_by",
                    "checked_at",
                ),
            ),
        )
        assertFalse("updated_at" in bare || "deleted_at" in bare)
        assertEquals(JsonNull, bare["notes"])
        assertEquals(JsonNull, bare["price"])
        assertEquals(JsonPrimitive("Sam"), full["checked_by"])
        assertEquals(JsonPrimitive(listId.toString()), full["list_id"])
        assertEquals(listId.toString().lowercase(), listId.toString())
    }

    @Test
    fun `an insert is attributed to the adder once`() {
        val (item, row) = ItemAttribution.firstPushRow(ListItem(name = "Milk"), listId, "user-1", "  Xavier ")
        assertEquals("Xavier", item.addedBy)
        assertEquals(JsonPrimitive("Xavier"), row["added_by"])
        val (retried, retry) = ItemAttribution.firstPushRow(item, listId, "user-1", "Sam")
        assertEquals("Xavier", retried.addedBy)
        assertEquals(JsonPrimitive("Xavier"), retry["added_by"])
    }

    @Test
    fun `an existing attribution is never replaced`() {
        val (item, row) = ItemAttribution.firstPushRow(ListItem(name = "Eggs", addedBy = "Sam"), listId, "user-1", "Xavier")
        assertEquals("Sam", item.addedBy)
        assertEquals(JsonPrimitive("Sam"), row["added_by"])
    }

    @Test
    fun `without a real name nothing is stored, not even the placeholder`() {
        listOf(null, "", "   \n").forEach { name ->
            val (item, row) = ItemAttribution.firstPushRow(ListItem(name = "Bread"), listId, null, name)
            assertNull(item.addedBy)
            assertEquals(JsonNull, row["added_by"])
            assertFalse("user_id" in row)
        }
    }

    @Test
    fun `long names are bounded to the server limit`() {
        val (item, _) = ItemAttribution.firstPushRow(ListItem(name = "Rice"), listId, null, "n".repeat(300))
        assertEquals(ServerBounds.DISPLAY_NAME_LENGTH, item.addedBy?.length)
    }

    @Test
    fun `rows decode with and without the attribution columns`() {
        val base =
            """"id":"${UUID.randomUUID()}","list_id":"$listId","name":"Milk","quantity":1,"unit":"each",""" +
                """"category":"dairy","sort_order":0,"is_checked":false,"updated_at":"2026-10-14T09:30:15Z""""
        val full =
            SyncJson.decodeFromString<RemoteListItem>(
                "{$base,\"added_by\":\"Sam\",\"created_at\":\"2026-10-14T09:30:15.654321+00:00\"}",
            )
        assertEquals("Sam", full.addedBy)
        assertEquals("2026-10-14T09:30:15.654321+00:00", full.createdAt)
        val older = SyncJson.decodeFromString<RemoteListItem>("{$base,\"added_by\":null}")
        assertNull(older.addedBy)
        assertNull(older.createdAt)
    }

    @Test
    fun `a remote insert takes the name and the server's creation time`() {
        val server = SupabaseTimestamp.parse("2026-10-14T09:30:15.654321+00:00")!!
        val insertedAt = Instant.ofEpochSecond(1_791_000_000, 250_000_000)
        val item =
            ItemAttribution.receive(
                remote("Sam", "2026-10-14T09:30:15.654321+00:00"),
                ListItem(name = "Milk"),
                isNew = true,
                insertedAt = insertedAt,
            )
        assertEquals("Sam", item.addedBy)
        assertEquals(server.epochSecond, item.createdAt.epochSecond)
        assertEquals(250_000_000, item.createdAt.nano)
    }

    @Test
    fun `an unparsable or missing creation time keeps the local one`() {
        listOf(null, "", "yesterday").forEach { stamp ->
            val local = Instant.ofEpochSecond(1_790_000_000)
            val item = ItemAttribution.receive(remote(null, stamp), ListItem(name = "Milk", createdAt = local), isNew = true)
            assertEquals(local, item.createdAt)
            assertNull(item.addedBy)
        }
    }

    @Test
    fun `updates only fill a missing name and never move the creation time`() {
        val local = Instant.ofEpochSecond(1_790_000_000)
        var item = ListItem(name = "Milk", createdAt = local)
        item = ItemAttribution.receive(remote("   ", "2026-10-14T09:30:15Z"), item, isNew = false)
        assertNull(item.addedBy)
        item = ItemAttribution.receive(remote("Sam", "2026-10-14T09:30:15Z"), item, isNew = false)
        assertEquals("Sam", item.addedBy)
        item = ItemAttribution.receive(remote("Mallory", "2026-10-14T09:30:15Z"), item, isNew = false)
        assertEquals("Sam", item.addedBy)
        assertEquals(local, item.createdAt)
    }

    @Test
    fun `the added line names who added a shared item only`() {
        assertEquals("Added 2 min ago by Xavier", ItemAttribution.addedText("2 min ago", "Xavier", isShared = true))
        assertEquals("Added 2 min ago", ItemAttribution.addedText("2 min ago", null, isShared = true))
        assertEquals("Added 2 min ago", ItemAttribution.addedText("2 min ago", "  ", isShared = true))
        assertEquals("Added 2 min ago", ItemAttribution.addedText("2 min ago", "Xavier", isShared = false))
        assertEquals("Added 2 min ago", ItemAttribution.addedText("2 min ago", null, isShared = false))
    }

    /** iOS `CrossOutModelTests.theCrossedOutLineNamesWhoCrossedItOut` (CrossOutTests.swift:488-494). */
    @Test
    fun `the crossed out line names who crossed it out`() {
        assertEquals("Crossed out by Sam", ItemAttribution.crossedOutText("Sam"))
        assertEquals("Crossed out by Sam Lee", ItemAttribution.crossedOutText("  Sam Lee \n"))
        assertNull(ItemAttribution.crossedOutText(" \n "))
        assertNull(ItemAttribution.crossedOutText(""))
        assertNull(ItemAttribution.crossedOutText(null))
    }

    @Test
    fun `unchecking clears who and when`() {
        val checked = ListItem(name = "Milk").withChecked(true, "Sam", Instant.ofEpochSecond(1))
        assertEquals("Sam", checked.checkedBy)
        val unchecked = checked.withChecked(false, "Sam", Instant.ofEpochSecond(2))
        assertFalse(unchecked.isChecked)
        assertNull(unchecked.checkedBy)
        assertNull(unchecked.checkedAt)
    }

    /**
     * iOS `LinkPreviewTests.insertedLinksArePushedWithTheFirstRow` (LinkPreviewTests.swift:306-333), its rows: an insert
     * (no baseline) carries the link in its full row, through the journal and the first push; an item without one adds
     * nothing. The add bar's insert with a link is `ListDetailViewModel`'s.
     */
    @Test
    fun `inserted links are pushed with the first row`() {
        val kettle = "https://example.com/kettle"
        val item = ListItem(name = "example.com", link = kettle)
        val journal = OfflineItemJournal()
        journal.record(item.id, listId, SyncedItemFields.from(item), baseline = null)
        val stored = SyncJson.decodeFromString<OfflineItemJournal>(SyncJson.encodeToString(journal))
        val entry = stored.entry(item.id)!!
        assertNull(entry.baseline)
        assertEquals(JsonPrimitive(kettle), entry.fields.fullBodyFields()["link"])
        val (_, row) = ItemAttribution.firstPushRow(item, listId, "user-1", adderName = null)
        assertEquals(JsonPrimitive(kettle), row["link"])
        // Without a link, nothing is added to the row.
        assertFalse("link" in SupabaseRows.item(ListItem(name = "Card"), listId, null))
    }
}
