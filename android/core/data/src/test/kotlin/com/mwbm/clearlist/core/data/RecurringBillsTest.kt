package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.BillServer
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.body
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.long
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.lower
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.str
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Recurring shared bills (holiday plan M8, docs/plans/designs/M8-balances.md §7, §8.4): templates on the server, their due bills
 * asked for after a pull, over the scripted server ([BalancesServer]). Ports of iOS `RecurrenceTests`' store half
 * (ClearlistTests/RecurrenceTests.swift), under the same names as sentences; its pure half is `:core:features-logic`'s
 * `RecurrenceTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecurringBillsTest {
    private val recurringSession = SharedBills.RECURRING_PER_SESSION

    private fun asks(server: BillServer) = server.log.filter { it.path == "/rest/v1/rpc/clearlist_add_recurring_bill" }

    private fun templatePulls(server: BillServer) =
        server.log.count { it.method == "GET" && it.path == "/rest/v1/bill_recurrences" && it.query.startsWith("list_id=") }

    /** What the server was asked, in order: an `ask` for a bill, a `pull` of the templates. */
    private fun order(server: BillServer) =
        server.log.mapNotNull { request ->
            when {
                request.path == "/rest/v1/rpc/clearlist_add_recurring_bill" -> "ask"
                request.method == "GET" && request.path == "/rest/v1/bill_recurrences" && request.query.startsWith("list_id=") -> "pull"
                else -> null
            }
        }

    private suspend fun TestScope.templateDevice(
        role: ShareRole? = ShareRole.EDITOR,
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

    /** `days` before the device's date in the tests (2026-11-12), "yyyy-MM-dd". */
    private fun daysBefore(days: Int): String = LocalDate.of(2026, 11, 12).minusDays(days.toLong()).toString()

    /** iOS RecurrenceTests.materializeAsksOnlyForDueTemplatesAsOwnersOrEditors. */
    @Test
    fun `materialize asks only for due templates as owners or editors`() =
        runTest {
            val scope = this
            templateDevice(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                val due = device.server.putTemplate(list, name = "Rent", anchor = "2026-11-01")
                device.server.putTemplate(list, name = "Gym", anchor = "2026-11-20") // next month's
                device.server.putTemplate(list, name = "Paused", anchor = "2026-11-01", paused = true)
                device.server.putTemplate(list, name = "Gone", anchor = "2026-11-01", deleted = true)
                device.server.putTemplate(list, name = "Today", repeats = "weekly", anchor = "2026-11-12")
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                val asks = asks(device.server)
                assertEquals(2, asks.size, "Rent, and the weekly one due today: ${asks.map { it.body }}")
                val rent = assertNotNull(asks.firstOrNull { body(it).str("p_recurrence") == lower(due) })
                assertEquals(obj("p_recurrence" to lower(due), "p_index" to 0), body(rent))
                assertNull(rent.prefer)
                // The server made the bill (closed, recurring); the device pulled it and the template's next date.
                val bills = device.bills.billsNow(list)
                assertTrue(bills.size == 2 && bills.all { it.source == BillSource.RECURRING && !it.isOpen })
                val template = assertNotNull(device.bills.recurrences(list).firstOrNull { it.id == due })
                assertTrue(template.nextIndex == 1 && template.nextDue == "2026-12-01" && !template.isDue("2026-11-12"))
                assertEquals(2, templatePulls(device.server), "Pulled once more after making them")
                assertTrue(device.bills.lastError.value == null && device.bills.outbox.isEmpty())
                // Asked once: a second pull finds nothing due.
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertTrue(asks(device.server).isEmpty())

                // A viewer never asks (the server would say forbidden), nor anyone on a server without M8.
                for ((role, balances) in listOf(ShareRole.VIEWER to true, ShareRole.OWNER to false)) {
                    val other = BillDevice(scope)
                    try {
                        other.server.hasBalances = balances
                        other.role = role
                        other.start()
                        if (balances) other.server.putTemplate(list, anchor = "2026-11-01")
                        other.server.clearLog()
                        other.bills.refresh(listOf(list))
                        other.bills.settle()
                        other.bills.materializeDue(listOf(list))
                        assertTrue(asks(other.server).isEmpty(), "$role, balances $balances")
                    } finally {
                        other.remove()
                    }
                }
            }
        }

    /** A template is due on the phone's date now, not the zone it was in when the store was made (DeviceZone is read at each use). */
    @Test
    fun `a change of the phone's zone between calls is honoured`() =
        runTest {
            templateDevice(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                // 12:00 UTC on 12 November is already 13 November in Auckland (UTC+13).
                device.clock.now = java.time.Instant.parse("2026-11-12T12:00:00Z")
                val due = device.server.putTemplate(list, name = "Rent", anchor = "2026-11-13")
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertTrue(asks(device.server).isEmpty(), "Not due on the 12th in UTC")
                device.server.clearLog()
                device.zone = java.time.ZoneId.of("Pacific/Auckland")
                device.bills.materializeDue(listOf(list))
                device.bills.settle()
                assertEquals(listOf(lower(due)), asks(device.server).map { body(it).str("p_recurrence") }.distinct())
            }
        }

    /** iOS RecurrenceTests.materializeStopsAtTwelvePerPull. */
    @Test
    fun `materialize stops at twelve per pull`() =
        runTest {
            templateDevice(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                // A weekly template nobody asked for in 29 weeks: 30 bills are due.
                val id = device.server.putTemplate(list, name = "Cleaner", repeats = "weekly", anchor = daysBefore(29 * 7))
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertEquals(
                    listOf("pull") + List(12) { "ask" } + "pull" + List(12) { "ask" } + "pull",
                    order(device.server),
                    "Twelve a pull, then the pull; twenty-four a session",
                )
                assertEquals(
                    (0 until 24).map { it.toLong() },
                    asks(device.server).mapNotNull { body(it).long("p_index") },
                    "One at a time, in order",
                )
                assertEquals(24L, device.server.row("bill_recurrences", lower(id))?.long("next_index"))
                assertEquals(
                    true,
                    device.bills
                        .recurrences(list)
                        .first()
                        .isDue("2026-11-12"),
                    "Still due: the next session goes on",
                )
                // The next session makes the rest (six), and stops when nothing's due.
                device.restart()
                device.server.clearLog()
                device.start()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertTrue(asks(device.server).size == 6 && device.server.row("bill_recurrences", lower(id))?.long("next_index") == 30L)
                assertEquals(30, device.bills.billsNow(list).size)
            }
        }

    /** iOS RecurrenceTests.existsAndStaleRepliesPull. */
    @Test
    fun `exists and stale replies pull`() =
        runTest {
            // Another phone made it (exists) or this one is behind (stale): pull, then ask again from the server's index.
            // Not due, paused, gone, forbidden: skip, no pull.
            for (status in listOf("exists", "stale", "not_due", "paused", "gone", "forbidden")) {
                templateDevice { device ->
                    val list = UUID.randomUUID()
                    device.server.putTemplate(list, anchor = "2026-11-01")
                    device.server.scripted["/rest/v1/rpc/clearlist_add_recurring_bill"] =
                        ArrayDeque(listOf(200 to obj("status" to status, "next_index" to 0, "next_due" to "2026-11-01")))
                    device.server.clearLog()
                    device.bills.refresh(listOf(list))
                    device.bills.settle()
                    val order = order(device.server)
                    if (status == "exists" || status == "stale") {
                        assertEquals(listOf("pull", "ask", "pull"), order.take(3), "$status: $order")
                        assertEquals(1, device.bills.billsNow(list).size, "$status: the next ask, from the pulled index, made it")
                    } else {
                        assertEquals(listOf("pull", "ask"), order, "$status skips the template: $order")
                        assertTrue(device.bills.billsNow(list).isEmpty())
                    }
                }
            }
        }

    /**
     * iOS T6's deviation, mirrored: the 24-per-session cap counts asks of any reply, not only the bills made, so a server that keeps
     * answering `exists` (a template that never moves on) is asked 24 times and no more, whatever the pulls in between.
     */
    @Test
    fun `asks of any reply count toward the session cap`() =
        runTest {
            templateDevice(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                device.server.putTemplate(list, name = "Stuck", anchor = "2026-11-01")
                device.server.scripted["/rest/v1/rpc/clearlist_add_recurring_bill"] =
                    ArrayDeque(
                        List(40) { 200 to obj("status" to "exists", "bill_id" to null, "next_index" to 0, "next_due" to "2026-11-01") },
                    )
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertEquals(recurringSession, asks(device.server).size)
                assertTrue(device.bills.billsNow(list).isEmpty(), "Nothing was made")
                // Another pull asks no more this session.
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertTrue(asks(device.server).isEmpty())
            }
        }

    /** iOS RecurrenceTests.aServerWithoutTheRecurringRPCStopsForTheSession. */
    @Test
    fun `a server without the recurring RPC stops for the session`() =
        runTest {
            val list = UUID.randomUUID()
            templateDevice { device ->
                device.server.putTemplate(list, anchor = "2026-11-01")
                device.server.missingRPCs = setOf("clearlist_add_recurring_bill")
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertTrue(asks(device.server).size == 1 && device.bills.lastError.value == null, "Asked once, quietly")
                device.server.missingRPCs = emptySet()
                device.server.clearLog()
                device.bills.refresh(listOf(list))
                device.bills.settle()
                assertTrue(asks(device.server).isEmpty(), "Not again this session")
            }
            // Network trouble and 5xx stop the pass; the next pull asks again.
            templateDevice { other ->
                other.server.putTemplate(list, anchor = "2026-11-01")
                other.server.scripted["/rest/v1/rpc/clearlist_add_recurring_bill"] =
                    ArrayDeque(listOf(503 to obj("message" to "unavailable")))
                other.bills.refresh(listOf(list))
                other.bills.settle()
                assertTrue(asks(other.server).size == 1 && other.bills.billsNow(list).isEmpty())
                other.server.clearLog()
                other.bills.refresh(listOf(list))
                other.bills.settle()
                assertTrue(asks(other.server).size == 1 && other.bills.billsNow(list).size == 1)
            }
        }

    /** iOS RecurrenceTests.templatesSendOnlySetColumns. */
    @Test
    fun `templates send only set columns`() =
        runTest {
            templateDevice(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                device.server.clearLog()
                val rent =
                    RecurrenceDraft(
                        name = "  Rent  ",
                        amountMinor = 120_000,
                        currency = "GBP",
                        repeats = "monthly",
                        anchorDate = "2026-11-30",
                        payer = BillPerson.Me,
                        people = listOf(BillPerson.Me, BillPerson.Member(SAM.uppercase()), BillPerson.Guest(" Jo ")),
                        weights = listOf(2, 1, 1),
                    )
                val id = device.bills.createRecurrence(rent, list)
                val shown = assertNotNull(device.bills.recurrences(list).firstOrNull())
                assertTrue(
                    shown.id == id && shown.createdBy == device.me && shown.nextIndex == 0 && shown.nextDue == "2026-11-30",
                    "Shown at once",
                )
                device.bills.settle()
                val post = device.server.writes.first()
                assertTrue(
                    post.method == "POST" &&
                        post.path == "/rest/v1/bill_recurrences" &&
                        post.prefer == "resolution=ignore-duplicates,return=representation",
                )
                val body = body(post)
                assertEquals(
                    setOf(
                        "id",
                        "list_id",
                        "name",
                        "currency",
                        "amount_minor",
                        "repeats",
                        "anchor_date",
                        "shares",
                        "paused",
                        "payer_user_id",
                    ),
                    body.keys,
                    "Never created_by, next_index, next_due or last_bill_id; the payer's one column",
                )
                assertTrue(body.str("name") == "Rent" && body.str("payer_user_id") == device.me && body["paused"].toString() == "false")
                val shares = (body["shares"] as JsonArray).map { it as JsonObject }
                assertEquals(
                    listOf(setOf("user_id", "weight", "parts"), setOf("user_id", "weight", "parts"), setOf("name", "weight", "parts")),
                    shares.map { it.keys },
                )
                assertEquals(
                    listOf(device.me, SAM, "Jo"),
                    shares.map { it.str("user_id") ?: it.str("name") },
                    "Ids lowercase, names trimmed",
                )
                assertEquals(listOf(360_360L, 180_180L, 180_180L), shares.mapNotNull { it.long("parts") })
                assertEquals(listOf(2L, 1L, 1L), shares.mapNotNull { it.long("weight") })
                assertTrue(
                    device.bills
                        .recurrences(list)
                        .first()
                        .nextDue == "2026-11-30" &&
                        device.bills.lastError.value == null,
                )

                // An edit sends what changed; the payer's two columns together.
                device.server.clearLog()
                val edited =
                    RecurrenceDraft
                        .of(
                            assertNotNull(device.bills.recurrence(id)),
                        ).copy(name = "Rent (flat 2)", payer = BillPerson.Guest("Jo"))
                assertEquals(id, device.bills.updateRecurrence(edited, id))
                device.bills.settle()
                val patch = device.server.writes.first()
                assertTrue(patch.method == "PATCH" && patch.query == "id=eq.${lower(id)}" && patch.prefer == "return=representation")
                assertEquals(setOf("name", "payer_user_id", "payer_guest"), body(patch).keys)
                assertTrue(body(patch)["payer_user_id"] == JsonNull && body(patch).str("payer_guest") == "Jo")
                // Pause; then a delete is a tombstone, a barrier.
                device.server.clearLog()
                device.bills.setPaused(true, id)
                device.bills.settle()
                assertEquals(obj("paused" to true), body(device.server.writes.first()))
                assertEquals(true, device.bills.recurrence(id)?.paused)
                device.server.clearLog()
                device.bills.deleteRecurrence(id)
                assertTrue(device.bills.recurrences(list).isEmpty())
                device.bills.settle()
                assertEquals(setOf("deleted_at"), body(device.server.writes.first()).keys)
                assertTrue(device.server.row("bill_recurrences", lower(id))?.str("deleted_at") != null)
            }
        }

    /** iOS RecurrenceTests.aScheduleChangeReplacesTheTemplate. */
    @Test
    fun `a schedule change replaces the template`() =
        runTest {
            templateDevice(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                val old = device.server.putTemplate(list, anchor = "2026-11-01", nextIndex = 1)
                device.bills.refresh(listOf(list))
                val weekly =
                    RecurrenceDraft
                        .of(
                            assertNotNull(device.bills.recurrence(old)),
                        ).copy(repeats = "weekly", anchorDate = "2026-11-16")
                device.server.clearLog()
                val new = device.bills.updateRecurrence(weekly, old)
                assertTrue(
                    new != old && device.bills.recurrences(list).map { it.id } == listOf(new),
                    "The schedule is never edited in place",
                )
                device.bills.settle()
                assertEquals(listOf("PATCH id=eq.${lower(old)}", "POST "), device.server.writes.map { "${it.method} ${it.query}" })
                assertEquals(setOf("deleted_at"), body(device.server.writes[0]).keys)
                val insert = body(device.server.writes[1])
                assertTrue(insert.str("repeats") == "weekly" && insert.str("anchor_date") == "2026-11-16" && insert.str("id") == lower(new))
                assertEquals(
                    0L,
                    device.server.row("bill_recurrences", lower(new))?.long("next_index"),
                    "It starts again from its own first date",
                )
                assertTrue(
                    device.server.row("bill_recurrences", lower(old))?.str("deleted_at") != null,
                    "The old one stops; its bills stay",
                )
                // A viewer who manages a template (its paying member) edits it, but can't replace it: that's a new template.
                device.role = ShareRole.VIEWER
                val paying = device.server.putTemplate(list, name = "Water", anchor = "2026-11-01")
                device.server.changePayer(paying, device.me)
                device.bills.refresh(listOf(list))
                device.bills.settle()
                val moved = RecurrenceDraft.of(assertNotNull(device.bills.recurrence(paying))).copy(anchorDate = "2026-11-05")
                assertTrue(device.bills.canManage(assertNotNull(device.bills.recurrence(paying))))
                assertFailsWith<BillStoreError.RecurrenceForbidden> { device.bills.updateRecurrence(moved, paying) }
            }
        }

    /**
     * iOS RecurrenceTests.anOldTemplateIsEditedInPlaceAndOnlyANewScheduleNeedsARecentDate (T8 review finding 1): a template made
     * months ago is still edited in place; only a new schedule needs a recent first date.
     */
    @Test
    fun `an old template is edited in place and only a new schedule needs a recent date`() =
        runTest {
            templateDevice(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                val old = device.server.putTemplate(list, anchor = daysBefore(140), nextIndex = 5)
                device.bills.refresh(listOf(list))
                device.bills.settle()
                val template = assertNotNull(device.bills.recurrence(old))
                val raised = RecurrenceDraft.of(template).copy(amountMinor = 125_000)
                assertEquals(emptyList(), raised.validate("2026-11-12", template), "The editor's Save stays on")
                assertEquals(
                    listOf(RecurrenceDraft.Problem.DATE),
                    raised.validate("2026-11-12"),
                    "As a new template it needs a recent date",
                )
                device.server.clearLog()
                assertEquals(old, device.bills.updateRecurrence(raised, old), "Edited in place")
                device.bills.settle()
                assertEquals(listOf("PATCH id=eq.${lower(old)}"), device.server.writes.map { "${it.method} ${it.query}" })
                assertEquals(setOf("amount_minor"), body(device.server.writes.first()).keys)
                assertTrue(device.bills.lastError.value == null && device.bills.recurrence(old)?.amountMinor == 125_000L)
                // Paused from the editor: the same.
                val paused = RecurrenceDraft.of(assertNotNull(device.bills.recurrence(old))).copy(paused = true)
                device.server.clearLog()
                device.bills.updateRecurrence(paused, old)
                device.bills.settle()
                assertEquals(setOf("paused"), body(device.server.writes.first()).keys)
                // A new schedule from the same old date is a new template: its first date must be recent.
                val current = assertNotNull(device.bills.recurrence(old))
                val weekly = RecurrenceDraft.of(current).copy(repeats = "weekly")
                assertEquals(listOf(RecurrenceDraft.Problem.DATE), weekly.validate("2026-11-12", current))
                assertFailsWith<BillStoreError.RecurrenceForbidden> { device.bills.updateRecurrence(weekly, old) }
                assertEquals(emptyList(), weekly.copy(anchorDate = "2026-11-16").validate("2026-11-12", current))
            }
        }

    /** iOS RecurrenceTests.recurrenceRefusalsAreExplained. */
    @Test
    fun `recurrence refusals are explained`() =
        runTest {
            templateDevice(ShareRole.OWNER) { device ->
                val list = UUID.randomUUID()
                for (index in 0 until 20) device.server.putTemplate(list, name = "T$index", anchor = "2026-12-01")
                // The device hasn't pulled them: the server refuses the 21st.
                val draft = RecurrenceDraft("Rent", 1000, "GBP", "monthly", "2026-12-01", BillPerson.Me, listOf(BillPerson.Me))
                device.bills.createRecurrence(draft, list)
                device.bills.settle()
                assertEquals(
                    "A list can have at most 20 recurring bills.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertTrue(device.bills.outbox.isEmpty() && device.bills.recurrences(list).size == 20, "Dropped and pulled")
                // ...which the device now knows.
                assertFailsWith<BillStoreError.TooManyRecurrences> { device.bills.createRecurrence(draft, list) }
                // An edit the policy refuses (no row matches): "You can't change this recurring bill."
                val template = assertNotNull(device.bills.recurrences(list).firstOrNull())
                device.server.role = "editor" // the server knows better: not the creator, not paying, not the owner
                device.bills.updateRecurrence(RecurrenceDraft.of(template).copy(name = "Renamed"), template.id)
                device.bills.settle()
                assertEquals(
                    "You can't change this recurring bill.",
                    device.bills.lastError.value
                        ?.message,
                )
                assertEquals(template.name, device.bills.recurrence(template.id)?.name, "Pulled back")
                // Bad drafts never leave the device.
                val bad = draft.copy(anchorDate = "2025-01-01")
                assertEquals(listOf(RecurrenceDraft.Problem.DATE), bad.validate("2026-11-12"))
                assertFailsWith<BillStoreError.RecurrenceForbidden> { device.bills.updateRecurrence(bad, template.id) }
            }
        }

    /**
     * The M8 milestone review: a template whose insert hasn't reached the server yet isn't asked for (the server would answer
     * forbidden, and the ask would count against the session's [SharedBills.RECURRING_PER_SESSION]); once its insert is in, the
     * next pass asks. iOS RecurrenceTests.aTemplateStillBeingSentIsntAskedFor.
     */
    @Test
    fun `a template still being sent isn't asked for`() =
        runTest {
            templateDevice(ShareRole.EDITOR) { device ->
                val list = UUID.randomUUID()
                // The template's POST is held on its way, so its insert is still in the outbox.
                val held = kotlinx.coroutines.CompletableDeferred<Unit>()
                device.server.intercept = { request ->
                    if (request.method == "POST" && request.path == "/rest/v1/bill_recurrences") held.await()
                    null
                }
                val draft =
                    RecurrenceDraft(
                        name = "Rent",
                        amountMinor = 120_000,
                        currency = "GBP",
                        repeats = "monthly",
                        anchorDate = "2026-11-01",
                        payer = BillPerson.Me,
                        people = listOf(BillPerson.Me, BillPerson.Member(SAM)),
                        weights = null,
                    )
                val id = device.bills.createRecurrence(draft, list)
                assertTrue(assertNotNull(device.bills.recurrences(list).firstOrNull { it.id == id }).isDue("2026-11-12"), "Shown, and due")
                assertTrue(
                    device.bills.outbox.any { it.table == "bill_recurrences" && it.rowId == lower(id) },
                    "Its insert is still queued",
                )
                device.server.clearLog()
                device.bills.materializeDue(listOf(list))
                assertTrue(asks(device.server).isEmpty(), "Not asked while its insert waits: ${asks(device.server).map { it.body }}")
                // Its insert lands; the next pass asks for it.
                held.complete(Unit)
                device.bills.settle()
                assertTrue(device.bills.outbox.none { it.table == "bill_recurrences" })
                device.server.clearLog()
                device.bills.materializeDue(listOf(list))
                device.bills.settle()
                assertEquals(listOf(lower(id)), asks(device.server).map { body(it).str("p_recurrence") }.distinct())
            }
        }

    @Test
    fun `a template payer reads back as a member or a guest`() {
        // The payer column the server returns is one of two (API_CONTRACT §2.12); a row with neither has no payer.
        val rows =
            listOf(
                obj("payer_user_id" to SAM, "payer_guest" to null),
                obj("payer_user_id" to null, "payer_guest" to "Jo"),
                obj(
                    "payer_user_id" to null,
                    "payer_guest" to null,
                ),
            )
        val tables = BillTables()
        for ((index, extra) in rows.withIndex()) {
            val row =
                JsonObject(
                    extra +
                        obj(
                            "id" to lower(UUID.nameUUIDFromBytes("t$index".toByteArray())),
                            "list_id" to lower(UUID.nameUUIDFromBytes("l".toByteArray())),
                            "name" to "T$index",
                            "amount_minor" to 100,
                            "repeats" to "weekly",
                            "anchor_date" to "2026-11-01",
                            "shares" to JsonArray(emptyList()),
                        ),
                )
            tables.upsert(row, "bill_recurrences")
        }
        val payers = BillWire.recurrences(tables).map { it.payer }
        assertEquals(listOf(RecurrenceSnapshot.Payer.Member(SAM), RecurrenceSnapshot.Payer.Guest("Jo"), null), payers)
        assertFalse(BillWire.recurrences(tables).any { it.paused })
    }
}
