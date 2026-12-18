package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxActionKind
import com.mwbm.clearlist.core.data.inbox.InboxAppliedLedger
import com.mwbm.clearlist.core.data.inbox.InboxApplyOutcome
import com.mwbm.clearlist.core.data.inbox.InboxGuard
import com.mwbm.clearlist.core.data.inbox.InboxIgnoreReason
import com.mwbm.clearlist.core.data.inbox.InboxReconcilePayloads
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReports
import com.mwbm.clearlist.core.data.inbox.InboxReconcileWriter
import com.mwbm.clearlist.core.data.inbox.InboxUndoReport
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/**
 * The reconciling Smart Inbox actions on this device (iOS InboxReconcileApplyTests, ClearlistTests/InboxReconcileApplyTests.swift,
 * under the same names; CONTRACT section 8): `trip.update_plans`, `trip.cancel_plans` and `receipt.refund`. Guarded field changes,
 * a start and end that move together, a cancellation that marks and never deletes, a refund line with a guarded total, an undo that
 * puts back only what is untouched, a missing target that goes to review, and a second apply that does nothing. The guard also runs
 * the shared cases (`supabase/tests/inbox-reconcile-guard-cases.json`, read in place) that `applyGuarded` and `compensateGuarded`
 * pass. Room runs in memory; nothing touches the network.
 *
 * A plan's place is a line of its notes here (see InboxReconcile.kt), so "the place" is read and written there.
 */
@RunWith(AndroidJUnit4::class)
class InboxReconcileApplyTest {
    private val phones = mutableListOf<InboxPhone>()

    private fun TestScope.phone(): InboxPhone = InboxPhone(this).also { phones += it }

    @After
    fun close() {
        phones.forEach { it.db.close() }
    }

    // MARK: Fixtures

    private fun id(value: UUID = UUID.randomUUID()): JsonElement = uuidString(value)

    private class Trip(
        val actionId: UUID,
        val planIds: List<UUID>,
    )

    private val flight =
        obj(
            "kind" to text("flight"),
            "title" to text("BA 501 to Lisbon"),
            "starts_at" to text("2026-12-20T09:30:00+00:00"),
            "ends_at" to text("2026-12-20T12:45:00+00:00"),
            "place" to text("Heathrow"),
            "reference" to text("QX7RTZ"),
        )
    private val hotel =
        obj(
            "kind" to text("hotel"),
            "title" to text("Hotel Avenida"),
            "start_date" to text("2026-12-20"),
            "end_date" to text("2026-12-23"),
            "place" to text("Lisbon"),
            "reference" to text("HTL-99"),
        )

    private fun change(
        field: String,
        from: JsonElement,
        to: JsonElement,
    ): JsonElement = obj("field" to text(field), "from" to from, "to" to to)

    private fun s(value: String): JsonElement = text(value)

    private suspend fun filedTrip(
        phone: InboxPhone,
        plans: List<JsonElement> = listOf(flight, hotel),
    ): Trip {
        val planIds = plans.map { UUID.randomUUID() }
        val payload =
            obj(
                "new_ids" to obj("trip" to id(), "plans" to JsonArray(planIds.map { id(it) })),
                "new_trip" to
                    obj(
                        "title" to s("Lisbon"),
                        "destination" to s("Lisbon"),
                        "start_date" to s("2026-12-20"),
                        "end_date" to s("2026-12-23"),
                    ),
                "plans" to JsonArray(plans),
            )
        val action = phone.server.addAction("trip.add_plans", payload)
        val result = phone.applier.apply(phone.row(action))
        check(result.outcome is InboxApplyOutcome.Applied) { "the trip didn't apply: ${result.outcome}" }
        return Trip(action, planIds)
    }

    private fun update(
        phone: InboxPhone,
        trip: Trip,
        plan: Int,
        changes: List<JsonElement>,
    ): UUID {
        val payload =
            obj(
                "new_ids" to obj(),
                "target" to obj("action" to id(trip.actionId)),
                "plans" to array(obj("id" to id(trip.planIds[plan]), "changes" to JsonArray(changes))),
            )
        return phone.server.addAction("trip.update_plans", payload)
    }

    private class Filed(
        val action: UUID,
        val receipt: UUID,
    )

