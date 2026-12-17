package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sync engine's tree glue end to end (holiday plan M5, docs/plans/designs/M5-trips.md §4; the second M5 review's S1-S5):
 * a real [SharedListSyncEngine] over an in-memory store, a scripted server ([FakeBackend], whose tree fetch can be held
 * after it has read its rows) and a fake socket whose frames the test delivers ([FakeSocket.receive]). Each test fails when
 * the engine line it names is deleted. Ports of iOS `TripTreeEngineTests` (ClearlistTests/TripTreeEngineTests.swift), under
 * the same names. iOS's "iCloud" is another of the account's devices; Android has none, but answers the same rows the
 * same way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripTreeEngineTest {
    private class FakeSocket(
        private val deliver: (String) -> Unit,
        private val drain: () -> Unit,
    ) : RealtimeSocket {
        val sent = mutableListOf<JsonObject>()

        override fun send(text: String): Boolean {
            sent += Json.parseToJsonElement(text).jsonObject
            return true
        }

        override fun close(code: Int) = Unit

        /** Delivers [frames] in order, then lets everything they started run. */
        fun receive(vararg frames: String) {
            frames.forEach(deliver)
            drain()
        }

        fun joins(topic: String) =
            sent.filter {
                it.getValue("event").jsonPrimitive.content == "phx_join" && it.getValue("topic").jsonPrimitive.content == topic
            }

        fun lastJoinRef(topic: String) =
            joins(topic)
                .last()
                .getValue("ref")
                .jsonPrimitive.content
    }

    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()

    /** This account is on every list it owns here: a missing own membership is a revocation, the owner's too. */
    private val backend = FakeBackend().apply { members = listOf(ListShareMember("m-me", "list", "user-a", "owner")) }
    private val sockets = mutableListOf<FakeSocket>()
    private val socket get() = sockets.last()
    private lateinit var realtime: RealtimeClient
    private val me = "user-a"
    private val owner = "user-b"

    private fun TestScope.auth(): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
            backgroundScope,
        )

    /** Configures the engine with what's in the store, offline (nothing is pulled), then clears the log. */
    private suspend fun TestScope.started(): SharedListSyncEngine {
        val factory = RealtimeSocketFactory { _, onMessage, _ -> FakeSocket(onMessage) { runCurrent() }.also { sockets.add(it) } }
        realtime = RealtimeClient(backgroundScope, factory, "https://example.invalid", "anon") { "jwt" }
        val engine =
            SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope, realtime = realtime, clock = {
                Instant.parse("2026-11-12T09:30:00Z")
            })
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        return engine
    }

    private fun trip(
        name: String = "Italy",
        role: ShareRole? = ShareRole.OWNER,
        ownerId: String = me,
    ): ClearList {
        val list = ClearList(name = name, emoji = "🧭", layout = TripLayout.ITINERARY, backupAccountScope = me)
        return if (role ==
            null
        ) {
            list
        } else {
            list.copy(isSharedRemotely = true, sharedAccountScope = me, shareRole = role, shareOwnerId = ownerId)
        }
    }

    private fun stop(
        name: String,
        under: ClearList,
        root: ClearList = under,
    ) = TripTreeEdits.inheritSharing(
        ClearList(
            name = name,
            emoji = "🧭",
            layout = TripLayout.ITINERARY,
            parentListId = under.id,
            rootListId = under.treeRootId,
            sortOrderInParent = 0,
        ).filedUnderTrip(),
        root,
    )

    /** A `grocery_lists` row as the server holds it. */
    private fun row(
        id: UUID,
        name: String,
        parent: UUID?,
        root: UUID?,
        by: String = owner,
        deleted: Boolean = false,
    ) = treeRow(id, parent, root, deleted, name, mapOf("last_modified_by" to JsonPrimitive(by)))

    private fun put(row: RemoteList) {
        backend.remoteLists[UUID.fromString(row.id)] = row
    }

    private fun plan(
        id: UUID,
        name: String,
        list: UUID,
    ) = RemoteListItem(
        id = id.toString(),
        listId = list.toString(),
        name = name,
        quantity = 1.0,
        unit = "each",
        category = "other",
        sortOrder = 0,
        isChecked = false,
        updatedAt = "2026-11-12T10:00:01+00:00",
        lastModifiedBy = owner,
    )

    private fun treeFetches() = backend.calls.count { it == "tree" }

    private fun topic(rootId: UUID) = CoopChannel.topic(rootId)

    /** The server acknowledges the channel's latest join. */
    private fun ack(rootId: UUID) {
        socket.receive(
            """{"topic":"${topic(rootId)}","event":"phx_reply","payload":{"status":"ok"},"ref":"${socket.lastJoinRef(topic(rootId))}"}""",
        )
    }

    /** A `grocery_lists` event on [rootId]'s channel, carrying the server's row of [id]. */
    private fun change(
        id: UUID,
        rootId: UUID,
        type: String = "INSERT",
    ): String {
        val record = SyncJson.encodeToJsonElement(RemoteList.serializer(), backend.remoteLists.getValue(id))
        return """{"topic":"${topic(
            rootId,
        )}","event":"postgres_changes","payload":{"data":{"type":"$type","table":"grocery_lists","record":$record}}}"""
    }

    /** The first binding's filter of [rootId]'s channel's latest join, as sent. */
    private fun bindingFilter(rootId: UUID): String? =
        (
            socket
                .joins(topic(rootId))
                .last()
                .getValue("payload")
                .jsonObject
                .getValue("config")
                .jsonObject
                .getValue("postgres_changes") as JsonArray
        ).first()
            .jsonObject["filter"]
            ?.jsonPrimitive
            ?.content

    private var gate: CompletableDeferred<Unit>? = null

    private fun releaseTree() {
        gate?.complete(Unit)
    }

    private fun memberOf(root: ClearList) {
        backend.members = listOf(ListShareMember("row-me", root.id.toString(), me, "editor"))
    }

    // S1: the pull's generation (`since: started`)

    /** iOS `aPullOlderThanAnUploadKeepsTheStopItConfirmed` (TripTreeEngineTests.swift:324-344). */
    @Test
    fun `a pull older than an upload keeps the stop it confirmed`() =
        runTest {
            val root = trip()
            val rome = stop("Rome", root)
            store.put(root)
            store.put(rome)
            put(row(root.id, "Italy", null, null, by = me))
            val engine = started()

            backend.treeGate = CompletableDeferred<Unit>().also { gate = it }
            backgroundScope.launch { engine.reconcileUnit(root.id) }
            runCurrent()
            assertTrue(backend.treeHeld)
            engine.treeListAdded(store.lists.getValue(rome.id)) // uploads now: the reply confirms it
            runCurrent()
            assertTrue(engine.metadataJournal.hasServerBaseline(rome.id) && backend.remoteLists.getValue(rome.id).deletedAt == null)
            releaseTree()
            runCurrent()

            val kept = assertNotNull(store.lists[rome.id])
            assertTrue(kept.parentListId == root.id && kept.rootListId == root.id && kept.isSharedRemotely && kept.isArchived)
            assertEquals(1, store.lists.values.count { it.name == "Rome" })
        }

    // S1: catching up after a rebind (`onJoined`), and `needsRebind`

    /** iOS `aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange` (TripTreeEngineTests.swift:351-392). */
    @Test
    fun `a trip's channel rejoins and catches up only when its bindings change`() =
        runTest {
            val root = trip(role = ShareRole.EDITOR, ownerId = owner)
            store.put(root)
            put(row(root.id, "Italy", null, null))
            memberOf(root)
            val engine = started()
            engine.subscribe(store.lists.getValue(root.id))
            runCurrent()
            ack(root.id) // the first join: nothing owed
            val wire = root.id.toString()
            assertEquals("list_id=in.($wire)", engine.boundBindings(root.id)?.first()?.filter)
            backend.calls.clear()

            // The owner adds Naples: its row arrives live, and the channel joins again with it bound.
            val naples = UUID.randomUUID()
            put(row(naples, "Naples", root.id, root.id))
            socket.receive(change(naples, root.id))
            val both = listOf(wire, naples.toString()).sorted().joinToString(",")
            assertEquals("list_id=in.($both)", engine.boundBindings(root.id)?.first()?.filter)
            assertEquals("list_id=in.($both)", bindingFilter(root.id))
            assertEquals(0, treeFetches())

            // A plan added during the switch reaches this device only through the pull the acknowledged join owes.
            val pizza = UUID.randomUUID()
            backend.remoteItems[naples] = listOf(plan(pizza, "Pizza", naples))
            ack(root.id)
            assertEquals(1, treeFetches())
            assertEquals(
                listOf(pizza),
                store.items.values
                    .filter { it.first == naples }
                    .map { it.second.id },
            )
            realtime.channel(topic(root.id)).onJoined?.invoke() // owed once
            runCurrent()
            assertEquals(1, treeFetches())

            // A rename keeps the bindings: no new join, so nothing is owed.
            val joins = socket.joins(topic(root.id)).size
            put(row(naples, "Napoli", root.id, root.id))
            socket.receive(change(naples, root.id, "UPDATE"))
            assertEquals("Napoli", store.lists[naples]?.name)
            assertEquals(joins, socket.joins(topic(root.id)).size)
            ack(root.id)
            assertEquals(1, treeFetches())
        }

    // S1: a live create pulls the new stop's items

    /** iOS `aStopCreatedLiveArrivesWithItsPlans` (TripTreeEngineTests.swift:398-418). */
    @Test
    fun `a stop created live arrives with its plans`() =
        runTest {
            val root = trip(role = ShareRole.EDITOR, ownerId = owner)
            store.put(root)
            put(row(root.id, "Italy", null, null))
            memberOf(root)
            val engine = started()
            engine.subscribe(store.lists.getValue(root.id))
            runCurrent()
            ack(root.id)
            backend.calls.clear()

            val naples = UUID.randomUUID()
            val pizza = UUID.randomUUID()
            put(row(naples, "Naples", root.id, root.id))
            backend.remoteItems[naples] = listOf(plan(pizza, "Pizza", naples))
            socket.receive(change(naples, root.id))

            val adopted = assertNotNull(store.lists[naples])
            assertTrue(adopted.parentListId == root.id && adopted.shareRole == ShareRole.EDITOR && adopted.isArchived)
            assertEquals(
                listOf(pizza),
                store.items.values
                    .filter { it.first == naples }
                    .map { it.second.id },
            )
            assertEquals(0, treeFetches())
        }

    // S1: the upload checks' dispatch

    /** iOS `aStopAnotherDeviceUploadedFirstIsAdoptedNotSent` (TripTreeEngineTests.swift:424-443). */
    @Test
    fun `a stop another device uploaded first is adopted not sent`() =
        runTest {
            val root = trip()
            val rome = stop("Rome", root) // arrived from another device: a seeded baseline, not intended
            store.put(root)
            store.put(rome)
            put(row(root.id, "Italy", null, null, by = me))
            val engine = started()

            backend.treeGate = CompletableDeferred<Unit>().also { gate = it }
            backgroundScope.launch { engine.reconcileUnit(root.id) }
            runCurrent()
            assertTrue(backend.treeHeld)
            put(row(rome.id, "Roma", root.id, root.id, by = me)) // the other device's upload
            releaseTree()
            runCurrent()

            val adopted = assertNotNull(store.lists[rome.id])
            assertEquals("Roma", adopted.name)
            assertTrue(engine.metadataJournal.hasServerBaseline(rome.id))
            assertFalse("treeUpload" in backend.calls)
            assertTrue(engine.treeUploadIntents.isEmpty())
        }

    /** iOS `aStopTombstonedUnderItsTripIsRemovedNotUploaded` (TripTreeEngineTests.swift:446-462). */
    @Test
    fun `a stop tombstoned under its trip is removed not uploaded`() =
        runTest {
            val root = trip()
            store.put(root)
            put(row(root.id, "Italy", null, null, by = me))
            val engine = started()
            val rome = stop("Rome", root)
            store.put(rome, ListItem(name = "Colosseum"))
            put(row(rome.id, "Rome", root.id, root.id, by = me, deleted = true))

            engine.treeListAdded(rome)
            runCurrent()

            assertNull(store.lists[rome.id])
            assertFalse("treeUpload" in backend.calls)
            assertTrue(engine.treeUploadIntents.isEmpty())
        }

    /** iOS `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs` (TripTreeEngineTests.swift:466-497). */
    @Test
    fun `a list moved in over a tombstone elsewhere goes up under new IDs`() =
        runTest {
            val root = trip()
            val other = UUID.randomUUID()
            store.put(root)
            put(row(root.id, "Italy", null, null, by = me))
            val engine = started()
            val rome = stop("Rome", root)
            val sub = stop("Trastevere", rome, root)
            val colosseum = ListItem(name = "Colosseum")
            store.put(rome, colosseum)
            store.put(sub)
            val old = rome.id
            put(row(old, "Rome", other, other, by = me, deleted = true))
            backend.offline = true // added offline: intended, sent by the next pull
            engine.treeListAdded(rome)
            engine.treeListAdded(sub)
            runCurrent()
            backend.offline = false
            engine.loadMyDisplayName()
            backend.pullFails = true // the item pulls after the upload fail: what the upload kept is all there is

            engine.reconcileUnit(root.id)
            runCurrent()

            val renamed = TripTreeSync.readoptedId(old)
            assertNotNull(store.lists[renamed])
            assertNull(store.lists[old])
            assertEquals(renamed, store.lists[sub.id]?.parentListId)
            val uploaded = assertNotNull(backend.remoteLists[renamed])
            assertTrue(uploaded.deletedAt == null && uploaded.rootListId == root.id.toString())
            assertEquals(renamed.toString(), backend.remoteLists[sub.id]?.parentListId)
            assertNotNull(backend.remoteLists.getValue(old).deletedAt)
            assertTrue(engine.treeUploadIntents.isEmpty())
            // Its plans go up with the adder's name, kept here too, before any pull brings it back (S5).
            val plan =
                store.items.values
                    .single { it.first == renamed }
                    .second
            assertEquals(TripTreeSync.readoptedId(colosseum.id), plan.id)
            assertEquals("Sam", plan.addedBy)
            assertEquals(JsonPrimitive("Sam"), backend.upserted.last { it["id"] == JsonPrimitive(plan.id.toString()) }["added_by"])
        }

    /** iOS `aRefusedStopUploadIsDetachedNotRetried` (TripTreeEngineTests.swift:501-517). */
    @Test
    fun `a refused stop upload is detached not retried`() =
        runTest {
            val root = trip()
            store.put(root)
            put(row(root.id, "Italy", null, null, by = me))
            val engine = started()
            val rome = stop("Rome", root)
            store.put(rome)
            backend.treeRefusals += rome.id

            engine.treeListAdded(rome)
            runCurrent()

            val detached = store.lists.values.single { it.name == "Rome" }
            assertNotEquals(rome.id, detached.id)
            assertTrue(detached.parentListId == null && detached.rootListId == null)
            assertTrue(!detached.isSharedRemotely && detached.shareRole == null && !detached.isArchived)
            assertTrue(engine.treeUploadIntents.isEmpty())
        }

    // S1: re-adoption in the tree pull

    /** iOS `aStopICloudBroughtAfterTheShareIsReadoptedAndUploaded` (TripTreeEngineTests.swift:523-543). */
    @Test
    fun `a stop iCloud brought after the share is readopted and uploaded`() =
        runTest {
            val root = trip()
            val late = stop("Naples", root).copy(isSharedRemotely = false, sharedAccountScope = null, shareRole = null, shareOwnerId = null)
            store.put(root)
            store.put(late)
            put(row(root.id, "Italy", null, null, by = me))
            put(row(late.id, "Naples", root.id, root.id, by = me, deleted = true))
            val engine = started()

            engine.reconcileUnit(root.id)
            runCurrent()

            val renamed = TripTreeSync.readoptedId(late.id)
            val adopted = assertNotNull(store.lists[renamed])
            assertTrue(adopted.isSharedRemotely && adopted.shareRole == ShareRole.OWNER && adopted.isArchived)
            val uploaded = assertNotNull(backend.remoteLists[renamed])
            assertTrue(uploaded.deletedAt == null && uploaded.rootListId == root.id.toString())
            assertTrue(engine.metadataJournal.hasServerBaseline(renamed))
        }

    // S1: sharing a trip's clean-up

    /** iOS `sharingATripCleansUpRowsItsTreeNoLongerHas` (TripTreeEngineTests.swift:550-576). */
    @Test
    fun `sharing a trip cleans up rows its tree no longer has`() =
        runTest {
            val root = trip(role = null)
            val kept = stop("Kept", root)
            val movedOut = ClearList(name = "é".repeat(ServerBounds.NAME_LENGTH + 20), emoji = "🧭", backupAccountScope = me)
            val spain = trip("Spain")
            val seville = stop("Seville", spain)
            val deleted = UUID.randomUUID()
            listOf(root, kept, movedOut, spain, seville).forEach { store.put(it) }
            put(row(spain.id, "Spain", null, null, by = me))
            for ((id, name) in listOf(
                root.id to "Italy",
                kept.id to "Kept",
                movedOut.id to "Moved out",
                seville.id to "Seville",
                deleted to "Deleted",
            )) {
                put(row(id, name, root.id.takeIf { id != root.id }, root.id.takeIf { id != root.id }, by = me))
            }
            backend.listRowsLand = true
            val engine = started()

            engine.shareList(root.id, InviteRole.EDITOR)
            runCurrent()

            val reshaped = backend.listRows.last { it["id"] == JsonPrimitive(movedOut.id.toString()) }
            assertEquals(JsonNull, reshaped["parent_list_id"])
            assertEquals(JsonNull, reshaped["root_list_id"])
            val stored = store.lists.getValue(movedOut.id)
            assertEquals(ServerBounds.NAME_LENGTH, stored.name.codePointCount(0, stored.name.length))
            assertEquals(JsonPrimitive(stored.name), reshaped["name"])
            assertEquals(spain.id.toString(), backend.remoteLists[seville.id]?.rootListId)
            assertEquals(spain.id, store.lists[seville.id]?.parentListId)
            assertTrue(backend.listDeletes.any { it.first == deleted.toString() })
            assertFalse(backend.listDeletes.any { it.first == kept.id.toString() || it.first == movedOut.id.toString() })
            assertTrue(store.lists.getValue(kept.id).isSharedRemotely)
        }

    // S2: a member's stop that arrived during a pull

    /** iOS `aMemberKeepsAStopICloudBroughtDuringAPull` (TripTreeEngineTests.swift:582-604). */
    @Test
    fun `a member keeps a stop iCloud brought during a pull`() =
        runTest {
            val root = trip(role = ShareRole.EDITOR, ownerId = owner)
            val gone = stop("Gone", root) // known when the fetch began, and absent: removed
            store.put(root)
            store.put(gone)
            put(row(root.id, "Italy", null, null))
            memberOf(root)
            val engine = started()

            backend.treeGate = CompletableDeferred<Unit>().also { gate = it }
            backgroundScope.launch { engine.reconcileUnit(root.id) }
            runCurrent()
            assertTrue(backend.treeHeld)
            val naples = UUID.randomUUID()
            put(row(naples, "Naples", root.id, root.id))
            store.put(stop("Naples", root).copy(id = naples))
            releaseTree()
            runCurrent()

            assertEquals(root.id, store.lists[naples]?.parentListId)
            assertNull(store.lists[gone.id])
        }

    // S4: an own-account stop row

    /** iOS `anOwnAccountStopRowPullsTheTree` (TripTreeEngineTests.swift:610-628). */
    @Test
    fun `an own account stop row pulls the tree`() =
        runTest {
            val root = trip()
            store.put(root)
            put(row(root.id, "Italy", null, null, by = me))
            val engine = started()
            engine.subscribe(store.lists.getValue(root.id))
            runCurrent()
            ack(root.id)
            backend.calls.clear()

            val naples = UUID.randomUUID()
            put(row(naples, "Naples", root.id, root.id, by = me))
            socket.receive(change(naples, root.id), change(naples, root.id, "UPDATE"), change(naples, root.id, "UPDATE"))

            val adopted = assertNotNull(store.lists[naples])
            assertTrue(adopted.parentListId == root.id && adopted.isSharedRemotely && adopted.shareRole == ShareRole.OWNER)
            assertTrue(treeFetches() in 1..2)
        }
}
