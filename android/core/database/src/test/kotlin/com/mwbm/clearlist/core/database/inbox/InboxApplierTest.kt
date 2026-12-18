package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxApplyOutcome
import com.mwbm.clearlist.core.data.inbox.InboxFingerprint
import com.mwbm.clearlist.core.data.inbox.InboxIgnoreReason
import com.mwbm.clearlist.core.data.inbox.InboxPayloadException
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxPendingAcks
import com.mwbm.clearlist.core.data.inbox.InboxSuggestedItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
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
 * The Smart Inbox applier (iOS InboxApplierTests, ClearlistTests/InboxApplierTests.swift, under the same names) against the fake
 * device RPCs: exactly-once apply, undo by fingerprint, another account's rows, untimed date-only plans, duplicate booking
 * references and ambiguous personal trips, over Room with the real repositories. Nothing touches the network.
 */
@RunWith(AndroidJUnit4::class)
class InboxApplierTest {
    private val phones = mutableListOf<InboxPhone>()

    private fun TestScope.phone(): InboxPhone = InboxPhone(this).also { phones += it }

    @After
    fun close() {
        phones.forEach { it.db.close() }
    }

    private fun lower(id: UUID) = id.toString().lowercase()

    @Test
    fun `a second apply is a no op`() =
        runTest {
            val phone = phone()
            val fixture = tripAction(listOf(flightPlan, hotelPlan))
            val id = phone.server.addAction("trip.add_plans", fixture.payload)
            val row = phone.row(id)

            val first = phone.applier.apply(row)
            val outcome = assertIs<InboxApplyOutcome.Applied>(first.outcome, "not applied: ${first.outcome}")
            // The trip and two plans.
            assertTrue(outcome.created == 3 && outcome.acknowledged)
            assertTrue(phone.allItems().size == 2 && phone.allLists().size == 1)
            assertEquals("applied", phone.server.actions[id]?.state)
            assertEquals(
                (listOf(fixture.tripId) + fixture.planIds).map(::lower).toSet(),
                phone.server.actions[id]
                    ?.applied
                    ?.keys,
            )
            assertTrue(phone.applier.hasMarker(id, ALICE))

            // The same row again (a stale poll, a second foreground): nothing is written.
            val second = phone.applier.apply(row)
            assertEquals(InboxApplyOutcome.AlreadyApplied, second.outcome)
            assertTrue(phone.allItems().size == 2 && phone.allLists().size == 1)
            assertEquals(1, phone.markerCount())
        }

    @Test
    fun `a lost ack is sent later without writing again`() =
        runTest {
            val phone = phone()
            val id =
                phone.server.addAction(
                    "list.add_link",
                    obj(
                        "new_ids" to obj("item" to uuidString()),
                        "url" to text("https://example.com/a"),
                        "title" to text("A page"),
                    ),
                )
            val row = phone.row(id)
            phone.server.failures["inbox_ack_applied"] = 503 to "{}"
            val first = phone.applier.apply(row)
            val outcome = assertIs<InboxApplyOutcome.Applied>(first.outcome)
            assertFalse(outcome.acknowledged)
            assertEquals("applying", phone.server.actions[id]?.state)
            assertEquals(1, InboxPendingAcks(phone.prefs, ALICE).applied(id)?.size)

            val again = phone.applier.apply(phone.row(id))
            assertEquals(InboxApplyOutcome.AlreadyApplied, again.outcome)
            assertEquals("applied", phone.server.actions[id]?.state)
            // The saved map, not `{}`.
            assertEquals(
                1,
                phone.server.actions[id]
                    ?.applied
                    ?.size,
            )
            assertEquals(1, phone.allItems().size)
            assertNull(InboxPendingAcks(phone.prefs, ALICE).applied(id))
        }

    @Test
    fun `an undo keeps records the person edited`() =
        runTest {
            val phone = phone()
            val fixture = tripAction(listOf(flightPlan, hotelPlan))
            val id = phone.server.addAction("trip.add_plans", fixture.payload)
            phone.applier.apply(phone.row(id))
            val trip = phone.allLists().single()
            phone.repository.editItem(trip, fixture.planIds[0]) { it.copy(name = "BA 501 (moved to the evening)") }

            // The server records the intent; this device compensates.
            val reply =
                phone.api.undo(
                    id,
                    phone.server.actions
                        .getValue(id)
                        .version,
                )
            assertEquals("undone", reply.action.state)
            val undone = phone.row(id)
            val report = assertNotNull(phone.applier.compensate(undone))

            assertTrue(fixture.planIds[0] in report.kept)
            assertTrue(fixture.planIds[1] in report.removed)
            // The trip still holds the edited plan, so it stays too.
            assertTrue(fixture.tripId in report.kept)
            assertEquals(listOf(fixture.planIds[0]), phone.allItems().map { it.id })
            assertEquals(1, phone.allLists().size)
            assertTrue(phone.applier.hasMarker(UUID.fromString(undone.undoId!!), ALICE))
            // Compensating twice does nothing more.
            assertNull(phone.applier.compensate(undone))
        }

