package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.toJavaDuration

/**
 * Shared-list bills (holiday plan M7, docs/plans/designs/M7-bills.md §7, §8.3; SYNC_SPEC §9.17, §12): [SharedBills] over
 * a scripted PostgREST ([BillServer], a fake [HttpTransport] under a real [AuthClient], [SupabaseRest] and [SupabaseRpc])
 * and temporary directories for the cache and the outbox, with a test clock and sleep (virtual time, no waiting, no
 * network). Ports of iOS `SharedBillsTests` (ClearlistTests/SharedBillsTests.swift), under the same names: the wire rows,
 * the outbox's order, coalescing and refusals, the pull with pending ops on top, realtime apply and echoes, the
 * availability probe gating the engine's bindings, the announcement and the account lifecycle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedBillsTest {
    @Test
    fun `inserts send only set columns and never server-owned ones`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)

                val writes = device.server.writes
                assertEquals(
                    listOf(
                        "POST bills",
                        "POST bill_participants",
                        "POST bill_participants",
                        "POST bill_lines",
                        "POST bill_lines",
                        "PATCH bills",
                        "POST /functions/v1/list-notify",
                    ),
                    summary(writes),
                )
                val insert = body(writes[0])
                assertEquals(
                    setOf(
                        "id",
                        "list_id",
                        "source",
                        "mode",
                        "currency",
                        "service_minor",
                        "service_split",
                        "tip_minor",
                        "tip_split",
                        "tax_minor",
                        "tax_split",
                        "discount_minor",
                        "discount_split",
                        "status",
                    ),
                    insert.keys,
                    "Merchant, date and printed total stay out until they're set; never the payer",
                )
                assertEquals(lower(bill.id), insert.str("id"))
                assertEquals(lower(list), insert.str("list_id"))
                assertEquals("scan", insert.str("source"))
                assertEquals("open", insert.str("status"))
                assertEquals("resolution=ignore-duplicates,return=minimal", writes[0].prefer)
                // People by column group: members {id, bill_id, user_id, position}, guests {id, bill_id, name, position}.
                assertEquals(
                    listOf(setOf("id", "bill_id", "user_id", "position"), setOf("id", "bill_id", "user_id", "position")),
                    bodies(writes[1]).map { it.keys },
                )
                assertEquals(listOf(device.me, SAM), bodies(writes[1]).mapNotNull { it.str("user_id") })
                assertEquals(listOf(setOf("id", "bill_id", "name", "position")), bodies(writes[2]).map { it.keys })
                assertEquals(
                    listOf(setOf("id", "bill_id", "name", "quantity", "total_minor", "position", "unit_price_minor")),
                    bodies(writes[3]).map { it.keys },
                )
                assertEquals(
                    listOf(setOf("id", "bill_id", "name", "quantity", "total_minor", "position")),
                    bodies(writes[4]).map { it.keys },
                )
                assertTrue(writes.subList(1, 5).all { it.prefer == "resolution=ignore-duplicates,return=minimal" })
                // The payer goes after its participant, alone.
                assertEquals("id=eq.${lower(bill.id)}", writes[5].query)
                assertEquals(setOf("payer_participant_id"), body(writes[5]).keys)
                for (request in writes.filter { it.path.startsWith("/rest/v1/") }) {
                    for (row in bodies(request)) {
                        assertTrue(SERVER_OWNED.intersect(row.keys).isEmpty(), "${request.path} sent a server-owned column")
                        if (request.path != "/rest/v1/bills") assertNull(row["list_id"], "Children never send list_id")
                        for (value in row.values) {
                            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                            if (isUuid(text)) assertEquals(text.lowercase(), text)
                        }
                    }
                }
                // The server's rows are what the device shows.
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(
                    listOf(
                        BillSnapshot.Participant.Kind.Member(device.me),
                        BillSnapshot.Participant.Kind.Member(SAM),
                        BillSnapshot.Participant.Kind.Guest,
                    ),
                    shown.participants.map { it.kind },
                )
                assertEquals(device.me, shown.payer?.userId)
                assertEquals(device.me, shown.createdBy)
                assertTrue(device.bills.outbox.isEmpty())

                // Set optional columns are sent.
                device.server.clearLog()
                val draft =
                    BillDraft(
                        currency = "EUR",
                        merchant = "Dishoom",
                        billDate = "2026-11-07",
                        receiptTotalMinor = 11070,
                        lines = listOf(BillDraft.Line(name = "Chai", totalMinor = 400)),
                    )
                device.bills.create(draft, list, listOf(BillPerson.Me), null, BillMode.PAY_AT_TABLE)
                device.bills.settle()
                val second = body(device.server.writes[0])
                assertEquals("Dishoom", second.str("merchant"))
                assertEquals("2026-11-07", second.str("bill_date"))
                assertEquals(11070L, second.long("receipt_total_minor"))
                assertEquals("pay_at_table", second.str("mode"))
                assertFalse("PATCH bills" in summary(device.server.writes), "No payer, no payer PATCH")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `edits patch changed fields and clear with null`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")
                device.server.clearLog()

                val edited =
                    assertNotNull(device.bills.billNow(bill.id)).copy(
                        merchant = null,
                        service = BillMath.Extra(413, BillSplit.PRO_RATA),
                    )
                device.bills.update(edited)
                device.bills.settle()
                val patch = device.server.writes.first()
                assertEquals("PATCH", patch.method)
                assertEquals("/rest/v1/bills", patch.path)
                assertEquals("id=eq.${lower(bill.id)}", patch.query)
                assertEquals("return=representation", patch.prefer)
                assertEquals(
                    setOf("merchant", "service_minor", "service_split"),
                    body(patch).keys,
                    "Only what changed, an extra with its split",
                )
                assertEquals(JsonNull, body(patch)["merchant"], "Clearing a field sends an explicit null")
                assertEquals(JsonNull, device.server.row("bills", lower(bill.id))?.get("merchant"))

                device.server.clearLog()
                val peroni =
                    assertNotNull(
                        device.bills
                            .billNow(bill.id)
                            ?.lines
                            ?.first { it.name == "Peroni" },
                    )
                device.bills.updateLine(peroni.copy(unitPriceMinor = null, totalMinor = 1500), bill.id)
                device.bills.removeLine(
                    assertNotNull(
                        device.bills
                            .billNow(bill.id)
                            ?.lines
                            ?.first { it.name == "Dal" },
                    ).id,
                    bill.id,
                )
                device.bills.close(bill.id)
                device.bills.settle()
                val writes = device.server.writes
                assertEquals(listOf("PATCH bill_lines", "PATCH bill_lines", "PATCH bills"), summary(writes))
                assertEquals(setOf("unit_price_minor", "total_minor"), body(writes[0]).keys)
                assertEquals(JsonNull, body(writes[0])["unit_price_minor"])
                val tombstone = assertNotNull(body(writes[1]).str("deleted_at"))
                assertEquals(
                    tombstone,
                    SupabaseTimestamp.parse(tombstone)?.let(SupabaseTimestamp::format),
                    "A tombstone is a whole-second UTC Z timestamp",
                )
                assertTrue(tombstone.endsWith("Z") && tombstone.length == 20)
                assertEquals(setOf("deleted_at"), body(writes[1]).keys)
                assertEquals(obj("status" to "closed"), body(writes[2]))
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(listOf("Peroni"), shown.lines.map { it.name })
                assertFalse(shown.isOpen)
                assertEquals(device.me, shown.closedBy)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `claims upsert on line and participant`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val peroni = bill.lines[0].id
                device.server.clearLog()

                device.bills.setClaim(UNIT, peroni, me, bill.id)
                device.bills.settle()
                device.bills.setClaim(2 * UNIT, peroni, me, bill.id)
                device.bills.settle()
                val claims = device.server.writes
                assertEquals(2, claims.size)
                assertTrue(
                    claims.all {
                        it.method == "POST" &&
                            it.path == "/rest/v1/bill_claims" &&
                            it.query == "on_conflict=line_id,participant_id" &&
                            it.prefer == "resolution=merge-duplicates,return=minimal"
                    },
                )
                assertEquals(setOf("line_id", "participant_id", "parts"), body(claims[1]).keys, "Never bill_id or list_id on a claim")
                assertEquals(1, device.server.rows("bill_claims").size, "One row per line and participant: the value is absolute")
                assertEquals(2 * UNIT, device.server.rows("bill_claims")[0].long("parts"))

                // An unclaim is an update to 0 (realtime sees it), and the claim disappears.
                device.bills.setClaim(0, peroni, me, bill.id)
                device.bills.settle()
                assertEquals(0L, device.server.rows("bill_claims")[0].long("parts"))
                assertEquals(
                    true,
                    device.bills
                        .billNow(bill.id)
                        ?.claims
                        ?.isEmpty(),
                )

                // An editor who isn't a manager claims only for themselves.
                val other = UUID.randomUUID()
                val listId = assertNotNull(bill.listId)
                device.server.put(
                    "bills",
                    obj(
                        "id" to lower(other),
                        "list_id" to lower(listId),
                        "created_by" to SAM,
                        "status" to "open",
                        "currency" to "GBP",
                        "source" to "manual",
                        "mode" to "one_paid",
                    ),
                )
                val line = UUID.randomUUID()
                val mine = UUID.randomUUID()
                val samsPlace = UUID.randomUUID()
                device.server.put(
                    "bill_lines",
                    obj("id" to lower(line), "bill_id" to lower(other), "name" to "Naan", "quantity" to 2, "total_minor" to 600),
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
                device.bills.refresh(listOf(listId))
                val samsBill = assertNotNull(device.bills.billNow(other))
                assertFalse(device.bills.canManage(samsBill))
                assertTrue(device.bills.canClaim(mine, samsBill))
                assertFailsWith<BillStoreError.Forbidden> { device.bills.setClaim(UNIT, line, samsPlace, other) }
                assertFailsWith<BillStoreError.Forbidden> { device.bills.close(other) }
                device.bills.setClaim(UNIT, line, mine, other)
                assertEquals(UNIT, device.bills.billNow(other)?.parts(mine, line), "Shown at once, before the upload")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `outbox coalesces and keeps order`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                device.server.offline = true
                val list = UUID.randomUUID()
                val bill = device.createBill(list, members = emptyList(), guests = listOf("Jo"))
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val jo = bill.participants.first { it.isGuest }.id
                val peroni = bill.lines[0].id
                val dal = bill.lines[1].id

                // Rapid taps send one request, in the first tap's place.
                for (parts in listOf(UNIT, 2 * UNIT, 3 * UNIT)) device.bills.setClaim(parts, peroni, me, bill.id)
                device.bills.setClaim(UNIT, dal, jo, bill.id)
                device.bills.setClaim(0, peroni, me, bill.id)
                // A new line edited before it's sent goes as one insert; two edits of the bill as one PATCH.
                val naan = device.bills.addLine(BillDraft.Line(name = "Naan", totalMinor = 300), bill.id)
                val line = assertNotNull(device.bills.billNow(bill.id)?.line(naan))
                device.bills.updateLine(line.copy(totalMinor = 350), bill.id)
                var edited = assertNotNull(device.bills.billNow(bill.id)).copy(merchant = "Dishoom")
                device.bills.update(edited)
                edited = edited.copy(tip = BillMath.Extra(200, BillSplit.EQUAL))
                device.bills.update(edited)
                device.bills.settle()

                val ops = device.bills.outbox
                assertEquals(
                    listOf(
                        "insert bills",
                        "insertMany bill_participants",
                        "insertMany bill_lines",
                        "patch bills",
                        "claim bill_claims",
                        "claim bill_claims",
                        "insertMany bill_lines",
                        "patch bills",
                    ),
                    ops.map { "${it.kind.raw} ${it.table}" },
                )
                assertEquals("${lower(peroni)}:${lower(me)}", ops[4].rowId)
                assertEquals(0L, ops[4].objectBody.long("parts"), "The last tap wins, in the first one's place")
                assertEquals(350L, ops[6].rows.first().long("total_minor"), "An unsent insert takes the later edit")
                assertEquals(setOf("merchant", "tip_minor", "tip_split"), ops[7].objectBody.keys)
                // What's shown already has all of it.
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals("Dishoom", shown.merchant)
                assertEquals(350L, shown.line(naan)?.totalMinor)
                assertEquals(UNIT, shown.parts(jo, dal))
                assertEquals(0L, shown.parts(me, peroni))

                // Online, they're sent in order, one at a time.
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
                        "POST bill_lines",
                        "PATCH bills",
                        "POST bill_claims",
                        "POST bill_claims",
                        "POST bill_lines",
                        "PATCH bills",
                    ),
                    summary(device.server.writes),
                )
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals("Dishoom", device.server.row("bills", lower(bill.id))?.str("merchant"))
                assertEquals(1.0, device.clock.delays.first(), "The offline attempt backed off for a second")
            } finally {
                device.remove()
            }
        }

    @Test
    fun `offline claims survive a restart and replay in order`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val listId = assertNotNull(bill.listId)
                device.bills.refresh(listOf(listId)) // cached for offline viewing
                device.server.offline = true
                device.bills.setClaim(2 * UNIT, bill.lines[0].id, me, bill.id)
                device.bills.setClaim(UNIT, bill.lines[1].id, me, bill.id)
                device.bills.settle()
                assertTrue(device.outboxFile.isFile)

                // The app is killed and launched again, still offline: the claims show from the cache and the outbox.
                device.restart()
                assertEquals(listOf(BillOp.Kind.CLAIM, BillOp.Kind.CLAIM), device.bills.outbox.map { it.kind })
                device.bills.open(listId)
                device.bills.settle()
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(2 * UNIT, shown.parts(me, bill.lines[0].id))
                assertEquals(UNIT, shown.parts(me, bill.lines[1].id))

                device.server.offline = false
                device.server.clearLog()
                device.start()
                device.bills.flush()
                device.bills.settle()
                val claims = device.server.writes.filter { it.path == "/rest/v1/bill_claims" }
                assertEquals(listOf(lower(bill.lines[0].id), lower(bill.lines[1].id)), claims.map { body(it).str("line_id") })
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(2, device.server.rows("bill_claims").size)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `refresh reapplies pending ops`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val sam = bill.participants.first { it.userId == SAM }.id

                // My claim waits (writes fail) while Sam claims Dal and renames the bill on the server.
                device.server.failsWrites = true
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                device.server.put(
                    "bill_claims",
                    obj("line_id" to lower(bill.lines[1].id), "participant_id" to lower(sam), "bill_id" to lower(bill.id), "parts" to UNIT),
                )
                val row = assertNotNull(device.server.row("bills", lower(bill.id)))
                device.server.put("bills", JsonObject(row + ("merchant" to JsonPrimitive("Dishoom"))))

                device.bills.refresh(listOf(list))
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals("Dishoom", shown.merchant, "The server's rows replace the copy")
                assertEquals(UNIT, shown.parts(sam, bill.lines[1].id))
                assertEquals(UNIT, shown.parts(me, bill.lines[0].id), "A refresh never undoes a claim waiting to upload")
                assertEquals(1, device.bills.outbox.size)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a stale copy reconciles with the server`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val other = device.createBill(list, merchant = "Gone")
                // Meanwhile (no realtime): a manager removed a line and deleted the other bill, and Sam left.
                val removed = obj("deleted_at" to "2026-11-12T10:00:00Z")
                device.server.put(
                    "bill_lines",
                    JsonObject(assertNotNull(device.server.row("bill_lines", lower(bill.lines[1].id))) + removed),
                )
                device.server.put("bills", JsonObject(assertNotNull(device.server.row("bills", lower(other.id))) + removed))
                val samsPlace = bill.participants.first { it.userId == SAM }.id
                device.server.put(
                    "bill_participants",
                    JsonObject(assertNotNull(device.server.row("bill_participants", lower(samsPlace))) + removed),
                )

                device.bills.refresh(listOf(list))
                assertEquals(listOf(bill.id), device.bills.billsNow(list).map { it.id })
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(listOf("Peroni"), shown.lines.map { it.name })
                assertNull(shown.participant(samsPlace))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a closed bill refuses edits`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                device.bills.close(bill.id)
                device.bills.settle()
                device.server.clearLog()

                assertFailsWith<BillStoreError.Closed> { device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id) }
                assertFailsWith<BillStoreError.Closed> { device.bills.addLine(BillDraft.Line(name = "Chai", totalMinor = 300), bill.id) }
                assertFailsWith<BillStoreError.Closed> { device.bills.addParticipant(BillPerson.Guest("Al"), bill.id) }
                val edited = assertNotNull(device.bills.billNow(bill.id)).copy(merchant = "Later")
                assertFailsWith<BillStoreError.Closed> { device.bills.update(edited) }
                assertFalse(device.bills.canClaim(me, edited))
                assertTrue(device.server.writes.isEmpty(), "Nothing was queued")

                device.bills.reopen(bill.id)
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                assertEquals(listOf("PATCH bills", "POST bill_claims"), summary(device.server.writes))
                assertEquals("open", device.server.row("bills", lower(bill.id))?.str("status"))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a refused claim is dropped, refreshed and explained`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val sam = bill.participants.first { it.userId == SAM }.id
                val dal = bill.lines[1].id

                // Sam took the Dal a moment ago; this device hasn't heard yet.
                device.server.put(
                    "bill_claims",
                    obj("line_id" to lower(dal), "participant_id" to lower(sam), "bill_id" to lower(bill.id), "parts" to UNIT),
                )
                device.bills.setClaim(UNIT, dal, me, bill.id)
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty(), "A 23514 is dropped, not retried")
                assertEquals(
                    "Someone already claimed the rest of Dal.",
                    device.bills.lastError.value
                        ?.message,
                )
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(UNIT, shown.parts(sam, dal), "Pulled again: the server's claims")
                assertEquals(0L, shown.parts(me, dal))

                // Another manager closed the bill; this device's claim meets RLS.
                val row = assertNotNull(device.server.row("bills", lower(bill.id)))
                device.server.put("bills", JsonObject(row + ("status" to JsonPrimitive("closed"))))
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                assertEquals(
                    "This bill is closed.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertEquals(false, device.bills.billNow(bill.id)?.isOpen)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `a duplicate member is remapped`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID(), members = emptyList())
                // Sam was added from another phone; this one hasn't heard and adds Sam again, then claims for them.
                val serverSam = UUID.randomUUID()
                device.server.put(
                    "bill_participants",
                    obj("id" to lower(serverSam), "bill_id" to lower(bill.id), "user_id" to SAM, "kind" to "member", "position" to 5),
                )
                device.server.failsWrites = true
                val localSam = device.bills.addParticipant(BillPerson.Member(SAM), bill.id)
                device.bills.setClaim(UNIT, bill.lines[1].id, localSam, bill.id)
                device.bills.settle()
                device.server.failsWrites = false
                device.bills.flush()
                device.bills.settle()

                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.lastError.value)
                val claim = device.server.rows("bill_claims").first()
                assertEquals(lower(serverSam), claim.str("participant_id"), "The claim went to the server's place for Sam")
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(listOf(serverSam), shown.participants.filter { it.userId == SAM }.map { it.id })
                assertEquals(UNIT, shown.parts(serverSam, bill.lines[1].id))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `realtime rows apply per table and echoes are ignored`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val sam = bill.participants.first { it.userId == SAM }.id
                val peroni = bill.lines[0].id

                fun change(
                    kind: RealtimePostgresChange.Kind,
                    table: String,
                    record: JsonObject,
                    old: JsonObject = JsonObject(emptyMap()),
                ) = device.bills.apply(RealtimePostgresChange(kind, table, record, old))
                val l = lower(list)
                val b = lower(bill.id)

                // Sam's claim arrives as one bill_claims change; then they take one back.
                change(
                    RealtimePostgresChange.Kind.INSERT,
                    "bill_claims",
                    obj(
                        "line_id" to lower(peroni),
                        "participant_id" to lower(sam),
                        "bill_id" to b,
                        "list_id" to l,
                        "parts" to 2 * UNIT,
                        "last_modified_by" to SAM,
                    ),
                )
                assertEquals(2 * UNIT, device.bills.billNow(bill.id)?.parts(sam, peroni))
                change(
                    RealtimePostgresChange.Kind.UPDATE,
                    "bill_claims",
                    obj(
                        "line_id" to lower(peroni),
                        "participant_id" to lower(sam),
                        "bill_id" to b,
                        "list_id" to l,
                        "parts" to 0,
                        "last_modified_by" to SAM,
                    ),
                )
                assertEquals(
                    true,
                    device.bills
                        .billNow(bill.id)
                        ?.claims
                        ?.isEmpty(),
                    "A claim of 0 removes it",
                )

                // A new line, a renamed bill, a guest, a settlement; a line's tombstone.
                val chai = UUID.randomUUID()
                val al = UUID.randomUUID()
                val settlement = UUID.randomUUID()
                val chaiRow =
                    obj(
                        "id" to lower(chai),
                        "bill_id" to b,
                        "list_id" to l,
                        "name" to "Chai",
                        "quantity" to 2,
                        "total_minor" to 600,
                        "position" to 3,
                        "last_modified_by" to SAM,
                    )
                change(RealtimePostgresChange.Kind.INSERT, "bill_lines", chaiRow)
                val row = assertNotNull(device.server.row("bills", b))
                change(
                    RealtimePostgresChange.Kind.UPDATE,
                    "bills",
                    JsonObject(row + obj("merchant" to "Dishoom", "last_modified_by" to SAM)),
                )
                change(
                    RealtimePostgresChange.Kind.INSERT,
                    "bill_participants",
                    obj(
                        "id" to lower(al),
                        "bill_id" to b,
                        "list_id" to l,
                        "kind" to "guest",
                        "name" to "Al",
                        "position" to 4,
                        "last_modified_by" to SAM,
                    ),
                )
                change(
                    RealtimePostgresChange.Kind.INSERT,
                    "bill_settlements",
                    obj(
                        "id" to lower(settlement),
                        "list_id" to l,
                        "bill_id" to b,
                        "from_user_id" to SAM,
                        "to_user_id" to device.me,
                        "amount_minor" to 1200,
                        "currency" to "GBP",
                        "last_modified_by" to SAM,
                    ),
                )
                var shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals("Dishoom", shown.merchant)
                assertEquals("Chai", shown.line(chai)?.name)
                assertEquals(BillSnapshot.Participant.Kind.Guest, shown.participant(al)?.kind)
                assertEquals(listOf(BillSettlementSnapshot.Party.Member(SAM)), device.bills.settlements(list).map { it.from })
                change(RealtimePostgresChange.Kind.UPDATE, "bill_lines", JsonObject(chaiRow + obj("deleted_at" to "2026-11-12T10:00:00Z")))
                assertNull(device.bills.billNow(bill.id)?.line(chai), "A tombstone removes the row")

                // This account's echo of a row it has is ignored: what it shows is as new.
                device.bills.setClaim(UNIT, peroni, assertNotNull(device.bills.myParticipantId(bill)), bill.id)
                device.bills.settle()
                val stale = assertNotNull(device.server.row("bills", b))
                change(
                    RealtimePostgresChange.Kind.UPDATE,
                    "bills",
                    JsonObject(
                        stale + obj("merchant" to "Old name", "last_modified_by" to device.me),
                    ),
                )
                shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals("Dishoom", shown.merchant, "An echo never overwrites")

                // A hard delete (account deletion's cascade) carries only the key; an undecodable row is skipped.
                change(RealtimePostgresChange.Kind.DELETE, "bill_participants", JsonObject(emptyMap()), old = obj("id" to lower(al)))
                change(RealtimePostgresChange.Kind.INSERT, "bill_lines", obj("id" to "not-a-uuid", "name" to "Broken"))
                assertNull(device.bills.billNow(bill.id)?.participant(al))
                assertEquals(
                    2,
                    device.bills
                        .billNow(bill.id)
                        ?.lines
                        ?.size,
                )
            } finally {
                device.remove()
            }
        }

    @Test
    fun `bindings wait for availability`() =
        runTest {
            // The probe's answers (M7 §7.1).
            assertEquals(true, BillWire.availability(200, "[]"))
            assertEquals(false, BillWire.availability(404, """{"code":"PGRST205"}"""))
            assertEquals(false, BillWire.availability(400, """{"code":"42P01"}"""))
            assertNull(BillWire.availability(404, """{"code":"PGRST116"}"""))
            assertNull(BillWire.availability(503, ""))
            // A trip's one channel carries its stops' bills.
            val root = UUID.randomUUID()
            val stop = UUID.randomUUID()
            val tree = CoopChannel.billBindings(listOf(stop, root, root))
            assertEquals(BillTables.NAMES, tree.map { it.table })
            assertTrue(tree.all { it.event == "*" })
            assertEquals("list_id=in.(${listOf(lower(root), lower(stop)).sorted().joinToString(",")})", tree[0].filter)
            assertEquals(List(5) { "list_id=eq.${lower(root)}" }, CoopChannel.billBindings(listOf(root)).map { it.filter })

            // The engine joins the bill bindings only once the probe says the server has bills.
            val device = BillDevice(this)
            try {
                device.server.hasBills = null
                // The probe is a primary-key lookup that matches nothing (cheap whatever the account sees).
                assertEquals("/rest/v1/bills?select=id&id=eq.$NIL_ID", SupabaseRest.BILLS_PROBE_PATH)
                val factory = RealtimeSocketFactory { _, _, _ -> SilentSocket }
                val realtime = RealtimeClient(backgroundScope, factory, "https://example.invalid", "anon") { "token" }
                val store = InMemoryStore()
                val backend = FakeBackend().apply { offline = true }
                val list =
                    ClearList(
                        name = "Dinner",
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
                        backend,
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
                assertNull(device.bills.isAvailable.value)
                assertEquals(false, engine.boundBindings(list.id)?.any { it.table.startsWith("bill") })
                assertFalse(device.bills.canCreate(list.id), "No Scan Bill until the server is known to have bills")

                device.server.hasBills = true
                device.server.clearLog()
                device.bills.probeIfNeeded()
                runCurrent()
                device.bills.settle()
                val probe = device.server.log.first()
                assertEquals("GET /rest/v1/bills select=id&id=eq.$NIL_ID", "${probe.method} ${probe.path} ${probe.query}")
                val bound = assertNotNull(engine.boundBindings(list.id))
                assertEquals(CoopChannel.billBindings(listOf(list.id)), bound.filter { it.table.startsWith("bill") })
                assertTrue(device.bills.canCreate(list.id))

                // A row on the channel reaches the bills (the list was pulled once the bindings joined).
                val billId = UUID.randomUUID()
                realtime.channel(CoopChannel.topic(list.id)).onPostgresChange?.invoke(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.INSERT,
                        "bills",
                        obj(
                            "id" to lower(billId),
                            "list_id" to lower(list.id),
                            "created_by" to SAM,
                            "currency" to "GBP",
                            "status" to "open",
                            "source" to "scan",
                            "mode" to "one_paid",
                            "last_modified_by" to SAM,
                        ),
                        JsonObject(emptyMap()),
                    ),
                )
                runCurrent()
                assertEquals(listOf(billId), device.bills.billsNow(list.id).map { it.id })
                engine.unsubscribe(list.id)
            } finally {
                device.remove()
            }

            // A server without the migration: no bindings, no shared bills.
            val old = BillDevice(this)
            try {
                old.server.hasBills = false
                old.bills.probeIfNeeded()
                assertEquals(false, old.bills.isAvailable.value)
                assertFalse(old.bills.canCreate(root))
                assertFailsWith<BillStoreError.Unavailable> {
                    old.bills.create(BillDraft(), root, emptyList(), null, BillMode.ONE_PAID)
                }
            } finally {
                old.remove()
            }
        }

    @Test
    fun `notify runs after the inserts and retries once`() =
        runTest {
            // Who announces what (M7 §4.3): this account's open bill, not yet announced, with a line and another member.
            var bill =
                BillSnapshot(
                    id = UUID.randomUUID(),
                    createdBy = "me",
                    lines = listOf(BillSnapshot.Line(UUID.randomUUID(), "Dal", 1, null, 895, 0)),
                    participants =
                        listOf(
                            BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Member("me"), null, 0),
                            BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Guest, "Jo", 1),
                        ),
                )
            assertFalse(SharedBills.needsAnnouncement(bill, "me"), "Guests never hear it")
            bill =
                bill.copy(
                    participants =
                        bill.participants + BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Member(SAM), null, 2),
                )
            assertTrue(SharedBills.needsAnnouncement(bill, "ME"))
            assertFalse(SharedBills.needsAnnouncement(bill, SAM), "Only its creator announces it")
            val closed = bill.copy(status = BillStatus.CLOSED)
            val announced = bill.copy(notifiedAt = Instant.now())
            val empty = bill.copy(lines = emptyList())
            assertTrue(listOf(closed, announced, empty).none { SharedBills.needsAnnouncement(it, "me") })

            // After the inserts; a 429 waits its retryAfter (at most 120 s) once.
            val device = BillDevice(this)
            try {
                device.start()
                device.clock.retries = true
                device.server.notifyReplies += listOf(429 to obj("error" to "Too soon", "retryAfter" to 300), 200 to obj("sent" to 1))
                val list = UUID.randomUUID()
                val created = device.createBill(list)
                device.bills.settle()
                assertEquals(
                    listOf(
                        "POST bills",
                        "POST bill_participants",
                        "POST bill_participants",
                        "POST bill_lines",
                        "POST bill_lines",
                        "PATCH bills",
                        "POST /functions/v1/list-notify",
                        "POST /functions/v1/list-notify",
                    ),
                    summary(device.server.writes),
                )
                val notify = device.server.writes.last()
                assertEquals(obj("listId" to lower(list), "kind" to "bill", "billId" to lower(created.id)), body(notify))
                assertEquals(20.seconds, notify.timeout)
                assertTrue(120.0 in device.clock.delays, "retryAfter is capped at 120 s")
                assertTrue(device.bills.outbox.isEmpty())

                // Twice too soon: dropped silently; so is a 403 or 503. A personal-only or guest-only bill never asks.
                device.server.clearLog()
                device.server.notifyReplies += listOf(429 to obj("retryAfter" to 5), 429 to obj("retryAfter" to 5))
                device.createBill(list)
                device.bills.settle()
                assertEquals(2, device.server.writes.count { it.path.endsWith("list-notify") })
                device.server.clearLog()
                device.server.notifyReplies += listOf(503 to obj("error" to "push_unconfigured"))
                device.createBill(list)
                device.createBill(list, members = emptyList())
                device.bills.settle()
                assertEquals(1, device.server.writes.count { it.path.endsWith("list-notify") })
                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.lastError.value)

                // A member added later announces a bill that had nobody to tell.
                device.server.clearLog()
                val quiet = device.createBill(list, members = emptyList())
                device.bills.addParticipant(BillPerson.Member(SAM), quiet.id)
                device.bills.settle()
                assertEquals(listOf("POST bill_participants", "POST /functions/v1/list-notify"), summary(device.server.writes).takeLast(2))
            } finally {
                device.remove()
            }
        }

    @Test
    fun `sign out clears cache and outbox`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                device.createBill(list)
                device.bills.refresh(listOf(list))
                device.server.offline = true
                val bill = device.bills.billsNow(list).first()
                device.bills.setClaim(UNIT, bill.lines[0].id, assertNotNull(device.bills.myParticipantId(bill)), bill.id)
                device.bills.settle()
                val cache = File(device.cacheDirectory, "${lower(list)}.json")
                assertTrue(cache.isFile && device.outboxFile.isFile)

                // Another account's deletion leaves them; this account's removes them.
                device.bills.removeDeletedAccountData("someone-else")
                assertTrue(device.bills.outbox.isNotEmpty())
                device.bills.resetForAccountTransition()
                assertFalse(cache.exists() || device.outboxFile.exists())
                assertTrue(device.bills.outbox.isEmpty() && device.bills.billsNow(list).isEmpty())
                assertNull(device.bills.isAvailable.value)

                // An outbox written for another account is never loaded.
                val op = BillOp(BillOp.Kind.NOTIFY, "bills", "x", list, UUID.randomUUID(), JsonObject(emptyMap()))
                device.directory.mkdirs()
                device.outboxFile.writeText(obj("v" to 1, "scope" to "someone-else", "ops" to JsonArray(listOf(op.json()))).toString())
                device.restart()
                assertTrue(device.bills.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    @Test
    fun `offline cache round trips`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")
                device.bills.refresh(listOf(list))

                val json = Json.parseToJsonElement(File(device.cacheDirectory, "${lower(list)}.json").readText()) as JsonObject
                assertEquals(1L, json.long("v"))
                assertEquals(device.me, json.str("scope"))
                assertNotNull(json.long("fetchedAt"))
                val rows = json["rows"] as JsonObject
                assertEquals(BillTables.NAMES.toSet(), rows.keys)
                assertEquals(2, (rows["bill_lines"] as JsonArray).size, "The raw server rows")

                // Launched again offline: the bill opens from the cache.
                device.server.offline = true
                device.restart()
                assertNull(device.bills.billNow(bill.id))
                device.bills.open(list)
                device.bills.settle()
                val cached = assertNotNull(device.bills.billNow(bill.id))
                assertEquals("Dishoom", cached.merchant)
                assertEquals(listOf("Peroni", "Dal"), cached.lines.map { it.name })
                assertEquals(3, cached.participants.size)
                assertEquals(device.bills.billsNow(list).first(), cached)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `settlements are stored without UI`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                device.server.clearLog()
                val id =
                    device.bills.addSettlement(
                        BillSettlementSnapshot.Party.Member(SAM),
                        BillSettlementSnapshot.Party.Me,
                        1200,
                        "GBP",
                        list,
                        bill.id,
                    )
                val settledAt = Instant.ofEpochSecond(1_794_480_000)
                device.bills.setSettled(id, settledAt, list)
                device.bills.settle()
                assertEquals(listOf("POST bill_settlements", "PATCH bill_settlements"), summary(device.server.writes))
                val insert = body(device.server.writes[0])
                assertEquals(setOf("id", "list_id", "bill_id", "from_user_id", "to_user_id", "amount_minor", "currency"), insert.keys)
                assertEquals(obj("settled_at" to SupabaseTimestamp.format(settledAt)), body(device.server.writes[1]))
                val settlement = device.bills.settlements(list).first()
                assertEquals(BillSettlementSnapshot.Party.Member(SAM), settlement.from)
                assertEquals(BillSettlementSnapshot.Party.Member(device.me), settlement.to)
                assertNotNull(settlement.settledAt)
            } finally {
                device.remove()
            }
        }

    /**
     * A close, a reopen and a delete each go alone (the M7 iOS client review's S1, the backend review): the server reads a
     * reopen with edits as an edit of a closed bill and refuses all of it, and the write that deletes a closed bill may
     * change nothing else. So no patch merges into them, and they merge into nothing.
     */
    @Test
    fun `closes, reopens and deletes are sent alone`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                device.server.clearLog()

                // Back to back, before anything is sent: each would otherwise merge into the one before.
                device.bills.update(assertNotNull(device.bills.billNow(bill.id)).copy(merchant = "Dishoom"))
                device.bills.close(bill.id)
                device.bills.reopen(bill.id)
                device.bills.update(assertNotNull(device.bills.billNow(bill.id)).copy(tip = BillMath.Extra(200, BillSplit.EQUAL)))
                assertEquals(
                    listOf(setOf("merchant"), setOf("status"), setOf("status"), setOf("tip_minor", "tip_split")),
                    device.bills.outbox.map { it.objectBody.keys },
                )
                device.bills.settle()
                assertEquals(List(4) { "PATCH bills" }, summary(device.server.writes))
                assertEquals("open", device.server.row("bills", lower(bill.id))?.str("status"))
                assertEquals(200L, device.server.row("bills", lower(bill.id))?.long("tip_minor"))

                // Another manager closed the second bill; this device renames it and deletes it before hearing.
                val other = device.createBill(list, merchant = "Gone")
                val row = assertNotNull(device.server.row("bills", lower(other.id)))
                device.server.put("bills", JsonObject(row + ("status" to JsonPrimitive("closed"))))
                device.server.clearLog()
                device.bills.update(assertNotNull(device.bills.billNow(other.id)).copy(merchant = "Late"))
                device.bills.delete(other.id)
                device.bills.settle()
                assertEquals(listOf(setOf("merchant"), setOf("deleted_at")), device.server.writes.map { body(it).keys })
                assertNotNull(device.server.row("bills", lower(other.id))?.str("deleted_at"), "The delete still lands")
                assertEquals(listOf(bill.id), device.bills.billsNow(list).map { it.id })
                assertTrue(device.bills.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    /** The outbox's file, byte for byte iOS's shape (API_CONTRACT §5.20): the persisted op reads back as it was. */
    @Test
    fun `outbox ops are written in iOS's shape`() {
        val list = UUID.fromString("0e8d2c4a-0000-4000-8000-0000000000a1")
        val bill = UUID.fromString("0e8d2c4a-0000-4000-8000-0000000000b1")
        val op =
            BillOp(
                BillOp.Kind.NOTIFY,
                "bills",
                lower(bill),
                list,
                bill,
                JsonObject(emptyMap()),
                id = UUID.fromString("0e8d2c4a-0000-4000-8000-0000000000c1"),
                attempts = 1,
                notBefore = Instant.ofEpochSecond(1_794_480_120, 500),
            )
        assertEquals(
            Json.parseToJsonElement(
                """{"id":"0e8d2c4a-0000-4000-8000-0000000000c1","kind":"notify","table":"bills","rowID":"${lower(bill)}",
                "listID":"${lower(list)}","body":{},"attempts":1,"billID":"${lower(bill)}","notBefore":1794480121}""",
            ),
            op.json(),
        )
        assertEquals(op.copy(notBefore = Instant.ofEpochSecond(1_794_480_121)), BillOp.from(op.json()))
        val claim =
            BillOp(BillOp.Kind.CLAIM, "bill_claims", "a:b", list, null, obj("line_id" to "a", "participant_id" to "b", "parts" to 0))
        assertEquals(JsonNull, claim.json()["billID"])
        assertNull(claim.json()["notBefore"])
        assertEquals(claim, BillOp.from(claim.json()))
        assertNull(BillOp.from(JsonObject(claim.json() + ("kind" to JsonPrimitive("upsert")))))
        assertNull(BillOp.from(JsonObject(claim.json() + ("table" to JsonPrimitive("grocery_lists")))))
        assertNull(BillOp.from(JsonObject(claim.json() + ("body" to JsonPrimitive(3)))))
    }

    /** JSON integers as iOS's `BillWire.int64` reads them: whole numbers or digits, never a boolean (ServicesSharedBills.swift:140-150). */
    @Test
    fun `wire integers are whole numbers or digits`() {
        assertEquals(3L, BillWire.int64(JsonPrimitive(3)))
        assertEquals(3L, BillWire.int64(JsonPrimitive(3.0)))
        assertEquals(12L, BillWire.int64(JsonPrimitive("12")))
        assertNull(BillWire.int64(JsonPrimitive(2.5)))
        assertNull(BillWire.int64(JsonPrimitive(true)))
        assertNull(BillWire.int64(JsonPrimitive("lots")))
        assertNull(BillWire.int64(JsonNull))
        assertNull(BillWire.int64(null))
        assertEquals("abc", BillWire.string(JsonPrimitive("abc")))
        assertNull(BillWire.string(JsonPrimitive(3)))
        assertEquals("0e8d2c4a-0000-4000-8000-0000000000aa", BillWire.lowerId(JsonPrimitive("0E8D2C4A-0000-4000-8000-0000000000AA")))
    }

    // Harness

    /** A socket that takes every frame and answers none: the engine's joins are only recorded. */
    private object SilentSocket : RealtimeSocket {
        override fun send(text: String): Boolean = true

        override fun close(code: Int) = Unit
    }

    /** The test's clock and sleep: a sleep records its seconds and moves the clock; it says go on only while [retries]. */
    private class BillClock {
        var now: Instant = Instant.ofEpochSecond(1_794_480_000) // 2026-11-12
        val delays = mutableListOf<Double>()
        var retries = false
    }

    /** One device: a signed-in [AuthClient] over the server, and a [SharedBills] on temporary files. */
    private class BillDevice(
        private val test: TestScope,
        val server: BillServer = BillServer(UUID.randomUUID().toString()),
        val directory: File = createTempDirectory("bills").toFile(),
    ) {
        private val config = SupabaseConfig("https://example.invalid", "anon")
        val auth =
            AuthClient(
                config,
                server,
                InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, server.userId)),
                test.backgroundScope,
            )
        private val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
        private val rpc = SupabaseRpc(config, auth, rest)
        val clock = BillClock()
        var role: ShareRole? = ShareRole.OWNER
        val outboxFile = File(directory, BillOutbox.FILE_NAME)
        val cacheDirectory = File(directory, "cache")
        var bills: SharedBills = makeBills()
            private set

        val me: String get() = server.userId

        /** A fresh store on the same files: the app launched again. */
        fun makeBills(): SharedBills =
            SharedBills(
                auth,
                rest,
                rpc,
                test.backgroundScope,
                BillOutbox(outboxFile),
                BillCache(cacheDirectory),
                sleep = { wait: Duration ->
                    clock.delays += wait.toDouble(DurationUnit.SECONDS)
                    clock.now = clock.now.plus(wait.toJavaDuration())
                    clock.retries
                },
                now = { clock.now },
            ).also { it.listRole = { role } }

        fun restart() {
            bills = makeBills()
        }

        suspend fun start() {
            bills.probeIfNeeded()
            bills.settle()
        }

        /**
         * A bill this device creates on [list] and sends: Peroni (3 × £5.50) and Dal £8.95; You, Sam (a member) and Jo (a
         * guest); You paid.
         */
        suspend fun createBill(
            list: UUID,
            members: List<String> = listOf(SAM),
            guests: List<String> = listOf("Jo"),
            merchant: String? = null,
            payer: BillPerson? = BillPerson.Me,
        ): BillSnapshot {
            val draft =
                BillDraft(
                    currency = "GBP",
                    source = BillSource.SCAN,
                    merchant = merchant,
                    lines =
                        listOf(
                            BillDraft.Line(name = "Peroni", quantity = 3, unitPriceMinor = 550, totalMinor = 1650),
                            BillDraft.Line(name = "Dal", quantity = 1, totalMinor = 895),
                        ),
                )
            val people = listOf(BillPerson.Me) + members.map { BillPerson.Member(it) } + guests.map { BillPerson.Guest(it) }
            val bill = bills.create(draft, list, people, payer, BillMode.ONE_PAID)
            bills.settle()
            return bill
        }

        fun remove() {
            directory.deleteRecursively()
        }
    }

    /**
     * PostgREST and the Edge functions as the bill store meets them, in memory (iOS `BillServer`,
     * SharedBillsTests.swift:23-221): the five bill tables with the server's stamps, the guards that matter to the client
     * (a line's capacity, a closed bill, one place per member, a payer on the bill) and scripted list-notify replies.
     */
    private class BillServer(
        val userId: String,
    ) : HttpTransport {
        data class Sent(
            val method: String,
            val path: String,
            val query: String,
            val prefer: String?,
            val body: JsonElement?,
            val timeout: Duration,
        )

        /** The probe's answer: true has the tables, false is a server without the migration, null is a 503. */
        var hasBills: Boolean? = true
        var offline = false

        /** Writes fail with 503 (reads still work). */
        var failsWrites = false

        /** list-notify's replies, in order; then 200 `{sent: 1}`. */
        val notifyReplies = ArrayDeque<Pair<Int, JsonObject>>()

        /** Rows by table, then key (`id`, or "<line>:<participant>"). */
        private val tables = HashMap<String, LinkedHashMap<String, JsonObject>>()
        val log = mutableListOf<Sent>()
        private var tick = 0

        val writes: List<Sent> get() = log.filter { it.method != "GET" }

        fun clearLog() = log.clear()

        fun rows(table: String): List<JsonObject> = tables[table]?.values?.toList().orEmpty()

        fun row(
            table: String,
            key: String,
        ): JsonObject? = tables[table]?.get(key)

        private fun stamp(): String {
            tick += 1
            return String.format(Locale.ROOT, "2026-11-12T10:%02d:%02d.123456+00:00", tick / 60, tick % 60)
        }

        private fun store(
            table: String,
            key: String,
            row: Map<String, JsonElement>,
        ) {
            tables.getOrPut(table) { LinkedHashMap() }[key] = JsonObject(row)
        }

        /** Puts a row on the server as another member's write would (stamped, not logged). */
        fun put(
            table: String,
            row: JsonObject,
            by: String = SAM,
        ) {
            val stamped = row.toMutableMap()
            stamped["updated_at"] = JsonPrimitive(stamp())
            stamped["last_modified_by"] = JsonPrimitive(by)
            if (stamped["created_at"] == null) stamped["created_at"] = JsonPrimitive(stamp())
            if (table != "bill_claims" && stamped["deleted_at"] == null) stamped["deleted_at"] = JsonNull
            if (table == "bill_claims" || table == "bill_lines" || table == "bill_participants") {
                val listId = stamped.str("bill_id")?.let { row("bills", it) }?.get("list_id")
                if (listId != null) stamped["list_id"] = listId
            }
            val key = BillTables.key(table, JsonObject(stamped)) ?: return
            store(table, key, stamped)
        }

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val url = request.url
            val method = request.method
            val query = url.query.orEmpty()
            val text = request.body?.let { body -> Buffer().also { body.writeTo(it) }.readUtf8() }.orEmpty()
            val body = text.takeIf { it.isNotEmpty() }?.let(Json::parseToJsonElement)
            log += Sent(method, url.encodedPath, query, request.header("Prefer"), body, timeout)
            if (offline) throw IOException("The Internet connection appears to be offline.")
            if (url.encodedPath == "/functions/v1/list-notify") {
                val next = notifyReplies.removeFirstOrNull() ?: return reply(200, obj("sent" to 1))
                return reply(next.first, next.second)
            }
            val table = url.encodedPath.removePrefix("/rest/v1/")
            val params = LinkedHashMap<String, String>()
            for (part in query.split('&').filter { it.isNotEmpty() }) {
                val pair = part.split('=', limit = 2)
                params.putIfAbsent(pair[0], pair.getOrElse(1) { "" })
            }
            if (table !in BillTables.NAMES) {
                if (table == "clearlist_profiles") return reply(200, JsonArray(listOf(obj("display_name" to "Me"))))
                return reply(if (method == "GET") 200 else 201, JsonArray(emptyList()))
            }
            if (method != "GET" && failsWrites) return reply(503, obj("message" to "unavailable"))
            return when (method) {
                "GET" -> get(table, params)
                "POST" -> post(table, body)
                "PATCH" -> patch(table, params, body as? JsonObject ?: JsonObject(emptyMap()))
                else -> reply(405, JsonObject(emptyMap()))
            }
        }

        private fun get(
            table: String,
            params: Map<String, String>,
        ): HttpResponse {
            if (table == "bills" && params["select"] == "id" && params["id"] == "eq.$NIL_ID") {
                return when (hasBills) {
                    true -> reply(200, JsonArray(emptyList()))
                    false -> reply(404, obj("code" to "PGRST205", "message" to "Could not find the table 'public.bills'"))
                    null -> reply(503, obj("message" to "unavailable"))
                }
            }
            params["bill_id"]?.let { filter -> return reply(200, JsonArray(rows(table).filter { it.str("bill_id") == filter.drop(3) })) }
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
            val matching =
                rows(table).filter { row ->
                    val list = row.str("list_id")
                    when {
                        list == null || list !in lists -> false
                        params["deleted_at"] == "is.null" && row.str("deleted_at") != null -> false
                        params["parts"] == "gt.0" && (row.long("parts") ?: 0) <= 0 -> false
                        else -> true
                    }
                }
            return reply(200, JsonArray(matching))
        }

        private fun post(
            table: String,
            body: JsonElement?,
        ): HttpResponse {
            if (table == "bill_claims") {
                val claim = (body as? JsonObject)?.toMutableMap()
                val lineId = claim?.str("line_id")
                val person = claim?.str("participant_id")
                val line = lineId?.let { row("bill_lines", it) }
                val billId = line?.str("bill_id")
                val bill = billId?.let { row("bills", it) }
                if (claim == null || person == null || line == null || bill == null) {
                    return reply(400, obj("code" to "23514", "message" to "The claim is for another bill"))
                }
                if (bill.str("status") != "open") {
                    return reply(403, obj("code" to "42501", "message" to "new row violates row-level security policy"))
                }
                val parts = claim.long("parts") ?: 0
                val others =
                    rows("bill_claims")
                        .filter { it.str("line_id") == lineId && it.str("participant_id") != person }
                        .sumOf { it.long("parts") ?: 0 }
                val quantity = line.long("quantity") ?: 1
                if (parts > 0 && others + parts > quantity * UNIT) {
                    return reply(400, obj("code" to "23514", "message" to "Someone already claimed the rest of this line"))
                }
                claim["bill_id"] = JsonPrimitive(billId)
                claim["list_id"] = bill["list_id"] ?: JsonNull
                claim["updated_at"] = JsonPrimitive(stamp())
                claim["last_modified_by"] = JsonPrimitive(userId)
                store(table, "$lineId:$person", claim)
                return reply(201, JsonArray(emptyList()))
            }
            val incoming = (body as? JsonArray)?.map { it as JsonObject } ?: listOf(body as? JsonObject ?: JsonObject(emptyMap()))
            if (table == "bill_participants") {
                for (row in incoming) {
                    val user = row.str("user_id") ?: continue
                    val bill = row.str("bill_id") ?: continue
                    if (rows(table).any { it.str("user_id") == user && it.str("bill_id") == bill && it.str("id") != row.str("id") }) {
                        return reply(409, obj("code" to "23505", "message" to "duplicate key value violates unique constraint"))
                    }
                }
            }
            for (sent in incoming) {
                val id = sent.str("id") ?: continue
                if (row(table, id) != null) continue // ignore-duplicates
                val row = sent.toMutableMap()
                val now = JsonPrimitive(stamp())
                row["created_at"] = now
                row["updated_at"] = now
                row["last_modified_by"] = JsonPrimitive(userId)
                if (row["deleted_at"] == null) row["deleted_at"] = JsonNull
                when (table) {
                    "bills" -> {
                        row["created_by"] = JsonPrimitive(userId)
                        row["payer_participant_id"] = JsonNull // set once that participant exists
                        row["notified_at"] = JsonNull
                        row["closed_at"] = JsonNull
                    }
                    "bill_participants", "bill_lines" -> {
                        if (table == "bill_participants") {
                            val user = row.str("user_id")
                            row["kind"] = JsonPrimitive(if (user == null) "guest" else "member")
                            if (user !=
                                null
                            ) {
                                row["name"] = JsonPrimitive(if (user == userId) "Me" else user.replaceFirstChar { it.uppercase() })
                            }
                        }
                        row["list_id"] = row.str("bill_id")?.let { row("bills", it) }?.get("list_id") ?: JsonNull
                    }
                    else -> row["created_by"] = JsonPrimitive(userId)
                }
                store(table, id, row)
            }
            return reply(201, JsonArray(emptyList()))
        }

        private fun patch(
            table: String,
            params: Map<String, String>,
            fields: JsonObject,
        ): HttpResponse {
            val id = params["id"]?.drop(3) ?: return reply(200, JsonArray(emptyList()))
            val row = row(table, id)?.toMutableMap() ?: return reply(200, JsonArray(emptyList()))
            if (table == "bills") {
                val changesContent = (fields.keys - setOf("status", "deleted_at")).isNotEmpty()
                if (row.str("status") == "closed" && fields["status"] == null && changesContent) {
                    return reply(400, obj("code" to "23514", "message" to "Reopen the bill to change it"))
                }
                val payer = fields.str("payer_participant_id")
                if (payer != null && row("bill_participants", payer)?.str("bill_id") != id) {
                    return reply(400, obj("code" to "23514", "message" to "The payer must be on the bill"))
                }
                fields.str("status")?.let { status ->
                    row["closed_at"] = if (status == "closed") JsonPrimitive(stamp()) else JsonNull
                    row["closed_by"] = if (status == "closed") JsonPrimitive(userId) else JsonNull
                }
            }
            row += fields
            row["updated_at"] = JsonPrimitive(stamp())
            row["last_modified_by"] = JsonPrimitive(userId)
            store(table, id, row)
            return reply(200, JsonArray(listOf(JsonObject(row))))
        }

        private fun reply(
            status: Int,
            json: JsonElement,
        ) = HttpResponse(status, json.toString())
    }

    private companion object {
        val UNIT = BillMath.PARTS_PER_UNIT

        /** The id the availability probe looks up: none has it (M7 §7.1, backend review S2). */
        const val NIL_ID = "00000000-0000-0000-0000-000000000000"

        /** Sam, another member of the list. */
        const val SAM = "00000000-0000-4000-8000-00000000005a"

        /** Server-owned columns a client never sends (M7 §7.2). */
        val SERVER_OWNED =
            setOf("created_by", "created_at", "updated_at", "last_modified_by", "closed_at", "closed_by", "notified_at", "kind", "version")

        fun lower(id: UUID): String = id.toString()

        fun isUuid(text: String): Boolean = runCatching { UUID.fromString(text) }.isSuccess && text.length == 36

        fun body(request: BillServer.Sent): JsonObject = request.body as? JsonObject ?: JsonObject(emptyMap())

        fun bodies(request: BillServer.Sent): List<JsonObject> =
            (request.body as? JsonArray)?.map { it as JsonObject } ?: listOf(body(request))

        fun summary(requests: List<BillServer.Sent>): List<String> = requests.map { "${it.method} ${it.path.removePrefix("/rest/v1/")}" }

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

        fun Map<String, JsonElement>.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    }
}
