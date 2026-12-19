package com.mwbm.clearlist.core.wear

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a standalone watch makes of the server's rows (docs/widgets/DESIGN.md §8.6, W42): snapshot v2 with the List Rules applied. */
class StandaloneSnapshotsTest {
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val sam = "aaaaaaaa-0000-4000-8000-000000000002"

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun list(
        id: String,
        owner: String = me,
        extra: String = "",
        type: String = "todo",
    ) = obj(
        """{"id":"$id","user_id":"$owner","name":"List $id","emoji":"📝","list_type":"$type","accent_color_hex":"#FF9500","is_pinned":false,"deleted_at":null$extra}""",
    )

    private fun item(
        id: String,
        author: String = me,
        extra: String = "",
    ) = obj(
        """{"id":"$id","user_id":"$author","name":"Item $id","emoji":"","quantity":1,"unit":"each","category":"other","is_checked":false,"sort_order":${id.length},"deleted_at":null$extra}""",
    )

    private fun build(
        lists: List<kotlinx.serialization.json.JsonObject>,
        items: Map<String, List<kotlinx.serialization.json.JsonObject>>,
        members: Map<String, StandaloneSnapshots.Membership> = emptyMap(),
    ) = StandaloneSnapshots.build(lists, items, members, me, "acct")

    @Test
    fun `the person's own unshared list offers everything and is not read-only`() {
        val built = build(listOf(list("l1", type = "grocery")), mapOf("l1" to listOf(item("a"), item("b", extra = ",\"is_checked\":true"))))
        val l = built.single()
        assertEquals(true, l.canAdd)
        assertEquals(true, l.isAdmin)
        assertEquals(false, l.isShared)
        assertEquals(false, l.needsApproval)
        assertEquals(false, l.isReadOnly)
        assertEquals("acct", l.accountScope)
        assertEquals(listOf("allowed", "allowed"), l.items.map { it.tick })
        assertEquals("l1", StandaloneSnapshots.groceryId(built))
    }

    @Test
    fun `a member of an approval list ticks as pending and may not add or review, and is a chore-doer`() {
        val l = list("l2", owner = sam, extra = ",\"rule_tick_approval\":true,\"rule_members_clear\":false")
        val membership = StandaloneSnapshots.Membership("editor", isAdmin = false, members = 2)
        val built =
            build(
                listOf(l),
                mapOf(
                    "l2" to listOf(item("a", author = sam, extra = ",\"assignee_id\":\"$me\",\"assignee_name\":\"You\"")),
                ),
                mapOf("l2" to membership),
            )
        val out = built.single()
        assertEquals(true, out.needsApproval)
        assertEquals(false, out.isAdmin)
        assertEquals("pending", out.items.single().tick)
        assertEquals(true, out.items.single().assignedToMe)
        assertEquals(WatchChores.Pane.MINE, WatchChores.make(built).pane)
    }

    @Test
    fun `an admin sees other people's waiting ticks by name, a member sees only their own`() {
        val pending = ",\"tick_pending_by\":\"$sam\",\"tick_pending_name\":\"Sam\",\"tick_pending_at\":\"2026-12-18T09:00:00.123456+00:00\""
        val rows = mapOf("l3" to listOf(item("a", author = me, extra = pending)))
        val admin =
            build(
                listOf(list("l3", extra = ",\"rule_tick_approval\":true")),
                rows,
                mapOf(
                    "l3" to StandaloneSnapshots.Membership("owner", true, 2),
                ),
            )
        assertEquals(
            "Sam",
            admin
                .single()
                .items
                .single()
                .pendingBy,
        )
        assertEquals(WatchChores.Pane.APPROVALS, WatchChores.make(admin).pane)
        val member =
            build(
                listOf(list("l3", owner = sam, extra = ",\"rule_tick_approval\":true")),
                rows,
                mapOf(
                    "l3" to StandaloneSnapshots.Membership("editor", false, 2),
                ),
            )
        assertNull(
            member
                .single()
                .items
                .single()
                .pendingBy,
        )
    }

    @Test
    fun `a viewer's list is read-only and refuses every tap`() {
        val built =
            build(
                listOf(list("l4", owner = sam)),
                mapOf("l4" to listOf(item("a"))),
                mapOf(
                    "l4" to StandaloneSnapshots.Membership("viewer", false, 2),
                ),
            )
        assertEquals(true, built.single().isReadOnly)
        assertEquals(false, built.single().canAdd)
        assertEquals(
            "refused",
            built
                .single()
                .items
                .single()
                .tick,
        )
    }

    @Test
    fun `deleted, archived and group lists, and removed or crossed-out items, are left out`() {
        val lists =
            listOf(
                list("keep"),
                obj(list("gone").toString().replace("\"deleted_at\":null", "\"deleted_at\":\"2026-12-01T00:00:00Z\"")),
                list("old", extra = ",\"is_archived\":true"),
                list("grp", extra = ",\"layout\":\"group\""),
            )
        val items =
            mapOf(
                "keep" to
                    listOf(
                        item("a"),
                        item("b", extra = ",\"removed_at\":\"2026-12-01T00:00:00Z\""),
                        item("c", extra = ",\"crossed_out_at\":\"2026-12-01T00:00:00Z\""),
                    ),
            )
        val built = build(lists, items)
        assertEquals(listOf("keep"), built.map { it.id })
        assertEquals(listOf("a"), built.single().items.map { it.id })
    }

    @Test
    fun `the members reply names the role, admin status and head count`() {
        val reply =
            Json.parseToJsonElement(
                """{"listId":"x","myRole":"editor","members":[{"userId":"$sam","role":"owner","isAdmin":false},{"userId":"${me.uppercase()}","role":"editor","isAdmin":true}]}""",
            )
        assertEquals(StandaloneSnapshots.Membership("editor", true, 2), StandaloneSnapshots.membership(reply, me))
        assertNull(StandaloneSnapshots.membership(Json.parseToJsonElement("""{"error":"no"}"""), me))
    }

    @Test
    fun `item names split as the phone splits them`() {
        assertEquals(listOf("milk", "eggs", "bread", "butter"), WatchItemNames.names("milk and eggs, bread; also butter"))
        assertTrue(WatchItemNames.names("  ").isEmpty())
    }
}
