package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.BillServer
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.UNIT
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.lower
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.str
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.stubReply
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.summary
import com.mwbm.clearlist.core.data.SharedVotesTest.VoteDevice
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.VoteRows
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.DurationUnit

/**
 * The shared stores' outbox runner and files, as iOS's `SharedOutboxTests` (ClearlistTests/SharedOutboxTests.swift) and the
 * pull's paging (`SharedBillsTests`) pin them: what a fresh store reads back, the back-off after each kind of answer, a 401's one
 * refresh, `suspend`, an account transition under a send, and a pull that makes no progress. Under iOS's names; the bills run on
 * [SharedBillsTest]'s device and server, the votes on [SharedVotesTest]'s. A reply held under way is a [Gate]; a retry waiting out
 * its back-off is a [ParkedSleep].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedOutboxPortTest {
    /** Holds requests until the test lets them go (a reply under way). */
    private class Gate {
        private val held = mutableListOf<CompletableDeferred<Unit>>()
        val isHolding: Boolean get() = held.isNotEmpty()

        suspend fun hold() {
            val waiting = CompletableDeferred<Unit>()
            held += waiting
            waiting.await()
        }

        fun release() {
            val waiting = held.toList()
            held.clear()
            waiting.forEach { it.complete(Unit) }
        }

        suspend fun untilHolding() {
            repeat(10_000) {
                if (isHolding) return
                yield()
            }
        }
    }

    /** A store's sleep that waits until it's woken (go on) or its job is cancelled (stop), recording its seconds. */
    private class ParkedSleep {
        val delays = mutableListOf<Double>()
        private val parked = mutableListOf<CompletableDeferred<Boolean>>()
        val waiting: Int get() = parked.size

        suspend fun sleep(wait: Duration): Boolean {
            delays += wait.toDouble(DurationUnit.SECONDS)
            val reply = CompletableDeferred<Boolean>()
            parked += reply
            try {
                return reply.await()
            } finally {
                parked -= reply
            }
        }

        fun wakeAll() {
            parked.toList().forEach { it.complete(true) }
        }

        suspend fun untilParked() {
            repeat(10_000) {
                if (parked.isNotEmpty()) return
                yield()
            }
        }
    }

    private suspend fun yields(times: Int) = repeat(times) { yield() }

    private fun file(
        text: String,
        to: File,
    ) {
        to.parentFile.mkdirs()
        to.writeText(text)
    }

    private suspend fun BillDevice.draftBill(list: UUID = UUID.randomUUID()) {
        val draft =
            BillDraft(
                currency = "GBP",
                source = BillSource.MANUAL,
                lines = listOf(BillDraft.Line(name = "Dal", quantity = 1, totalMinor = 895)),
            )
        bills.create(draft, list, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
    }

    /** The token endpoint's reply: a fresh session for [user]. */
    private fun refreshed(
        user: String,
        token: String,
    ) = stubReply(
        200,
        obj(
            "access_token" to token,
            "refresh_token" to "refresh-$token",
            "expires_in" to 3600,
            "token_type" to "bearer",
            "user" to obj("id" to user),
        ),
    )

    // Files

    @Test
    fun theGuestScopeWritesNothingAndReadsOnlyABillsCache() =
        runTest {
            val device = BillDevice(this, BillServer(ClearList.GUEST_SCOPE))
            val votes = VoteDevice(this, SharedVotesTest.VoteServer(ClearList.GUEST_SCOPE))
            try {
                val list = UUID.randomUUID()
                val bill = UUID.randomUUID()
                val declined = UUID.randomUUID()
                val op =
                    """{"id":"${lower(
                        UUID.randomUUID(),
                    )}","kind":"notify","table":"bills","rowID":"${lower(
                        bill,
                    )}","listID":"${lower(list)}","billID":"${lower(bill)}","body":{},"attempts":0}"""
                val dismissed = File(device.directory, BillDismissed.FILE_NAME)
                val cacheFile = File(device.cacheDirectory, "${lower(list)}.json")
                val row =
                    """{"id":"${lower(
                        bill,
                    )}","list_id":"${lower(
                        list,
                    )}","merchant":"Dishoom","currency":"GBP","status":"open","mode":"one_paid","source":"manual","created_by":"guest","updated_at":"2026-11-12T10:00:01.123456+00:00","deleted_at":null}"""
                file("""{"v":1,"scope":"guest","ops":[$op]}""", device.outboxFile)
                file("""{"v":1,"scope":"guest","ids":["${lower(declined)}"]}""", dismissed)
                file("""{"v":1,"scope":"guest","fetchedAt":1794480000,"rows":{"bills":[$row]}}""", cacheFile)
                device.restart()
                assertTrue(
                    device.bills.outbox.isEmpty() &&
                        device.bills.dismissedDeclined.value
                            .isEmpty(),
                )
                device.start()
                assertEquals(true, device.bills.isAvailable.value)
                device.server.offline = true
                device.bills.open(list)
                device.bills.settle()
                assertEquals("Dishoom", device.bills.billNow(bill)?.merchant, "Read: the cache's reader has no guest rule")

                for (path in listOf(device.outboxFile, dismissed)) path.delete()
                device.cacheDirectory.deleteRecursively()
                device.bills.dismissDeclined(listOf(declined))
                device.draftBill(list)
                device.bills.settle()
                assertTrue(device.bills.outbox.isNotEmpty() && device.bills.dismissedDeclined.value == setOf(declined))
                device.server.offline = false
                device.bills.refresh(listOf(list))
                assertTrue(device.bills.hasPulled(list))
                assertTrue(
                    !device.outboxFile.exists() && !dismissed.exists() && !device.cacheDirectory.exists(),
                    "Nothing written for a guest",
                )

                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val vote = """{"id":"${lower(UUID.randomUUID())}","listID":"${lower(stop)}","itemID":"${lower(plan)}","voted":true}"""
                val voteRow =
                    """{"id":"${lower(
                        UUID.randomUUID(),
                    )}","item_id":"${lower(
                        plan,
                    )}","list_id":"${lower(stop)}","user_id":"$SAM","voted":true,"updated_at":"2026-11-13T07:00:01.123456+00:00"}"""
                file("""{"v":1,"scope":"guest","ops":[$vote]}""", votes.outboxFile)
                file("""{"v":1,"scope":"guest","fetchedAt":1794480000,"rows":[$voteRow]}""", votes.cacheFile(stop))
                votes.server.offline = true
                votes.restart()
                votes.votes.open(listOf(stop))
                votes.votes.settle()
                assertTrue(votes.votes.outbox.isEmpty() && votes.votes.tallies(stop).isEmpty(), "Neither is read for a guest")
                votes.outboxFile.delete()
                votes.cacheDirectory.deleteRecursively()
                votes.server.offline = false
                votes.start()
                assertEquals(true, votes.votes.isAvailable.value)
                votes.server.offline = true
                votes.votes.setVote(true, plan, stop)
                votes.votes.settle()
                assertEquals(1, votes.votes.outbox.size)
                votes.server.offline = false
                votes.server.put(plan, stop, SAM, true)
                votes.votes.refresh(listOf(stop))
                assertTrue(votes.votes.heldRows(stop).isNotEmpty(), "Pulled")
                assertTrue(!votes.outboxFile.exists() && !votes.cacheDirectory.exists(), "Nothing written for a guest")
            } finally {
                device.remove()
                votes.remove()
            }
        }

    @Test
    fun aBillOutboxsOtherOpsReadBackAndAnUnreadableOneIsSkipped() =
        runTest {
            val device = BillDevice(this)
            try {
                val list = UUID.randomUUID()
                val settlement = lower(UUID.randomUUID())
                val group = lower(UUID.randomUUID())
                val l = lower(list)

                fun op(
                    kind: String,
                    table: String,
                    row: String,
                    body: String,
                    attempts: String,
                    extra: String = "",
                ) = """{"id":"${lower(UUID.randomUUID())}","kind":"$kind","table":"$table","rowID":"$row","listID":"$l",""" +
                    """"billID":null,"body":$body,"attempts":$attempts$extra}"""
                val ops =
                    listOf(
                        op("answer", "bill_settlements", settlement, """{"settlementID":"$settlement","confirm":true}""", "\"3\""),
                        op("teleport", "bills", settlement, "{}", "0"),
                        op("patch", "bill_settlements", group, """{"deleted_at":null}""", "0", ""","byGroup":true"""),
                        op("patch", "bills", settlement, "\"not a row\"", "0"),
                    )
                val text = """{"v":1,"scope":"${device.me}","ops":[${ops.joinToString(",")}]}"""
                file(text, device.outboxFile)
                device.restart()
                val outbox = device.bills.outbox
                assertEquals(
                    listOf("answer bill_settlements $settlement", "patch bill_settlements $group"),
                    outbox.map { "${it.kind.raw} ${it.table} ${it.rowId}" },
                )
                assertEquals(listOf(3, 0), outbox.map { it.attempts })
                assertEquals(listOf(false, true), outbox.map { it.byGroup })
                assertTrue(outbox.all { it.billId == null })
                assertEquals(obj("settlementID" to settlement, "confirm" to true), outbox[0].body)
                assertEquals(JsonNull, outbox[1].objectBody["deleted_at"])
            } finally {
                device.remove()
            }
        }

    // Back-off

    @Test
    fun billNetworkErrorsBackOffAndASuccessStartsAgainAtOneSecond() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val server = device.server
                val failures = ArrayDeque(listOf(0, 408, 425, 429, 500, 503, 502)) // 0: no connection
                server.intercept = { sent ->
                    if (sent.path != "/rest/v1/bill_claims" || failures.isEmpty()) {
                        null
                    } else {
                        val status = failures.removeFirst()
                        if (status == 0) throw IOException("The Internet connection appears to be offline.")
                        stubReply(status, obj("message" to "try later"))
                    }
                }
                device.clock.retries = true
                server.clearLog()
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                // A retry isn't one of the launched jobs `settle` waits for: wait for the outbox.
                repeat(2_000) {
                    if (device.bills.outbox.isNotEmpty()) {
                        yield()
                        device.bills.settle()
                    }
                }
                assertEquals(listOf(1.0, 2.0, 4.0, 8.0, 16.0, 30.0, 30.0), device.clock.delays, "Backs off, then every 30 s")
                assertEquals(List(8) { "POST bill_claims" }, summary(server.writes))
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(
                    UNIT,
                    server.row("bill_claims", "${lower(bill.lines[0].id)}:${lower(me)}")?.let {
                        (it["parts"] as JsonPrimitive).content.toLong()
                    },
                    "Landed",
                )

                // Accepted: the next trouble starts again at a second.
                device.clock.retries = false
                server.offline = true
                device.bills.setClaim(0, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                assertTrue(device.clock.delays.size == 8 && device.clock.delays.last() == 1.0)
            } finally {
                device.remove()
            }
        }

    @Test
    fun voteSuccessStartsTheBackoffAgainAtOneSecond() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                device.server.offline = true
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                device.votes.setVote(true, UUID.randomUUID(), stop)
                device.votes.settle()
                assertEquals(listOf(1.0, 2.0), device.clock.delays)
                device.server.offline = false
                device.votes.flush()
                device.votes.settle()
                assertTrue(device.votes.outbox.isEmpty())
                device.server.offline = true
                device.votes.setVote(false, plan, stop)
                device.votes.settle()
                assertEquals(listOf(1.0, 2.0, 1.0), device.clock.delays)
            } finally {
                device.remove()
            }
        }

    @Test
    fun anAccountTransitionStartsTheBackoffAgainAtOneSecond() =
        runTest {
            val device = BillDevice(this)
            val votes = VoteDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                device.server.offline = true
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                device.bills.flush()
                device.bills.flush()
                assertEquals(listOf(1.0, 2.0, 4.0), device.clock.delays)
                device.bills.resetForAccountTransition()
                device.server.offline = false
                device.start()
                assertTrue(device.bills.isAvailable.value == true && device.bills.outbox.isEmpty())
                device.server.offline = true
                device.draftBill()
                device.bills.settle()
                assertEquals(listOf(1.0, 2.0, 4.0, 1.0), device.clock.delays, "The next account's first trouble waits a second")

                votes.start()
                val stop = UUID.randomUUID()
                votes.server.offline = true
                votes.votes.setVote(true, UUID.randomUUID(), stop)
                votes.votes.settle()
                votes.votes.flush()
                votes.votes.flush()
                assertEquals(listOf(1.0, 2.0, 4.0), votes.clock.delays)
                votes.votes.resetForAccountTransition()
                votes.server.offline = false
                votes.start()
                assertTrue(votes.votes.isAvailable.value == true && votes.votes.outbox.isEmpty())
                votes.server.offline = true
                votes.votes.setVote(true, UUID.randomUUID(), stop)
                votes.votes.settle()
                assertEquals(listOf(1.0, 2.0, 4.0, 1.0), votes.clock.delays, "The next account's first trouble waits a second")
            } finally {
                device.remove()
                votes.remove()
            }
        }

    @Test
    fun aRefusalStartsTheBackoffAgainAtOneSecond() =
        runTest {
            val device = BillDevice(this)
            val votes = VoteDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val server = device.server
                server.offline = true
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                device.bills.flush()
                device.bills.flush()
                assertEquals(listOf(1.0, 2.0, 4.0), device.clock.delays)
                server.offline = false
                server.intercept = { sent ->
                    if (sent.path == "/rest/v1/bill_claims") {
                        stubReply(
                            403,
                            obj("code" to "42501", "message" to "new row violates row-level security policy for table \"bill_claims\""),
                        )
                    } else {
                        null
                    }
                }
                device.bills.flush()
                device.bills.settle()
                assertTrue(
                    device.bills.outbox.isEmpty() && device.bills.lastError.value != null && device.clock.delays == listOf(1.0, 2.0, 4.0),
                    "Refused: dropped, explained",
                )
                server.intercept = null
                server.offline = true
                device.bills.setClaim(UNIT, bill.lines[1].id, me, bill.id)
                device.bills.settle()
                assertEquals(listOf(1.0, 2.0, 4.0, 1.0), device.clock.delays, "The next trouble waits a second")

                votes.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                votes.server.offline = true
                votes.votes.setVote(true, plan, stop)
                votes.votes.settle()
                votes.votes.flush()
                votes.votes.flush()
                assertEquals(listOf(1.0, 2.0, 4.0), votes.clock.delays)
                votes.server.offline = false
                val voteServer = votes.server
                voteServer.intercept = { sent ->
                    if (sent.path == VoteRows.RPC_PATH) {
                        voteServer.reply(403, obj("code" to "42501", "message" to "Only members can vote"))
                    } else {
                        null
                    }
                }
                votes.votes.flush()
                votes.votes.settle()
                assertTrue(votes.votes.outbox.isEmpty() && votes.clock.delays == listOf(1.0, 2.0, 4.0), "Refused: dropped")
                voteServer.intercept = null
                voteServer.offline = true
                votes.votes.setVote(true, plan, stop)
                votes.votes.settle()
                assertEquals(listOf(1.0, 2.0, 4.0, 1.0), votes.clock.delays, "The next trouble waits a second")
            } finally {
                device.remove()
                votes.remove()
            }
        }

    // A 401 refreshes the session once and sends again

    @Test
    fun aBill401RefreshesTheSessionOnceAndSendsAgain() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val server = device.server
                val user = device.me
                var claims = ArrayDeque<Int>() // the claim endpoint's replies before the server's
                var refreshes = ArrayDeque<Int>() // the token endpoint's: 200 is a fresh session
                var issued = 0
                val bearers = mutableListOf<String>()
                server.intercept = { sent ->
                    when (sent.path) {
                        "/auth/v1/token" -> {
                            val status = refreshes.removeFirstOrNull() ?: 500
                            if (status != 200) {
                                stubReply(status, obj("error" to "unavailable"))
                            } else {
                                issued += 1
                                refreshed(user, "token-$issued")
                            }
                        }
                        "/rest/v1/bill_claims" -> {
                            bearers += sent.authorization.orEmpty()
                            claims.removeFirstOrNull()?.let { stubReply(it, obj("message" to "JWT expired")) }
                        }
                        else -> null
                    }
                }

                // The refresh fails: nothing is sent again; network trouble, so it backs off and the op waits.
                claims = ArrayDeque(listOf(401))
                refreshes = ArrayDeque(listOf(500))
                server.clearLog()
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                assertEquals(listOf("POST bill_claims", "POST /auth/v1/token"), summary(server.writes))
                val refresh = server.writes.last()
                assertEquals("grant_type=refresh_token", refresh.query)
                assertEquals(obj("refresh_token" to "refresh"), refresh.body)
                assertTrue(device.bills.outbox.size == 1 && device.clock.delays == listOf(1.0) && device.bills.lastError.value == null)

                // Refreshed, and refused again: sent twice, once refreshed; still waiting, backing off further.
                claims = ArrayDeque(listOf(401, 401))
                refreshes = ArrayDeque(listOf(200))
                server.clearLog()
                bearers.clear()
                device.bills.flush()
                device.bills.settle()
                assertEquals(listOf("POST bill_claims", "POST /auth/v1/token", "POST bill_claims"), summary(server.writes))
                assertEquals(listOf("Bearer token", "Bearer token-1"), bearers)
                assertTrue(device.bills.outbox.size == 1 && device.clock.delays == listOf(1.0, 2.0))

                // Refreshed and sent again: the same request with the new token, accepted.
                claims = ArrayDeque(listOf(401))
                refreshes = ArrayDeque(listOf(200))
                server.clearLog()
                bearers.clear()
                device.bills.flush()
                device.bills.settle()
                val writes = server.writes
                assertEquals(listOf("POST bill_claims", "POST /auth/v1/token", "POST bill_claims"), summary(writes))
                assertEquals(obj("refresh_token" to "refresh-token-1"), writes[1].body)
                assertEquals(listOf("Bearer token-1", "Bearer token-2"), bearers)
                assertEquals(writes[0].query, writes[2].query)
                assertEquals(writes[0].prefer, writes[2].prefer)
                assertEquals("resolution=merge-duplicates,return=representation", writes[0].prefer)
                assertEquals(writes[0].body, writes[2].body)
                assertTrue(device.bills.outbox.isEmpty() && device.clock.delays == listOf(1.0, 2.0) && device.bills.lastError.value == null)
                assertEquals(UNIT, device.bills.billNow(bill.id)?.parts(me, bill.lines[0].id))
            } finally {
                device.remove()
            }
        }

    @Test
    fun aVote401RefreshesTheSessionOnceAndSendsAgain() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val plan = UUID.randomUUID()
                val server = device.server
                val user = device.me
                var votes = ArrayDeque<Int>()
                var refreshes = ArrayDeque<Int>()
                var issued = 0
                val bearers = mutableListOf<String>()
                server.intercept = { sent ->
                    when (sent.path) {
                        "/auth/v1/token" -> {
                            val status = refreshes.removeFirstOrNull() ?: 500
                            if (status != 200) {
                                server.reply(status, obj("error" to "unavailable"))
                            } else {
                                issued += 1
                                refreshed(user, "token-$issued")
                            }
                        }
                        VoteRows.RPC_PATH -> {
                            bearers += sent.authorization.orEmpty()
                            votes.removeFirstOrNull()?.let { server.reply(it, obj("message" to "JWT expired")) }
                        }
                        else -> null
                    }
                }

                fun sent() = server.log.map { "${it.method} ${it.path}" }
                votes = ArrayDeque(listOf(401))
                refreshes = ArrayDeque(listOf(500))
                server.clearLog()
                device.votes.setVote(true, plan, stop)
                device.votes.settle()
                assertEquals(listOf("POST ${VoteRows.RPC_PATH}", "POST /auth/v1/token"), sent())
                assertEquals(obj("refresh_token" to "refresh"), server.log.last().body)
                assertTrue(device.votes.outbox.size == 1 && device.clock.delays == listOf(1.0))

                votes = ArrayDeque(listOf(401, 401))
                refreshes = ArrayDeque(listOf(200))
                server.clearLog()
                bearers.clear()
                device.votes.flush()
                device.votes.settle()
                assertEquals(listOf("POST ${VoteRows.RPC_PATH}", "POST /auth/v1/token", "POST ${VoteRows.RPC_PATH}"), sent())
                assertTrue(
                    bearers == listOf("Bearer token", "Bearer token-1") &&
                        device.votes.outbox.size == 1 &&
                        device.clock.delays == listOf(1.0, 2.0),
                )

                votes = ArrayDeque(listOf(401))
                refreshes = ArrayDeque(listOf(200))
                server.clearLog()
                bearers.clear()
                device.votes.flush()
                device.votes.settle()
                assertEquals(listOf("POST ${VoteRows.RPC_PATH}", "POST /auth/v1/token", "POST ${VoteRows.RPC_PATH}"), sent())
                assertEquals(listOf("Bearer token-1", "Bearer token-2"), bearers)
                val body = obj("p_list" to lower(stop), "p_item" to lower(plan), "p_voted" to true)
                assertEquals(listOf(body, body), server.votes.mapNotNull { it.body as? JsonObject })
                assertTrue(device.votes.outbox.isEmpty() && device.clock.delays == listOf(1.0, 2.0))
                assertEquals(true, (server.row(plan, device.me)?.get("voted") as? JsonPrimitive)?.content?.toBoolean())
            } finally {
                device.remove()
            }
        }

    // suspend and settle

    /**
     * A send under way when the store is suspended: the run is cancelled, so the reply is dropped (the op stays, to be sent again) and
     * nothing after it is sent. (iOS reads the cancelled reply as network trouble and counts one back-off; Android's cancelled run
     * schedules none, which nothing sees: the store is suspended.)
     */
    @Test
    fun suspendStopsABillRunAndDropsTheReplyUnderWay() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val server = device.server
                server.offline = true
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.setClaim(UNIT, bill.lines[1].id, me, bill.id)
                device.bills.settle()
                val queued = device.bills.outbox.map { it.rowId }
                assertEquals(2, queued.size)
                val gate = Gate()
                server.intercept = { sent ->
                    if (sent.path != "/rest/v1/bill_claims") {
                        null
                    } else {
                        gate.hold()
                        server.respond(sent) // it lands
                    }
                }
                server.offline = false
                server.clearLog()
                val run = launch { device.bills.flush() }
                gate.untilHolding()
                device.bills.suspend()
                gate.release()
                run.join()
                device.bills.settle()
                assertEquals(listOf("POST bill_claims"), summary(server.writes), "Nothing after the one under way")
                assertEquals(queued, device.bills.outbox.map { it.rowId }, "Its reply was dropped")
                // Resumed (a flush of its own): both go, the first again.
                server.intercept = null
                server.clearLog()
                device.bills.flush()
                device.bills.settle()
                assertTrue(summary(server.writes) == listOf("POST bill_claims", "POST bill_claims") && device.bills.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    @Test
    fun suspendStopsAVoteRunAndDropsTheReplyUnderWay() =
        runTest {
            val device = VoteDevice(this)
            try {
                device.start()
                val stop = UUID.randomUUID()
                val first = UUID.randomUUID()
                val second = UUID.randomUUID()
                val server = device.server
                server.offline = true
                device.votes.setVote(true, first, stop)
                device.votes.setVote(true, second, stop)
                device.votes.settle()
                assertEquals(listOf(first, second), device.votes.outbox.map { it.itemId })
                val gate = Gate()
                server.intercept = { sent ->
                    if (sent.path != VoteRows.RPC_PATH) {
                        null
                    } else {
                        gate.hold()
                        server.respond(sent)
                    }
                }
                server.offline = false
                server.clearLog()
                val run = launch { device.votes.flush() }
                gate.untilHolding()
                device.votes.suspend()
                gate.release()
                run.join()
                device.votes.settle()
                assertTrue(
                    server.votes.size == 1 && device.votes.outbox.map { it.itemId } == listOf(first, second),
                    "The reply was dropped; nothing after it",
                )
                server.intercept = null
                server.clearLog()
                device.votes.flush()
                device.votes.settle()
                assertTrue(server.votes.size == 2 && device.votes.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    /**
     * A retry waiting out its back-off: `suspend` calls it off; woken, it sends. (iOS's bills' `settle` doesn't wait for a retry and
     * the votes' does; both of Android's wait for every launched job, as its test helper has no other use, so that half has no
     * Android twin.)
     */
    @Test
    fun suspendCallsOffAWaitingRetryInBothStores() =
        runTest {
            val device = BillDevice(this)
            val votesDevice = VoteDevice(this)
            try {
                val parked = ParkedSleep()
                val bills = device.makeBills { parked.sleep(it) }
                bills.probeIfNeeded()
                bills.settle()
                device.server.offline = true
                device.draftBillOn(bills)
                parked.untilParked()
                assertTrue(parked.waiting == 1 && parked.delays == listOf(1.0))
                val queued = bills.outbox.size
                bills.suspend()
                repeat(100) { if (parked.waiting > 0) yield() }
                device.server.offline = false
                device.server.clearLog()
                yields(100)
                bills.settle()
                assertTrue(parked.waiting == 0 && device.server.writes.isEmpty() && bills.outbox.size == queued, "Called off: nothing sent")
                // Not suspended: the retry, woken, sends everything.
                device.server.offline = true
                bills.flush()
                parked.untilParked()
                device.server.offline = false
                device.server.clearLog()
                parked.wakeAll()
                repeat(2_000) { if (bills.outbox.isNotEmpty()) yield() }
                assertTrue(bills.outbox.isEmpty())
                assertEquals(
                    listOf("POST bills", "POST bill_participants", "POST bill_lines", "PATCH bills"),
                    summary(device.server.writes),
                )
                bills.suspend()

                val votesParked = ParkedSleep()
                val votes = votesDevice.makeVotes { votesParked.sleep(it) }
                votes.probeIfNeeded()
                votes.settle()
                votesDevice.server.offline = true
                val stop = UUID.randomUUID()
                votes.setVote(true, UUID.randomUUID(), stop)
                var settled = false
                val settling =
                    launch {
                        votes.settle()
                        settled = true
                    }
                votesParked.untilParked()
                yields(100)
                assertTrue(!settled && votesParked.waiting == 1, "The votes' settle waits for the retry")
                votes.suspend()
                settling.join()
                assertTrue(settled && votesParked.waiting == 0 && votes.outbox.size == 1)
                votesDevice.server.clearLog()
                yields(100)
                assertTrue(votesDevice.server.votes.isEmpty(), "Called off: nothing sent")
                // Not suspended: woken, it sends, and the settle that waited for it ends.
                votes.flush()
                votesParked.untilParked()
                votesDevice.server.offline = false
                votesDevice.server.clearLog()
                val after = launch { votes.settle() }
                yields(50)
                votesParked.wakeAll()
                after.join()
                assertTrue(votes.outbox.isEmpty() && votesDevice.server.votes.size == 1)
            } finally {
                device.remove()
                votesDevice.remove()
            }
        }

    /**
     * The send held across an account transition: the next account's first change starts a run of its own at once. (Android's
     * transition cancels the held request, which iOS lets wait; the next account's run is the same.)
     */
    @Test
    fun aSendHeldAcrossAnAccountTransitionDoesntHoldTheNextAccountsSends() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val server = device.server
                val gate = Gate()
                var held = false
                server.intercept = { sent ->
                    if (held || sent.path != "/rest/v1/bill_claims") {
                        null
                    } else {
                        held = true
                        gate.hold()
                        server.respond(sent)
                    }
                }
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                gate.untilHolding()
                device.bills.resetForAccountTransition()
                // Not `settle()`: it would wait for a run still holding the old one.
                device.bills.probeIfNeeded()
                assertEquals(true, device.bills.isAvailable.value)
                server.clearLog()
                device.draftBill()
                repeat(10_000) { if ("POST bills" !in summary(server.writes)) yield() }
                assertEquals("POST bills", summary(server.writes).firstOrNull(), "The next account's run started at once")
                gate.release()
                repeat(2_000) {
                    if (device.bills.outbox.isNotEmpty()) {
                        yield()
                        device.bills.settle()
                    }
                }
                assertTrue(device.bills.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    @Test
    fun suspendCallsOffAPullUnderWay() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = UUID.randomUUID()
                device.server.put(
                    "bills",
                    obj(
                        "id" to lower(bill),
                        "list_id" to lower(list),
                        "merchant" to "Dishoom",
                        "currency" to "GBP",
                        "status" to "open",
                        "mode" to "one_paid",
                        "source" to "manual",
                        "created_by" to SAM,
                    ),
                )
                val gate = Gate()
                var held = false
                device.server.intercept = { sent ->
                    if (held || sent.path != "/rest/v1/bills" || "list_id=eq.${lower(list)}" !in sent.query) {
                        null
                    } else {
                        held = true
                        gate.hold()
                        null // then the server answers
                    }
                }
                device.bills.open(list)
                gate.untilHolding()
                device.bills.suspend()
                gate.release()
                yields(1_000)
                device.bills.settle()
                assertTrue(device.bills.billNow(bill) == null && !device.bills.hasPulled(list), "Called off: what it read isn't shown")
                device.bills.open(list)
                device.bills.settle()
                assertTrue(device.bills.billNow(bill)?.merchant == "Dishoom" && device.bills.hasPulled(list), "Opened again, it's pulled")
            } finally {
                device.remove()
            }
        }

    /**
     * A retry wakes while a run launched separately is waiting for its reply: it waits for that run, then runs once more of its own,
     * which sends what the run left after network trouble.
     */
    @Test
    fun aRetryWaitsForTheRunUnderWayThenRunsAgain() =
        runTest {
            val device = BillDevice(this)
            try {
                val parked = ParkedSleep()
                val bills = device.makeBills { parked.sleep(it) }
                bills.probeIfNeeded()
                bills.settle()
                val server = device.server
                server.offline = true
                device.draftBillOn(bills)
                parked.untilParked()
                assertTrue(parked.delays == listOf(1.0) && parked.waiting == 1, "A retry waits out its second")
                // A run of its own (a reconnect's) reaches the server, which answers 503 once it lets the reply go.
                server.offline = false
                server.clearLog()
                val gate = Gate()
                var held = false
                server.intercept = { sent ->
                    if (held || sent.path != "/rest/v1/bills") {
                        null
                    } else {
                        held = true
                        gate.hold()
                        stubReply(503, obj("message" to "unavailable"))
                    }
                }
                val run = launch { bills.flush() }
                gate.untilHolding()
                parked.wakeAll()
                yields(200)
                assertEquals(listOf("POST bills"), summary(server.writes), "The woken retry waits for the run under way")
                gate.release()
                run.join()
                repeat(2_000) { if (bills.outbox.isNotEmpty()) yield() }
                assertTrue(bills.outbox.isEmpty(), "The retry's own run sent what the 503 left")
                assertEquals(
                    listOf("POST bills", "POST bills", "POST bill_participants", "POST bill_lines", "PATCH bills"),
                    summary(server.writes),
                )
                assertEquals(listOf(1.0, 2.0), parked.delays, "The 503 backed off once more, as before")
                bills.suspend()
            } finally {
                device.remove()
            }
        }

    // The pull

    /**
     * A bill with more lines and claims than one page (500) is whole: one line or claim short would put £1.00 in the wrong place. A
     * page that makes no progress fails the pull, which then keeps what was shown, never a part of the new rows.
     */
    @Test
    fun billPullPagesByIdAndFailsWhenAPageMakesNoProgress() =
        runTest {
            val device = BillDevice(this)
            val fresh = BillDevice(this, device.server)
            try {
                device.role = ShareRole.EDITOR
                val list = UUID.randomUUID()
                val bill = UUID.randomUUID()
                val myPlace = UUID.randomUUID()
                val b = lower(bill)
                device.server.put(
                    "bills",
                    obj(
                        "id" to b,
                        "list_id" to lower(list),
                        "created_by" to SAM,
                        "status" to "open",
                        "currency" to "GBP",
                        "source" to "manual",
                        "mode" to "pay_at_table",
                    ),
                )
                device.server.put(
                    "bill_participants",
                    obj(
                        "id" to lower(myPlace),
                        "bill_id" to b,
                        "user_id" to device.me,
                        "kind" to "member",
                    ),
                )
                // A page and one: 501 lines of £1.00, every one all mine.
                val pageSize = 500
                val lines = mutableListOf<String>()
                for (index in 0..pageSize) {
                    val line = lower(UUID.randomUUID())
                    lines += line
                    device.server.put(
                        "bill_lines",
                        obj(
                            "id" to line,
                            "bill_id" to b,
                            "name" to "Item $index",
                            "quantity" to 1,
                            "total_minor" to 100,
                            "position" to index,
                        ),
                    )
                    device.server.put(
                        "bill_claims",
                        obj(
                            "line_id" to line,
                            "participant_id" to lower(myPlace),
                            "bill_id" to b,
                            "parts" to UNIT,
                        ),
                    )
                }
                lines.sort()
                val server = device.server
                var stuck = false
                server.intercept = { sent ->
                    if (sent.method != "GET" || !sent.query.startsWith("list_id=")) {
                        null
                    } else {
                        page(server, sent, stuck && sent.path == "/rest/v1/bill_lines")
                    }
                }
                device.start()
                server.clearLog()
                device.bills.refresh(listOf(list))

                fun pulls(table: String) = server.log.filter { it.method == "GET" && it.path == "/rest/v1/$table" }.map { it.query }

                // Two pages each of lines and claims, the second after the first's last row; one each of the rest.
                assertEquals(
                    listOf(
                        "list_id=eq.${lower(list)}&deleted_at=is.null&select=*&order=id.asc&limit=500",
                        "list_id=eq.${lower(list)}&deleted_at=is.null&select=*&order=id.asc&limit=500&id=gt.${lines[499]}",
                    ),
                    pulls("bill_lines"),
                )
                assertEquals(
                    listOf(
                        "list_id=eq.${lower(list)}&select=*&order=line_id.asc,participant_id.asc&limit=500",
                        "list_id=eq.${lower(list)}&select=*&order=line_id.asc,participant_id.asc&limit=500" +
                            "&or=(line_id.gt.${lines[499]},and(line_id.eq.${lines[499]},participant_id.gt.${lower(myPlace)}))",
                    ),
                    pulls("bill_claims"),
                )
                assertTrue(
                    pulls("bills").size == 1 && pulls("bill_participants").size == 1 && pulls("bill_settlements").size == 1,
                    "A short first page is the last",
                )

                // Every line and claim counts: £501.00, all mine.
                val pulled = assertNotNull(device.bills.billNow(bill))
                val split = assertNotNull(pulled.result)
                assertTrue(pulled.currency == "GBP" && pulled.lines.size == 501 && pulled.claims.size == 501)
                assertTrue(split.total == 50_100L && split.shares[myPlace]?.total == 50_100L && split.unclaimed.total == 0L)
                assertTrue(device.bills.hasPulled(list))

                // Another line arrives, and the server pages badly: the same first page again. The pull stops at that page (it
                // doesn't ask 2,000 times) and fails, so the bill stays as it was: not 500 lines, not a half-read 502.
                server.put(
                    "bill_lines",
                    obj(
                        "id" to lower(UUID.randomUUID()),
                        "bill_id" to b,
                        "name" to "Late",
                        "quantity" to 1,
                        "total_minor" to 100,
                        "position" to 501,
                    ),
                )
                stuck = true
                server.clearLog()
                device.bills.refresh(listOf(list))
                assertEquals(2, pulls("bill_lines").size, "The second page repeats the first's cursor: no third request")
                val kept = assertNotNull(device.bills.billNow(bill))
                assertTrue(
                    kept.lines.size == 501 &&
                        kept.result?.total == 50_100L &&
                        kept.result
                            ?.shares
                            ?.get(myPlace)
                            ?.total == 50_100L,
                )

                // A store that never pulled shows nothing from a failed pull, and caches nothing.
                fresh.role = ShareRole.EDITOR
                fresh.start()
                fresh.bills.refresh(listOf(list))
                assertTrue(fresh.bills.billsNow(list).isEmpty() && !fresh.bills.hasPulled(list))
                assertFalse(File(fresh.cacheDirectory, "${lower(list)}.json").exists())

                // Paged properly again, the pull reads all 502.
                stuck = false
                device.bills.refresh(listOf(list))
                assertTrue(
                    device.bills
                        .billNow(bill)
                        ?.result
                        ?.total == 50_200L &&
                        device.bills
                            .billNow(bill)
                            ?.lines
                            ?.size == 502,
                )
                assertEquals(
                    100L,
                    device.bills
                        .billNow(bill)
                        ?.result
                        ?.unclaimed
                        ?.total,
                    "The late line has no claim",
                )
            } finally {
                device.remove()
                fresh.remove()
            }
        }

    /** A list's rows of [sent]'s table as PostgREST pages them: by id (claims by line then participant), after the cursor unless [stuck]. */
    private fun page(
        server: BillServer,
        sent: BillServer.Sent,
        stuck: Boolean,
    ): HttpResponse {
        val table = sent.path.removePrefix("/rest/v1/")
        val params = LinkedHashMap<String, String>()
        for (part in sent.query.split('&').filter { it.isNotEmpty() }) {
            val pair = part.split('=', limit = 2)
            params.putIfAbsent(pair[0], pair.getOrElse(1) { "" })
        }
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
        val claims = table == "bill_claims"

        fun key(row: JsonObject): Pair<String, String> =
            if (claims) (row.str("line_id").orEmpty() to row.str("participant_id").orEmpty()) else (row.str("id").orEmpty() to "")
        var rows =
            server
                .rows(table)
                .filter { row ->
                    row.str("list_id") in lists && (params["deleted_at"] != "is.null" || row.str("deleted_at") == null)
                }.sortedWith(compareBy({ key(it).first }, { key(it).second }))
        params["id"]?.takeIf { !stuck && it.startsWith("gt.") }?.let { after -> rows = rows.filter { key(it).first > after.drop(3) } }
        params["or"]?.takeIf { !stuck && it.startsWith("(line_id.gt.") }?.let { or ->
            val line = or.removePrefix("(line_id.gt.").substringBefore(',')
            val person = or.substringAfter("participant_id.gt.").dropLast(2)
            rows = rows.filter { key(it).first > line || (key(it).first == line && key(it).second > person) }
        }
        val limit = params["limit"]?.toIntOrNull() ?: rows.size
        return stubReply(200, JsonArray(rows.take(limit)))
    }

    private suspend fun BillDevice.draftBillOn(store: SharedBills) {
        val draft =
            BillDraft(
                currency = "GBP",
                source = BillSource.MANUAL,
                lines = listOf(BillDraft.Line(name = "Dal", quantity = 1, totalMinor = 895)),
            )
        store.create(draft, UUID.randomUUID(), listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
    }
}
