package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.OfflineItemJournal
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ports of iOS `SharedRoleChangeTests` and `SharedQueueLoadingTests` (Round2SyncTests.swift, IOS-T15 and IOS-T16): a rejoined
 * copy, a role change, and the queues read at launch, through the real engine over [FakeBackend] and [InMemoryStore].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedQueueAndRolePortTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val owner = "00000000-0000-0000-0000-0000000000a1"
    private val list =
        ClearList(
            name = "Weekly shop",
            isSharedRemotely = true,
            sharedAccountScope = "user-a",
            shareRole = ShareRole.EDITOR,
            shareOwnerId = owner,
        )

    private fun TestScope.auth(): AuthClient {
        val session = SupabaseSession("access", "refresh", 4_102_444_800, "USER-A")
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
    }

    private fun TestScope.engine() = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)

    /** An engine after an offline start-up, so each test drives its own pulls against what it put on the server. */
    private suspend fun TestScope.started(): SharedListSyncEngine {
        val engine = engine()
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        backend.pulls.clear()
        return engine
    }

    private fun serverList(
        name: String = list.name,
        owner: String = this.owner,
    ) = RemoteList(
        id = list.id.toString(),
        userId = owner,
        name = name,
        emoji = list.emoji,
        listType = list.listType.raw,
        accentColorHex = list.accentColorHex,
        updatedAt = "2026-10-27T12:00:00+00:00",
        lastModifiedBy = owner,
    )

    private fun row(
        item: ListItem,
        name: String = item.name,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = list.id.toString(),
        name = name,
        emoji = item.emoji,
        quantity = item.quantity,
        unit = item.unit,
        category = item.category.raw,
        sortOrder = item.sortOrder,
        isChecked = item.isChecked,
        notes = item.notes,
        updatedAt = "2026-10-27T12:00:00.000001+00:00",
        lastModifiedBy = owner,
    )

    private fun member(
        id: String,
        user: String,
        role: String,
    ) = ListShareMember(id, list.id.toString(), user, role)

    /**
     * A copy revoked earlier whose membership was granted again: the pass that finds the membership makes it a live copy
     * (un-archived, the membership's role, the row's owner) with the server's metadata as its baseline and its items' local
     * copies as theirs, before any pull. So nothing of the stale copy is sent, and its first edit sends only itself even
     * while its items can't be pulled.
     */
    @Test
    fun rejoinedCopyIsUnarchivedAndBaselined() =
        runTest {
            val milk = ListItem(name = "Milk", sortOrder = 0)
            store.put(list.copy(shareRole = ShareRole.REVOKED, isArchived = true, shareOwnerId = null, name = "Weekly shop"), milk)
            val engine = started()
            backend.remoteLists[list.id] = serverList(name = "Xmas shop")
            backend.remoteItems[list.id] = listOf(row(milk, name = "Oat milk"))
            backend.myShares = listOf(member("m-me", "user-a", "editor"))
            backend.members = listOf(member("m-me", "user-a", "editor"), member("m-owner", owner, "owner"))
            backend.pullFails = true

            engine.reconcileAllShared()
            runCurrent()

            val copy = store.lists.getValue(list.id)
            assertFalse(copy.isArchived)
            assertEquals(ShareRole.EDITOR, copy.shareRole)
            assertEquals(owner, copy.shareOwnerId)
            assertEquals("Xmas shop", copy.name)
            assertTrue(engine.metadataJournal.hasServerBaseline(list.id))
            assertTrue(backend.upserted.isEmpty() && backend.patches.isEmpty() && backend.metadataPatches.isEmpty())

            val more = milk.copy(quantity = 3.0)
            store.put(copy, more)
            engine.itemEdited(more, copy)
            advanceTimeBy(401)
            assertEquals(listOf(Json.parseToJsonElement("""{"quantity":3.0}""")), backend.patches.map { it.second })
            assertTrue(backend.upserted.isEmpty())
        }

    /**
     * The owner made this editor a viewer: its unsent item edit and rename are dropped, not retried, and the next full pull
     * puts the server's copy back. Made an editor again, the copy mirrors the server, so its first edit sends only itself.
     */
    @Test
    fun demotionDropsUnsentEdits() =
        runTest {
            val milk = ListItem(name = "Milk", sortOrder = 0)
            store.put(list, milk)
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk))
            val engine = engine()
            engine.configure()
            runCurrent()
            val ownerRow = member("m-owner", owner, "owner")
            backend.members = listOf(member("m-me", "user-a", "editor"), ownerRow)

            backend.offline = true
            val renamedItem = milk.copy(name = "Oat milk")
            store.put(list, renamedItem)
            engine.itemEdited(renamedItem, list)
            val renamedList = list.copy(name = "Shopping")
            store.put(renamedList, renamedItem)
            engine.pushListMetadata(renamedList)
            advanceTimeBy(401)
            assertTrue(engine.hasUnsentItems(list.id))

            backend.offline = false
            backend.members = listOf(member("m-me", "user-a", "viewer"), ownerRow)
            backend.calls.clear()
            backend.patches.clear()
            backend.metadataPatches.clear()
            backend.upserted.clear()
            engine.refreshMembers(list.id)
            assertEquals(ShareRole.VIEWER, store.lists.getValue(list.id).shareRole)
            assertFalse(engine.hasUnsentItems(list.id))

            engine.reconcileAllShared()
            runCurrent()
            engine.flushQueues()
            runCurrent()
            assertTrue(backend.patches.isEmpty() && backend.metadataPatches.isEmpty() && backend.upserted.isEmpty())
            assertEquals("Milk", store.item(milk.id)?.name)
            assertEquals("Weekly shop", store.lists.getValue(list.id).name)

            backend.members = listOf(member("m-me", "user-a", "editor"), ownerRow)
            engine.refreshMembers(list.id)
            assertEquals(ShareRole.EDITOR, store.lists.getValue(list.id).shareRole)
            backend.calls.clear()
            val after = store.item(milk.id)!!.copy(quantity = 2.0)
            store.put(store.lists.getValue(list.id), after)
            engine.itemEdited(after, store.lists.getValue(list.id))
            advanceTimeBy(401)
            assertEquals(listOf(Json.parseToJsonElement("""{"quantity":2.0}""")), backend.patches.map { it.second })
            assertEquals(1, backend.patches.size + backend.upserted.size + backend.metadataPatches.size)
        }

    /**
     * An upsert queued in the old id-only format (no journal entry) for an item edited offline. At launch the item gets no
     * assumed baseline; the first pass's full pull keeps the local edit (there's no ancestor to merge against), and the queue
     * then sends it as a field PATCH against the pulled row.
     */
    @Test
    fun legacyIDOnlyUpsertKeepsLocalEdit() =
        runTest {
            val milk = ListItem(name = "Oat milk", sortOrder = 0)
            store.put(list, milk)
            backend.remoteLists[list.id] = serverList()
            backend.remoteItems[list.id] = listOf(row(milk, name = "Milk"))
            prefs.putString(
                "clearlist.coopQueue.user-a.upserts",
                SyncJson.encodeToString(ListSerializer(String.serializer()), listOf(milk.id.toString())),
            )

            val engine = engine()
            engine.configure() // online: the first pass pulls before the queue is sent
            runCurrent()

            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals(listOf(Json.parseToJsonElement("""{"name":"Oat milk"}""")), backend.patches.map { it.second })
            assertTrue(backend.upserted.isEmpty())
            assertFalse(engine.hasUnsentItems(list.id))
        }

    /**
     * This account's queues that don't decode are dropped (and written back empty). Another account's queues, and the
     * unscoped ones from before accounts, are never read: their delete, edit and rename of this list's rows are neither
     * applied here nor sent with this account's token, and the other account's stay for it.
     */
    @Test
    fun corruptOrForeignQueuesIgnored() =
        runTest {
            val apples = ListItem(name = "Apples", sortOrder = 0)
            val bread = ListItem(name = "Bread", sortOrder = 1)
            store.put(list.copy(name = "Groceries"), apples, bread)
            val groceries = store.lists.getValue(list.id)
            backend.remoteLists[list.id] = serverList(name = "Groceries")
            backend.remoteItems[list.id] = listOf(row(apples), row(bread))

            for (name in listOf("deletes", "itemJournal", "listMetadata", "listDeletes")) {
                prefs.putString("clearlist.coopQueue.user-a.$name", "{not json")
            }
            prefs.putString("clearlist.coopQueue.user-a.upserts", "not a list")

            val foreign = UUID.randomUUID().toString().lowercase()
            val edited = SyncedItemFields.from(bread).copy(name = "Hijacked")
            val journal = OfflineItemJournal().apply { record(bread.id, list.id, edited, SyncedItemFields.from(bread)) }
            val metadata = ListMetadataJournal().apply { record(SyncedListMetadata.from(groceries).copy(name = "Hijacked list"), list.id) }
            val deletes =
                SyncJson.encodeToString(
                    ListSerializer(SharedListSyncEngine.QueuedDelete.serializer()),
                    listOf(SharedListSyncEngine.QueuedDelete(apples.id.toString(), list.id.toString())),
                )
            val upserts = SyncJson.encodeToString(ListSerializer(String.serializer()), listOf(bread.id.toString()))
            val journalText = SyncJson.encodeToString(OfflineItemJournal.serializer(), journal)
            val metadataText = SyncJson.encodeToString(ListMetadataJournal.serializer(), metadata)
            for (prefix in listOf("clearlist.coopQueue.$foreign.", "clearlist.coopQueue.")) {
                prefs.putString(prefix + "deletes", deletes)
                prefs.putString(prefix + "upserts", upserts)
                prefs.putString(prefix + "itemJournal", journalText)
                prefs.putString(prefix + "listMetadata", metadataText)
            }

            val engine = engine()
            engine.configure()
            runCurrent()

            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty() && backend.metadataPatches.isEmpty())
            assertTrue(backend.calls.none { it == "delete" })
            assertEquals("Apples", store.item(apples.id)?.name)
            assertEquals("Bread", store.item(bread.id)?.name)
            assertEquals("Groceries", store.lists.getValue(list.id).name)
            assertEquals(2, store.items.values.count { it.first == list.id })
            assertFalse(engine.hasUnsentItems(list.id))
            assertEquals("[]", prefs.getString("clearlist.coopQueue.user-a.deletes"))
            assertEquals("[]", prefs.getString("clearlist.coopQueue.user-a.upserts"))
            assertEquals(deletes, prefs.getString("clearlist.coopQueue.$foreign.deletes"))
            assertEquals(upserts, prefs.getString("clearlist.coopQueue.$foreign.upserts"))
            assertEquals(deletes, prefs.getString("clearlist.coopQueue.deletes"))
            assertEquals(journalText, prefs.getString("clearlist.coopQueue.itemJournal"))
            assertEquals(metadataText, prefs.getString("clearlist.coopQueue.listMetadata"))
        }
}
