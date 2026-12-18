package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * List groups on the wire (docs/groups/DESIGN.md §4, §5.7): the structure group is five columns, `listBatches` puts a group
 * before its lists, rows decode with and without the new columns, and the server-written rules and stamps reach the models.
 */
class GroupSyncTest {
    private val group = ClearList(name = "Holiday", layout = GroupLayout.GROUP)
    private val inside = ClearList(name = "Packing", groupId = group.id)
    private val plain = ClearList(name = "Groceries")

    @Test
    fun `the structure group is five columns, all sent once any is set`() {
        val row = SupabaseRows.list(inside, "u", soleWriter = true)
        assertEquals(JsonPrimitive(inside.groupId.toString()), row["group_id"])
        assertEquals(JsonNull, row["layout"])
        assertEquals(JsonNull, row["parent_list_id"])
        assertEquals(JsonNull, row["root_list_id"])
        assertEquals(JsonNull, row["sort_order_in_parent"])
        // A full row that sets only the group sends the other four as nulls too.
        val full = SupabaseRows.list(inside, null)
        assertEquals(
            setOf("layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "group_id"),
            full.keys.intersect(SyncedListMetadata.STRUCTURE_COLUMN_NAMES),
        )
        // A list that was never structured sends none of them.
        assertTrue(SupabaseRows.list(plain, null).keys.none { it in SyncedListMetadata.STRUCTURE_COLUMN_NAMES })
        // A group root sends its layout.
        assertEquals(JsonPrimitive("group"), SupabaseRows.list(group, null)["layout"])
    }

    @Test
    fun `listBatches puts a group before the lists in it`() {
        val rows = listOf(inside, plain, group).map { SupabaseRows.list(it, "u", soleWriter = true) }
        val batches = SupabaseRows.listBatches(rows)
        val order = batches.flatten().map { (it["name"] as JsonPrimitive).content }
        assertTrue(order.indexOf("Holiday") < order.indexOf("Packing"), "the group comes first: $order")
        // The group's lists have the group column, so they can't share a POST with the group (different key sets or layers).
        assertTrue(
            batches.indexOfFirst { b -> b.any { (it["name"] as JsonPrimitive).content == "Holiday" } } <
                batches.indexOfFirst { b -> b.any { (it["name"] as JsonPrimitive).content == "Packing" } },
        )
    }

    @Test
    fun `a group root is sent whenever any of its lists is by listing it first`() {
        val rows = listOf(group, inside).map { SupabaseRows.list(it, "u", soleWriter = true) }
        assertEquals(listOf("Holiday", "Packing"), SupabaseRows.listBatches(rows).flatten().map { (it["name"] as JsonPrimitive).content })
    }

    @Test
    fun `lists decode with and without the group and rule columns`() {
        val base =
            """"id":"${group.id}","user_id":"u","name":"G","emoji":"x","list_type":"general","accent_color_hex":"#000000","updated_at":"2026-12-18T09:00:00Z""""
        val older = SyncJson.decodeFromString<RemoteList>("{$base}")
        assertNull(older.groupId)
        assertEquals(ListRules.EVERYDAY, ServerRules.rules(older))
        val newer =
            SyncJson.decodeFromString<RemoteList>(
                "{$base,\"group_id\":\"${inside.groupId}\",\"rule_tick_approval\":true,\"rule_members_clear\":false," +
                    "\"rule_members_delete_own\":false,\"rules_follow_group\":false,\"rules_rev\":3}",
            )
        assertEquals(inside.groupId.toString(), newer.groupId)
        assertEquals(ListRules.CHORES, ServerRules.rules(newer))
        val applied = ServerRules.apply(newer, plain)
        assertEquals(ListRules.CHORES, applied.rules)
        assertFalse(applied.rulesFollowGroup)
        assertEquals(3, applied.rulesRev)
        assertEquals(inside.groupId, SyncedListMetadata.from(newer).applyTo(plain).groupId)
    }

    @Test
    fun `items decode their author, ticker, pending tick and removal stamps`() {
        val me = "00000000-0000-4000-8000-0000000000aa"
        val base =
            """"id":"${UUID.randomUUID()}","list_id":"${group.id}","name":"Milk","quantity":1,"unit":"each","category":"dairy",""" +
                """"sort_order":0,"updated_at":"2026-12-18T09:00:00Z""""
        val pending =
            SyncJson.decodeFromString<RemoteListItem>(
                "{$base,\"is_checked\":false,\"user_id\":\"${me.uppercase()}\",\"tick_pending_by\":\"$me\"," +
                    "\"tick_pending_at\":\"2026-12-18T09:30:00Z\",\"tick_pending_name\":\"Sam\"}",
            )
        val item = ServerRules.apply(pending, ListItem(name = "Milk"))
        assertEquals(me, item.addedByUserId)
        assertTrue(item.isTickPending)
        assertEquals("Sam", item.tickPendingName)
        // A pending tick never rides with a tick.
        val ticked =
            ServerRules.apply(
                SyncJson.decodeFromString<RemoteListItem>(
                    "{$base,\"is_checked\":true,\"checked_by_id\":\"$me\",\"tick_pending_by\":\"$me\"}",
                ),
                item,
            )
        assertFalse(ticked.isTickPending)
        assertEquals(me, ticked.checkedByUserId)
        // An older server sends none of it.
        val older = ServerRules.apply(SyncJson.decodeFromString<RemoteListItem>("{$base,\"is_checked\":false}"), ListItem(name = "Milk"))
        assertNull(older.addedByUserId)
        assertFalse(older.isTickPending)
    }

    @Test
    fun `a not-added tombstone is recognised`() {
        val row =
            "{\"id\":\"${UUID.randomUUID()}\",\"list_id\":\"${group.id}\",\"name\":\"\",\"quantity\":1,\"unit\":\"each\"," +
                "\"category\":\"other\"," +
                "\"sort_order\":0,\"is_checked\":false,\"updated_at\":\"2026-12-18T09:00:00Z\",\"deleted_at\":\"2026-12-18T09:00:00Z\"," +
                "\"removed_kind\":\"not_added\"}"
        assertTrue(ServerRules.isNotAdded(SyncJson.decodeFromString<RemoteListItem>(row)))
        assertFalse(ServerRules.isNotAdded(SyncJson.decodeFromString<RemoteListItem>(row.replace("not_added", "removed"))))
    }

    @Test
    fun `a group in the structure patch comes back in the stored shape`() {
        val metadata = SyncedListMetadata.from(inside)
        val shape = RemoteListShape(id = inside.id.toString(), groupId = inside.groupId.toString().uppercase())
        assertEquals(inside.groupId.toString(), SyncedListMetadata.from(plain).adoptingStructure(shape).groupId)
        assertTrue(metadata.hasStructure)
        val patch: JsonObject = metadata.copy(name = "x").changes(metadata, includeStructure = true)
        assertFalse("group_id" in patch, "an unchanged structure is not resent")
        assertTrue("group_id" in metadata.changes(null, includeStructure = true))
        assertEquals(ShareRole.OWNER, ShareRole.fromRaw("owner"))
    }
}
