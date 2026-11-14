package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.BillServer
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.bodies
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.body
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.long
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.lower
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.str
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.stubReply
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.summary
import com.mwbm.clearlist.core.featureslogic.BalanceMath
import com.mwbm.clearlist.core.featureslogic.BalanceNames
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.BillText
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.PaymentRow
import com.mwbm.clearlist.core.featureslogic.PaymentRows
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.core.featureslogic.SettleUp
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import com.mwbm.clearlist.core.featureslogic.billToPick
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * M8's shared-store tests (docs/plans/designs/M8-balances.md §8, §11.2): [SharedBills] over a scripted server answering as
 * `20261107170000_balances.sql` ([BalancesServer], on [BillServer]) with its settlement guard and "cancel, undo or restore" policy,
 * the group-whole rule, the answer RPCs, the templates and `clearlist_add_recurring_bill`, and the payment handles. Payments both
 * sides agree to: recorded pending or confirmed as the server decides, announced, answered, cancelled, undone and restored whole,
 * refused and explained; the balances probe gating the template bindings and pulls; an M7 server's behaviour. Ports of iOS
 * `SharedBillsBalancesTests` (ClearlistTests/SharedBillsBalancesTests.swift) and the shared halves of `QuickExpenseTests`, under
 * the same names as sentences.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedBillsBalancesTest {
    private val alex = "00000000-0000-4000-8000-0000000000a1"

    /** A device on a server with M8's balances, as [role]. */
    private suspend fun TestScope.balances(
        role: ShareRole? = ShareRole.OWNER,
        block: suspend (BillDevice) -> Unit,
    ) {
        val device = BillDevice(this)
        try {
            device.server.hasBalances = true
            device.role = role
            device.start()
            block(device)
        } finally {
            device.remove()
        }
    }

    private fun one(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        amount: Long,
        currency: String = "GBP",
    ) = SettlementPlan(listOf(SettlementPlan.Row(from, to, amount, currency)), null, null)

    private val me = BillSettlementSnapshot.Party.Me
    private val sam = BillSettlementSnapshot.Party.Member(SAM)

    private fun party(id: String) = BillSettlementSnapshot.Party.Member(id)

    private fun names(requests: List<BillServer.Sent>) = summary(requests)

    private fun pulled(server: BillServer) = server.log.any { it.method == "GET" && it.path == "/rest/v1/bill_settlements" }

    private fun BillDevice.settlementsOf(list: UUID) = bills.settlements(list)

    private fun BillDevice.ledgerOf(list: UUID) = BalanceMath.ledger(emptyList(), bills.settlements(list))

    private fun chunked(device: BillDevice): SettlementPlan =
        assertNotNull(
            SettleUp.plan(
                BalanceRow("GBP", PartyKey.member(device.me), PartyKey.member(SAM), 2_500_000_000),
                2_500_000_000,
                emptyMap(),
                PartyKey.member(device.me),
            ),
        )

    private fun paid(): Triple<Long, String, String> = Triple(1504L, "GBP", "2026-11-12")

    /** iOS SharedBillsBalancesTests.settlementStatusDecodesMissingAsConfirmedAndUnknownAsPending. */
    @Test
    fun `settlement status decodes missing as confirmed and unknown as pending`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val server = device.server
                val old = server.putSettlement(list, from = SAM, to = device.me, amount = 100, status = null, createdBy = SAM) // an M7 row
                val confirmed =
                    server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = 200,
                        status = "confirmed",
                        createdBy = SAM,
                        confirmedBy = device.me,
                    )
                val pending = server.putSettlement(list, from = SAM, to = device.me, amount = 300, status = "pending", createdBy = SAM)
                val odd = server.putSettlement(list, from = SAM, to = device.me, amount = 400, status = "disputed", createdBy = SAM)
                device.bills.refresh(listOf(list))
                val shown = device.settlementsOf(list).associateBy { it.id }
                assertEquals(BillSettlementStatus.CONFIRMED, shown[old]?.status, "No status (an M7 server's row): it counts")
                assertTrue(
                    shown[confirmed]?.status == BillSettlementStatus.CONFIRMED &&
                        shown[confirmed]?.confirmedBy == device.me &&
                        shown[confirmed]?.confirmedAt != null,
                )
                assertTrue(shown[pending]?.status == BillSettlementStatus.PENDING && shown[pending]?.confirmedBy == null)
                assertEquals(BillSettlementStatus.PENDING, shown[odd]?.status, "A status this build doesn't know never counts")
                // Balances count the confirmed ones; the others wait, added up.
                val ledger = device.ledgerOf(list)
                assertEquals(300L, ledger.nets["GBP"]?.get(PartyKey.member(SAM)))
                assertEquals(listOf(700L), ledger.pending.map { it.amount })
                assertEquals(PartyKey.member(SAM), ledger.pending.first().from)
                // The paid fields only all together, and only with a group.
                val row =
                    mutableMapOf<String, Any?>(
                        "id" to lower(UUID.randomUUID()),
                        "amount_minor" to 5,
                        "paid_minor" to 10,
                        "paid_currency" to "GBP",
                        "fx_date" to "2026-11-12",
                    )
                assertNull(BillWire.settlement(obj(*row.toList().toTypedArray()))?.paidMinor)
                row["group_id"] = lower(UUID.randomUUID())
                assertEquals(10L, BillWire.settlement(obj(*row.toList().toTypedArray()))?.paidMinor)
                assertEquals("2026-11-12", BillWire.settlement(obj(*row.toList().toTypedArray()))?.fxDate)
                row["fx_date"] = null
                assertNull(BillWire.settlement(obj(*row.toList().toTypedArray()))?.paidMinor)
                assertNotNull(BillWire.settlement(obj(*row.toList().toTypedArray()))?.groupId)
            }
        }

    /** iOS SharedBillsBalancesTests.aPaymentToAMemberIsRecordedPendingAndAnnounced. */
    @Test
    fun `a payment to a member is recorded pending and announced`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                device.server.offline = true
                val ids = device.bills.record(one(me, sam, 2340), list)
                val shown = assertNotNull(device.settlementsOf(list).firstOrNull())
                assertTrue(
                    shown.id == ids[0] && shown.status == BillSettlementStatus.PENDING && shown.createdBy == device.me,
                    "Shown at once, waiting for Sam",
                )
                assertTrue(device.ledgerOf(list).nets.isEmpty(), "It doesn't count yet")

                device.server.offline = false
                device.server.clearLog()
                device.bills.flush()
                device.bills.settle()
                val writes = device.server.writes
                assertEquals(listOf("POST bill_settlements", "POST /functions/v1/list-notify"), names(writes))
                val insert = body(writes[0])
                assertEquals(
                    setOf("id", "list_id", "amount_minor", "currency", "from_user_id", "to_user_id", "settled_at"),
                    insert.keys,
                    "Never the status or its columns: the server decides",
                )
                assertEquals(device.me, insert.str("from_user_id"))
                assertEquals(SAM, insert.str("to_user_id"))
                assertEquals("resolution=ignore-duplicates,return=representation", writes[0].prefer)
                val settledAt = assertNotNull(insert.str("settled_at"))
                assertTrue(
                    settledAt.length == 20 &&
                        settledAt.endsWith("Z") &&
                        SupabaseTimestamp.format(assertNotNull(SupabaseTimestamp.parse(settledAt))) == settledAt,
                )
                assertEquals(obj("listId" to lower(list), "kind" to "settlement", "settlementId" to lower(ids[0])), body(writes[1]))
                assertEquals(20.seconds, writes[1].timeout)
                assertEquals("pending", device.server.row("bill_settlements", lower(ids[0]))?.str("status"))
                assertTrue(device.settlementsOf(list).first().status == BillSettlementStatus.PENDING && device.bills.outbox.isEmpty())

                // Received by me, or paid to a guest: it counts at once, and nobody's told.
                device.server.clearLog()
                device.bills.record(one(sam, me, 1000), list)
                device.bills.record(one(me, BillSettlementSnapshot.Party.Guest("Jo"), 500), list)
                assertEquals(2, device.settlementsOf(list).count { it.status == BillSettlementStatus.CONFIRMED }, "Confirmed at once")
                device.bills.settle()
                assertEquals(listOf("POST bill_settlements", "POST bill_settlements"), names(device.server.writes))

                // The stored row's status wins: a payment to an account being deleted counts at once.
                device.server.inactiveUsers = setOf(alex)
                device.server.clearLog()
                val toAlex = device.bills.record(one(me, party(alex), 700), list)[0]
                assertEquals(BillSettlementStatus.PENDING, device.settlementsOf(list).first { it.id == toAlex }.status, "The guess")
                device.bills.settle()
                assertEquals(BillSettlementStatus.CONFIRMED, device.settlementsOf(list).first { it.id == toAlex }.status, "The server's")
                assertEquals(listOf("POST bill_settlements"), names(device.server.writes), "Nothing to announce")

                // A reply lost after the insert landed: the retry is an ignored duplicate, and the alert still goes once.
                val server = device.server
                var lost = false
                server.intercept = { sent ->
                    if (lost || sent.method != "POST" || sent.path != "/rest/v1/bill_settlements") {
                        null
                    } else {
                        lost = true
                        server.respond(sent)
                        throw IOException("The network connection was lost.")
                    }
                }
                device.clock.retries = true
                server.clearLog()
                val retried = device.bills.record(one(me, sam, 990), list)[0]
                device.bills.settle()
                repeat(20) { yield() }
                device.bills.settle()
                assertEquals(
                    listOf("POST bill_settlements", "POST bill_settlements", "POST /functions/v1/list-notify"),
                    names(server.writes),
                )
                assertEquals(lower(retried), body(server.writes[2]).str("settlementId"))
                assertTrue(device.bills.outbox.isEmpty())
            }
        }

    /** iOS SharedBillsBalancesTests.aGroupGoesInOnePostWithUniformKeys. */
    @Test
    fun `a group goes in one POST with uniform keys`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val group = UUID.randomUUID()
                // Settle everything in pounds: I pay Sam 23.40, Sam pays me EUR 10.00, 15.04 in total.
                val converted =
                    SettlementPlan(
                        listOf(SettlementPlan.Row(me, sam, 2340, "GBP"), SettlementPlan.Row(sam, me, 1000, "EUR")),
                        group,
                        SettlementPlan.Paid(1504, "GBP", "2026-11-12"),
                        BillSettlementStatus.PENDING,
                    )
                device.server.clearLog()
                val ids = device.bills.record(converted, list)
                val guessed = device.settlementsOf(list)
                assertTrue(
                    guessed.size == 2 && guessed.all { it.status == BillSettlementStatus.PENDING },
                    "Shown waiting at once, both rows: the other person confirms a settle-up whichever way it went",
                )
                device.bills.settle()
                val posts = device.server.writes.filter { it.path == "/rest/v1/bill_settlements" }
                assertEquals(1, posts.size, "One request: a group written by two is refused")
                val rows = bodies(posts[0])
                val keys =
                    setOf(
                        "id",
                        "list_id",
                        "amount_minor",
                        "currency",
                        "settled_at",
                        "group_id",
                        "paid_minor",
                        "paid_currency",
                        "fx_date",
                        "from_user_id",
                        "from_guest",
                        "to_user_id",
                        "to_guest",
                    )
                assertTrue(rows.size == 2 && rows.all { it.keys == keys }, "Every row the same keys: PostgREST refuses mixed ones")
                assertTrue(
                    rows.all {
                        it.str("group_id") == lower(group) &&
                            it.long("paid_minor") == 1504L &&
                            it.str("paid_currency") == "GBP" &&
                            it.str("fx_date") == "2026-11-12"
                    },
                    "The paid fields together, on every row",
                )
                assertTrue(rows[0]["from_guest"] == JsonNull && rows[0]["to_guest"] == JsonNull && rows[1]["from_guest"] == JsonNull)
                // It waits for Sam whichever way the money went (the server can't check the rates), and Sam is told once.
                assertTrue(ids.all { device.server.row("bill_settlements", lower(it))?.str("status") == "pending" })
                val notifies = device.server.writes.filter { it.path.endsWith("list-notify") }
                assertEquals(1, notifies.size)
                assertEquals(ids.map(::lower).sorted().first(), body(notifies[0]).str("settlementId"))
                val shown = device.settlementsOf(list)
                assertTrue(shown.size == 2 && shown.all { it.groupId == group && it.paidMinor == 1504L && it.paidCurrency == "GBP" })

                // Past 10^9: chunks of one group, no paid fields, one request.
                device.server.clearLog()
                device.bills.record(chunked(device), list)
                device.bills.settle()
                val chunkPosts = device.server.writes.filter { it.path == "/rest/v1/bill_settlements" }
                assertEquals(1, chunkPosts.size)
                assertEquals(listOf(1_000_000_000L, 1_000_000_000L, 500_000_000L), bodies(chunkPosts[0]).map { it.long("amount_minor") })
                assertTrue(bodies(chunkPosts[0]).all { it.keys == keys - setOf("paid_minor", "paid_currency", "fx_date") })
                assertEquals(1, bodies(chunkPosts[0]).mapNotNull { it.str("group_id") }.toSet().size)
                // More than 20 rows is too large to record, on the device.
                val huge = SettlementPlan(List(21) { SettlementPlan.Row(me, sam, 1, "GBP") }, UUID.randomUUID(), null)
                assertFailsWith<BillStoreError.PaymentTooLarge> { device.bills.record(huge, list) }
            }
        }

    /** iOS `BillWire.billInsert` (M8 §8.4): a client never sends a bill source of `recurring`; only the server makes those. */
    @Test
    fun `a client never sends a recurring source`() {
        val list = UUID.randomUUID()

        fun source(value: BillSource) = BillWire.billInsert(BillSnapshot(id = UUID.randomUUID(), source = value), list).str("source")
        assertEquals("manual", source(BillSource.RECURRING), "Sent as manual")
        assertEquals("expense", source(BillSource.EXPENSE))
        assertEquals("scan", source(BillSource.SCAN))
        assertEquals("manual", source(BillSource.MANUAL))
    }

    /** iOS SharedBillsBalancesTests.settlementsSendGroupFieldsTogether. */
    @Test
    fun `settlements send group fields together`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                // One row: no group and nothing unset.
                device.server.clearLog()
                device.bills.record(one(sam, me, 1200), list)
                device.bills.settle()
                assertTrue(
                    body(device.server.writes[0])["group_id"] == null && body(device.server.writes[0]).values.none { it is JsonNull },
                )
                // The paid fields go only with a group, all three; a plan with them always gets one.
                device.server.clearLog()
                val plan =
                    SettlementPlan(
                        listOf(SettlementPlan.Row(sam, me, 900, "EUR")),
                        null,
                        SettlementPlan.Paid(770, "GBP", "2026-11-12"),
                    )
                val ids = device.bills.record(plan, list)
                device.bills.settle()
                assertTrue(device.server.writes[0].body is JsonArray, "A group's insert: an array, in one request")
                val row = bodies(device.server.writes[0]).first()
                assertTrue(
                    row.str("group_id") != null &&
                        row.long("paid_minor") == 770L &&
                        row.str("paid_currency") == "GBP" &&
                        row.str("fx_date") == "2026-11-12",
                )
                val stored = device.settlementsOf(list).first { it.id == ids[0] }
                assertTrue(stored.groupId != null && stored.paidMinor == 770L && stored.fxDate == "2026-11-12")
                // Bad paid fields are refused on the device.
                val bad = SettlementPlan(plan.rows, null, SettlementPlan.Paid(770, "GBP", "1998-12-31"))
                assertFailsWith<BillStoreError.PaymentRefused> { device.bills.record(bad, list) }
            }
        }

    /** iOS SharedBillsBalancesTests.confirmAndDeclineAnswerTheWholeGroupAndAnnounceIt. */
    @Test
    fun `confirm and decline answer the whole group and announce it`() =
        runTest {
            balances(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                val group = UUID.randomUUID()
                val server = device.server
                // Sam recorded a settle-up in pounds with me: it waits for me, the one who didn't record it.
                server.putSettlement(
                    list,
                    from = device.me,
                    to = SAM,
                    amount = 2340,
                    status = "pending",
                    createdBy = SAM,
                    group = group,
                    paid = paid(),
                )
                val second =
                    server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = 1000,
                        currency = "EUR",
                        status = "pending",
                        createdBy = SAM,
                        group = group,
                        paid = paid(),
                    )
                device.bills.refresh(listOf(list))
                val row = device.settlementsOf(list).first { it.id == second }
                assertTrue(
                    device.bills.canAnswer(row) && !device.bills.canRemove(device.bills.payment(row)),
                    "Answered, never cancelled, by me",
                )
                assertEquals(1, device.bills.toConfirm(listOf(list)).size, "One prompt for the whole payment")

                server.clearLog()
                server.offline = true
                device.bills.confirm(row)
                assertTrue(
                    device.settlementsOf(list).all {
                        it.status == BillSettlementStatus.CONFIRMED && it.confirmedBy == device.me
                    },
                    "All of it, at once",
                )
                assertEquals(listOf(BillOp.Kind.ANSWER), device.bills.outbox.map { it.kind })
                server.offline = false
                device.bills.flush()
                device.bills.settle()
                assertEquals(listOf("POST rpc/clearlist_confirm_settlement", "POST /functions/v1/list-notify"), names(server.writes))
                assertEquals(obj("p_settlement" to lower(second)), body(server.writes[0]))
                assertNull(server.writes[0].prefer)
                assertEquals(obj("listId" to lower(list), "kind" to "settlement", "settlementId" to lower(second)), body(server.writes[1]))
                assertTrue(server.rows("bill_settlements").all { it.str("status") == "confirmed" })
                assertTrue(device.settlementsOf(list).all { it.status == BillSettlementStatus.CONFIRMED && it.confirmedAt != null })
                assertTrue(device.bills.toConfirm(listOf(list)).isEmpty() && device.bills.outbox.isEmpty())

                // "I haven't received it": final; the payment goes, and Sam is told.
                val single = server.putSettlement(list, from = SAM, to = device.me, amount = 700, status = "pending", createdBy = SAM)
                device.bills.refresh(listOf(list))
                server.clearLog()
                device.bills.decline(device.settlementsOf(list).first { it.id == single })
                assertFalse(device.settlementsOf(list).any { it.id == single }, "Gone at once")
                device.bills.settle()
                assertEquals(listOf("POST rpc/clearlist_decline_settlement", "POST /functions/v1/list-notify"), names(server.writes))
                val declined = assertNotNull(server.row("bill_settlements", lower(single)))
                assertTrue(declined.str("declined_at") != null && declined.str("deleted_at") != null && declined.str("status") == "pending")
                assertEquals(
                    listOf(single),
                    device.bills.declinedByList.value[list]
                        ?.map { it.id },
                )
                assertTrue(device.bills.declined(list).isEmpty(), "Only its payer and recorder are told")
                // Someone else's to answer can't be.
                val notMine = server.putSettlement(list, from = device.me, to = SAM, amount = 50, status = "pending", createdBy = device.me)
                device.bills.refresh(listOf(list))
                val mine = device.settlementsOf(list).first { it.id == notMine }
                assertFalse(device.bills.canAnswer(mine))
                assertFailsWith<BillStoreError.PaymentForbidden> { device.bills.confirm(mine) }
            }
        }

    /** iOS SharedBillsBalancesTests.answerRepliesAreExplained. */
    @Test
    fun `answer replies are explained`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val server = device.server

                suspend fun waiting(amount: Long): Pair<UUID, BillSettlementSnapshot> {
                    val id = server.putSettlement(list, from = SAM, to = device.me, amount = amount, status = "pending", createdBy = SAM)
                    device.bills.refresh(listOf(list))
                    return id to device.settlementsOf(list).first { it.id == id }
                }
                // already: my other phone confirmed it. Done; nothing to announce.
                var (id, row) = waiting(100)
                server.changeSettlement(id) {
                    it["status"] = JsonPrimitive("confirmed")
                    it["confirmed_by"] = JsonPrimitive(device.me)
                    it["confirmed_at"] = JsonPrimitive("2026-11-12T10:00:00Z")
                }
                server.clearLog()
                device.bills.confirm(row)
                device.bills.settle()
                assertEquals(listOf("POST rpc/clearlist_confirm_settlement"), names(server.writes))
                assertNull(device.bills.lastError.value)
                assertTrue(
                    device.settlementsOf(list).first { it.id == id }.status == BillSettlementStatus.CONFIRMED &&
                        device.bills.outbox.isEmpty(),
                )

                // gone: Sam cancelled it meanwhile.
                waiting(200).let {
                    id = it.first
                    row = it.second
                }
                server.changeSettlement(id) { it["deleted_at"] = JsonPrimitive("2026-11-12T10:00:00Z") }
                server.clearLog()
                device.bills.confirm(row)
                device.bills.settle()
                assertEquals(
                    "This payment was cancelled.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(pulled(server))
                assertTrue(device.settlementsOf(list).none { it.id == id } && "POST /functions/v1/list-notify" !in names(server.writes))

                // decline's "confirmed": my other phone confirmed it first.
                waiting(300).let {
                    id = it.first
                    row = it.second
                }
                server.changeSettlement(id) {
                    it["status"] = JsonPrimitive("confirmed")
                    it["confirmed_by"] = JsonPrimitive(device.me)
                    it["confirmed_at"] = JsonPrimitive("2026-11-12T10:00:00Z")
                }
                device.bills.decline(row)
                device.bills.settle()
                assertEquals(
                    "This payment was already confirmed.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertEquals(BillSettlementStatus.CONFIRMED, device.settlementsOf(list).first { it.id == id }.status, "The stored rows")

                // forbidden: it isn't mine to answer after all (the server says).
                waiting(400).let {
                    id = it.first
                    row = it.second
                }
                server.scripted["/rest/v1/rpc/clearlist_confirm_settlement"] = ArrayDeque(listOf(200 to obj("status" to "forbidden")))
                server.clearLog()
                device.bills.confirm(row)
                device.bills.settle()
                assertEquals(
                    "You can't change this payment.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(pulled(server) && device.bills.outbox.isEmpty())
                assertEquals(BillSettlementStatus.PENDING, device.settlementsOf(list).first { it.id == id }.status, "Pulled: as it is")

                // An older server (404 PGRST202): the same, and pulled.
                waiting(500).let {
                    id = it.first
                    row = it.second
                }
                server.missingRPCs = setOf("clearlist_confirm_settlement")
                device.bills.clearError(assertNotNull(device.bills.lastError.value))
                server.clearLog()
                device.bills.confirm(row)
                device.bills.settle()
                assertEquals(
                    "You can't change this payment.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(pulled(server))
                server.missingRPCs = emptySet()

                // Network trouble and 5xx retry: the answer stays queued.
                waiting(600).let {
                    id = it.first
                    row = it.second
                }
                server.scripted["/rest/v1/rpc/clearlist_confirm_settlement"] = ArrayDeque(listOf(503 to obj("message" to "unavailable")))
                device.bills.clearError(assertNotNull(device.bills.lastError.value))
                device.bills.confirm(row)
                device.bills.settle()
                assertEquals(listOf(BillOp.Kind.ANSWER), device.bills.outbox.map { it.kind })
                assertNull(device.bills.lastError.value)
                device.bills.flush()
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty() && server.row("bill_settlements", lower(id))?.str("status") == "confirmed")
            }
        }

    /** iOS SharedBillsBalancesTests.waitingForYouToConfirmOpensThePromptForTheHintedRow. */
    @Test
    fun `waiting for you to confirm opens the prompt for the hinted row`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                device.bills.refresh(listOf(list))
                // Sam said they've sent me 23.40; this phone hasn't heard, and I record that I've received it.
                val samsRecord =
                    device.server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = 2340,
                        status = "pending",
                        createdBy = SAM,
                    )
                device.server.clearLog()
                device.bills.record(one(sam, me, 2340), list)
                device.bills.settle()
                assertNull(device.bills.lastError.value, "Not an error")
                val request = assertNotNull(device.bills.confirmRequest.value)
                assertTrue(request.settlementId == samsRecord && request.listId == list)
                assertTrue(device.bills.outbox.isEmpty() && device.server.rows("bill_settlements").size == 1, "No second record")
                val row = assertNotNull(device.settlementsOf(list).firstOrNull { it.id == samsRecord }, "Pulled: the prompt's row is here")
                assertTrue(device.bills.canAnswer(row))
                device.bills.clearConfirmRequest(request)
                assertNull(device.bills.confirmRequest.value)
                // Without a usable hint, it reads as already waiting.
                device.server.intercept = { sent ->
                    if (sent.method == "POST" && sent.path == "/rest/v1/bill_settlements") {
                        stubReply(409, obj("code" to "23505", "message" to "This payment is waiting for you to confirm it"))
                    } else {
                        null
                    }
                }
                device.bills.record(one(sam, me, 2340), list)
                device.bills.settle()
                assertNull(device.bills.confirmRequest.value)
                assertEquals(
                    "This payment is already waiting to be confirmed.",
                    device.bills.lastError.value
                        ?.message,
                )
            }
        }

    /** iOS SharedBillsBalancesTests.aSecondPendingRecordIsExplained. */
    @Test
    fun `a second pending record is explained`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                // I said I've sent Sam 23.40; recording it again while Sam hasn't answered is refused.
                device.bills.record(one(me, sam, 2340), list)
                device.bills.settle()
                device.server.clearLog()
                device.bills.record(one(me, sam, 2340), list)
                device.bills.settle()
                assertEquals(
                    "This payment is already waiting to be confirmed.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(device.server.rows("bill_settlements").size == 1 && device.settlementsOf(list).size == 1, "Dropped and pulled")
                assertTrue(device.bills.outbox.isEmpty() && device.bills.confirmRequest.value == null)
                // The list's owner recording a payment between two others that's already waiting: the same.
                device.server.putSettlement(list, from = alex, to = SAM, amount = 900, status = "pending", createdBy = alex)
                assertTrue(device.bills.canRecord(party(alex), sam, list))
                device.bills.clearError(assertNotNull(device.bills.lastError.value))
                device.bills.record(one(party(alex), sam, 900), list)
                device.bills.settle()
                assertEquals(
                    "This payment is already waiting to be confirmed.",
                    device.bills.lastError.value
                        ?.message,
                )
            }
        }

    /** iOS SharedBillsBalancesTests.aDuplicateSettlementIsDroppedPulledAndExplained. */
    @Test
    fun `a duplicate settlement is dropped, pulled and explained`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                // Sam paid me 10.00 and my other phone recorded it a minute ago.
                device.server.putSettlement(
                    list,
                    from = SAM,
                    to = device.me,
                    amount = 1000,
                    status = "confirmed",
                    createdBy = device.me,
                    at = device.server.clock.minusSeconds(60),
                )
                device.server.clearLog()
                device.bills.record(one(sam, me, 1000), list)
                device.bills.settle()
                assertEquals(
                    "Someone already recorded this payment.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(device.bills.outbox.isEmpty() && device.settlementsOf(list).size == 1, "Dropped and pulled: one record")
                assertTrue("GET bill_settlements" in names(device.server.log))
                // Five minutes on, the same amount again is another payment.
                device.server.clock = device.server.clock.plusSeconds(301)
                device.bills.clearError(assertNotNull(device.bills.lastError.value))
                device.bills.record(one(sam, me, 1000), list)
                device.bills.settle()
                assertTrue(
                    device.bills.lastError.value == null &&
                        device.server.rows("bill_settlements").size == 2 &&
                        device.bills.outbox.isEmpty(),
                )
            }
        }

    /** iOS SharedBillsBalancesTests.cancelAndUndoPatchAGroupByItsGroupID. */
    @Test
    fun `cancel and undo patch a group by its group id`() =
        runTest {
            balances(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                device.bills.record(chunked(device), list)
                device.bills.settle()
                val rows = device.settlementsOf(list)
                val group = assertNotNull(rows.first().groupId)
                assertTrue(rows.size == 3 && device.bills.payment(rows[0]).size == 3 && device.bills.canRemove(rows))
                device.server.clearLog()
                device.bills.remove(listOf(rows[0])) // any row: the whole payment
                assertTrue(device.settlementsOf(list).isEmpty(), "All of it, at once")
                device.bills.settle()
                assertEquals(listOf("PATCH bill_settlements"), names(device.server.writes))
                assertEquals("group_id=eq.${lower(group)}", device.server.writes[0].query)
                assertEquals(setOf("deleted_at"), body(device.server.writes[0]).keys)
                assertEquals("return=representation", device.server.writes[0].prefer)
                assertTrue(device.server.rows("bill_settlements").all { it.str("deleted_at") != null })
                // Undo: the same filter, deleted_at null.
                device.server.clearLog()
                assertTrue(device.bills.canRestore(rows))
                device.bills.restore(rows)
                assertEquals(3, device.settlementsOf(list).size, "Back at once")
                device.bills.settle()
                assertEquals(listOf("PATCH bill_settlements"), names(device.server.writes))
                assertEquals("group_id=eq.${lower(group)}", device.server.writes[0].query)
                assertEquals(JsonNull, body(device.server.writes[0])["deleted_at"])
                assertTrue(
                    device.server.rows("bill_settlements").all { it.str("deleted_at") == null } && device.bills.lastError.value == null,
                )
                // One row of a group alone is refused at commit (the stub as the deferred trigger).
                val reply =
                    device.rest.billRequest(
                        "/rest/v1/bill_settlements?id=eq.${lower(rows[0].id)}",
                        "PATCH",
                        obj("deleted_at" to "2026-11-12T10:00:00Z"),
                        "return=representation",
                    )
                assertTrue(
                    reply.status == 400 &&
                        BillWire.errorMessage(reply.body) == "A group is one payment between two people, recorded at once",
                )
                // A payment of one row goes by its id.
                val single = device.bills.record(one(me, sam, 500), list)[0]
                device.bills.settle()
                device.server.clearLog()
                device.bills.remove(listOf(device.settlementsOf(list).first { it.id == single }))
                device.bills.settle()
                assertEquals(listOf("id=eq.${lower(single)}"), device.server.writes.map { it.query })
                // Rows of two payments aren't one.
                assertFailsWith<BillStoreError.PaymentForbidden> { device.bills.remove(listOf(rows[0], rows[1].copy(groupId = null))) }
            }
        }

    /** iOS SharedBillsBalancesTests.undoTombstonesEveryRowOfAGroupAndRestoreBringsThemBack. */
    @Test
    fun `undo tombstones every row of a group and restore brings them back`() =
        runTest {
            balances(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                val group = UUID.randomUUID()
                // Sam paid me in chunks, and I confirmed it: the balance moved.
                for (amount in listOf(1_000_000_000L, 1_000_000_000L, 500_000_000L)) {
                    device.server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = amount,
                        status = "confirmed",
                        createdBy = SAM,
                        group = group,
                        confirmedBy = device.me,
                    )
                }
                device.bills.refresh(listOf(list))
                val rows = device.settlementsOf(list)
                assertEquals(2_500_000_000L, BalanceMath.ledger(emptyList(), rows).nets["GBP"]?.get(PartyKey.member(SAM)))
                assertTrue(device.bills.canRemove(rows) && device.bills.canRestore(rows), "Its recipient, on every row")
                device.bills.remove(rows)
                assertTrue(device.ledgerOf(list).nets.isEmpty(), "Balances go back")
                device.bills.settle()
                assertTrue(device.server.rows("bill_settlements").all { it.str("deleted_at") != null })
                assertEquals(3, device.bills.payment(rows[0]).size, "Held while taken back, for the Undo")
                device.bills.restore(rows)
                device.bills.settle()
                assertTrue(device.server.rows("bill_settlements").all { it.str("deleted_at") == null })
                assertEquals(2_500_000_000L, device.ledgerOf(list).nets["GBP"]?.get(PartyKey.member(SAM)))
            }
        }

    /** iOS SharedBillsBalancesTests.aPendingPaymentIsCancelledOnlyByItsRecorder. */
    @Test
    fun `a pending payment is cancelled only by its recorder`() =
        runTest {
            balances(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                val server = device.server
                val mine = server.putSettlement(list, from = device.me, to = SAM, amount = 100, status = "pending", createdBy = device.me)
                val samsToMe = server.putSettlement(list, from = SAM, to = device.me, amount = 200, status = "pending", createdBy = SAM)
                val others = server.putSettlement(list, from = alex, to = SAM, amount = 300, status = "pending", createdBy = alex)
                device.bills.refresh(listOf(list))

                fun row(id: UUID) = device.settlementsOf(list).first { it.id == id }
                val (myRow, samsRow, othersRow) = Triple(row(mine), row(samsToMe), row(others))
                assertTrue(
                    device.bills.canRemove(listOf(myRow)) && device.bills.canRestore(listOf(myRow)),
                    "Its recorder cancels it, and undoes that",
                )
                assertTrue(!device.bills.canRemove(listOf(samsRow)) && device.bills.canAnswer(samsRow), "The one who confirms it declines")
                assertFalse(device.bills.canRemove(listOf(othersRow)), "Not even the list's owner cancels someone else's")
                assertFailsWith<BillStoreError.PaymentForbidden> { device.bills.remove(listOf(row(others))) }
                assertTrue(device.bills.outbox.isEmpty())
                // The server agrees: someone else's pending record matches no row.
                val reply =
                    device.rest.billRequest(
                        "/rest/v1/bill_settlements?id=eq.${lower(others)}",
                        "PATCH",
                        obj("deleted_at" to "2026-11-12T10:00:00Z"),
                        "return=representation",
                    )
                assertTrue(reply.status == 200 && BillWire.parseRows(reply.body).isEmpty())
                // Its recorder's cancel and undo.
                val cancelled = row(mine)
                device.bills.remove(listOf(cancelled))
                device.bills.settle()
                assertTrue(server.row("bill_settlements", lower(mine))?.str("deleted_at") != null)
                device.bills.restore(listOf(cancelled))
                device.bills.settle()
                assertTrue(server.row("bill_settlements", lower(mine))?.str("deleted_at") == null && device.bills.lastError.value == null)
            }
        }

    /** iOS SharedBillsBalancesTests.aConfirmedPaymentIsUndoneByItsRecipientConfirmerOrOwner. */
    @Test
    fun `a confirmed payment is undone by its recipient, confirmer or owner`() =
        runTest {
            balances(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                val group = UUID.randomUUID()
                val server = device.server
                val toMe =
                    server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = 100,
                        status = "confirmed",
                        createdBy = SAM,
                        confirmedBy = device.me,
                    )
                val toGuest =
                    server.putSettlement(
                        list,
                        from = device.me,
                        toGuest = "Jo",
                        amount = 200,
                        status = "confirmed",
                        createdBy = device.me,
                    )
                val paidBySam =
                    server.putSettlement(
                        list,
                        from = device.me,
                        to = SAM,
                        amount = 300,
                        status = "confirmed",
                        createdBy = device.me,
                        confirmedBy = SAM,
                    )
                val others =
                    server.putSettlement(
                        list,
                        from = alex,
                        to = SAM,
                        amount = 400,
                        status = "confirmed",
                        createdBy = alex,
                        confirmedBy = SAM,
                    )
                // A settle-up I recorded that Sam confirmed: I received one row of it only.
                server.putSettlement(
                    list,
                    from = device.me,
                    to = SAM,
                    amount = 2340,
                    status = "confirmed",
                    createdBy = device.me,
                    group = group,
                    paid = paid(),
                    confirmedBy = SAM,
                )
                val half =
                    server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = 1000,
                        currency = "EUR",
                        status = "confirmed",
                        createdBy = device.me,
                        group = group,
                        paid = paid(),
                        confirmedBy = SAM,
                    )
                device.bills.refresh(listOf(list))

                fun row(id: UUID) = listOf(device.settlementsOf(list).first { it.id == id })
                val (toMeRow, toGuestRow, paidBySamRow, othersRow) = listOf(row(toMe), row(toGuest), row(paidBySam), row(others))
                assertTrue(device.bills.canRemove(toMeRow) && device.bills.canRestore(toMeRow), "Its recipient")
                assertTrue(device.bills.canRemove(toGuestRow) && device.bills.canRestore(toGuestRow), "Whoever confirmed it (for a guest)")
                assertFalse(device.bills.canRemove(paidBySamRow), "The payer named by someone else's confirmation can't erase it")
                assertFalse(device.bills.canRemove(othersRow))
                val converted = device.bills.payment(row(half)[0])
                assertTrue(converted.size == 2 && !device.bills.canRemove(converted), "Not when only one row is theirs")
                // Asked through one row, the whole payment is judged: it isn't theirs to take back.
                assertFailsWith<BillStoreError.PaymentForbidden> { device.bills.remove(row(half)) }
                assertTrue(device.bills.outbox.isEmpty())
                // The list's owner undoes a live confirmed one, but never brings one back they didn't receive or confirm.
                device.role = ShareRole.OWNER
                assertTrue(device.bills.canRemove(othersRow) && !device.bills.canRestore(othersRow))
                device.bills.remove(othersRow)
                device.bills.settle()
                assertTrue(server.row("bill_settlements", lower(others))?.str("deleted_at") != null && device.bills.lastError.value == null)
                assertFailsWith<BillStoreError.PaymentForbidden> { device.bills.restore(othersRow) }
                val reply =
                    device.rest.billRequest(
                        "/rest/v1/bill_settlements?id=eq.${lower(others)}",
                        "PATCH",
                        obj("deleted_at" to null),
                        "return=representation",
                    )
                assertTrue(BillWire.parseRows(reply.body).isEmpty(), "The server agrees (D34)")
            }
        }

    /** iOS SharedBillsBalancesTests.aDeclinedPaymentCantBeRestored. */
    @Test
    fun `a declined payment can't be restored`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val yesterday = device.server.clock.minusSeconds(86_400)
                val id =
                    device.server.putSettlement(
                        list,
                        from = device.me,
                        to = SAM,
                        amount = 2340,
                        status = "pending",
                        createdBy = device.me,
                        declined = yesterday,
                    )
                device.bills.refresh(listOf(list))
                val declined = assertNotNull(device.bills.declined(list).firstOrNull())
                assertTrue(declined.id == id && declined.declinedAt != null)
                assertTrue(
                    !device.bills.canRemove(listOf(declined)) && !device.bills.canRestore(listOf(declined)),
                    "Nobody touches a declined one",
                )
                assertFailsWith<BillStoreError.PaymentForbidden> { device.bills.restore(listOf(declined)) }
                val reply =
                    device.rest.billRequest(
                        "/rest/v1/bill_settlements?id=eq.${lower(id)}",
                        "PATCH",
                        obj("deleted_at" to null),
                        "return=representation",
                    )
                assertTrue(BillWire.parseRows(reply.body).isEmpty(), "The server agrees")
                // A group with a declined row can't come back, whoever asks.
                val group = UUID.randomUUID()
                val a =
                    device.server.putSettlement(
                        list,
                        from = device.me,
                        to = SAM,
                        amount = 1,
                        status = "pending",
                        createdBy = device.me,
                        group = group,
                        deleted = yesterday,
                    )
                device.server.putSettlement(
                    list,
                    from = device.me,
                    to = SAM,
                    amount = 2,
                    status = "pending",
                    createdBy = device.me,
                    group = group,
                    declined = yesterday,
                )
                val groupReply =
                    device.rest.billRequest(
                        "/rest/v1/bill_settlements?group_id=eq.${lower(group)}",
                        "PATCH",
                        obj("deleted_at" to null),
                        "return=representation",
                    )
                assertTrue(
                    groupReply.status == 400 &&
                        BillWire.errorMessage(groupReply.body) == "A group is one payment between two people, recorded at once",
                )
                assertTrue(device.server.row("bill_settlements", lower(a))?.str("deleted_at") != null)
            }
        }

    /** iOS SharedBillsBalancesTests.declinedPaymentsArePulledForThirtyDaysAndDismissedLocally. */
    @Test
    fun `declined payments are pulled for thirty days and dismissed locally`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val server = device.server
                val day = 86_400L
                val recent =
                    server.putSettlement(
                        list,
                        from = device.me,
                        to = SAM,
                        amount = 2340,
                        status = "pending",
                        createdBy = device.me,
                        declined = server.clock.minusSeconds(day),
                    )
                server.putSettlement(
                    list,
                    from = device.me,
                    to = SAM,
                    amount = 100,
                    status = "pending",
                    createdBy = device.me,
                    declined =
                        server.clock.minusSeconds(
                            31 * day,
                        ),
                )
                server.putSettlement(
                    list,
                    from = device.me,
                    to = SAM,
                    amount = 200,
                    status = "pending",
                    createdBy = device.me,
                    deleted = server.clock.minusSeconds(day),
                ) // cancelled, not declined
                server.putSettlement(
                    list,
                    from = alex,
                    to = SAM,
                    amount = 300,
                    status = "pending",
                    createdBy = alex,
                    declined = server.clock.minusSeconds(day),
                ) // not mine
                server.clearLog()
                device.bills.refresh(listOf(list))
                val get = server.log.first { it.method == "GET" && it.path == "/rest/v1/bill_settlements" }
                val since = SupabaseTimestamp.format(device.clock.now.minusSeconds(30 * day))
                assertTrue(
                    get.query.contains("or=(deleted_at.is.null,declined_at.gte.$since)") && !get.query.contains("&deleted_at=is.null"),
                )
                assertEquals(listOf(recent), device.bills.declined(list).map { it.id }, "Mine, declined in the last 30 days")
                assertTrue(device.settlementsOf(list).isEmpty(), "A declined payment never counts")
                device.bills.dismissDeclined(listOf(recent))
                assertTrue(device.bills.declined(list).isEmpty())
                // Kept per account on this device, across launches.
                device.restart()
                device.start()
                device.bills.refresh(listOf(list))
                assertTrue(
                    device.bills.declined(list).isEmpty() &&
                        device.bills.declinedByList.value[list]
                            ?.size == 2,
                )
                // Another account's dismissals aren't read.
                val file = File(device.directory, "bill-dismissed.json")
                val written =
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(file.readText()) as JsonObject
                assertEquals(JsonArray(listOf(JsonPrimitive(lower(recent)))), written["ids"])
                assertEquals(device.me, written.str("scope"))
                file.writeText(JsonObject(written + ("scope" to JsonPrimitive("someone-else"))).toString())
                device.restart()
                device.start()
                device.bills.refresh(listOf(list))
                assertEquals(listOf(recent), device.bills.declined(list).map { it.id })
                // Sign-out forgets them.
                device.bills.dismissDeclined(listOf(recent))
                assertTrue(file.isFile)
                device.bills.resetForAccountTransition()
                assertTrue(
                    !file.exists() &&
                        device.bills.dismissedDeclined.value
                            .isEmpty(),
                )
            }
            // An M7 server has no declined_at: the pull keeps M7's filter.
            val old = BillDevice(this)
            try {
                old.start()
                old.server.clearLog()
                val list = UUID.randomUUID()
                old.bills.refresh(listOf(list))
                val oldGet = old.server.log.first { it.method == "GET" && it.path == "/rest/v1/bill_settlements" }
                assertTrue(oldGet.query.startsWith("list_id=eq.${lower(list)}&deleted_at=is.null") && !oldGet.query.contains("or="))
            } finally {
                old.remove()
            }
        }

    /** iOS SharedBillsBalancesTests.theSettlementAlertOpensTheBalancesPrompt. */
    @Test
    fun `the settlement alert opens the balances prompt`() =
        runTest {
            // A payment's alert names its payment: its link stores it, lowercase, before its list; an account change forgets all three.
            val settings = InMemoryAppSettings()
            val list = lower(UUID.randomUUID())
            val settlement = UUID.randomUUID()
            balances { device ->
                val engine = SharedListSyncEngine(device.auth, FakeBackend(), InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
                val router = AppLinkRouter(settings, OutgoingShare(), InviteRedemption(device.auth, settings, engine, backgroundScope))
                router.open("clearlist://list?id=$list&settlement=${settlement.toString().uppercase()}")
                assertEquals(lower(settlement), settings[AppSetting.OPEN_SETTLEMENT_ID], "Stored lowercase")
                assertTrue(settings[AppSetting.OPEN_LIST_ID] == list && settings[AppSetting.OPEN_BILL_ID].isEmpty())
                assertNull(
                    DeepLink.parse("clearlist://list?id=$list&settlement=not-an-id")?.let {
                        (it as DeepLink.OpenList).settlementId
                    },
                )
                // A bill's alert still names its bill.
                val bill = UUID.randomUUID()
                router.open("clearlist://list?id=$list&bill=$bill")
                assertEquals(lower(bill), settings[AppSetting.OPEN_BILL_ID])
                // The push's data and tap: `settlementID` in, `&settlement=` out.
                val push =
                    assertNotNull(
                        SharedListPush.of(mapOf("listID" to list, "settlementID" to settlement.toString().uppercase()), "Alert", "Body"),
                    )
                assertEquals(settlement, push.settlementId)
                assertEquals(
                    "clearlist://list?id=${list.uppercase()}&settlement=${lower(settlement)}",
                    SharedListPush.link(UUID.fromString(list), null, settlement),
                )
                // An account transition forgets all three.
                SharedListAccountTransitions.forgetOpenRequests(settings)
                assertTrue(
                    listOf(AppSetting.OPEN_LIST_ID, AppSetting.OPEN_BILL_ID, AppSetting.OPEN_SETTLEMENT_ID).all { settings[it].isEmpty() },
                )

                // The list's Balances screen asks which payments wait for me: the prompt's.
                val listId = UUID.randomUUID()
                val group = UUID.randomUUID()
                device.server.putSettlement(
                    listId,
                    from = device.me,
                    to = SAM,
                    amount = 2340,
                    status = "pending",
                    createdBy = SAM,
                    group = group,
                    paid = paid(),
                )
                device.server.putSettlement(
                    listId,
                    from = SAM,
                    to = device.me,
                    amount = 1000,
                    currency = "EUR",
                    status = "pending",
                    createdBy = SAM,
                    group = group,
                    paid = paid(),
                )
                val single =
                    device.server.putSettlement(
                        listId,
                        from = SAM,
                        to = device.me,
                        amount = 700,
                        status = "pending",
                        createdBy = SAM,
                        at = device.server.clock.plusSeconds(60),
                    )
                device.server.putSettlement(listId, from = device.me, to = SAM, amount = 50, status = "pending", createdBy = device.me)
                device.bills.refresh(listOf(listId))
                val waiting = device.bills.toConfirm(listOf(listId))
                assertTrue(
                    waiting.size == 2 && waiting.first().groupId == group && waiting.last().id == single,
                    "One per payment, oldest first",
                )
            }
        }

    /** iOS SharedBillsBalancesTests.recurrenceBindingsWaitForTheBalancesProbe. */
    @Test
    fun `recurrence bindings wait for the balances probe`() =
        runTest {
            assertEquals("/rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000", BillWire.BALANCES_PROBE_PATH)
            val device = BillDevice(this)
            try {
                device.server.hasBalances = null
                device.start()
                assertTrue(device.bills.isAvailable.value == true && device.bills.balancesAvailable.value == null)
                val factory = RealtimeSocketFactory { _, _, _ -> SilentSocketForBalances }
                val realtime = RealtimeClient(backgroundScope, factory, "https://example.invalid", "anon") { "token" }
                val store = InMemoryStore()
                val list =
                    ClearList(
                        name = "Flat",
                        isSharedRemotely = true,
                        sharedAccountScope = device.me,
                        shareRole = ShareRole.OWNER,
                        shareOwnerId = device.me,
                        backupAccountScope = device.me,
                    )
                store.saveList(list)
                val engine =
                    SharedListSyncEngine(
                        device.auth,
                        FakeBackend().apply { offline = true },
                        store,
                        InMemoryPreferenceStore(),
                        backgroundScope,
                        realtime = realtime,
                        bills = device.bills,
                    )
                engine.configure()
                runCurrent()
                device.bills.settle()
                engine.subscribe(list)
                runCurrent()
                device.bills.settle()

                fun templatePulls() =
                    device.server.log.count {
                        it.method == "GET" &&
                            it.path == "/rest/v1/bill_recurrences" &&
                            it.query.startsWith("list_id=")
                    }
                assertEquals(
                    CoopChannel.billBindings(listOf(list.id)),
                    engine.boundBindings(list.id)?.filter { it.table.startsWith("bill") },
                )
                assertEquals(0, templatePulls(), "No template pull either")

                device.server.hasBalances = true
                device.bills.probeIfNeeded()
                runCurrent()
                device.bills.settle()
                assertEquals(true, device.bills.balancesAvailable.value)
                assertEquals(
                    CoopChannel.billBindings(listOf(list.id), balances = true),
                    engine.boundBindings(list.id)?.filter { it.table.startsWith("bill") },
                )
                assertEquals(1, templatePulls(), "Joined again and pulled")
                // A template on the channel reaches the bills through the engine (the engine hands over its table too).
                val template = UUID.randomUUID()
                realtime.channel(CoopChannel.topic(list.id)).onPostgresChange?.invoke(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.INSERT,
                        "bill_recurrences",
                        obj(
                            "id" to lower(template),
                            "list_id" to lower(list.id),
                            "created_by" to SAM,
                            "name" to "Rent",
                            "currency" to "GBP",
                            "amount_minor" to 120_000,
                            "repeats" to "monthly",
                            "anchor_date" to "2026-12-01",
                            "shares" to JsonArray(emptyList()),
                            "paused" to false,
                            "next_index" to 0,
                            "next_due" to "2026-12-01",
                            "updated_at" to device.server.stamp(),
                        ),
                        JsonObject(emptyMap()),
                    ),
                )
                runCurrent()
                assertEquals(listOf(template), device.bills.recurrences(list.id).map { it.id })
                engine.unsubscribe(list.id)

                // A server without M8: no bindings, no pulls, ever.
                val old = BillDevice(this)
                try {
                    old.start()
                    assertEquals(false, old.bills.balancesAvailable.value)
                    old.bills.refresh(listOf(list.id))
                    assertFalse(old.server.log.any { it.path == "/rest/v1/bill_recurrences" && it.query.startsWith("list_id=") })
                } finally {
                    old.remove()
                }
            } finally {
                device.remove()
            }
        }

    /** iOS SharedBillsBalancesTests.recurrenceRowsApplyByTheEchoRule. */
    @Test
    fun `recurrence rows apply by the echo rule`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val id = UUID.randomUUID()
                device.bills.refresh(listOf(list))

                fun template(
                    name: String,
                    stamp: String?,
                    deleted: Boolean = false,
                ) = obj(
                    "id" to lower(id),
                    "list_id" to lower(list),
                    "created_by" to SAM,
                    "name" to name,
                    "currency" to "GBP",
                    "amount_minor" to 120_000,
                    "repeats" to "monthly",
                    "anchor_date" to "2026-11-01",
                    "shares" to
                        JsonArray(
                            listOf(
                                obj("user_id" to device.me, "weight" to 1, "parts" to 360_360),
                                obj("user_id" to SAM, "weight" to 1, "parts" to 360_360),
                            ),
                        ),
                    "paused" to false,
                    "next_index" to 1,
                    "next_due" to "2026-12-01",
                    "payer_user_id" to SAM,
                    "payer_guest" to null,
                    "deleted_at" to if (deleted) "2026-11-12T10:00:00Z" else null,
                    "updated_at" to stamp,
                )

                fun change(
                    kind: RealtimePostgresChange.Kind,
                    row: JsonObject,
                ) = device.bills.apply(RealtimePostgresChange(kind, "bill_recurrences", row, JsonObject(emptyMap())))
                val first = device.server.stamp()
                val later = device.server.stamp()
                val latest = device.server.stamp()
                val last = device.server.stamp()
                change(RealtimePostgresChange.Kind.INSERT, template("Rent", later))
                val shown = assertNotNull(device.bills.recurrences(list).firstOrNull())
                assertTrue(shown.name == "Rent" && shown.nextIndex == 1 && shown.nextDue == "2026-12-01")
                assertEquals(
                    RecurrenceSnapshot.Payer
                        .Member(SAM),
                    shown.payer,
                )
                assertTrue(
                    shown.shares.map { it.parts } ==
                        listOf(
                            360_360L,
                            360_360L,
                        ) &&
                        shown.shares.first().userId == device.me &&
                        !shown.paused,
                )
                change(RealtimePostgresChange.Kind.UPDATE, template("Old name", first))
                assertEquals(
                    "Rent",
                    device.bills
                        .recurrences(list)
                        .first()
                        .name,
                    "An older stamp is ignored",
                )
                change(RealtimePostgresChange.Kind.UPDATE, template("Rent (flat 2)", latest))
                assertEquals(
                    "Rent (flat 2)",
                    device.bills
                        .recurrences(list)
                        .first()
                        .name,
                )
                change(RealtimePostgresChange.Kind.UPDATE, template("Rent (flat 2)", last, deleted = true))
                assertTrue(device.bills.recurrences(list).isEmpty(), "A tombstone hides it")
                // A row the stamp can't order is applied, and the list pulled.
                device.server.clearLog()
                change(RealtimePostgresChange.Kind.UPDATE, template("Unstamped", null))
                device.bills.settle()
                assertTrue("GET bill_recurrences" in names(device.server.log))
                assertTrue("bill_recurrences" in SharedBills.tableNames, "The engine hands its changes over")
            }
        }

    /** iOS SharedBillsBalancesTests.aServerWithoutM8KeepsBalancesButHidesItsFeatures. */
    @Test
    fun `a server without M8 keeps balances but hides its features`() =
        runTest {
            val device = BillDevice(this) // M7's server: no 20261107170000
            try {
                device.start()
                assertTrue(device.bills.isAvailable.value == true && device.bills.balancesAvailable.value == false)
                val list = UUID.randomUUID()
                // Its settlements have no status: they count (M7 had no settlement UI, so none exist in practice).
                device.server.put(
                    "bill_settlements",
                    obj(
                        "id" to lower(UUID.randomUUID()),
                        "list_id" to lower(list),
                        "from_user_id" to SAM,
                        "to_user_id" to device.me,
                        "amount_minor" to 1000,
                        "currency" to "GBP",
                        "created_by" to SAM,
                    ),
                )
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                assertFalse(device.server.log.any { it.path == "/rest/v1/bill_recurrences" })
                assertEquals(1000L, device.ledgerOf(list).nets["GBP"]?.get(PartyKey.member(SAM)))
                // No shared Mark as Paid (it would count at once), groups, templates, quick expenses or payment links.
                assertFalse(device.bills.canRecord(me, sam, list))
                assertFailsWith<BillStoreError.Unavailable> { device.bills.record(one(me, sam, 100), list) }
                assertTrue(!device.bills.canCreateExpense(list) && !device.bills.canCreateRecurrence(list))
                val taxi =
                    QuickExpense(
                        "Taxi",
                        3000,
                        "GBP",
                        "2026-11-12",
                        BillPerson.Me,
                        listOf(BillPerson.Me),
                        null,
                    )
                assertFailsWith<BillStoreError.Unavailable> { device.bills.createExpense(taxi, list) }
                val rent =
                    RecurrenceDraft(
                        "Rent",
                        120_000,
                        "GBP",
                        "monthly",
                        "2026-11-12",
                        BillPerson.Me,
                        listOf(BillPerson.Me),
                    )
                assertFailsWith<BillStoreError.Unavailable> { device.bills.createRecurrence(rent, list) }
                val links = PaymentLinksRepository(device.auth, device.rest, { device.bills.balancesAvailable.value })
                device.server.clearLog()
                assertNull(links.links(list))
                assertTrue(device.server.log.isEmpty(), "Not asked")
                assertTrue(device.bills.outbox.isEmpty())

                // While the probe hasn't answered, one row is queued as usual; a group waits for the M8 server.
                val unknown = BillDevice(this)
                try {
                    unknown.server.hasBalances = null
                    unknown.start()
                    assertTrue(unknown.bills.balancesAvailable.value == null && unknown.bills.canRecord(me, sam, list))
                    unknown.server.offline = true
                    unknown.bills.record(one(me, sam, 100), list)
                    assertEquals(1, unknown.bills.outbox.size)
                    val group =
                        SettlementPlan(
                            listOf(SettlementPlan.Row(me, sam, 1, "GBP"), SettlementPlan.Row(me, sam, 2, "GBP")),
                            UUID.randomUUID(),
                            null,
                        )
                    assertFailsWith<BillStoreError.Unavailable> { unknown.bills.record(group, list) }
                } finally {
                    unknown.remove()
                }
            } finally {
                device.remove()
            }
        }

    /** iOS SharedBillsBalancesTests.settlementRowsApplyByTheEchoRule. */
    @Test
    fun `settlement rows apply by the echo rule`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val id = device.bills.record(one(me, sam, 2340), list)[0]
                device.bills.settle()
                val pending = assertNotNull(device.server.row("bill_settlements", lower(id)))

                fun change(row: JsonObject) =
                    device.bills.apply(
                        RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bill_settlements", row, JsonObject(emptyMap())),
                    )
                // Sam confirms on their phone: an UPDATE of the status, later by the stamp. The balance moves.
                val confirmed =
                    JsonObject(
                        pending +
                            mapOf(
                                "status" to JsonPrimitive("confirmed"),
                                "confirmed_by" to JsonPrimitive(SAM),
                                "confirmed_at" to JsonPrimitive("2026-11-12T11:00:00Z"),
                                "updated_at" to JsonPrimitive(device.server.stamp()),
                            ),
                    )
                change(confirmed)
                assertEquals(BillSettlementStatus.CONFIRMED, device.settlementsOf(list).first().status)
                assertEquals(2340L, device.ledgerOf(list).nets["GBP"]?.get(PartyKey.member(device.me)))
                // A late copy of the pending row is older: ignored.
                change(pending)
                assertEquals(BillSettlementStatus.CONFIRMED, device.settlementsOf(list).first().status)
                // list-notify's mark, later: nothing shown changes.
                val marked =
                    JsonObject(
                        confirmed +
                            mapOf(
                                "notified_at" to JsonPrimitive("2026-11-12T11:00:01Z"),
                                "updated_at" to JsonPrimitive(device.server.stamp()),
                            ),
                    )
                val before = device.settlementsOf(list).first()
                change(marked)
                val after = device.settlementsOf(list).first()
                assertEquals(before, after.copy(notifiedAt = null))
                // A decline from Sam's phone: a tombstone with declined_at. It goes from the balance and is told to me.
                val other = device.bills.record(one(me, sam, 990), list)[0]
                device.bills.settle()
                val now = SupabaseTimestamp.format(device.clock.now)
                val declined =
                    JsonObject(
                        assertNotNull(device.server.row("bill_settlements", lower(other))) +
                            mapOf(
                                "deleted_at" to JsonPrimitive(now),
                                "declined_at" to JsonPrimitive(now),
                                "updated_at" to JsonPrimitive(device.server.stamp()),
                            ),
                    )
                change(declined)
                assertTrue(device.settlementsOf(list).none { it.id == other } && device.bills.declined(list).map { it.id } == listOf(other))
            }
        }

    /** iOS SharedBillsBalancesTests.aCancelAndItsUndoAreSentAloneInOrder. */
    @Test
    fun `a cancel and its undo are sent alone in order`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                device.server.offline = true
                val plan =
                    assertNotNull(
                        SettleUp.plan(
                            BalanceRow("GBP", PartyKey.member(device.me), PartyKey.member(SAM), 1_500_000_000),
                            1_500_000_000,
                            emptyMap(),
                            PartyKey.member(device.me),
                        ),
                    )
                device.bills.record(plan, list)
                val rows = device.settlementsOf(list)
                device.bills.remove(rows)
                assertTrue(device.settlementsOf(list).isEmpty())
                device.bills.restore(rows)
                assertEquals(2, device.settlementsOf(list).size, "Held, so the Undo shows at once offline")
                assertEquals(
                    listOf(BillOp.Kind.INSERT_MANY, BillOp.Kind.PATCH, BillOp.Kind.PATCH),
                    device.bills.outbox.map {
                        it.kind
                    },
                    "Barriers: nothing merged",
                )
                assertTrue(
                    device.bills.outbox
                        .drop(1)
                        .all { it.byGroup },
                )
                // Killed and launched again: the queue survives, groups and all.
                device.restart()
                assertEquals(listOf(BillOp.Kind.INSERT_MANY, BillOp.Kind.PATCH, BillOp.Kind.PATCH), device.bills.outbox.map { it.kind })
                assertTrue(
                    device.bills.outbox
                        .drop(1)
                        .all { it.byGroup },
                )
                device.server.offline = false
                device.server.clearLog()
                device.start()
                device.bills.flush()
                device.bills.settle()
                val group = assertNotNull(rows.first().groupId)
                assertEquals(
                    listOf("POST bill_settlements", "PATCH bill_settlements", "PATCH bill_settlements", "POST /functions/v1/list-notify"),
                    names(device.server.writes),
                )
                assertTrue(
                    device.server.writes
                        .subList(1, 3)
                        .all { it.query == "group_id=eq.${lower(group)}" },
                )
                assertTrue(device.server.rows("bill_settlements").all { it.str("deleted_at") == null && it.str("status") == "pending" })
                assertTrue(device.bills.outbox.isEmpty() && device.bills.lastError.value == null)

                // A single row's cancel and undo are barriers too: never merged into its unsent insert, nor into each other.
                device.server.offline = true
                val lone = device.bills.record(one(me, sam, 4242), list)[0]
                val loneRow = device.settlementsOf(list).first { it.id == lone }
                device.bills.remove(listOf(loneRow))
                device.bills.restore(listOf(loneRow))
                assertEquals(listOf(BillOp.Kind.INSERT, BillOp.Kind.PATCH, BillOp.Kind.PATCH), device.bills.outbox.map { it.kind })
                assertTrue(
                    device.bills.outbox
                        .first()
                        .objectBody["deleted_at"] == null,
                    "The insert never carries a tombstone",
                )
                assertTrue(
                    device.bills.outbox
                        .drop(1)
                        .none { it.byGroup },
                )
            }
        }

    /** iOS SharedBillsBalancesTests.paymentRefusalsAreExplained. */
    @Test
    fun `payment refusals are explained`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val server = device.server
                // A group that joins rows an earlier request wrote: refused (23514), "couldn't be recorded".
                val group = UUID.randomUUID()
                server.putSettlement(list, from = device.me, to = SAM, amount = 5, status = "pending", createdBy = device.me, group = group)
                val plan = SettlementPlan(listOf(SettlementPlan.Row(me, sam, 1, "GBP"), SettlementPlan.Row(me, sam, 2, "GBP")), group, null)
                device.bills.record(plan, list)
                device.bills.settle()
                assertTrue(
                    device.bills.lastError.value
                        ?.message == "This payment couldn't be recorded." &&
                        device.bills.outbox.isEmpty(),
                )

                // Someone who isn't on the list (the guard's 23514) and RLS (42501).
                suspend fun refusedWith(
                    status: Int,
                    code: String,
                    message: String,
                ): String? {
                    server.intercept = { sent ->
                        if (sent.method == "POST" &&
                            sent.path == "/rest/v1/bill_settlements"
                        ) {
                            stubReply(status, obj("code" to code, "message" to message))
                        } else {
                            null
                        }
                    }
                    try {
                        device.bills.record(one(me, sam, 10L + (server.log.size % 8_000)), list)
                        device.bills.settle()
                        return device.bills.lastError.value
                            ?.message
                    } finally {
                        server.intercept = null
                    }
                }
                assertEquals(
                    "This payment couldn't be recorded.",
                    refusedWith(400, "23514", "A settlement is between two people on the list"),
                )
                assertEquals("This payment couldn't be recorded.", refusedWith(400, "23514", "A bill is settled in its own currency"))
                assertEquals("You can't change this payment.", refusedWith(403, "42501", "Not a member of this list"))
                // A refused record takes its queued cancel with it.
                server.offline = true
                val id = device.bills.record(one(me, sam, 4321), list)[0]
                device.bills.remove(listOf(device.settlementsOf(list).first { it.id == id }))
                server.offline = false
                server.intercept = { sent ->
                    if (sent.method == "POST" && sent.path == "/rest/v1/bill_settlements") {
                        stubReply(400, obj("code" to "23514", "message" to "A settlement is between two people on the list"))
                    } else {
                        null
                    }
                }
                server.clearLog()
                device.bills.flush()
                device.bills.settle()
                server.intercept = null
                assertTrue(names(server.writes) == listOf("POST bill_settlements") && device.bills.outbox.isEmpty())
                // A take-back that matches nothing, or a group in part (at commit): "You can't change this payment."
                val mine = device.bills.record(one(me, sam, 777), list)[0]
                device.bills.settle()
                // As if someone else had recorded it.
                server.changeSettlement(UUID.fromString(lower(mine))) { it["created_by"] = JsonPrimitive(alex) }
                device.bills.remove(listOf(device.settlementsOf(list).first { it.id == mine }))
                device.bills.settle()
                assertEquals(
                    "You can't change this payment.",
                    device.bills.lastError.value
                        ?.message,
                )
                // A bill past the gross cap, refused by the server: "This bill is too large to split."
                server.intercept = { sent ->
                    if (sent.method == "POST" && sent.path == "/rest/v1/bills") {
                        stubReply(400, obj("code" to "23514", "message" to "The bill is too large to split"))
                    } else {
                        null
                    }
                }
                device.createBill(list)
                server.intercept = null
                assertEquals(
                    "This bill is too large to split.",
                    device.bills.lastError.value
                        ?.message,
                )
            }
        }

    /** iOS SharedBillsBalancesTests.signOutForgetsBalancesState. */
    @Test
    fun `sign out forgets balances state`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val server = device.server
                server.putSettlement(
                    list,
                    from = device.me,
                    to = SAM,
                    amount = 100,
                    status = "pending",
                    createdBy = device.me,
                    declined = server.clock.minusSeconds(60),
                )
                server.putSettlement(list, from = SAM, to = device.me, amount = 2340, status = "pending", createdBy = SAM)
                device.bills.createRecurrence(
                    RecurrenceDraft(
                        "Rent",
                        120_000,
                        "GBP",
                        "monthly",
                        "2026-11-20",
                        BillPerson.Me,
                        listOf(
                            BillPerson.Me,
                            BillPerson
                                .Member(SAM),
                        ),
                    ),
                    list,
                )
                device.bills.settle()
                device.bills.refresh(listOf(list))
                device.bills.record(one(sam, me, 2340), list) // waiting for me: the prompt
                device.bills.settle()
                assertTrue(device.bills.confirmRequest.value != null && device.bills.recurrences(list).isNotEmpty())
                assertTrue(device.bills.declined(list).isNotEmpty() && device.bills.hasPulled(list))
                // A list I'm no longer on: its templates, declined payments, prompt and pull mark go.
                device.bills.forget(listOf(list))
                assertTrue(device.bills.recurrences(list).isEmpty() && device.bills.declined(list).isEmpty())
                assertTrue(device.bills.confirmRequest.value == null && !device.bills.hasPulled(list))
                // Sign-out: all of it, and the probe's answer.
                device.bills.refresh(listOf(list))
                device.bills.dismissDeclined(listOf(UUID.randomUUID()))
                device.bills.resetForAccountTransition()
                assertTrue(
                    device.bills.balancesAvailable.value == null &&
                        device.bills.recurrencesByList.value
                            .isEmpty() &&
                        device.bills.declinedByList.value
                            .isEmpty(),
                )
                assertTrue(
                    device.bills.dismissedDeclined.value
                        .isEmpty() &&
                        device.bills.lastPulled.value
                            .isEmpty(),
                )
                // The engine forgets co-members' payment links with the account, and a list's when the user leaves it.
                val links = PaymentLinksRepository(device.auth, device.rest, { true }, { device.clock.now })
                server.paymentLinkRows = listOf(obj("user_id" to SAM, "monzo" to "sam-smith", "paypal" to null, "revolut" to null))
                val read = links.links(list)
                assertEquals("sam-smith", read?.get(SAM)?.monzo)
                val engine =
                    SharedListSyncEngine(
                        device.auth,
                        FakeBackend(),
                        InMemoryStore(),
                        InMemoryPreferenceStore(),
                        backgroundScope,
                        bills = device.bills,
                        paymentLinks = links,
                    )
                // A list the user leaves forgets its links (the engine's forgetList)...
                assertNotNull(links.cachedLinks(list))
                engine.forgetList(list)
                assertNull(links.cachedLinks(list))
                // ...and the account's go with the account.
                assertNotNull(links.links(list))
                engine.resetForAccountTransition()
                assertNull(links.cachedLinks(list))
            }
        }

    /**
     * iOS SharedBillsBalancesTests.aTemplateChangeOnTheListsChannelReachesTheRecurringBills (T8 review): a `bill_recurrences` change
     * on the list's channel reaches the recurring bills, by the echo rule, and its tombstone hides the template.
     */
    @Test
    fun `a template change on the lists channel reaches the recurring bills`() =
        runTest {
            balances { device ->
                val factory = RealtimeSocketFactory { _, _, _ -> SilentSocketForBalances }
                val realtime = RealtimeClient(backgroundScope, factory, "https://example.invalid", "anon") { "token" }
                val store = InMemoryStore()
                val list =
                    ClearList(
                        name = "Flat",
                        isSharedRemotely = true,
                        sharedAccountScope = device.me,
                        shareRole = ShareRole.OWNER,
                        shareOwnerId = device.me,
                        backupAccountScope = device.me,
                    )
                store.saveList(list)
                val engine =
                    SharedListSyncEngine(
                        device.auth,
                        FakeBackend().apply { offline = true },
                        store,
                        InMemoryPreferenceStore(),
                        backgroundScope,
                        realtime = realtime,
                        bills = device.bills,
                    )
                engine.configure()
                runCurrent()
                device.bills.settle()
                engine.subscribe(list)
                runCurrent()
                device.bills.settle()
                assertTrue(engine.boundBindings(list.id)?.any { it.table == "bill_recurrences" } == true, "Bound on an M8 server")
                val id = UUID.randomUUID()

                fun row(deletedAt: String?) =
                    obj(
                        "id" to lower(id),
                        "list_id" to lower(list.id),
                        "created_by" to SAM,
                        "name" to "Rent",
                        "currency" to "GBP",
                        "amount_minor" to 120_000,
                        "repeats" to "monthly",
                        "anchor_date" to "2026-11-01",
                        "shares" to
                            JsonArray(
                                listOf(
                                    obj("user_id" to device.me, "weight" to 1, "parts" to 360_360),
                                    obj("user_id" to SAM, "weight" to 1, "parts" to 360_360),
                                ),
                            ),
                        "paused" to false,
                        "next_index" to 1,
                        "next_due" to "2026-12-01",
                        "payer_user_id" to SAM,
                        "payer_guest" to null,
                        "deleted_at" to deletedAt,
                        "updated_at" to device.server.stamp(),
                    )
                val channel = realtime.channel(CoopChannel.topic(list.id))
                channel.onPostgresChange?.invoke(
                    RealtimePostgresChange(RealtimePostgresChange.Kind.INSERT, "bill_recurrences", row(null), JsonObject(emptyMap())),
                )
                runCurrent()
                assertEquals(listOf(id), device.bills.recurrences(list.id).map { it.id }, "Sam's template shows")
                assertEquals("2026-12-01", device.bills.recurrence(id)?.nextDue)
                channel.onPostgresChange?.invoke(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.UPDATE,
                        "bill_recurrences",
                        row("2026-11-12T10:00:00Z"),
                        JsonObject(emptyMap()),
                    ),
                )
                runCurrent()
                assertTrue(device.bills.recurrences(list.id).isEmpty(), "Its tombstone hides it")
                engine.unsubscribe(list.id)
            }
        }

    /** iOS SharedBillsBalancesTests.aDeclinedPaymentIsToldToItsRecorderToo (T8 review): told to the recorder as to the payer (§9.3). */
    @Test
    fun `a declined payment is told to its recorder too`() =
        runTest {
            balances(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                val yesterday = device.server.clock.minusSeconds(86_400)
                // The owner recorded Alex's payment to Sam, and Sam hasn't received it; Alex's own record of another isn't mine.
                val recorded =
                    device.server.putSettlement(
                        list,
                        from = alex,
                        to = SAM,
                        amount = 900,
                        status = "pending",
                        createdBy = device.me,
                        declined = yesterday,
                    )
                device.server.putSettlement(
                    list,
                    from = alex,
                    to = SAM,
                    amount = 300,
                    status = "pending",
                    createdBy = alex,
                    declined = yesterday,
                )
                device.bills.refresh(listOf(list))
                assertEquals(
                    2,
                    device.bills.declinedByList.value[list]
                        ?.size,
                )
                assertEquals(listOf(recorded), device.bills.declined(list).map { it.id }, "Its recorder is told, as its payer would be")
                val who = BalanceNames(PartyKey.member(device.me), mapOf(SAM to "Sam", alex to "Alex"))
                val rows =
                    PaymentRows.rows(
                        emptyList(),
                        device.bills.declined(list),
                        device.me,
                        who,
                        BalanceMath.ledger(emptyList(), emptyList()),
                        java.util.Locale.UK,
                    )
                assertEquals(listOf(PaymentRow.Role.DECLINED), rows.map { it.role })
                assertTrue(rows.first().canDismiss)
                assertEquals("Sam hasn't received your £9.00 yet", rows.first().text)
            }
        }

    /**
     * iOS BalanceScreensTests.theOwnerRemovesSomeoneElsesPaymentWithoutAnUndo (T8 review): on a shared list the toast's Undo is
     * offered only to someone who may bring the payment back (D34).
     */
    @Test
    fun `the owner removes someone else's payment without an undo`() =
        runTest {
            balances(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                val theirs =
                    device.server.putSettlement(
                        list,
                        from = alex,
                        to = SAM,
                        amount = 400,
                        status = "confirmed",
                        createdBy = alex,
                        confirmedBy = SAM,
                    )
                val toMe =
                    device.server.putSettlement(
                        list,
                        from = SAM,
                        to = device.me,
                        amount = 100,
                        status = "confirmed",
                        createdBy = SAM,
                        confirmedBy = device.me,
                    )
                device.bills.refresh(listOf(list))
                val actions = BalanceActions(device.bills, device.bills)
                val removed = actions.remove(listOf(device.settlementsOf(list).first { it.id == theirs }))
                assertTrue(removed.message == "Payment removed." && removed.undo == null, "The owner undoes it but never brings it back")
                val mine = actions.remove(listOf(device.settlementsOf(list).first { it.id == toMe }))
                assertEquals(listOf(toMe), mine.undo?.map { it.id }, "Its recipient can")
                actions.restore(assertNotNull(mine.undo))
                device.bills.settle()
                assertTrue(device.settlementsOf(list).map { it.id } == listOf(toMe) && device.bills.lastError.value == null)
            }
        }

    /**
     * iOS SignOutForgetsBalancesState's T8 halves: the prompt's memory (the old account's session ends too) and the account's
     * exchange-rate back-off, through the engine; the rates themselves are public and stay.
     */
    @Test
    fun `sign out forgets the prompt memory and the exchange rate back off`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val server = device.server
                server.putSettlement(list, from = SAM, to = device.me, amount = 2340, status = "pending", createdBy = SAM)
                device.bills.refresh(listOf(list))
                val asked = assertNotNull(device.bills.toConfirm(listOf(list)).firstOrNull())
                device.bills.promptMemory.markAsked(asked)
                assertNull(device.bills.promptMemory.next(listOf(asked)))
                device.bills.resetForAccountTransition()
                assertEquals(
                    asked.id,
                    device.bills.promptMemory
                        .next(listOf(asked))
                        ?.id,
                    "Asked again in the next account's session",
                )
                val clock = device.clock
                val rates = FxRates(device.auth, device.rpc, File(device.directory, "fx-rates.json"), backgroundScope) { clock.now }
                server.scripted["/functions/v1/fx"] =
                    ArrayDeque(listOf(429 to obj("error" to "Too soon", "code" to "rate_limited", "retryAfter" to 600)))
                rates.refreshIfNeeded()
                assertTrue(rates.notBefore != null && !rates.needsRefresh, "Backing off for this account")
                val engine =
                    SharedListSyncEngine(
                        device.auth,
                        FakeBackend(),
                        InMemoryStore(),
                        InMemoryPreferenceStore(),
                        backgroundScope,
                        bills = device.bills,
                        fxRates = rates,
                    )
                engine.resetForAccountTransition()
                assertNull(rates.notBefore)
            }
        }

    // Quick expenses (iOS QuickExpenseTests, the shared halves)

    /**
     * iOS QuickExpenseTests.thePreviewsPenniesAreTheOnesStored, the shared half (the M8 milestone review): £10.00 three ways leaves a
     * tied penny; the sheet's preview (its own bill id) and the bill saved under that id give it to the same person.
     */
    @Test
    fun `the preview's pennies are the ones stored on a shared list`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                repeat(12) { round ->
                    val form =
                        com.mwbm.clearlist.core.featureslogic.ExpenseForm(
                            name = "Taxi $round",
                            amountText = "10.00",
                            currency = "GBP",
                            date = "2026-11-12",
                            people =
                                listOf(
                                    com.mwbm.clearlist.core.featureslogic.ExpenseForm
                                        .Person(Me, "You"),
                                    com.mwbm.clearlist.core.featureslogic.ExpenseForm
                                        .Person(guest("Sam"), "Sam"),
                                    com.mwbm.clearlist.core.featureslogic.ExpenseForm
                                        .Person(guest("Alex"), "Alex"),
                                ),
                            locale = java.util.Locale.UK,
                        )
                    val billId = UUID.randomUUID()
                    val preview = form.amounts(billId)
                    assertEquals(listOf(333L, 333L, 334L), preview.values.sorted())
                    val bill = device.bills.createExpense(assertNotNull(form.expense()).copy(billId = billId), list)
                    assertEquals(billId, bill.id, "Saved under the id it was previewed with")
                    val result = assertNotNull(BillMath.split(bill.input))
                    val stored =
                        bill.participants.associate { place ->
                            val person = if (place.userId == device.me) Me else guest(assertNotNull(place.name))
                            person to (result.shares[place.id]?.total ?: 0L)
                        }
                    assertEquals(preview, stored, "round $round")
                }
            }
        }

    /** iOS QuickExpenseTests.aSharedExpenseQueuesOneLineThenClosesTheBill. */
    @Test
    fun `a shared expense queues one line then closes the bill`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                assertTrue(device.bills.canCreateExpense(list))
                val taxi = QuickExpense("Taxi", 3000, "GBP", "2026-11-12", Me, listOf(Me, member(SAM), guest("Jo")), null)
                device.server.offline = true
                val bill = device.bills.createExpense(taxi, list)
                assertEquals(
                    listOf(
                        "insert bills",
                        "insertMany bill_participants",
                        "insertMany bill_lines",
                        "claim bill_claims",
                        "claim bill_claims",
                        "claim bill_claims",
                        "patch bills",
                        "patch bills",
                    ),
                    device.bills.outbox.map { "${it.kind.raw} ${it.table}" },
                )
                assertEquals(
                    obj("status" to "closed"),
                    device.bills.outbox
                        .last()
                        .body,
                    "Closed last, alone (a barrier)",
                )
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertTrue(
                    !shown.isOpen && shown.source == BillSource.EXPENSE && shown.lines.size == 1 && shown.payer?.userId == device.me,
                    "Shown closed at once",
                )
                device.server.offline = false
                device.server.clearLog()
                device.bills.flush()
                device.bills.settle()
                assertEquals(
                    listOf(
                        "POST bills",
                        "POST bill_participants",
                        "POST bill_participants",
                        "POST bill_lines",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_claims",
                        "PATCH bills",
                        "PATCH bills",
                    ),
                    names(device.server.writes),
                    "No announcement: it's closed and nobody picks",
                )
                val insert = body(device.server.writes.first())
                assertTrue(insert.str("source") == "expense" && insert.str("status") == "open" && insert.str("merchant") == "Taxi")
                assertTrue(insert.str("bill_date") == "2026-11-12" && insert.long("service_minor") == 0L)
                val line = bodies(device.server.writes[3]).first()
                assertTrue(line.str("name") == "Taxi" && line.long("quantity") == 1L && line.long("total_minor") == 3000L)
                val parts =
                    device.server.writes
                        .filter { it.path == "/rest/v1/bill_claims" }
                        .mapNotNull { body(it).long("parts") }
                assertEquals(listOf(240_240L, 240_240L, 240_240L), parts.sorted())
                val stored = assertNotNull(device.server.row("bills", lower(bill.id)))
                assertTrue(stored.str("status") == "closed" && device.bills.outbox.isEmpty() && device.bills.lastError.value == null)
                // Everyone in the split owes the payer their share: Sam and Jo owe me.
                val ledger = BalanceMath.ledger(device.bills.billsNow(list), emptyList())
                assertEquals(2000L, ledger.nets["GBP"]?.get(PartyKey.member(device.me)))
                assertTrue(ledger.unclaimed.isEmpty())
                assertNull(
                    BillText
                        .billToPick(device.bills.billsNow(list), SAM, emptySet()),
                )
                // Viewers don't add expenses; on a server without M8, nobody does (its CHECK refuses `expense`).
                device.role = ShareRole.VIEWER
                assertFailsWith<BillStoreError.Forbidden> { device.bills.createExpense(taxi, list) }
            }
        }

    /** iOS QuickExpenseTests.aSharedExpenseEditReopensChangesAndCloses. */
    @Test
    fun `a shared expense edit reopens, changes and closes`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                val dinner = QuickExpense("Dinner", 9000, "GBP", "2026-11-12", member(SAM), listOf(Me, member(SAM), guest("Jo")), null)
                val bill = device.bills.createExpense(dinner, list)
                device.bills.settle()
                val jo =
                    assertNotNull(
                        device.bills
                            .billNow(bill.id)
                            ?.participants
                            ?.first { it.isGuest },
                    )
                // Jo goes, Alex joins, by shares 2 : 1 : 1, 100.00, and I paid.
                val edited =
                    dinner.copy(
                        amountMinor = 10_000,
                        payer = Me,
                        people = listOf(Me, member(SAM), member(alex)),
                        weights = listOf(2, 1, 1),
                    )
                device.server.clearLog()
                device.bills.updateExpense(edited, bill.id)
                assertEquals(
                    obj("status" to "open"),
                    device.bills.outbox
                        .first()
                        .body,
                    "Reopened first, alone",
                )
                assertEquals(
                    obj("status" to "closed"),
                    device.bills.outbox
                        .last()
                        .body,
                    "Closed again last, alone",
                )
                device.bills.settle()
                assertEquals(
                    listOf(
                        "PATCH bills",
                        "PATCH bill_lines",
                        "POST bill_participants",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_claims",
                        "PATCH bills",
                        "PATCH bill_participants",
                        "PATCH bills",
                    ),
                    names(device.server.writes),
                )
                assertEquals(obj("total_minor" to 10_000), body(device.server.writes[1]), "The one line's new amount")
                val zero =
                    device.server.writes.filter { it.path == "/rest/v1/bill_claims" }.map { body(it) }.first {
                        it.str("participant_id") ==
                            lower(jo.id)
                    }
                assertEquals(0L, zero.long("parts"), "Jo's claim goes to 0 before Jo's place goes")
                assertEquals("id=eq.${lower(jo.id)}", device.server.writes[8].query, "After the payer moved and the claims")
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertTrue(
                    !shown.isOpen &&
                        shown.participants.size == 3 &&
                        shown.payer?.userId == device.me &&
                        device.bills.lastError.value == null,
                )
                val result =
                    assertNotNull(
                        BillMath
                            .split(shown.input),
                    )
                assertEquals(listOf(2500L, 2500L, 5000L), shown.participants.map { result.shares[it.id]?.total ?: 0 }.sorted())
                // Only an expense is edited this way, and only by its managers.
                device.role = ShareRole.EDITOR
                val other = device.createBill(list)
                assertFailsWith<BillStoreError.Forbidden> { device.bills.updateExpense(edited, other.id) }
            }
        }

    /** iOS QuickExpenseTests.aPayerOutsideTheSplitOwesNothing, the shared half (the personal one is `RoomBillStoreTest`). */
    @Test
    fun `a payer outside the split owes nothing`() =
        runTest {
            balances { device ->
                val list = UUID.randomUUID()
                // Sam paid 30.00 for Alex and me.
                val tickets = QuickExpense("Tickets", 3000, "GBP", "2026-11-12", member(SAM), listOf(Me, member(alex)), null)
                val bill = device.bills.createExpense(tickets, list)
                device.bills.settle()
                val shown = assertNotNull(device.bills.billNow(bill.id))
                val sam = assertNotNull(shown.participants.firstOrNull { it.userId == SAM })
                assertTrue(shown.participants.size == 3 && shown.payerParticipantId == sam.id, "The payer has a place...")
                assertTrue(shown.claims.none { it.participantId == sam.id }, "...and no claims")
                val ledger = BalanceMath.ledger(listOf(shown), emptyList())
                assertEquals(
                    mapOf(PartyKey.member(SAM) to 3000L, PartyKey.member(device.me) to -1500L, PartyKey.member(alex) to -1500L),
                    ledger.nets["GBP"],
                )
            }
        }

    /** iOS QuickExpenseTests.expensesAndRecurringBillsNeverAskToPick. */
    @Test
    fun `expenses and recurring bills never ask to pick`() {
        fun bill(source: BillSource): BillSnapshot =
            BillSnapshot(
                id = UUID.randomUUID(),
                source = source,
                status = BillStatus.OPEN,
                lines =
                    listOf(
                        BillSnapshot
                            .Line(UUID.randomUUID(), "Rent", 1, null, 120_000, 0),
                    ),
                participants =
                    listOf(
                        BillSnapshot.Participant(
                            UUID.randomUUID(),
                            BillSnapshot.Participant.Kind
                                .Member(SAM),
                            null,
                            0,
                        ),
                    ),
            )
        val text = BillText
        // Reopened by a manager, with someone on it who claimed nothing (the payer outside the split).
        assertNull(text.billToPick(listOf(bill(BillSource.EXPENSE)), SAM, emptySet()))
        assertNull(text.billToPick(listOf(bill(BillSource.RECURRING)), SAM, emptySet()))
        assertNotNull(text.billToPick(listOf(bill(BillSource.MANUAL)), SAM, emptySet()), "A bill to pick still asks")
        assertNotNull(text.billToPick(listOf(bill(BillSource.SCAN)), SAM, emptySet()))
    }

    private companion object {
        val Me = BillPerson.Me

        fun member(id: String) = BillPerson.Member(id)

        fun guest(name: String) = BillPerson.Guest(name)
    }

    /** A socket that takes every frame and answers none: the engine's joins are only recorded. */
    private object SilentSocketForBalances : RealtimeSocket {
        override fun send(text: String): Boolean = true

        override fun close(code: Int) = Unit
    }
}
