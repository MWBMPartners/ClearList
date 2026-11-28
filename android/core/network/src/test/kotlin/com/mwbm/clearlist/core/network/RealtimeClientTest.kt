package com.mwbm.clearlist.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Ports of iOS RealtimeJoinRefTests, plus the client's protocol behaviour (API_CONTRACT §4) against a fake socket on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeClientTest {
    /** Socket callbacks hop to the client's dispatcher; [drain] runs that hop so each test sees the result at once. */
    private class FakeSocket(
        private val deliver: (String) -> Unit,
        private val fail: () -> Unit,
        private val drain: () -> Unit,
    ) : RealtimeSocket {
        fun receive(text: String) {
            deliver(text)
            drain()
        }

        fun onFailure() {
            fail()
            drain()
        }

        val sent = mutableListOf<JsonObject>()
        var closedWith: Int? = null
        var accepts = true

        override fun send(text: String): Boolean {
            if (accepts) sent += Json.parseToJsonElement(text).jsonObject
            return accepts
        }

        override fun close(code: Int) {
            closedWith = code
        }

        fun events() = sent.map { it.getValue("event").jsonPrimitive.content }

        fun last(event: String) = sent.last { it.getValue("event").jsonPrimitive.content == event }
    }

    private class FakeSockets(
        private val drain: () -> Unit,
    ) : RealtimeSocketFactory {
        val opened = mutableListOf<FakeSocket>()
        val urls = mutableListOf<String>()

        override fun open(
            url: String,
            onMessage: (String) -> Unit,
            onFailure: () -> Unit,
        ): RealtimeSocket {
            urls += url
            return FakeSocket(onMessage, onFailure, drain).also { opened += it }
        }

        val current get() = opened.last()
    }

    private val list: UUID = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
    private val topic = "realtime:coop:0e8d2c4a-0000-4000-8000-00000000aaaa"
    private var token: String? = "jwt-1"

    private fun TestScope.client(sockets: FakeSockets) =
        RealtimeClient(backgroundScope, sockets, "https://project.supabase.co", "anon-key") { token }

    private fun TestScope.joinCoop(
        client: RealtimeClient,
        sockets: FakeSockets,
    ): RealtimeChannel {
        val channel = client.channel(CoopChannel.topic(list))
        client.join(channel, CoopChannel.bindings(list), "user-a", CoopChannel.presencePayload("Sam", false, "user-a"))
        runCurrent()
        return channel
    }

    private fun TestScope.sockets() = FakeSockets { runCurrent() }

    private fun FakeSocket.ack(
        ref: String,
        status: String = "ok",
    ) = receive("""{"topic":"$TOPIC","event":"phx_reply","payload":{"status":"$status","response":{}},"ref":"$ref"}""")

    private fun FakeSocket.joinRef() = last("phx_join").getValue("ref").jsonPrimitive.content

    // iOS RealtimeJoinRefTests

    @Test
    fun `frames tagged with a superseded join are stale`() {
        assertFalse(RealtimeClient.belongsToCurrentJoin("phx_close", "3", "3", "7"))
        assertFalse(RealtimeClient.belongsToCurrentJoin("postgres_changes", null, "3", "7"))
        assertTrue(RealtimeClient.belongsToCurrentJoin("postgres_changes", null, "7", "7"))
    }

    @Test
    fun `v1 lifecycle events without join ref are matched by ref`() {
        assertFalse(RealtimeClient.belongsToCurrentJoin("phx_close", "3", null, "7"))
        assertFalse(RealtimeClient.belongsToCurrentJoin("phx_error", "3", null, "7"))
        assertTrue(RealtimeClient.belongsToCurrentJoin("phx_close", "7", null, "7"))
        assertTrue(RealtimeClient.belongsToCurrentJoin("phx_error", null, null, "7"))
    }

    @Test
    fun `v1 data frames and other replies are kept`() {
        assertTrue(RealtimeClient.belongsToCurrentJoin("postgres_changes", null, null, "7"))
        assertTrue(RealtimeClient.belongsToCurrentJoin("presence_diff", null, null, "7"))
        assertTrue(RealtimeClient.belongsToCurrentJoin("phx_reply", "9", null, "7"))
    }

    @Test
    fun `backoff doubles then caps at thirty seconds`() {
        assertEquals(listOf(1, 2, 4, 8, 16, 30, 30).map { it.seconds }, (0..6).map { RealtimeClient.backoffDelay(it) })
        assertEquals(30.seconds, RealtimeClient.backoffDelay(5_000))
    }

    // Protocol

    @Test
    fun `the socket URL carries the anon key and protocol version`() {
        assertEquals(
            "wss://project.supabase.co/realtime/v1/websocket?apikey=anon-key&vsn=1.0.0",
            RealtimeClient.socketUrl("https://project.supabase.co", "anon-key"),
        )
    }

    @Test
    fun `a join sends the exact frame and tracks presence once acknowledged`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            assertFalse(client.isConnected)
            joinCoop(client, sockets)
            val socket = sockets.current
            assertEquals("wss://project.supabase.co/realtime/v1/websocket?apikey=anon-key&vsn=1.0.0", sockets.urls.single())
            val join = socket.last("phx_join")
            val expected =
                """{"topic":"$topic","event":"phx_join","ref":"1","join_ref":"1","payload":{"config":{
                "broadcast":{"self":false,"ack":false},"presence":{"key":"user-a"},"postgres_changes":[
                {"event":"*","schema":"public","table":"list_items","filter":"list_id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa"},
                {"event":"*","schema":"public","table":"grocery_lists","filter":"id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa"},
                {"event":"INSERT","schema":"public","table":"list_activity","filter":"list_id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa"},
                {"event":"*","schema":"public","table":"list_shares","filter":"list_id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa"}]},
                "access_token":"jwt-1"}}"""
            assertEquals(Json.parseToJsonElement(expected), join)
            assertEquals(listOf("phx_join"), socket.events())

            socket.ack("1")
            val track = socket.last("presence")
            assertEquals(
                Json.parseToJsonElement(
                    """{"type":"presence","event":"track","payload":{"name":"Sam","shopping":false,"user_id":"user-a"}}""",
                ),
                track["payload"],
            )
            assertEquals("2", track.getValue("ref").jsonPrimitive.content)
        }

    /**
     * Bills ride the list's channel only once the server is known to have them (holiday plan M7 §7.4, §8.3; iOS
     * `BillWire.bindings`, ServicesSharedBills.swift:351-359): the four list bindings alone, then the five bill tables
     * filtered on the list; a trip's lists bind as one sorted `in.(…)`, each once.
     */
    @Test
    fun `bill bindings join only when bills are available`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)

            fun tables(join: JsonObject) =
                join
                    .getValue("payload")
                    .jsonObject
                    .getValue("config")
                    .jsonObject
                    .getValue("postgres_changes")
                    .let { it as kotlinx.serialization.json.JsonArray }
                    .map { it.jsonObject }
            val channel = client.channel(CoopChannel.topic(list))
            client.join(channel, CoopChannel.bindings(list), "user-a", CoopChannel.presencePayload("Sam", false, "user-a"))
            runCurrent()
            val socket = sockets.current
            assertEquals(
                listOf("list_items", "grocery_lists", "list_activity", "list_shares"),
                tables(socket.last("phx_join")).map { it.getValue("table").jsonPrimitive.content },
            )

            client.join(
                channel,
                CoopChannel.bindings(list, billsAvailable = true),
                "user-a",
                CoopChannel.presencePayload("Sam", false, "user-a"),
            )
            runCurrent()
            val bound = tables(socket.last("phx_join"))
            assertEquals(9, bound.size)
            val bills = bound.drop(4)
            assertEquals(
                listOf("bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"),
                bills.map {
                    it.getValue("table").jsonPrimitive.content
                },
            )
            for (binding in bills) {
                assertEquals("*", binding.getValue("event").jsonPrimitive.content)
                assertEquals("public", binding.getValue("schema").jsonPrimitive.content)
                assertEquals("list_id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa", binding.getValue("filter").jsonPrimitive.content)
            }

            val stop = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAA0")
            val tree = CoopChannel.billBindings(listOf(list, stop, list))
            assertEquals(5, tree.size)
            assertTrue(
                tree.all { it.filter == "list_id=in.(0e8d2c4a-0000-4000-8000-00000000aaa0,0e8d2c4a-0000-4000-8000-00000000aaaa)" },
            )
            assertTrue(CoopChannel.billBindings(emptyList()).isEmpty())
        }

    /** iOS SharedBillsBalancesTests.recurrenceBindingsWaitForTheBalancesProbe, the bindings half (holiday plan M8 §8.3). */
    @Test
    fun `recurrence bindings join only when balances are available`() {
        val root = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
        val stop = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAA0")
        val bills = listOf("bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements")
        assertEquals(bills + "bill_recurrences", CoopChannel.billBindings(listOf(root), balances = true).map { it.table })
        assertEquals(
            "list_id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa",
            CoopChannel.billBindings(listOf(root), balances = true).last().filter,
        )
        assertEquals(
            "list_id=in.(0e8d2c4a-0000-4000-8000-00000000aaa0,0e8d2c4a-0000-4000-8000-00000000aaaa)",
            CoopChannel.billBindings(listOf(root, stop), balances = true).last().filter,
        )
        // Without the probe's yes: M7's five, whatever else.
        assertEquals(bills, CoopChannel.billBindings(listOf(root)).map { it.table })
        assertEquals(bills, CoopChannel.billBindings(listOf(root), balances = false).map { it.table })
        assertEquals(4 + 6, CoopChannel.bindings(root, billsAvailable = true, balancesAvailable = true).size)
        assertEquals(4 + 5, CoopChannel.bindings(root, billsAvailable = true).size)
        assertEquals(4, CoopChannel.bindings(root, billsAvailable = false, balancesAvailable = true).size, "No bills, no templates")
    }

    /**
     * A trip's channel carries its votes as one `plan_votes` binding over the bills' list set (holiday plan M9.4, M9c §A4.4;
     * iOS `VoteWire.bindings(listIDs:)`, ServicesSharedVotes.swift:107-112; `SharedVotesTests.bindingsWaitForAvailabilityAndAreForTripsOnly`):
     * every event, `list_id=in.(…)` lowercase, sorted and once each, or `list_id=eq.<id>` for one list; nothing for no lists.
     */
    @Test
    fun `vote bindings are one list_id filter over the trip's lists`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            val stop = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAA0")
            val channel = client.channel(CoopChannel.topic(list))
            client.join(
                channel,
                CoopChannel.bindings(list) + CoopChannel.voteBindings(listOf(list, stop, list)),
                "user-a",
                CoopChannel.presencePayload("Sam", false, "user-a"),
            )
            runCurrent()
            val bound =
                sockets.current
                    .last("phx_join")
                    .getValue("payload")
                    .jsonObject
                    .getValue("config")
                    .jsonObject
                    .getValue("postgres_changes")
                    .let { it as kotlinx.serialization.json.JsonArray }
                    .map { it.jsonObject }
            assertEquals(5, bound.size)
            assertEquals(
                Json.parseToJsonElement(
                    """{"event":"*","schema":"public","table":"plan_votes",
                    "filter":"list_id=in.(0e8d2c4a-0000-4000-8000-00000000aaa0,0e8d2c4a-0000-4000-8000-00000000aaaa)"}""",
                ),
                bound.last(),
            )
            assertEquals(
                listOf(RealtimePostgresBinding("*", "plan_votes", "list_id=eq.0e8d2c4a-0000-4000-8000-00000000aaaa")),
                CoopChannel.voteBindings(listOf(list)),
            )
            assertTrue(CoopChannel.voteBindings(emptyList()).isEmpty())
        }

    @Test
    fun `postgres changes reach the channel, and stale joins' frames don't`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            val channel = joinCoop(client, sockets)
            val changes = mutableListOf<RealtimePostgresChange>()
            channel.onPostgresChange = { changes += it }
            val socket = sockets.current
            socket.ack("1")
            socket.receive(
                """{"topic":"$topic","event":"postgres_changes","join_ref":"1","payload":{"data":{"type":"UPDATE","table":"list_items",
                "record":{"id":"i1","name":"Milk"},"old_record":{"id":"i1"},"commit_timestamp":"t"},"ids":[1]},"ref":null}""",
            )
            socket.receive(
                """{"topic":"$topic","event":"postgres_changes","join_ref":"0","payload":{"data":{"type":"DELETE","table":"list_items"}}}""",
            )
            socket.receive("""{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"TRUNCATE","table":"list_items"}}}""")
            socket.receive(
                """{"topic":"realtime:coop:other","event":"postgres_changes","payload":{"data":{"type":"INSERT","table":"x"}}}""",
            )
            socket.receive("not json")
            val change = changes.single()
            assertEquals(RealtimePostgresChange.Kind.UPDATE, change.kind)
            assertEquals("list_items", change.table)
            assertEquals(JsonPrimitive("Milk"), change.record["name"])
            assertEquals(JsonPrimitive("i1"), change.oldRecord["id"])
        }

    @Test
    fun `presence state and diffs keep each member's first meta`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            val channel = joinCoop(client, sockets)
            var members = emptyList<JsonObject>()
            channel.onPresenceChange = { members = it }
            val socket = sockets.current
            socket.receive(
                """{"topic":"$topic","event":"presence_state","payload":{
                "user-a":{"metas":[{"name":"Sam","shopping":false,"user_id":"user-a"},{"name":"Old","user_id":"user-a"}]},
                "user-b":{"metas":[{"name":"Jo","shopping":true,"user_id":"user-b"}]}}}""",
            )
            assertEquals(setOf("user-a", "user-b"), CoopChannel.onlineUserIds(members))
            assertEquals(listOf("Jo"), CoopChannel.shoppers(members, "USER-A"))
            socket.receive(
                """{"topic":"$topic","event":"presence_diff","payload":{"joins":{"user-c":{"metas":[{"shopping":true,"user_id":"user-c"}]}},
                "leaves":{"user-b":{"metas":[{}]}}}}""",
            )
            assertEquals(setOf("user-a", "user-c"), CoopChannel.onlineUserIds(members))
            assertEquals(listOf("Someone"), CoopChannel.shoppers(members, "user-a"))
        }

    @Test
    fun `a refused join is retried with backoff and a new ref, and old replies are ignored`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            var reconnected = 0
            client.onReconnected = { reconnected++ }
            joinCoop(client, sockets)
            val socket = sockets.current
            socket.ack("1", status = "error")
            advanceTimeBy(999)
            assertEquals(1, socket.events().count { it == "phx_join" })
            advanceTimeBy(2)
            assertEquals("2", socket.joinRef())
            socket.ack("1")
            assertFalse("presence" in socket.events())
            socket.ack("2", status = "error")
            advanceTimeBy(2_001)
            assertEquals("3", socket.joinRef())
            socket.ack("3")
            assertTrue("presence" in socket.events())
            assertEquals(1, reconnected)
        }

    @Test
    fun `a server close of the current join rejoins, a superseded one doesn't`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            joinCoop(client, sockets)
            val socket = sockets.current
            socket.ack("1")
            socket.receive("""{"topic":"$topic","event":"phx_close","payload":{},"ref":"0"}""")
            // Within one heartbeat interval, so the silent fake server isn't taken for a dead socket.
            advanceTimeBy(20_000)
            assertEquals(1, socket.events().count { it == "phx_join" })
            socket.receive("""{"topic":"$topic","event":"phx_close","payload":{},"ref":"1"}""")
            advanceTimeBy(1_001)
            assertEquals(2, socket.events().count { it == "phx_join" })
        }

    @Test
    fun `heartbeats go every 25 s and a missed reply reconnects and rejoins`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            var reconnected = 0
            client.onReconnected = { reconnected++ }
            joinCoop(client, sockets)
            val first = sockets.current
            first.ack("1")
            advanceTimeBy(25_001)
            val heartbeat = first.last("heartbeat")
            assertEquals(Json.parseToJsonElement("""{"topic":"phoenix","event":"heartbeat","payload":{},"ref":"3"}"""), heartbeat)
            first.receive("""{"topic":"phoenix","event":"phx_reply","payload":{"status":"ok","response":{}},"ref":"3"}""")
            advanceTimeBy(25_000)
            assertEquals(1, sockets.opened.size)
            // No reply to the second heartbeat: the next tick treats the socket as dead.
            advanceTimeBy(25_000)
            assertEquals(1006, first.closedWith)
            advanceTimeBy(1_001)
            assertEquals(2, sockets.opened.size)
            val second = sockets.current
            assertEquals(listOf("phx_join"), second.events())
            assertEquals(0, reconnected)
            second.ack(second.joinRef())
            assertEquals(1, reconnected)
            // Frames from the dead socket are ignored.
            first.receive("""{"topic":"$topic","event":"phx_close","payload":{},"ref":"${second.joinRef()}"}""")
            runCurrent()
            advanceTimeBy(60_000)
            assertEquals(1, second.events().count { it == "phx_join" })
        }

    @Test
    fun `reconnects back off and reset once a join is acknowledged`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            joinCoop(client, sockets)
            sockets.current.onFailure()
            runCurrent()
            advanceTimeBy(1_001)
            assertEquals(2, sockets.opened.size)
            sockets.current.onFailure()
            runCurrent()
            advanceTimeBy(1_001)
            assertEquals(2, sockets.opened.size)
            advanceTimeBy(1_000)
            assertEquals(3, sockets.opened.size)
            sockets.current.ack(sockets.current.joinRef())
            sockets.current.onFailure()
            runCurrent()
            advanceTimeBy(1_001)
            assertEquals(4, sockets.opened.size)
        }

    @Test
    fun `a refused send counts as a dropped socket`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            joinCoop(client, sockets)
            sockets.current.ack("1")
            sockets.current.accepts = false
            client.updatePresence(client.channel(topic), CoopChannel.presencePayload("Sam", true, "user-a"))
            assertEquals(1006, sockets.current.closedWith)
            advanceTimeBy(1_001)
            assertEquals(2, sockets.opened.size)
        }

    @Test
    fun `a refreshed token goes to joined channels and rejoins the others`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            joinCoop(client, sockets)
            val other = client.channel("realtime:coop:other")
            client.join(other, emptyList())
            val socket = sockets.current
            socket.ack("1")
            token = "jwt-2"
            client.refreshAccessToken()
            val pushed = socket.last("access_token")
            assertEquals(topic, pushed.getValue("topic").jsonPrimitive.content)
            assertEquals(Json.parseToJsonElement("""{"access_token":"jwt-2"}"""), pushed["payload"])
            val rejoin = socket.last("phx_join")
            assertEquals("realtime:coop:other", rejoin.getValue("topic").jsonPrimitive.content)
            assertEquals(JsonPrimitive("jwt-2"), rejoin.getValue("payload").jsonObject["access_token"])
        }

    @Test
    fun `shopping updates re-track presence only while joined`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            val channel = joinCoop(client, sockets)
            client.updatePresence(channel, CoopChannel.presencePayload("Sam", true, "user-a"))
            assertFalse("presence" in sockets.current.events())
            sockets.current.ack("1")
            client.updatePresence(channel, CoopChannel.presencePayload("Sam", false, "user-a"))
            val shopping = sockets.current.sent.filter { it.getValue("event").jsonPrimitive.content == "presence" }
            assertEquals(
                listOf("true", "false"),
                shopping.map {
                    it
                        .getValue("payload")
                        .jsonObject
                        .getValue("payload")
                        .jsonObject
                        .getValue("shopping")
                        .toString()
                },
            )
        }

    @Test
    fun `leaving sends phx_leave and the last leave closes the socket for good`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            joinCoop(client, sockets)
            val other = client.channel("realtime:coop:other")
            client.join(other, emptyList())
            val socket = sockets.current
            client.leave("realtime:coop:other")
            assertEquals(
                Json.parseToJsonElement("""{"topic":"realtime:coop:other","event":"phx_leave","payload":{},"ref":"3"}"""),
                socket.last("phx_leave"),
            )
            assertNull(socket.closedWith)
            client.leave(topic)
            assertEquals(1001, socket.closedWith)
            assertFalse(client.isConnected)
            socket.onFailure()
            advanceTimeBy(120_000)
            assertEquals(1, sockets.opened.size)
        }

    @Test
    fun `a presence payload with a non-finite number is dropped, not sent`() =
        runTest {
            val sockets = sockets()
            val client = client(sockets)
            val channel = joinCoop(client, sockets)
            sockets.current.ack("1")
            val before = sockets.current.sent.size
            client.updatePresence(channel, buildJsonObject { put("battery", Double.NaN) })
            assertEquals(before, sockets.current.sent.size)
            assertTrue(client.isConnected)
        }

    @Test
    fun `without a token the join omits it`() =
        runTest {
            token = null
            val sockets = sockets()
            joinCoop(client(sockets), sockets)
            assertNull(
                sockets.current
                    .last("phx_join")
                    .getValue("payload")
                    .jsonObject["access_token"],
            )
        }

    private companion object {
        const val TOPIC = "realtime:coop:0e8d2c4a-0000-4000-8000-00000000aaaa"
    }
}
