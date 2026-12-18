package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxApplyOutcome
import com.mwbm.clearlist.core.data.inbox.InboxIgnoreReason
import com.mwbm.clearlist.core.data.inbox.InboxListChoices
import com.mwbm.clearlist.core.data.inbox.InboxListMatcher
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxUndoReport
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * The Smart Inbox appliers for the remaining domains (iOS InboxApplierMoreTests, ClearlistTests/InboxApplierMoreTests.swift, under the
 * same names; CONTRACT sections 8 and 17): `expense.create`, `bill.draft_split` and `list.add_items` apply once, undo by fingerprint
 * and do nothing the second time. An expense and a draft split of one receipt are alternatives (applying one dismisses the other).
 * Shopping items skip a name already on the list and ask which list when none is named. Typed drafts are never applied. A booking in
 * another time zone keeps the day it prints. The sheet's half of these cases is in `:feature:inbox` (InboxApplierMoreSheetTest).
 * Room runs in memory; nothing touches the network.
 */
@RunWith(AndroidJUnit4::class)
class InboxApplierMoreTest {
    private val phones = mutableListOf<InboxPhone>()

    private fun TestScope.phone(): InboxPhone = InboxPhone(this).also { phones += it }

    @After
    fun close() {
        phones.forEach { it.db.close() }
    }

    // MARK: Fixtures

    private fun id(value: UUID = UUID.randomUUID()): JsonElement = uuidString(value)

    private fun s(value: String): JsonElement = text(value)

    private fun expense(
        bill: UUID = UUID.randomUUID(),
        line: UUID = UUID.randomUUID(),
        title: String = "Dishoom",
        amount: Int = 4250,
    ): JsonObject =
        obj(
            "new_ids" to obj("bill" to id(bill), "line" to id(line)),
            "title" to s(title),
            "spent_on" to s("2026-12-10"),
            "currency" to s("GBP"),
            "amount_minor" to number(amount),
        )

    private fun split(
        bill: UUID = UUID.randomUUID(),
        lines: List<UUID> = listOf(UUID.randomUUID(), UUID.randomUUID()),
    ): JsonObject =
        obj(
            "new_ids" to obj("bill" to id(bill), "lines" to JsonArray(lines.map { id(it) })),
            "merchant" to s("Dishoom"),
            "billed_on" to s("2026-12-10"),
            "currency" to s("GBP"),
            "lines" to
                array(
                    obj("name" to s("House black daal"), "quantity" to number(2), "total_minor" to number(2400)),
                    obj("name" to s("Chai"), "total_minor" to number(650)),
                ),
            "service_minor" to number(305),
            "tip_minor" to number(100),
            "tax_minor" to number(50),
            "discount_minor" to number(200),
            "total_minor" to number(3305),
        )

    private fun items(
        names: List<String>,
        hint: String? = null,
        ids: List<UUID>? = null,
    ): JsonObject {
        val allocated = ids ?: names.map { UUID.randomUUID() }
        return obj(
            "new_ids" to obj("items" to JsonArray(allocated.map { id(it) })),
            "items" to JsonArray(names.map { obj("name" to s(it)) }),
            "list_hint" to hint?.let { s(it) },
        )
    }

    private suspend fun personalList(
        phone: InboxPhone,
        name: String,
        names: List<String> = emptyList(),
    ): ClearList {
        val list = ClearList(name = name, emoji = "🛒", backupAccountScope = ALICE, createdAt = phone.now, updatedAt = phone.now)
        phone.lists.insertList(list, names.mapIndexed { index, item -> ListItem(name = item, sortOrder = index, createdAt = phone.now) })
        return list
    }

    private suspend fun undo(
        phone: InboxPhone,
        action: UUID,
    ): InboxUndoReport {
        phone.api.undo(
            action,
            phone.server.actions
                .getValue(action)
                .version,
        )
        return checkNotNull(phone.applier.compensate(phone.row(action)))
    }

    private fun key(id: UUID) = id.toString().lowercase()

    // MARK: The payload check

