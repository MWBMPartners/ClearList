package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.UNIT
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.int
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.lower
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.str
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.summary
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of the iOS SharedBillsTests and SharedBillsBalancesTests cases the earlier ports lacked (AP1), on the same
 * [BillDevice] and scripted server: removing a participant, and the answer's reply restarting the backoff.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedBillsPortTest {
    /**
     * A removed place goes to the wire as one tombstone. Their claims aren't sent as unclaims; the place goes, so its parts
     * count as unclaimed again, and the line's remainder penny is dealt again among who's left.
     */
    @Test
    fun `removing a participant unclaims their parts and sends one delete`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val draft =
                    BillDraft(
                        currency = "GBP",
                        source = BillSource.MANUAL,
                        lines =
                            listOf(
                                BillDraft.Line(name = "Pizza", quantity = 1, totalMinor = 1000),
                                BillDraft.Line(name = "Wine", quantity = 1, totalMinor = 895),
                            ),
                    )
                val created =
                    device.bills.create(
                        draft,
                        list,
                        listOf(BillPerson.Me, BillPerson.Member(SAM), BillPerson.Guest("Jo")),
                        BillPerson.Me,
                        BillMode.ONE_PAID,
                    )
                device.bills.settle()
                val me = assertNotNull(device.bills.myParticipantId(created))
                val sam = assertNotNull(created.participants.firstOrNull { it.userId == SAM }).id
                val jo = assertNotNull(created.participants.firstOrNull { it.kind == BillSnapshot.Participant.Kind.Guest }).id
                val pizza = assertNotNull(created.lines.firstOrNull { it.name == "Pizza" }).id
                val wine = assertNotNull(created.lines.firstOrNull { it.name == "Wine" }).id
                // A third of the pizza each; Jo had the wine.
                device.bills.setClaims(
                    listOf(
                        BillMath.Claim(pizza, me, UNIT / 3),
                        BillMath.Claim(pizza, sam, UNIT / 3),
                        BillMath.Claim(pizza, jo, UNIT / 3),
                        BillMath.Claim(wine, jo, UNIT),
                    ),
                    created.id,
                )
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty() && device.bills.lastError.value == null)

                // 10.00 three ways is 333p each and the remainder penny to the first of them in rank order.
                val ranked = BillMath.rankOrder(listOf(me, sam, jo), created.id)

                fun pizza3(id: UUID): Long = if (ranked.first() == id) 334 else 333
                val before = assertNotNull(device.bills.billNow(created.id))
                val split = assertNotNull(before.result)
                assertEquals("GBP", before.currency)
                assertTrue(split.total == 1895L && split.unclaimed.total == 0L)
                assertTrue(split.shares[me]?.total == pizza3(me) && split.shares[sam]?.total == pizza3(sam))
                assertEquals(pizza3(jo) + 895, split.shares[jo]?.total)
                assertEquals(1895 - pizza3(me), split.owedTo(me), "Sam and Jo owe me everything but my third")

                // One request: the place's tombstone.
                device.server.clearLog()
                device.bills.removeParticipant(jo, created.id)
                assertEquals(1, device.bills.outbox.size, "One op, however many claims the place held")
                device.bills.settle()
                assertEquals(listOf("PATCH bill_participants"), summary(device.server.writes))
                val patch = device.server.writes.first()
                assertTrue(patch.query == "id=eq.${lower(jo)}" && patch.prefer == "return=representation")
                val sent = patch.body as kotlinx.serialization.json.JsonObject
                assertEquals(setOf("deleted_at"), sent.keys)
                val stamp = sent.str("deleted_at").orEmpty()
                assertTrue(Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$""").matches(stamp), stamp)
                assertTrue(device.server.row("bill_participants", lower(jo))?.get("deleted_at") is JsonPrimitive)
                assertEquals(
                    UNIT,
                    int(device.server.row("bill_claims", "${lower(wine)}:${lower(jo)}")?.get("parts")),
                    "The removed place's claims stay on the server; they stop counting",
                )
                assertTrue(device.bills.outbox.isEmpty() && device.bills.lastError.value == null)

                // Jo's parts are unclaimed again: the pizza's third and all the wine. The penny goes to whichever of me and Sam
                // ranks first (the unclaimed bucket loses ties).
                val leftFirst = ranked.first { it != jo }

                fun pizza2(id: UUID): Long = if (leftFirst == id) 334 else 333

                fun checkAfterRemoval(label: String) {
                    val after = assertNotNull(device.bills.billNow(created.id), label)
                    val result = assertNotNull(after.result, label)
                    assertEquals(listOf(me, sam), after.participants.map { it.id }, label)
                    assertTrue(after.claims.all { it.participantId != jo }, label)
                    assertTrue(after.currency == "GBP" && result.total == 1895L, "The bill's total doesn't move ($label)")
                    assertTrue(result.shares[me]?.total == pizza2(me) && result.shares[sam]?.total == pizza2(sam), label)
                    assertNull(result.shares[jo], label)
                    assertTrue(result.unclaimed.total == 333L + 895 && result.unclaimed.lines == mapOf(pizza to 333L, wine to 895L), label)
                    assertEquals(pizza2(sam), result.owedTo(me), "Only Sam's third is owed now ($label)")
                }
                checkAfterRemoval("shown at once")
                // A pull brings Jo's claim rows back (claims are pulled whole), but a removed place's claims never count.
                device.bills.refresh(listOf(list))
                checkAfterRemoval("after a pull")

                // A single person left: their third rounds down and the larger remainder (the unclaimed two thirds) takes the penny.
                device.bills.removeParticipant(sam, created.id)
                device.bills.settle()
                val single = assertNotNull(device.bills.billNow(created.id)?.result)
                assertEquals(listOf(me), single.shares.keys.sortedBy { it.toString() })
                assertTrue(single.shares[me]?.total == 333L && single.unclaimed.total == 667L + 895 && single.total == 1895L)
                assertEquals(0, single.owedTo(me))

                // Refusals queue nothing: the payer (choose another payer first), a place that's gone, a closed bill.
                assertFailsWith<BillStoreError.ChoosePayerFirst> { device.bills.removeParticipant(me, created.id) }
                assertFailsWith<BillStoreError.NotFound> { device.bills.removeParticipant(jo, created.id) }
                device.bills.close(created.id)
                device.bills.settle()
                assertFailsWith<BillStoreError.Closed> { device.bills.removeParticipant(me, created.id) }
                assertTrue(device.bills.outbox.isEmpty())

                // An editor who doesn't manage Sam's bill takes only their own place off it.
                val other = UUID.randomUUID()
                val line = UUID.randomUUID()
                val mine = UUID.randomUUID()
                val samsPlace = UUID.randomUUID()
                device.server.put(
                    "bills",
                    obj(
                        "id" to lower(other),
                        "list_id" to lower(list),
                        "created_by" to SAM,
                        "status" to "open",
                        "currency" to "GBP",
                        "source" to "manual",
                        "mode" to "pay_at_table",
                    ),
                )
                device.server.put(
                    "bill_lines",
                    obj("id" to lower(line), "bill_id" to lower(other), "name" to "Naan", "quantity" to 1, "total_minor" to 300),
                )
                device.server.put(
                    "bill_participants",
                    obj("id" to lower(mine), "bill_id" to lower(other), "user_id" to device.me, "kind" to "member"),
                )
                device.server.put(
                    "bill_participants",
                    obj("id" to lower(samsPlace), "bill_id" to lower(other), "user_id" to SAM, "kind" to "member"),
                )
                device.role = ShareRole.EDITOR
                device.bills.refresh(listOf(list))
                assertFailsWith<BillStoreError.Forbidden> { device.bills.removeParticipant(samsPlace, other) }
                assertTrue(device.bills.outbox.isEmpty())
                device.server.clearLog()
                device.bills.removeParticipant(mine, other)
                device.bills.settle()
                assertEquals(listOf("PATCH bill_participants"), summary(device.server.writes))
                assertEquals(
                    "id=eq.${lower(mine)}",
                    device.server.writes
                        .first()
                        .query,
                )
                assertTrue(
                    device.bills
                        .billNow(other)
                        ?.participants
                        ?.map { it.id } == listOf(samsPlace) &&
                        device.bills.lastError.value == null,
                )
            } finally {
                device.remove()
            }
        }

    /**
     * Three 5xx back an answer off to 4 s; then the RPC answers (`already`: nothing more is sent, so no later success resets
     * it): the next trouble starts again at a second, not 8 s.
     */
    @Test
    fun `an answer's reply starts the backoff again at one second`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasBalances = true
                device.start()
                val list = UUID.randomUUID()
                val server = device.server

                suspend fun waiting(amount: Long): BillSettlementSnapshot {
                    val id = server.putSettlement(list, from = SAM, to = device.me, amount = amount, status = "pending", createdBy = SAM)
                    device.bills.refresh(listOf(list))
                    return assertNotNull(device.bills.settlements(list).firstOrNull { it.id == id })
                }
                val first = waiting(100)
                val path = "/rest/v1/rpc/clearlist_confirm_settlement"
                server.scripted[path] =
                    ArrayDeque(
                        listOf(
                            503 to obj("message" to "unavailable"),
                            503 to obj("message" to "unavailable"),
                            503 to obj("message" to "unavailable"),
                            200 to obj("status" to "already", "rows" to JsonArray(emptyList())),
                        ),
                    )
                server.clearLog()
                device.bills.confirm(first)
                device.bills.settle()
                device.bills.flush()
                device.bills.flush()
                assertEquals(listOf(1.0, 2.0, 4.0), device.clock.delays)
                assertEquals(listOf(BillOp.Kind.ANSWER), device.bills.outbox.map { it.kind })
                device.bills.flush()
                device.bills.settle()
                assertEquals(
                    List(4) { "POST rpc/clearlist_confirm_settlement" },
                    summary(server.writes),
                    "Answered; nothing else sent",
                )
                assertTrue(
                    device.bills.outbox.isEmpty() && device.bills.lastError.value == null && device.clock.delays == listOf(1.0, 2.0, 4.0),
                )
                val second = waiting(200)
                server.offline = true
                device.bills.confirm(second)
                device.bills.settle()
                assertEquals(listOf(1.0, 2.0, 4.0, 1.0), device.clock.delays, "The next trouble waits a second")
            } finally {
                device.remove()
            }
        }
}
