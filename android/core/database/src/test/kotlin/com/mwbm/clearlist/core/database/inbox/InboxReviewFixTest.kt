package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxApplyOutcome
import com.mwbm.clearlist.core.data.inbox.InboxFingerprint
import com.mwbm.clearlist.core.data.inbox.InboxPayloadException
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxUndoReport
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * The slice security review's fixes on the device (S1-15b; iOS `InboxReviewFixTests`, in InboxApplierTests.swift, under the same
 * names): undo markers survive a relaunch, a reused trip id is looked up, undo touches only what this device recorded, the strict
 * payload check, a huge receipt count never traps.
 */
@RunWith(AndroidJUnit4::class)
class InboxReviewFixTest {
    private val phones = mutableListOf<InboxPhone>()

    private fun TestScope.phone(): InboxPhone = InboxPhone(this).also { phones += it }

    @After
    fun close() {
        phones.forEach { it.db.close() }
    }

    private fun linkPayload() =
        obj(
            "new_ids" to obj("item" to uuidString()),
            "url" to text("https://example.com/a"),
            "title" to text("A page"),
        )

    private suspend fun undo(
        phone: InboxPhone,
        id: UUID,
    ): InboxUndoReport? {
        phone.api.undo(
            id,
            phone.server.actions
                .getValue(id)
                .version,
        )
        return phone.applier.compensate(phone.row(id))
    }

    // S1-M3

    @Test
    fun `undo still works after the launch prune of companion markers`() =
        runTest {
            val phone = phone()
            val id = phone.server.addAction("list.add_link", linkPayload())
            phone.applier.apply(phone.row(id))
            assertEquals(1, phone.allItems().size)
            // The companion queue prunes every marker of the scope it can compare exactly; Smart Inbox markers are not its.
            val dao = phone.db.appliedInboxOperationDao()
            assertTrue(dao.applied(ALICE, listOf(id)).isEmpty())
            dao.delete(ALICE, listOf(id))
            assertTrue(phone.applier.hasMarker(id, ALICE))
            val report = assertNotNull(undo(phone, id))
            assertEquals(1, report.removed.size)
            assertTrue(phone.allItems().isEmpty())
        }

    // S1-M4

    @Test
    fun `a reused trip id joins the existing personal trip`() =
        runTest {
            val phone = phone()
            // Nothing else would match it: other place, other dates.
            val trip = phone.makeTrip("Old plans", "Elsewhere", "2030-01-01", "2030-01-05")
            val fixture = tripAction(listOf(flightPlan))
            val payload =
                JsonObject(
                    fixture.payload +
                        (
                            "new_ids" to
                                obj("trip" to uuidString(trip.id), "plans" to array(*fixture.planIds.map { uuidString(it) }.toTypedArray()))
                        ),
                )
            val id = phone.server.addAction("trip.add_plans", payload)
            phone.applier.apply(phone.row(id))
            assertEquals(1, phone.allLists().size)
            assertEquals(1, phone.itemsOf(trip).size)
        }

    @Test
    fun `the reused id of a shared or archived trip never makes a duplicate`() =
        runTest {
            for (variant in listOf("shared", "archived")) {
                val phone = phone()
                val old =
                    phone.makeTrip("Lisbon", "Lisbon", "2026-12-19", "2026-12-24") { trip ->
                        if (variant == "shared") {
                            trip.copy(
                                isSharedRemotely = true,
                                sharedAccountScope = ALICE,
                                shareRole = com.mwbm.clearlist.core.model.ShareRole.OWNER,
                                shareOwnerId = "x",
                            )
                        } else {
                            trip.copy(isArchived = true)
                        }
                    }
                val fixture = tripAction(listOf(flightPlan))
                val payload =
                    JsonObject(
                        fixture.payload +
                            (
                                "new_ids" to
                                    obj(
                                        "trip" to uuidString(old.id),
                                        "plans" to array(*fixture.planIds.map { uuidString(it) }.toTypedArray()),
                                    )
                            ),
                    )
                val id = phone.server.addAction("trip.add_plans", payload)
                phone.applier.apply(phone.row(id))
                val lists = phone.allLists()
                assertEquals(variant, 2, lists.size)
                assertEquals("$variant: two trips share one id", 2, lists.map { it.id }.toSet().size)
                assertTrue(variant, phone.itemsOf(old).isEmpty())
                assertEquals(variant, "applied", phone.server.actions[id]?.state)
                // The trip made under a fresh id isn't one of the server's ids, so it is not acknowledged.
                assertFalse(
                    variant,
                    phone.server.actions[id]
                        ?.applied
                        ?.keys
                        ?.contains(old.id.toString()) == true,
                )
            }
        }

    // S1-L4

