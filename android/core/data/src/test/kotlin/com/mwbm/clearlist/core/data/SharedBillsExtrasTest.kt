package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.BillServer
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.UNIT
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.body
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.long
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.lower
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.str
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.stubReply
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.summary
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.SupabaseRest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M9d's shared-store tests (docs/plans/designs/M9d-grocery-splits-optout-price.md §1.5-§1.6, §2.4, §5.2): [SharedBills] over
 * [BillServer] answering as a server with `20261107200000_bill_extras.sql` (`hasExtras`: the probe, `bills.receipt_id` with its
 * one-live-split index and pin, `bill_claims.had_none` with its trigger). Grocery splits' inserts and pre-filled claims, the "already
 * split" refusal, the mark op, the unfiltered pull, snapshots and the optimistic state of marks, who may mark, and the extras probe.
 * Ports of iOS `SharedBillsExtrasTests` (ClearlistTests/SharedBillsExtrasTests.swift), under the same names as sentences;
 * `itemAdders` is `SupabaseRestTest`'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedBillsExtrasTest {
    /** A signed-in device over a server with the bill extras, its probes answered. */
    private suspend fun TestScope.extras(
        role: ShareRole? = ShareRole.OWNER,
        block: suspend (BillDevice) -> Unit,
    ) {
        val device = BillDevice(this)
        try {
            device.server.hasExtras = true
            device.role = role
            device.start()
            block(device)
        } finally {
            device.remove()
        }
    }

    /**
     * A grocery split of [receipt] (M9d §1.3-1.5) as the editor hands it over: Milk q2 £2.50 for Sam, Bread £1.45 for me, Eggs £3.00
     * for Sam and Jo (a guest), Bananas £0.82 for nobody, Cheese £4.00 for Tom (not on the bill), Tea £1.00 for me named three ways;
     * a 50p saving. You, Sam and Jo; You paid.
     */
    private fun groceryDraft(
        receipt: UUID,
        me: String,
    ): Pair<BillDraft, List<BillPerson>> {
        val draft =
            BillDraft(
                currency = "GBP",
                source = BillSource.SCAN,
                receiptId = receipt,
                merchant = "Tesco",
                billDate = "2026-11-12",
                discount = BillMath.Extra(50, BillSplit.PRO_RATA),
                lines =
                    listOf(
                        BillDraft.Line(name = "Milk", quantity = 2, totalMinor = 250, claimants = listOf(BillPerson.Member(SAM))),
                        BillDraft.Line(name = "Bread", totalMinor = 145, claimants = listOf(BillPerson.Me)),
                        BillDraft.Line(name = "Eggs", totalMinor = 300, claimants = listOf(BillPerson.Member(SAM), BillPerson.Guest("Jo"))),
                        BillDraft.Line(name = "Bananas", totalMinor = 82),
                        BillDraft.Line(name = "Cheese", totalMinor = 400, claimants = listOf(BillPerson.Guest("Tom"))),
                        BillDraft.Line(
                            name = "Tea",
                            totalMinor = 100,
                            claimants = listOf(BillPerson.Me, BillPerson.Member(me.uppercase()), BillPerson.Me),
                        ),
                    ),
            )
        return draft to listOf(BillPerson.Me, BillPerson.Member(SAM), BillPerson.Guest("Jo"))
    }

    private fun names(requests: List<BillServer.Sent>) = summary(requests)

    private fun claimRows(server: BillServer) = server.writes.filter { it.path == "/rest/v1/bill_claims" }

    // Grocery splits (M9.9)

    /** iOS SharedBillsExtrasTests.prefilledClaimsGoAfterTheLinesAndBeforeTheAlert. */
    @Test
    fun `prefilled claims go after the lines and before the alert`() =
        runTest {
            extras { device ->
                val list = UUID.randomUUID()
                val receipt = UUID.randomUUID()
                val (draft, people) = groceryDraft(receipt, device.me)
                val bill = device.bills.create(draft, list, people, BillPerson.Me, BillMode.ONE_PAID)
                // Shown at once, before the upload: each line's people share it evenly; Tom isn't on the bill.
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val samsPlace = bill.participants.first { it.userId == SAM }.id
                val jo = bill.participants.first { it.isGuest }.id

                fun line(name: String) = bill.lines.first { it.name == name }.id
                assertEquals(2 * UNIT, bill.parts(samsPlace, line("Milk")))
                assertEquals(UNIT, bill.parts(mine, line("Bread")))
                assertEquals(UNIT / 2, bill.parts(samsPlace, line("Eggs")))
                assertEquals(UNIT / 2, bill.parts(jo, line("Eggs")))
                assertEquals(UNIT, bill.parts(mine, line("Tea")), "Me named three ways is one place, with all of it")
                assertFalse(
                    bill.claims.any { it.lineId == line("Bananas") || it.lineId == line("Cheese") },
                    "Nobody, or nobody on the bill",
                )
                device.bills.settle()

                val writes = device.server.writes
                assertEquals(
                    listOf(
                        "POST bills",
                        "POST bill_participants",
                        "POST bill_participants",
                        "POST bill_lines",
                        "PATCH bills",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST /functions/v1/list-notify",
                    ),
                    names(writes),
                    "The claims after the lines and the payer, the announcement last",
                )
                val sent = claimRows(device.server)
                assertTrue(sent.all { body(it).keys == setOf("line_id", "participant_id", "parts") }, "Plain claims: never had_none")
                assertTrue(
                    sent.all {
                        it.prefer == "resolution=merge-duplicates,return=representation" &&
                            it.query == "on_conflict=line_id,participant_id"
                    },
                )
                val order = sent.map { "${body(it).str("line_id")}:${body(it).str("participant_id")}" }
                // Lines in step order, people in rank order (BillMath.prefilledClaims), one op per claim.
                val groups =
                    mapOf(
                        line("Milk") to listOf(samsPlace),
                        line("Bread") to listOf(mine),
                        line("Eggs") to listOf(samsPlace, jo),
                        line("Tea") to listOf(mine),
                    )
                val expected = BillMath.prefilledClaims(groups, bill.copy(claims = emptyList()).input)
                assertEquals(expected.map { "${lower(it.lineId)}:${lower(it.participantId)}" }, order)
                val eggs = BillMath.rankOrder(listOf(samsPlace, jo), bill.id).map { "${lower(line("Eggs"))}:${lower(it)}" }
                assertEquals(
                    listOf("${lower(line("Milk"))}:${lower(samsPlace)}", "${lower(line("Bread"))}:${lower(mine)}") + eggs +
                        listOf("${lower(line("Tea"))}:${lower(mine)}"),
                    order,
                )
                assertEquals(expected.map { it.parts }, sent.map { body(it).long("parts") })
                // The server holds them, and the device shows the server's rows.
                assertEquals(5, device.server.rows("bill_claims").size)
                assertTrue(device.bills.outbox.isEmpty())
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(bill.claims.toSet(), shown.claims.toSet())
                assertEquals(receipt, shown.receiptId)
                assertTrue(assertNotNull(shown.result).unclaimed.total > 0, "Bananas and Cheese wait for someone to pick them")

                // Rank order comes from the bill's and the places' ids, so ten more splits (queued offline) pin it: a line for all
                // three named in another order, then one for two.
                device.server.offline = true
                repeat(10) {
                    val more =
                        BillDraft(
                            currency = "GBP",
                            source = BillSource.SCAN,
                            receiptId = UUID.randomUUID(),
                            lines =
                                listOf(
                                    BillDraft.Line(
                                        name = "Wine",
                                        totalMinor = 900,
                                        claimants = listOf(BillPerson.Guest("Jo"), BillPerson.Me, BillPerson.Member(SAM)),
                                    ),
                                    BillDraft.Line(
                                        name = "Pasta",
                                        totalMinor = 600,
                                        claimants = listOf(BillPerson.Member(SAM), BillPerson.Guest("Jo")),
                                    ),
                                ),
                        )
                    val made = device.bills.create(more, list, people, BillPerson.Me, BillMode.ONE_PAID)
                    val ops = device.bills.outbox.filter { it.billId == made.id }
                    assertEquals(
                        listOf("insert bills", "insertMany bill_participants", "insertMany bill_lines", "patch bills") +
                            List(5) { "claim bill_claims" } + listOf("notify bills"),
                        ops.map { "${it.kind.raw} ${it.table}" },
                    )
                    val wine = made.lines[0].id
                    val pasta = made.lines[1].id
                    val two = made.participants.filter { it.userId == SAM || it.isGuest }.map { it.id }
                    val expectedOrder =
                        BillMath.rankOrder(made.participants.map { it.id }, made.id).map { "${lower(wine)}:${lower(it)}" } +
                            BillMath.rankOrder(two, made.id).map { "${lower(pasta)}:${lower(it)}" }
                    assertEquals(expectedOrder, ops.filter { it.kind == BillOp.Kind.CLAIM }.map { it.rowId })
                }
            }
        }

    /** iOS SharedBillsExtrasTests.receiptIDGoesOutOnlyWhenSet. */
    @Test
    fun `receipt id goes out only when set`() =
        runTest {
            extras { device ->
                val list = UUID.randomUUID()
                val receipt = UUID.randomUUID()
                val (draft, people) = groceryDraft(receipt, device.me)
                val split = device.bills.create(draft, list, people, BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                val insert = body(device.server.writes.first { it.method == "POST" && it.path == "/rest/v1/bills" })
                assertEquals(lower(receipt), insert.str("receipt_id"), "A grocery split's insert carries its receipt, lowercase")
                assertEquals(lower(receipt), device.server.row("bills", lower(split.id))?.str("receipt_id"))
                assertEquals(receipt, device.bills.billNow(split.id)?.receiptId, "Read back from the stored row")

                // Any other bill's insert never names it.
                device.server.clearLog()
                val plain = device.createBill(list)
                val plainInsert = body(device.server.writes.first { it.method == "POST" && it.path == "/rest/v1/bills" })
                assertNull(plainInsert["receipt_id"])
                assertNull(device.bills.billNow(plain.id)?.receiptId)

                // Edits, closing and reopening never carry it (it's fixed after the insert), offline or not.
                device.server.clearLog()
                val edited = assertNotNull(device.bills.billNow(split.id)).copy(merchant = "Tesco Express", receiptId = UUID.randomUUID())
                device.bills.update(edited)
                device.bills.close(split.id)
                device.bills.reopen(split.id)
                device.bills.settle()
                assertEquals(listOf("PATCH bills", "PATCH bills", "PATCH bills"), names(device.server.writes))
                assertTrue(device.server.writes.all { body(it)["receipt_id"] == null })
                assertEquals(receipt, device.bills.billNow(split.id)?.receiptId)
                // A split edited before it's sent: only its insert carries the receipt.
                device.server.offline = true
                val other = UUID.randomUUID()
                val queued = device.bills.create(groceryDraft(other, device.me).first, list, people, BillPerson.Me, BillMode.ONE_PAID)
                val renamed = assertNotNull(device.bills.billNow(queued.id)).copy(merchant = "Sainsbury's")
                device.bills.update(renamed)
                device.bills.settle()
                val ops = device.bills.outbox.filter { it.billId == queued.id && it.table == "bills" }
                assertEquals(lower(other), ops.first().objectBody.str("receipt_id"))
                assertTrue(ops.drop(1).all { it.objectBody["receipt_id"] == null })
                assertEquals(other, device.bills.billNow(queued.id)?.receiptId, "Shown from the unsent insert")
            }
        }

    /** iOS SharedBillsExtrasTests.aSecondSplitIsRefusedAsAlreadySplitAndDropsItsOps. */
    @Test
    fun `a second split is refused as already split and drops its ops`() =
        runTest {
            extras { device ->
                val list = UUID.randomUUID()
                val receipt = UUID.randomUUID()
                val (draft, people) = groceryDraft(receipt, device.me)
                val first = device.bills.create(draft, list, people, BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                // On this device: the list already has a live split of this receipt.
                device.server.clearLog()
                assertFailsWith<BillStoreError.AlreadySplit> { device.bills.create(draft, list, people, BillPerson.Me, BillMode.ONE_PAID) }
                assertTrue(device.bills.outbox.isEmpty() && device.server.writes.isEmpty(), "Nothing queued")
                assertEquals("This receipt is already split.", BillStoreError.AlreadySplit().message)
                assertEquals(first.id, device.bills.split(receipt, list)?.id)

                // Sam split another receipt on this list from his phone; this one hasn't heard and splits it too.
                val theirs = UUID.randomUUID()
                val samsBill = UUID.randomUUID()
                device.server.put(
                    "bills",
                    obj(
                        "id" to lower(samsBill),
                        "list_id" to lower(list),
                        "created_by" to SAM,
                        "status" to "open",
                        "currency" to "GBP",
                        "source" to "scan",
                        "mode" to "one_paid",
                        "receipt_id" to lower(theirs),
                    ),
                )
                device.server.clearLog()
                val second = device.bills.create(groceryDraft(theirs, device.me).first, list, people, BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                assertEquals(listOf("POST bills"), names(device.server.writes), "Refused 409 23505: the bill's other ops went with it")
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(
                    "This receipt is already split.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertNull(device.bills.billNow(second.id))
                assertEquals(samsBill, device.bills.split(theirs, list)?.id, "Pulled: the existing split shows")
                assertTrue(device.server.rows("bill_claims").all { it.str("bill_id") != lower(second.id) })

                // A 23505 to a bill insert without a receipt keeps its old meaning.
                device.server.intercept = { request ->
                    if (request.method == "POST" && request.path == "/rest/v1/bills") {
                        stubReply(409, obj("code" to "23505", "message" to "duplicate key value violates unique constraint \"bills_pkey\""))
                    } else {
                        null
                    }
                }
                device.createBill(list)
                device.server.intercept = null
                assertEquals(
                    "You can't change this bill.",
                    device.bills.lastError.value
                        ?.message,
                )

                // The same id again (its reply was lost) is ignored as a duplicate, not refused.
                val lost = UUID.randomUUID()
                val server = device.server
                var landed = false
                server.intercept = { request ->
                    if (request.method == "POST" && request.path == "/rest/v1/bills" && !landed) {
                        landed = true
                        server.respond(request)
                        throw IOException("The network connection was lost.")
                    }
                    null
                }
                device.bills.lastError.value
                    ?.let(device.bills::clearError)
                val retried = device.bills.create(groceryDraft(lost, device.me).first, list, people, BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                server.intercept = null
                device.bills.flush()
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.lastError.value)
                assertTrue(
                    assertNotNull(device.bills.billNow(retried.id)).claims.isNotEmpty(),
                    "Its people, lines and claims went after it",
                )

                // A deleted split frees its receipt; another list may split it too.
                device.bills.delete(first.id)
                device.bills.settle()
                assertNull(device.bills.split(receipt, list))
                // (Each split's lines are new rows, as GrocerySplit.draft makes them.)
                val again = device.bills.create(groceryDraft(receipt, device.me).first, list, people, BillPerson.Me, BillMode.ONE_PAID)
                val elsewhere =
                    device.bills.create(groceryDraft(receipt, device.me).first, UUID.randomUUID(), people, BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                assertNull(device.bills.lastError.value)
                assertTrue(device.bills.outbox.isEmpty())
                assertNotNull(device.server.row("bills", lower(again.id)))
                assertNotNull(device.server.row("bills", lower(elsewhere.id)))
            }
        }

    // "I didn't have any" (M9.10)

    /** iOS SharedBillsExtrasTests.hadNoneGoesOutAsAClaimWithTheMark. */
    @Test
    fun `had none goes out as a claim with the mark`() =
        runTest {
            extras { device ->
                val bill = device.createBill(UUID.randomUUID())
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val jo = bill.participants.first { it.isGuest }.id
                val peroni = bill.lines[0].id
                val dal = bill.lines[1].id
                val pair = BillMath.LinePerson(peroni, mine)
                device.bills.setClaim(UNIT, peroni, mine, bill.id)
                device.bills.settle()
                device.server.clearLog()

                // One write: the pair's claim upsert with no parts and the mark.
                device.bills.setHadNone(true, peroni, mine, bill.id)
                var shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(setOf(pair), shown.hadNone, "Shown at once")
                assertEquals(0L, shown.parts(mine, peroni))
                assertEquals(listOf(BillOp.Kind.CLAIM), device.bills.outbox.map { it.kind })
                assertEquals(
                    "${lower(peroni)}:${lower(mine)}",
                    device.bills.outbox
                        .first()
                        .rowId,
                )
                device.bills.settle()
                val mark = device.server.writes.first()
                assertEquals(1, device.server.writes.size)
                assertTrue(
                    mark.method == "POST" && mark.path == "/rest/v1/bill_claims" && mark.query == "on_conflict=line_id,participant_id",
                )
                assertEquals("resolution=merge-duplicates,return=representation", mark.prefer)
                assertEquals(
                    obj("line_id" to lower(peroni), "participant_id" to lower(mine), "parts" to 0, "had_none" to true),
                    body(mark),
                )
                assertEquals(true, (body(mark)["had_none"] as? JsonPrimitive)?.booleanOrNull)
                val row = assertNotNull(device.server.row("bill_claims", "${lower(peroni)}:${lower(mine)}"))
                assertTrue(row.long("parts") == 0L && (row["had_none"] as? JsonPrimitive)?.booleanOrNull == true)
                shown = assertNotNull(device.bills.billNow(bill.id))
                assertTrue(shown.hadNone == setOf(pair) && shown.claims.isEmpty(), "The stored row is a mark")

                // Saying it again sends nothing; undoing it sends the mark cleared, parts still 0.
                device.server.clearLog()
                device.bills.setHadNone(true, peroni, mine, bill.id)
                device.bills.settle()
                assertTrue(device.server.writes.isEmpty())
                device.bills.setHadNone(false, peroni, mine, bill.id)
                device.bills.settle()
                val undo = device.server.writes.first()
                assertEquals(
                    obj("line_id" to lower(peroni), "participant_id" to lower(mine), "parts" to 0, "had_none" to false),
                    body(undo),
                )
                assertEquals(false, (body(undo)["had_none"] as? JsonPrimitive)?.booleanOrNull)
                assertTrue(assertNotNull(device.bills.billNow(bill.id)).hadNone.isEmpty())
                assertEquals(
                    false,
                    (device.server.row("bill_claims", "${lower(peroni)}:${lower(mine)}")?.get("had_none") as? JsonPrimitive)?.booleanOrNull,
                )
                device.server.clearLog()
                device.bills.setHadNone(false, peroni, mine, bill.id)
                device.bills.settle()
                assertTrue(device.server.writes.isEmpty(), "Nothing to clear")

                // A manager marks a guest's place.
                device.bills.setHadNone(true, dal, jo, bill.id)
                device.bills.settle()
                assertEquals(true, (body(device.server.writes.last())["had_none"] as? JsonPrimitive)?.booleanOrNull)
                assertEquals(setOf(BillMath.LinePerson(dal, jo)), device.bills.billNow(bill.id)?.hadNone)

                // Offline taps on one pair coalesce like claims: the last body, in the first one's place.
                device.server.offline = true
                device.bills.setHadNone(true, peroni, mine, bill.id)
                device.bills.setClaim(UNIT, peroni, mine, bill.id)
                device.bills.setHadNone(true, peroni, mine, bill.id)
                device.bills.settle()
                assertEquals(1, device.bills.outbox.size)
                assertEquals(
                    true,
                    (
                        device.bills.outbox
                            .first()
                            .objectBody["had_none"] as? JsonPrimitive
                    )?.booleanOrNull,
                )
                assertTrue(assertNotNull(device.bills.billNow(bill.id)).hadNone.contains(pair))
                device.server.offline = false
                device.bills.flush()
                device.bills.settle()
                // A line or place that isn't on the bill; then a closed bill, which takes no marks.
                assertFailsWith<BillStoreError.NotFound> { device.bills.setHadNone(true, UUID.randomUUID(), mine, bill.id) }
                assertFailsWith<BillStoreError.NotFound> { device.bills.setHadNone(true, peroni, UUID.randomUUID(), bill.id) }
                device.bills.close(bill.id)
                assertFailsWith<BillStoreError.Closed> { device.bills.setHadNone(false, peroni, mine, bill.id) }
                assertFalse(device.bills.canMarkHadNone(mine, assertNotNull(device.bills.billNow(bill.id))))
                device.bills.settle()
            }
        }

    /** iOS SharedBillsExtrasTests.aPlainUnclaimStillSendsOnlyParts. */
    @Test
    fun `a plain unclaim still sends only parts`() =
        runTest {
            extras { device ->
                val bill = device.createBill(UUID.randomUUID())
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val dal = bill.lines[1].id
                val peroni = bill.lines[0].id
                val pair = BillMath.LinePerson(dal, mine)
                device.bills.setHadNone(true, dal, mine, bill.id)
                device.bills.settle()

                // An unclaim of the marked pair (Share Among's 0, say) offline: the mark stays shown, as the server keeps it.
                device.server.offline = true
                device.bills.setClaims(listOf(BillMath.Claim(dal, mine, 0), BillMath.Claim(peroni, mine, UNIT)), bill.id)
                device.bills.settle()
                assertEquals(setOf(pair), device.bills.billNow(bill.id)?.hadNone, "An unclaim never clears a mark")
                assertTrue(device.bills.outbox.all { it.objectBody.keys == setOf("line_id", "participant_id", "parts") })
                device.server.offline = false
                device.server.clearLog()
                device.bills.flush()
                device.bills.settle()
                val sent = claimRows(device.server)
                assertTrue(sent.size == 2 && sent.all { body(it).keys == setOf("line_id", "participant_id", "parts") })
                assertEquals(
                    true,
                    (device.server.row("bill_claims", "${lower(dal)}:${lower(mine)}")?.get("had_none") as? JsonPrimitive)?.booleanOrNull,
                    "Kept on the server",
                )
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(setOf(pair), shown.hadNone)
                assertEquals(UNIT, shown.parts(mine, peroni))
            }
        }

    /** iOS SharedBillsExtrasTests.pullsKeepMarksAndSnapshotsReadThem. */
    @Test
    fun `pulls keep marks and snapshots read them`() =
        runTest {
            extras { device ->
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val samsPlace = bill.participants.first { it.userId == SAM }.id
                val jo = bill.participants.first { it.isGuest }.id
                val peroni = bill.lines[0].id
                val dal = bill.lines[1].id
                val b = lower(bill.id)

                fun claim(
                    line: UUID,
                    person: UUID,
                    parts: Long,
                    hadNone: Boolean?,
                ): JsonObject =
                    JsonObject(
                        obj("line_id" to lower(line), "participant_id" to lower(person), "bill_id" to b, "parts" to parts) +
                            (hadNone?.let { obj("had_none" to it) } ?: JsonObject(emptyMap())),
                    )
                // Rows of every kind on the server: a mark, an unclaim, a claim, an older server's unclaim without the column, a row
                // with parts and the flag (it's a claim), and a mark on a line that was removed.
                device.server.put("bill_claims", claim(peroni, samsPlace, 0, true))
                device.server.put("bill_claims", claim(peroni, jo, 0, false))
                device.server.put("bill_claims", claim(dal, samsPlace, UNIT, false))
                device.server.put("bill_claims", claim(dal, jo, 0, null))
                device.server.put("bill_claims", claim(peroni, mine, UNIT, true))
                val naan = UUID.randomUUID()
                device.server.put(
                    "bill_lines",
                    obj(
                        "id" to lower(naan),
                        "bill_id" to b,
                        "name" to "Naan",
                        "quantity" to 1,
                        "total_minor" to 300,
                        "position" to 2,
                        "deleted_at" to "2026-11-12T10:00:00Z",
                    ),
                )
                device.server.put("bill_claims", claim(naan, jo, 0, true))
                device.server.clearLog()
                device.bills.refresh(listOf(list))

                val get = device.server.log.first { it.method == "GET" && it.path == "/rest/v1/bill_claims" }
                assertTrue(get.query.startsWith("list_id=eq.${lower(list)}&select=*&order=line_id.asc,participant_id.asc"))
                assertFalse(get.query.contains("parts"), "No parts filter: a pull replaces the rows, marks included")
                var shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(setOf(BillMath.LinePerson(peroni, samsPlace)), shown.hadNone)
                assertEquals(setOf(BillMath.Claim(dal, samsPlace, UNIT), BillMath.Claim(peroni, mine, UNIT)), shown.claims.toSet())
                assertEquals(mapOf(peroni to setOf(samsPlace)), BillMath.countedHadNone(shown.input))

                // Realtime rows are whole rows: Jo says so on the channel, then takes it back.
                fun change(row: JsonObject) {
                    val full = row + obj("list_id" to lower(list), "updated_at" to device.server.stamp())
                    device.bills.apply(
                        RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bill_claims", JsonObject(full), JsonObject(emptyMap())),
                    )
                }
                change(claim(dal, jo, 0, true))
                assertTrue(
                    device.bills
                        .billNow(bill.id)
                        ?.hadNone
                        ?.contains(BillMath.LinePerson(dal, jo)) == true,
                )
                change(claim(dal, jo, 0, false))
                assertTrue(
                    device.bills
                        .billNow(bill.id)
                        ?.hadNone
                        ?.contains(BillMath.LinePerson(dal, jo)) == false,
                )

                // The cache keeps them: launched again offline, the marks show.
                device.server.offline = true
                device.restart()
                device.bills.open(list)
                device.bills.settle()
                shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(setOf(BillMath.LinePerson(peroni, samsPlace)), shown.hadNone)
            }
            // An older server (no column): its rows read as no marks, and the same pull works.
            val list = UUID.randomUUID()
            val old = BillDevice(this)
            try {
                old.start()
                assertEquals(false, old.bills.extrasAvailable.value)
                val oldBill = old.createBill(list)
                val oldMine = assertNotNull(old.bills.myParticipantId(oldBill))
                old.bills.setClaim(UNIT, oldBill.lines[0].id, oldMine, oldBill.id)
                old.bills.setClaim(0, oldBill.lines[0].id, oldMine, oldBill.id)
                old.bills.settle()
                old.bills.refresh(listOf(list))
                assertEquals(1, old.server.rows("bill_claims").size)
                assertTrue(assertNotNull(old.bills.billNow(oldBill.id)).hadNone.isEmpty())
                assertTrue(assertNotNull(old.bills.billNow(oldBill.id)).claims.isEmpty())
                assertNull(old.bills.lastError.value)
            } finally {
                old.remove()
            }
        }

    /** iOS SharedBillsExtrasTests.aClaimOverAMarkShowsTheClaim. */
    @Test
    fun `a claim over a mark shows the claim`() =
        runTest {
            extras { device ->
                val bill = device.createBill(UUID.randomUUID())
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val peroni = bill.lines[0].id
                device.bills.setHadNone(true, peroni, mine, bill.id)
                device.bills.settle()
                assertTrue(assertNotNull(device.bills.billNow(bill.id)).hadNone.isNotEmpty())

                // Tapping the line claims one (offline: shown at once), and the claim wins over the mark.
                device.server.offline = true
                device.bills.setClaim(UNIT, peroni, mine, bill.id)
                var shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(UNIT, shown.parts(mine, peroni), "A claim wins, before the upload")
                assertTrue(shown.hadNone.isEmpty())
                assertTrue(BillMath.countedHadNone(shown.input).isEmpty())
                device.server.offline = false
                device.server.clearLog()
                device.bills.flush()
                device.bills.settle()
                val sent = device.server.writes.first()
                assertEquals(setOf("line_id", "participant_id", "parts"), body(sent).keys, "The server clears the mark itself")
                val row = assertNotNull(device.server.row("bill_claims", "${lower(peroni)}:${lower(mine)}"))
                assertEquals(UNIT, row.long("parts"))
                assertEquals(false, (row["had_none"] as? JsonPrimitive)?.booleanOrNull)
                shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(UNIT, shown.parts(mine, peroni))
                assertTrue(shown.hadNone.isEmpty())

                // An older app's claim on a marked place arrives as a whole row with parts: it's a claim.
                val dal = bill.lines[1].id
                device.bills.setHadNone(true, dal, mine, bill.id)
                device.bills.settle()
                device.bills.apply(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.UPDATE,
                        "bill_claims",
                        obj(
                            "line_id" to lower(dal),
                            "participant_id" to lower(mine),
                            "bill_id" to lower(bill.id),
                            "list_id" to lower(assertNotNull(bill.listId)),
                            "parts" to UNIT,
                            "had_none" to false,
                            "last_modified_by" to SAM,
                            "updated_at" to device.server.stamp(),
                        ),
                        JsonObject(emptyMap()),
                    ),
                )
                shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(UNIT, shown.parts(mine, dal))
                assertTrue(shown.hadNone.isEmpty())
            }
        }

    /** iOS SharedBillsExtrasTests.managersCantMarkMembers. */
    @Test
    fun `managers can't mark members`() =
        runTest {
            extras { device ->
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val samsPlace = bill.participants.first { it.userId == SAM }.id
                val jo = bill.participants.first { it.isGuest }.id
                val former = UUID.randomUUID()
                device.server.put(
                    "bill_participants",
                    obj("id" to lower(former), "bill_id" to lower(bill.id), "kind" to "former", "position" to 9),
                )
                device.bills.refresh(listOf(list))
                val managed = assertNotNull(device.bills.billNow(bill.id))
                assertTrue(device.bills.canManage(managed))
                val dal = bill.lines[1].id
                // The rule (both stores): my own place; as a manager, guests' and former members' places; never another member's.
                assertTrue(BillRules.canMarkHadNone(mine, managed, mine, manages = false))
                assertFalse(BillRules.canMarkHadNone(jo, managed, mine, manages = false))
                assertTrue(BillRules.canMarkHadNone(jo, managed, mine, manages = true))
                assertTrue(BillRules.canMarkHadNone(former, managed, mine, manages = true))
                assertFalse(BillRules.canMarkHadNone(samsPlace, managed, mine, manages = true))
                assertFalse(BillRules.canMarkHadNone(UUID.randomUUID(), managed, mine, manages = true))
                assertTrue(device.bills.canMarkHadNone(mine, managed) && device.bills.canMarkHadNone(jo, managed))
                assertTrue(device.bills.canMarkHadNone(former, managed))
                assertFalse(device.bills.canMarkHadNone(samsPlace, managed), "Not even the owner")
                device.server.clearLog()
                assertFailsWith<BillStoreError.Forbidden> { device.bills.setHadNone(true, dal, samsPlace, bill.id) }
                assertTrue(device.bills.outbox.isEmpty())
                device.bills.setHadNone(true, dal, former, bill.id)
                device.bills.settle()
                assertEquals(
                    true,
                    (device.server.row("bill_claims", "${lower(dal)}:${lower(former)}")?.get("had_none") as? JsonPrimitive)?.booleanOrNull,
                )

                // Sam marked his own place; a manager may still take it back (whoever may claim for a place unmarks it).
                device.server.put(
                    "bill_claims",
                    obj(
                        "line_id" to lower(dal),
                        "participant_id" to lower(samsPlace),
                        "bill_id" to lower(bill.id),
                        "parts" to 0,
                        "had_none" to true,
                    ),
                )
                device.bills.refresh(listOf(list))
                device.bills.setHadNone(false, dal, samsPlace, bill.id)
                device.bills.settle()
                assertEquals(
                    false,
                    (
                        device.server
                            .row(
                                "bill_claims",
                                "${lower(dal)}:${lower(samsPlace)}",
                            )?.get("had_none") as? JsonPrimitive
                    )?.booleanOrNull,
                )

                // The server's refusal (a place that became someone's account meanwhile) reads as any refusal.
                device.server.intercept = { request ->
                    val sent = request.body as? JsonObject
                    if (request.path == "/rest/v1/bill_claims" && (sent?.get("had_none") as? JsonPrimitive)?.booleanOrNull == true) {
                        stubReply(403, obj("code" to "42501", "message" to "Only they can say they had none"))
                    } else {
                        null
                    }
                }
                device.bills.setHadNone(true, dal, jo, bill.id)
                device.bills.settle()
                device.server.intercept = null
                assertEquals(
                    "You can't change this bill.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(device.bills.outbox.isEmpty())
                assertFalse(assertNotNull(device.bills.billNow(bill.id)).hadNone.contains(BillMath.LinePerson(dal, jo)))

                // An editor who doesn't manage the bill marks only their own place.
                val other = UUID.randomUUID()
                val line = UUID.randomUUID()
                val myPlace = UUID.randomUUID()
                val guest = UUID.randomUUID()
                device.server.put(
                    "bills",
                    obj(
                        "id" to lower(other),
                        "list_id" to lower(list),
                        "created_by" to SAM,
                        "status" to "open",
                        "currency" to "GBP",
                        "source" to "manual",
                        "mode" to "one_paid",
                    ),
                )
                device.server.put(
                    "bill_lines",
                    obj("id" to lower(line), "bill_id" to lower(other), "name" to "Naan", "quantity" to 2, "total_minor" to 600),
                )
                device.server.put(
                    "bill_participants",
                    obj("id" to lower(myPlace), "bill_id" to lower(other), "user_id" to device.me, "kind" to "member"),
                )
                device.server.put(
                    "bill_participants",
                    obj("id" to lower(guest), "bill_id" to lower(other), "name" to "Al", "kind" to "guest"),
                )
                device.role = ShareRole.EDITOR
                device.bills.refresh(listOf(list))
                val samsBill = assertNotNull(device.bills.billNow(other))
                assertTrue(!device.bills.canManage(samsBill) && device.bills.canMarkHadNone(myPlace, samsBill))
                assertFalse(device.bills.canMarkHadNone(guest, samsBill))
                assertFailsWith<BillStoreError.Forbidden> { device.bills.setHadNone(true, line, guest, other) }
                device.bills.setHadNone(true, line, myPlace, other)
                assertEquals(setOf(BillMath.LinePerson(line, myPlace)), device.bills.billNow(other)?.hadNone)
                device.bills.settle()

                // Taking a mark back needs the right to claim for the place: Al's (a manager marked him) isn't this editor's to undo.
                device.server.put(
                    "bill_claims",
                    obj(
                        "line_id" to lower(line),
                        "participant_id" to lower(guest),
                        "bill_id" to lower(other),
                        "parts" to 0,
                        "had_none" to true,
                    ),
                )
                device.bills.refresh(listOf(list))
                assertTrue(assertNotNull(device.bills.billNow(other)).hadNone.contains(BillMath.LinePerson(line, guest)))
                assertFailsWith<BillStoreError.Forbidden> { device.bills.setHadNone(false, line, guest, other) }
                // A viewer says it of their own place too; someone who has left the list says nothing and takes nothing back.
                device.role = ShareRole.VIEWER
                assertTrue(device.bills.canMarkHadNone(myPlace, assertNotNull(device.bills.billNow(other))))
                device.role = null
                val left = assertNotNull(device.bills.billNow(other))
                assertFalse(device.bills.canMarkHadNone(myPlace, left), "Not on the list any more")
                assertFailsWith<BillStoreError.Forbidden> { device.bills.setHadNone(false, line, myPlace, other) }
                assertTrue(device.bills.outbox.isEmpty(), "Nothing was queued")
            }
        }

    // The extras probe (§1.6.3)

    /** iOS SharedBillsExtrasTests.extrasWaitForTheProbe. */
    @Test
    fun `extras wait for the probe`() =
        runTest {
            assertEquals("/rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000", BillWire.EXTRAS_PROBE_PATH)
            assertEquals(true, BillWire.extrasAvailability(200, "[]"))
            assertEquals(false, BillWire.extrasAvailability(400, """{"code":"42703"}"""))
            assertNull(BillWire.extrasAvailability(400, """{"code":"PGRST100"}"""))
            assertNull(BillWire.extrasAvailability(404, """{"code":"42703"}"""))
            assertNull(BillWire.extrasAvailability(503, ""))

            // Unknown (a 503): no marks, no grocery splits; everything else as before.
            val device = BillDevice(this)
            try {
                device.server.hasExtras = null
                device.start()
                val probes =
                    device.server.log
                        .filter { it.method == "GET" }
                        .map { "${it.path}?${it.query}" }
                assertEquals(
                    listOf(SupabaseRest.BILLS_PROBE_PATH, SupabaseRest.BALANCES_PROBE_PATH, BillWire.EXTRAS_PROBE_PATH),
                    probes,
                    "After the bills probe",
                )
                assertEquals(true, device.bills.isAvailable.value)
                assertNull(device.bills.extrasAvailable.value)
                val list = UUID.randomUUID()
                val receipt = UUID.randomUUID()
                val bill = device.createBill(list)
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                assertFalse(device.bills.canMarkHadNone(mine, bill))
                assertFalse(device.bills.canSplitReceipts(list))
                assertTrue(device.bills.canCreate(list))
                device.server.clearLog()
                assertFailsWith<BillStoreError.Unavailable> { device.bills.setHadNone(true, bill.lines[0].id, mine, bill.id) }
                val (draft, people) = groceryDraft(receipt, device.me)
                assertFailsWith<BillStoreError.Unavailable> { device.bills.create(draft, list, people, BillPerson.Me, BillMode.ONE_PAID) }
                assertTrue(device.bills.outbox.isEmpty() && device.server.writes.isEmpty())

                // Asked again (a bill screen opens): now it has them. Bills and balances were already known, so the extras answer alone
                // binds and pulls nothing again (iOS `probeIfNeeded`: `!hadBills || (!hadBalances && balancesAvailable == true)`).
                var rebound = 0
                device.bills.onAvailable = { rebound += 1 }
                device.server.hasExtras = true
                device.bills.open(list)
                device.bills.settle()
                assertEquals(true, device.bills.extrasAvailable.value)
                assertEquals(0, rebound, "The extras bind nothing new")
                device.bills.onAvailable = null
                assertTrue(device.bills.canMarkHadNone(mine, bill) && device.bills.canSplitReceipts(list))
                device.bills.setHadNone(true, bill.lines[0].id, mine, bill.id)
                device.bills.create(draft, list, people, BillPerson.Me, BillMode.ONE_PAID)
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.lastError.value)

                fun asked(server: BillServer) = server.log.count { it.path == "/rest/v1/bills" && it.query.startsWith("select=receipt_id") }
                val before = asked(device.server)
                device.bills.open(list)
                device.bills.settle()
                assertEquals(before, asked(device.server), "Once a session")
            } finally {
                device.remove()
            }

            // A server without 20261107200000: unavailable for the session, never asked again.
            val old = BillDevice(this)
            try {
                old.start()
                assertEquals(false, old.bills.extrasAvailable.value)
                val list = UUID.randomUUID()
                old.bills.open(list)
                old.bills.settle()
                assertEquals(1, old.server.log.count { it.query.startsWith("select=receipt_id") })
                assertFalse(old.bills.canSplitReceipts(list))
            } finally {
                old.remove()
            }
            // A server without bills has no extras either.
            val none = BillDevice(this)
            try {
                none.server.hasBills = false
                none.start()
                assertEquals(false, none.bills.extrasAvailable.value)
                assertFalse(none.server.log.any { it.query.startsWith("select=receipt_id") })
            } finally {
                none.remove()
            }
        }

    /** iOS SharedBillsExtrasTests.signOutForgetsTheExtrasProbe. */
    @Test
    fun `sign out forgets the extras probe`() =
        runTest {
            extras { device ->
                assertEquals(true, device.bills.extrasAvailable.value)
                device.bills.resetForAccountTransition()
                assertNull(device.bills.extrasAvailable.value)
                assertNull(device.bills.isAvailable.value)
                device.server.hasExtras = false
                device.server.clearLog()
                device.start()
                assertEquals(false, device.bills.extrasAvailable.value, "The next account's session asks again")
                assertTrue(device.server.log.any { it.path == "/rest/v1/bills" && it.query.startsWith("select=receipt_id") })
            }
        }
}