    @Test
    fun `the validator holds the quantity bounds and the new kinds`() {
        fun receipt(quantity: JsonElement): JsonElement =
            obj(
                "new_ids" to obj("receipt" to id(), "items" to array(id())),
                "merchant" to s("Shop"),
                "purchased_on" to s("2026-12-10"),
                "currency" to s("GBP"),
                "total_minor" to number(100),
                "items" to array(obj("name" to s("Gum"), "quantity" to quantity, "total_minor" to number(100))),
            )
        for (ok in listOf(1, 999)) assertNull(InboxPayloads.validate("receipt.create", receipt(number(ok))))
        for (bad in listOf<Number>(0, -1, 1000, 1.5, 1e300)) {
            assertTrue("$bad", InboxPayloads.validate("receipt.create", receipt(number(bad))) != null)
        }

        assertNull(InboxPayloads.validate("bill.draft_split", split()))
        val half =
            JsonObject(
                split() +
                    mapOf(
                        "lines" to array(obj("name" to s("Half a burger"), "quantity" to number(0.5), "total_minor" to number(100))),
                        "new_ids" to obj("bill" to id(), "lines" to array(id())),
                    ),
            )
        assertTrue(InboxPayloads.validate("bill.draft_split", half) != null)
        assertNull(InboxPayloads.validate("expense.create", expense()))
        assertTrue(InboxPayloads.validate("expense.create", expense(amount = 0)) != null)
        assertNull(InboxPayloads.validate("list.add_items", items(listOf("Milk"), hint = "Weekly")))
        // A booking's printed offset is read for the day it keeps.
        assertEquals(32_400, InboxPayloads.printedOffset("2026-12-20T08:00:00+09:00"))
        assertEquals(-12_600, InboxPayloads.printedOffset("2026-12-20T08:00:00-03:30"))
        assertEquals(0, InboxPayloads.printedOffset("2026-12-20T08:00:00Z"))
    }

    // MARK: expense.create

    @Test
    fun `an expense is a closed personal bill with only you and undo removes it`() =
        runTest {
            val phone = phone()
            val bill = UUID.randomUUID()
            val line = UUID.randomUUID()
            val action = phone.server.addAction("expense.create", expense(bill = bill, line = line))
            val row = phone.row(action)

            val result = phone.applier.apply(row)
            val outcome = result.outcome as? InboxApplyOutcome.Applied ?: error("${result.outcome}")
            assertTrue(outcome.created == 1 && outcome.acknowledged && phone.server.actions[action]?.state == "applied")
            val all = phone.bills.allBills()
            val saved = all.first()
            assertTrue(all.size == 1 && saved.id == bill)
            assertTrue(saved.status == BillStatus.CLOSED && saved.source.raw == "expense" && saved.listId == null)
            assertTrue(saved.merchant == "Dishoom" && saved.billDate == "2026-12-10")
            assertTrue(saved.lines.size == 1 && saved.lines[0].id == line && saved.lines[0].totalMinor == 4250L)
            assertTrue(
                saved.participants.size == 1 &&
                    saved.participants[0]
                        .kind
                        .toString()
                        .contains("Me"),
            )
            assertEquals(
                setOf(key(bill)),
                phone.server.actions[action]
                    ?.applied
                    ?.keys,
            )

            // The second apply of the same row is a no-op.
            val again = phone.applier.apply(row)
            assertTrue(again.outcome == InboxApplyOutcome.AlreadyApplied && phone.bills.allBills().size == 1)

            val report = undo(phone, action)
            assertTrue(report.removed == listOf(bill) && report.kept.isEmpty() && phone.bills.allBills().isEmpty())
        }

    @Test
    fun `undo keeps an expense the person edited`() =
        runTest {
            val phone = phone()
            val bill = UUID.randomUUID()
            val action = phone.server.addAction("expense.create", expense(bill = bill))
            phone.applier.apply(phone.row(action))
            // A closed bill changes only by being reopened (the person's own edit).
            phone.bills.reopen(bill)
            phone.bills.update(checkNotNull(phone.bills.bill(bill)).copy(merchant = "Dishoom Shoreditch"))
            val report = undo(phone, action)
            assertTrue(report.kept == listOf(bill) && report.removed.isEmpty() && phone.bills.allBills().size == 1)
        }

