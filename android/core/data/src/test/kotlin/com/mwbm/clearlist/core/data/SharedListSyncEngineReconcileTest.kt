package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SharedPullCursor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's pull and reconcile (SYNC_SPEC §2.10, §4, §5.5–5.6, §5.8, §5.12 revocation) against a fake server. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedListSyncEngineReconcileTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val list =
        ClearList(
            name = "Party",
            listType = ListType.GIFT,
            isSharedRemotely = true,
            sharedAccountScope = "user-a",
            shareRole = ShareRole.EDITOR,
        )
    private val milk = ListItem(name = "Milk", emoji = "🥛", category = AisleCategory.DAIRY, sortOrder = 0)
    private val cursor = SharedPullCursor(prefs, "user-a")

    private fun TestScope.auth(): AuthClient {
        val session = SupabaseSession("access", "refresh", 4_102_444_800, "USER-A")
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
    }

    /** An engine after an offline start-up, so each test drives its own pulls against what it put on the server. */
    private suspend fun TestScope.started(): SharedListSyncEngine {
        val engine = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        backend.pulls.clear()
        return engine
    }

    private fun serverList(
        source: ClearList = list,
        name: String = source.name,
        budget: Double? = source.budget,
        owner: String = "user-b",
        deletedAt: String? = null,
    ) = RemoteList(
        id = source.id.toString(),
        userId = owner,
        name = name,
        emoji = source.emoji,
        listType = source.listType.raw,
        accentColorHex = source.accentColorHex,
        budget = budget,
        deletedAt = deletedAt,
        updatedAt = "2026-10-27T12:00:00+00:00",
    )

    private fun row(
        item: ListItem,
        updatedAt: String = "2026-10-27T12:00:00.000001+00:00",
        name: String = item.name,
        quantity: Double = item.quantity,
        deletedAt: String? = null,
        addedBy: String? = null,
        createdAt: String? = null,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = list.id.toString(),
        name = name,
        emoji = item.emoji,
        quantity = quantity,
        unit = item.unit,
        category = item.category.raw,
        sortOrder = item.sortOrder,
        isChecked = item.isChecked,
        notes = item.notes,
        deletedAt = deletedAt,
        updatedAt = updatedAt,
        lastModifiedBy = "user-b",
        addedBy = addedBy,
        createdAt = createdAt,
    )

    @Test
    fun `start-up imports, pulls and then replays the queues`() =
        runTest {
            store.put(list, milk)
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk, name = "Oat milk"))
            val engine = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)
            engine.configure()
            runCurrent()
            assertEquals(listOf("myShares", "list", "items"), backend.requests())
            assertEquals("Oat milk", store.item(milk.id)?.name)
        }

    @Test
    fun `a first pull applies every row, drops tombstones, and moves the cursor to the newest server time`() =
        runTest {
            val bread = ListItem(name = "Bread", sortOrder = 1)
            val gone = ListItem(name = "Gone", sortOrder = 2)
            store.put(list, milk, gone)
            val engine = started()
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] =
                listOf(
                    row(milk, "2026-10-27T12:00:00.000001+00:00", name = "Oat milk"),
                    row(bread, "2026-10-27T12:00:05.123456+00:00", addedBy = "Jo", createdAt = "2026-10-27T11:59:00+00:00"),
                    row(gone, "2026-10-27T12:00:01+00:00", deletedAt = "2026-10-27T12:00:01+00:00"),
                )
            engine.reconcile(list.id)
            runCurrent()
            assertEquals(listOf<Pair<UUID, Instant?>>(list.id to null), backend.pulls)
            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals("Jo", store.item(bread.id)?.addedBy)
            assertEquals(Instant.parse("2026-10-27T11:59:00Z").epochSecond, store.item(bread.id)?.createdAt?.epochSecond)
            assertNull(store.item(gone.id))
            assertEquals(Instant.parse("2026-10-27T12:00:05.123456Z"), cursor.lastSync(list.id))
            // Everything local was on the server, so nothing is pushed back.
            assertEquals(listOf("list", "items"), backend.requests())
        }

    @Test
    fun `later pulls ask only for changes since the cursor, and a forced window pulls everything`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            // A completed earlier pull.
            cursor.advance(list.id, Instant.parse("2026-10-27T12:00:00.5Z"))
            backend.remoteLists[list.id] = serverList()
            engine.reconcile(list.id)
            assertEquals(Instant.parse("2026-10-27T12:00:00.5Z"), backend.pulls.single().second)
            cursor.forceFullPull(list.id, Instant.now().plusSeconds(3600))
            engine.reconcile(list.id)
            assertNull(backend.pulls.last().second)
            assertEquals(Instant.parse("2026-10-27T12:00:00.5Z"), cursor.lastSync(list.id))
        }

    @Test
    fun `a pull that fails partway leaves the cursor where it was`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            // A completed earlier pull.
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.remoteLists[list.id] = serverList()
            backend.pullFails = true
            engine.reconcile(list.id)
            assertEquals(Instant.parse("2026-10-27T10:00:00Z"), cursor.lastSync(list.id))
        }

    @Test
    fun `a remote rename and an unsent local quantity both survive, and only the quantity is sent`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            // A completed earlier pull.
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.offline = true
            val more = milk.copy(quantity = 4.0)
            store.put(list, more)
            engine.pushItem(more, list)
            runCurrent()
            backend.offline = false
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk, name = "Oat milk"))
            engine.reconcile(list.id)
            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals(4.0, store.item(milk.id)?.quantity)
            engine.flushQueues()
            assertEquals(Json.parseToJsonElement("""{"quantity":4.0}"""), backend.patches.single().second)
        }

    @Test
    fun `the server wins for fields nobody changed here`() =
        runTest {
            store.put(list, milk.copy(quantity = 2.0))
            val engine = started()
            // A completed earlier pull.
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk, quantity = 5.0))
            engine.reconcile(list.id)
            assertEquals(5.0, store.item(milk.id)?.quantity)
            assertTrue(engine.pendingUpserts.isEmpty())
        }

    @Test
    fun `a delete waiting to be sent wins over a remote edit`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            // A completed earlier pull.
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.offline = true
            engine.itemWillBeDeleted(milk, list)
            store.items.remove(milk.id)
            runCurrent()
            backend.offline = false
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk, name = "Renamed elsewhere"))
            engine.reconcile(list.id)
            assertNull(store.item(milk.id))
        }

    @Test
    fun `a first full pull uploads local items the server lacks, as inserts`() =
        runTest {
            val offline = ListItem(name = "Made offline", sortOrder = 1)
            store.put(list, milk, offline)
            val engine = started()
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk))
            engine.reconcile(list.id)
            runCurrent()
            val inserted = backend.upserted.single()
            assertEquals(JsonPrimitive(offline.id.toString()), inserted["id"])
            assertTrue(backend.patches.isEmpty())
        }

    @Test
    fun `a viewer's first pull uploads nothing`() =
        runTest {
            val viewing = list.copy(shareRole = ShareRole.VIEWER)
            store.put(viewing, ListItem(name = "Local only"))
            val engine = started()
            backend.remoteLists[list.id] = serverList()
            engine.reconcile(list.id)
            runCurrent()
            assertEquals(listOf("list", "items"), backend.requests())
            assertTrue(engine.pendingUpserts.isEmpty() && engine.journal.entries.isEmpty())
        }

    @Test
    fun `list metadata merges with an unsent local edit, and pin and archive stay personal`() =
        runTest {
            store.put(list.copy(isPinned = true), milk)
            val engine = started()
            backend.offline = true
            val budgeted = store.lists.getValue(list.id).copy(budget = 30.0)
            store.put(budgeted)
            engine.pushListMetadata(budgeted)
            runCurrent()
            backend.offline = false
            backend.remoteLists[list.id] = serverList(name = "Birthday", budget = null)
            engine.reconcile(list.id)
            val merged = store.lists.getValue(list.id)
            assertEquals("Birthday", merged.name)
            assertEquals(30.0, merged.budget)
            assertTrue(merged.isPinned)
            assertFalse(merged.isArchived)
        }

    @Test
    fun `losing access keeps the list as an archived read-only copy and drops queued work`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            backend.offline = true
            val more = milk.copy(quantity = 3.0)
            store.put(list, more)
            engine.pushItem(more, list)
            runCurrent()
            backend.offline = false
            engine.reconcile(list.id)
            val archived = store.lists.getValue(list.id)
            assertEquals(ShareRole.REVOKED, archived.shareRole)
            assertTrue(archived.isArchived)
            assertEquals(3.0, store.item(milk.id)?.quantity)
            assertTrue(engine.pendingUpserts.isEmpty() && engine.journal.entries.isEmpty())
            assertEquals(listOf("list"), backend.requests())
        }

    @Test
    fun `a deleted list revokes a member's copy but never the owner's`() =
        runTest {
            val owned = ClearList(name = "Mine", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            store.put(list, milk)
            store.put(owned)
            val engine = started()
            backend.remoteLists[list.id] = serverList(deletedAt = "2026-10-27T12:00:00+00:00")
            backend.remoteLists[owned.id] = serverList(owned, owner = "user-a", deletedAt = "2026-10-27T12:00:00+00:00")
            engine.reconcile(list.id)
            engine.reconcile(owned.id)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(list.id).shareRole)
            assertEquals(ShareRole.OWNER, store.lists.getValue(owned.id).shareRole)
            // The member's archived copy keeps its items as they were.
            assertEquals(listOf("list", "list", "items"), backend.requests())
        }

    @Test
    fun `the owner's own list reads as revoked when the row is hidden`() =
        runTest {
            // Membership succession (20261217120000, client spec §4.1): the owner may have left or been handed out on another device, so
            // a list RLS hides is revoked for a cached owner too (this test's rule was "never" while an owner couldn't leave). The
            // membership engine tests cover the legacy list whose row still names this account.
            val owned = list.copy(shareRole = ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started()
            engine.reconcile(list.id)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(list.id).shareRole)
        }

    @Test
    fun `lists shared with me elsewhere are imported with the server's details and pulled in full`() =
        runTest {
            val elsewhere = ClearList(name = "Website list", listType = ListType.GROCERY, budget = 50.0)
            val engine = started()
            backend.myShares = listOf(ListShareMember("m1", elsewhere.id.toString(), "user-a", "viewer"))
            backend.remoteLists[elsewhere.id] = serverList(elsewhere, budget = 50.0)
            backend.remoteItems[elsewhere.id] = listOf(row(milk).copy(listId = elsewhere.id.toString()))
            engine.reconcileAllShared()
            runCurrent()
            val imported = store.lists.getValue(elsewhere.id)
            assertTrue(imported.isSharedRemotely)
            assertEquals("user-a", imported.sharedAccountScope)
            assertEquals(ShareRole.VIEWER, imported.shareRole)
            assertEquals("user-b", imported.shareOwnerId)
            assertEquals(ListType.GROCERY, imported.listType)
            assertEquals(50.0, imported.budget)
            assertEquals("Milk", store.item(milk.id)?.name)
            assertEquals(listOf<Pair<UUID, Instant?>>(elsewhere.id to null), backend.pulls)
        }

    @Test
    fun `a revoked copy joined again comes back, and a demotion drops unsent edits`() =
        runTest {
            val revoked = list.copy(shareRole = ShareRole.REVOKED, isArchived = true)
            val other = ClearList(name = "Chores", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
            val chore = ListItem(name = "Bins")
            store.put(revoked, milk)
            store.put(other, chore)
            val engine = started()
            backend.offline = true
            val edited = chore.copy(notes = "Thursday")
            store.put(other, edited)
            engine.pushItem(edited, other)
            runCurrent()
            backend.offline = false
            backend.myShares =
                listOf(
                    ListShareMember("m1", list.id.toString(), "user-a", "editor"),
                    ListShareMember("m2", other.id.toString(), "user-a", "viewer"),
                )
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk))
            backend.remoteLists[other.id] = serverList(other)
            backend.remoteItems[other.id] = listOf(row(chore).copy(listId = other.id.toString()))
            engine.reconcileAllShared()
            runCurrent()
            val restored = store.lists.getValue(list.id)
            assertEquals(ShareRole.EDITOR, restored.shareRole)
            assertFalse(restored.isArchived)
            assertEquals(ShareRole.VIEWER, store.lists.getValue(other.id).shareRole)
            assertTrue(engine.pendingUpserts.isEmpty())
            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty())
        }

    @Test
    fun `an unknown remote category or a missing emoji keeps the local one`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            // A completed earlier pull.
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk).copy(category = "from_the_future", emoji = ""))
            engine.reconcile(list.id)
            assertEquals(AisleCategory.DAIRY, store.item(milk.id)?.category)
            assertEquals("🥛", store.item(milk.id)?.emoji)
        }

    // A pull asked for before something this device knows, and answered after it.

    /** Asks for [list]'s items and holds the answer, runs [meanwhile], then lets the answer arrive. */
    private suspend fun TestScope.latePull(
        engine: SharedListSyncEngine,
        meanwhile: suspend () -> Unit,
    ) {
        val gate = CompletableDeferred<Unit>()
        backend.itemsGate = gate
        val pull = backgroundScope.launch { engine.reconcile(list.id) }
        runCurrent()
        assertNull(backend.itemsGate)
        meanwhile()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(pull.isCompleted)
    }

    private fun send(
        engine: SharedListSyncEngine,
        item: ListItem,
    ) {
        store.put(list, item)
        engine.pushItem(item, list)
    }

    @Test
    fun `a pull asked for before an edit and answered after it was sent doesn't undo it, and the row comes with the next pull`() =
        runTest {
            val bread = ListItem(name = "Bread", sortOrder = 1)
            val eggs = ListItem(name = "Eggs", sortOrder = 2)
            store.put(list, milk, bread, eggs)
            val engine = started()
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] =
                listOf(
                    row(bread, "2026-10-27T12:00:01+00:00", name = "Rye bread"),
                    row(milk, "2026-10-27T12:00:05+00:00"),
                    row(eggs, "2026-10-27T12:00:07+00:00", name = "Six eggs"),
                )
            latePull(engine) {
                send(engine, milk.copy(isChecked = true, quantity = 3.0))
                runCurrent()
                assertEquals(1, backend.patches.size)
                assertTrue(engine.pendingUpserts.isEmpty())
                backend.pullFails = true // the pull it asks for at once
            }
            assertEquals(true, store.item(milk.id)?.isChecked)
            assertEquals(3.0, store.item(milk.id)?.quantity)
            // The other rows are applied, and the cursor waits before the one passed over.
            assertEquals("Rye bread", store.item(bread.id)?.name)
            assertEquals("Six eggs", store.item(eggs.id)?.name)
            assertEquals(Instant.parse("2026-10-27T12:00:01Z"), cursor.lastSync(list.id))

            // Another member's change after ours still wins.
            backend.pullFails = false
            backend.remoteItems[list.id] = listOf(row(milk, "2026-10-27T12:00:09+00:00", name = "Oat milk", quantity = 3.0))
            engine.reconcile(list.id)
            runCurrent()
            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals(false, store.item(milk.id)?.isChecked)
            assertEquals(Instant.parse("2026-10-27T12:00:09Z"), cursor.lastSync(list.id))
            assertEquals(1, backend.patches.size) // nothing was sent back
        }

    @Test
    fun `a pull that passed a row over asks again at once, so another member's change isn't left waiting`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            cursor.advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk, name = "Oat milk"))
            latePull(engine) {
                send(engine, milk.copy(isChecked = true))
                runCurrent()
                backend.remoteItems[list.id] =
                    listOf(row(milk.copy(isChecked = true), "2026-10-27T12:00:09+00:00", name = "Oat milk"))
            }
            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals(true, store.item(milk.id)?.isChecked)
            assertEquals(2, backend.pulls.size)
            assertEquals(Instant.parse("2026-10-27T12:00:09Z"), cursor.lastSync(list.id))
        }

    @Test
    fun `a late pull neither brings back a deleted item, nor sends an added one twice, nor undoes a live row`() =
        runTest {
            val bread = ListItem(name = "Bread", sortOrder = 1)
            val added = ListItem(name = "Added", sortOrder = 2)
            store.put(list, milk, bread)
            val engine = started()
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk), row(bread))
            latePull(engine) {
                engine.itemWillBeDeleted(milk, list)
                store.items.remove(milk.id)
                send(engine, added)
                engine.applyRemoteItem(row(bread, name = "Rye bread"), list, pulse = true)
                runCurrent()
                assertTrue("delete" in backend.calls)
                assertEquals(1, backend.upserted.size)
                backend.pullFails = true
            }
            assertNull(store.item(milk.id))
            assertEquals("Rye bread", store.item(bread.id)?.name)
            assertEquals(1, backend.upserted.size)
            assertTrue(backend.patches.isEmpty())
            assertNull(cursor.lastSync(list.id))
        }

    @Test
    fun `a list's row read before a rename and answered after it was sent doesn't undo it`() =
        runTest {
            store.put(list)
            val engine = started()
            backend.remoteLists[list.id] = serverList()
            val gate = CompletableDeferred<Unit>()
            backend.listGate = gate
            val pull = backgroundScope.launch { engine.reconcile(list.id) }
            runCurrent()
            val renamed = store.lists.getValue(list.id).copy(name = "Birthday")
            store.put(renamed)
            engine.pushListMetadata(renamed)
            runCurrent()
            assertEquals(1, backend.metadataPatches.size)
            // What the server holds now: our name, and another member's budget since.
            backend.remoteLists[list.id] = serverList(name = "Birthday", budget = 40.0)
            gate.complete(Unit)
            runCurrent()
            assertTrue(pull.isCompleted)
            assertEquals("Birthday", store.lists.getValue(list.id).name)
            assertEquals(40.0, store.lists.getValue(list.id).budget)
            // Another member's later name still arrives.
            backend.remoteLists[list.id] = serverList(name = "Surprise", budget = 40.0)
            engine.reconcile(list.id)
            assertEquals("Surprise", store.lists.getValue(list.id).name)
            assertEquals(1, backend.metadataPatches.size)
        }
}