    private suspend fun filedReceipt(phone: InboxPhone): Filed {
        val receipt = UUID.randomUUID()
        val payload =
            obj(
                "new_ids" to obj("receipt" to id(receipt), "items" to array(id())),
                "merchant" to s("Corner Shop"),
                "purchased_on" to s("2026-12-01"),
                "currency" to s("GBP"),
                "total_minor" to number(5000),
                "items" to array(obj("name" to s("Kettle"), "total_minor" to number(5000))),
            )
        val action = phone.server.addAction("receipt.create", payload)
        check(phone.applier.apply(phone.row(action)).outcome is InboxApplyOutcome.Applied) { "the receipt didn't apply" }
        return Filed(action, receipt)
    }

    private fun refund(
        phone: InboxPhone,
        filed: Filed,
        line: UUID = UUID.randomUUID(),
        totalChange: Boolean = true,
    ): UUID {
        val fields =
            linkedMapOf(
                "new_ids" to obj("line" to id(line)),
                "target" to obj("action" to id(filed.action), "receipt" to id(filed.receipt)),
                "currency" to s("GBP"),
                "amount_minor" to number(1250),
                "refunded_on" to s("2026-12-10"),
            )
        if (totalChange) fields["changes"] = array(change("total_minor", number(5000), number(3750)))
        return phone.server.addAction("receipt.refund", JsonObject(fields))
    }

    private suspend fun plan(
        phone: InboxPhone,
        id: UUID,
    ): ListItem = checkNotNull(phone.allItems().firstOrNull { it.id == id }) { "no plan $id" }

    private suspend fun editPlan(
        phone: InboxPhone,
        id: UUID,
        change: (ListItem) -> ListItem,
    ) {
        val list = phone.allLists().first { list -> phone.itemsOf(list).any { it.id == id } }
        phone.repository.editItem(list, id, change)
    }

    private suspend fun receipt(
        phone: InboxPhone,
        id: UUID,
    ): Receipt = checkNotNull(phone.allReceipts().firstOrNull { it.id == id })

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

    private fun instant(text: String): Instant = Instant.parse(text)

    private fun key(id: UUID) = id.toString().lowercase()

    // MARK: Tests

    @Test
    fun `a guarded update applies only unchanged fields`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            editPlan(phone, trip.planIds[0]) { it.copy(notes = "Terminal 2") } // the person's own edit
            val action =
                update(
                    phone,
                    trip,
                    0,
                    listOf(change("title", s("BA 501 to Lisbon"), s("BA 501 (gate B7)")), change("place", s("Heathrow"), s("Heathrow T5"))),
                )

