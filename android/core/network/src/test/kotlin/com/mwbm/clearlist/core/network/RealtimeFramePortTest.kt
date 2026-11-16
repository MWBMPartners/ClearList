package com.mwbm.clearlist.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Ports of iOS `RealtimeFrameTests` (Cycle1RealtimeTests.swift): the server's frames on a channel, over a fake socket on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeFramePortTest {
    private class Socket(
        private val deliver: (String) -> Unit,
        private val drain: () -> Unit,
    ) : RealtimeSocket {
        val sent = mutableListOf<JsonObject>()
        var closedWith: Int? = null

        override fun send(text: String): Boolean {
            sent += Json.parseToJsonElement(text).jsonObject
            return true
        }

        override fun close(code: Int) {
            closedWith = code
        }

        fun receive(text: String) {
            deliver(text)
            drain()
        }

        fun last(event: String) = sent.last { it.getValue("event").jsonPrimitive.content == event }

        fun joinRef() = last("phx_join").getValue("ref").jsonPrimitive.content
    }

    private val list: UUID = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
    private val topic = CoopChannel.topic(list)
    private val opened = mutableListOf<Socket>()
    private val events = mutableListOf<String>()
    private val changes = mutableListOf<RealtimePostgresChange>()

    private fun TestScope.joinedClient(): Pair<RealtimeClient, RealtimeChannel> {
        val client =
            RealtimeClient(
                backgroundScope,
                RealtimeSocketFactory { _, onMessage, _ -> Socket(onMessage) { runCurrent() }.also { opened += it } },
                "https://project.supabase.co",
                "anon-key",
            ) { "jwt" }
        client.onReconnected = { events += "reconnected" }
        val channel = client.channel(topic)
        channel.onJoined = { events += "joined" }
        channel.onPostgresChange = { changes += it }
        client.join(channel, CoopChannel.bindings(list))
        runCurrent()
        return client to channel
    }

    private val socket get() = opened.last()

    private fun Socket.reply(
        status: String,
        ref: String,
    ) = receive("""{"topic":"$topic","event":"phx_reply","ref":"$ref","join_ref":"$ref","payload":{"status":"$status","response":{}}}""")

    private fun Socket.frame(
        event: String,
        ref: String? = null,
        joinRef: String? = null,
        payload: String = "{}",
    ) = receive(
        buildString {
            append("""{"topic":"$topic","event":"$event","payload":$payload""")
            if (ref != null) append(""","ref":"$ref"""")
            if (joinRef != null) append(""","join_ref":"$joinRef"""")
            append("}")
        },
    )

    /**
     * The first join's acknowledgement owes nothing; the one after a server close reports the gap (`onReconnected`, before
     * `onJoined`) so the engine catches up. Replies to a superseded join, a repeat, or another push change nothing; a
     * re-join with new bindings isn't a gap.
     */
    @Test
    fun joinOkReportsMissedChanges() =
        runTest {
            val (client, channel) = joinedClient()
            val first = socket.joinRef()
            assertEquals("1", first)
            assertFalse(channel.isJoined)
            socket.reply("ok", first)
            assertTrue(channel.isJoined)
            assertEquals(listOf("joined"), events)
            socket.reply("ok", first)
            socket.frame("phx_reply", ref = "99", payload = """{"status":"ok"}""")
            assertEquals(listOf("joined"), events)

            socket.frame("phx_close", ref = first, joinRef = first)
            assertFalse(channel.isJoined)
            assertNotNull(channel.rejoinJob)
            assertEquals(1, channel.rejoinAttempt)
            advanceTimeBy(1_001) // what the retry sends
            val second = socket.joinRef()
            assertNotEquals(first, second)
            assertNull(channel.rejoinJob)
            socket.reply("ok", first)
            assertFalse(channel.isJoined)
            socket.reply("ok", second)
            assertTrue(channel.isJoined)
            assertEquals(0, channel.rejoinAttempt)
            assertEquals(listOf("joined", "reconnected", "joined"), events)

            client.join(channel, CoopChannel.bindings(list))
            runCurrent()
            socket.reply("ok", socket.joinRef())
            assertEquals(listOf("joined", "reconnected", "joined", "joined"), events)
        }

    /**
     * A refused join is retried on the backoff (1 s, then 2 s): one retry waits at a time, whatever else is refused
     * meanwhile, and the join that's finally acknowledged reports the gap and resets the backoff.
     */
    @Test
    fun joinErrorSchedulesRejoin() =
        runTest {
            val (_, channel) = joinedClient()
            val first = socket.joinRef()
            socket.reply("error", first)
            assertFalse(channel.isJoined)
            assertTrue(events.isEmpty())
            val retry = assertNotNull(channel.rejoinJob)
            assertEquals(1, channel.rejoinAttempt)
            socket.reply("error", first)
            socket.frame("phx_error", ref = first, joinRef = first)
            assertSame(retry, channel.rejoinJob)
            assertEquals(1, channel.rejoinAttempt)

            advanceTimeBy(1_001)
            val second = socket.joinRef()
            socket.reply("error", second)
            assertEquals(2, channel.rejoinAttempt)
            assertNotNull(channel.rejoinJob)
            // A close tagged with the superseded join can't un-join or delay the live one.
            advanceTimeBy(2_001)
            val third = socket.joinRef()
            assertNotEquals(second, third)
            socket.frame("phx_close", ref = second, joinRef = second)
            socket.reply("ok", third)
            assertTrue(channel.isJoined)
            assertEquals(0, channel.rejoinAttempt)
            assertNull(channel.rejoinJob)
            assertEquals(listOf("reconnected", "joined"), events)
        }

    /**
     * A `postgres_changes` frame reaches the channel as a typed change: its kind, table, row and old row (a DELETE has no
     * row). Frames the client can't read, of another topic or of a superseded join are dropped.
     */
    @Test
    fun postgresChangeIsDecoded() =
        runTest {
            joinedClient()
            val ref = socket.joinRef()
            socket.reply("ok", ref)
            val row = """{"id":"item-1","list_id":"list","name":"Milk","quantity":2,"is_checked":true,"notes":null}"""
            socket.frame(
                "postgres_changes",
                joinRef = ref,
                payload =
                    """{"ids":[7],"data":{"schema":"public","table":"list_items","type":"UPDATE","record":$row,""" +
                        """"old_record":{"id":"item-1"},"commit_timestamp":"2026-11-12T10:00:00Z"}}""",
            )
            socket.frame(
                "postgres_changes",
                payload = """{"data":{"table":"list_items","type":"DELETE","old_record":{"id":"item-2"}}}""",
            )
            socket.frame("postgres_changes", payload = """{"data":{"table":"list_items","type":"TRUNCATE"}}""")
            socket.frame("postgres_changes", payload = """{"data":{"type":"INSERT","record":$row}}""")
            socket.frame("postgres_changes", payload = "{}")
            socket.frame(
                "postgres_changes",
                joinRef = "0",
                payload = """{"data":{"table":"list_items","type":"INSERT","record":$row}}""",
            )
            socket.receive(
                """{"topic":"realtime:coop:other","event":"postgres_changes","payload":{"data":{"table":"list_items","type":"INSERT","record":$row}}}""",
            )
            socket.receive("not json")
            socket.receive("""{"event":"postgres_changes","payload":{}}""")

            assertEquals(2, changes.size)
            val update = changes[0]
            assertEquals(RealtimePostgresChange.Kind.UPDATE, update.kind)
            assertEquals("list_items", update.table)
            assertEquals(JsonPrimitive("Milk"), update.record["name"])
            assertEquals(JsonPrimitive(2), update.record["quantity"])
            assertEquals(JsonPrimitive(true), update.record["is_checked"])
            assertEquals(JsonNull, update.record["notes"])
            assertEquals(Json.parseToJsonElement("""{"id":"item-1"}"""), update.oldRecord)
            val delete = changes[1]
            assertEquals(RealtimePostgresChange.Kind.DELETE, delete.kind)
            assertTrue(delete.record.isEmpty())
            assertEquals(Json.parseToJsonElement("""{"id":"item-2"}"""), delete.oldRecord)
        }

    private fun meta(
        user: String,
        shopping: Boolean = false,
        ref: String? = null,
    ) = """{"user_id":"$user","name":"${user.replaceFirstChar {
        it.uppercase()
    }}","shopping":$shopping,"phx_ref":"${ref ?: "ref-$user"}"}"""

    /**
     * `presence_state` sets who's here (each key's first meta), and `presence_diff` adds its joins and drops its leaves; every
     * frame reports the members again. Entries without metas are skipped. iOS reads its parser too (`parsePresenceState`, private
     * here): the last `presence_state` frame reads it the same way. The members are read as iOS's probe reads them: each one's
     * `user_id` and `shopping`.
     *
     * This pins what both apps do today; docs/IOS_RECOMMENDED_CHANGES.md 1.40 (diffs applied per key, not per entry) is about a
     * join and a leave under one key in the same diff, which this case doesn't send, so it holds before and after that fix.
     */
    @Test
    fun presenceDiffAddsAndRemoves() =
        runTest {
            val (_, channel) = joinedClient()
            val reported = mutableListOf<List<JsonObject>>()
            channel.onPresenceChange = { reported += it }
            socket.reply("ok", socket.joinRef())

            fun members(): Map<String, Boolean> =
                reported.last().associate {
                    (it["user_id"]?.jsonPrimitive?.content ?: "?") to (it["shopping"]?.jsonPrimitive?.content == "true")
                }
            socket.frame(
                "presence_state",
                payload =
                    """{"ann":{"metas":[${meta(
                        "ann",
                    )}]},"ben":{"metas":[${meta("ben", shopping = true)},${meta("ben", ref = "ben-2")}]},""" +
                        """"bad":{"no":"metas"},"worse":"text"}""",
            )
            assertEquals(mapOf("ann" to false, "ben" to true), members())
            assertEquals(2, channel.presenceState["ben"]?.size)

            socket.frame(
                "presence_diff",
                payload = """{"joins":{"cal":{"metas":[${meta("cal", shopping = true)}]}},"leaves":{"ann":{"metas":[${meta("ann")}]}}}""",
            )
            assertEquals(mapOf("ben" to true, "cal" to true), members())
            socket.frame("presence_diff", payload = """{"joins":{},"leaves":{"dan":{"metas":[${meta("dan")}]}}}""")
            assertEquals(mapOf("ben" to true, "cal" to true), members())
            assertEquals(3, reported.size)
            socket.frame("presence_state", payload = """{"eve":{"metas":[${meta("eve")}]}}""")
            assertEquals(mapOf("eve" to false), members())
            assertEquals(setOf("eve"), channel.presenceState.keys)

            socket.frame("presence_state", payload = """{"a":{"metas":[{"k":1},{"k":2}]},"b":{"metas":"x"},"c":3}""")
            assertEquals(listOf("a"), channel.presenceState.keys.toList())
            assertEquals(2, channel.presenceState["a"]?.size)
        }

    /**
     * A heartbeat answered (by its own ref) lets the next one go; one still unanswered at the next tick means a half-open
     * socket: it's dropped and a reconnect scheduled, and the first join acknowledged afterwards reports the gap and resets
     * the backoff. After `disconnect` a missed heartbeat reconnects nothing.
     */
    @Test
    fun missedHeartbeatReconnects() =
        runTest {
            val (client, channel) = joinedClient()
            val first = socket
            first.reply("ok", first.joinRef())
            advanceTimeBy(25_001)
            val beat =
                first
                    .last("heartbeat")
                    .getValue("ref")
                    .jsonPrimitive.content
            // A reply to some other push doesn't answer it; its own ref does.
            first.receive("""{"topic":"phoenix","event":"phx_reply","ref":"999","payload":{"status":"ok"}}""")
            first.receive("""{"topic":"phoenix","event":"phx_reply","ref":"$beat","payload":{"status":"ok"}}""")
            advanceTimeBy(25_000)
            assertEquals(1, opened.size)
            assertEquals(null, first.closedWith)

            // The next one gets no answer, not even a wrong one: the tick after it drops the socket and schedules a reconnect.
            first.receive("""{"topic":"phoenix","event":"phx_reply","ref":"999","payload":{"status":"ok"}}""")
            advanceTimeBy(25_000)
            assertEquals(1006, first.closedWith)
            assertFalse(channel.isJoined)
            assertEquals(listOf("joined"), events)
            advanceTimeBy(1_001)
            assertEquals(2, opened.size)
            socket.reply("ok", socket.joinRef())
            assertEquals(listOf("joined", "reconnected", "joined"), events)
            client.disconnect()
            assertEquals(1001, socket.closedWith)

            // After disconnect, no heartbeat goes and nothing is reconnected, however long the silence.
            val sentBefore = socket.sent.size
            advanceTimeBy(120_000)
            assertEquals(2, opened.size)
            assertEquals(sentBefore, socket.sent.size)
            assertFalse(client.isConnected)
        }
}