    // MARK: bill.draft_split

    @Test
    fun `a draft split is an open private bill never sent anywhere`() =
        runTest {
            val phone = phone()
            val bill = UUID.randomUUID()
            val lines = listOf(UUID.randomUUID(), UUID.randomUUID())
            val action = phone.server.addAction("bill.draft_split", split(bill = bill, lines = lines))
            val row = phone.row(action)

            val result = phone.applier.apply(row)
            val outcome = result.outcome as? InboxApplyOutcome.Applied ?: error("${result.outcome}")
            assertTrue(outcome.created == 1 && outcome.acknowledged)
            val saved = phone.bills.allBills().first()
            assertTrue(saved.id == bill && saved.status == BillStatus.OPEN && saved.source.raw == "scan" && saved.listId == null)
            assertTrue(saved.merchant == "Dishoom" && saved.billDate == "2026-12-10" && saved.currency == "GBP")
            assertTrue(saved.service.amountMinor == 305L && saved.tip.amountMinor == 100L && saved.tax.amountMinor == 50L)
            assertTrue(saved.discount.amountMinor == 200L && saved.receiptTotalMinor == 3305L)
            val stored = saved.lines.sortedBy { it.position }
            assertTrue(
                stored.map { it.id } == lines &&
                    stored.map { it.quantity } == listOf(2L, 1L) &&
                    stored.map { it.totalMinor } == listOf(2400L, 650L),
            )
            assertTrue(saved.participants.size == 1 && saved.claims.isEmpty())
            // Nothing but the inbox's own calls: no share, no invite, no list.
            assertEquals(setOf("inbox_claim_apply", "inbox_ack_applied"), phone.server.names.toSet())
            assertEquals(
                setOf(key(bill)),
                phone.server.actions[action]
                    ?.applied
                    ?.keys,
            )

            assertEquals(InboxApplyOutcome.AlreadyApplied, phone.applier.apply(row).outcome)
            assertEquals(1, phone.bills.allBills().size)
            val report = undo(phone, action)
            assertTrue(report.removed == listOf(bill) && phone.bills.allBills().isEmpty())
        }

    @Test
    fun `a settled draft split is kept on undo`() =
        runTest {
            val phone = phone()
            val bill = UUID.randomUUID()
            val action = phone.server.addAction("bill.draft_split", split(bill = bill))
            phone.applier.apply(phone.row(action))
            phone.bills.addSettlement(
                BillSettlementSnapshot.Party.Me,
                BillSettlementSnapshot.Party.Guest("Sam"),
                500,
                "GBP",
                null,
                bill,
                Instant.parse("2026-12-18T09:30:00Z"),
            )
            val report = undo(phone, action)
            assertTrue(report.kept == listOf(bill) && phone.bills.allBills().size == 1)
        }

    // MARK: The alternatives rule

    @Test
    fun `applying the expense dismisses the split and the other way round`() =
        runTest {
            for (expenseFirst in listOf(true, false)) {
                val phone = phone()
                val bill = UUID.randomUUID()
                val importId = phone.server.addImport()
                val solo =
                    phone.server.addAction(
                        "expense.create",
                        expense(bill = bill),
                        state = if (expenseFirst) "approved" else "proposed",
                        importId = importId,
                    )
                val shared =
                    phone.server.addAction(
                        "bill.draft_split",
                        split(bill = bill),
                        state = if (expenseFirst) "proposed" else "approved",
                        importId = importId,
                    )

                val results = phone.applier.process(listOf(phone.row(solo), phone.row(shared)))
                val chosen = if (expenseFirst) solo else shared
                val other = if (expenseFirst) shared else solo
                assertTrue(phone.server.actions[chosen]?.state == "applied" && phone.server.actions[other]?.state == "dismissed")
                assertTrue(results.any { it.actionId == other && it.outcome == InboxApplyOutcome.DismissedAlternative })
                assertEquals(1, phone.bills.allBills().size)
            }
        }