    @Test
    fun `a huge receipt quantity is clamped and never traps`() =
        runTest {
            assertEquals(99_999, InboxPayloads.clampedQuantity(1e300))
            assertEquals(99_999, InboxPayloads.clampedQuantity(Double.MAX_VALUE))
            assertTrue(InboxPayloads.clampedQuantity(Double.POSITIVE_INFINITY) == 1 && InboxPayloads.clampedQuantity(Double.NaN) == 1)
            assertTrue(
                InboxPayloads.clampedQuantity(0.2) == 1 &&
                    InboxPayloads.clampedQuantity(2.5) == 3 &&
                    InboxPayloads.clampedQuantity(null) == 1,
            )
            val phone = phone()
            val payload =
                obj(
                    "new_ids" to obj("receipt" to uuidString(), "items" to array(uuidString())),
                    "merchant" to text("Shop"),
                    "purchased_on" to text("2026-12-17"),
                    "currency" to text("GBP"),
                    "total_minor" to number(300),
                    "items" to array(obj("name" to text("Gum"), "quantity" to JsonPrimitive(1e300), "total_minor" to number(300))),
                )
            // P1-I3 (S2-18): the applier now refuses what CONTRACT section 8 refuses, as iOS does, so a count outside 1 to 999 is refused
            // before anything is written, not clamped to 99,999. It still never traps (the readers above stay clamped for stored data).
            val id = phone.server.addAction("receipt.create", payload)
            val result = phone.applier.apply(phone.row(id))
            assertIs<InboxApplyOutcome.InvalidPayload>(result.outcome, "${result.outcome}")
            assertTrue(phone.allReceipts().isEmpty())
        }

    // S1-L5

    @Test
    fun `undo only removes what this device recorded for the action`() =
        runTest {
            val phone = phone()
            val id = phone.server.addAction("list.add_link", linkPayload())
            phone.applier.apply(phone.row(id))
            // Records of the person's own that a faulty server names in `applied_ids`, with fingerprints that match.
            val list = phone.repository.createList(ClearList(name = "Mine"))
            val mine = ListItem(name = "Mine", sortOrder = 0)
            phone.repository.addItem(list, mine)
            val receipt = Receipt(storeName = "Mine", receiptDate = Instant.now(), total = 1.0, currency = "GBP")
            phone.receipts.save(receipt)
            val action = phone.server.actions.getValue(id)
            action.applied = checkNotNull(action.applied) +
                mapOf(
                    mine.id.toString() to InboxFingerprint.link(mine),
                    receipt.id.toString() to InboxFingerprint.receipt(receipt),
                )

            val report = assertNotNull(undo(phone, id))
            assertEquals(1, report.removed.size)
            assertTrue(mine.id !in report.removed && receipt.id !in report.removed)
            assertEquals(listOf(mine.id), phone.allItems().map { it.id })
            assertEquals(1, phone.allReceipts().size)
        }

    // S1-L6

    @Test
    fun `the device refuses fields the contract does not know`() {
        val item = uuidString()
        val url = text("https://example.com/")
        assertFailsWith<InboxPayloadException> { InboxPayloads.link(obj("new_ids" to obj("item" to item, "extra" to item), "url" to url)) }
        assertFailsWith<InboxPayloadException> { InboxPayloads.link(obj("new_ids" to obj("item" to item), "url" to url, "x" to number(1))) }
        assertFailsWith<InboxPayloadException> {
            InboxPayloads.link(
                obj(
                    "new_ids" to obj("item" to item),
                    "url" to url,
                    "createdBy" to text("x"),
                ),
            )
        }
        val plan = JsonObject(flightPlan + ("colour" to text("red")))
        assertFailsWith<InboxPayloadException> { InboxPayloads.trip(tripAction(listOf(plan)).payload) }
        assertFailsWith<InboxPayloadException> {
            InboxPayloads.trip(
                tripAction(
                    listOf(flightPlan),
                    obj(
                        "title" to text("T"),
                        "colour" to text("red"),
                    ),
                ).payload,
            )
        }
        val line =
            obj(
                "new_ids" to obj("receipt" to uuidString(), "items" to array(uuidString())),
                "merchant" to text("S"),
                "purchased_on" to text("2026-12-17"),
                "currency" to text("GBP"),
                "total_minor" to number(1),
                "items" to array(obj("name" to text("A"), "total_minor" to number(1), "sku" to text("9"))),
            )
        assertFailsWith<InboxPayloadException> { InboxPayloads.receipt(line) }
        val recipe =
            obj(
                "new_ids" to obj("recipe" to uuidString()),
                "title" to text("T"),
                "ingredients" to array(),
                "steps" to array(),
                "suggested_items" to array(obj("name" to text("a"), "status" to text("on_list"), "aisle" to text("3"))),
            )
        assertFailsWith<InboxPayloadException> { InboxPayloads.recipe(recipe) }
        // A fraction-of-a-second timestamp has at most three digits.
        val long = JsonObject(flightPlan + ("starts_at" to text("2026-12-20T09:30:00.123456Z")))
        assertFailsWith<InboxPayloadException> { InboxPayloads.trip(tripAction(listOf(long)).payload) }
        assertTrue(InboxPayloads.validate("expense.create", obj("new_ids" to obj())) != null)
    }
}
