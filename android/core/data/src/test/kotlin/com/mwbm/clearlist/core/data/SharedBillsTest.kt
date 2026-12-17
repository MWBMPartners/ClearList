package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import okio.Buffer
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.toJavaDuration

/**
 * Shared-list bills (holiday plan M7, docs/plans/designs/M7-bills.md §7, §8.3; SYNC_SPEC §9.17, §12): [SharedBills] over
 * a scripted PostgREST ([BillServer], a fake [HttpTransport] under a real [AuthClient], [SupabaseRest] and [SupabaseRpc])
 * and temporary directories for the cache and the outbox, with a test clock and sleep (virtual time, no waiting, no
 * network). Ports of iOS `SharedBillsTests` (ClearlistTests/SharedBillsTests.swift), under the same names: the wire rows,
 * the outbox's order, coalescing and refusals, the pull with pending ops on top, realtime apply by the server's stamp (the
 * echo rule), the availability probe gating the engine's bindings, the announcement, the account lifecycle, and the M7
 * client review's findings. The scripted server refuses as 20261107160000_bills.sql's guards do.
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
                assertEquals(
                    "resolution=ignore-duplicates,return=representation",
                    writes[0].prefer,
                    "The stored row comes back, with its stamp",
                )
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
                assertTrue(writes.subList(1, 5).all { it.prefer == "resolution=ignore-duplicates,return=representation" })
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
                            it.prefer == "resolution=merge-duplicates,return=representation"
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
    fun `realtime rows apply per table by the server's stamp`() =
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

                fun stamp() = device.server.stamp() // each a later server stamp
                device.server.clearLog()

                // Sam's claim arrives as one bill_claims change; then they take one back.
                val claim =
                    obj(
                        "line_id" to lower(peroni),
                        "participant_id" to lower(sam),
                        "bill_id" to b,
                        "list_id" to l,
                        "last_modified_by" to SAM,
                    )
                change(
                    RealtimePostgresChange.Kind.INSERT,
                    "bill_claims",
                    JsonObject(
                        claim + obj("parts" to 2 * UNIT, "updated_at" to stamp()),
                    ),
                )
                assertEquals(2 * UNIT, device.bills.billNow(bill.id)?.parts(sam, peroni))
                change(RealtimePostgresChange.Kind.UPDATE, "bill_claims", JsonObject(claim + obj("parts" to 0, "updated_at" to stamp())))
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
                change(RealtimePostgresChange.Kind.INSERT, "bill_lines", JsonObject(chaiRow + obj("updated_at" to stamp())))
                val row =
                    JsonObject(
                        assertNotNull(device.server.row("bills", b)) +
                            obj("merchant" to "Dishoom", "last_modified_by" to SAM, "updated_at" to stamp()),
                    )
                change(RealtimePostgresChange.Kind.UPDATE, "bills", row)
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
                        "updated_at" to stamp(),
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
                        "updated_at" to stamp(),
                    ),
                )
                var shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals("Dishoom", shown.merchant)
                assertEquals("Chai", shown.line(chai)?.name)
                assertEquals(BillSnapshot.Participant.Kind.Guest, shown.participant(al)?.kind)
                assertEquals(listOf(BillSettlementSnapshot.Party.Member(SAM)), device.bills.settlements(list).map { it.from })
                change(
                    RealtimePostgresChange.Kind.UPDATE,
                    "bill_lines",
                    JsonObject(chaiRow + obj("deleted_at" to "2026-11-12T10:00:00Z", "updated_at" to stamp())),
                )
                assertNull(device.bills.billNow(bill.id)?.line(chai), "A tombstone removes the row")
                change(
                    RealtimePostgresChange.Kind.UPDATE,
                    "bill_lines",
                    JsonObject(
                        chaiRow + obj("updated_at" to "2026-11-12T09:00:00.000000+00:00"),
                    ),
                )
                assertNull(
                    device.bills.billNow(bill.id)?.line(chai),
                    "The tombstone's stamp keeps a late, older edit from bringing it back",
                )

                // An older row never overwrites a newer one, whoever wrote it (the echo rule is the server's stamp).
                var late = JsonObject(row + obj("merchant" to "Old name", "updated_at" to "2026-11-12T09:00:00.000000+00:00"))
                change(RealtimePostgresChange.Kind.UPDATE, "bills", late)
                late = JsonObject(late + obj("last_modified_by" to device.me))
                change(RealtimePostgresChange.Kind.UPDATE, "bills", late)
                assertEquals("Dishoom", device.bills.billNow(bill.id)?.merchant, "An older row never overwrites")
                // A newer row this account wrote (on its other phone) shows at once.
                late = JsonObject(late + obj("merchant" to "Dishoom Shoreditch", "updated_at" to stamp()))
                change(RealtimePostgresChange.Kind.UPDATE, "bills", late)
                assertEquals("Dishoom Shoreditch", device.bills.billNow(bill.id)?.merchant, "Not dropped as an echo")

                // My own write's echo is the row it returned (the same stamp and values): nothing changes, nothing is pulled.
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                device.bills.setClaim(UNIT, peroni, mine, bill.id)
                device.bills.settle()
                device.server.clearLog()
                change(
                    RealtimePostgresChange.Kind.UPDATE,
                    "bill_claims",
                    assertNotNull(device.server.row("bill_claims", "${lower(peroni)}:${lower(mine)}")),
                )
                device.bills.settle()
                shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(UNIT, shown.parts(mine, peroni))
                assertTrue(device.server.log.isEmpty(), "No pull: ${summary(device.server.log)}")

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

    /** The echo rule's fallback (M7 review S2): no stamp on a side, or one stamp with other values; applied, then pulled once. */
    @Test
    fun `rows the stamp can't order are pulled`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")

                fun pulls() =
                    device.server.log.count { it.method == "GET" && it.path == "/rest/v1/bills" && it.query.startsWith("list_id=") }
                device.server.clearLog()
                var row =
                    JsonObject(
                        assertNotNull(device.server.row("bills", lower(bill.id))) + obj("merchant" to "Unstamped") - "updated_at",
                    )
                repeat(
                    3,
                ) { device.bills.apply(RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bills", row, JsonObject(emptyMap()))) }
                assertEquals("Unstamped", device.bills.billNow(bill.id)?.merchant, "Applied as it came")
                device.bills.settle()
                assertEquals(1, pulls(), "…then pulled once")
                assertEquals("Dishoom", device.bills.billNow(bill.id)?.merchant, "The pull settles it")

                device.server.clearLog()
                row = JsonObject(assertNotNull(device.server.row("bills", lower(bill.id))) + obj("merchant" to "Same stamp"))
                device.bills.apply(RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bills", row, JsonObject(emptyMap())))
                assertEquals("Same stamp", device.bills.billNow(bill.id)?.merchant)
                device.bills.settle()
                assertEquals(1, pulls())
                assertEquals("Dishoom", device.bills.billNow(bill.id)?.merchant)
            } finally {
                device.remove()
            }
        }

    @Test
    fun `stamps read to the microsecond`() {
        fun stamp(text: String) = BillWire.stamp(JsonPrimitive(text))
        val base = assertNotNull(stamp("2026-11-12T10:00:01.000001+00:00"))
        assertEquals(1_794_477_601_000_001L, base, "Microseconds since 1970, exactly")
        assertEquals(1L, assertNotNull(stamp("2026-11-12T10:00:01.000002+00:00")) - base)
        assertEquals(stamp("2026-11-12T10:00:01.500000Z"), stamp("2026-11-12 10:00:01.5+00"))
        assertEquals(base, stamp("2026-11-12T11:00:01.000001+01:00"))
        assertEquals(base, stamp("2026-11-12T05:30:01.000001-0430"))
        assertEquals(1_794_477_601_000_000L, stamp("2026-11-12T10:00:01Z"))
        assertEquals(-1L, stamp("1969-12-31T23:59:59.999999Z"))
        for (bad in listOf(
            "",
            "2026-11-12",
            "2026-13-12T10:00:01Z",
            "2026-11-12T10:00:01.Z",
            "2026-11-12T10:00:01+",
            "nope",
            "2026-11-12T10:00:01Zjunk",
        )) {
            assertNull(stamp(bad), bad)
        }
        assertNull(BillWire.stamp(JsonPrimitive(1_794_477_601)), "Only the server's text")
        // The order a row from the server takes against the one held.
        val held = obj("id" to "a", "parts" to 2, "updated_at" to "2026-11-12T10:00:01.000001+00:00")

        fun with(vararg pairs: Pair<String, Any?>) = JsonObject(held + obj(*pairs))
        assertEquals(BillWire.Order.NEWER, BillWire.order(held, null))
        assertEquals(BillWire.Order.NEWER, BillWire.order(with("updated_at" to "2026-11-12T10:00:01.000002+00:00"), held))
        assertEquals(BillWire.Order.OLDER, BillWire.order(with("updated_at" to "2026-11-12T10:00:01+00:00"), held))
        assertEquals(
            BillWire.Order.SAME,
            BillWire.order(with("updated_at" to "2026-11-12 10:00:01.000001+00"), held),
            "The same instant written another way, the same values",
        )
        assertEquals(BillWire.Order.TIED, BillWire.order(with("parts" to 3), held))
        assertEquals(BillWire.Order.UNORDERED, BillWire.order(with("updated_at" to null), held))
        assertEquals(BillWire.Order.UNORDERED, BillWire.order(held, obj("id" to "a")))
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
                val factory = RealtimeSocketFactory { _, _, _ -> RecordingRealtimeSocket() }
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

    /**
     * Port of iOS `SharedBillsTests.removeDeletedAccountDataIgnoresOtherScope`: another account's deletion (another user, a member
     * of these lists, the guest scope) leaves this account's outbox, cache, dismissed payments and availability exactly as they were,
     * files byte for byte; this account's own takes them all.
     */
    @Test
    fun `remove deleted account data ignores other scope`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val declined = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")
                device.bills.refresh(listOf(list))
                device.server.offline = true
                device.bills.setClaim(UNIT, bill.lines[0].id, assertNotNull(device.bills.myParticipantId(bill)), bill.id)
                device.bills.settle()
                device.bills.dismissDeclined(listOf(declined))
                val cache = File(device.cacheDirectory, "${lower(list)}.json")
                val dismissed = File(device.directory, BillDismissed.FILE_NAME)
                val files = listOf(device.outboxFile, cache, dismissed)
                val bytes = files.map { it.readBytes().toList() }
                val queued = device.bills.outbox.map { it.id }
                val available = device.bills.isAvailable.value
                assertTrue(queued.size == 1 && device.bills.billsNow(list).map { it.id } == listOf(bill.id))

                for (other in listOf(UUID.randomUUID().toString(), SAM, "guest")) {
                    device.bills.removeDeletedAccountData(other)
                    assertEquals(bytes, files.map { it.readBytes().toList() }, other)
                    assertEquals(queued, device.bills.outbox.map { it.id }, other)
                    assertEquals(setOf(declined), device.bills.dismissedDeclined.value, other)
                    assertEquals(listOf(bill.id), device.bills.billsNow(list).map { it.id }, other)
                    assertEquals(available, device.bills.isAvailable.value, other)
                }

                device.bills.removeDeletedAccountData(device.me)
                assertTrue(files.none { it.exists() }, files.filter { it.exists() }.toString())
                assertTrue(
                    device.bills.outbox.isEmpty() &&
                        device.bills.dismissedDeclined.value
                            .isEmpty() &&
                        device.bills.billsNow(list).isEmpty(),
                )
                assertNull(device.bills.isAvailable.value)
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

    /** JSON integers as iOS's `BillWire.int64` reads them: whole numbers or digits, never a boolean (ServicesSharedBills.swift:167-177). */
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

    // The M7 client review's findings and mutation survivors (iOS SharedBillsTests.swift:1192-1809, under the same names)

    /**
     * BillServer's closed-bill rule is bills_guard's (20261107160000_bills.sql:283-295), checked on the real guard on
     * PGlite: a closed bill changes only in a write that reopens it, and a delete of it changes nothing else.
     */
    @Test
    fun `the server stub refuses as the bills guard does`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID(), merchant = "Dishoom")
                device.bills.close(bill.id)
                device.bills.settle()

                suspend fun patch(vararg fields: Pair<String, Any?>): String {
                    val reply =
                        device.rest.billRequest(
                            "/rest/v1/bills?id=eq.${lower(bill.id)}",
                            "PATCH",
                            obj(*fields),
                            "return=representation",
                        )
                    return "${reply.status} ${BillWire.errorMessage(reply.body) ?: "${BillWire.parseRows(reply.body).size} rows"}"
                }
                val refused = "400 Reopen the bill to change it"
                val tombstone = "2026-11-12T10:00:00Z"
                assertEquals(refused, patch("merchant" to "Fixed"))
                assertEquals(refused, patch("status" to "closed", "merchant" to "Fixed"), "Closing a closed bill isn't a status change")
                assertEquals(
                    refused,
                    patch("deleted_at" to tombstone, "merchant" to "Fixed"),
                    "A delete of a closed bill changes nothing else",
                )
                assertEquals(refused, patch("status" to "closed", "merchant" to "Fixed", "deleted_at" to tombstone))
                assertEquals("200 1 rows", patch("merchant" to "Dishoom"), "An unchanged value isn't a change")
                assertEquals(
                    "200 1 rows",
                    patch("status" to "open", "merchant" to "Fixed"),
                    "A reopen in the same write: a reopen, then an edit",
                )
                assertEquals("200 1 rows", patch("status" to "closed"))
                assertEquals("200 1 rows", patch("deleted_at" to tombstone), "A closed bill's delete alone")
                assertEquals("200 0 rows", patch("status" to "open"), "A deleted bill matches no update (RLS)")
            } finally {
                device.remove()
            }
        }

    /**
     * M7 review S1: with the reopen not yet sent (launched offline), Reopen → Edit → Close were coalesced into
     * `{"status":"closed","merchant":…}`, which bills_guard refuses on a closed bill: the edit was lost.
     */
    @Test
    fun `an offline reopen, edit and close keeps the edit`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")
                device.bills.close(bill.id)
                device.bills.settle()
                device.bills.refresh(listOf(list)) // cached
                assertEquals("closed", device.server.row("bills", lower(bill.id))?.str("status"))

                // Launched again with no signal: the bill opens from the cache and the probe can't answer.
                device.server.offline = true
                device.restart()
                device.bills.open(list)
                device.bills.settle()
                device.bills.reopen(bill.id)
                device.bills.update(assertNotNull(device.bills.billNow(bill.id)).copy(merchant = "Dishoom Shoreditch"))
                device.bills.close(bill.id)
                assertEquals(
                    listOf(listOf("status"), listOf("merchant"), listOf("status")),
                    device.bills.outbox.map { it.objectBody.keys.sorted() },
                    "A status change goes alone, in its place",
                )

                device.server.offline = false
                device.server.clearLog()
                device.start()
                device.bills.settle()
                assertEquals(List(3) { "PATCH bills" }, summary(device.server.writes))
                val row = device.server.row("bills", lower(bill.id))
                assertEquals("Dishoom Shoreditch", row?.str("merchant"))
                assertEquals("closed", row?.str("status"))
                assertNull(
                    device.bills.lastError.value,
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals("Dishoom Shoreditch", device.bills.billNow(bill.id)?.merchant)
                assertEquals(false, device.bills.billNow(bill.id)?.isOpen)
            } finally {
                device.remove()
            }
        }

    /** M7 review S1: the delete merged in as well (`{status, tip, deleted_at}`), was refused, and the bill came back. */
    @Test
    fun `an offline reopen, edit, close and delete deletes the bill`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")
                device.bills.close(bill.id)
                device.bills.settle()
                device.bills.refresh(listOf(list))
                device.server.offline = true
                device.restart()
                device.bills.open(list)
                device.bills.settle()
                device.bills.reopen(bill.id)
                device.bills.update(assertNotNull(device.bills.billNow(bill.id)).copy(tip = BillMath.Extra(500, BillSplit.PRO_RATA)))
                device.bills.close(bill.id)
                device.bills.delete(bill.id)
                assertNull(device.bills.billNow(bill.id), "Gone at once")
                assertEquals(
                    listOf(listOf("status"), listOf("tip_minor", "tip_split"), listOf("status"), listOf("deleted_at")),
                    device.bills.outbox.map { it.objectBody.keys.sorted() },
                )

                device.server.offline = false
                device.start()
                device.bills.settle()
                val row = assertNotNull(device.server.row("bills", lower(bill.id)))
                assertNotNull(row.str("deleted_at"))
                assertEquals(500L, int(row["tip_minor"]))
                assertEquals("closed", row.str("status"))
                assertNull(device.bills.billNow(bill.id))
                assertNull(device.bills.lastError.value)
                device.bills.refresh(listOf(list))
                assertNull(device.bills.billNow(bill.id), "…and a pull doesn't bring it back")
            } finally {
                device.remove()
            }
        }

    /**
     * M7 review S2 (a): bill_participants_guard trims a returning place's claims in its user's own statement, so the trimmed
     * row says last_modified_by = me. The old echo rule ignored it, and the remap's pull (sent alongside the restore) read the
     * claim untrimmed: shown 3, server 1, the line over-claimed.
     */
    @Test
    fun `a returning place's trimmed claim shows without another pull`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.role = ShareRole.EDITOR
                val me = device.me
                val list = UUID.randomUUID()
                val bill = UUID.randomUUID()
                val peroni = UUID.randomUUID()
                val myPlace = UUID.randomUUID()
                val samPlace = UUID.randomUUID()
                val l = lower(list)
                val b = lower(bill)
                val server = device.server
                // Sam's bill. I had all 3 Peroni, was removed, and Sam took 2 while I was off it.
                server.put(
                    "bills",
                    obj(
                        "id" to b,
                        "list_id" to l,
                        "created_by" to SAM,
                        "status" to "open",
                        "currency" to "GBP",
                        "source" to "manual",
                        "mode" to "pay_at_table",
                    ),
                )
                server.put(
                    "bill_lines",
                    obj("id" to lower(peroni), "bill_id" to b, "name" to "Peroni", "quantity" to 3, "total_minor" to 1650, "position" to 0),
                )
                server.put(
                    "bill_participants",
                    obj("id" to lower(samPlace), "bill_id" to b, "user_id" to SAM, "kind" to "member", "name" to "Sam", "position" to 0),
                )
                server.put(
                    "bill_participants",
                    obj(
                        "id" to lower(myPlace),
                        "bill_id" to b,
                        "user_id" to me,
                        "kind" to "member",
                        "name" to "Me",
                        "position" to 1,
                        "deleted_at" to "2026-11-12T09:00:00Z",
                    ),
                )
                server.put(
                    "bill_claims",
                    obj(
                        "line_id" to lower(peroni),
                        "participant_id" to lower(myPlace),
                        "bill_id" to b,
                        "parts" to 3 * UNIT,
                    ),
                    by = me,
                )
                server.put(
                    "bill_claims",
                    obj(
                        "line_id" to lower(peroni),
                        "participant_id" to lower(samPlace),
                        "bill_id" to b,
                        "parts" to 2 * UNIT,
                    ),
                )
                // The restore's reply is slow: a pull sent alongside it reads my claim untrimmed.
                server.intercept = { request ->
                    if (request.method == "PATCH" && request.path == "/rest/v1/bill_participants") {
                        delay(80.milliseconds)
                        server.respond(request)
                    } else {
                        null
                    }
                }
                device.start()
                device.bills.refresh(listOf(list))
                assertNull(device.bills.billNow(bill)?.participant(myPlace))

                // Tapping a line re-joins: a new local place, 409 23505, remapped to my old place and restored.
                device.bills.addParticipant(BillPerson.Me, bill)
                device.bills.settle()
                val key = "${lower(peroni)}:${lower(myPlace)}"
                assertEquals(UNIT, int(server.row("bill_claims", key)?.get("parts")), "The server trimmed my claim to what's left")
                var shown = assertNotNull(device.bills.billNow(bill))
                assertNotNull(shown.participant(myPlace), "Restored")
                assertEquals(
                    UNIT,
                    shown.parts(myPlace, peroni),
                    "server: 1 unit; shown: ${shown.parts(myPlace, peroni).toDouble() / UNIT} units; problems: ${shown.problems}",
                )
                assertFalse(BillMath.Problem.Overclaimed(peroni) in shown.problems)
                // The trim's own realtime row (the restore's stamp, my id) arriving afterwards changes nothing.
                device.bills.apply(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.UPDATE,
                        "bill_claims",
                        assertNotNull(server.row("bill_claims", key)),
                        JsonObject(emptyMap()),
                    ),
                )
                shown = assertNotNull(device.bills.billNow(bill))
                assertEquals(UNIT, shown.parts(myPlace, peroni))
                assertNull(device.bills.lastError.value)
            } finally {
                device.remove()
            }
        }

    /**
     * M7 review S2 (b): a manager set my Peroni to 1 just before I set it to 2 (absolute, last writer wins: the server ends at
     * 2). My reply comes back first; the manager's event, then my own echo, arrive later. The old rule applied the manager's
     * (not mine) and dropped my echo: shown 1.
     */
    @Test
    fun `a late older write doesn't hide my newer claim`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val peroni = bill.lines[0].id
                val theirs = device.server.stamp() // the manager's write, just before mine
                device.bills.setClaim(2 * UNIT, peroni, mine, bill.id)
                device.bills.settle()
                val stored = assertNotNull(device.server.row("bill_claims", "${lower(peroni)}:${lower(mine)}"))
                assertEquals(2 * UNIT, int(stored["parts"]))
                device.bills.apply(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.UPDATE,
                        "bill_claims",
                        JsonObject(stored + obj("parts" to UNIT, "last_modified_by" to SAM, "updated_at" to theirs)),
                        JsonObject(emptyMap()),
                    ),
                )
                assertEquals(2 * UNIT, device.bills.billNow(bill.id)?.parts(mine, peroni), "An older event never overwrites a newer write")
                device.bills.apply(
                    RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bill_claims", stored, JsonObject(emptyMap())),
                )
                val shown = device.bills.billNow(bill.id)?.parts(mine, peroni) ?: 0L
                assertEquals(2 * UNIT, shown, "server 2; shown ${shown.toDouble() / UNIT}")
            } finally {
                device.remove()
            }
        }

    /** A pull replaces a list's rows; a write accepted while it ran is replayed over it (by the stamp), not lost. */
    @Test
    fun `a write accepted during a pull stays shown`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val mine = assertNotNull(device.bills.myParticipantId(bill))
                val peroni = bill.lines[0].id
                val server = device.server
                var read = false
                server.intercept = { request ->
                    if (request.method == "GET" && request.path == "/rest/v1/bill_claims" && request.query.startsWith("list_id=")) {
                        val answer = server.respond(request) // read before the claim lands, answered after it's accepted
                        read = true
                        delay(80.milliseconds)
                        answer
                    } else {
                        null
                    }
                }
                val pull = async { device.bills.refresh(listOf(list)) }
                repeat(2_000) { if (!read) yield() }
                assertTrue(read)
                device.bills.setClaim(UNIT, peroni, mine, bill.id)
                device.bills.settle()
                pull.await()
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(UNIT, int(server.row("bill_claims", "${lower(peroni)}:${lower(mine)}")?.get("parts")))
                assertEquals(UNIT, device.bills.billNow(bill.id)?.parts(mine, peroni), "The accepted claim outlived the older pull")
            } finally {
                device.remove()
            }
        }

    /**
     * An insert's retry after a lost reply: the group that had landed is ignored as duplicates and not returned; its rows
     * stay shown (as the op wrote them) beside the rows the reply returned.
     */
    @Test
    fun `an insert's ignored rows stay shown`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val server = device.server
                var lost = false
                server.intercept = { request ->
                    if (!lost && request.method == "POST" && request.path == "/rest/v1/bill_participants") {
                        lost = true // the members' group lands; its reply is lost
                        server.respond(request)
                        throw IOException("The network connection was lost.")
                    }
                    null
                }
                val bill = device.createBill(UUID.randomUUID())
                assertTrue(lost)
                assertEquals(2, server.rows("bill_participants").size)
                device.bills.flush()
                device.bills.settle()
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(3, server.rows("bill_participants").size)
                assertNull(device.bills.lastError.value)
                val shown = assertNotNull(device.bills.billNow(bill.id))
                assertEquals(
                    listOf(
                        BillSnapshot.Participant.Kind.Member(device.me),
                        BillSnapshot.Participant.Kind.Member(SAM),
                        BillSnapshot.Participant.Kind.Guest,
                    ),
                    shown.participants.map { it.kind },
                )
                assertNotNull(device.bills.myParticipantId(shown))
            } finally {
                device.remove()
            }
        }

    /** M7 review N1: the claim guard's 23514 "The line was removed" read "Someone already claimed the rest of Dal.". */
    @Test
    fun `a claim on a removed line says the line was removed`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val peroni = bill.lines[0]
                val dal = bill.lines[1]
                val removed = obj("deleted_at" to "2026-11-12T10:00:00Z")
                // A manager removed the Dal; this device hasn't heard.
                device.server.put("bill_lines", JsonObject(assertNotNull(device.server.row("bill_lines", lower(dal.id))) + removed))
                device.bills.setClaim(UNIT, dal.id, me, bill.id)
                device.bills.settle()
                assertEquals(
                    "Dal was removed from the bill.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.billNow(bill.id)?.line(dal.id), "Dropped, and pulled: the line is gone")

                // A refusal without the guard's message: the pull shows the line gone, so it's told the same way.
                device.server.put("bill_lines", JsonObject(assertNotNull(device.server.row("bill_lines", lower(peroni.id))) + removed))
                device.server.intercept = { request ->
                    if (request.method == "POST" && request.path == "/rest/v1/bill_claims") stubReply(400, obj("code" to "23514")) else null
                }
                device.bills.setClaim(UNIT, peroni.id, me, bill.id)
                device.bills.settle()
                assertEquals(
                    "Peroni was removed from the bill.",
                    device.bills.lastError.value
                        ?.message,
                )
            } finally {
                device.remove()
            }
        }

    /** M7 review N2: bill_lines_guard's 23514 "More of this line is claimed than its quantity" read "You can't change this bill.". */
    @Test
    fun `a quantity cut below the claims says unclaim first`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val sam = bill.participants.first { it.userId == SAM }.id
                val peroni = bill.lines[0]
                // Sam took all three; this device hasn't heard.
                device.server.put(
                    "bill_claims",
                    obj("line_id" to lower(peroni.id), "participant_id" to lower(sam), "bill_id" to lower(bill.id), "parts" to 3 * UNIT),
                )
                device.bills.updateLine(peroni.copy(quantity = 2, totalMinor = 1100), bill.id)
                device.bills.settle()
                assertEquals(
                    "Unclaim some of Peroni first.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertEquals(3L, int(device.server.row("bill_lines", lower(peroni.id))?.get("quantity")))
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(
                    3L,
                    device.bills
                        .billNow(bill.id)
                        ?.line(peroni.id)
                        ?.quantity,
                    "Pulled again",
                )
            } finally {
                device.remove()
            }
        }

    /** M7 review N5: the refusal's message was set after its awaited pull without asking whether the account changed. */
    @Test
    fun `a refusal after an account switch is not shown`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val sam = bill.participants.first { it.userId == SAM }.id
                val dal = bill.lines[1].id
                device.server.put(
                    "bill_claims",
                    obj("line_id" to lower(dal), "participant_id" to lower(sam), "bill_id" to lower(bill.id), "parts" to UNIT),
                )
                var switched = false
                device.server.intercept = { request ->
                    // The refusal's pull is under way when the account changes.
                    if (!switched && request.method == "GET" && request.path == "/rest/v1/bills" && request.query.startsWith("list_id=")) {
                        switched = true
                        device.auth.startNewAccountGenerationForTesting()
                    }
                    null
                }
                device.bills.setClaim(UNIT, dal, me, bill.id)
                device.bills.settle()
                assertTrue(switched)
                assertTrue(device.bills.outbox.isEmpty(), "Refused and dropped")
                assertNull(
                    device.bills.lastError.value,
                    "The old account's refusal never reaches the next one: ${device.bills.lastError.value?.message}",
                )
            } finally {
                device.remove()
            }
        }

    /** Mutation M9: a send's reply under a lease that's gone is neither applied nor retried. */
    @Test
    fun `a reply after an account switch is dropped`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                device.clock.retries = true
                var switched = false
                device.server.intercept = { request ->
                    if (!switched && request.method == "POST" && request.path == "/rest/v1/bill_claims") {
                        switched = true
                        device.auth.startNewAccountGenerationForTesting() // the claim lands; its reply comes back to the next account
                    }
                    null
                }
                device.server.clearLog()
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                repeat(50) { yield() }
                device.bills.settle()
                assertTrue(switched)
                assertEquals(listOf("POST bill_claims"), summary(device.server.writes), "Not sent again for the next account")
                assertTrue(device.clock.delays.isEmpty(), "No backoff either: the run stops")
                assertEquals(1, device.bills.outbox.size)
                assertNull(device.bills.lastError.value)
            } finally {
                device.remove()
            }
        }

    /** Mutation M1: a refused bill insert takes its people, lines, payer and announcement with it. */
    @Test
    fun `a refused bill insert drops its ops`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                device.server.intercept = { request ->
                    if (request.method == "POST" && request.path == "/rest/v1/bills") {
                        stubReply(
                            403,
                            obj("code" to "42501", "message" to "new row violates row-level security policy for table \"bills\""),
                        )
                    } else {
                        null
                    }
                }
                val bill = device.createBill(UUID.randomUUID())
                assertEquals(listOf("POST bills"), summary(device.server.writes), "Nothing else of the bill was sent")
                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.billNow(bill.id))
                assertTrue(device.server.rows("bill_participants").isEmpty() && device.server.rows("bill_lines").isEmpty())
                assertEquals(
                    "You can't change this bill.",
                    device.bills.lastError.value
                        ?.message,
                )
            } finally {
                device.remove()
            }
        }

    /** Mutation M2: a claim after a change to its line goes after that change, not in the earlier claim's place. */
    @Test
    fun `a claim moves past a change to its line`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val peroni = bill.lines[0]
                device.server.offline = true
                device.bills.setClaim(3 * UNIT, peroni.id, me, bill.id)
                device.bills.updateLine(peroni.copy(quantity = 4, totalMinor = 2200), bill.id)
                device.bills.setClaim(4 * UNIT, peroni.id, me, bill.id) // needs the fourth
                assertEquals(
                    listOf("patch bill_lines", "claim bill_claims"),
                    device.bills.outbox.map { "${it.kind.raw} ${it.table}" },
                    "The claim moved past its line's change; the earlier tap's op went",
                )
                assertEquals(
                    4 * UNIT,
                    int(
                        device.bills.outbox
                            .last()
                            .objectBody["parts"],
                    ),
                )

                device.server.offline = false
                device.server.clearLog()
                device.bills.flush()
                device.bills.settle()
                assertEquals(listOf("PATCH bill_lines", "POST bill_claims"), summary(device.server.writes))
                assertEquals(4 * UNIT, int(device.server.row("bill_claims", "${lower(peroni.id)}:${lower(me)}")?.get("parts")))
                assertNull(device.bills.lastError.value)
                assertTrue(device.bills.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    /**
     * Mutation M3: an insert that was sent may have landed (its reply lost); its retry is ignored as a duplicate, so an edit
     * merged into it would be lost. A later edit goes after it, as a PATCH.
     */
    @Test
    fun `a sent op is never merged into`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val bill = device.createBill(UUID.randomUUID())
                val server = device.server
                var lost = false
                server.intercept = { request ->
                    if (!lost && request.method == "POST" && request.path == "/rest/v1/bill_lines") {
                        lost = true
                        server.respond(request)
                        throw IOException("The network connection was lost.")
                    }
                    null
                }
                val naan = device.bills.addLine(BillDraft.Line(name = "Naan", totalMinor = 300), bill.id)
                device.bills.settle()
                assertTrue(lost)
                assertEquals("Naan", server.row("bill_lines", lower(naan))?.str("name"), "It landed")
                assertEquals(listOf(1), device.bills.outbox.map { it.attempts })
                val line = assertNotNull(device.bills.billNow(bill.id)?.line(naan))
                device.bills.updateLine(line.copy(name = "Garlic Naan"), bill.id)
                assertEquals(listOf(BillOp.Kind.INSERT_MANY, BillOp.Kind.PATCH), device.bills.outbox.map { it.kind })
                device.bills.flush()
                device.bills.settle()
                assertEquals("Garlic Naan", server.row("bill_lines", lower(naan))?.str("name"))
                assertTrue(device.bills.outbox.isEmpty())
                assertEquals(
                    "Garlic Naan",
                    device.bills
                        .billNow(bill.id)
                        ?.line(naan)
                        ?.name,
                )
            } finally {
                device.remove()
            }
        }

    /** Mutation M5: the member who paid manages the bill in any role, a viewer included (design §1.1), while on the list. */
    @Test
    fun `a member payer manages the bill`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.role = ShareRole.VIEWER
                val list = UUID.randomUUID()
                val bill = UUID.randomUUID()
                val myPlace = UUID.randomUUID()
                val samPlace = UUID.randomUUID()
                val line = UUID.randomUUID()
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
                        "mode" to "one_paid",
                        "payer_participant_id" to lower(myPlace),
                    ),
                )
                device.server.put(
                    "bill_lines",
                    obj(
                        "id" to lower(line),
                        "bill_id" to b,
                        "name" to "Naan",
                        "quantity" to 1,
                        "total_minor" to 300,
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
                device.server.put("bill_participants", obj("id" to lower(samPlace), "bill_id" to b, "user_id" to SAM, "kind" to "member"))
                device.start()
                device.bills.refresh(listOf(list))
                val shown = assertNotNull(device.bills.billNow(bill))
                assertTrue(device.bills.canManage(shown) && device.bills.canClaim(samPlace, shown), "A viewer whose place paid manages it")
                assertFalse(device.bills.canCreate(list), "A viewer never creates")
                device.bills.setClaim(UNIT, line, samPlace, bill)
                device.bills.close(bill)
                device.bills.settle()
                assertEquals(UNIT, int(device.server.row("bill_claims", "${lower(line)}:${lower(samPlace)}")?.get("parts")))
                assertEquals("closed", device.server.row("bills", b)?.str("status"))
                assertNull(device.bills.lastError.value)
                device.role = ShareRole.REVOKED
                val closed = assertNotNull(device.bills.billNow(bill))
                assertFalse(device.bills.canManage(closed) || device.bills.canClaim(myPlace, closed), "Off the list: nothing")
            } finally {
                device.remove()
            }
        }

    /** Mutation M10: joining a bill my removed place is still on brings that place back (`deleted_at: null`); a claim follows it. */
    @Test
    fun `a removed place is restored`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.role = ShareRole.EDITOR
                val list = UUID.randomUUID()
                val bill = UUID.randomUUID()
                val line = UUID.randomUUID()
                val myPlace = UUID.randomUUID()
                val samPlace = UUID.randomUUID()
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
                    "bill_lines",
                    obj(
                        "id" to lower(line),
                        "bill_id" to b,
                        "name" to "Naan",
                        "quantity" to 2,
                        "total_minor" to 600,
                    ),
                )
                device.server.put("bill_participants", obj("id" to lower(samPlace), "bill_id" to b, "user_id" to SAM, "kind" to "member"))
                device.server.put(
                    "bill_participants",
                    obj(
                        "id" to lower(myPlace),
                        "bill_id" to b,
                        "user_id" to device.me,
                        "kind" to "member",
                        "deleted_at" to "2026-11-12T09:00:00Z",
                    ),
                )
                device.start()
                device.bills.refresh(listOf(list))
                val place = device.bills.addParticipant(BillPerson.Me, bill)
                assertTrue(place != myPlace, "A new local place: this device doesn't know the removed one")
                device.bills.setClaim(UNIT, line, place, bill)
                device.bills.settle()
                assertEquals(JsonNull, device.server.row("bill_participants", lower(myPlace))?.get("deleted_at"), "My place came back")
                assertEquals(
                    UNIT,
                    int(device.server.row("bill_claims", "${lower(line)}:${lower(myPlace)}")?.get("parts")),
                    "…and the claim went to it",
                )
                val shown = assertNotNull(device.bills.billNow(bill))
                assertEquals(listOf(myPlace), shown.participants.filter { it.userId == device.me }.map { it.id })
                assertEquals(UNIT, shown.parts(myPlace, line))
                assertTrue(device.bills.outbox.isEmpty())
                assertNull(device.bills.lastError.value)
            } finally {
                device.remove()
            }
        }

    /** Mutation M11: a cache file written for another account isn't shown. */
    @Test
    fun `another account's cache is never read`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list, merchant = "Dishoom")
                device.bills.refresh(listOf(list))
                val cache = File(device.cacheDirectory, "${lower(list)}.json")
                val json = Json.parseToJsonElement(cache.readText()) as JsonObject
                cache.writeText(JsonObject(json + ("scope" to JsonPrimitive("someone-else"))).toString())
                device.server.offline = true
                device.restart()
                device.bills.open(list)
                device.bills.settle()
                assertTrue(device.bills.billsNow(list).isEmpty(), "Another account's cache is never shown")
                // Control: the same file in this account's scope opens.
                cache.writeText(JsonObject(json + ("scope" to JsonPrimitive(device.me))).toString())
                device.restart()
                device.bills.open(list)
                device.bills.settle()
                assertEquals(listOf(bill.id), device.bills.billsNow(list).map { it.id })
            } finally {
                device.remove()
            }
        }

    /** Mutation M12: once the probe says the server has no bills, a known (cached) bill takes no change. */
    @Test
    fun `a server without bills refuses changes`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                device.bills.refresh(listOf(list))
                device.server.hasBills = false
                device.restart()
                device.bills.probeIfNeeded()
                assertEquals(false, device.bills.isAvailable.value)
                device.bills.open(list)
                device.bills.settle()
                val cached = assertNotNull(device.bills.billNow(bill.id), "Still shown from the cache")
                val me = assertNotNull(device.bills.myParticipantId(cached))
                assertFailsWith<BillStoreError.Unavailable> { device.bills.setClaim(UNIT, cached.lines[0].id, me, bill.id) }
                assertFailsWith<BillStoreError.Unavailable> { device.bills.update(cached.copy(merchant = "Later")) }
                assertFailsWith<BillStoreError.Unavailable> { device.bills.close(bill.id) }
                assertFailsWith<BillStoreError.Unavailable> { device.bills.delete(bill.id) }
                assertTrue(device.bills.outbox.isEmpty())
            } finally {
                device.remove()
            }
        }

    /** M7 review N8: an account transition forgot the list a notification asked to open, not its bill. */
    @Test
    fun `sign out forgets the bill to open`() =
        runTest {
            val settings = InMemoryAppSettings()
            settings.set(AppSetting.OPEN_LIST_ID, UUID.randomUUID().toString())
            settings.set(AppSetting.OPEN_BILL_ID, UUID.randomUUID().toString())
            SharedListAccountTransitions.forgetOpenRequests(settings)
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            assertEquals("", settings[AppSetting.OPEN_BILL_ID])
        }

    /** M7 review N8: a list the user was removed from kept its bills in memory and in the cache until sign-out. */
    @Test
    fun `a list I'm removed from drops its bills`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val store = InMemoryStore()
                val list = sharedList(device, ShareRole.EDITOR).also { store.saveList(it) }
                device.role = ShareRole.EDITOR
                val bill = device.createBill(list.id)
                val other = UUID.randomUUID()
                val kept = device.createBill(other)
                device.bills.refresh(listOf(list.id, other))
                device.server.failsWrites = true
                for (each in listOf(bill, kept)) {
                    device.bills.setClaim(UNIT, each.lines[0].id, assertNotNull(device.bills.myParticipantId(each)), each.id)
                }
                device.bills.settle()
                val cache = File(device.cacheDirectory, "${lower(list.id)}.json")
                assertTrue(cache.isFile)
                assertEquals(2, device.bills.outbox.size)

                // The engine learns I'm off the list: its row is gone for me.
                val engine =
                    SharedListSyncEngine(
                        device.auth,
                        FakeBackend(),
                        store,
                        InMemoryPreferenceStore(),
                        backgroundScope,
                        bills = device.bills,
                    )
                engine.configure()
                runCurrent()
                device.bills.settle()
                assertEquals(ShareRole.REVOKED, store.list(list.id, device.me)?.shareRole)
                assertTrue(device.bills.billsNow(list.id).isEmpty())
                assertFalse(cache.exists())
                assertEquals(listOf(other), device.bills.outbox.map { it.listId }, "Only the other list's claim still waits")
                assertEquals(listOf(kept.id), device.bills.billsNow(other).map { it.id })
            } finally {
                device.remove()
            }
        }

    /** M7 review N8: what a send or a pull under way brings back for a list the user is no longer on is dropped. */
    @Test
    fun `a list forgotten mid-request stays forgotten`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                device.bills.refresh(listOf(list))
                val me = assertNotNull(device.bills.myParticipantId(bill))
                val cache = File(device.cacheDirectory, "${lower(list)}.json")
                val bills = device.bills
                // A claim refused as the list is forgotten: no message, no pull.
                device.server.intercept = { request ->
                    if (request.method == "POST" && request.path == "/rest/v1/bill_claims") {
                        bills.forget(listOf(list))
                        stubReply(400, obj("code" to "23514", "message" to "Someone already claimed the rest of this line"))
                    } else {
                        null
                    }
                }
                device.server.clearLog()
                device.bills.setClaim(UNIT, bill.lines[0].id, me, bill.id)
                device.bills.settle()
                assertNull(device.bills.lastError.value)
                assertTrue(device.bills.outbox.isEmpty() && device.bills.billsNow(list).isEmpty())
                assertTrue(device.server.log.none { it.method == "GET" }, "No pull for a list that's gone")
                // A pull under way as the list is forgotten doesn't bring it back.
                device.server.intercept = { request ->
                    if (request.method == "GET" &&
                        request.path == "/rest/v1/bills" &&
                        request.query.startsWith("list_id=")
                    ) {
                        bills.forget(listOf(list))
                    }
                    null
                }
                device.bills.refresh(listOf(list))
                assertTrue(device.bills.billsNow(list).isEmpty())
                assertFalse(cache.exists())
            } finally {
                device.remove()
            }
        }

    /** M7 review N9: the list's screen asks for its bills ([SharedBills.open]) while the engine pulls them as the channel opens. */
    @Test
    fun `opening a shared list pulls its bills once`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val store = InMemoryStore()
                val list = sharedList(device, ShareRole.OWNER).also { store.saveList(it) }
                val backend = FakeBackend().apply { members = listOf(ListShareMember("m-me", "list", device.me, "owner")) }
                backend.remoteLists[list.id] =
                    RemoteList(
                        list.id.toString(),
                        device.me,
                        "Dinner",
                        "🍽️",
                        "general",
                        "#FF9500",
                        updatedAt = "2026-11-12T10:00:00+00:00",
                    )
                val realtime =
                    RealtimeClient(
                        backgroundScope,
                        RealtimeSocketFactory {
                            _,
                            _,
                            _,
                            ->
                            RecordingRealtimeSocket()
                        },
                        "https://example.invalid",
                        "anon",
                    ) { "token" }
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

                fun pulls() =
                    device.server.log.count { it.method == "GET" && it.path == "/rest/v1/bills" && it.query.startsWith("list_id=") }

                suspend fun settled() {
                    advanceTimeBy(1_000)
                    runCurrent()
                    device.bills.settle()
                }
                device.server.clearLog()
                engine.subscribe(list)
                device.bills.open(list.id)
                settled()
                assertEquals(1, pulls(), "The engine's pull went first; the screen's open asked for none: ${summary(device.server.log)}")
                engine.unsubscribe(list.id)

                // The channel's reconcile is slow (the network): the screen's pull goes first, and the engine's catch-up skips it.
                backend.listReadDelay = 100.milliseconds
                device.server.clearLog()
                engine.subscribe(list)
                device.bills.open(list.id)
                settled()
                assertEquals(
                    1,
                    pulls(),
                    "The screen's pull went first; the engine's catch-up asked for none: ${summary(device.server.log)}",
                )
                backend.listReadDelay = Duration.ZERO

                // A bill screen opened later asks afresh.
                device.server.clearLog()
                device.bills.open(list.id)
                settled()
                assertEquals(1, pulls())
                engine.unsubscribe(list.id)
            } finally {
                device.remove()
            }
        }

    /**
     * Seams review S4: a stop the owner moved out of the trip, or deleted, goes at a member's next tree pull, and its bills go with
     * it, from memory, the cache file and the outbox (other people's names, claims and guests for a list the member is no longer
     * on). A pull of its bills under way as it goes brings nothing back. The trip's own bills stay.
     */
    @Test
    fun `a stop removed from the tree forgets its bills`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val store = InMemoryStore()
                val (root, stop) = sharedTrip(device, ShareRole.EDITOR)
                store.saveList(root)
                store.saveList(stop)
                device.role = ShareRole.EDITOR
                val kept = device.createBill(root.id)
                val bill = device.createBill(stop.id)
                device.bills.refresh(listOf(root.id, stop.id))
                device.server.failsWrites = true
                for (each in listOf(bill, kept)) {
                    device.bills.setClaim(UNIT, each.lines[0].id, assertNotNull(device.bills.myParticipantId(each)), each.id)
                }
                device.bills.settle()
                val cache = File(device.cacheDirectory, "${lower(stop.id)}.json")
                assertTrue(cache.isFile)
                assertEquals(
                    setOf(stop.id, root.id),
                    device.bills.outbox
                        .map { it.listId }
                        .toSet(),
                )

                // The owner moved the stop out: the server's tree no longer has it.
                val backend = FakeBackend().apply { members = listOf(ListShareMember("m-me", "list", device.me, "editor")) }
                backend.remoteLists[root.id] = treeRow(root.id, null, null, name = "Italy")
                val engine =
                    SharedListSyncEngine(device.auth, backend, store, InMemoryPreferenceStore(), backgroundScope, bills = device.bills)
                backend.offline = true
                engine.configure()
                runCurrent()
                backend.offline = false
                device.server.failsWrites = false
                // The tree pull lands while a pull of the stop's bills is under way.
                device.server.intercept = { sent ->
                    if (sent.method == "GET" && sent.path == "/rest/v1/bills" && lower(stop.id) in sent.query) {
                        device.server.intercept = null
                        engine.reconcileUnit(root.id)
                    }
                    null
                }
                device.bills.refresh(listOf(stop.id))
                device.bills.settle()

                assertNull(store.lists[stop.id], "The tree pull removed the stop")
                assertTrue(device.bills.billsNow(stop.id).isEmpty())
                assertFalse(cache.exists())
                assertEquals(listOf(root.id), device.bills.outbox.map { it.listId }, "The stop's queued claim went with it")
                assertEquals(listOf(kept.id), device.bills.billsNow(root.id).map { it.id }, "The trip's stay")
            } finally {
                device.remove()
            }
        }

    /**
     * Seams review S4: the owner's Stop Sharing gives every list of the trip new ids, so the old ids' bills go from memory, the
     * cache and the outbox: a queued claim no longer lands on the unshared rows.
     */
    @Test
    fun `stop sharing a trip forgets its bills`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val store = InMemoryStore()
                val (root, rome) = sharedTrip(device, ShareRole.OWNER)
                listOf(root, rome).forEach { store.saveList(it) }
                device.role = ShareRole.OWNER
                val rootBill = device.createBill(root.id)
                device.createBill(rome.id)
                device.bills.refresh(listOf(root.id, rome.id))
                device.server.failsWrites = true
                device.bills.setClaim(UNIT, rootBill.lines[0].id, assertNotNull(device.bills.myParticipantId(rootBill)), rootBill.id)
                device.bills.settle()

                fun cache(id: UUID) = File(device.cacheDirectory, "${lower(id)}.json")
                assertTrue(listOf(root, rome).all { cache(it.id).isFile } && device.bills.outbox.size == 1)
                val backend = FakeBackend()
                val engine =
                    SharedListSyncEngine(device.auth, backend, store, InMemoryPreferenceStore(), backgroundScope, bills = device.bills)
                backend.offline = true
                engine.configure()
                runCurrent()
                backend.offline = false

                val renamed = engine.stopSharing(root.id)
                runCurrent()
                assertTrue(renamed != root.id && store.lists[renamed]?.isSharedRemotely == false, "A personal copy under a new id")
                for (list in listOf(root, rome)) {
                    assertTrue(device.bills.billsNow(list.id).isEmpty() && !cache(list.id).exists(), list.name)
                }
                assertTrue(device.bills.outbox.isEmpty(), "A queued claim no longer lands on the unshared rows")
            } finally {
                device.remove()
            }
        }

    /**
     * Seams review S4: the owner's other ways of abandoning a stop's id forget its bills too: deleting it, and moving it out of
     * the trip (a stop without bills: one with bills stays in its trip).
     */
    @Test
    fun `a stop deleted or moved out forgets its bills`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val store = InMemoryStore()
                val (root, rome) = sharedTrip(device, ShareRole.OWNER)
                val naples = sharedStop("Naples", root, order = 1)
                listOf(root, rome, naples).forEach { store.saveList(it) }
                device.role = ShareRole.OWNER
                val kept = device.createBill(root.id)
                device.createBill(rome.id)
                device.bills.refresh(listOf(root.id, rome.id, naples.id))

                fun cache(id: UUID) = File(device.cacheDirectory, "${lower(id)}.json")
                assertTrue(listOf(root, rome, naples).all { cache(it.id).isFile })
                val backend = FakeBackend()
                val engine =
                    SharedListSyncEngine(device.auth, backend, store, InMemoryPreferenceStore(), backgroundScope, bills = device.bills)
                backend.offline = true
                engine.configure()
                runCurrent()
                backend.offline = false

                engine.deleteStop(rome.id)
                runCurrent()
                assertTrue(device.bills.billsNow(rome.id).isEmpty())
                assertFalse(cache(rome.id).exists())

                engine.moveStopOutOfSharedTrip(naples.id)
                runCurrent()
                assertNull(store.lists[naples.id])
                assertFalse(cache(naples.id).exists())
                assertEquals(listOf(kept.id), device.bills.billsNow(root.id).map { it.id }, "The trip's stay")
                assertTrue(cache(root.id).isFile)
            } finally {
                device.remove()
            }
        }

    /**
     * Seams review S3: a stop that holds bills stays in its trip, so its bills never reach another trip's people or leave its
     * own trip's. Move Out of Trip says so at once when this device holds some of its bills, and when the server refuses it
     * (`23514 clearlist_tree:`, hint `has_bills`, migration 20261107160100); either way nothing changes here.
     */
    @Test
    fun `a stop with bills can't move out of its trip`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val store = InMemoryStore()
                val (root, rome) = sharedTrip(device, ShareRole.OWNER)
                val naples = sharedStop("Naples", root, order = 1)
                listOf(root, rome, naples).forEach { store.saveList(it) }
                device.role = ShareRole.OWNER
                device.createBill(rome.id)
                device.bills.refresh(listOf(root.id, rome.id, naples.id))
                val backend = FakeBackend()
                val engine =
                    SharedListSyncEngine(device.auth, backend, store, InMemoryPreferenceStore(), backgroundScope, bills = device.bills)
                backend.offline = true
                engine.configure()
                runCurrent()
                backend.offline = false

                val held = assertFailsWith<SharedListError.StopHasBills> { engine.moveStopOutOfSharedTrip(rome.id) }
                assertEquals("This stop has bills, so it can't move out of the trip.", held.message)
                assertTrue(backend.metadataPatches.isEmpty(), "Refused before asking the server")

                // The server knows of bills this device hasn't seen.
                backend.metadataFailure =
                    SupabaseError.http(
                        400,
                        """{"code":"23514","message":"clearlist_tree: a list with bills can't change trips","hint":"has_bills"}""",
                    )
                assertFailsWith<SharedListError.StopHasBills> { engine.moveStopOutOfSharedTrip(naples.id) }
                runCurrent()
                for (stop in listOf(rome, naples)) {
                    val kept = assertNotNull(store.lists[stop.id], "${stop.name} keeps its id")
                    assertEquals(listOf(root.id, root.id, true), listOf(kept.parentListId, kept.rootListId, kept.isSharedRemotely))
                }
                assertEquals(1, device.bills.billsNow(rome.id).size)
                assertTrue(File(device.cacheDirectory, "${lower(naples.id)}.json").isFile)
                // Any other tree refusal stays itself.
                backend.metadataFailure =
                    SupabaseError.http(
                        400,
                        """{"code":"23514","message":"clearlist_tree: a stop can't have children moved","hint":"has_children"}""",
                    )
                assertFailsWith<SupabaseError.TreeRefused> { engine.moveStopOutOfSharedTrip(naples.id) }
            } finally {
                device.remove()
            }
        }

    // Harness

    /** A shared trip with one stop, Rome, as the engine's store holds them (filed under the trip, its sharing). */
    private fun sharedTrip(
        device: BillDevice,
        role: ShareRole,
    ): Pair<ClearList, ClearList> {
        val root = sharedList(device, role).copy(name = "Italy", layout = TripLayout.ITINERARY)
        return root to sharedStop("Rome", root)
    }

    private fun sharedStop(
        name: String,
        root: ClearList,
        order: Int = 0,
    ): ClearList =
        TripTreeEdits.inheritSharing(
            ClearList(
                name = name,
                layout = TripLayout.ITINERARY,
                parentListId = root.id,
                rootListId = root.id,
                sortOrderInParent = order,
            ).filedUnderTrip(),
            root,
        )

    /** A shared list on the device for an engine test: its copy, as the engine's store holds it (iOS `sharedList`, :415-428). */
    private fun sharedList(
        device: BillDevice,
        role: ShareRole,
    ) = ClearList(
        name = "Dinner",
        isSharedRemotely = true,
        sharedAccountScope = device.me,
        shareRole = role,
        shareOwnerId = if (role == ShareRole.OWNER) device.me else SAM,
    )

    /** The test's clock and sleep: a sleep records its seconds and moves the clock; it says go on only while [retries]. */
    internal class BillClock {
        var now: Instant = Instant.ofEpochSecond(1_794_480_000) // 2026-11-12
        val delays = mutableListOf<Double>()
        var retries = false
    }

    /** One device: a signed-in [AuthClient] over the server, and a [SharedBills] on temporary files. */
    internal class BillDevice(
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
        val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
        val rpc = SupabaseRpc(config, auth, rest)
        val clock = BillClock()

        /** The phone's zone now: a test changes it between calls, as travelling does. */
        var zone: java.time.ZoneId = ZoneOffset.UTC

        /** The device's role on every list, as its copies say and as the server's M8 policies read it. */
        var role: ShareRole? = ShareRole.OWNER
            set(value) {
                field = value
                server.role = value?.name?.lowercase() ?: "revoked"
            }
        val outboxFile = File(directory, BillOutbox.FILE_NAME)
        val cacheDirectory = File(directory, "cache")
        var bills: SharedBills = makeBills()
            private set

        val me: String get() = server.userId

        /** A fresh store on the same files: the app launched again. */
        fun makeBills(
            sleep: suspend (Duration) -> Boolean = { wait: Duration ->
                clock.delays += wait.toDouble(DurationUnit.SECONDS)
                clock.now = clock.now.plus(wait.toJavaDuration())
                clock.retries
            },
        ): SharedBills =
            SharedBills(
                auth,
                rest,
                rpc,
                test.backgroundScope,
                BillOutbox(outboxFile),
                BillCache(cacheDirectory),
                sleep = sleep,
                now = { clock.now },
                deviceZone = { zone },
            ).also { it.listRole = { role } }

        fun restart() {
            // The app was killed: nothing of the old store goes on running (its queued flushes would send the outbox twice).
            bills.suspend()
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
     * SharedBillsTests.swift:23-371): the five bill tables with the server's stamps, the guards that matter to the client,
     * as 20261107160000_bills.sql has them (a line's capacity and a removed line for claims; a closed bill changes only in a
     * write that reopens it, and a delete of one changes nothing else; a closed or deleted bill's rows match no update; a
     * quantity below its claims; one place per member; a payer on the bill; a returning place's claims trimmed to what's
     * left), `return=representation`, and scripted list-notify replies.
     */
    internal class BillServer(
        val userId: String,
    ) : HttpTransport {
        data class Sent(
            val method: String,
            val path: String,
            val query: String,
            val prefer: String?,
            val body: JsonElement?,
            val timeout: Duration,
            val authorization: String? = null,
        )

        /** The probe's answer: true has the tables, false is a server without the migration, null is a 503. */
        var hasBills: Boolean? = true
        var offline = false

        /** Writes fail with 503 (reads still work). */
        var failsWrites = false

        /** list-notify's replies, in order; then 200 `{sent: 1}`. */
        val notifyReplies = ArrayDeque<Pair<Int, JsonObject>>()

        /**
         * Answers a request before the server does (null: the server answers, [respond]): a test's own refusal, a reply that's
         * lost after the write landed (it throws), an account switch mid-request, a slow reply.
         */
        var intercept: (suspend (Sent) -> HttpResponse?)? = null

        // M8 (SharedBillsBalancesTest answers for 20261107170000; iOS BillServer's M8 fields).

        /**
         * The balances probe's answer: true has `20261107170000` (its settlement guard and update policy, the templates, the RPCs,
         * the payment handles), false is a server without it (M7's tests run on one), null a 503.
         */
        var hasBalances: Boolean? = false

        // M9d (SharedBillsExtrasTest; iOS BillServer.hasExtras).

        /**
         * The extras probe's answer: true has `20261107200000_bill_extras` (`bills.receipt_id` and its one-live-split index and pin,
         * `bill_claims.had_none` and its trigger), false is a server without it (M7's and M8's tests run on one: 42703 to the probe,
         * PGRST204 to a body naming the columns), null a 503.
         */
        var hasExtras: Boolean? = false

        /** The caller's role on every list (the M8 update policies read it): owner, editor, viewer or revoked. */
        var role: String = "owner"

        /** The guards' clock: `settled_at`, `created_at` and `confirmed_at` of payments, the 5-minute window, due dates. */
        var clock: Instant = Instant.ofEpochSecond(1_794_480_000)

        /** Accounts that can't confirm (being deleted): a payment to them counts at once. */
        var inactiveUsers: Set<String> = emptySet()

        /** M8 RPCs this server doesn't have (404 PGRST202). */
        var missingRPCs: Set<String> = emptySet()

        /** Replies by path (an RPC, a function), in order, before the server's own. */
        val scripted = HashMap<String, ArrayDeque<Pair<Int, JsonElement>>>()

        /** `clearlist_payment_links`' rows, and the caller's own profile handles. */
        var paymentLinkRows: List<JsonObject> = emptyList()
        var profile: Map<String, JsonElement> =
            mapOf("pay_monzo" to JsonNull, "pay_paypal" to JsonNull, "pay_revolut" to JsonNull)

        /** Rows by table, then key (`id`, or "<line>:<participant>"). */
        val tables = HashMap<String, LinkedHashMap<String, JsonObject>>()
        val log = mutableListOf<Sent>()
        private var tick = 0

        val writes: List<Sent> get() = log.filter { it.method != "GET" }

        fun clearLog() = log.clear()

        fun rows(table: String): List<JsonObject> = tables[table]?.values?.toList().orEmpty()

        fun row(
            table: String,
            key: String,
        ): JsonObject? = tables[table]?.get(key)

        /** The next server stamp (`updated_at`, microseconds), later than every one before it. */
        fun stamp(): String {
            tick += 1
            return String.format(Locale.ROOT, "2026-11-12T%02d:%02d:%02d.123456+00:00", 10 + tick / 3600, tick / 60 % 60, tick % 60)
        }

        fun store(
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
            val text = request.body?.let { body -> Buffer().also { body.writeTo(it) }.readUtf8() }.orEmpty()
            val body = text.takeIf { it.isNotEmpty() }?.let(Json::parseToJsonElement)
            val sent =
                Sent(
                    request.method,
                    request.url.encodedPath,
                    request.url.query.orEmpty(),
                    request.header("Prefer"),
                    body,
                    timeout,
                    request.header("Authorization"),
                )
            log += sent
            if (offline) throw IOException("The Internet connection appears to be offline.")
            intercept?.invoke(sent)?.let { return it }
            return respond(sent)
        }

        /** What the server answers (and does), without logging: an intercept that lets the write land calls it. */
        fun respond(sent: Sent): HttpResponse {
            val representation = sent.prefer?.contains("return=representation") == true
            if (sent.path == "/functions/v1/list-notify") {
                val next = notifyReplies.removeFirstOrNull() ?: return reply(200, obj("sent" to 1))
                return reply(next.first, next.second)
            }
            respondBalances(sent)?.let { return it }
            val table = sent.path.removePrefix("/rest/v1/")
            val params = LinkedHashMap<String, String>()
            for (part in sent.query.split('&').filter { it.isNotEmpty() }) {
                val pair = part.split('=', limit = 2)
                params.putIfAbsent(pair[0], pair.getOrElse(1) { "" })
            }
            if (table !in BillTables.NAMES) {
                if (table == "clearlist_profiles") return reply(200, JsonArray(listOf(obj("display_name" to "Me"))))
                return reply(if (sent.method == "GET") 200 else 201, JsonArray(emptyList()))
            }
            if (sent.method != "GET" && failsWrites) return reply(503, obj("message" to "unavailable"))
            return when (sent.method) {
                "GET" -> get(table, params)
                "POST" -> post(table, sent.body, representation)
                "PATCH" -> patch(table, params, sent.body as? JsonObject ?: JsonObject(emptyMap()), representation)
                else -> reply(405, JsonObject(emptyMap()))
            }
        }

        private fun get(
            table: String,
            params: Map<String, String>,
        ): HttpResponse {
            if (table == "bills" && params["select"] == "id" && params["id"] == "eq.$NIL_ID" && params["limit"] == null) {
                return when (hasBills) {
                    true -> reply(200, JsonArray(emptyList()))
                    false -> reply(404, obj("code" to "PGRST205", "message" to "Could not find the table 'public.bills'"))
                    null -> reply(503, obj("message" to "unavailable"))
                }
            }
            if (table == "bills" && params["id"] == "eq.$NIL_ID" && params["select"] == "receipt_id") {
                return when (hasExtras) {
                    true -> reply(200, JsonArray(emptyList()))
                    false -> reply(400, obj("code" to "42703", "message" to "column bills.receipt_id does not exist"))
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
            representation: Boolean,
        ): HttpResponse {
            if (table == "bill_claims") return claim(body as? JsonObject ?: JsonObject(emptyMap()), representation)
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
            if (table == "bills" && hasExtras != true && incoming.any { it["receipt_id"] != null }) {
                return reply(
                    400,
                    obj(
                        "code" to "PGRST204",
                        "message" to "Could not find the 'receipt_id' column of 'bills' in the schema cache",
                    ),
                )
            }
            val inserted = mutableListOf<JsonObject>()
            for (sent in incoming) {
                val id = sent.str("id") ?: continue
                if (row(table, id) != null) continue // ignore-duplicates
                // `bills_one_per_receipt`: one live bill per receipt and list. ignore-duplicates is ON CONFLICT (id), so another id for
                // a split receipt is a unique violation, not ignored.
                val receipt = sent.str("receipt_id")
                if (table == "bills" &&
                    receipt != null &&
                    rows("bills").any { it.str("receipt_id") == receipt && it.str("list_id") == sent.str("list_id") && isLive(it) }
                ) {
                    return reply(
                        409,
                        obj(
                            "code" to "23505",
                            "message" to "duplicate key value violates unique constraint \"bills_one_per_receipt\"",
                            "details" to "Key (list_id, receipt_id)=(${sent.str("list_id")}, $receipt) already exists.",
                        ),
                    )
                }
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
                        if (hasExtras == true && row["receipt_id"] == null) row["receipt_id"] = JsonNull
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
                inserted += JsonObject(row)
            }
            return reply(201, JsonArray(if (representation) inserted else emptyList()))
        }

        private fun int(
            value: JsonElement?,
            fallback: Long = 0,
        ): Long = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: fallback

        private fun isLive(row: Map<String, JsonElement>?): Boolean = row != null && row.str("deleted_at") == null

        /** The parts of [line] claimed by its other live places (`bill_claims_guard`, `bill_participants_guard`). */
        private fun others(
            line: String,
            person: String,
        ): Long =
            rows("bill_claims")
                .filter { claim ->
                    claim.str("line_id") == line &&
                        claim.str("participant_id") != person &&
                        isLive(claim.str("participant_id")?.let { row("bill_participants", it) })
                }.sumOf { int(it["parts"]) }

        /**
         * An upsert on (line_id, participant_id), as `bill_claims_guard` and the claim policies judge it: the line and the
         * place on one bill, an open live bill and a live place (else RLS), and only a claim that grows is checked against a
         * removed line and the line's capacity.
         */
        private fun claim(
            body: JsonObject,
            representation: Boolean,
        ): HttpResponse {
            if (body["had_none"] != null && hasExtras != true) {
                return reply(
                    400,
                    obj(
                        "code" to "PGRST204",
                        "message" to "Could not find the 'had_none' column of 'bill_claims' in the schema cache",
                    ),
                )
            }
            val lineId = body.str("line_id")
            val person = body.str("participant_id")
            val line = lineId?.let { row("bill_lines", it) }
            val billId = line?.str("bill_id")
            val place = person?.let { row("bill_participants", it) }
            val bill = billId?.let { row("bills", it) }
            if (lineId == null || person == null || line == null || billId == null || place?.str("bill_id") != billId || bill == null) {
                return reply(400, obj("code" to "23514", "message" to "The claim is for another bill"))
            }
            if (bill.str("status") != "open" || !isLive(bill) || !isLive(place)) {
                return reply(
                    403,
                    obj("code" to "42501", "message" to "new row violates row-level security policy for table \"bill_claims\""),
                )
            }
            val key = "$lineId:$person"
            val parts = int(body["parts"])
            if (parts > 0 && (row("bill_claims", key)?.let { parts > int(it["parts"]) } ?: true)) {
                if (!isLive(line)) return reply(400, obj("code" to "23514", "message" to "The line was removed"))
                if (others(lineId, person) + parts > int(line["quantity"], 1) * UNIT) {
                    return reply(400, obj("code" to "23514", "message" to "Someone already claimed the rest of this line"))
                }
            }
            val claim =
                (row("bill_claims", key) ?: obj("line_id" to lineId, "participant_id" to person, "created_at" to stamp())).toMutableMap()
            if (hasExtras == true) {
                // `bill_claims_had_none` (M9d §2.2): any parts clear the mark; setting a mark on another account's place is 42501
                // "Only they can say they had none"; a write that leaves `had_none` out keeps what's stored.
                val stored = (claim["had_none"] as? JsonPrimitive)?.booleanOrNull ?: false
                var hadNone = (body["had_none"] as? JsonPrimitive)?.booleanOrNull ?: stored
                if (parts > 0) hadNone = false // a claim wins
                val owner = place.str("user_id")
                if (hadNone && !stored && owner != null && owner != userId) {
                    return reply(403, obj("code" to "42501", "message" to "Only they can say they had none"))
                }
                claim["had_none"] = JsonPrimitive(hadNone)
            }
            claim["parts"] = JsonPrimitive(parts)
            claim["bill_id"] = JsonPrimitive(billId)
            claim["list_id"] = bill["list_id"] ?: JsonNull
            claim["updated_at"] = JsonPrimitive(stamp())
            claim["last_modified_by"] = JsonPrimitive(userId)
            store("bill_claims", key, claim)
            return reply(201, JsonArray(if (representation) listOf(JsonObject(claim)) else emptyList()))
        }

        /** Whether a column's sent value is the stored one (null only with null, numbers by value). */
        private fun same(
            a: JsonElement?,
            b: JsonElement?,
        ): Boolean {
            val x = a?.takeUnless { it is JsonNull } as? JsonPrimitive
            val y = b?.takeUnless { it is JsonNull } as? JsonPrimitive
            if (x == null || y == null) return x == null && y == null
            if (!x.isString && !y.isString) return x.doubleOrNull == y.doubleOrNull
            return x.isString && y.isString && x.content == y.content
        }

        /**
         * A PATCH as the update policies and guards judge it. No row matches (200 `[]`, RLS) on a deleted bill, or for a line
         * or place of a bill that isn't open and live. `bills_guard`: a status change is a reopen or a close (then any edit in
         * the same write passes); otherwise a closed bill refuses a changed money or header column (23514 "Reopen the bill to
         * change it": also a delete that changes anything else); a payer must be a live place of the bill.
         * `bill_lines_guard`: claims above the quantity refuse. `bill_participants_guard`: a returning place keeps only what
         * nobody else claimed meanwhile, in the same statement (its claims are stamped with the restore's time and the
         * restorer's id).
         */
        private fun patch(
            table: String,
            params: Map<String, String>,
            fields: JsonObject,
            representation: Boolean,
        ): HttpResponse {
            val none = reply(200, JsonArray(emptyList()))
            val id = params["id"]?.drop(3) ?: return none
            val current = row(table, id)?.toMutableMap() ?: return none
            val now = JsonPrimitive(stamp())
            val bill = row("bills", if (table == "bills") id else current.str("bill_id").orEmpty())
            when (table) {
                "bills" -> {
                    if (!isLive(current)) return none
                    val status = fields.str("status")
                    if (status != null && status != current.str("status")) {
                        current["closed_at"] = if (status == "closed") now else JsonNull
                        current["closed_by"] = if (status == "closed") JsonPrimitive(userId) else JsonNull
                    } else if (current.str("status") == "closed" && BILL_CONTENT.any { it in fields && !same(fields[it], current[it]) }) {
                        return reply(400, obj("code" to "23514", "message" to "Reopen the bill to change it"))
                    }
                    val payer = fields.str("payer_participant_id")
                    if (payer != null && payer != current.str("payer_participant_id")) {
                        val place = row("bill_participants", payer)
                        if (place?.str("bill_id") != id || !isLive(place)) {
                            return reply(400, obj("code" to "23514", "message" to "The payer must be on the bill"))
                        }
                    }
                }
                "bill_lines", "bill_participants" -> {
                    if (!isLive(bill) || bill?.str("status") != "open") return none
                    val staysLive = if ("deleted_at" in fields) fields["deleted_at"] is JsonNull else isLive(current)
                    if (table == "bill_lines" && staysLive) {
                        val claimed =
                            rows("bill_claims")
                                .filter {
                                    it.str("line_id") == id &&
                                        isLive(it.str("participant_id")?.let { p -> row("bill_participants", p) })
                                }.sumOf { int(it["parts"]) }
                        if (claimed > int(fields["quantity"] ?: current["quantity"], 1) * UNIT) {
                            return reply(400, obj("code" to "23514", "message" to "More of this line is claimed than its quantity"))
                        }
                    }
                    if (table == "bill_participants" && !isLive(current) && staysLive) {
                        for ((key, claim) in tables["bill_claims"].orEmpty().entries.toList()) {
                            if (claim.str("participant_id") != id) continue
                            val parts = int(claim["parts"])
                            val lineId = claim.str("line_id") ?: continue
                            val line = row("bill_lines", lineId) ?: continue
                            if (parts <= 0) continue
                            val room = int(line["quantity"], 1) * UNIT - others(lineId, id)
                            if (parts <= room) continue
                            store(
                                "bill_claims",
                                key,
                                claim +
                                    mapOf(
                                        "parts" to JsonPrimitive(maxOf(0, room)),
                                        "updated_at" to now,
                                        "last_modified_by" to JsonPrimitive(userId),
                                    ),
                            )
                        }
                    }
                }
            }
            // `bills_receipt_fixed`: the insert's receipt_id stays, whoever writes the row.
            current += if (table == "bills") fields.filterKeys { it != "receipt_id" } else fields
            current["updated_at"] = now
            current["last_modified_by"] = JsonPrimitive(userId)
            store(table, id, current)
            return reply(200, JsonArray(if (representation) listOf(JsonObject(current)) else emptyList()))
        }

        fun reply(
            status: Int,
            json: JsonElement,
        ) = HttpResponse(status, json.toString())

        companion object {
            /** `bills_guard`'s money and header columns: on a closed bill, a write that doesn't change its status mustn't change these. */
            val BILL_CONTENT =
                listOf(
                    "source",
                    "mode",
                    "payer_participant_id",
                    "currency",
                    "merchant",
                    "bill_date",
                    "service_minor",
                    "service_split",
                    "tip_minor",
                    "tip_split",
                    "tax_minor",
                    "tax_split",
                    "discount_minor",
                    "discount_split",
                    "receipt_total_minor",
                )
        }
    }

    internal companion object {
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

        /** A reply a test's intercept gives instead of the server's. */
        fun stubReply(
            status: Int,
            json: JsonElement,
        ) = HttpResponse(status, json.toString())

        /** A whole number from a row, as iOS's `int(_:)` reads one. */
        fun int(value: JsonElement?): Long? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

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
