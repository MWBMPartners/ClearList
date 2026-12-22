package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.UniversalColumns
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine's tree layer end to end (holiday plan M5, docs/plans/designs/M5-trips.md §4, §9.2): the iOS engine glue
 * (ServicesSharedListSyncEngine.swift) driven through a scripted server ([FakeBackend]) and a fake realtime socket. The
 * decisions themselves are pinned by `TripSyncTest` and `TripTreeSyncScenarioTest`; these check the engine applies them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedListSyncEngineTreeTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()

    /** This account is on every list it owns here: a missing own membership is a revocation, the owner's too. */
    private val backend = FakeBackend().apply { members = listOf(ListShareMember("m-me", "list", "user-a", "owner")) }
    private val joins = mutableListOf<JsonObject>()
    private val at = Instant.parse("2026-11-12T09:30:00Z")

    private fun TestScope.auth(): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
            backgroundScope,
        )

    private suspend fun TestScope.started(
        auth: AuthClient = auth(),
        bills: SharedBills? = null,
        votes: SharedVotes? = null,
    ): SharedListSyncEngine {
        val sockets =
            RealtimeSocketFactory { _, _, _ ->
                RecordingRealtimeSocket(onSend = { text ->
                    val frame = Json.parseToJsonElement(text).jsonObject
                    if (frame.getValue("event").jsonPrimitive.content == "phx_join") joins += frame
                })
            }
        val realtime = RealtimeClient(backgroundScope, sockets, "https://example.invalid", "anon") { "jwt" }
        val engine =
            SharedListSyncEngine(
                auth,
                backend,
                store,
                prefs,
                backgroundScope,
                realtime = realtime,
                clock = { at },
                bills = bills,
                votes = votes,
            )
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        return engine
    }

    private fun trip(role: ShareRole? = null) =
        ClearList(name = "Italy", layout = TripLayout.ITINERARY, backupAccountScope = "user-a").let {
            if (role ==
                null
            ) {
                it
            } else {
                it.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = role, shareOwnerId = "user-a")
            }
        }

    private fun stop(
        name: String,
        under: ClearList,
        order: Int = 0,
    ) = com.mwbm.clearlist.core.featureslogic.TripTreeEdits.inheritSharing(
        ClearList(
            name = name,
            layout = TripLayout.ITINERARY,
            parentListId = under.id,
            rootListId = under.treeRootId,
            sortOrderInParent = order,
        ).filedUnderTrip(),
        under,
    )

    private fun bindingFilters(join: JsonObject): List<String> =
        (
            join
                .getValue("payload")
                .jsonObject
                .getValue("config")
                .jsonObject
                .getValue("postgres_changes") as JsonArray
        ).map {
            it.jsonObject["filter"]
                ?.jsonPrimitive
                ?.content
                .orEmpty()
        }

    /** Design §4.2: share uploads parents first, then the root's membership and clean-up, then every item. */
    @Test
    fun `sharing a trip uploads its tree parents first, then the root's membership, then every item`() =
        runTest {
            val root = trip()
            val rome = stop("Rome", root)
            val trastevere = stop("Trastevere", rome)
            val plan = ListItem(name = "Colosseum")
            store.put(trastevere)
            store.put(rome, plan)
            store.put(root)
            val engine = started()
            backend.members = listOf(ListShareMember("row-a", root.id.toString(), "user-a", "owner"))

            engine.shareList(rome.id, InviteRole.EDITOR) // a stop shares its whole trip

            assertEquals(listOf("listRows", "listRow", "owner", "tree", "upsert", "invite"), backend.requests().take(6))
            assertEquals(
                listOf(root.id, rome.id, trastevere.id).map { it.toString() },
                backend.listRows.map { (it["id"] as JsonPrimitive).content },
            )
            assertEquals(root.id, backend.owners.single().first)
            assertEquals(JsonPrimitive(root.id.toString()), backend.listRows[1]["parent_list_id"])
            // The first share's rows name every structure column, null when unset.
            assertEquals(JsonNull, backend.listRows[0]["parent_list_id"])
            assertEquals(plan.id.toString(), (backend.upserted.single()["id"] as JsonPrimitive).content)
            for (list in listOf(root, rome, trastevere)) {
                val shared = store.lists.getValue(list.id)
                assertTrue(shared.isSharedRemotely, shared.name)
                assertEquals(ShareRole.OWNER, shared.shareRole)
                assertEquals("user-a", shared.sharedAccountScope)
            }
            assertTrue(store.lists.getValue(rome.id).isArchived) // still filed
            assertEquals(listOf(CoopChannel.topic(root.id)), joins.map { it.getValue("topic").jsonPrimitive.content })
            assertTrue(bindingFilters(joins.single()).any { it.startsWith("list_id=in.(") })
        }

    /** Design §4.4: a member's tree pull adopts a new stop (and pulls its items) and removes a tombstoned one. */
    @Test
    fun `a tree pull adopts new stops and removes tombstoned ones`() =
        runTest {
            val root = trip(ShareRole.EDITOR)
            backend.members = listOf(ListShareMember("m-me", "list", "user-a", "editor"))
            val gone = stop("Gone", root)
            store.put(root)
            store.put(gone, ListItem(name = "Old plan"))
            val engine = started()
            val naples = UUID.randomUUID()
            backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
            backend.remoteLists[gone.id] = treeRow(gone.id, root.id, root.id, deleted = true)
            backend.remoteLists[naples] = treeRow(naples, root.id, root.id, name = "Naples")

            engine.reconcileUnit(root.id)
            runCurrent()

            assertNull(store.lists[gone.id])
            assertTrue(store.items.values.none { it.first == gone.id })
            val adopted = assertNotNull(store.lists[naples])
            assertEquals(root.id, adopted.parentListId)
            assertTrue(adopted.isArchived && adopted.isSharedRemotely)
            assertEquals(ShareRole.EDITOR, adopted.shareRole)
            assertTrue(naples in backend.pulls.map { it.first })
            assertEquals(root.id, engine.treeRoots[naples])
            // The tombstones asked for are only those of the lists this device had.
            assertEquals(
                listOf(gone.id),
                backend.treeFetches
                    .single()
                    .second
                    .filter { it != root.id },
            )
        }

    /** Design §4.6: a refused structure edit (400, 23514 `clearlist_tree:`) snaps back, and the rest is sent. */
    @Test
    fun `a refused structure edit snaps back and the rest is sent`() =
        runTest {
            val root = trip(ShareRole.OWNER)
            val other = trip(ShareRole.OWNER).copy(name = "Spain")
            val rome = stop("Rome", root)
            store.put(root)
            store.put(other)
            store.put(rome)
            val engine = started()
            engine.metadataJournal.adopt(SyncedListMetadata.from(rome), rome.id)
            backend.metadataFailure =
                SupabaseError.http(400, """{"code":"23514","message":"clearlist_tree: other_owner","hint":"other_owner"}""")
            // What the server holds once the name lands (the tree pull the refusal schedules reads it).
            backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
            backend.remoteLists[rome.id] =
                treeRow(rome.id, root.id, root.id, name = "Roma", extra = mapOf("sort_order_in_parent" to JsonPrimitive(0)))

            val moved = rome.copy(name = "Roma", parentListId = other.id, rootListId = other.id)
            store.put(moved)
            engine.pushListMetadata(moved)
            runCurrent()

            val patch = backend.metadataPatches.single { it.first == rome.id }.second
            assertEquals(setOf("name"), patch.keys) // the refused shape is never sent again
            val stored = store.lists.getValue(rome.id)
            assertEquals(root.id, stored.parentListId)
            assertEquals(root.id, stored.rootListId)
            assertEquals("Roma", stored.name)
            assertTrue(stored.isArchived)
            assertTrue(engine.metadataJournal.pending.isEmpty())
        }

    /** Design §4.6: a stop delete is queued once, survives a restart, and is sent as one `deleted_at` PATCH. */
    @Test
    fun `stop deletes are queued, survive a restart and are sent once`() =
        runTest {
            val root = trip(ShareRole.OWNER)
            val rome = stop("Rome", root)
            val sub = stop("Trastevere", rome)
            store.put(root)
            store.put(rome)
            store.put(sub)
            val engine = started()
            backend.offline = true
            engine.deleteStop(rome.id)
            runCurrent()
            assertNull(store.lists[rome.id])
            assertNull(store.lists[sub.id])
            assertEquals(listOf(QueuedListDelete(rome.id.toString(), "2026-11-12T09:30:00Z")), engine.pendingListDeletes)
            engine.resetForAccountTransition()

            val again = started()
            assertEquals(1, again.pendingListDeletes.size)
            again.flushQueues()
            assertEquals(listOf(rome.id.toString() to "2026-11-12T09:30:00Z"), backend.listDeletes)
            assertTrue(again.pendingListDeletes.isEmpty())
        }

    /** Design §4.5: a trip's channel binds every live list and joins again, owing a pull, when a stop arrives. */
    @Test
    fun `a trip's channel binds every live list and rebinds when a stop arrives`() =
        runTest {
            val root = trip(ShareRole.EDITOR)
            store.put(root)
            val engine = started()
            backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
            backend.offline = true
            engine.subscribe(store.lists.getValue(root.id))
            runCurrent()
            val wire = root.id.toString()
            assertEquals("list_id=in.($wire)", bindingFilters(joins.last())[0]) // a trip without stops binds the tree
            assertTrue("root_list_id=eq.$wire" in bindingFilters(joins.last()))

            backend.offline = false
            val naples = UUID.randomUUID()
            backend.remoteLists[naples] = treeRow(naples, root.id, root.id, name = "Naples")
            engine.reconcileUnit(root.id)
            runCurrent()
            val ids = listOf(wire, naples.toString()).sorted().joinToString(",")
            assertEquals("list_id=in.($ids)", bindingFilters(joins.last())[0])
            assertEquals(2, joins.size)
        }

    /**
     * M9c §A4.4 (iOS `TripSyncTests.treeChannelsBindVotesWhenAvailable`): once the probes say the server has bills and votes, a
     * trip's channel joins the tree's 5 bindings, the bills' 5 (6 with M8's `bill_recurrences` once the balances probe says yes),
     * then one `plan_votes` binding over the trip's lists (smoke check V3: 11 in all on an M7 server, 12 with balances).
     */
    @Test
    fun `tree channels bind votes when available`() =
        runTest {
            for (balances in listOf(false, true)) {
                val config = SupabaseConfig("https://example.invalid", "anon")
                // The probes and pulls answer 200 `[]`: the server has bills and votes, and nothing on them yet; without M8's
                // balances, `bill_recurrences` is a table the server doesn't have (404 PGRST205).
                val auth =
                    AuthClient(
                        config,
                        HttpTransport { request, _ ->
                            if (!balances && request.url.encodedPath == "/rest/v1/bill_recurrences") {
                                HttpResponse(404, """{"code":"PGRST205","message":"Could not find the table"}""")
                            } else {
                                HttpResponse(200, "[]")
                            }
                        },
                        InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                        backgroundScope,
                    )
                val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
                val directory = createTempDirectory("tree-votes").toFile()
                try {
                    val bills =
                        SharedBills(
                            auth,
                            rest,
                            SupabaseRpc(config, auth, rest),
                            backgroundScope,
                            BillOutbox(File(directory, BillOutbox.FILE_NAME)),
                            BillCache(File(directory, BillCache.DIRECTORY_NAME)),
                        )
                    val votes =
                        SharedVotes(
                            auth,
                            rest,
                            backgroundScope,
                            VoteOutbox(File(directory, VoteOutbox.FILE_NAME)),
                            VoteCache(File(directory, VoteCache.DIRECTORY_NAME)),
                        )
                    bills.probeIfNeeded()
                    votes.probeIfNeeded()
                    assertTrue(bills.isAvailable.value == true && votes.isAvailable.value == true)
                    assertEquals(balances, bills.balancesAvailable.value)
                    val root = trip(ShareRole.OWNER)
                    val rome = stop("Rome", root)
                    store.put(root)
                    store.put(rome)
                    backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
                    backend.remoteLists[rome.id] = treeRow(rome.id, root.id, root.id, name = "Rome")
                    val engine = started(auth, bills, votes)
                    joins.clear()

                    engine.subscribe(store.lists.getValue(root.id))
                    runCurrent()
                    val bound = assertNotNull(engine.boundBindings(root.id))
                    val lists = listOf(root.id, rome.id)
                    val billBindings = CoopChannel.billBindings(lists, balances = balances)
                    assertEquals(if (balances) 6 else 5, billBindings.size)
                    val count = if (balances) 12 else 11
                    assertEquals(count, bound.size)
                    assertEquals(TripTreeSync.bindings(root.id, lists, true) + billBindings, bound.dropLast(1))
                    val ids = lists.map { it.toString() }.sorted().joinToString(",")
                    assertEquals(RealtimePostgresBinding("*", "plan_votes", "list_id=in.($ids)"), bound.last())
                    // As joined: the vote binding last, after the bills'.
                    val joined = bindingFilters(joins.last())
                    assertEquals(count, joined.size)
                    assertEquals("list_id=in.($ids)", joined.last())
                    engine.unsubscribe(root.id)
                    runCurrent()
                } finally {
                    directory.deleteRecursively()
                }
            }
        }

    /** Design §4.7: losing access to a trip's root revokes every stop; the trip is archived, its stops stay filed. */
    @Test
    fun `revocation of a trip's root revokes every stop`() =
        runTest {
            val root = trip(ShareRole.EDITOR)
            val rome = stop("Rome", root)
            store.put(root)
            store.put(rome)
            val engine = started()
            engine.reconcileUnit(root.id) // RLS hides the root: no row
            runCurrent()
            val revokedRoot = store.lists.getValue(root.id)
            val revokedStop = store.lists.getValue(rome.id)
            assertEquals(ShareRole.REVOKED, revokedRoot.shareRole)
            assertEquals(ShareRole.REVOKED, revokedStop.shareRole)
            assertTrue(revokedRoot.isArchived)
            assertEquals(TripLayout.FILED_REASON, revokedStop.archiveReason)
            assertTrue(revokedStop.isArchived)
        }

    /**
     * Seams review S2: the server reads a trip's mutes on its root only (a stop's id matches no membership), so muting from a
     * stop mutes the trip: the root's id is sent and the root's members read again, where the member's own row says so.
     */
    @Test
    fun `muting a trip's stop mutes the trip on its root`() =
        runTest {
            val root = trip(ShareRole.VIEWER)
            val rome = stop("Rome", root)
            store.put(root)
            store.put(rome)
            val engine = started()
            assertEquals(root.id, engine.memberListId(rome.id))
            assertEquals(root.id, engine.memberListId(root.id))
            backend.members = listOf(ListShareMember("row-a", root.id.toString(), "USER-A", "viewer", alertsMuted = true))

            engine.setAlertsMuted(rome.id, muted = true)

            assertEquals(listOf(root.id to true), backend.mutes)
            val members = engine.members.value[engine.memberListId(rome.id)].orEmpty()
            assertTrue(SharedListSyncEngine.isMuted(members, "user-a"))
            assertTrue(engine.members.value[rome.id] == null, "A stop's own members are never read")
        }

    /**
     * Seams review S1: a stop's bill names and offers its trip's people, whose memberships are the root's: a stop's members are
     * read on its trip ([SharedListSyncEngine.membersOf], what the bill screens read), never on the stop.
     */
    @Test
    fun `a stop's bills name its trip's people`() =
        runTest {
            val root = trip(ShareRole.EDITOR)
            val rome = stop("Rome", root)
            store.put(root)
            store.put(rome)
            val engine = started()
            backend.members =
                listOf(
                    ListShareMember("m1", root.id.toString(), "user-a", "editor"),
                    ListShareMember("m2", root.id.toString(), "sam", "editor", displayName = "Sam"),
                )
            engine.refreshMembers(rome.id)
            assertEquals(root.id, engine.memberListId(rome.id))
            assertEquals(listOf("user-a", "sam"), engine.membersOf(rome.id).first().map { it.userId })
            assertEquals(
                "Sam",
                engine
                    .membersOf(rome.id)
                    .first()
                    .first { it.userId == "sam" }
                    .displayName,
            )
            assertEquals(engine.membersOf(root.id).first(), engine.membersOf(rome.id).first())
        }

    /** Design §4.6: a stop made offline is uploaded, with its items, once the trip's owner is back online. */
    @Test
    fun `a stop added to a shared trip is uploaded with its items`() =
        runTest {
            val root = trip(ShareRole.OWNER)
            store.put(root)
            val engine = started()
            val rome = stop("Rome", root)
            store.put(rome, ListItem(name = "Colosseum"))
            backend.offline = true
            engine.treeListAdded(rome)
            runCurrent()
            assertTrue(rome.id.toString() in engine.treeUploadIntents)

            backend.offline = false
            backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
            engine.reconcileUnit(root.id)
            runCurrent()
            val uploaded = backend.treeUploads.flatten().single()
            assertEquals(JsonPrimitive(rome.id.toString()), uploaded["id"])
            assertEquals(JsonPrimitive(root.id.toString()), uploaded["root_list_id"])
            // Its items as sole-writer rows, right after the list.
            assertEquals(JsonPrimitive("Colosseum"), backend.upserted.first()["name"])
            assertEquals(listOf("treeUpload", "upsert"), backend.requests().filter { it == "treeUpload" || it == "upsert" }.take(2))
            assertTrue(engine.treeUploadIntents.isEmpty())
            assertTrue(engine.metadataJournal.hasServerBaseline(rome.id))
        }

    /**
     * Security review 2, F1: a backed-up list's server rows keep quoted words. Moved into a shared trip, its items are cut
     * before its row moves, and while they don't land nothing moves, a patch of the list included.
     */
    @Test
    fun `a backed-up list moved into a shared trip has its items cut before its row moves`() =
        runTest {
            val root = trip(ShareRole.OWNER)
            store.put(root)
            val engine = started()
            val hotel = stop("Madrid", root)
            val quoted = """{"v":1,"fields":[{"id":"f1","label":"Code","kind":"text","text":"4","said":"made-up door code"}]}"""
            store.put(hotel, ListItem(name = "Hotel", factsJson = quoted))
            backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
            backend.remoteLists[hotel.id] = treeRow(hotel.id, null, null, name = "Madrid")
            UniversalColumns.seen() // the server has the details column
            backend.failAt = "upsert"
            engine.treeListAdded(hotel)
            runCurrent()
            engine.listEdited(store.lists.getValue(hotel.id).copy(name = "Madrid weekend"))
            advanceTimeBy(401)
            runCurrent()
            assertTrue(backend.treeUploads.isEmpty())
            assertTrue(backend.metadataPatches.isEmpty())
            assertTrue(hotel.id.toString() in engine.treeUploadIntents)

            backend.failAt = null
            backend.calls.clear()
            engine.reconcileUnit(root.id)
            runCurrent()
            val order = backend.requests().filter { it == "treeUpload" || it == "upsert" }
            assertEquals(listOf("upsert", "treeUpload"), order.take(2))
            assertTrue(backend.upserted.isNotEmpty())
            assertTrue(backend.upserted.any { "facts" in it && "Code" in it.toString() })
            assertTrue(backend.upserted.none { "made-up door code" in it.toString() })
            UniversalColumns.live = false
            assertTrue(engine.treeUploadIntents.isEmpty())
        }
}
