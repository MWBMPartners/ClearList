package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Importing a shared group (docs/groups/DESIGN.md §5.2, §5.7): the role on a list is the higher of the group role and the list
 * role, a list-level share whose group can't be read is a normal list, and access ends by path (the group, the list's own share).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupImportTest {
    private val me = "user-a"
    private val owner = "owner-x"
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = FakeBackend()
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
        id: UUID,
        name: String,
        layout: String? = null,
        groupId: UUID? = null,
        deletedAt: String? = null,
    ) = RemoteList(
        id = id.toString(),
        userId = owner,
        name = name,
        emoji = "📝",
        listType = "general",
        accentColorHex = "#007AFF",
        updatedAt = "2026-12-18T09:00:00+00:00",
        deletedAt = deletedAt,
        layout = layout,
        groupId = groupId?.toString(),
    )

    private val groupId = UUID.randomUUID()
    private val packing = UUID.randomUUID()
    private val food = UUID.randomUUID()

    /** This account is a member of the group (the role [groupRole]); the group holds Packing and Food on the server. */
    private fun joinedGroup(groupRole: ShareRole = ShareRole.EDITOR) {
        val group =
            ClearList(
                id = groupId,
                name = "Holiday",
                layout = GroupLayout.GROUP,
                isSharedRemotely = true,
                sharedAccountScope = me,
                shareRole = groupRole,
                shareOwnerId = owner,
            )
        store.put(group)
        server.remoteLists[groupId] = row(groupId, "Holiday", layout = GroupLayout.GROUP)
        server.remoteLists[packing] = row(packing, "Packing", groupId = groupId)
        server.remoteLists[food] = row(food, "Food", groupId = groupId)
        server.myShares = listOf(ListShareMember("m-g", groupId.toString(), me, groupRole.raw))
        server.members = server.myShares
    }

    @Test
    fun `a group's lists are imported with the group's role`() =
        runTest(UnconfinedTestDispatcher()) {
            joinedGroup(ShareRole.EDITOR)
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            for (id in listOf(packing, food)) {
                val copy = assertNotNull(store.lists[id], "the list is here")
                assertEquals(ShareRole.EDITOR, copy.shareRole)
                assertEquals(groupId, copy.groupId)
                assertTrue(copy.isSharedRemotely)
            }
            assertEquals(listOf(groupId), server.groupFetches.map { it.first }.distinct())
        }

    @Test
    fun `the role is the higher of the group role and the list role`() =
        runTest(UnconfinedTestDispatcher()) {
            joinedGroup(ShareRole.VIEWER)
            // A membership on Packing alone, as an editor: the higher one wins there; Food stays a viewer's.
            server.myShares = server.myShares + ListShareMember("m-p", packing.toString(), me, "editor")
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            assertEquals(ShareRole.EDITOR, store.lists.getValue(packing).shareRole)
            assertEquals(ShareRole.VIEWER, store.lists.getValue(food).shareRole)
            // Another pass doesn't lower or flip anything.
            engine.reconcileAllShared()
            runCurrent()
            assertEquals(ShareRole.EDITOR, store.lists.getValue(packing).shareRole)
        }

    @Test
    fun `a list shared on its own whose group can't be read is a normal list`() =
        runTest(UnconfinedTestDispatcher()) {
            // Only Packing is shared with this account; the server never shows it the group.
            server.remoteLists[packing] = row(packing, "Packing", groupId = groupId)
            server.myShares = listOf(ListShareMember("m-p", packing.toString(), me, "editor"))
            server.members = server.myShares
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            val list = store.lists.getValue(packing)
            assertEquals(ShareRole.EDITOR, list.shareRole)
            assertNull(store.lists[groupId], "the group is never fetched or shown")
            assertTrue(server.groupFetches.isEmpty())
            // It has a group id it can't resolve: Home shows it as an ordinary list.
            assertTrue(
                com.mwbm.clearlist.core.featureslogic.GroupLogic
                    .home(listOf(list))
                    .ungrouped
                    .contains(list),
            )
        }

    @Test
    fun `access through the group ends with the group, but a list's own share stays`() =
        runTest(UnconfinedTestDispatcher()) {
            joinedGroup(ShareRole.EDITOR)
            server.myShares = server.myShares + ListShareMember("m-p", packing.toString(), me, "viewer")
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            assertEquals(ShareRole.EDITOR, store.lists.getValue(packing).shareRole)

            // The group's membership ends: the server no longer shows the group root or its lists, but Packing's own share remains.
            server.remoteLists.remove(groupId)
            server.remoteLists.remove(food)
            server.myShares = listOf(ListShareMember("m-p", packing.toString(), me, "viewer"))
            server.members = server.myShares
            engine.reconcileAllShared()
            runCurrent()
            assertEquals(ShareRole.REVOKED, store.lists.getValue(groupId).shareRole)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(food).shareRole, "held only through the group: archived read-only")
            assertEquals(ShareRole.VIEWER, store.lists.getValue(packing).shareRole, "its own share keeps it, at that role")
        }

    @Test
    fun `a list that left the group is revoked unless it has its own share`() =
        runTest(UnconfinedTestDispatcher()) {
            joinedGroup(ShareRole.EDITOR)
            val engine = engine()
            engine.configure()
            runCurrent()
            engine.reconcileAllShared()
            runCurrent()
            // Food leaves the group (D14): the server stops showing it to a group-only member.
            server.remoteLists.remove(food)
            engine.reconcileAllShared()
            runCurrent()
            assertEquals(ShareRole.REVOKED, store.lists.getValue(food).shareRole)
            assertEquals(ShareRole.EDITOR, store.lists.getValue(packing).shareRole)
            assertFalse(store.lists.getValue(packing).shareRole == ShareRole.REVOKED)
        }

    @Test
    fun `sharing a group uploads the group first, makes the owner's membership on it and invites on the root`() =
        runTest(UnconfinedTestDispatcher()) {
            val group = ClearList(id = groupId, name = "Holiday", layout = GroupLayout.GROUP)
            val inside = ClearList(id = packing, name = "Packing", groupId = groupId)
            val milk =
                com.mwbm.clearlist.core.model
                    .ListItem(name = "Sunscreen")
            store.put(group)
            store.put(inside, milk)
            val engine = engine()
            engine.configure()
            runCurrent()
            val invite = engine.shareGroup(groupId)
            assertEquals(groupId.toString(), invite.listId)
            // The rows went group first; the group's list carries the group column.
            val names = server.listRows.map { it["name"].toString().trim('"') }
            assertEquals(listOf("Holiday", "Packing"), names)
            assertEquals(
                groupId.toString(),
                server.listRows
                    .last()["group_id"]
                    .toString()
                    .trim('"'),
            )
            assertEquals(listOf(groupId), server.owners.map { it.first })
            assertEquals(listOf("owner", "invite"), server.calls.filter { it == "owner" || it == "invite" })
            // Both lists are now the owner's shared copies.
            for (id in listOf(groupId, packing)) {
                val copy = store.lists.getValue(id)
                assertTrue(copy.isSharedRemotely)
                assertEquals(ShareRole.OWNER, copy.shareRole)
            }
        }
}
