package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Security review 2, the leftover gap: rows of items deleted while a list was private are still on the server from its
 * backup, and must be gone before anybody else can read the list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupLeftoversTest {
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val shopping = ClearList(name = "Shopping")

    private suspend fun TestScope.started(): SharedListSyncEngine {
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val session = SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        return engine
    }

    private fun row(
        list: ClearList,
        id: UUID,
        name: String,
        author: String = "user-a",
    ) = RemoteListItem(
        id = id.toString(),
        listId = list.id.toString(),
        name = name,
        quantity = 1.0,
        unit = "each",
        category = "other",
        sortOrder = 0,
        isChecked = false,
        updatedAt = "2026-12-01T10:00:00+00:00",
        userId = author,
    )

    /** The server as a backup left it: [kept] here, one item deleted since, and one somebody else wrote. */
    private suspend fun backedUp(
        list: ClearList,
        vararg kept: ListItem,
    ) {
        store.put(list, *kept)
        backend.remoteLists[list.id] =
            RemoteList(list.id.toString(), "user-a", list.name, "🛒", "general", "#007AFF", null, updatedAt = "t")
        backend.remoteItems[list.id] =
            kept.map { row(list, it.id, it.name) } +
            row(list, UUID.randomUUID(), "Deleted secret") +
            row(list, UUID.randomUUID(), "Theirs", author = "someone-else")
    }

    private fun serverNames(list: ClearList) =
        backend.remoteItems[list.id]
            .orEmpty()
            .map { it.name }
            .sorted()

    /** The prune came before [next], the request that makes the list readable or leads to it. */
    private fun prunedBefore(next: String) {
        val order = backend.requests().filter { it == "prune" || it == next }
        assertEquals("prune", order.firstOrNull(), backend.requests().toString())
    }

    @Test
    fun `sharing a list deletes the rows of items deleted while it was private`() =
        runTest {
            backedUp(shopping, ListItem(name = "Milk"))
            val engine = started()
            engine.shareList(shopping.id)
            runCurrent()
            assertEquals(listOf("Milk", "Theirs"), serverNames(shopping))
            prunedBefore("listRow")
            // Nor does it come back here.
            engine.reconcileUnit(shopping.id)
            runCurrent()
            assertFalse(store.items(shopping.id, "user-a").any { it.name == "Deleted secret" })
        }

    @Test
    fun `a share whose tidy-up fails shares nothing, and a retry does`() =
        runTest {
            backedUp(shopping) // every item deleted: nothing to send, the rows still go
            val engine = started()
            backend.failAt = "prune"
            assertFailsWith<Exception> { engine.shareList(shopping.id) }
            assertTrue(backend.listRows.isEmpty())
            assertTrue(backend.owners.isEmpty())
            assertFalse(store.lists.getValue(shopping.id).isSharedRemotely)

            backend.failAt = null
            engine.shareList(shopping.id)
            assertEquals(listOf("Theirs"), serverNames(shopping))
        }

    @Test
    fun `sharing a trip deletes them`() =
        runTest {
            val trip = ClearList(name = "Italy", layout = TripLayout.ITINERARY)
            backedUp(trip, ListItem(name = "Hotel"))
            val engine = started()
            engine.shareList(trip.id)
            runCurrent()
            assertEquals(listOf("Hotel", "Theirs"), serverNames(trip))
            prunedBefore("listRow")
        }

    @Test
    fun `sharing a group deletes them from its lists`() =
        runTest {
            val group = ClearList(name = "Home", layout = GroupLayout.GROUP)
            val list = shopping.copy(groupId = group.id)
            store.put(group)
            backend.remoteLists[group.id] =
                RemoteList(group.id.toString(), "user-a", "Home", "🏠", "general", "#007AFF", null, updatedAt = "t")
            backedUp(list, ListItem(name = "Milk"))
            val engine = started()
            engine.shareList(group.id)
            runCurrent()
            assertEquals(listOf("Milk", "Theirs"), serverNames(list))
            prunedBefore("listRow")
        }

    @Test
    fun `moving a list into a shared group deletes them before it joins`() =
        runTest {
            val group =
                ClearList(
                    name = "Home",
                    layout = GroupLayout.GROUP,
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                )
            store.put(group)
            backedUp(shopping, ListItem(name = "Milk"))
            val engine = started()
            backend.failAt = "prune"
            assertFailsWith<Exception> { engine.moveListIntoGroup(shopping.id, group.id) }
            assertFalse(store.lists.getValue(shopping.id).isSharedRemotely)

            backend.failAt = null
            backend.calls.clear()
            runCatching { engine.moveListIntoGroup(shopping.id, group.id) }
            assertEquals(listOf("Milk", "Theirs"), serverNames(shopping))
            prunedBefore("upsert")
        }

    /** The network drops after the rows are deleted and before the list's row moves: the retry moves it. */
    @Test
    fun `moving into a shared trip deletes them, and survives a failure half way`() =
        runTest {
            val root =
                ClearList(
                    name = "Italy",
                    layout = TripLayout.ITINERARY,
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                )
            store.put(root)
            val engine = started()
            val madrid =
                ClearList(
                    name = "Madrid",
                    layout = TripLayout.ITINERARY,
                    parentListId = root.id,
                    rootListId = root.id,
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                )
            backedUp(madrid, ListItem(name = "Hotel"))
            backend.remoteLists[root.id] =
                RemoteList(root.id.toString(), "user-a", "Italy", "🧭", "general", "#007AFF", null, updatedAt = "t")
            backend.failAt = "upsert"
            engine.treeListAdded(madrid)
            runCurrent()
            assertEquals(listOf("Hotel", "Theirs"), serverNames(madrid))
            assertTrue(backend.treeUploads.isEmpty())

            backend.failAt = null
            engine.reconcileUnit(root.id)
            runCurrent()
            assertEquals(1, backend.treeUploads.size)
            assertEquals(listOf("Hotel", "Theirs"), serverNames(madrid))
        }

    /** The other phone's side: an item only it holds, whose row the share deleted, is sent by its first pull, once. */
    @Test
    fun `an item only this phone holds is sent again once the list is shared`() =
        runTest {
            val shared =
                shopping.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            val late = ListItem(name = "Added on the other phone")
            store.put(shared, late)
            backend.remoteLists[shared.id] =
                RemoteList(shared.id.toString(), "user-a", "Shopping", "🛒", "general", "#007AFF", null, updatedAt = "t")
            val engine = started()
            repeat(2) {
                engine.reconcileUnit(shared.id)
                advanceTimeBy(401)
                runCurrent()
                // The server holds it from the first push on.
                backend.remoteItems[shared.id] = listOf(row(shared, late.id, late.name))
            }
            assertEquals(1, backend.upserted.size)
            assertTrue(backend.prunes.isEmpty())
        }
}