            val result = phone.applier.apply(phone.row(action))
            val outcome = result.outcome as? InboxApplyOutcome.Applied ?: error("${result.outcome}")
            assertTrue(
                outcome.acknowledged &&
                    phone.server.actions[action]?.state == "applied" &&
                    phone.server.actions[action]?.applied == emptyMap<String, String>(),
            )
            val flightPlan = plan(phone, trip.planIds[0])
            assertEquals("BA 501 (gate B7)", flightPlan.name)
            assertEquals("Terminal 2", flightPlan.notes)
            val report = assertNotNull(InboxReconcileReports(phone.prefs, ALICE).report(action))
            assertEquals(listOf("title"), report.applied[key(trip.planIds[0])])
            assertEquals(listOf("place"), report.kept[key(trip.planIds[0])])
        }

    @Test
    fun `the start and end move together`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            // A timed plan: both ends move.
            val timed =
                update(
                    phone,
                    trip,
                    0,
                    listOf(
                        change("starts_at", s("2026-12-20T09:30:00Z"), s("2026-12-20T11:00:00Z")),
                        change("ends_at", s("2026-12-20T12:45:00Z"), s("2026-12-20T14:15:00Z")),
                    ),
                )
            phone.applier.apply(phone.row(timed))
            val flightPlan = plan(phone, trip.planIds[0])
            assertTrue(flightPlan.startAt == instant("2026-12-20T11:00:00Z") && flightPlan.endAt == instant("2026-12-20T14:15:00Z"))

            // A day-only plan: the start day and the end day move; no time is invented.
            val days =
                update(
                    phone,
                    trip,
                    1,
                    listOf(
                        change("start_date", s("2026-12-20"), s("2026-12-21")),
                        change("end_date", s("2026-12-23"), s("2026-12-24")),
                    ),
                )
            phone.applier.apply(phone.row(days))
            val stay = plan(phone, trip.planIds[1])
            // The place stays as a line of the notes after the end-day line (iOS keeps it in `placeName`).
            assertTrue(
                stay.dayDate == "2026-12-21" && stay.notes == "Until 2026-12-24\nLisbon" && stay.startAt == null && stay.endAt == null,
            )
        }

    @Test
    fun `a start is kept whole when one part was edited`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            editPlan(phone, trip.planIds[0]) { it.copy(startAt = instant("2026-12-20T20:00:00Z")) } // the person moved it
            val action =
                update(
                    phone,
                    trip,
                    0,
                    listOf(change("starts_at", s("2026-12-20T09:30:00Z"), JsonNull), change("start_date", JsonNull, s("2026-12-20"))),
                )
            phone.applier.apply(phone.row(action))
            val flightPlan = plan(phone, trip.planIds[0])
            assertEquals(instant("2026-12-20T20:00:00Z"), flightPlan.startAt) // neither half moved
            val report = assertNotNull(InboxReconcileReports(phone.prefs, ALICE).report(action))
            assertTrue(report.kept[key(trip.planIds[0])] == listOf("starts_at", "start_date") && report.applied.isEmpty())
        }

    @Test
    fun `a cancel marks and never deletes`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            val payload =
                obj(
                    "new_ids" to obj(),
                    "target" to obj("action" to id(trip.actionId)),
                    "plans" to array(obj("id" to id(trip.planIds[0]), "title" to s("BA 501")), obj("id" to id(trip.planIds[1]))),
                    "refund" to obj("amount_minor" to number(12000), "currency" to s("GBP")),
                )
            val action = phone.server.addAction("trip.cancel_plans", payload)
            val result = phone.applier.apply(phone.row(action))
            assertTrue("${result.outcome}", result.outcome is InboxApplyOutcome.Applied)
            assertEquals(2, phone.allItems().size)
            assertTrue(plan(phone, trip.planIds[0]).isCrossedOut && plan(phone, trip.planIds[1]).isCrossedOut)
            assertEquals("BA 501 to Lisbon", plan(phone, trip.planIds[0]).name) // nothing else touched

            // Undo un-cancels, and only what the apply cancelled.
            val report = undo(phone, action)
            assertTrue(report.kept.isEmpty())
            assertTrue(!plan(phone, trip.planIds[0]).isCrossedOut && !plan(phone, trip.planIds[1]).isCrossedOut)
            assertEquals(2, phone.allItems().size)
        }

    @Test
    fun `a plan cancelled before stays cancelled after undo`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            editPlan(phone, trip.planIds[1]) { it.withCrossedOut(true, null, phone.now) } // the person crossed it out already
            val payload =
                obj(
                    "new_ids" to obj(),
                    "target" to obj("action" to id(trip.actionId)),
                    "plans" to array(obj("id" to id(trip.planIds[0])), obj("id" to id(trip.planIds[1]))),
                )
            val action = phone.server.addAction("trip.cancel_plans", payload)
            phone.applier.apply(phone.row(action))
            val report = assertNotNull(InboxReconcileReports(phone.prefs, ALICE).report(action))
            assertTrue(report.cancelled == listOf(key(trip.planIds[0])) && report.alreadyCancelled == listOf(key(trip.planIds[1])))
            undo(phone, action)
            assertFalse(plan(phone, trip.planIds[0]).isCrossedOut)
            assertTrue(plan(phone, trip.planIds[1]).isCrossedOut)
        }

    @Test
    fun `a refund adds a line and a guarded total`() =
        runTest {
            val phone = phone()
            val filed = filedReceipt(phone)
            val line = UUID.randomUUID()
            val action = refund(phone, filed, line)
            val result = phone.applier.apply(phone.row(action))
            val outcome = result.outcome as? InboxApplyOutcome.Applied ?: error("${result.outcome}")
            assertTrue(outcome.created == 1 && outcome.acknowledged)
            val receipt = phone.allReceipts().first()
            assertTrue(receipt.uniqueItems.size == 2 && abs(receipt.total - 37.5) < 0.001)
            val added = receipt.uniqueItems.first { it.id == line }
            assertTrue(abs(added.totalPrice + 12.5) < 0.001 && added.name == "Refund on 2026-12-10")
            assertEquals(
                listOf(key(line)),
                phone.server.actions[action]
                    ?.applied
                    ?.keys
                    ?.toList(),
            )

            // A total the person edited is kept; the line still goes in.
            val edited = filedReceipt(phone)
            phone.receipts.save(receipt(phone, edited.receipt).copy(total = 48.0))
            val second = refund(phone, edited)
            phone.applier.apply(phone.row(second))
            val other = receipt(phone, edited.receipt)
            assertTrue(other.uniqueItems.size == 2 && other.total == 48.0)
            assertEquals("kept", InboxReconcileReports(phone.prefs, ALICE).report(second)?.total)
        }

    @Test
    fun `undo restores only untouched fields`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            val action =
                update(
                    phone,
                    trip,
                    0,
                    listOf(change("title", s("BA 501 to Lisbon"), s("BA 501 (gate B7)")), change("place", s("Heathrow"), s("Heathrow T5"))),
                )
            phone.applier.apply(phone.row(action))
            editPlan(phone, trip.planIds[0]) { it.copy(name = "My flight home") } // edited after the apply

            val report = undo(phone, action)
            val flightPlan = plan(phone, trip.planIds[0])
            assertEquals("My flight home", flightPlan.name) // kept
            assertEquals("Heathrow", flightPlan.notes) // restored
            assertEquals(listOf(trip.planIds[0]), report.kept)
            assertNull(phone.applier.compensate(phone.row(action))) // once
        }

    @Test
    fun `undo of a refund removes its line and restores the total`() =
        runTest {
            val phone = phone()
            val filed = filedReceipt(phone)
            val line = UUID.randomUUID()
            val action = refund(phone, filed, line)
            phone.applier.apply(phone.row(action))
            val report = undo(phone, action)
            val receipt = phone.allReceipts().first()
            assertTrue(report.removed == listOf(line) && receipt.uniqueItems.size == 1 && abs(receipt.total - 50.0) < 0.001)

            // An edited line, or an edited total, stays.
            val again = filedReceipt(phone)
            val second = refund(phone, again, UUID.randomUUID())
            phone.applier.apply(phone.row(second))
            val target = receipt(phone, again.receipt)
            val renamed = target.items.map { if (it.totalPrice < 0) it.copy(name = "Refund (shop credit)") else it }
            phone.receipts.save(target.copy(total = 40.0, items = renamed))
            val kept = undo(phone, second)
            val after = receipt(phone, again.receipt)
            assertTrue(kept.removed.isEmpty() && kept.kept.size == 2 && after.uniqueItems.size == 2 && after.total == 40.0)
        }

    // Only what the target action made (P1-L1; iOS InboxReconcileApplyTests)

    @Test
    fun `an update naming a plan the target never made goes to review and touches nothing`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            val mine = phone.makeTrip("Mine", null, "2026-12-20", "2026-12-22", "BA 501 to Lisbon" to "OWN123")
            val foreign = phone.itemsOf(mine).first()
            val payload =
                obj(
                    "new_ids" to obj(),
                    "target" to obj("action" to id(trip.actionId)),
                    "plans" to
                        array(
                            obj("id" to id(foreign.id), "changes" to array(change("title", s("BA 501 to Lisbon"), s("Hijacked")))),
                        ),
                )
            val action = phone.server.addAction("trip.update_plans", payload)
            assertEquals(InboxApplyOutcome.SentToReview, phone.applier.apply(phone.row(action)).outcome)
            assertEquals("BA 501 to Lisbon", plan(phone, foreign.id).name)
            assertEquals(InboxReconcileWriter.NOT_THEIRS, InboxReconcileReports(phone.prefs, ALICE).report(action)?.review)
            assertFalse(phone.applier.hasMarker(action, ALICE))
            // A cancellation of it is held the same way.
            val cancel =
                phone.server.addAction(
                    "trip.cancel_plans",
                    obj("new_ids" to obj(), "target" to obj("action" to id(trip.actionId)), "plans" to array(obj("id" to id(foreign.id)))),
                )
            assertEquals(InboxApplyOutcome.SentToReview, phone.applier.apply(phone.row(cancel)).outcome)
            assertNull(plan(phone, foreign.id).crossedOutAt)
        }

    @Test
    fun `a target this device never recorded goes to review`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone, listOf(flight))
            InboxAppliedLedger(phone.prefs, ALICE).clear(trip.actionId)
            val action = update(phone, trip, 0, listOf(change("title", s("BA 501 to Lisbon"), s("BA 502"))))
            assertEquals(InboxApplyOutcome.SentToReview, phone.applier.apply(phone.row(action)).outcome)
            assertEquals("BA 501 to Lisbon", plan(phone, trip.planIds[0]).name)
        }

    @Test
    fun `a trip shared since the filing is never changed by itself`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone, listOf(flight))
            for (list in phone.allLists()) phone.lists.edit(list.key) { saveList(it.copy(isSharedRemotely = true)) }
            val action = update(phone, trip, 0, listOf(change("title", s("BA 501 to Lisbon"), s("BA 502"))))
            assertEquals(InboxApplyOutcome.SentToReview, phone.applier.apply(phone.row(action)).outcome)
            // The shared copy is either hidden from this account's view (plans gone) or seen and refused (not personal): held either way.
            val note = InboxReconcileReports(phone.prefs, ALICE).report(action)?.review
            assertTrue(note == InboxReconcileWriter.NOT_PERSONAL || note == InboxReconcileWriter.PLANS_GONE)
            assertFalse(phone.applier.hasMarker(action, ALICE))
            assertEquals(
                "BA 501 to Lisbon",
                phone
                    .allLists()
                    .flatMap { phone.itemsOf(it) }
                    .first { it.id == trip.planIds[0] }
                    .name,
            )
        }

    @Test
    fun `the writer itself skips what the target did not make whatever the payload says`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            val action = update(phone, trip, 1, listOf(change("title", s("Hotel Avenida"), s("Elsewhere"))))
            val parsed = InboxReconcilePayloads.parse(InboxActionKind.TRIP_UPDATE_PLANS, phone.row(action).payload)
            val writer = InboxReconcileWriter(phone.lists, phone.repository, phone.receipts, { phone.zone }, { phone.now })
            // Only the flight is allowed: the hotel's change is counted as missing and not written.
            val outcome = writer.write(parsed, setOf(key(trip.planIds[0])), ALICE)
            assertEquals(listOf(key(trip.planIds[1])), outcome.report.missing)
            assertTrue(outcome.report.applied.isEmpty())
            assertEquals("Hotel Avenida", plan(phone, trip.planIds[1]).name)
            // And with nothing allowed, nothing changes at all.
            assertTrue(
                writer
                    .write(parsed, emptySet(), ALICE)
                    .report.applied
                    .isEmpty(),
            )
            assertEquals("Hotel Avenida", plan(phone, trip.planIds[1]).name)
        }

    @Test
    fun `a refund naming another receipt goes to review`() =
        runTest {
            val phone = phone()
            val filed = filedReceipt(phone)
            val other = UUID.randomUUID()
            phone.receipts.save(Receipt(id = other, storeName = "Elsewhere", total = 10.0))
            val payload =
                obj(
                    "new_ids" to obj("line" to id()),
                    "target" to obj("action" to id(filed.action), "receipt" to id(other)),
                    "currency" to s("GBP"),
                    "amount_minor" to number(100),
                )
            val action = phone.server.addAction("receipt.refund", payload)
            assertEquals(InboxApplyOutcome.SentToReview, phone.applier.apply(phone.row(action)).outcome)
            val untouched = receipt(phone, other)
            assertTrue(untouched.items.isEmpty() && untouched.total == 10.0)
        }

    @Test
    fun `a missing target goes to review and nothing is recreated`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone, listOf(flight))
            for (item in phone.allItems()) {
                val list = phone.allLists().first { list -> phone.itemsOf(list).any { it.id == item.id } }
                phone.repository.deleteItem(list, item.id)
            }
            val action = update(phone, trip, 0, listOf(change("title", s("BA 501 to Lisbon"), s("BA 502"))))

            val result = phone.applier.apply(phone.row(action))
            assertEquals(InboxApplyOutcome.SentToReview, result.outcome)
            assertEquals("proposed", phone.server.actions[action]?.state)
            assertEquals(1, phone.server.count("inbox_claim_apply")) // the trip's own claim only
            assertTrue(phone.allItems().isEmpty() && !phone.applier.hasMarker(action, ALICE))
            val held = phone.row(action)
            assertEquals(InboxReconcileWriter.PLANS_GONE, InboxReconcileReports(phone.prefs, ALICE).report(action)?.review)
            assertTrue(InboxReconcileReports.holdsForReview(held.state, action, ALICE, phone.prefs))
        }

    @Test
    fun `a target not applied here leaves the action unclaimed`() =
        runTest {
            val phone = phone()
            val payload =
                obj(
                    "new_ids" to obj(),
                    "target" to obj("action" to id()),
                    "plans" to array(obj("id" to id(), "changes" to array(change("title", s("A"), s("B"))))),
                )
            val action = phone.server.addAction("trip.update_plans", payload)
            val result = phone.applier.apply(phone.row(action))
            assertEquals(InboxApplyOutcome.Ignored(InboxIgnoreReason.TARGET_NOT_APPLIED), result.outcome)
            assertTrue(phone.server.actions[action]?.state == "approved" && phone.server.calls.isEmpty())
        }

    @Test
    fun `a second apply is a no-op for the reconciling kinds`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            val action = update(phone, trip, 0, listOf(change("title", s("BA 501 to Lisbon"), s("BA 502"))))
            val row = phone.row(action)
            phone.applier.apply(row)
            editPlan(phone, trip.planIds[0]) { it.copy(name = "Mine") }
            val second = phone.applier.apply(row)
            assertEquals(InboxApplyOutcome.AlreadyApplied, second.outcome)
            assertEquals("Mine", plan(phone, trip.planIds[0]).name)

            val filed = filedReceipt(phone)
            val refundRow = phone.row(refund(phone, filed))
            phone.applier.apply(refundRow)
            val again = phone.applier.apply(refundRow)
            assertEquals(InboxApplyOutcome.AlreadyApplied, again.outcome)
            assertEquals(
                2,
                phone
                    .allReceipts()
                    .first()
                    .uniqueItems.size,
            )

            // Even a replay that reaches the writer (the marker lost) changes nothing: the line and the new value are done.
            val writer = InboxReconcileWriter(phone.lists, phone.repository, phone.receipts, { phone.zone }, { phone.now })
            val parsed = InboxReconcilePayloads.parse(InboxActionKind.RECEIPT_REFUND, refundRow.payload)
            val allowed = checkNotNull(InboxReconcileWriter.allowedIds(parsed, InboxAppliedLedger(phone.prefs, ALICE)))
            val outcome = writer.write(parsed, allowed, ALICE)
            assertTrue(outcome.created == 0 && outcome.already == 1)
            assertEquals(
                2,
                phone
                    .allReceipts()
                    .first()
                    .uniqueItems.size,
            )
        }

    @Test
    fun `a payload the server would refuse is refused here`() =
        runTest {
            val phone = phone()
            val trip = filedTrip(phone)
            val target = obj("action" to id(trip.actionId))
            val planId = id(trip.planIds[0])

            fun updating(
                vararg changes: JsonElement,
                extra: Pair<String, JsonElement>? = null,
            ): JsonElement =
                JsonObject(
                    linkedMapOf(
                        "new_ids" to obj(),
                        "target" to target,
                        "plans" to array(obj("id" to planId, "changes" to JsonArray(changes.toList()))),
                    ).also { if (extra != null) it[extra.first] = extra.second },
                )
            val bad: List<Pair<String, JsonElement>> =
                listOf(
                    "trip.update_plans" to updating(change("title", s("A"), s("A"))),
                    "trip.update_plans" to updating(change("title", s("A"), JsonNull)),
                    "trip.update_plans" to
                        updating(change("starts_at", JsonNull, s("2026-12-20T09:30:00Z")), change("start_date", JsonNull, s("2026-12-20"))),
                    "trip.update_plans" to updating(change("reference", s("A"), s("B"))),
                    "trip.update_plans" to updating(change("title", s("A"), s("B")), extra = "owner_id" to s("x")),
                    "trip.cancel_plans" to
                        obj("new_ids" to obj(), "target" to target, "plans" to array(obj("id" to planId), obj("id" to planId))),
                    "trip.cancel_plans" to
                        obj(
                            "new_ids" to obj(),
                            "target" to target,
                            "plans" to array(obj("id" to planId)),
                            "refund" to obj("amount_minor" to number(0), "currency" to s("GBP")),
                        ),
                    "receipt.refund" to
                        obj(
                            "new_ids" to obj("line" to id()),
                            "target" to obj("action" to id()),
                            "currency" to s("GBP"),
                            "amount_minor" to number(100),
                        ),
                    "receipt.refund" to
                        obj(
                            "new_ids" to obj("line" to id()),
                            "target" to obj("action" to id(), "receipt" to id()),
                            "currency" to s("gbp"),
                            "amount_minor" to number(100),
                        ),
                    "receipt.refund" to
                        obj(
                            "new_ids" to obj("line" to id()),
                            "target" to obj("action" to id(), "receipt" to id()),
                            "currency" to s("GBP"),
                            "amount_minor" to number(100),
                            "changes" to array(change("total_minor", number(100), number(100))),
                        ),
                )
            for ((kind, payload) in bad) {
                val action = phone.server.addAction(kind, payload)
                val result = phone.applier.apply(phone.row(action))
                assertTrue("$kind was not refused: ${result.outcome}", result.outcome is InboxApplyOutcome.InvalidPayload)
                assertEquals("approved", phone.server.actions[action]?.state)
            }
        }

    // MARK: The guard equals the server's

    @Test
    fun `the Kotlin guard equals applyGuarded on shared cases`() {
        val root = Json.parseToJsonElement(sharedCases().readText()).jsonObject
        val apply = root.getValue("apply").jsonArray
        val compensate = root.getValue("compensate").jsonArray
        assertTrue(apply.size >= 10 && compensate.size >= 5)

        fun value(element: JsonElement?): InboxGuard.Value? {
            val primitive = element as? JsonPrimitive ?: return null
            if (element is JsonNull) return null
            return if (primitive.isString) {
                InboxGuard.Value.Text(
                    primitive.content,
                )
            } else {
                primitive.longOrNull?.let { InboxGuard.Value.Number(it) }
            }
        }

        fun record(element: JsonElement?): Map<String, InboxGuard.Value> =
            (element as? JsonObject).orEmpty().mapNotNull { (key, raw) -> value(raw)?.let { key to it } }.toMap()

        fun strings(element: JsonElement?): List<String> = (element as JsonArray).map { it.jsonPrimitive.content }

        fun changes(row: JsonObject): List<InboxGuard.Change> =
            row.getValue("changes").jsonArray.map {
                val change = it.jsonObject
                InboxGuard.Change(change.getValue("field").jsonPrimitive.content, value(change["from"]), value(change["to"]))
            }
        for (element in apply) {
            val row = element.jsonObject
            val name = row.getValue("name").jsonPrimitive.content
            val expect = row.getValue("expect").jsonObject
            val out = InboxGuard.apply(record(row["record"]), changes(row))
            assertEquals(name, record(expect["record"]), out.record)
            assertEquals(name, strings(expect["applied"]), out.applied)
            assertEquals(name, strings(expect["already"]), out.already)
            assertEquals(name, strings(expect["kept"]), out.kept)
        }
        for (element in compensate) {
            val row = element.jsonObject
            val name = row.getValue("name").jsonPrimitive.content
            val expect = row.getValue("expect").jsonObject
            val out = InboxGuard.compensate(record(row["record"]), changes(row))
            assertEquals(name, record(expect["record"]), out.record)
            assertEquals(name, strings(expect["restored"]), out.restored)
            assertEquals(name, strings(expect["kept"]), out.kept)
        }
    }

    /** `supabase/tests/inbox-reconcile-guard-cases.json`, found above the test's folder (never copied). */
    private fun sharedCases(): File {
        var dir: File? = File(System.getProperty("user.dir").orEmpty()).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "supabase/tests/inbox-reconcile-guard-cases.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("supabase/tests/inbox-reconcile-guard-cases.json not found above ${System.getProperty("user.dir")}")
    }
}