    @Test
    fun `a bill the other alternative made dismisses this action and is never acknowledged`() =
        runTest {
            val phone = phone()
            val bill = UUID.randomUUID()
            val importId = phone.server.addImport()
            val solo = phone.server.addAction("expense.create", expense(bill = bill), importId = importId)
            phone.applier.apply(phone.row(solo))
            // The split was approved elsewhere meanwhile; this device finds the expense's bill under its `new_ids.bill`.
            val shared = phone.server.addAction("bill.draft_split", split(bill = bill), importId = importId)
            val claims = phone.server.count("inbox_claim_apply")

            val result = phone.applier.apply(phone.row(shared))
            assertEquals(InboxApplyOutcome.DismissedAlternative, result.outcome)
            assertTrue(phone.server.actions[shared]?.state == "dismissed" && phone.server.actions[shared]?.applied == null)
            assertTrue(phone.server.count("inbox_claim_apply") == claims && phone.server.count("inbox_ack_applied") == 1)
            assertTrue(phone.bills.allBills().size == 1 && phone.bills.allBills()[0].status == BillStatus.CLOSED)
            assertFalse(phone.applier.hasMarker(shared, ALICE))
        }

    // MARK: list.add_items

    @Test
    fun `items are added to the named list and a name already there is skipped`() =
        runTest {
            val phone = phone()
            val list = personalList(phone, "Weekly Shop", listOf("Milk", "Crème fraîche"))
            personalList(phone, "Hardware")
            val ids = List(4) { UUID.randomUUID() }
            val payload = items(listOf("milk", "CREME FRAICHE", "Eggs", "Bread"), hint = "weekly shop", ids = ids)
            val action = phone.server.addAction("list.add_items", payload)
            val row = phone.row(action)

            val result = phone.applier.apply(row)
            val outcome = result.outcome as? InboxApplyOutcome.Applied ?: error("${result.outcome}")
            assertTrue(outcome.created == 2 && outcome.duplicatesSkipped == 2 && outcome.acknowledged)
            assertEquals(listOf("Bread", "Crème fraîche", "Eggs", "Milk"), phone.itemsOf(list).map { it.name }.sorted())
            // The acknowledgement lists only what was inserted.
            assertEquals(
                setOf(key(ids[2]), key(ids[3])),
                phone.server.actions[action]
                    ?.applied
                    ?.keys,
            )

            assertEquals(InboxApplyOutcome.AlreadyApplied, phone.applier.apply(row).outcome)
            assertEquals(4, phone.itemsOf(list).size)

            val report = undo(phone, action)
            assertTrue(report.removed.toSet() == setOf(ids[2], ids[3]) && report.kept.isEmpty())
            assertEquals(listOf("Crème fraîche", "Milk"), phone.itemsOf(list).map { it.name }.sorted())
        }

    @Test
    fun `undo keeps an item the person edited`() =
        runTest {
            val phone = phone()
            val list = personalList(phone, "Weekly Shop")
            val ids = listOf(UUID.randomUUID())
            val action = phone.server.addAction("list.add_items", items(listOf("Eggs"), hint = "Weekly Shop", ids = ids))
            phone.applier.apply(phone.row(action))
            phone.repository.editItem(list, phone.itemsOf(list).first().id) { it.copy(name = "Free-range eggs") }
            val report = undo(phone, action)
            assertTrue(report.kept == ids && phone.itemsOf(list).size == 1)
        }

