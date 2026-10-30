package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.SharedPullCursor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Live updates through the engine (API_CONTRACT §4; SYNC_SPEC §2.6–2.8) with a fake socket and server. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedListSyncEngineRealtimeTest {
    private class FakeSocket(
        private val deliver: (String) -> Unit,
        private val fail: () -> Unit,
        private val drain: () -> Unit,
    ) : RealtimeSocket {
        val sent = mutableListOf<JsonObject>()
        var closed = false

        override fun send(text: String): Boolean {
            sent += Json.parseToJsonElement(text).jsonObject
            return true
        }

        override fun close(code: Int) {
            closed = true
        }

        fun receive(text: String) {
            deliver(text)
            drain()
        }

        fun drop() {
            fail()
            drain()
        }

        fun events(topic: String? = null) =
            sent
                .filter {
                    topic == null ||
                        it
                            .getValue(
                                "topic",
                            ).jsonPrimitive.content == topic
                }.map { it.getValue("event").jsonPrimitive.content }

        fun lastJoinRef(topic: String) =
            sent
                .last { it.getValue("event").jsonPrimitive.content == "phx_join" && it.getValue("topic").jsonPrimitive.content == topic }
                .getValue("ref")
                .jsonPrimitive.content
    }

    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val list = ClearList(name = "Party", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
    private val milk = ListItem(name = "Milk", emoji = "🥛", sortOrder = 0)
    private val topic get() = CoopChannel.topic(list.id)
    private val sockets = mutableListOf<FakeSocket>()
    private val socket get() = sockets.last()
    private var refreshReply = """{"access_token":"jwt-2","refresh_token":"r2","expires_in":3600,"user":{"id":"user-a"}}"""

    private fun TestScope.auth(): AuthClient {
        val session = SupabaseSession("jwt-1", "r1", 4_102_444_800, "USER-A")
        val transport = HttpTransport { _, _ -> HttpResponse(200, refreshReply) }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), transport, InMemorySessionStore(session), backgroundScope)
    }

    private suspend fun TestScope.started(auth: AuthClient = auth()): SharedListSyncEngine {
        val factory =
            RealtimeSocketFactory { _, onMessage, onFailure ->
                FakeSocket(onMessage, onFailure) { runCurrent() }.also { sockets.add(it) }
            }
        val realtime = RealtimeClient(backgroundScope, factory, "https://example.invalid", "anon") { auth.currentAccessToken }
        val engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope, realtime = realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        // A completed earlier pull, so subscribing reconciles by delta.
        SharedPullCursor(prefs, "user-a").advance(list.id, Instant.parse("2026-10-27T10:00:00Z"))
        backend.remoteLists[list.id] = serverList()
        // We're a member: an empty member list would mean we'd been removed.
        backend.members =
            listOf(
                ListShareMember("row-owner", list.id.toString(), "user-b", "owner", "Jo"),
                ListShareMember("row-me", list.id.toString(), "user-a", "editor", "Sam"),
            )
        backend.calls.clear()
        return engine
    }

    private fun serverList(
        name: String = list.name,
        deletedAt: String? = null,
        lastModifiedBy: String = "user-b",
    ) = RemoteList(
        id = list.id.toString(),
        userId = "user-b",
        name = name,
        emoji = list.emoji,
        listType = list.listType.raw,
        accentColorHex = list.accentColorHex,
        deletedAt = deletedAt,
        updatedAt = "2026-10-27T12:00:00+00:00",
        lastModifiedBy = lastModifiedBy,
    )

    private fun TestScope.joined(engine: SharedListSyncEngine) {
        engine.subscribe(list)
        runCurrent()
        socket.receive("""{"topic":"$topic","event":"phx_reply","payload":{"status":"ok"},"ref":"${socket.lastJoinRef(topic)}"}""")
    }

    private fun itemChange(
        name: String,
        by: String,
        type: String = "UPDATE",
    ) = """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"$type","table":"list_items","record":{
        "id":"${milk.id}","list_id":"${list.id}","name":"$name","emoji":"🥛","quantity":1,"unit":"each","category":"other",
        "sort_order":0,"is_checked":false,"updated_at":"2026-10-27T12:00:01.5+00:00","last_modified_by":"$by"}}}}"""

    @Test
    fun `presenters share one channel, which closes when the last one leaves`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            engine.subscribe(list)
            runCurrent()
            engine.subscribe(list)
            runCurrent()
            assertEquals(1, sockets.size)
            assertEquals(listOf("phx_join"), socket.events(topic))
            val join = socket.sent.first { it.getValue("event").jsonPrimitive.content == "phx_join" }
            assertEquals(
                "user-a",
                join
                    .getValue(
                        "payload",
                    ).jsonObject
                    .getValue("config")
                    .jsonObject
                    .getValue("presence")
                    .jsonObject
                    .getValue("key")
                    .jsonPrimitive.content,
            )
            // Opening reconciles, refreshes members and activity, then replays queues; a repeat open only reconciles.
            assertEquals(listOf("list", "items", "members", "activity", "list", "items"), backend.requests())
            engine.unsubscribe(list.id)
            assertFalse("phx_leave" in socket.events(topic))
            engine.unsubscribe(list.id)
            assertEquals("phx_leave", socket.events(topic).last())
            assertTrue(socket.closed)
        }

    @Test
    fun `a collaborator's change applies at once and glows for three seconds, our own echo doesn't`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            socket.receive(itemChange("Oat milk", "user-b"))
            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals(setOf(milk.id), engine.recentlyChangedItemIds.value)
            advanceTimeBy(3_001)
            assertTrue(engine.recentlyChangedItemIds.value.isEmpty())
            socket.receive(itemChange("Echo", "USER-A"))
            assertEquals("Oat milk", store.item(milk.id)?.name)
            // Live events never move the pull cursor.
            assertEquals(Instant.parse("2026-10-27T10:00:00Z"), SharedPullCursor(prefs, "user-a").lastSync(list.id))
        }

    @Test
    fun `a remote list change merges, our own echo is ignored, and a deleted list revokes this copy`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)

            fun listChange(row: RemoteList) =
                """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"UPDATE","table":"grocery_lists","record":${
                    Json.encodeToString(RemoteList.serializer(), row)
                }}}}"""
            socket.receive(listChange(serverList(name = "Birthday")))
            assertEquals("Birthday", store.lists.getValue(list.id).name)
            socket.receive(listChange(serverList(name = "Mine", lastModifiedBy = "user-a")))
            assertEquals("Birthday", store.lists.getValue(list.id).name)
            socket.receive(listChange(serverList(deletedAt = "2026-10-27T12:30:00+00:00")))
            val revoked = store.lists.getValue(list.id)
            assertEquals(ShareRole.REVOKED, revoked.shareRole)
            assertTrue(revoked.isArchived)
            assertEquals("phx_leave", socket.events(topic).last())
        }

    @Test
    fun `the activity feed reads newest first, keeps fifty, and skips actions it doesn't know`() =
        runTest {
            store.put(list, milk)
            backend.activityRows =
                listOf(
                    ListActivityRow("a1", "user-b", "Jo", "assigned", "Milk", "🥛", "2026-10-27T12:00:00+00:00", null),
                    ListActivityRow("a2", "user-b", "Jo", "teleported", null, null, "2026-10-27T11:00:00+00:00"),
                )
            val engine = started()
            joined(engine)
            assertEquals(
                listOf("gave 🥛 Milk to someone"),
                engine.activity.value
                    .getValue(list.id)
                    .map { it.description },
            )
            repeat(60) { n ->
                socket.receive(
                    """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"INSERT","table":"list_activity","record":{
                    "id":"n$n","user_id":"user-b","user_name":"Jo","action":"checked","item_name":"Item $n","created_at":"2026-10-27T13:00:00+00:00"}}}}""",
                )
            }
            val feed = engine.activity.value.getValue(list.id)
            assertEquals(50, feed.size)
            assertEquals("checked off 📦 Item 59", feed.first().description)
            assertEquals("Jo", feed.first().collaboratorName)
        }

    @Test
    fun `member changes refresh the list, and removing us archives a read-only copy`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            backend.calls.clear()
            // Another list's member deleted: under RLS the DELETE reaches every channel; ignore it.
            socket.receive(
                """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"DELETE","table":"list_shares","old_record":{"id":"someone-else"}}}}""",
            )
            assertTrue(backend.requests().isEmpty())
            backend.members = backend.members.take(1)
            socket.receive(
                """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"DELETE","table":"list_shares","old_record":{"id":"ROW-ME"}}}}""",
            )
            assertEquals(listOf("members"), backend.requests())
            assertEquals(ShareRole.REVOKED, store.lists.getValue(list.id).shareRole)
            assertTrue(store.lists.getValue(list.id).isArchived)
        }

    @Test
    fun `a role the owner changes applies at once, and a demotion drops unsent edits`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            backend.offline = true
            val edited = milk.copy(quantity = 5.0)
            store.put(list, edited)
            engine.pushItem(edited, list)
            runCurrent()
            backend.offline = false
            backend.members = listOf(ListShareMember("row-me", list.id.toString(), "user-a", "viewer", "Sam"))
            socket.receive(
                """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"UPDATE","table":"list_shares","record":{"id":"row-me","role":"viewer"}}}}""",
            )
            assertEquals(ShareRole.VIEWER, store.lists.getValue(list.id).shareRole)
            assertTrue(engine.pendingUpserts.isEmpty() && engine.journal.entries.isEmpty())
        }

    @Test
    fun `presence shows who's here and who's shopping, and shopping mode is shared`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            socket.receive(
                """{"topic":"$topic","event":"presence_state","payload":{
                "user-a":{"metas":[{"name":"Sam","shopping":true,"user_id":"user-a"}]},
                "user-b":{"metas":[{"name":"Jo","shopping":true,"user_id":"user-b"}]}}}""",
            )
            assertEquals(setOf("user-a", "user-b"), engine.onlineUserIds.value.getValue(list.id))
            assertEquals(listOf("Jo"), engine.shoppers.value.getValue(list.id))
            engine.setShopping(true, list.id)
            val track = socket.sent.last { it.getValue("event").jsonPrimitive.content == "presence" }
            assertEquals(
                Json.parseToJsonElement("""{"name":"Someone","shopping":true,"user_id":"user-a"}"""),
                track.getValue("payload").jsonObject["payload"],
            )
            engine.setShopping(true, list.id)
            assertEquals(1, socket.sent.count { it.getValue("event").jsonPrimitive.content == "presence" } - 1)
        }

    @Test
    fun `after a dropped connection the rejoin pulls what was missed and replays the queues`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            backend.offline = true
            val edited = milk.copy(quantity = 7.0)
            store.put(list, edited)
            engine.pushItem(edited, list)
            runCurrent()
            backend.offline = false
            backend.calls.clear()
            socket.drop()
            advanceTimeBy(1_001)
            assertEquals(2, sockets.size)
            socket.receive("""{"topic":"$topic","event":"phx_reply","payload":{"status":"ok"},"ref":"${socket.lastJoinRef(topic)}"}""")
            runCurrent()
            assertEquals(listOf("myShares", "list", "items", "patch"), backend.requests())
        }

    @Test
    fun `a refreshed sign-in token is pushed to the joined channel`() =
        runTest {
            store.put(list, milk)
            val auth = auth()
            val engine = started(auth)
            joined(engine)
            auth.refreshSession()
            runCurrent()
            val pushed = socket.sent.last { it.getValue("event").jsonPrimitive.content == "access_token" }
            assertEquals(
                "jwt-2",
                pushed
                    .getValue("payload")
                    .jsonObject
                    .getValue("access_token")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun `a pending account deletion leaves every channel and stops listening`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            SharedListAccountTransitions(backgroundScope) { engine }.deletionStarted()
            assertEquals("phx_leave", socket.events(topic).last())
            assertTrue(socket.closed)
            // The account isn't forgotten: a refused deletion carries on where it was.
            assertTrue(list.id in store.lists)
        }

    /**
     * iOS `openChannel`'s and `launch`'s guards (ServicesSharedListSyncEngine.swift:171, :297): an app relaunched with a
     * deletion proof stored opens no channel and sends nothing for the account, however its lists are opened.
     */
    @Test
    fun `a relaunch with a deletion pending opens no channel and sends nothing`() =
        runTest {
            store.put(list, milk)
            val proof = AccountDeletionAttempt("user-a", "jwt-1", "", "google-token", "raw-nonce-0123456789", IdTokenProvider.GOOGLE)
            val session = SupabaseSession("jwt-1", "r1", 4_102_444_800, "USER-A")
            val sent = mutableListOf<String>()
            val transport =
                HttpTransport { request, _ ->
                    sent += request.url.encodedPath
                    HttpResponse(200, refreshReply)
                }
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    transport,
                    InMemorySessionStore(session, proof),
                    backgroundScope,
                )
            val engine = started(auth)
            engine.subscribe(list)
            engine.handleForeground()
            runCurrent()
            assertTrue(sockets.isEmpty())
            assertEquals(emptyList(), backend.requests())
            assertEquals(emptyList<String>(), sent)
        }

    /** iOS ContentView.swift:119-122: once the server has refused the proof, the account catches up as on a foreground. */
    @Test
    fun `a refused deletion proof lets the account catch up`() =
        runTest {
            store.put(list, milk)
            val session = SupabaseSession("jwt-1", "r1", 4_102_444_800, "USER-A")
            val replies = ArrayDeque<HttpResponse>()
            val transport = HttpTransport { _, _ -> replies.removeFirstOrNull() ?: HttpResponse(200, refreshReply) }
            lateinit var engine: SharedListSyncEngine
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    transport,
                    InMemorySessionStore(session),
                    backgroundScope,
                    SharedListAccountTransitions(backgroundScope) { engine },
                )
            engine = started(auth)
            joined(engine)
            replies += HttpResponse(502, """{"error":"Try again.","retryWithFreshAppleAuthorization":false}""")
            runCatching { auth.deleteAccount(IdTokenProvider.GOOGLE, "google-token", "raw-nonce-0123456789") }
            assertTrue(socket.closed)
            backend.calls.clear()
            engine.subscribe(list)
            runCurrent()
            assertEquals(emptyList(), backend.requests())

            replies +=
                HttpResponse(
                    409,
                    """{"error":"Use the Google account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}""",
                )
            runCatching { auth.retryAccountDeletion() }
            runCurrent()
            assertFalse(auth.hasPendingAccountDeletion)
            // Reconciled at once, as a foreground does, with nothing open until a screen opens the list again.
            assertTrue("list" in backend.requests() && "items" in backend.requests(), backend.requests().toString())
        }

    @Test
    fun `an account change leaves every channel and stops listening`() =
        runTest {
            store.put(list, milk)
            val engine = started()
            joined(engine)
            engine.resetForAccountTransition()
            assertEquals("phx_leave", socket.events(topic).last())
            assertTrue(socket.closed)
            assertTrue(engine.activity.value.isEmpty() && engine.onlineUserIds.value.isEmpty())
        }

    @Test
    fun `revoked copies and other accounts' lists never open a channel`() =
        runTest {
            val revoked = list.copy(shareRole = ShareRole.REVOKED)
            store.put(revoked, milk)
            val engine = started()
            engine.subscribe(revoked)
            engine.subscribe(ClearList(name = "Theirs", isSharedRemotely = true, sharedAccountScope = "user-b"))
            runCurrent()
            assertTrue(sockets.isEmpty())
            assertNull(engine.activity.value[list.id])
        }

    @Test
    fun `activity wording matches iOS`() {
        fun entry(kind: ActivityEntry.Kind) = ActivityEntry("Jo", kind, Instant.EPOCH).description
        assertEquals("added 🥛 Milk", entry(ActivityEntry.Kind.AddedItem("🥛", "Milk")))
        assertEquals("checked off 🥛 Milk", entry(ActivityEntry.Kind.CheckedItem("🥛", "Milk")))
        assertEquals("unchecked 🥛 Milk", entry(ActivityEntry.Kind.UncheckedItem("🥛", "Milk")))
        assertEquals("removed 🥛 Milk", entry(ActivityEntry.Kind.DeletedItem("🥛", "Milk")))
        assertEquals("is getting 🥛 Milk", entry(ActivityEntry.Kind.ClaimedItem("🥛", "Milk")))
        assertEquals("gave 🥛 Milk to Sam", entry(ActivityEntry.Kind.AssignedItem("🥛", "Milk", "Sam")))
        assertEquals("unassigned 🥛 Milk", entry(ActivityEntry.Kind.UnassignedItem("🥛", "Milk")))
        assertEquals("joined the list", entry(ActivityEntry.Kind.Joined))
        assertEquals("left the list", entry(ActivityEntry.Kind.Left))
    }
}
