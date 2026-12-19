package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A shared group's realtime channel (docs/groups/DESIGN.md §4 §5.23, §5.2): it binds the four tables of §5.23 on the group's own topic,
 * and what arrives on it (a list added to the group, taken out of it, a rules change) shows at once, without a foreground or a reconnect.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRealtimeTest {
    private val me = "user-a"
    private val owner = "owner-x"
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = FakeBackend()
    private val at = Instant.parse("2026-12-18T09:30:00Z")
    private val groupId = UUID.randomUUID()
    private val packing = UUID.randomUUID()
    private val food = UUID.randomUUID()

    private class QuietSocket : RealtimeSocket {
        override fun send(text: String): Boolean = true

        override fun close(code: Int) = Unit
    }

    private fun TestScope.engine(): SharedListSyncEngine {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        val realtime =
            RealtimeClient(
                backgroundScope,
                RealtimeSocketFactory {
                    _,
                    _,
                    _,
                    ->
                    QuietSocket()
                },
                "https://example.invalid",
                "anon",
            ) { "jwt" }
        return SharedListSyncEngine(auth, server, store, prefs, backgroundScope, realtime = realtime, clock = { at })
    }

    private fun row(
        id: UUID,
        name: String,
        layout: String? = null,
        inGroup: Boolean = true,
        ticksNeedApproval: Boolean? = null,
    ) = RemoteList(
        id = id.toString(),
        userId = owner,
        name = name,
        emoji = "📝",
        listType = "general",
        accentColorHex = "#007AFF",
        updatedAt = "2026-12-18T09:00:00+00:00",
        layout = layout,
        groupId = groupId.toString().takeIf { inGroup && layout == null },
        ruleTickApproval = ticksNeedApproval,
    )

    /** A member of the group (an editor), who already has Packing; Food is on the server but not here yet. */
    private fun joined() {
        store.put(
            ClearList(
                id = groupId,
                name = "Holiday",
                layout = GroupLayout.GROUP,
                isSharedRemotely = true,
                sharedAccountScope = me,
                shareRole = ShareRole.EDITOR,
                shareOwnerId = owner,
            ),
        )
        server.remoteLists[groupId] = row(groupId, "Holiday", layout = GroupLayout.GROUP)
        server.remoteLists[packing] = row(packing, "Packing")
        server.myShares = listOf(ListShareMember("m-g", groupId.toString(), me, "editor"))
        server.members = server.myShares
    }

    private fun listChange(
        id: UUID,
        inGroup: Boolean = true,
        kind: RealtimePostgresChange.Kind = RealtimePostgresChange.Kind.INSERT,
    ) = RealtimePostgresChange(
        kind,
        "grocery_lists",
        JsonObject(
            mapOf(
                "id" to JsonPrimitive(id.toString()),
                "group_id" to if (inGroup) JsonPrimitive(groupId.toString()) else kotlinx.serialization.json.JsonNull,
            ),
        ),
        JsonObject(emptyMap()),
    )

    @Test
    fun `a group binds its own row, its lists, its members and its feed on its own topic`() {
        val g = groupId.toString()
        assertEquals(
            listOf(
                RealtimePostgresBinding("*", "grocery_lists", "id=eq.$g"),
                RealtimePostgresBinding("*", "grocery_lists", "group_id=eq.$g"),
                RealtimePostgresBinding("*", "list_shares", "list_id=eq.$g"),
                RealtimePostgresBinding("INSERT", "list_activity", "list_id=eq.$g"),
            ),
            GroupChannel.bindings(groupId),
        )
    }

    @Test
    fun `events are routed by row on a group's channel`() {
        val other = UUID.randomUUID()

        fun route(
            table: String,
            vararg fields: Pair<String, UUID>,
        ) = GroupChannel.route(table, JsonObject(fields.associate { it.first to JsonPrimitive(it.second.toString()) }), groupId)
        assertEquals(TreeRoute.Root, route("grocery_lists", "id" to groupId))
        assertEquals(TreeRoute.GroupList, route("grocery_lists", "id" to food, "group_id" to groupId))
        assertEquals(TreeRoute.Drop, route("grocery_lists", "id" to food, "group_id" to other))
        assertEquals(TreeRoute.Drop, route("list_items", "list_id" to food))
        assertEquals(TreeRoute.Activity, route("list_activity", "list_id" to groupId))
        assertEquals(TreeRoute.Shares, route("list_shares", "list_id" to groupId))
    }

    @Test
    fun `opening a group joins it with the group bindings and no item bindings`() =
        runTest(UnconfinedTestDispatcher()) {
            joined()
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()
            assertEquals(GroupChannel.bindings(groupId), engine.boundBindings(groupId))
        }

    @Test
    fun `a list added to the group shows at once, with the group's role`() =
        runTest(UnconfinedTestDispatcher()) {
            joined()
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()
            assertNull(store.lists[food])

            // An admin moves Food into the group: its row arrives on the group's channel.
            server.remoteLists[food] = row(food, "Food")
            engine.handleRemoteChange(listChange(food), groupId)
            runCurrent()
            val copy = assertNotNull(store.lists[food], "the list is here without a foreground or a reconnect")
            assertEquals(ShareRole.EDITOR, copy.shareRole)
            assertEquals(groupId, copy.groupId)
            assertTrue(copy.isSharedRemotely)
        }

    @Test
    fun `a list taken out of the group goes at once, unless it has its own share`() =
        runTest(UnconfinedTestDispatcher()) {
            joined()
            server.remoteLists[food] = row(food, "Food")
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()
            assertEquals(ShareRole.EDITOR, store.lists.getValue(food).shareRole)

            // Food leaves the group: a group-only member no longer sees it. Another event on the channel pulls the group.
            server.remoteLists.remove(food)
            engine.handleRemoteChange(listChange(packing, kind = RealtimePostgresChange.Kind.UPDATE), groupId)
            runCurrent()
            assertEquals(ShareRole.REVOKED, store.lists.getValue(food).shareRole)
            assertEquals(ShareRole.EDITOR, store.lists.getValue(packing).shareRole)
        }

    @Test
    fun `the group's own row pulls the group even when this account wrote it`() =
        runTest(UnconfinedTestDispatcher()) {
            joined()
            server.remoteLists[food] = row(food, "Food")
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()
            assertEquals(ShareRole.EDITOR, store.lists.getValue(food).shareRole)

            // Another device of this account takes Food out: the group's row arrives stamped with this account.
            server.remoteLists.remove(food)
            val echo =
                RealtimePostgresChange(
                    RealtimePostgresChange.Kind.UPDATE,
                    "grocery_lists",
                    JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(groupId.toString()),
                            "user_id" to JsonPrimitive(owner),
                            "name" to JsonPrimitive("Holiday"),
                            "emoji" to JsonPrimitive("📝"),
                            "list_type" to JsonPrimitive("general"),
                            "accent_color_hex" to JsonPrimitive("#007AFF"),
                            "updated_at" to JsonPrimitive("2026-12-18T09:00:00+00:00"),
                            "last_modified_by" to JsonPrimitive(me),
                        ),
                    ),
                    JsonObject(emptyMap()),
                )
            engine.handleRemoteChange(echo, groupId)
            runCurrent()
            assertEquals(ShareRole.REVOKED, store.lists.getValue(food).shareRole)
        }

    @Test
    fun `a rules change on a list of the group shows at once`() =
        runTest(UnconfinedTestDispatcher()) {
            joined()
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()
            assertEquals(
                false,
                store.lists
                    .getValue(packing)
                    .rules.tickApproval,
            )

            // The owner turns approval on for the group: the server rewrites every list that follows it.
            server.remoteLists[packing] = row(packing, "Packing", ticksNeedApproval = true)
            engine.handleRemoteChange(listChange(packing, kind = RealtimePostgresChange.Kind.UPDATE), groupId)
            runCurrent()
            assertEquals(
                true,
                store.lists
                    .getValue(packing)
                    .rules.tickApproval,
            )
        }

    @Test
    fun `closing the group's page leaves the channel`() =
        runTest(UnconfinedTestDispatcher()) {
            joined()
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.subscribe(store.lists.getValue(groupId))
            runCurrent()
            engine.unsubscribe(groupId)
            assertNull(engine.boundBindings(groupId))
        }
}