    @Test
    fun `an undo removes what is unchanged`() =
        runTest {
            val phone = phone()
            val fixture = tripAction(listOf(flightPlan))
            val id = phone.server.addAction("trip.add_plans", fixture.payload)
            phone.applier.apply(phone.row(id))
            phone.api.undo(
                id,
                phone.server.actions
                    .getValue(id)
                    .version,
            )
            val report = assertNotNull(phone.applier.compensate(phone.row(id)))
            assertTrue(report.kept.isEmpty() && report.removed.size == 2)
            assertTrue(phone.allItems().isEmpty() && phone.allLists().isEmpty())
        }

    @Test
    fun `another accounts actions are ignored`() =
        runTest {
            val phone = phone()
            val id = phone.server.addAction("list.add_link", linkPayload())
            val foreign = phone.row(id, scope = BOB)
            val results = phone.applier.process(listOf(foreign))
            assertEquals(listOf<InboxApplyOutcome>(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT)), results.map { it.outcome })
            assertTrue(phone.server.calls.isEmpty())
            assertTrue(phone.allItems().isEmpty() && phone.markerCount() == 0)
            val direct = phone.applier.apply(foreign)
            assertEquals(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT), direct.outcome)
            // Signed out: nothing applies for anyone.
            phone.account = "guest"
            val signedOut = phone.applier.apply(phone.row(id, scope = "guest"))
            assertEquals(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT), signedOut.outcome)
            assertTrue(phone.server.calls.isEmpty())
        }

    @Test
    fun `a marker is per account`() =
        runTest {
            val phone = phone()
            val id = phone.server.addAction("list.add_link", linkPayload())
            phone.applier.apply(phone.row(id))
            assertTrue(phone.applier.hasMarker(id, ALICE) && !phone.applier.hasMarker(id, BOB))
        }

    @Test
    fun `a date only plan stays untimed`() =
        runTest {
            val phone = phone()
            val fixture = tripAction(listOf(hotelPlan))
            val id = phone.server.addAction("trip.add_plans", fixture.payload)
            phone.applier.apply(phone.row(id))
            val plan = phone.allItems().single()
            assertTrue(plan.startAt == null && plan.endAt == null)
            assertEquals("2026-12-20", plan.dayDate)
            assertEquals("HTL-99", plan.bookingRef)
            assertEquals(fixture.planIds[0], plan.id)
            val trip = phone.allLists().single()
            assertTrue(trip.id == fixture.tripId && trip.isItinerary && trip.name == "Lisbon")
            assertTrue(trip.eventDate != null && trip.eventPlace == "Lisbon")
        }

    @Test
    fun `a timed plan keeps its instant and day`() =
        runTest {
            val phone = phone()
            val id = phone.server.addAction("trip.add_plans", tripAction(listOf(flightPlan)).payload)
            phone.applier.apply(phone.row(id))
            val plan = phone.allItems().single()
            assertEquals(Instant.parse("2026-12-20T09:30:00Z"), plan.startAt)
            assertEquals(Instant.parse("2026-12-20T12:45:00Z"), plan.endAt)
            assertEquals("2026-12-20", plan.dayDate)
        }

    @Test
    fun `a duplicate booking reference is skipped`() =
        runTest {
            val phone = phone()
            phone.makeTrip("Portugal", "Lisbon", "2026-12-19", "2026-12-24", "BA 501" to "qx7 rtz")
            val id = phone.server.addAction("trip.add_plans", tripAction(listOf(flightPlan)).payload)
            val result = phone.applier.apply(phone.row(id))
            val outcome = assertIs<InboxApplyOutcome.Applied>(result.outcome, "${result.outcome}")
            assertTrue(outcome.created == 0 && outcome.duplicatesSkipped == 1 && outcome.acknowledged)
            assertTrue(phone.allItems().size == 1 && phone.allLists().size == 1)
            assertTrue(phone.server.actions[id]?.state == "applied" && phone.server.actions[id]?.applied == emptyMap<String, String>())
        }

    @Test
    fun `one clear matching trip is used`() =
        runTest {
            val phone = phone()
            val trip = phone.makeTrip("Lisbon break", "Lisbon, Portugal", "2026-12-19", "2026-12-24")
            phone.makeTrip("Paris", "Paris", "2026-12-19", "2026-12-24")
            val fixture = tripAction(listOf(flightPlan, hotelPlan))
            val id = phone.server.addAction("trip.add_plans", fixture.payload)
            phone.applier.apply(phone.row(id))
            assertEquals(2, phone.allLists().size)
            assertEquals(2, phone.itemsOf(trip).size)
            // The trip was not created, so it is not among the records the apply inserted.
            assertFalse(
                phone.server.actions[id]
                    ?.applied
                    ?.keys
                    ?.contains(lower(fixture.tripId)) == true,
            )
        }

    @Test
    fun `a reference match beats dates`() =
        runTest {
            val phone = phone()
            val holder = phone.makeTrip("Elsewhere", null, "2027-03-01", "2027-03-05", "Booked flight" to "QX7RTZ")
            phone.makeTrip("Lisbon", "Lisbon", "2026-12-19", "2026-12-24")
            val id = phone.server.addAction("trip.add_plans", tripAction(listOf(flightPlan, hotelPlan)).payload)
            phone.applier.apply(phone.row(id))
            // The flight is a duplicate; the hotel joins the trip that holds the flight's reference.
            assertEquals(2, phone.itemsOf(holder).size)
            assertEquals(2, phone.allLists().size)
        }

    @Test
    fun `several matching personal trips go to review without guessing`() =
        runTest {
            val phone = phone()
            phone.makeTrip("Lisbon weekend", "Lisbon", "2026-12-19", "2026-12-22")
            phone.makeTrip("Lisbon with family", "Lisbon", "2026-12-21", "2026-12-28")
            val id = phone.server.addAction("trip.add_plans", tripAction(listOf(flightPlan)).payload)
            val result = phone.applier.apply(phone.row(id))
            assertEquals(InboxApplyOutcome.SentToReview, result.outcome)
            assertEquals(listOf("inbox_decide"), phone.server.names)
            assertEquals(
                "needs_review",
                phone.server
                    .bodies("inbox_decide")
                    .first()["p_decision"]
                    ?.jsonPrimitive
                    ?.content,
            )
            assertEquals("proposed", phone.server.actions[id]?.state)
            assertTrue(phone.allItems().isEmpty() && phone.allLists().size == 2)
            assertEquals(0, phone.markerCount())
        }

    @Test
    fun `a shared trip is never a match`() =
        runTest {
            val phone = phone()
            phone.makeTrip("Lisbon", "Lisbon", "2026-12-19", "2026-12-24") {
                it.copy(isSharedRemotely = true, sharedAccountScope = ALICE, shareRole = ShareRole.OWNER, shareOwnerId = "x")
            }
            val id = phone.server.addAction("trip.add_plans", tripAction(listOf(flightPlan)).payload)
            phone.applier.apply(phone.row(id))
            val shared = phone.allLists().first { it.isSharedRemotely }
            assertTrue(phone.itemsOf(shared).isEmpty())
            // A private trip was made.
            assertEquals(2, phone.allLists().size)
        }

    // P1-I3: the applier refuses what CONTRACT section 8 refuses; a line count is not clamped to 99,999.
    @Test
    fun `a receipt line count outside 1 to 999 is refused not clamped`() =
        runTest {
            val phone = phone()
            val payload =
                obj(
                    "new_ids" to obj("receipt" to uuidString(), "items" to array(uuidString())),
                    "merchant" to text("Corner Shop"),
                    "purchased_on" to text("2026-12-17"),
                    "currency" to text("GBP"),
                    "total_minor" to number(650),
                    "items" to array(obj("name" to text("Milk"), "quantity" to number(5000), "total_minor" to number(650))),
                )
            val id = phone.server.addAction("receipt.create", payload)
            val result = phone.applier.apply(phone.row(id))
            assertIs<InboxApplyOutcome.InvalidPayload>(result.outcome, "${result.outcome}")
            assertTrue(phone.allReceipts().isEmpty())
        }

    @Test
    fun `receipt create writes one receipt with its lines`() =
        runTest {
            val phone = phone()
            val receiptId = UUID.randomUUID()
            val lines = listOf(UUID.randomUUID(), UUID.randomUUID())
            val payload =
                obj(
                    "new_ids" to obj("receipt" to uuidString(receiptId), "items" to array(*lines.map { uuidString(it) }.toTypedArray())),
                    "merchant" to text("Corner Shop"),
                    "purchased_on" to text("2026-12-17"),
                    "currency" to text("GBP"),
                    "total_minor" to number(650),
                    "items" to
                        array(
                            obj("name" to text("Milk"), "quantity" to number(2), "total_minor" to number(300)),
                            obj("name" to text("Bread"), "total_minor" to number(350)),
                        ),
                )
            val id = phone.server.addAction("receipt.create", payload)
            phone.applier.apply(phone.row(id))
            val receipt = phone.allReceipts().single()
            assertTrue(receipt.id == receiptId && receipt.storeName == "Corner Shop" && receipt.currency == "GBP")
            assertEquals(6.5, receipt.total, 0.0001)
            assertTrue(receipt.uniqueItems.size == 2 && receipt.uniqueItems.map { it.id }.toSet() == lines.toSet())
            val milk = receipt.uniqueItems.first { it.name == "Milk" }
            assertTrue(milk.quantity == 2)
            assertEquals(1.5, milk.unitPrice, 0.0001)
            phone.applier.apply(phone.row(id))
            assertEquals(1, phone.allReceipts().size)
            assertEquals(
                2,
                phone
                    .allReceipts()
                    .single()
                    .uniqueItems.size,
            )
        }

    @Test
    fun `recipe create remarks suggestions against the actual lists`() =
        runTest {
            val phone = phone()
            val groceries =
                phone.repository.createList(
                    ClearList(name = "Groceries"),
                    listOf(ListItem(name = "Milk"), ListItem(name = "Flour", isChecked = true, sortOrder = 1)),
                )
            val recipeId = UUID.randomUUID()
            // The server's marks are only a hint: it said flour is on a list and milk is not.
            val payload =
                obj(
                    "new_ids" to obj("recipe" to uuidString(recipeId)),
                    "title" to text("Pancakes"),
                    "source_url" to text("https://recipes.example/pancakes"),
                    "servings" to number(4),
                    "ingredients" to array(text("200g flour"), text("300ml milk")),
                    "steps" to array(text("Whisk."), text("Fry.")),
                    "suggested_items" to
                        array(
                            obj("name" to text("Flour"), "status" to text("on_list")),
                            obj("name" to text("milk"), "status" to text("not_on_list")),
                            obj("name" to text("Eggs"), "status" to text("not_on_list")),
                        ),
                )
            val id = phone.server.addAction("recipe.create", payload)
            val result = phone.applier.apply(phone.row(id))
            val outcome = assertIs<InboxApplyOutcome.Applied>(result.outcome, "${result.outcome}")
            assertEquals(
                listOf(
                    InboxSuggestedItem("Flour", InboxSuggestedItem.Status.NOT_ON_LIST),
                    InboxSuggestedItem("milk", InboxSuggestedItem.Status.ON_LIST),
                    InboxSuggestedItem("Eggs", InboxSuggestedItem.Status.NOT_ON_LIST),
                ),
                outcome.suggestions,
            )
            val recipe = phone.allRecipes().single()
            assertTrue(recipe.id == recipeId && recipe.name == "Pancakes" && recipe.servings == "4")
            assertEquals("https://recipes.example/pancakes", recipe.sourceUrl)
            // Nothing was added to any list.
            assertEquals(2, phone.itemsOf(groceries).size)
        }

    @Test
    fun `a recipe with the same source is not imported twice`() =
        runTest {
            val phone = phone()
            phone.recipes.save(
                com.mwbm.clearlist.core.model.Recipe(
                    name = "Pancakes",
                    sourceUrl = "https://recipes.example/pancakes/",
                    ingredients = listOf("flour"),
                ),
            )
            val payload =
                obj(
                    "new_ids" to obj("recipe" to uuidString()),
                    "title" to text("Pancakes again"),
                    "source_url" to text("https://recipes.example/pancakes"),
                    "ingredients" to array(text("flour")),
                    "steps" to array(),
                )
            val id = phone.server.addAction("recipe.create", payload)
            val result = phone.applier.apply(phone.row(id))
            val outcome = assertIs<InboxApplyOutcome.Applied>(result.outcome, "${result.outcome}")
            assertTrue(outcome.created == 0 && outcome.duplicatesSkipped == 1 && phone.allRecipes().size == 1)
        }

    @Test
    fun `list add link uses the hinted list else saved links`() =
        runTest {
            val phone = phone()
            val ideas = phone.repository.createList(ClearList(name = "Gift Ideas"))
            val hinted =
                linkPayload("title" to text("A mug"), "list_hint" to text("gift ideas")).let {
                    JsonObject(
                        it + ("url" to text("https://example.com/mug")),
                    )
                }
            val plain = obj("new_ids" to obj("item" to uuidString()), "url" to text("https://example.com/other"))
            phone.applier.apply(phone.row(phone.server.addAction("list.add_link", hinted)))
            phone.applier.apply(phone.row(phone.server.addAction("list.add_link", plain)))
            val mug = phone.itemsOf(ideas)
            assertTrue(mug.map { it.name } == listOf("A mug") && mug.first().link == "https://example.com/mug")
            val saved = phone.allLists().first { it.name == InboxApplier.SAVED_LINKS_NAME }
            assertEquals(listOf("example.com"), phone.itemsOf(saved).map { it.name })
        }

    @Test
    fun `typed drafts are never applied`() =
        runTest {
            val phone = phone()
            for (kind in listOf("budget.expense", "place.save", "reminder.suggest")) {
                val id = phone.server.addAction(kind, obj("anything" to JsonPrimitive(true)))
                val result = phone.applier.apply(phone.row(id))
                assertEquals(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPLICABLE), result.outcome)
            }
            assertTrue(phone.server.calls.isEmpty() && phone.markerCount() == 0)
        }

    @Test
    fun `a proposal is not applied`() =
        runTest {
            val phone = phone()
            val id = phone.server.addAction("list.add_link", linkPayload(), state = "proposed")
            val result = phone.applier.apply(phone.row(id))
            assertTrue(result.outcome == InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPROVED) && phone.server.calls.isEmpty())
        }

    @Test
    fun `a bad payload is refused before any claim`() =
        runTest {
            val phone = phone()
            // A plan with a time and a date for the same end.
            val bad =
                obj(
                    "new_ids" to obj("plans" to array(uuidString())),
                    "plans" to
                        array(
                            obj(
                                "kind" to text("hotel"),
                                "title" to text("X"),
                                "starts_at" to text("2026-12-20T09:00:00Z"),
                                "start_date" to text("2026-12-20"),
                            ),
                        ),
                )
            val id = phone.server.addAction("trip.add_plans", bad)
            val result = phone.applier.apply(phone.row(id))
            assertIs<InboxApplyOutcome.InvalidPayload>(result.outcome, "${result.outcome}")
            assertTrue(phone.server.calls.isEmpty())
        }

    @Test
    fun `fingerprints fit the contract`() {
        val fingerprint = InboxFingerprint.make(listOf("a", "b"))
        assertTrue(fingerprint.length <= 128 && fingerprint.startsWith("i1:"))
        assertTrue(fingerprint.all { it.code < 128 && (it.isLetterOrDigit() || it in ":+/=_.-") })
        assertTrue(fingerprint == InboxFingerprint.make(listOf("a", "b")) && fingerprint != InboxFingerprint.make(listOf("a", "c")))
    }

    // MARK: Payload reading

    @Test
    fun `payload reader matches the contract rules`() {
        val ok = tripAction(listOf(flightPlan, hotelPlan)).payload
        val trip = InboxPayloads.trip(ok)
        assertTrue(trip.plans.size == 2 && trip.newTrip?.title == "Lisbon" && trip.plans[1].startsAt == null)
        assertTrue(
            InboxPayloads.isValidDay("2028-02-29") && !InboxPayloads.isValidDay("2027-02-29") && !InboxPayloads.isValidDay("2026-12-1"),
        )
        // new_trip without new_ids.trip.
        val broken = JsonObject(ok + ("new_ids" to obj("plans" to ok.getValue("new_ids").let { (it as JsonObject).getValue("plans") })))
        assertFailsWith<InboxPayloadException> { InboxPayloads.trip(broken) }
        assertFailsWith<InboxPayloadException> {
            InboxPayloads.link(
                obj(
                    "new_ids" to obj("item" to uuidString()),
                    "url" to text("ftp://example.com"),
                ),
            )
        }
        assertFailsWith<InboxPayloadException> {
            InboxPayloads.recipe(
                obj(
                    "new_ids" to obj("recipe" to uuidString()),
                    "title" to text("T"),
                    "servings" to JsonPrimitive(2.5),
                    "ingredients" to array(),
                    "steps" to array(),
                ),
            )
        }
    }
}

internal operator fun JsonArray.plus(other: JsonArray): JsonArray = JsonArray(toList() + other.toList())
