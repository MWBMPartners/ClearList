package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.featureslogic.VoteText
import com.mwbm.clearlist.core.model.ClearList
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
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.VoteRows
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.Request
import okio.Buffer
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toJavaDuration

/**
 * Ideas board votes (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A4, §A8.3): [SharedVotes] over a scripted
 * PostgREST ([VoteServer], a fake [HttpTransport] under a real [AuthClient] and [SupabaseRest], answering as
 * `20261107190000_plan_votes.sql` does) and temporary directories for the cache and the outbox, with a test clock and sleep
 * (virtual time, no waiting, no network); and the engine's glue (bindings, pulls, plans before their votes, forgetting) over
 * [FakeBackend]. Ports of iOS `SharedVotesTests` (ClearlistTests/SharedVotesTests.swift), under the same names: the wire body,
 * the outbox's rules, the echo rule, pulls that hold `voted = false` rows, the availability probe and the account lifecycle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedVotesTest {
    @Test
    fun `votes send the RPC with absolute values`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                device.server.put(plan, stop, SAM, voted = true)
                device.votes.refresh(listOf(stop))
                device.server.clearLog()

                device.votes.setVote(true, plan, stop)
                assertEquals(VoteTally(2, true), device.tally(plan, stop), "Shown at once")
                device.votes.settle()
                val sent = assertNotNull(device.server.votes.firstOrNull())
                assertEquals(1, device.server.log.size)
                assertEquals("POST /rest/v1/rpc/clearlist_set_plan_vote", "${sent.method} ${sent.path}")
                assertTrue(sent.query.isEmpty() && sent.prefer == null, "An RPC: no filter, no Prefer header")
                assertEquals(
                    obj("p_list" to lower(stop), "p_item" to lower(plan), "p_voted" to true),
                    body(sent),
                    "Exactly the list, the plan and the value, lowercase: no user id, no timestamps",
                )
                val stored = assertNotNull(device.server.row(plan, device.me))
                assertTrue(stored.bool("voted") == true && device.votes.outbox.isEmpty())
                assertEquals(VoteTally(2, true), device.tally(plan, stop), "The stored row is what's shown")

                // Taking it back is the same row, false; voting again flips it back. One row per plan and member.
                device.votes.setVote(false, plan, stop)
                device.votes.settle()
                assertEquals(obj("p_list" to lower(stop), "p_item" to lower(plan), "p_voted" to false), body(device.server.votes.last()))
                assertEquals(stored.str("id"), device.server.row(plan, device.me)?.str("id"))
                assertEquals(false, device.server.row(plan, device.me)?.bool("voted"))
                assertEquals(VoteTally(1, false), device.tally(plan, stop))
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                assertTrue(device.server.rows.size == 2 && device.server.votes.size == 3)
                assertTrue(device.tally(plan, stop) == VoteTally(2, true) && device.votes.heldRows(stop).size == 2)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a tap and undo offline send nothing`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val held = UUID.randomUUID()
                device.server.put(held, stop, device.me, voted = true)
                device.votes.refresh(listOf(stop))
                device.server.offline = true

                // A tap and its undo before anything is sent: nothing to send.
                device.votes.setVote(true, plan, stop)
                device.votes.setVote(false, plan, stop)
                assertTrue(device.votes.outbox.isEmpty() && device.tally(plan, stop) == VoteTally(0, false))
                // After an attempt failed offline, the undo still cancels the waiting vote.
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                assertEquals(1, device.votes.outbox.size)
                device.votes.setVote(false, plan, stop)
                assertTrue(device.votes.outbox.isEmpty())
                // Taking back a vote the server holds, and making it again.
                device.votes.setVote(false, held, stop)
                assertEquals(listOf(false), device.votes.outbox.map { it.voted })
                assertEquals(VoteTally(0, false), device.tally(held, stop))
                device.votes.setVote(true, held, stop)
                assertTrue(device.votes.outbox.isEmpty() && device.tally(held, stop) == VoteTally(1, true))
                val file = assertNotNull(readJson(device.outboxFile))
                assertEquals(true, (file["ops"] as? JsonArray)?.isEmpty(), "The outbox file is empty too")

                device.server.offline = false
                device.server.clearLog()
                device.votes.flush()
                device.votes.settle()
                assertTrue(device.server.log.isEmpty() && device.server.rows.size == 1, "Nothing was ever sent")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a change while in flight is sent next`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val release = CompletableDeferred<Unit>()
                var holding = false
                device.server.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH && !release.isCompleted) {
                        holding = true
                        release.await()
                    }
                    null
                }
                device.votes.setVote(true, plan, stop)
                runCurrent()
                assertTrue(holding)
                device.votes.setVote(false, plan, stop)
                assertEquals(
                    listOf(true, false),
                    device.votes.outbox.map { it.voted },
                    "The vote in flight stays as sent; the change waits behind it",
                )
                assertEquals(VoteTally(0, false), device.tally(plan, stop), "The latest tap shows")
                // A tap back while the first is still in flight replaces the waiting one, and still goes: the server may hold neither.
                device.votes.setVote(true, plan, stop)
                device.votes.setVote(false, plan, stop)
                assertEquals(listOf(true, false), device.votes.outbox.map { it.voted })

                release.complete(Unit)
                device.votes.settle()
                assertEquals(listOf("${lower(plan)}:true", "${lower(plan)}:false"), votedItems(device.server.votes), "Sent next, in order")
                assertEquals(false, device.server.row(plan, device.me)?.bool("voted"))
                assertTrue(device.votes.outbox.isEmpty() && device.tally(plan, stop) == VoteTally(0, false))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a double tap sends the value once`() =
        runTest {
            // Two taps faster than the screen recomposes both send the opposite of what the button showed: the same value twice.
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val other = UUID.randomUUID()
                // While it waits (offline), the second tap takes the first one's place.
                device.server.offline = true
                device.votes.setVote(true, plan, stop)
                device.votes.setVote(true, plan, stop)
                assertEquals(listOf(true), device.votes.outbox.map { it.voted })
                assertEquals(VoteTally(1, true), device.tally(plan, stop))
                device.votes.settle()
                device.server.offline = false
                device.server.clearLog()
                device.votes.flush()
                device.votes.settle()
                assertEquals(listOf("${lower(plan)}:true"), votedItems(device.server.votes))
                assertTrue(device.votes.outbox.isEmpty())

                // While the first is in flight, the second equals what's being sent: nothing waits behind it.
                val release = CompletableDeferred<Unit>()
                var holding = false
                device.server.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH && !release.isCompleted) {
                        holding = true
                        release.await()
                    }
                    null
                }
                device.server.clearLog()
                device.votes.setVote(true, other, stop)
                runCurrent()
                assertTrue(holding)
                device.votes.setVote(true, other, stop)
                assertEquals(listOf(true), device.votes.outbox.map { it.voted }, "Nothing to add to the vote in flight")
                // A tap back and forth while it's out ends where it started: only the vote in flight.
                device.votes.setVote(false, other, stop)
                device.votes.setVote(true, other, stop)
                assertEquals(listOf(true), device.votes.outbox.map { it.voted })
                assertEquals(VoteTally(1, true), device.tally(other, stop))
                release.complete(Unit)
                device.votes.settle()
                assertEquals(listOf("${lower(other)}:true"), votedItems(device.server.votes), "Sent once")
                assertTrue(device.votes.outbox.isEmpty() && device.server.row(other, device.me)?.bool("voted") == true)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `ops wait for their plan to reach the server`() =
        runTest {
            // The store: an op whose plan isn't on the server is skipped, and the ones after it go.
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val uploading = UUID.randomUUID()
                val there = UUID.randomUUID()
                device.onServer = setOf(there)
                device.server.clearLog()
                device.votes.setVote(true, uploading, stop)
                device.votes.setVote(true, there, stop)
                device.votes.settle()
                assertEquals(
                    listOf("${lower(there)}:true"),
                    votedItems(device.server.votes),
                    "The plan on the server goes; the other waits",
                )
                assertEquals(listOf(uploading), device.votes.outbox.map { it.itemId })
                assertEquals(VoteTally(1, true), device.tally(uploading, stop), "Shown meanwhile")
                device.onServer = setOf(there, uploading)
                device.votes.plansReachedServer(listOf(uploading))
                device.votes.settle()
                assertEquals("${lower(uploading)}:true", votedItems(device.server.votes).last())
                assertTrue(device.votes.outbox.isEmpty())
            } finally {
                device.remove()
            }

            // The engine: a vote on a plan that's still uploading waits for it, then goes right after it.
            val trip = TripVotesDevice(this)
            try {
                val root = trip.trip(ShareRole.OWNER)
                val rome = trip.stop("Rome", root)
                trip.start()
                val colosseum = trip.plan("Colosseum", rome)
                val upload = CompletableDeferred<Unit>()
                trip.backend.upsertGate = upload
                trip.engine.pushItem(colosseum, rome)
                runCurrent()
                assertTrue("upsert-started" in trip.backend.calls, "The plan's upload is under way")
                trip.votes.setVote(true, colosseum.id, rome.id)
                trip.votes.settle()
                assertTrue(trip.server.votes.isEmpty(), "Not before its plan is on the server")
                upload.complete(Unit)
                runCurrent()
                trip.votes.settle()
                val sends = trip.backend.calls.filter { it == "upsert" || it == VOTE_CALL }
                assertEquals(listOf("upsert", VOTE_CALL), sends)
                assertTrue(trip.votes.outbox.isEmpty())
                assertEquals(true, trip.server.row(colosseum.id, trip.me)?.bool("voted"))

                // A plan added offline and voted for: on the next foreground the plan goes up, then the vote.
                trip.backend.offline = true
                val trevi = trip.plan("Trevi", rome)
                trip.engine.pushItem(trevi, rome)
                runCurrent()
                trip.votes.setVote(true, trevi.id, rome.id)
                trip.votes.settle()
                assertEquals(1, trip.server.votes.size)
                assertEquals(listOf(trevi.id), trip.votes.outbox.map { it.itemId })
                trip.backend.offline = false
                trip.backend.calls.clear()
                trip.engine.handleForeground()
                runCurrent()
                trip.votes.settle()
                val replay = trip.backend.calls.filter { it == "upsert" || it == VOTE_CALL }
                assertEquals("upsert", replay.first(), "$replay")
                assertEquals(VOTE_CALL, replay.last(), "$replay")
                assertEquals(1, replay.count { it == VOTE_CALL }, "$replay")
                assertTrue(trip.votes.outbox.isEmpty())
                assertEquals(true, trip.server.row(trevi.id, trip.me)?.bool("voted"))
            } finally {
                trip.remove()
            }
        }

    @Test
    fun `replies and realtime rows follow the echo rule`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                device.votes.refresh(listOf(stop))
                val server = device.server
                server.clearLog()

                // Sam votes, then takes it back; the late, older vote never overwrites the newer row.
                val first = server.put(plan, stop, SAM, voted = true)
                device.change(RealtimePostgresChange.Kind.INSERT, first)
                assertEquals(VoteTally(1, false), device.tally(plan, stop))
                val second = server.put(plan, stop, SAM, voted = false)
                device.change(RealtimePostgresChange.Kind.UPDATE, second)
                assertEquals(VoteTally(0, false), device.tally(plan, stop))
                device.change(RealtimePostgresChange.Kind.UPDATE, first)
                assertEquals(VoteTally(0, false), device.tally(plan, stop), "An older row never overwrites a newer one")
                // The same stamp and values (an echo): nothing, and no pull.
                device.change(RealtimePostgresChange.Kind.UPDATE, second)
                device.votes.settle()
                assertTrue(server.pulls.isEmpty())
                // My other phone's newer row shows: who wrote a row isn't read.
                val other = server.put(plan, stop, device.me, voted = true)
                device.change(RealtimePostgresChange.Kind.INSERT, other)
                assertEquals(VoteTally(1, true), device.tally(plan, stop), "Not dropped as an echo")

                // The same stamp, another value (tied): applied as it came, then pulled once, which settles it.
                val tied = JsonObject(second + ("voted" to JsonPrimitive(true)))
                device.change(RealtimePostgresChange.Kind.UPDATE, tied)
                device.change(RealtimePostgresChange.Kind.UPDATE, tied)
                assertEquals(VoteTally(2, true), device.tally(plan, stop))
                device.votes.settle()
                assertEquals(1, server.pulls.size)
                assertEquals(VoteTally(1, true), device.tally(plan, stop))
                // No stamp (unordered): the same.
                val unstamped = JsonObject(second - "updated_at" + ("voted" to JsonPrimitive(true)))
                device.change(RealtimePostgresChange.Kind.UPDATE, unstamped)
                assertEquals(VoteTally(2, true), device.tally(plan, stop))
                device.votes.settle()
                assertEquals(2, server.pulls.size)
                assertEquals(VoteTally(1, true), device.tally(plan, stop))

                // Undecodable rows are skipped; a list that isn't loaded waits for its pull.
                device.change(
                    RealtimePostgresChange.Kind.INSERT,
                    obj("id" to "nope", "item_id" to lower(plan), "list_id" to lower(stop), "user_id" to VERA, "voted" to true),
                )
                device.change(
                    RealtimePostgresChange.Kind.INSERT,
                    obj("id" to lower(UUID.randomUUID()), "item_id" to lower(plan), "list_id" to lower(stop), "user_id" to VERA),
                )
                assertEquals(VoteTally(1, true), device.tally(plan, stop))
                val elsewhere = UUID.randomUUID()
                device.change(RealtimePostgresChange.Kind.INSERT, server.put(UUID.randomUUID(), elsewhere, VERA, voted = true))
                assertTrue(device.votes.tallies(elsewhere).isEmpty())

                // The RPC's reply goes by the same rule: my other phone's later un-vote arrives first, and the older reply loses.
                server.put(plan, stop, device.me, voted = false)
                device.votes.refresh(listOf(stop))
                var late = false
                server.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH && !late) {
                        late = true
                        val answer = server.respond(sent) // my vote lands…
                        val undone = server.put(plan, stop, device.me, voted = false) // …then my other phone's un-vote
                        device.change(RealtimePostgresChange.Kind.UPDATE, undone)
                        answer
                    } else {
                        null
                    }
                }
                server.clearLog()
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                assertTrue(late)
                assertEquals(false, server.row(plan, device.me)?.bool("voted"))
                assertEquals(VoteTally(0, false), device.tally(plan, stop), "The last commit wins on this phone too")
                assertTrue(server.pulls.isEmpty() && device.votes.outbox.isEmpty(), "An older reply is ignored, not pulled")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `deletes remove the held row by id`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val a = UUID.randomUUID()
                val b = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val other = UUID.randomUUID()
                val sam = device.server.put(plan, a, SAM, voted = true)
                device.server.put(plan, a, VERA, voted = true)
                device.server.put(other, b, SAM, voted = true)
                device.votes.refresh(listOf(a, b))
                assertTrue(device.tally(plan, a).count == 2 && device.tally(other, b).count == 1)
                device.server.clearLog()

                // A clean-up's DELETE carries only the id: the row with that id goes, wherever it's held.
                device.change(RealtimePostgresChange.Kind.DELETE, EMPTY, old = obj("id" to assertNotNull(sam.str("id")).uppercase()))
                assertEquals(VoteTally(1, false), device.tally(plan, a))
                assertEquals(1, device.votes.heldRows(a).size)
                assertEquals(1, device.tally(other, b).count, "Sam's vote in the other list has another id")
                // Another trip's clean-up (an id nobody holds), or no id at all: ignored.
                device.change(RealtimePostgresChange.Kind.DELETE, EMPTY, old = obj("id" to lower(UUID.randomUUID())))
                device.change(RealtimePostgresChange.Kind.DELETE, EMPTY, old = EMPTY)
                device.votes.settle()
                assertTrue(device.votes.heldRows(a).size == 1 && device.votes.heldRows(b).size == 1)
                assertTrue(device.server.log.isEmpty(), "Nothing is pulled")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `pulls page by id over a trip's lists`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val root = UUID.randomUUID()
                val stop = UUID.randomUUID()
                for (n in 0 until 501) device.server.put(UUID.randomUUID(), if (n % 2 == 0) root else stop, SAM, voted = n % 3 != 0)
                device.server.clearLog()
                device.votes.refresh(listOf(stop, root, stop))
                val pulls = device.server.pulls
                assertEquals(2, pulls.size)
                assertTrue(pulls.all { it.path == "/rest/v1/plan_votes" })
                val ids = listOf(lower(root), lower(stop)).sorted().joinToString(",")
                assertEquals(
                    "list_id=in.($ids)&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500",
                    pulls.first().query,
                )
                val last =
                    device.server.rows.keys
                        .sorted()[499]
                assertEquals(
                    "list_id=in.($ids)&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500&id=gt.$last",
                    pulls.last().query,
                )
                assertEquals(251, device.votes.heldRows(root).size, "Every row, voted = false ones too")
                assertEquals(250, device.votes.heldRows(stop).size)
                // One list: eq.
                device.server.clearLog()
                device.votes.refresh(listOf(stop))
                assertEquals(
                    listOf("list_id=eq.${lower(stop)}&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500"),
                    device.server.pulls.map { it.query },
                )
            } finally {
                device.remove()
            }
        }

    @Test
    fun `pulls replace and replay what arrived meanwhile`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val server = device.server
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val gone = UUID.randomUUID()
                val stale = server.put(gone, stop, SAM, voted = true)
                device.votes.refresh(listOf(stop))
                assertEquals(1, device.tally(gone, stop).count)
                server.remove(stale.str("id")) // deleted on the server while this device missed the event
                server.put(plan, stop, VERA, voted = true)
                val samVote = server.put(plan, stop, SAM, voted = true)

                // The pull reads its page, then is held while Vera's un-vote, Sam's row's DELETE and my accepted vote arrive.
                var read = false
                val release = CompletableDeferred<Unit>()
                server.intercept = { sent ->
                    if (sent.method == "GET" && sent.query.startsWith("list_id=") && !read) {
                        val answer = server.respond(sent)
                        read = true
                        release.await()
                        answer
                    } else {
                        null
                    }
                }
                val votes = device.votes
                val pull = backgroundScope.async { votes.refresh(listOf(stop)) }
                runCurrent()
                assertTrue(read)
                device.change(RealtimePostgresChange.Kind.UPDATE, server.put(plan, stop, VERA, voted = false))
                server.remove(samVote.str("id"))
                device.change(RealtimePostgresChange.Kind.DELETE, EMPTY, old = obj("id" to samVote.str("id")))
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                assertEquals(true, server.row(plan, device.me)?.bool("voted"))
                release.complete(Unit)
                pull.await()
                device.votes.settle()

                assertEquals(0, device.tally(gone, stop).count, "The pull replaced what was held")
                assertEquals(VoteTally(1, true), device.tally(plan, stop), "…and what arrived meanwhile was replayed over it")
                assertEquals(
                    setOf(VERA, device.me),
                    device.votes
                        .heldRows(stop)
                        .mapNotNull { it.str("user_id") }
                        .toSet(),
                )
                val cached = assertNotNull(readJson(device.cacheFile(stop))?.get("rows") as? JsonArray)
                assertEquals(2, cached.size, "The cache holds the replayed rows")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `pulls hold unvoted rows so a late older vote is ignored`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val vote = device.server.put(plan, stop, SAM, voted = true)
                device.server.put(plan, stop, SAM, voted = false) // Sam took it back
                device.votes.refresh(listOf(stop))
                val held = device.votes.heldRows(stop)
                assertTrue(held.size == 1 && held.first().bool("voted") == false, "The taken-back row is held, with its stamp")
                assertEquals(VoteTally(0, false), device.tally(plan, stop))
                // Sam's vote's event, delayed, arrives after the pull: its stamp is older than the held row's.
                device.change(RealtimePostgresChange.Kind.INSERT, vote)
                assertEquals(VoteTally(0, false), device.tally(plan, stop), "Ignored")
                val cached = assertNotNull(readJson(device.cacheFile(stop))?.get("rows") as? JsonArray)
                assertEquals(listOf<Boolean?>(false), cached.map { (it as JsonObject).bool("voted") }, "Cached too")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `refusals are dropped silently and pulled`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val server = device.server
                val stop = UUID.randomUUID()
                val plain = UUID.randomUUID()
                val other = UUID.randomUUID()
                val deleted = UUID.randomUUID()
                val elsewhere = UUID.randomUUID()
                val onPlain = UUID.randomUUID()
                val kept = UUID.randomUUID()
                server.plans[lower(deleted)] = VoteServer.Plan(lower(stop), trip = true, deleted = true)
                server.plans[lower(elsewhere)] = VoteServer.Plan(lower(other), trip = true, deleted = false)
                server.plans[lower(onPlain)] = VoteServer.Plan(lower(plain), trip = false, deleted = false)
                device.votes.refresh(listOf(stop, plain))

                // The plan was deleted, isn't the list's, or the list isn't a trip: dropped, the list pulled, no retry.
                for ((item, list, refusal) in listOf(
                    Triple(deleted, stop, "The plan was deleted"),
                    Triple(elsewhere, stop, "No such plan on this list"),
                    Triple(onPlain, plain, "Votes are for trips"),
                )) {
                    server.clearLog()
                    device.votes.setVote(true, item, list)
                    device.votes.settle()
                    assertTrue(server.votes.size == 1 && device.votes.outbox.isEmpty(), refusal)
                    assertTrue(server.pulls.size == 1 && server.pulls(list) == 1, "$refusal: pulled")
                    assertEquals(VoteTally(0, false), device.tally(item, list), "$refusal: back to the server's")
                }
                // Removed from the trip (42501), an invalid vote (22023), an unexpected 409: the same.
                server.memberLists = setOf(lower(stop))
                server.clearLog()
                device.votes.setVote(true, UUID.randomUUID(), other)
                device.votes.settle()
                assertTrue(server.votes.size == 1 && server.pulls(other) == 1 && device.votes.outbox.isEmpty())
                server.memberLists = null
                for (status in listOf(400, 409)) {
                    val refusal = obj("code" to (if (status == 400) "22023" else "23505"), "message" to "Invalid vote")
                    server.intercept = { sent -> if (sent.path == VoteRows.RPC_PATH) server.reply(status, refusal) else null }
                    server.clearLog()
                    device.votes.setVote(true, kept, stop)
                    device.votes.settle()
                    assertTrue(server.votes.size == 1 && server.pulls(stop) == 1 && device.votes.outbox.isEmpty(), "$status")
                }
                server.intercept = null
                assertTrue(device.clock.delays.isEmpty(), "Never retried")

                // A refused vote doesn't hold up the next one.
                server.offline = true
                device.votes.setVote(true, deleted, stop)
                device.votes.setVote(true, kept, stop)
                device.votes.settle()
                server.offline = false
                server.clearLog()
                device.votes.flush()
                device.votes.settle()
                assertEquals(listOf("${lower(deleted)}:true", "${lower(kept)}:true"), votedItems(server.votes))
                assertTrue(device.votes.outbox.isEmpty())
                assertEquals(VoteTally(1, true), device.tally(kept, stop))
                // Taking a vote back always lands, even on a deleted plan.
                server.plans[lower(kept)] = VoteServer.Plan(lower(stop), trip = true, deleted = true)
                device.votes.setVote(false, kept, stop)
                device.votes.settle()
                assertEquals(false, server.row(kept, device.me)?.bool("voted"))
                assertTrue(device.votes.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    @Test
    fun `network errors back off and retry`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val server = device.server
                val failures = ArrayDeque(listOf(0, 408, 425, 429, 500, 503, 502)) // 0: no connection
                server.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH && failures.isNotEmpty()) {
                        val status = failures.removeFirst()
                        if (status == 0) throw IOException("The Internet connection appears to be offline.")
                        server.reply(status, obj("message" to "try later"))
                    } else {
                        null
                    }
                }
                device.clock.retries = true
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                assertEquals(listOf(1.0, 2.0, 4.0, 8.0, 16.0, 30.0, 30.0), device.clock.delays, "Backs off, then every 30 s")
                assertTrue(server.votes.size == 8 && device.votes.outbox.isEmpty())
                assertEquals(true, server.row(plan, device.me)?.bool("voted"), "Landed")
                assertTrue(server.pulls.isEmpty(), "Nothing dropped")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a reply after an account switch is neither applied nor retried`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                device.votes.refresh(listOf(stop))
                device.clock.retries = true
                var switched = false
                device.server.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH && !switched) {
                        switched = true
                        device.auth.startNewAccountGenerationForTesting() // the vote lands; its reply comes back to the next account
                    }
                    null
                }
                device.server.clearLog()
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                repeat(50) { yield() }
                device.votes.settle()
                assertTrue(switched && device.server.votes.size == 1, "Not sent again for the next account")
                assertTrue(device.clock.delays.isEmpty() && device.server.pulls.isEmpty(), "No backoff, no pull: the run stops")
                assertTrue(device.votes.heldRows(stop).isEmpty() && device.votes.outbox.size == 1, "The reply wasn't applied")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `bindings wait for availability and are for trips only`() =
        runTest {
            // The probe is a primary-key lookup that matches nothing; its answers (M9c §A4.1).
            assertEquals("/rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000", VoteRows.PROBE_PATH)
            assertEquals(true, BillWire.availability(200, "[]"))
            assertEquals(false, BillWire.availability(404, """{"code":"PGRST205"}"""))
            assertEquals(false, BillWire.availability(400, """{"code":"42P01"}"""))
            assertNull(BillWire.availability(503, ""))
            // One binding over the trip's lists, the bills' set: lowercase, sorted, once each.
            val a = UUID.randomUUID()
            val b = UUID.randomUUID()
            assertEquals(
                listOf(RealtimePostgresBinding("*", "plan_votes", "list_id=in.(${listOf(lower(a), lower(b)).sorted().joinToString(",")})")),
                CoopChannel.voteBindings(listOf(b, a, b)),
            )
            assertEquals(listOf("list_id=eq.${lower(a)}"), CoopChannel.voteBindings(listOf(a)).map { it.filter })
            assertTrue(CoopChannel.voteBindings(emptyList()).isEmpty())

            // The engine joins it only once the probe says the server has votes, and only on a trip's channel.
            val device = TripVotesDevice(this)
            val plan = UUID.randomUUID()
            var romeId = UUID.randomUUID()
            try {
                device.server.hasVotes = null
                val root = device.trip(ShareRole.OWNER)
                val rome = device.stop("Rome", root)
                romeId = rome.id
                val dinner = device.trip(ShareRole.OWNER, isTrip = false)
                device.start()
                device.engine.subscribe(rome)
                device.engine.subscribe(dinner)
                runCurrent()
                assertNull(device.votes.isAvailable.value)
                assertEquals(false, device.engine.boundBindings(root.id)?.any { it.table == "plan_votes" })
                assertFalse(device.votes.showsVotes(rome.id))
                assertTrue(device.server.pulls.isEmpty())

                device.server.hasVotes = true
                device.votes.probeIfNeeded()
                runCurrent()
                device.votes.settle()
                val bound = assertNotNull(device.engine.boundBindings(root.id))
                assertEquals(CoopChannel.voteBindings(listOf(root.id, rome.id)).first(), bound.last())
                assertEquals(1, bound.count { it.table == "plan_votes" })
                assertEquals(false, device.engine.boundBindings(dinner.id)?.any { it.table == "plan_votes" }, "Plain lists never bind it")
                assertEquals(1, device.server.pulls(rome.id), "The trip's votes were pulled")
                assertEquals(0, device.server.pulls(dinner.id))
                assertTrue(device.votes.showsVotes(rome.id))

                // A row on the trip's channel reaches the votes, keyed by its own list (a stop's).
                device.realtime.channel(CoopChannel.topic(root.id)).onPostgresChange?.invoke(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.INSERT,
                        "plan_votes",
                        device.server.put(plan, rome.id, SAM, voted = true),
                        EMPTY,
                    ),
                )
                runCurrent()
                assertEquals(VoteTally(1, false), device.votes.tally(plan, rome.id))
                device.engine.unsubscribe(rome.id)
                device.engine.unsubscribe(dinner.id)
            } finally {
                device.remove()
            }

            // A server without the migration: no binding, no votes shown, a tap does nothing.
            val old = VoteDevice(this)
            try {
                old.server.hasVotes = false
                old.start()
                assertEquals(false, old.votes.isAvailable.value)
                assertFalse(old.votes.showsVotes(romeId))
                old.votes.setVote(true, plan, romeId)
                assertTrue(old.votes.outbox.isEmpty())
            } finally {
                old.remove()
            }
        }

    @Test
    fun `opening a stop pulls once`() =
        runTest {
            val device = TripVotesDevice(this)
            try {
                val root = device.trip(ShareRole.OWNER)
                val rome = device.stop("Rome", root)
                device.start()
                // The stop's screen holds its trip's channel (the engine pulls the trip's votes) and opens the stop's votes.
                device.engine.subscribe(rome)
                device.votes.open(listOf(rome.id))
                runCurrent()
                device.votes.settle()
                assertEquals(1, device.server.pulls(rome.id), "One pull of the stop: ${device.server.pulls.map { it.query }}")
                assertEquals(1, device.server.pulls(root.id))
                device.engine.unsubscribe(rome.id)

                // The screen opened again with the channel: still one pull of the stop, whichever starts first.
                device.server.clearLog()
                device.votes.open(listOf(rome.id))
                device.engine.subscribe(rome)
                runCurrent()
                device.votes.settle()
                assertEquals(1, device.server.pulls(rome.id), "${device.server.pulls.map { it.query }}")
                device.engine.unsubscribe(rome.id)

                // A screen opened later asks afresh.
                device.server.clearLog()
                device.votes.open(listOf(rome.id))
                device.votes.settle()
                assertEquals(1, device.server.pulls(rome.id))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `forgetting a list drops its votes, cache and ops`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val a = UUID.randomUUID()
                val b = UUID.randomUUID()
                val planA = UUID.randomUUID()
                val planB = UUID.randomUUID()
                device.server.put(planA, a, SAM, voted = true)
                device.server.put(planB, b, SAM, voted = true)
                device.votes.refresh(listOf(a, b))
                device.onServer = emptySet()
                device.votes.setVote(true, planA, a)
                device.votes.setVote(true, planB, b)
                device.votes.settle()
                assertTrue(device.cacheFile(a).isFile && device.cacheFile(b).isFile && device.votes.outbox.size == 2)

                device.votes.forget(listOf(a))
                assertTrue(device.votes.tallies(a).isEmpty() && device.votes.heldRows(a).isEmpty() && !device.cacheFile(a).exists())
                assertEquals(listOf(b), device.votes.outbox.map { it.listId })
                assertEquals(VoteTally(2, true), device.tally(planB, b))
                device.restart()
                assertEquals(listOf(b), device.votes.outbox.map { it.listId }, "Gone from the outbox file too")

                // A send under way as its list is forgotten brings nothing back.
                device.start()
                device.votes.refresh(listOf(b))
                val votes = device.votes
                device.server.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH) votes.forget(listOf(b))
                    null
                }
                device.onServer = null
                device.server.clearLog()
                device.votes.flush()
                device.votes.settle()
                assertTrue(device.server.votes.size == 1 && device.votes.outbox.isEmpty())
                assertTrue(device.votes.heldRows(b).isEmpty() && device.votes.tallies(b).isEmpty() && device.server.pulls.isEmpty())
                // A pull under way as its list is forgotten doesn't put it back.
                device.server.intercept = { sent ->
                    if (sent.method == "GET" && sent.query.startsWith("list_id=")) votes.forget(listOf(a))
                    null
                }
                device.votes.refresh(listOf(a))
                device.votes.settle()
                assertTrue(device.votes.heldRows(a).isEmpty() && device.votes.tallies(a).isEmpty() && !device.cacheFile(a).exists())
            } finally {
                device.remove()
            }
        }

    @Test
    fun `leaving, removal and a stop removed forget their votes`() =
        runTest {
            val device = TripVotesDevice(this)
            try {
                val root = device.trip(ShareRole.EDITOR, owner = TRIP_OWNER)
                val rome = device.stop("Rome", root, order = 0)
                val naples = device.stop("Naples", root, order = 1)
                device.backend.members = listOf(ListShareMember("m1", lower(root.id), device.me, "editor"))
                device.start()
                val plans = mapOf(root.id to UUID.randomUUID(), rome.id to UUID.randomUUID(), naples.id to UUID.randomUUID())
                for ((list, plan) in plans) device.server.put(plan, list, SAM, voted = true)
                device.votes.refresh(listOf(root.id, rome.id, naples.id))
                for ((list, plan) in plans) device.votes.setVote(true, plan, list) // waiting: not plans of this store
                device.votes.settle()
                assertEquals(3, device.votes.outbox.size)
                assertTrue(listOf(root.id, rome.id, naples.id).all { device.cacheFile(it).isFile })

                // The owner moves Rome out of the trip: this member's next tree pull removes it, and its votes go.
                device.backend.remoteLists.remove(rome.id)
                device.engine.reconcileUnit(root.id)
                runCurrent()
                assertNull(device.store.lists[rome.id])
                assertTrue(device.votes.tallies(rome.id).isEmpty() && !device.cacheFile(rome.id).exists())
                assertEquals(
                    setOf(root.id, naples.id),
                    device.votes.outbox
                        .map { it.listId }
                        .toSet(),
                )
                assertEquals(2, device.votes.tally(plans.getValue(naples.id), naples.id).count, "Naples's stay")

                // Removed from the trip (its row is hidden from this account): every list of the tree forgets its votes.
                device.backend.remoteLists.remove(root.id)
                device.engine.reconcileUnit(root.id)
                runCurrent()
                assertEquals(ShareRole.REVOKED, device.store.lists[root.id]?.shareRole)
                assertTrue(listOf(root.id, naples.id).all { device.votes.tallies(it).isEmpty() && !device.cacheFile(it).exists() })
                assertTrue(device.votes.outbox.isEmpty())
            } finally {
                device.remove()
            }

            // Leaving a trip forgets its votes too.
            val leaver = TripVotesDevice(this)
            try {
                val trip = leaver.trip(ShareRole.VIEWER, owner = TRIP_OWNER)
                val stop = leaver.stop("Rome", trip)
                leaver.start()
                val plan = UUID.randomUUID()
                leaver.server.put(plan, stop.id, SAM, voted = true)
                leaver.votes.refresh(listOf(trip.id, stop.id))
                leaver.votes.setVote(true, plan, stop.id)
                assertEquals(VoteTally(2, true), leaver.votes.tally(plan, stop.id), "Viewers vote")
                leaver.engine.leaveList(trip.id)
                runCurrent()
                assertTrue(leaver.votes.tallies(stop.id).isEmpty() && !leaver.cacheFile(stop.id).exists() && leaver.votes.outbox.isEmpty())
            } finally {
                leaver.remove()
            }

            // Stop Sharing (the owner): the old ids are forgotten; the server deleted the votes.
            val owner = TripVotesDevice(this)
            try {
                val mine = owner.trip(ShareRole.OWNER)
                val leg = owner.stop("Rome", mine)
                owner.start()
                val old = listOf(mine.id, leg.id)
                owner.server.put(UUID.randomUUID(), leg.id, SAM, voted = true)
                owner.votes.refresh(old)
                assertEquals(1, owner.votes.tallies(leg.id).size)
                val renamed = owner.engine.stopSharing(mine.id)
                runCurrent()
                assertTrue(renamed != mine.id && owner.store.lists[renamed]?.isSharedRemotely == false)
                assertTrue(old.all { owner.votes.tallies(it).isEmpty() && !owner.cacheFile(it).exists() })
            } finally {
                owner.remove()
            }
        }

    /**
     * Port of iOS `SharedVotesTests.removeDeletedAccountDataIgnoresOtherScope`: another account's deletion (another user, a voter
     * here, the guest scope) leaves this account's outbox, cache, tallies and availability exactly as they were, files byte for
     * byte; this account's own takes them all.
     */
    @Test
    fun `remove deleted account data ignores other scope`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val idea = UUID.randomUUID()
                device.server.put(plan, stop, SAM, voted = true)
                device.votes.refresh(listOf(stop))
                device.server.offline = true
                device.votes.setVote(true, idea, stop)
                device.votes.settle()
                val files = listOf(device.outboxFile, device.cacheFile(stop))
                val bytes = files.map { it.readBytes().toList() }
                val queued = device.votes.outbox
                val tallies = device.votes.tallies(stop)
                assertTrue(
                    queued.size == 1 && tallies[plan] == VoteTally(1, false) && tallies[idea] == VoteTally(1, true),
                    tallies.toString(),
                )

                for (other in listOf(UUID.randomUUID().toString(), SAM, "guest")) {
                    device.votes.removeDeletedAccountData(other)
                    assertEquals(bytes, files.map { it.readBytes().toList() }, other)
                    assertEquals(queued, device.votes.outbox, other)
                    assertEquals(tallies, device.votes.tallies(stop), other)
                    assertEquals(true, device.votes.isAvailable.value, other)
                }

                device.votes.removeDeletedAccountData(device.me)
                assertTrue(files.none { it.exists() }, files.filter { it.exists() }.toString())
                assertTrue(device.votes.outbox.isEmpty() && device.votes.tallies(stop).isEmpty())
                assertNull(device.votes.isAvailable.value)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `sign out clears votes, cache and outbox`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                device.server.put(plan, stop, SAM, voted = true)

                suspend fun populate() {
                    device.votes.probeIfNeeded()
                    device.votes.refresh(listOf(stop))
                    device.server.offline = true
                    device.votes.setVote(true, plan, stop)
                    device.votes.settle()
                    device.server.offline = false
                }
                populate()
                assertTrue(device.cacheFile(stop).isFile && device.outboxFile.isFile && device.votes.isAvailable.value == true)

                // Another account's deletion leaves them; this account's transition removes them.
                device.votes.removeDeletedAccountData("someone-else")
                assertEquals(1, device.votes.outbox.size)
                device.votes.resetForAccountTransition()
                assertTrue(!device.cacheFile(stop).exists() && !device.outboxFile.exists())
                assertTrue(device.votes.outbox.isEmpty() && device.votes.tallies(stop).isEmpty() && device.votes.isAvailable.value == null)

                // The engine's sign-out and account deletion clear them too.
                val engine =
                    SharedListSyncEngine(
                        device.auth,
                        FakeBackend(),
                        InMemoryStore(),
                        InMemoryPreferenceStore(),
                        backgroundScope,
                        votes = device.votes,
                    )
                populate()
                assertTrue(device.outboxFile.isFile)
                engine.resetForAccountTransition()
                assertTrue(!device.cacheFile(stop).exists() && !device.outboxFile.exists() && device.votes.outbox.isEmpty())
                assertTrue(device.votes.tallies(stop).isEmpty() && device.votes.isAvailable.value == null)
                populate()
                device.votes.removeDeletedAccountData(device.me)
                assertTrue(!device.cacheFile(stop).exists() && !device.outboxFile.exists() && device.votes.outbox.isEmpty())
            } finally {
                device.remove()
            }

            // The engine's account deletion (configured, signed in) clears them too.
            val trip = TripVotesDevice(this)
            try {
                val italy = trip.trip(ShareRole.OWNER)
                trip.start()
                val plan = UUID.randomUUID()
                trip.server.put(plan, italy.id, SAM, voted = true)
                trip.votes.refresh(listOf(italy.id))
                trip.votes.setVote(true, plan, italy.id) // waits: not a plan of this store
                // A list the store no longer holds (its copy went on a device restore, say) keeps a cache file and an op too:
                // only the votes' own account deletion takes those, not the engine forgetting the account's lists.
                val gone = UUID.randomUUID()
                trip.server.put(UUID.randomUUID(), gone, SAM, voted = true)
                trip.votes.refresh(listOf(gone))
                assertTrue(trip.cacheFile(italy.id).isFile && trip.cacheFile(gone).isFile && trip.votes.outbox.size == 1)
                trip.engine.removeDeletedAccountData(trip.me)
                assertTrue(!trip.cacheFile(italy.id).exists() && trip.votes.outbox.isEmpty() && trip.votes.tallies(italy.id).isEmpty())
                assertTrue(!trip.cacheFile(gone).exists() && trip.votes.tallies(gone).isEmpty(), "Every list's cache goes with the account")
                assertNull(trip.votes.isAvailable.value, "The next account probes again")
            } finally {
                trip.remove()
            }
        }

    @Test
    fun `outbox round trips and foreign scopes are discarded`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val first = UUID.randomUUID()
                val second = UUID.randomUUID()
                device.server.offline = true
                device.votes.setVote(true, first, stop)
                device.votes.setVote(true, second, stop)
                device.votes.settle()
                val file = assertNotNull(readJson(device.outboxFile))
                assertEquals(1L, BillWire.int64(file["v"]))
                assertEquals(device.me, file.str("scope"))
                val ops = assertNotNull(file["ops"] as? JsonArray).map { it as JsonObject }
                assertEquals(List(2) { setOf("id", "listID", "itemID", "voted") }, ops.map { it.keys })
                assertEquals(listOf(lower(first), lower(second)), ops.map { it.str("itemID") })
                assertTrue(ops.all { it.str("listID") == lower(stop) })
                assertTrue(ops.all { op -> op.str("id")?.let { it == it.lowercase() } == true && op.bool("voted") == true })
                val before = device.votes.outbox
                device.restart()
                assertEquals(before, device.votes.outbox, "Read back as written")

                fun write(json: JsonObject) {
                    device.outboxFile.writeText(json.toString())
                    device.restart()
                }
                write(obj("v" to 1, "scope" to "someone-else", "ops" to JsonArray(ops)))
                assertTrue(device.votes.outbox.isEmpty(), "Another account's outbox is never loaded")
                write(obj("v" to 2, "scope" to device.me, "ops" to JsonArray(ops)))
                assertTrue(device.votes.outbox.isEmpty(), "Nor another version's")
                write(
                    obj(
                        "v" to 1,
                        "scope" to device.me,
                        "ops" to JsonArray(listOf(obj("listID" to lower(stop), "itemID" to lower(first)), obj("itemID" to lower(second)))),
                    ),
                )
                assertEquals(listOf(first), device.votes.outbox.map { it.itemId })
                assertEquals(
                    false,
                    device.votes.outbox
                        .first()
                        .voted,
                    "Missing fields read as their defaults; an op without its ids is skipped",
                )
            } finally {
                device.remove()
            }
        }

    @Test
    fun `offline votes replay in order after a restart`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val a = UUID.randomUUID()
                val b = UUID.randomUUID()
                val c = UUID.randomUUID()
                device.server.put(b, stop, device.me, voted = true)
                device.votes.refresh(listOf(stop))
                device.server.offline = true
                device.votes.setVote(true, c, stop)
                device.votes.setVote(false, b, stop)
                device.votes.setVote(true, a, stop)
                device.votes.settle()
                assertEquals(listOf(c, b, a), device.votes.outbox.map { it.itemId })

                // Launched again, back online: the probe answers, and the votes go in the order they were made.
                device.server.offline = false
                device.restart()
                device.server.clearLog()
                device.start()
                device.votes.settle()
                assertEquals(listOf("${lower(c)}:true", "${lower(b)}:false", "${lower(a)}:true"), votedItems(device.server.votes))
                val file = assertNotNull(readJson(device.outboxFile))
                assertTrue(device.votes.outbox.isEmpty() && (file["ops"] as? JsonArray)?.isEmpty() == true)
                device.votes.refresh(listOf(stop))
                assertTrue(device.tally(a, stop).mine && !device.tally(b, stop).mine && device.tally(c, stop).mine)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `offline cache shows votes before the probe`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                device.server.put(plan, stop, SAM, voted = true)
                device.server.put(plan, stop, VERA, voted = false)
                device.votes.refresh(listOf(stop))
                val json = assertNotNull(readJson(device.cacheFile(stop)))
                assertEquals(1L, BillWire.int64(json["v"]))
                assertEquals(device.me, json.str("scope"))
                assertNotNull(BillWire.int64(json["fetchedAt"]))
                val rows = assertNotNull(json["rows"] as? JsonArray).map { it as JsonObject }
                assertEquals(2, rows.size)
                assertTrue(
                    rows.all { it.keys == setOf("id", "item_id", "list_id", "user_id", "voted", "updated_at") },
                    "The raw server rows, the taken-back one too",
                )

                // Launched again offline: nothing shows until the stop opens; then its cached votes show before the probe answers.
                device.server.offline = true
                device.restart()
                assertTrue(!device.votes.showsVotes(stop) && device.votes.tallies(stop).isEmpty())
                device.votes.open(listOf(stop))
                device.votes.settle()
                assertTrue(device.votes.isAvailable.value == null && device.votes.showsVotes(stop))
                assertEquals(VoteTally(1, false), device.tally(plan, stop))
                // A vote made now shows, and waits for the probe.
                device.votes.setVote(true, plan, stop)
                assertTrue(device.tally(plan, stop) == VoteTally(2, true) && device.votes.outbox.size == 1)
                // Viewers see votes; a personal trip or a revoked one doesn't.
                device.role = ShareRole.VIEWER
                assertTrue(device.votes.showsVotes(stop))
                device.role = null
                assertFalse(device.votes.showsVotes(stop))
                device.role = ShareRole.REVOKED
                assertFalse(device.votes.showsVotes(stop))
                device.role = ShareRole.EDITOR
                assertFalse(device.votes.showsVotes(UUID.randomUUID()), "A list with no cache waits for the probe")

                // Another account's cache is never read.
                device.cacheFile(stop).writeText(JsonObject(json + ("scope" to JsonPrimitive("someone-else"))).toString())
                device.restart()
                device.votes.open(listOf(stop))
                device.votes.settle()
                assertTrue(!device.votes.showsVotes(stop) && device.votes.tallies(stop).isEmpty())

                // A server known to lack votes shows none, cache or not.
                device.cacheFile(stop).writeText(json.toString())
                device.server.offline = false
                device.server.hasVotes = false
                device.restart()
                device.votes.open(listOf(stop))
                device.votes.settle()
                assertTrue(device.votes.isAvailable.value == false && !device.votes.showsVotes(stop))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `tallies feed the ideas order`() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val ideas = listOf("I1", "I2", "I3").mapIndexed { index, name -> ListItem(name = name, sortOrder = index) }
                device.server.put(ideas[2].id, stop, SAM, voted = true)
                device.server.put(ideas[2].id, stop, VERA, voted = true)
                device.server.put(ideas[0].id, stop, SAM, voted = false)
                device.votes.refresh(listOf(stop))
                var items = ideas

                fun order() = TripPlanEdits.ideas(items, emptyList(), device.votes.tallies(stop)).map { it.name }

                assertEquals(listOf("I3", "I1", "I2"), order(), "Most votes first, then sort order")
                assertEquals(
                    listOf("I1", "I2", "I3"),
                    TripPlanEdits.ideas(items, emptyList(), null).map { it.name },
                    "Without votes: sort order",
                )
                device.onServer = emptySet()
                device.votes.setVote(true, ideas[1].id, stop)
                assertEquals(listOf("I3", "I2", "I1"), order(), "My unsent vote counts at once")
                items = items.map { if (it.id == ideas[2].id) it.copy(crossedOutAt = Instant.parse("2026-11-13T10:00:00Z")) else it }
                assertEquals(listOf("I2", "I1", "I3"), order(), "A crossed-out idea weighs nothing")
                assertEquals("2 votes", VoteText.value(device.tally(ideas[2].id, stop)))
                assertEquals("Your vote", VoteText.value(device.tally(ideas[1].id, stop)))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a UI test seed shows votes without the server`() =
        runTest {
            val device = VoteDevice(this)
            try {
                val stop = UUID.randomUUID()
                val idea = UUID.randomUUID()
                val me = UUID.randomUUID().toString()
                device.role = null
                device.votes.seedForUiTests(me, rows = listOf(SeededVote(idea, stop, SAM, true), SeededVote(idea, stop, VERA, true)))
                assertTrue(device.votes.isAvailable.value == true && device.votes.showsVotes(stop))
                assertEquals(VoteTally(2, false), device.tally(idea, stop))
                device.votes.setVote(true, idea, stop)
                device.votes.open(listOf(stop))
                device.votes.flush()
                device.votes.settle()
                assertEquals(VoteTally(3, true), device.tally(idea, stop), "A tap counts at once")
                assertTrue(
                    device.server.log.isEmpty() && !device.outboxFile.exists() && !device.cacheDirectory.exists(),
                    "Nothing is sent or written",
                )
            } finally {
                device.remove()
            }
        }

    // Harness

    /** The test's clock and sleep: a sleep records its seconds and moves the clock; it says go on only while [retries]. */
    internal class VoteClock {
        var now: Instant = Instant.ofEpochSecond(1_794_566_400) // 2026-11-13
        val delays = mutableListOf<Double>()
        var retries = false
    }

    /** One device: a signed-in [AuthClient] over the server, and a [SharedVotes] on temporary files (iOS `VoteDevice`, :149-207). */
    internal class VoteDevice(
        private val test: TestScope,
        val server: VoteServer = VoteServer(UUID.randomUUID().toString()),
        val directory: File = createTempDirectory("votes").toFile(),
    ) {
        private val config = SupabaseConfig("https://example.invalid", "anon")
        val auth =
            AuthClient(
                config,
                server,
                InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, server.userId)),
                test.backgroundScope,
            )
        val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
        val clock = VoteClock()

        /** The account's role on every list (null: a personal trip). */
        var role: ShareRole? = ShareRole.EDITOR

        /** The plans the engine would say are on the server (null: every plan). */
        var onServer: Set<UUID>? = null
        val outboxFile = File(directory, VoteOutbox.FILE_NAME)
        val cacheDirectory = File(directory, "cache")
        var votes: SharedVotes = makeVotes()
            private set

        val me: String get() = server.userId

        fun cacheFile(listId: UUID) = File(cacheDirectory, "${lower(listId)}.json")

        /** A fresh store on the same files: the app launched again. */
        fun makeVotes(
            sleep: suspend (Duration) -> Boolean = { wait: Duration ->
                clock.delays += wait.toDouble(DurationUnit.SECONDS)
                clock.now = clock.now.plus(wait.toJavaDuration())
                clock.retries
            },
        ): SharedVotes =
            SharedVotes(
                auth,
                rest,
                test.backgroundScope,
                VoteOutbox(outboxFile),
                VoteCache(cacheDirectory),
                sleep = sleep,
                now = { clock.now },
            ).also { store ->
                store.listRole = { role }
                store.isItemOnServer = { id -> onServer?.contains(id) ?: true }
            }

        fun restart() {
            votes = makeVotes()
        }

        suspend fun start() {
            votes.probeIfNeeded()
            votes.settle()
        }

        fun change(
            kind: RealtimePostgresChange.Kind,
            record: JsonObject,
            old: JsonObject = EMPTY,
        ) = votes.apply(RealtimePostgresChange(kind, "plan_votes", record, old))

        fun tally(
            item: UUID,
            list: UUID,
        ): VoteTally = votes.tally(item, list)

        fun remove() {
            directory.deleteRecursively()
        }
    }

    /**
     * One signed-in device whose engine syncs trips ([FakeBackend], the tree's server) and their votes ([VoteServer], through
     * [SharedVotes]; iOS `TripVotesDevice`, :253-350). Its plans' uploads go through the backend, which can hold them
     * ([FakeBackend.upsertGate]); every vote the server receives is logged in the backend's calls too ([VOTE_CALL]), so a test
     * reads the order of plans and votes.
     */
    private class TripVotesDevice(
        private val test: TestScope,
    ) {
        val me: String = UUID.randomUUID().toString()
        val server = VoteServer(me)
        val backend = FakeBackend().apply { members = listOf(ListShareMember("m-me", "list", me, "owner")) }
        val store = InMemoryStore()
        val directory: File = createTempDirectory("trip-votes").toFile()
        private val config = SupabaseConfig("https://example.invalid", "anon")
        val auth =
            AuthClient(config, server, InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, me)), test.backgroundScope)
        private val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
        val votes =
            SharedVotes(
                auth,
                rest,
                test.backgroundScope,
                VoteOutbox(File(directory, VoteOutbox.FILE_NAME)),
                VoteCache(File(directory, VoteCache.DIRECTORY_NAME)),
            )
        val realtime =
            RealtimeClient(
                test.backgroundScope,
                RealtimeSocketFactory {
                    _,
                    _,
                    _,
                    ->
                    RecordingRealtimeSocket()
                },
                "https://example.invalid",
                "anon",
            ) {
                "token"
            }
        val engine =
            SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), test.backgroundScope, realtime = realtime, votes = votes)

        init {
            server.onVote = { backend.calls += VOTE_CALL }
        }

        fun cacheFile(listId: UUID) = File(File(directory, VoteCache.DIRECTORY_NAME), "${lower(listId)}.json")

        /** Votes are available; the engine is configured with what's in the store, offline (nothing is pulled); then the logs are cleared. */
        suspend fun start() {
            votes.probeIfNeeded()
            backend.offline = true
            server.offline = true
            engine.configure()
            test.runCurrent()
            votes.settle()
            backend.offline = false
            server.offline = false
            backend.calls.clear()
            server.clearLog()
        }

        /** A shared trip (or, `isTrip = false`, a plain shared list) on this device, and its row on the server. */
        fun trip(
            role: ShareRole,
            owner: String = me,
            isTrip: Boolean = true,
        ): ClearList {
            val list =
                ClearList(
                    name = if (isTrip) "Italy" else "Dinner",
                    layout = if (isTrip) TripLayout.ITINERARY else null,
                    backupAccountScope = me,
                    isSharedRemotely = true,
                    sharedAccountScope = me,
                    shareRole = role,
                    shareOwnerId = owner,
                )
            store.lists[list.id] = list
            backend.remoteLists[list.id] =
                if (isTrip) {
                    treeRow(list.id, null, null, name = list.name)
                } else {
                    RemoteList(lower(list.id), owner, "Dinner", "🍽️", "general", "#FF9500", updatedAt = "2026-11-12T10:00:00+00:00")
                }
            return list
        }

        /** A stop of [parent], filed under it with its sharing, and its row on the server. */
        fun stop(
            name: String,
            parent: ClearList,
            order: Int = 0,
        ): ClearList {
            val list =
                TripTreeEdits.inheritSharing(
                    ClearList(
                        name = name,
                        layout = TripLayout.ITINERARY,
                        parentListId = parent.id,
                        rootListId = parent.treeRootId,
                        sortOrderInParent = order,
                    ).filedUnderTrip(),
                    parent,
                )
            store.lists[list.id] = list
            backend.remoteLists[list.id] = treeRow(list.id, parent.id, parent.treeRootId, name = name)
            return list
        }

        /** A plan made on this device (not on the server until the engine uploads it). */
        fun plan(
            name: String,
            list: ClearList,
        ): ListItem {
            val item = ListItem(name = name)
            store.items[item.id] = list.id to item
            return item
        }

        fun remove() {
            directory.deleteRecursively()
        }
    }

    /**
     * PostgREST as the votes store meets it, in memory (iOS `VoteServer`, SharedVotesTests.swift:24-147): `plan_votes` rows with
     * the server's `clock_timestamp()` stamps, the availability probe, keyset pulls, and `clearlist_set_plan_vote` with its checks
     * in the migration's order (a member of the list, a plan of the list, a vote needs a live plan of a trip; taking one back
     * always works).
     */
    internal class VoteServer(
        val userId: String,
    ) : HttpTransport {
        data class Sent(
            val method: String,
            val path: String,
            val query: String,
            val prefer: String?,
            val body: JsonElement?,
            val authorization: String? = null,
        )

        /** A plan the RPC knows: its list, whether that list is a trip node, whether the plan is a tombstone. */
        data class Plan(
            val list: String,
            val trip: Boolean,
            val deleted: Boolean,
        )

        /** The probe's answer: true has the table, false is a server without the migration, null is a 503. */
        var hasVotes: Boolean? = true
        var offline = false

        /** Answers a request before the server does (null: the server answers, [respond]). */
        var intercept: (suspend (Sent) -> HttpResponse?)? = null

        /** Called for every vote the server receives (the engine tests' order). */
        var onVote: (() -> Unit)? = null

        /** Lists the caller is a member of (null: every list). */
        var memberLists: Set<String>? = null

        /** Plans the RPC knows, by lowercase id. A plan not here is a live plan of the trip list it's named with. */
        val plans = HashMap<String, Plan>()
        private val stored = LinkedHashMap<String, JsonObject>()

        /** Rows by id. */
        val rows: Map<String, JsonObject> get() = stored
        val log = mutableListOf<Sent>()
        private var tick = 0

        val votes: List<Sent> get() = log.filter { it.path == VoteRows.RPC_PATH }
        val pulls: List<Sent> get() = log.filter { it.method == "GET" && it.query.startsWith("list_id=") }

        fun pulls(list: UUID): Int = pulls.count { lower(list) in it.query }

        fun clearLog() = log.clear()

        /** The next server stamp (`updated_at`, microseconds), later than every one before it. */
        fun stamp(): String {
            tick += 1
            return String.format(Locale.ROOT, "2026-11-13T%02d:%02d:%02d.123456+00:00", 7 + tick / 3600, tick / 60 % 60, tick % 60)
        }

        fun row(
            item: UUID,
            user: String,
        ): JsonObject? = stored.values.firstOrNull { it.str("item_id") == lower(item) && it.str("user_id") == user.lowercase() }

        /** A member's vote as their RPC would store it (stamped, not logged): the same row for the same plan and member. */
        fun put(
            item: UUID,
            list: UUID,
            user: String,
            voted: Boolean,
        ): JsonObject {
            val row =
                (
                    row(item, user)
                        ?: obj(
                            "id" to lower(UUID.randomUUID()),
                            "item_id" to lower(item),
                            "list_id" to lower(list),
                            "user_id" to user.lowercase(),
                        )
                ).toMutableMap()
            row["voted"] = JsonPrimitive(voted)
            row["updated_at"] = JsonPrimitive(stamp())
            val stamped = JsonObject(row)
            stored[stamped.str("id").orEmpty()] = stamped
            return stamped
        }

        /** A clean-up's delete (a member left, a list left its trip). */
        fun remove(id: String?) {
            stored.remove(id.orEmpty())
        }

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val text = request.body?.let { body -> Buffer().also { body.writeTo(it) }.readUtf8() }.orEmpty()
            val body = text.takeIf { it.isNotEmpty() }?.let(Json::parseToJsonElement)
            val sent =
                Sent(
                    request.method,
                    request.url.encodedPath,
                    request.url.query.orEmpty(),
                    request.header("Prefer"),
                    body,
                    request.header("Authorization"),
                )
            log += sent
            if (sent.path == VoteRows.RPC_PATH) onVote?.invoke()
            if (offline) throw IOException("The Internet connection appears to be offline.")
            intercept?.invoke(sent)?.let { return it }
            return respond(sent)
        }

        /** What the server answers (and does), without logging: an intercept that lets the request land calls it. */
        fun respond(sent: Sent): HttpResponse {
            val params = LinkedHashMap<String, String>()
            for (part in sent.query.split('&').filter { it.isNotEmpty() }) {
                val pair = part.split('=', limit = 2)
                params.putIfAbsent(pair[0], pair.getOrElse(1) { "" })
            }
            return when {
                sent.method == "GET" && sent.path == "/rest/v1/plan_votes" -> get(params)
                sent.method == "POST" && sent.path == VoteRows.RPC_PATH -> vote(sent.body as? JsonObject ?: EMPTY)
                else -> reply(404, obj("code" to "PGRST202", "message" to "Not found"))
            }
        }

        private fun get(params: Map<String, String>): HttpResponse {
            when (hasVotes) {
                true -> Unit
                false -> return reply(404, obj("code" to "PGRST205", "message" to "Could not find the table 'public.plan_votes'"))
                null -> return reply(503, obj("message" to "unavailable"))
            }
            if (params["select"] == "id" && params["id"] == "eq.$NIL_ID") return reply(200, JsonArray(emptyList()))
            val filter = params["list_id"].orEmpty()
            val lists =
                if (filter.startsWith("eq.")) {
                    setOf(filter.drop(3))
                } else {
                    filter
                        .drop(4)
                        .dropLast(1)
                        .split(',')
                        .toSet()
                }
            var matching = stored.values.filter { it.str("list_id") in lists }.sortedBy { it.str("id").orEmpty() }
            params["id"]?.takeIf { it.startsWith("gt.") }?.let { after ->
                matching =
                    matching.filter { it.str("id").orEmpty() > after.drop(3) }
            }
            return reply(200, JsonArray(matching.take(params["limit"]?.toIntOrNull() ?: matching.size)))
        }

        /** `clearlist_set_plan_vote`: refuses a non-member before it reads the plan; returns the stored row. */
        private fun vote(body: JsonObject): HttpResponse {
            val list = body.str("p_list")
            if (list == null || memberLists?.contains(list) == false) {
                return reply(403, obj("code" to "42501", "message" to "Not a member of this list"))
            }
            val item = body.str("p_item")
            val voted = body.bool("p_voted")
            if (item == null || voted == null) return reply(400, obj("code" to "22023", "message" to "Invalid vote"))
            val plan = plans[item] ?: Plan(list, trip = true, deleted = false)
            if (plan.list != list) return reply(400, obj("code" to "P0002", "message" to "No such plan on this list"))
            if (voted && !plan.trip) return reply(400, obj("code" to "23514", "message" to "Votes are for trips"))
            if (voted && plan.deleted) return reply(400, obj("code" to "23514", "message" to "The plan was deleted"))
            val itemId = Ids.parse(item)
            val listId = Ids.parse(list)
            if (itemId == null ||
                listId == null
            ) {
                return reply(400, obj("code" to "22P02", "message" to "invalid input syntax for type uuid"))
            }
            return reply(200, put(itemId, listId, userId, voted))
        }

        fun reply(
            status: Int,
            json: JsonElement,
        ) = HttpResponse(status, json.toString())
    }

    internal companion object {
        /** Sam and Vera, other members of the trip, and the trip's owner (when it isn't this account). */
        const val SAM = "00000000-0000-4000-8000-00000000005a"
        const val VERA = "00000000-0000-4000-8000-0000000000e1"
        const val TRIP_OWNER = "00000000-0000-4000-8000-0000000000aa"

        /** The id the availability probe looks up: none has it. */
        const val NIL_ID = "00000000-0000-0000-0000-000000000000"

        /** A vote's place among the backend's calls ([TripVotesDevice]). */
        const val VOTE_CALL = "vote"

        val EMPTY = JsonObject(emptyMap())

        fun lower(id: UUID): String = id.toString()

        fun body(request: VoteServer.Sent): JsonObject = request.body as? JsonObject ?: EMPTY

        fun votedItems(requests: List<VoteServer.Sent>): List<String> =
            requests.map { "${body(it).str("p_item") ?: "?"}:${body(it).bool("p_voted") ?: false}" }

        /** A JSON object from Kotlin values, as iOS's dictionary literals. */
        fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (key, value) -> key to element(value) })

        fun element(value: Any?): JsonElement =
            when (value) {
                null -> JsonNull
                is JsonElement -> value
                is String -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> error("not JSON: $value")
            }

        fun Map<String, JsonElement>.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        fun Map<String, JsonElement>.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    }
}