    @Test
    fun `with no list named the row asks which list and nothing is written until the person picks`() =
        runTest {
            val phone = phone()
            val weekly = personalList(phone, "Weekly Shop")
            val other = personalList(phone, "Hardware")
            val payload = items(listOf("Eggs", "Bread"))
            val parsed = InboxPayloads.items(payload)
            val action = phone.server.addAction("list.add_items", payload)

            // No hint, no pick: sent back to review, nothing claimed or written.
            val first = phone.applier.apply(phone.row(action))
            assertTrue(first.outcome == InboxApplyOutcome.SentToReview && phone.server.actions[action]?.state == "proposed")
            assertTrue(phone.itemsOf(weekly).isEmpty() && phone.itemsOf(other).isEmpty() && phone.server.count("inbox_claim_apply") == 0)

            // The row offers the person's lists (never a shared list or a trip).
            val lists = phone.allLists()
            assertEquals(listOf("Hardware", "Weekly Shop"), InboxListMatcher.options(parsed, lists, ALICE).map { it.name })
            assertTrue(InboxListMatcher.resolve(parsed, lists, ALICE, null) is InboxListMatcher.Resolution.NeedsAnswer)

            // They pick one, confirm, and it lands there.
            InboxListChoices(phone.prefs).set(other.id, action)
            phone.server.setState(action, "approved")
            val second = phone.applier.apply(phone.row(action))
            val outcome = second.outcome as? InboxApplyOutcome.Applied ?: error("${second.outcome}")
            assertTrue(outcome.created == 2 && phone.itemsOf(other).size == 2 && phone.itemsOf(weekly).isEmpty())
        }

    @Test
    fun `a hint naming several lists still asks but only among those`() =
        runTest {
            val phone = phone()
            personalList(phone, "Party")
            personalList(phone, "party")
            personalList(phone, "Hardware")
            val parsed = InboxPayloads.items(items(listOf("Cups"), hint = "Party"))
            val lists = phone.allLists()
            assertTrue(InboxListMatcher.resolve(parsed, lists, ALICE, null) is InboxListMatcher.Resolution.NeedsAnswer)
            assertEquals(2, InboxListMatcher.options(parsed, lists, ALICE).size)
        }

    // MARK: Typed drafts

    @Test
    fun `typed drafts are never applied or confirmed and show only a quiet note`() =
        runTest {
            val phone = phone()
            for (kind in listOf("budget.expense", "place.save", "reminder.suggest")) {
                val action = phone.server.addAction(kind, obj("anything" to kotlinx.serialization.json.JsonPrimitive(true)))
                assertEquals(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPLICABLE), phone.applier.apply(phone.row(action)).outcome)
                val results = phone.applier.process(listOf(phone.row(action)))
                assertEquals(
                    listOf<InboxApplyOutcome>(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPLICABLE)),
                    results.map { it.outcome },
                )
            }
            assertTrue(phone.server.count("inbox_claim_apply") == 0 && phone.bills.allBills().isEmpty() && phone.allItems().isEmpty())
            assertEquals(0, phone.markerCount())
        }

    // MARK: Time zones

    @Test
    fun `a booking keeps the day and time its printed offset says`() =
        runTest {
            val phone = phone()
            val tripId = UUID.randomUUID()
            val planId = UUID.randomUUID()
            // 08:00 in Tokyo is 23:00 the day before in UTC: the plan keeps the 20th, whatever zone the trip is in.
            val payload =
                obj(
                    "new_ids" to obj("trip" to id(tripId), "plans" to array(id(planId))),
                    "new_trip" to
                        obj(
                            "title" to s("Tokyo"),
                            "destination" to s("Tokyo"),
                            "start_date" to s("2026-12-20"),
                            "end_date" to s("2026-12-23"),
                        ),
                    "plans" to
                        array(
                            obj(
                                "kind" to s("flight"),
                                "title" to s("JL 44 to Tokyo"),
                                "starts_at" to s("2026-12-20T08:00:00+09:00"),
                                "ends_at" to s("2026-12-20T11:30:00+09:00"),
                                "place" to s("Haneda"),
                            ),
                        ),
                )
            val action = phone.server.addAction("trip.add_plans", payload)
            val result = phone.applier.apply(phone.row(action))
            assertTrue("${result.outcome}", result.outcome is InboxApplyOutcome.Applied)
            val plan = phone.allItems().first { it.id == planId }
            assertEquals(Instant.parse("2026-12-19T23:00:00Z"), plan.startAt)
            assertEquals(Instant.parse("2026-12-20T02:30:00Z"), plan.endAt)
            assertEquals("2026-12-20", plan.dayDate)
            val parsed = InboxPayloads.trip(payload)
            assertTrue(parsed.plans[0].startOffset == 32_400 && parsed.plans[0].startsOn == "2026-12-20")
        }
}
