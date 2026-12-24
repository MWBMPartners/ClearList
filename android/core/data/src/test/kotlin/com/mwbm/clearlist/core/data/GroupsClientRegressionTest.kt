package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ItemRemoval
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.StoredTick
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The client side of docs/groups/DESIGN.md §6.3 ("Old-app compatibility") and the group pieces GI-02 closed, ported from iOS
 * `GroupsClientRegressionTests` under its names. A refused removal, a held or dropped tick and a refused add (a `not_added`
 * tombstone) each end, after one pull, with the server's state locally and an empty queue, and nothing is sent twice (no loop, no
 * retry storm). A real [SharedListSyncEngine] over the in-memory store and a scripted server. No network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupsClientRegressionTest {
    /** [FakeBackend] with the answers a server under rules would give to a removal and a tick. */
    private class RulesServer(
        val fake: FakeBackend = FakeBackend(),
    ) : SharedListBackend by fake {
        var removal: ItemRemoval = ItemRemoval.REMOVED
        var stored: StoredTick? = null
        val removals = mutableListOf<UUID>()
        var patches = 0

        override suspend fun removeListItem(itemId: UUID): ItemRemoval {
            fake.calls += "delete"
            removals += itemId
            return removal
        }

        override suspend fun patchListItemRowStored(
            itemId: UUID,
            fields: JsonObject,
        ): StoredTick? {
            if (fake.offline) throw java.io.IOException("offline")
            patches++
            return stored
        }
    }

    private val me = "user-a"
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = RulesServer()
    private val at = Instant.parse("2026-12-18T09:30:00Z")

    private fun TestScope.engine(): SharedListSyncEngine {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        return SharedListSyncEngine(auth, server, store, prefs, backgroundScope, clock = { at })
    }

    private fun row(
        item: ListItem,
        listId: UUID,
        by: String = "someone-else",
        checked: Boolean = item.isChecked,
        pendingBy: String? = null,
        deletedAt: String? = null,
        removedKind: String? = null,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = listId.toString(),
        name = item.name,
        quantity = 1.0,
        unit = "each",
        category = "other",
        sortOrder = item.sortOrder,
        isChecked = checked,
        deletedAt = deletedAt,
        updatedAt = "2026-12-18T09:00:00.000001+00:00",
        userId = by,
        tickPendingBy = pendingBy,
        tickPendingAt = pendingBy?.let { "2026-12-18T09:20:00+00:00" },
        tickPendingName = pendingBy?.let { "Me" },
        removedKind = removedKind,
        removedAt = deletedAt,
    )

    private data class Setup(
        val list: ClearList,
        val milk: ListItem,
        val bread: ListItem,
    )

    private fun groceries(
        role: ShareRole = ShareRole.EDITOR,
        rules: ListRules = ListRules.EVERYDAY,
    ): Setup {
        val owner = if (role == ShareRole.OWNER) me else "owner-x"
        val list =
            ClearList(
                name = "Chores",
                isSharedRemotely = true,
                sharedAccountScope = me,
                shareRole = role,
                shareOwnerId = owner,
                rules = rules,
            )
        val milk = ListItem(name = "Milk", sortOrder = 0, addedByUserId = me)
        val bread = ListItem(name = "Bread", sortOrder = 1, addedByUserId = "someone-else")
        store.put(list, milk, bread)
        server.fake.remoteLists[list.id] =
            RemoteList(
                id = list.id.toString(),
                userId = owner,
                name = "Chores",
                emoji = list.emoji,
                listType = list.listType.raw,
                accentColorHex = list.accentColorHex,
                updatedAt = "2026-12-18T09:00:00+00:00",
                ruleTickApproval = rules.tickApproval,
                ruleMembersClear = rules.membersClear,
                ruleMembersDeleteOwn = rules.membersDeleteOwn,
            )
        server.fake.remoteItems[list.id] = listOf(row(milk, list.id, me), row(bread, list.id))
        server.fake.members = listOf(ListShareMember("m-me", list.id.toString(), me, role.name.lowercase()))
        return Setup(list, milk, bread)
    }

    private suspend fun TestScope.started(): SharedListSyncEngine {
        val engine = engine()
        engine.configure()
        runCurrent()
        return engine
    }

    /** Every pass that could send something again: foreground, a reconnect-style full pull, and a new launch on the same queues. */
    private suspend fun TestScope.passes(engine: SharedListSyncEngine) {
        repeat(3) {
            engine.handleForeground()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
        }
        val relaunched = engine()
        relaunched.configure()
        runCurrent()
        relaunched.handleForeground()
        runCurrent()
    }

    // A refused removal

    /** The server keeps the item and says so (`deleted_at` null): the tombstone is dropped, the row comes back, and a later pass sends nothing more. */
    @Test
    fun `a refused removal comes back and leaves nothing queued`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, bread) = groceries(rules = ListRules.CHORES)
            val engine = started()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            server.removal = ItemRemoval.REFUSED
            store.items.remove(bread.id)
            engine.itemWillBeDeleted(bread, list)
            runCurrent()

            assertEquals(listOf(RuleRefusal(list.id, RuleRefusal.Kind.REMOVE)), refusals, "the person is told once")
            assertEquals("Bread", store.item(bread.id)?.name, "the server's row is back")
            assertTrue(engine.pendingDeletes.isEmpty())
            passes(engine)
            assertEquals(listOf(bread.id), server.removals, "nothing is sent again")
            assertTrue(engine.pendingDeletes.isEmpty())
            assertNotNull(store.item(bread.id))
            assertEquals(1, refusals.size)
        }

    // A tick the server drops or holds

    /** A dropped tick snaps back to what the server stored, tells the person, and isn't sent again. */
    @Test
    fun `a dropped tick snaps back without a loop`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, bread) = groceries(rules = ListRules.EVERYDAY.copy(membersTick = false))
            val engine = started()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            server.stored = StoredTick(bread.id.toString(), isChecked = false, tickPendingBy = null)
            val ticked = bread.withChecked(true, "Me", at)
            store.items[bread.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()

            assertEquals(listOf(RuleRefusal(list.id, RuleRefusal.Kind.TICK)), refusals)
            val stored = store.item(bread.id)!!
            assertFalse(stored.isChecked)
            assertFalse(stored.isTickPending)
            assertTrue(engine.pendingUpserts.isEmpty())
            assertEquals(1, server.patches)
            passes(engine)
            assertEquals(1, server.patches, "nothing is sent again")
            assertEquals(1, refusals.size)
        }

    /** Under approval the row waits at once, the tick goes up as a tick, and the server's pending answer agrees. */
    @Test
    fun `a tick under approval waits at once and the server agrees`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, _) = groceries(rules = ListRules.CHORES)
            val engine = started()
            server.fake.offline = true
            val ticked = milk.withChecked(true, "Me", at)
            store.items[milk.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()
            assertTrue(milk.id in engine.optimisticPendingTickIds.value, "shown as waiting before anything is sent")

            server.fake.offline = false
            server.stored = StoredTick(milk.id.toString(), isChecked = false, tickPendingBy = me)
            server.fake.remoteItems[list.id] =
                server.fake.remoteItems.getValue(list.id).map {
                    if (it.id ==
                        milk.id.toString()
                    ) {
                        it.copy(tickPendingBy = me, tickPendingAt = "2026-12-18T09:20:00+00:00", tickPendingName = "Me")
                    } else {
                        it
                    }
                }
            engine.handleForeground()
            runCurrent()
            val stored = store.item(milk.id)!!
            assertTrue(stored.isTickPending)
            assertFalse(stored.isChecked)
            assertEquals(me, stored.tickPendingBy)
            assertTrue(milk.id !in engine.optimisticPendingTickIds.value, "the ask is spent")
            assertEquals(1, server.patches)
        }

    /** Offline the tick stays waiting, and goes up with the next pass, once. */
    @Test
    fun `a waiting tick survives being offline and is sent once`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, _) = groceries(rules = ListRules.CHORES)
            val engine = started()
            server.fake.offline = true
            val ticked = milk.withChecked(true, "Me", at)
            store.items[milk.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()
            assertTrue(milk.id in engine.optimisticPendingTickIds.value, "still waiting, still shown so")
            assertEquals(listOf(milk.id.toString()), engine.pendingUpserts)

            server.fake.offline = false
            server.stored = StoredTick(milk.id.toString(), isChecked = false, tickPendingBy = me)
            engine.handleForeground()
            runCurrent()
            passes(engine)
            assertEquals(1, server.patches, "sent once")
            assertTrue(engine.pendingUpserts.isEmpty())
        }

    /** A waiting tick the server hasn't heard of is taken back on the device alone. */
    @Test
    fun `a waiting tick not yet sent is withdrawn locally`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, _) = groceries(rules = ListRules.CHORES)
            val engine = started()
            server.fake.offline = true
            val ticked = milk.withChecked(true, "Me", at)
            store.items[milk.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()
            assertTrue(milk.id in engine.optimisticPendingTickIds.value)

            // Un-ticked again before anything was sent: the waiting mark goes, and nothing is ever sent for it.
            val back = ticked.withChecked(false, null, at)
            store.items[milk.id] = list.id to back
            engine.pushItem(back, list)
            runCurrent()
            assertTrue(milk.id !in engine.optimisticPendingTickIds.value)
            server.fake.offline = false
            engine.handleForeground()
            runCurrent()
            assertEquals(0, server.patches)
            assertFalse(store.item(milk.id)!!.isChecked)
        }

    /** A pull while the tick is still to be sent doesn't un-wait it, and a merge doesn't tick it for good. */
    @Test
    fun `a pull does not undo a waiting tick`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, _) = groceries(rules = ListRules.CHORES)
            val engine = started()
            server.fake.offline = true
            val ticked = milk.withChecked(true, "Me", at)
            store.items[milk.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()
            engine.applyRemoteItem(row(milk, list.id, me), list, pulse = false)
            runCurrent()
            assertTrue(milk.id in engine.optimisticPendingTickIds.value, "shown as waiting until the server answers")
            assertEquals(listOf(milk.id.toString()), engine.pendingUpserts, "the tick is still to be sent")
        }

    // A refused add

    /** A refused add is stored as a `not_added` tombstone: the pull removes the row here, says so once, and nothing is left to send. */
    @Test
    fun `a refused add ends as a tombstone with the notice`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, _) = groceries()
            val engine = started()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            val beer = ListItem(name = "Beer", addedByUserId = me)
            store.items[beer.id] = list.id to beer
            val now =
                java.time.OffsetDateTime
                    .ofInstant(Instant.now(), java.time.ZoneOffset.UTC)
                    .toString()
            // The server accepts the insert and stores it removed, as the backend does (§6.3).
            server.fake.remoteItems[list.id] =
                server.fake.remoteItems.getValue(list.id) + row(beer, list.id, by = me, deletedAt = now, removedKind = "not_added")
            engine.pushItem(beer, list)
            runCurrent()
            passes(engine)

            assertNull(store.item(beer.id), "the refused add is gone here too")
            assertEquals(listOf(RuleRefusal(list.id, RuleRefusal.Kind.ADD)), refusals)
            assertEquals(1, server.fake.upserted.size, "it isn't sent again")
            assertTrue(engine.pendingUpserts.isEmpty())
        }

    // Group channel

    private val groupId = UUID.randomUUID()

    /** A list added to a shared group appears at once, from the group's own channel. */
    @Test
    fun `a list added to a shared group appears live`() =
        runTest(UnconfinedTestDispatcher()) {
            val group =
                ClearList(
                    id = groupId,
                    name = "Holiday",
                    layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP,
                    isSharedRemotely = true,
                    sharedAccountScope = me,
                    shareRole = ShareRole.EDITOR,
                    shareOwnerId = "owner-x",
                )
            store.put(group)
            val remote =
                RemoteList(
                    id = groupId.toString(),
                    userId = "owner-x",
                    name = "Holiday",
                    emoji = "📝",
                    listType = "general",
                    accentColorHex = "#007AFF",
                    updatedAt = "2026-12-18T09:00:00+00:00",
                    layout = "group",
                )
            server.fake.remoteLists[groupId] = remote
            server.fake.myShares = listOf(ListShareMember("m-g", groupId.toString(), me, "editor"))
            server.fake.members = server.fake.myShares
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val realtime =
                com.mwbm.clearlist.core.network.RealtimeClient(
                    backgroundScope,
                    com.mwbm.clearlist.core.network.RealtimeSocketFactory { _, _, _ ->
                        object : com.mwbm.clearlist.core.network.RealtimeSocket {
                            override fun send(text: String) = true

                            override fun close(code: Int) = Unit
                        }
                    },
                    "https://example.invalid",
                    "anon",
                ) { "jwt" }
            val engine = SharedListSyncEngine(auth, server, store, prefs, backgroundScope, realtime = realtime, clock = { at })
            engine.configure()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()

            val added = UUID.randomUUID()
            server.fake.remoteLists[added] =
                remote.copy(id = added.toString(), name = "Packing", layout = null, groupId = groupId.toString())
            engine.handleRemoteChange(
                com.mwbm.clearlist.core.network.RealtimePostgresChange(
                    com.mwbm.clearlist.core.network.RealtimePostgresChange.Kind.INSERT,
                    "grocery_lists",
                    kotlinx.serialization.json.JsonObject(
                        mapOf(
                            "id" to kotlinx.serialization.json.JsonPrimitive(added.toString()),
                            "group_id" to kotlinx.serialization.json.JsonPrimitive(groupId.toString()),
                        ),
                    ),
                    kotlinx.serialization.json.JsonObject(emptyMap()),
                ),
                groupId,
            )
            runCurrent()
            val copy = assertNotNull(store.lists[added])
            assertTrue(copy.isSharedRemotely)
            assertEquals(ShareRole.EDITOR, copy.shareRole, "the folder's role reaches the list")
            assertEquals(GroupChannel.bindings(groupId), engine.boundBindings(groupId))
        }

    // Pure parts

    @Test
    fun `the group channel binds the four tables of section 523`() {
        val g = groupId.toString()
        val bindings = GroupChannel.bindings(groupId)
        assertEquals(listOf("grocery_lists", "grocery_lists", "list_shares", "list_activity"), bindings.map { it.table })
        assertEquals(listOf("id=eq.$g", "group_id=eq.$g", "list_id=eq.$g", "list_id=eq.$g"), bindings.map { it.filter })
        assertEquals("INSERT", bindings.last().event)
    }

    @Test
    fun `the group pull asks for live lists and known tombstones`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val path =
            com.mwbm.clearlist.core.network.SupabaseRest
                .groupPath(groupId, listOf(b, a))
        assertTrue(path.startsWith("/rest/v1/grocery_lists?group_id=eq.$groupId&or=(deleted_at.is.null,id.in.("))
        assertTrue(path.endsWith(")&select=*&order=id.asc&limit=100"))
        assertTrue(path.contains(listOf(a.toString(), b.toString()).sorted().joinToString(",")))
        assertTrue(
            com.mwbm.clearlist.core.network.SupabaseRest
                .groupPath(groupId, emptyList())
                .contains("&deleted_at=is.null&"),
        )
    }

    @Test
    fun `a group list event is known by its group new or old`() {
        fun route(
            record: Map<String, String?>,
            old: Map<String, String?>,
        ) = GroupChannel.route(
            "grocery_lists",
            kotlinx.serialization.json.JsonObject(record.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }),
            groupId,
            kotlinx.serialization.json.JsonObject(old.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }),
        )
        assertEquals(TreeRoute.GroupList, route(mapOf("group_id" to groupId.toString()), emptyMap()))
        assertEquals(TreeRoute.GroupList, route(mapOf("group_id" to null), mapOf("group_id" to groupId.toString().uppercase())))
        assertEquals(TreeRoute.Drop, route(mapOf("group_id" to UUID.randomUUID().toString()), emptyMap()))
    }

    @Test
    fun `lists held only through the group go with it`() =
        runTest(UnconfinedTestDispatcher()) {
            val packing = UUID.randomUUID()
            val food = UUID.randomUUID()
            val group =
                ClearList(
                    id = groupId,
                    name = "Holiday",
                    layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP,
                    isSharedRemotely = true,
                    sharedAccountScope = me,
                    shareRole = ShareRole.EDITOR,
                    shareOwnerId = "owner-x",
                )
            store.put(group)
            val base =
                RemoteList(
                    id = groupId.toString(),
                    userId = "owner-x",
                    name = "Holiday",
                    emoji = "📝",
                    listType = "general",
                    accentColorHex = "#007AFF",
                    updatedAt = "2026-12-18T09:00:00+00:00",
                    layout = "group",
                )
            server.fake.remoteLists[groupId] = base
            server.fake.remoteLists[packing] =
                base.copy(id = packing.toString(), name = "Packing", layout = null, groupId = groupId.toString())
            server.fake.remoteLists[food] = base.copy(id = food.toString(), name = "Food", layout = null, groupId = groupId.toString())
            server.fake.myShares =
                listOf(ListShareMember("m-g", groupId.toString(), me, "editor"), ListShareMember("m-p", packing.toString(), me, "viewer"))
            server.fake.members = server.fake.myShares
            val engine = started()
            engine.reconcileAllShared()
            runCurrent()
            // The group's membership ends: Food, held only through it, goes; Packing has its own share and stays at that role.
            server.fake.remoteLists.remove(groupId)
            server.fake.remoteLists.remove(food)
            server.fake.myShares = listOf(ListShareMember("m-p", packing.toString(), me, "viewer"))
            server.fake.members = server.fake.myShares
            engine.reconcileAllShared()
            runCurrent()
            assertEquals(ShareRole.REVOKED, store.lists.getValue(food).shareRole)
            assertEquals(ShareRole.VIEWER, store.lists.getValue(packing).shareRole)
        }

    // Archive

    @Test
    fun `the archive shows an archived group with all its lists and loose ones alone`() {
        fun group(
            name: String,
            archived: Boolean = false,
        ) = ClearList(name = name, layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP, isArchived = archived)

        fun list(
            name: String,
            group: ClearList? = null,
            archived: Boolean = false,
        ) = ClearList(name = name, groupId = group?.id, isArchived = archived)
        val gone = group("Gone", archived = true)
        val live = group("Live")
        val a = list("A", gone)
        val b = list("B", gone, archived = true)
        val c = list("C", live, archived = true)
        val loose = list("Loose", archived = true)
        val open = list("Open", live)
        val all = listOf(gone, live, a, b, c, loose, open)
        val content =
            com.mwbm.clearlist.core.featureslogic.ArchiveContent.of(
                all.filter { it.isArchived },
                emptyMap(),
                ClearList.GUEST_SCOPE,
                allLists = all,
            )
        val lines =
            content.rows.map {
                when (it) {
                    is com.mwbm.clearlist.core.featureslogic.ArchiveRow.Header -> "[${it.group.name}]"
                    is com.mwbm.clearlist.core.featureslogic.ArchiveRow.Line -> (if (it.nested) "  " else "") + it.entry.list.name
                }
            }
        val gone2 = lines.indexOf("Gone")
        assertEquals(setOf("  A", "  B"), lines.subList(gone2 + 1, gone2 + 3).toSet(), "an archived folder brings every list")
        assertTrue("[Live]" in lines && lines[lines.indexOf("[Live]") + 1] == "  C", "a live folder shows only what was archived")
        assertTrue("  Open" !in lines && "Open" !in lines)
        assertTrue("Loose" in lines, "a loose list is alone")
    }

    // Widgets

    @Test
    fun `a widget item says when its tick is waiting and older snapshots read fine`() {
        val plain =
            com.mwbm.clearlist.core.featureslogic
                .WidgetItemSnapshot("2", "Eggs", "🥚", 1.0, "each", isChecked = false)
        assertFalse(plain.isPending, "an ordinary item is not marked")
        assertTrue(plain.copy(isPending = true).isPending)
    }

    // Links

    @Test
    fun `a groups invite link carries its list count and a plain one does not`() {
        assertEquals(
            "https://clearl1st.mwbm.io/join?token=abc",
            com.mwbm.clearlist.core.network.ShareLinks
                .listInvite("abc"),
        )
        assertEquals(
            "https://clearl1st.mwbm.io/join?token=abc&layout=group&lists=4",
            com.mwbm.clearlist.core.network.ShareLinks
                .listInvite("abc", groupLists = 4),
        )
        assertTrue(
            com.mwbm.clearlist.core.network.ShareLinks
                .listInvite("abc", groupLists = 400)
                .endsWith("&lists=50"),
        )
        assertTrue(
            com.mwbm.clearlist.core.network.ShareLinks
                .listInvite("abc", groupLists = -3)
                .endsWith("&lists=0"),
        )
        // The token still joins from a group's link.
        assertEquals(
            "abc",
            com.mwbm.clearlist.core.network.ShareLinks
                .joinToken("https://clearl1st.mwbm.io/join?token=abc&layout=group&lists=4"),
        )
    }

    // Server replies

    @Test
    fun `the add and remove replies are read`() {
        val g = UUID.randomUUID()
        val l = UUID.randomUUID()
        val added =
            com.mwbm.clearlist.core.network.GroupsWire.moveReply(
                """{"groupId":"${g.toString().uppercase()}","listId":"$l","ownerId":"$g","moved":false}""",
            )
        assertEquals(g, added.groupId)
        assertEquals(l, added.listId)
        assertFalse(added.moved)
        assertEquals(
            g,
            com.mwbm.clearlist.core.network.GroupsWire
                .moveReply("""{"groupId":"$g","listId":"$l","moved":true}""")
                .groupId,
        )
        assertNull(
            com.mwbm.clearlist.core.network.GroupsWire
                .moveReply("""{"groupId":null,"listId":"$l","moved":false}""")
                .groupId,
        )
    }

    @Test
    fun `the refusals of section four are read and worded`() {
        fun refusal(body: String) =
            com.mwbm.clearlist.core.network.GroupError
                .from(400, body)
        assertEquals(
            com.mwbm.clearlist.core.network.GroupError.Reason.INVALID_REQUEST,
            refusal("""{"code":"22023","message":"invalid_request"}""").reason,
        )
        val deleted = refusal("""{"code":"23514","hint":"deleted","message":"clearlist_tree: deleted"}""")
        assertEquals(com.mwbm.clearlist.core.network.GroupError.Reason.DELETED, deleted.reason)
        assertEquals("That list was deleted.", deleted.text())
        assertEquals("A folder can't go in a folder.", refusal("""{"code":"23514","hint":"group_top_level"}""").text())
        assertEquals("Admins of a list in a folder are the folder's. Change them on the folder.", refusal("""{"code":"22023"}""").text())
        val unknown = refusal("""{"code":"23514","hint":"nonsense"}""").text()
        for (hint in listOf("not_a_group", "group_missing", "in_other_group", "has_bills", "too_many", "other_owner", "group_top_level")) {
            assertTrue(refusal("""{"code":"23514","hint":"$hint"}""").text() != unknown, hint)
        }
    }
}
