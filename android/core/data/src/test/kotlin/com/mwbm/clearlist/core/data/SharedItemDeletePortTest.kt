package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ItemRemoval
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Ports of iOS `SharedItemDeleteTests` (SharedItemDeleteTests.swift, simplify B7: IOS-T10, IOS-T11): deletes on shared lists end to
 * end. An item's tombstone queued, persisted and sent exactly once, and a reply that changed no row resolved by reading the row; a
 * stop, a trip or a member's copy deleted here, which tombstones exactly the rows it must. A real [SharedListSyncEngine] over an
 * in-memory store and [DeleteServer], which answers deletes as PostgREST and the item policies do (a soft delete changes the row
 * and reads its id back, or changes nothing; a stop's tombstone can be answered with a status) and can hold one on its way.
 *
 * Platform notes: Android's repositories hand the engine the item's list ([SharedListSyncEngine.itemWillBeDeleted] takes both), so
 * iOS's orphaned-item and save-observer paths have no counterpart (see the map). A relaunch here is the engine letting go
 * ([SharedListSyncEngine.resetForAccountTransition], which writes its queues) and a new one over the same preferences.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedItemDeletePortTest {
    /** [FakeBackend], answering deletes as the server does and holding one when asked. */
    private class DeleteServer(
        val fake: FakeBackend = FakeBackend(),
    ) : SharedListBackend by fake {
        /** The server no longer lets this account edit the list: its item PATCHes change no row. */
        var refusesItemWrites = false

        /** Every item soft delete that reached the server, in order. */
        val itemDeletes = mutableListOf<UUID>()

        /** Every stop tombstone that reached the server, by lowercase id, in order. */
        val listDeleteLog = mutableListOf<String>()

        /** Statuses to answer a stop's tombstone with, in order, by lowercase id; a 2xx, or none left, applies it. */
        val listDeleteStatuses = mutableMapOf<String, ArrayDeque<Int>>()

        /** Holds the next item delete (or stop tombstone) until completed, once it has reached the server. */
        var itemDeleteGate: CompletableDeferred<Unit>? = null
        var listDeleteGate: CompletableDeferred<Unit>? = null
        var isHolding = false

        var offline: Boolean
            get() = fake.offline
            set(value) {
                fake.offline = value
            }

        /**
         * With a [gate], a members or activity read is sent as the app sends one: [asReadLeaves] runs first (an account change
         * after the engine's own checks, say), then the app's request gate ([AuthClient.validate], AccountRequestGate) refuses a
         * read whose operation's lease is no longer the account's, so it never reaches the server.
         */
        var gate: AuthClient? = null
        var asReadLeaves: (() -> Unit)? = null

        private suspend fun <T> read(call: suspend () -> T): T {
            gate?.let {
                asReadLeaves?.invoke()
                it.validate(it.accountLease)
            }
            return call()
        }

        override suspend fun fetchListMembers(listId: UUID): List<ListShareMember> = read { fake.fetchListMembers(listId) }

        override suspend fun fetchActivity(listId: UUID): List<ListActivityRow> = read { fake.fetchActivity(listId) }

        override suspend fun fetchActivity(listIds: List<UUID>): List<ListActivityRow> = read { fake.fetchActivity(listIds) }

        private fun locate(itemId: UUID): Pair<UUID, Int>? {
            for ((list, rows) in fake.remoteItems) {
                val index = rows.indexOfFirst { it.id.equals(itemId.toString(), ignoreCase = true) }
                if (index >= 0) return list to index
            }
            return null
        }

        fun isItemLive(itemId: UUID): Boolean =
            locate(itemId)?.let { (list, index) -> fake.remoteItems.getValue(list)[index].deletedAt == null } ?: false

        fun isListLive(listId: UUID): Boolean = fake.remoteLists[listId]?.deletedAt == null

        private suspend fun hold(gate: CompletableDeferred<Unit>?) {
            gate ?: return
            isHolding = true
            gate.await()
            isHolding = false
        }

        // The delegate would answer from its own softDeleteListItem; this server's is the one that counts (and holds).
        override suspend fun removeListItem(itemId: UUID): ItemRemoval =
            if (softDeleteListItem(itemId)) ItemRemoval.REMOVED else ItemRemoval.NO_ROW

        override suspend fun softDeleteListItem(itemId: UUID): Boolean {
            if (offline) throw IOException("offline")
            fake.calls += "delete"
            itemDeletes += itemId
            hold(itemDeleteGate.also { itemDeleteGate = null })
            if (refusesItemWrites) return false
            val (list, index) = locate(itemId) ?: return false
            fake.remoteItems[list] =
                fake.remoteItems.getValue(list).toMutableList().also {
                    it[index] = it[index].copy(deletedAt = "2026-11-12T10:30:00+00:00", updatedAt = "2026-11-12T10:30:00+00:00")
                }
            return true
        }

        override suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean? {
            if (offline) throw IOException("offline")
            fake.calls += "isLive"
            return locate(itemId)?.let { isItemLive(itemId) }
        }

        override suspend fun softDeleteListOnly(
            listId: String,
            deletedAt: String,
        ) {
            if (offline) throw IOException("offline")
            fake.calls += "softDeleteListOnly"
            listDeleteLog += listId
            hold(listDeleteGate.also { listDeleteGate = null })
            listDeleteStatuses[listId]?.removeFirstOrNull()?.let { status ->
                if (status !in 200..299) throw SupabaseError.Http(status, "HTTP $status")
            }
            fake.listDeletes += listId to deletedAt
            // The server deletes the stop and the sub-stops below it.
            for ((id, row) in fake.remoteLists.toMap()) {
                if (row.id.equals(listId, true) ||
                    row.parentListId.equals(listId, true)
                ) {
                    fake.remoteLists[id] = row.copy(deletedAt = deletedAt)
                }
            }
        }
    }

    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = DeleteServer()
    private val at = Instant.parse("2026-11-12T09:30:00Z")

    private fun TestScope.auth(): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
            backgroundScope,
        )

    private var authClient: AuthClient? = null

    /** The engine after start-up: offline while it starts (unless [online]), so each test's requests are its own. */
    private suspend fun TestScope.configured(online: Boolean = false): SharedListSyncEngine {
        val auth = authClient ?: auth().also { authClient = it }
        val engine = SharedListSyncEngine(auth, server, store, prefs, backgroundScope, clock = { at })
        val wasOffline = server.offline
        if (!online) server.offline = true
        engine.configure()
        runCurrent()
        server.offline = wasOffline
        if (!online) server.fake.calls.clear()
        return engine
    }

    /** The app relaunched: this engine lets go (writing its queues), and a new one for the same account and store starts. */
    private suspend fun TestScope.relaunch(
        engine: SharedListSyncEngine,
        online: Boolean = true,
    ): SharedListSyncEngine {
        engine.resetForAccountTransition()
        runCurrent()
        return configured(online)
    }

    private fun key(name: String) = "clearlist.coopQueue.user-a.$name"

    /** The item deletes waiting to be sent, as stored: (item id, list id) pairs in their order. */
    private fun storedDeletes(): List<List<String>> =
        prefs.getString(key("deletes"))?.let { text ->
            Json.parseToJsonElement(text).let { it as kotlinx.serialization.json.JsonArray }.map {
                listOf(
                    it.jsonObject
                        .getValue("itemID")
                        .jsonPrimitive.content,
                    it.jsonObject
                        .getValue("listID")
                        .jsonPrimitive.content,
                )
            }
        } ?: emptyList()

    /** The stored journal's deletions: item id → list id. */
    private fun journalDeletions(): Map<String, String> =
        prefs.getString(key("itemJournal"))?.let { text ->
            (Json.parseToJsonElement(text).jsonObject["deletions"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }
        } ?: emptyMap()

    private fun storedUpserts(): List<String> =
        prefs.getString(key("upserts"))?.let { text ->
            (Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content }
        } ?: emptyList()

    private fun row(
        item: ListItem,
        listId: UUID,
        name: String = item.name,
        updatedAt: String = "2026-11-12T09:00:00.000001+00:00",
        deletedAt: String? = null,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = listId.toString(),
        name = name,
        emoji = item.emoji,
        quantity = item.quantity,
        unit = item.unit,
        category = item.category.raw,
        sortOrder = item.sortOrder,
        isChecked = item.isChecked,
        deletedAt = deletedAt,
        updatedAt = updatedAt,
        lastModifiedBy = OWNER,
    )

    private fun member(
        listId: UUID,
        role: String,
    ) = ListShareMember("m-me", listId.toString(), "user-a", role)

    private data class Groceries(
        val list: ClearList,
        val milk: ListItem,
        val bread: ListItem,
    )

    /**
     * "Groceries", this account's copy of a shared list (the owner's, unless this account is it), with Milk and Bread here and on
     * the server.
     */
    private fun groceries(role: ShareRole = ShareRole.EDITOR): Groceries {
        val owner = if (role == ShareRole.OWNER) "user-a" else OWNER
        val list =
            ClearList(name = "Groceries", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = role, shareOwnerId = owner)
        val milk = ListItem(name = "Milk", sortOrder = 0)
        val bread = ListItem(name = "Bread", sortOrder = 1)
        store.put(list, milk, bread)
        server.fake.remoteLists[list.id] =
            RemoteList(
                id = list.id.toString(),
                userId = owner,
                name = "Groceries",
                emoji = list.emoji,
                listType = list.listType.raw,
                accentColorHex = list.accentColorHex,
                updatedAt = "2026-11-12T09:00:00+00:00",
            )
        server.fake.remoteItems[list.id] = listOf(row(milk, list.id), row(bread, list.id))
        server.fake.members = listOf(member(list.id, role.name.lowercase()))
        return Groceries(list, milk, bread)
    }

    private data class Italy(
        val root: ClearList,
        val rome: ClearList,
        val trastevere: ClearList,
        val naples: ClearList,
    )

    private fun stop(
        name: String,
        under: ClearList,
    ) = com.mwbm.clearlist.core.featureslogic.TripTreeEdits.inheritSharing(
        ClearList(name = name, layout = TripLayout.ITINERARY, parentListId = under.id, rootListId = under.treeRootId).filedUnderTrip(),
        under,
    )

    /** This account's copy of the trip Italy: Rome (with the sub-stop Trastevere) and Naples, a plan on each list, all on the server. */
    private fun italy(role: ShareRole = ShareRole.OWNER): Italy {
        val owner = if (role == ShareRole.OWNER) "user-a" else OWNER
        val root =
            ClearList(
                name = "Italy",
                layout = TripLayout.ITINERARY,
                isSharedRemotely = true,
                sharedAccountScope = "user-a",
                shareRole = role,
                shareOwnerId = owner,
            )
        val rome = stop("Rome", root)
        val trastevere = stop("Trastevere", rome)
        val naples = stop("Naples", root)
        for ((name, list) in listOf("Flight" to root, "Colosseum" to rome, "Pizza" to trastevere, "Museum" to naples)) {
            val plan = ListItem(name = name)
            store.put(list, plan)
            server.fake.remoteItems[list.id] = listOf(row(plan, list.id))
        }
        server.fake.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
        for ((stop, parent) in listOf(rome to root, trastevere to rome, naples to root)) {
            server.fake.remoteLists[stop.id] = treeRow(stop.id, parent.id, root.id, name = stop.name)
        }
        server.fake.members = listOf(member(root.id, role.name.lowercase()))
        return Italy(root, rome, trastevere, naples)
    }

    // IOS-T10: an item's delete

    /**
     * Deleted offline: the tombstone is stored before any request (the queue and the journal's deletion), the failed send keeps it.
     * Meanwhile a collaborator's edit of the item doesn't bring it back. After a relaunch the pull doesn't either, and the tombstone
     * goes exactly once; a later pass sends nothing.
     */
    @Test
    fun offlineDeleteIsQueuedPersistedAndSentOnce() =
        runTest {
            val (list, milk, bread) = groceries()
            val engine = configured()
            server.offline = true

            engine.itemWillBeDeleted(milk, list)
            assertEquals(listOf(listOf(milk.id.toString(), list.id.toString())), storedDeletes())
            assertEquals(mapOf(milk.id.toString() to list.id.toString()), journalDeletions())
            store.items.remove(milk.id)
            runCurrent()
            assertEquals(listOf(listOf(milk.id.toString(), list.id.toString())), storedDeletes())
            assertEquals(mapOf(milk.id.toString() to list.id.toString()), journalDeletions())
            assertEquals(emptyList(), server.itemDeletes, "offline: nothing reached the server")

            val edited = row(milk, list.id, name = "Oat milk", updatedAt = "2026-11-12T11:00:00+00:00")
            engine.applyRemoteItem(edited, list, pulse = true)
            runCurrent()
            assertNull(store.item(milk.id))
            server.fake.remoteItems[list.id] = listOf(edited, row(bread, list.id))

            server.offline = false
            server.fake.calls.clear()
            val relaunched = relaunch(engine)
            assertEquals(listOf(milk.id), server.itemDeletes)
            assertTrue(!server.isItemLive(milk.id) && server.isItemLive(bread.id))
            assertTrue(server.fake.upserted.isEmpty() && server.fake.patches.isEmpty(), "only the tombstone is written")
            assertTrue(store.item(milk.id) == null && store.item(bread.id) != null)
            assertTrue(storedDeletes().isEmpty() && journalDeletions().isEmpty())

            relaunched.handleForeground()
            runCurrent()
            assertEquals(listOf(milk.id), server.itemDeletes)
            assertNull(store.item(milk.id))
        }

    /** A delete whose request is still on its way isn't sent again by a pass that replays the queues meanwhile. */
    @Test
    fun aDeleteOnItsWayIsNotSentAgain() =
        runTest {
            val (list, milk, _) = groceries()
            val engine = configured()
            server.itemDeleteGate = CompletableDeferred()
            val gate = server.itemDeleteGate!!

            engine.itemWillBeDeleted(milk, list)
            store.items.remove(milk.id)
            runCurrent()
            assertTrue(server.isHolding)
            server.fake.calls.clear()
            server.itemDeletes.clear()
            engine.handleForeground()
            runCurrent()
            assertTrue("items" in server.fake.calls, "the pass ran: ${server.fake.calls}")
            assertEquals(emptyList(), server.itemDeletes)

            gate.complete(Unit)
            runCurrent()
            assertTrue(server.itemDeletes.isEmpty() && !server.isItemLive(milk.id))
            assertTrue(storedDeletes().isEmpty() && journalDeletions().isEmpty())
        }

    /**
     * A reply that changed no row of a live item: this account may no longer edit the list. The tombstone stays and the members are
     * read; while they still say editor it's sent again at the next pass. Once they say viewer the copy becomes a viewer's, the
     * tombstone goes unsent, and the full pull puts the item back.
     */
    @Test
    fun unappliedDeleteOfALiveItemKeepsItUntilTheRoleSaysOtherwise() =
        runTest {
            val (list, milk, _) = groceries()
            val engine = configured()
            server.refusesItemWrites = true

            engine.itemWillBeDeleted(milk, list)
            store.items.remove(milk.id)
            runCurrent()
            assertEquals(listOf("delete", "isLive", "members"), server.fake.requests())
            assertEquals(listOf(listOf(milk.id.toString(), list.id.toString())), storedDeletes())
            assertTrue(store.lists.getValue(list.id).shareRole == ShareRole.EDITOR && server.isItemLive(milk.id))

            server.itemDeletes.clear()
            engine.handleForeground()
            runCurrent()
            assertEquals(listOf(milk.id), server.itemDeletes)
            assertEquals(listOf(listOf(milk.id.toString(), list.id.toString())), storedDeletes())
            assertNull(store.item(milk.id), "the pass's pull kept it deleted")

            server.fake.members = listOf(member(list.id, "viewer"))
            server.itemDeletes.clear()
            engine.handleForeground()
            runCurrent()
            assertEquals(listOf(milk.id), server.itemDeletes)
            assertEquals(ShareRole.VIEWER, store.lists.getValue(list.id).shareRole)
            assertTrue(storedDeletes().isEmpty() && journalDeletions().isEmpty())

            server.itemDeletes.clear()
            engine.handleForeground()
            runCurrent()
            assertEquals(emptyList(), server.itemDeletes)
            assertEquals(list.id, store.items[milk.id]?.first)
            assertTrue(server.isItemLive(milk.id))
        }

    /**
     * The queues are stored in their order and format (the deletes as JSON objects of exactly `itemID` and `listID`, the upserts
     * as a string array; Android's ids are lowercase, iOS's uppercase: each device reads only its own) and a relaunch reads and
     * writes them back unchanged. Then a pull that brings a collaborator's tombstone drops that item's unsent edit, the other edit
     * goes as a field PATCH, and each tombstone goes once, in order.
     */
    @Test
    fun queuesKeepTheirOrderAndFormatAcrossARelaunch() =
        runTest {
            val (list, a, b) = groceries()
            val c = ListItem(name = "C", sortOrder = 2)
            val d = ListItem(name = "D", sortOrder = 3)
            store.put(list, c, d)
            server.fake.remoteItems[list.id] = listOf(a, b, c, d).map { row(it, list.id) }
            val engine = configured()
            server.offline = true

            for ((item, name) in listOf(c to "C2", a to "A2", d to "D2")) {
                val renamed = item.copy(name = name)
                store.put(list, renamed)
                engine.pushItem(renamed, list)
            }
            for (item in listOf(b, d)) {
                engine.itemWillBeDeleted(assertNotNull(store.item(item.id)), list)
                store.items.remove(item.id)
            }
            runCurrent()

            val deletes = """[{"itemID":"${b.id}","listID":"${list.id}"},{"itemID":"${d.id}","listID":"${list.id}"}]"""
            assertEquals(deletes, prefs.getString(key("deletes")))
            assertEquals(listOf(c.id.toString(), a.id.toString()), storedUpserts())
            val upserts = prefs.getString(key("upserts"))

            val relaunched = relaunch(engine, online = false)
            assertEquals(deletes, prefs.getString(key("deletes")))
            assertEquals(upserts, prefs.getString(key("upserts")))
            assertEquals(setOf(b.id.toString(), d.id.toString()), journalDeletions().keys)

            server.fake.remoteItems[list.id] =
                listOf(
                    row(a, list.id, updatedAt = "2026-11-12T11:00:00+00:00", deletedAt = "2026-11-12T11:00:00+00:00"),
                    row(b, list.id),
                    row(c, list.id),
                    row(d, list.id),
                )
            server.offline = false
            server.fake.calls.clear()
            server.fake.patches.clear()
            relaunched.handleForeground()
            runCurrent()
            assertEquals(listOf(b.id, d.id), server.itemDeletes)
            assertEquals(listOf(c.id), server.fake.patches.map { it.first })
            assertEquals(
                JsonObject(mapOf("name" to JsonPrimitive("C2"))),
                server.fake.patches
                    .single()
                    .second,
            )
            assertTrue(server.fake.upserted.isEmpty())
            assertTrue(store.item(a.id) == null && store.item(b.id) == null && store.item(d.id) == null)
            assertEquals("C2", store.item(c.id)?.name)
            assertTrue(storedDeletes().isEmpty() && storedUpserts().isEmpty() && journalDeletions().isEmpty())
        }

    // IOS-T11: deleting a shared list, a trip or a stop

    /**
     * The owner deletes a stop offline: one tombstone for the stop (the server deletes its sub-stop and every plan below it),
     * stored before any request, none for its items, and kept while offline. After a relaunch it goes once, with its instant;
     * nothing else is tombstoned, then or later. Deleting the whole trip offline can't stop sharing it: that fails, changing
     * nothing. (The relaunch here starts offline and then replays its queues, as SharedListSyncEngineTreeTest's does.)
     */
    @Test
    fun ownerDeleteTombstonesOnceEvenOffline() =
        runTest {
            val (root, rome, trastevere, naples) = italy()
            val romePlans = (store.items(rome.id, "user-a") + store.items(trastevere.id, "user-a")).map { it.id }
            val engine = configured()
            server.offline = true

            engine.deleteList(rome.id)
            val queued = engine.pendingListDeletes
            assertEquals(listOf(rome.id.toString()), queued.map { it.listID })
            runCurrent()
            assertEquals(queued, engine.pendingListDeletes)
            assertTrue(storedDeletes().isEmpty() && journalDeletions().isEmpty())
            assertTrue(store.lists[rome.id] == null && store.lists[trastevere.id] == null && romePlans.all { store.item(it) == null })
            assertTrue(store.lists[root.id] != null && store.lists[naples.id] != null)

            assertFailsWith<SharedListError.StopSharingFailed> { engine.deleteList(root.id) }
            assertTrue(store.lists.getValue(root.id).let { it.isSharedRemotely && it.shareRole == ShareRole.OWNER })
            assertEquals(true, store.lists[naples.id]?.isSharedRemotely)
            assertTrue(engine.pendingListDeletes == queued && storedDeletes().isEmpty())

            server.offline = false
            server.fake.calls.clear()
            val relaunched = relaunch(engine, online = false)
            relaunched.flushQueues()
            runCurrent()
            assertEquals(listOf(rome.id.toString()), server.listDeleteLog)
            assertEquals(listOf(rome.id.toString() to queued.single().deletedAt), server.fake.listDeletes)
            assertTrue(!server.isListLive(rome.id) && server.isListLive(root.id) && server.isListLive(naples.id))
            assertTrue(server.itemDeletes.isEmpty() && server.fake.upserted.isEmpty() && relaunched.pendingListDeletes.isEmpty())

            relaunched.flushQueues()
            runCurrent()
            assertEquals(listOf(rome.id.toString()), server.listDeleteLog)
            assertTrue(server.itemDeletes.isEmpty())
            assertTrue(store.lists[rome.id] == null && store.lists[trastevere.id] == null)
        }

    /**
     * The owner deletes the trip: the share is torn down, then its root's row and its own plans are tombstoned (the server deletes
     * every stop and their plans); no stop or item is tombstoned by id, nothing is queued, and every list and plan leaves this device.
     * Android's backend calls are iOS's requests in pairs: `unshareList` (the invites, then the memberships) and `softDeleteList`
     * (the root's row, then its live plans).
     */
    @Test
    fun tripDeleteRemovesStopsWithoutItemTombstones() =
        runTest {
            val (root, _, _, _) = italy()
            val engine = configured()

            engine.deleteList(root.id)
            runCurrent()

            assertEquals(listOf("unshare", "softDeleteList"), server.fake.requests())
            assertTrue(server.itemDeletes.isEmpty() && server.listDeleteLog.isEmpty())
            assertTrue(
                store.lists.isEmpty() && store.items.isEmpty(),
                store.lists.values
                    .map { it.name }
                    .toString(),
            )
            assertTrue(storedDeletes().isEmpty() && journalDeletions().isEmpty() && engine.pendingListDeletes.isEmpty())
        }

    /**
     * A member's delete leaves: the "left" entry and their own membership row go, nothing is tombstoned, and the trip leaves this
     * device. A member can't delete one stop. A revoked copy is forgotten with no request.
     */
    @Test
    fun aMembersDeleteTombstonesNothing() =
        runTest {
            val (root, rome, _, _) = italy(ShareRole.EDITOR)
            val old =
                ClearList(
                    name = "Old shop",
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.REVOKED,
                    shareOwnerId = OWNER,
                )
            store.put(old, ListItem(name = "Tea"))
            val engine = configured()

            assertFailsWith<SharedListError.NotConfigured> { engine.deleteList(rome.id) }
            assertTrue(store.lists[rome.id] != null && server.fake.requests().isEmpty())

            engine.deleteList(old.id)
            assertTrue(server.fake.requests().isEmpty() && store.lists.values.none { it.name == "Old shop" })

            engine.deleteList(root.id)
            runCurrent()
            assertEquals(listOf("leave"), server.fake.requests())
            assertEquals(listOf(ActivityAction.LEFT), server.fake.activity.map { it.action })
            assertTrue(store.lists.isEmpty() && store.items.isEmpty())
            assertTrue(server.isListLive(root.id) && server.isListLive(rome.id))
            assertTrue(server.itemDeletes.isEmpty() && server.listDeleteLog.isEmpty())
            assertTrue(storedDeletes().isEmpty() && journalDeletions().isEmpty() && engine.pendingListDeletes.isEmpty())
        }

    /**
     * A stop's tombstone that failed (503) stays queued and goes again at the next pass, once even while that pass meets it still
     * on its way; one the server refuses (403: no longer ours) is dropped, never retried. (A pass here is the replay,
     * [SharedListSyncEngine.flushQueues], which is where the in-flight guard lives.)
     */
    @Test
    fun aStopsTombstoneIsRetriedOnceAndARefusedOneDropped() =
        runTest {
            val (_, rome, _, naples) = italy()
            val engine = configured()
            server.listDeleteStatuses[rome.id.toString()] = ArrayDeque(listOf(503))
            server.listDeleteStatuses[naples.id.toString()] = ArrayDeque(listOf(403))

            engine.deleteList(rome.id)
            engine.deleteList(naples.id)
            runCurrent()
            assertEquals(listOf(rome.id.toString(), naples.id.toString()), server.listDeleteLog)
            assertEquals(listOf(rome.id.toString()), engine.pendingListDeletes.map { it.listID })

            val gate = CompletableDeferred<Unit>()
            server.listDeleteGate = gate
            backgroundScope.launch { engine.flushQueues() }
            runCurrent()
            assertTrue(server.isHolding)
            server.listDeleteLog.clear()
            engine.flushQueues()
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            assertEquals(emptyList(), server.listDeleteLog)
            assertTrue(!server.isListLive(rome.id) && server.isListLive(naples.id) && engine.pendingListDeletes.isEmpty())

            engine.flushQueues()
            runCurrent()
            assertEquals(emptyList(), server.listDeleteLog)
        }

    // The engine's leases (IOS-S06 keeps these)

    /**
     * Under a lease the account has moved past (an operation of an account generation that ended), every entry point stops before
     * its first request: those that check the lease throw a cancellation, the others return. The enclosing operation's lease is
     * the one checked, never the account's current one. Each stops at the lease ("The account changed", not a list gone), and
     * nothing reads the profile either (profile reads are kept out of `requests()`). Android adds the event replies and the
     * alerts' mute: on iOS they rely on the request gate alone (`fetchRSVPs`, `setRSVP`, `setAlertsMuted`); on Android they are
     * `withLease` entry points, so they stop here too.
     */
    @Test
    fun aSupersededLeaseStopsEveryEntryPointBeforeItsFirstRequest() =
        runTest {
            val (list, _, _) = groceries(ShareRole.OWNER)
            val personal = ClearList(name = "Personal", backupAccountScope = "user-a")
            store.put(personal)
            val (root, rome, _, _) = italy()
            val engine = configured()
            val member = ListShareMember("m-sam", list.id.toString(), OWNER, "editor", "Sam")
            val invite = ShareInvite(UUID.randomUUID().toString(), list.id.toString(), "editor", "2099-01-01T00:00:00Z")
            val checked: List<Pair<String, suspend () -> Unit>> =
                listOf(
                    "shareList" to { engine.shareList(personal.id) },
                    "createInvite" to { engine.createInvite(list.id, InviteRole.EDITOR) },
                    "joinList" to { engine.joinList("token") },
                    "leaveList" to { engine.leaveList(list.id) },
                    "stopSharing" to { engine.stopSharing(list.id) },
                    "deleteList" to { engine.deleteList(rome.id) },
                    "removeMember" to { engine.removeMember(member, list.id) },
                    "updateRole" to { engine.updateRole(member, InviteRole.VIEWER, list.id) },
                    "refreshInvites" to { engine.refreshInvites(list.id) },
                    "revokeInvite" to { engine.revokeInvite(invite) },
                    "moveStopOutOfSharedTrip" to { engine.moveStopOutOfSharedTrip(rome.id) },
                    "fetchRsvps" to { engine.fetchRsvps(list.id) },
                    "setRsvp" to { engine.setRsvp(list.id, RsvpStatus.GOING) },
                    "setAlertsMuted" to { engine.setAlertsMuted(list.id, true) },
                )

            withContext(AccountOperation(AccountLease("user-a", UUID.randomUUID()))) {
                for ((name, call) in checked) {
                    try {
                        call()
                        fail("$name ran under a superseded lease")
                    } catch (e: CancellationException) {
                        assertEquals("The account changed", e.message, name)
                    } catch (e: Exception) {
                        fail("$name: $e")
                    }
                }
                engine.refreshMembers(list.id)
                engine.refreshActivity(list.id)
                engine.reconcileUnit(root.id)
            }
            runCurrent()

            assertEquals(emptyList(), server.fake.requests())
            assertEquals(0, server.fake.nameFetches)
            assertTrue(store.lists.getValue(list.id).let { it.isSharedRemotely && it.shareRole == ShareRole.OWNER })
            assertFalse(store.lists.getValue(personal.id).isSharedRemotely)
            assertEquals(root.id, store.lists[rome.id]?.parentListId)
        }

    /**
     * Under a superseded lease, Android's own entry point for a stop (the trip screen's delete, TripRepository.deleteStop; iOS
     * deletes a stop only through `deleteList`, above) and `deleteList` of a revoked copy (which sends nothing anyway) stop as the
     * entry points above do: iOS's `deleteList` checks the lease before anything else (`requireAvailableList`). Nothing is
     * deleted here, and no tombstone is queued or sent.
     */
    @Test
    fun `a stop's or a revoked copy's delete under a superseded lease deletes nothing and sends nothing`() =
        runTest {
            val (root, rome, trastevere, _) = italy()
            val old =
                ClearList(
                    name = "Old shop",
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.REVOKED,
                    shareOwnerId = OWNER,
                )
            store.put(old, ListItem(name = "Tea"))
            val engine = configured()

            withContext(AccountOperation(AccountLease("user-a", UUID.randomUUID()))) {
                assertFailsWith<CancellationException> { engine.deleteStop(rome.id) }
                assertFailsWith<CancellationException> { engine.deleteList(old.id) }
            }
            runCurrent()

            assertEquals(emptyList(), server.fake.requests())
            assertEquals(root.id, store.lists[rome.id]?.parentListId)
            assertEquals(rome.id, store.lists[trastevere.id]?.parentListId)
            assertTrue(engine.pendingListDeletes.isEmpty() && server.isListLive(rome.id))
            assertTrue(store.lists[old.id] != null && store.items.values.any { it.second.name == "Tea" })
        }

    /**
     * The feed's read holds the lease it started with (iOS `refreshActivity` runs `leased`): when the account moves on between
     * its check and its request, the app's request gate refuses the request, so nothing goes out with the next account's token
     * and nothing lands in the feed.
     */
    @Test
    fun `an activity read the account moves on from sends nothing`() =
        runTest {
            val (list, _, _) = groceries(ShareRole.OWNER)
            val engine = configured()
            val auth = assertNotNull(authClient)
            server.gate = auth
            server.asReadLeaves = { auth.startNewAccountGenerationForTesting() }

            val refused = assertFailsWith<CancellationException> { engine.refreshActivity(list.id) }

            assertEquals("The account changed", refused.message)
            assertEquals(emptyList(), server.fake.requests())
            assertNull(engine.activity.value[list.id])
        }

    /**
     * The members' read holds the lease it started with too (iOS `refreshMembers` runs `leased`): started from a screen, with no
     * enclosing operation, it carries the account's lease at the call, so an account change before its request reaches the
     * server makes the app's request gate refuse it.
     */
    @Test
    fun `a members read the account moves on from sends nothing`() =
        runTest {
            val (list, _, _) = groceries(ShareRole.OWNER)
            val engine = configured()
            val auth = assertNotNull(authClient)
            server.gate = auth
            server.asReadLeaves = { auth.startNewAccountGenerationForTesting() }

            val refused = assertFailsWith<CancellationException> { engine.refreshMembers(list.id) }

            assertEquals("The account changed", refused.message)
            assertEquals(emptyList(), server.fake.requests())
            assertNull(engine.members.value[list.id])
        }

    /**
     * A join started from a screen holds its account generation: the account moves on while its profile read is under way, so
     * it stops there, before the invite would be accepted for the next account. (In the app the request gate refuses the
     * accept too; the engine stops first, so it holds over any backend.)
     */
    @Test
    fun `a join whose profile read outlives its account generation accepts no invite`() =
        runTest {
            val engine = configured()
            val held = CompletableDeferred<Unit>()
            server.fake.fetchNameGate = held
            val join = async { runCatching { engine.joinList("token") } }
            runCurrent()
            assertNull(server.fake.fetchNameGate, "the profile read is under way")
            assertNotNull(authClient).startNewAccountGenerationForTesting()
            held.complete(Unit)
            runCurrent()

            val refused = assertIs<CancellationException>(join.await().exceptionOrNull())
            assertEquals("The account changed", refused.message)
            assertEquals(1, server.fake.nameFetches)
            assertEquals(emptyList(), server.fake.requests())
        }

    private companion object {
        const val OWNER = "00000000-0000-0000-0000-0000000000a1"
    }
}
