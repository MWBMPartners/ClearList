package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.data.inbox.InboxTripChoice
import com.mwbm.clearlist.core.data.inbox.InboxTripChoices
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * What the Smart Inbox sheet says and does (iOS InboxSheetModelTests, ClearlistTests/InboxSheetModelTests.swift, under the same
 * names), with no views: when the toolbar icon shows and what its badge reads, honest statuses, grouping, destinations and fields,
 * corrections, the trip question's answer. The settings cases of that suite are A-04's.
 */
class InboxSheetModelTest {
    private val locale = Locale.UK

    @Test
    fun `the icon is hidden unless smart filing is on or the inbox holds something`() {
        assertFalse(InboxSheetModel.showsToolbarButton(smartFilingEnabled = false, rowCount = 0))
        assertTrue(InboxSheetModel.showsToolbarButton(smartFilingEnabled = true, rowCount = 0))
        assertTrue(InboxSheetModel.showsToolbarButton(smartFilingEnabled = false, rowCount = 1))
    }

    @Test
    fun `the badge is the unresolved count and nothing for zero`() {
        assertNull(InboxSheetModel.badge(0))
        assertNull(InboxSheetModel.badge(-1))
        assertEquals("3", InboxSheetModel.badge(3))
        assertEquals("99+", InboxSheetModel.badge(100))
        assertNull(InboxSheetModel.buttonValue(0))
        assertEquals("1 needs you", InboxSheetModel.buttonValue(1))
        assertEquals("2 need you", InboxSheetModel.buttonValue(2))
    }

    @Test
    fun `statuses do not overclaim`() {
        assertEquals("Saved on Device", InboxSheetModel.statusLabel(row(status = InboxStatus.LOCAL_PENDING, importId = null)))
        assertEquals("Received", InboxSheetModel.statusLabel(row(status = InboxStatus.RECEIVED, server = "received")))
        assertEquals("Organised", InboxSheetModel.statusLabel(row(status = InboxStatus.FILED, server = "filed")))
        // Ready means the server is done and this device has yet to file it.
        assertEquals("Organising", InboxSheetModel.statusLabel(row(status = InboxStatus.PROCESSING, server = "ready")))
        assertEquals("Already Have It", InboxSheetModel.statusLabel(row(server = "duplicate")))
        // Waiting because reading is stopped for everyone says so; any other wait, or the same code on another status, doesn't.
        val waiting = row(status = InboxStatus.QUEUED, server = "queued")
        assertEquals("Queued", InboxSheetModel.statusLabel(waiting))
        assertEquals("Waiting: Reading Is Paused", InboxSheetModel.statusLabel(waiting.copy(lastError = "ai_paused")))
        assertEquals(
            "Needs Review",
            InboxSheetModel.statusLabel(row(status = InboxStatus.NEEDS_REVIEW, server = "needs_review").copy(lastError = "ai_paused")),
        )
    }

    @Test
    fun `quota and consent holds are one line each`() {
        val quota = assertNotNull(InboxSheetModel.holdNote(row(status = InboxStatus.QUOTA_HELD, server = "quota_held")))
        val consent = assertNotNull(InboxSheetModel.holdNote(row(status = InboxStatus.CONSENT_HELD, server = "consent_held")))
        assertTrue(!quota.contains("\n") && quota.contains("allowance"))
        assertTrue(!consent.contains("\n") && consent.contains("Settings"))
        assertNull(InboxSheetModel.holdNote(row(status = InboxStatus.RECEIVED, server = "received")))
        assertNotNull(InboxSheetModel.holdNote(row(status = InboxStatus.LOCAL_PENDING, importId = null)))
    }

    /**
     * Every status a capture can have, with no action, each open action state and each finished one: where it waits for the person
     * there is exactly one kind of way out (decide the action, or dismiss the capture) and a line saying what happened.
     */
    @Test
    fun `what waits for the person always has a way out`() {
        val waiting = listOf("needs_review", "failed", "quota_held", "consent_held")
        val moving = listOf("received", "queued", "processing", "ready")
        val ended = listOf("filed", "duplicate", "dismissed", "undone")
        val open = listOf("proposed", "approved", "applying", "applied")
        val done = listOf("dismissed", "undone", "superseded")
        for (server in waiting + moving + ended) {
            val status = InboxStatus.fromServerStatus(server) ?: InboxStatus.PROCESSING.takeIf { server == "ready" }
            for (state in listOf<String?>(null) + open + done) {
                for (kind in listOf("list.add_link", "item.save")) {
                    val actions = listOfNotNull(state?.let { action(kind, obj("url" to text("https://a.example")), state = it) })
                    val row = row(status = status, server = server, actions = actions)
                    val name = "$server, $kind ${state ?: "no action"}"
                    assertEquals(name, server in waiting && state !in open, row.canDismiss)
                    if (row.canDismiss) {
                        assertTrue(name, InboxSheetModel.holdNote(row) != null)
                        assertEquals(name, InboxRowGroup.NEEDS_YOU, InboxSheetModel.group(row))
                    }
                }
            }
        }
        // On this device only: one that failed to send can go; one still waiting to be sent goes by itself.
        assertTrue(row(status = InboxStatus.FAILED, importId = null).canDismiss)
        assertFalse(row(status = InboxStatus.LOCAL_PENDING, importId = null).canDismiss)
    }

    @Test
    fun `a capture with nothing to decide says so and names what dismiss takes away`() {
        assertEquals("Nothing to add was found.", InboxSheetModel.holdNote(InboxSamples.nothingFound))
        assertEquals("Dismiss Page.png", InboxSheetModel.dismissLabel(InboxSamples.nothingFound))
        // With a proposal the card speaks for itself.
        assertNull(InboxSheetModel.holdNote(InboxSamples.needsYou))
        assertNull(InboxSheetModel.message(InboxDecisionOutcome.Dismissed))
        assertEquals(
            "ClearList can't dismiss this yet. Try again later.",
            InboxSheetModel.message(InboxDecisionOutcome.Failed(InboxApiError.Refused(InboxApiError.Hint.INVALID_STATE))),
        )
    }

    @Test
    fun `a decided row leaves a day later, unless it was filed by itself this week`() {
        val now = Instant.parse("2026-12-25T12:00:00Z")

        fun ago(hours: Long) = now.minus(Duration.ofHours(hours)).toString()

        fun decided(
            resolved: String? = null,
            updated: String? = null,
            policy: String? = null,
        ): InboxRow {
            val applied =
                action("receipt.create", receiptPayload, state = "applied")
                    .copy(updatedAt = updated, policy = policy?.let(::JsonPrimitive))
            return row(status = InboxStatus.FILED, server = "filed", actions = listOf(applied)).copy(resolvedAt = resolved)
        }

        fun shown(row: InboxRow) = InboxSheetModel.group(row, now) == InboxRowGroup.ORGANISED

        assertTrue("just decided", shown(decided(resolved = ago(0))))
        assertTrue(shown(decided(resolved = ago(23))))
        assertFalse(shown(decided(resolved = ago(25))))
        assertFalse("the actions' time stands in", shown(decided(updated = ago(25))))
        assertTrue("the import's time comes first", shown(decided(resolved = ago(1), updated = ago(25))))
        assertTrue("filed by itself", shown(decided(resolved = ago(25), updated = ago(25), policy = "auto")))
        assertFalse("after its week", shown(decided(resolved = ago(8 * 24), updated = ago(8 * 24), policy = "auto")))
        assertTrue("no dates", shown(decided()))
        assertTrue(InboxSheetModel.grouped(listOf(decided(resolved = ago(25))), now).isEmpty())
    }

    @Test
    fun `rows group and resolved ones leave`() {
        val asking =
            row(
                status = InboxStatus.NEEDS_REVIEW,
                server = "needs_review",
                actions = listOf(action("trip.add_plans", tripPayload, question = whichTrip)),
            )
        val proposed =
            row(status = InboxStatus.NEEDS_REVIEW, server = "needs_review", actions = listOf(action("receipt.create", receiptPayload)))
        val done =
            row(status = InboxStatus.FILED, server = "filed", actions = listOf(action("receipt.create", receiptPayload, state = "applied")))
        val waiting = row(status = InboxStatus.RECEIVED, server = "received")
        val dismissed = row(server = "dismissed")
        assertEquals(InboxRowGroup.QUESTIONS, InboxSheetModel.group(asking))
        assertEquals(InboxRowGroup.NEEDS_YOU, InboxSheetModel.group(proposed))
        assertEquals(InboxRowGroup.ORGANISED, InboxSheetModel.group(done))
        assertEquals(InboxRowGroup.ON_ITS_WAY, InboxSheetModel.group(waiting))
        assertNull(InboxSheetModel.group(dismissed))
        assertNull(InboxSheetModel.group(row(server = "undone")))
        val groups = InboxSheetModel.grouped(listOf(done, waiting, proposed, asking, dismissed)).map { it.first }
        assertEquals(listOf(InboxRowGroup.QUESTIONS, InboxRowGroup.NEEDS_YOU, InboxRowGroup.ON_ITS_WAY, InboxRowGroup.ORGANISED), groups)
    }

    @Test
    fun `a trip question reads its prompt and whether a new trip is allowed`() {
        val ask =
            action(
                "trip.add_plans",
                tripPayload,
                question =
                    obj(
                        "kind" to text("which_trip"),
                        "prompt" to text(" Which trip is this? "),
                        "allow_new" to flag(false),
                    ),
            )
        assertEquals(InboxSheetModel.Question("Which trip is this?", allowsNew = false), InboxSheetModel.question(ask))
        val bare = action("trip.add_plans", tripPayload, question = obj("kind" to text("which_trip")))
        assertEquals(InboxSheetModel.Question("Which trip does this belong to?", allowsNew = true), InboxSheetModel.question(bare))
        assertNull(InboxSheetModel.question(action("trip.add_plans", tripPayload, question = obj("kind" to text("something_else")))))
        assertNull(InboxSheetModel.question(action("trip.add_plans", tripPayload)))
    }

    @Test
    fun `destinations say where things go`() {
        assertEquals("Receipts", InboxSheetModel.destination(action("receipt.create", receiptPayload)))
        assertEquals("A trip you already have, 1 plan", InboxSheetModel.destination(action("trip.add_plans", tripPayload)))
        val withNewTrip = JsonObject(tripPayload + ("new_trip" to obj("title" to text("Lisbon"))))
        assertEquals("New private trip \u201CLisbon\u201D, 1 plan", InboxSheetModel.destination(action("trip.add_plans", withNewTrip)))
        assertEquals(
            "The list \u201CGifts\u201D",
            InboxSheetModel.destination(
                action(
                    "list.add_link",
                    obj(
                        "url" to text("https://a.example"),
                        "list_hint" to text("Gifts"),
                    ),
                ),
            ),
        )
        assertEquals("Held for review", InboxSheetModel.destination(action("budget.expense", obj())))
    }

    @Test
    fun `fields show what will be filed and mark the editable ones`() {
        val fields = InboxSheetModel.fields(action("receipt.create", receiptPayload), locale)
        assertEquals("Corner Shop", fields.first { it.id == "merchant" }.value)
        assertTrue(fields.first { it.id == "merchant" }.isEditable)
        assertFalse(fields.first { it.id == "total" }.isEditable)
        assertTrue(fields.first { it.id == "total" }.value.contains("3.50"))
        val plan = InboxSheetModel.fields(action("trip.add_plans", tripPayload), locale)
        assertEquals("Stay", plan.first { it.id == "plans.0.title" }.label)
        assertFalse(plan.first { it.id == "plans.0.reference" }.isEditable)
        assertEquals("2026-12-20", plan.first { it.id == "plans.0.when" }.value)
    }

    @Test
    fun `a correction changes only what was edited`() {
        val fixed =
            InboxSheetModel
                .corrected(
                    receiptPayload,
                    mapOf("merchant" to " Local Shop ", "purchased_on" to "2026-12-02"),
                ).jsonObject
        assertEquals("Local Shop", fixed.getValue("merchant").jsonPrimitive.content)
        assertEquals("2026-12-02", fixed.getValue("purchased_on").jsonPrimitive.content)
        assertEquals(receiptPayload["total_minor"], fixed["total_minor"])
        assertEquals(receiptPayload["new_ids"], fixed["new_ids"])
        val plan = InboxSheetModel.corrected(tripPayload, mapOf("plans.0.title" to "Zetter Townhouse", "plans.0.place" to "")).jsonObject
        val first = (plan.getValue("plans") as JsonArray).first().jsonObject
        assertEquals("Zetter Townhouse", first.getValue("title").jsonPrimitive.content)
        assertNull(first["place"])
        assertEquals("ABC123", first.getValue("reference").jsonPrimitive.content)
    }

    @Test
    fun `a bad correction is refused before it is sent`() {
        assertEquals(
            InboxEditError.BadDate,
            assertFailsWith<InboxEditError> {
                InboxSheetModel.corrected(
                    receiptPayload,
                    mapOf(
                        "purchased_on" to "02/12/2026",
                    ),
                )
            },
        )
        assertEquals(
            InboxEditError.BadDate,
            assertFailsWith<InboxEditError> {
                InboxSheetModel.corrected(
                    receiptPayload,
                    mapOf(
                        "purchased_on" to "2026-02-30",
                    ),
                )
            },
        )
        assertEquals(
            InboxEditError.Empty("The shop"),
            assertFailsWith<InboxEditError> {
                InboxSheetModel.corrected(
                    receiptPayload,
                    mapOf(
                        "merchant" to "  ",
                    ),
                )
            },
        )
        assertEquals(
            InboxEditError.TooLong("The title"),
            assertFailsWith<InboxEditError> { InboxSheetModel.corrected(tripPayload, mapOf("plans.0.title" to "x".repeat(201))) },
        )
        val recipe =
            obj(
                "new_ids" to obj("recipe" to text("44444444-0000-4000-8000-000000000001")),
                "title" to text("Soup"),
                "servings" to number(4),
            )
        assertEquals(
            InboxEditError.BadNumber("Servings"),
            assertFailsWith<InboxEditError> {
                InboxSheetModel.corrected(
                    recipe,
                    mapOf(
                        "servings" to "two",
                    ),
                )
            },
        )
        assertEquals("Use a date like 2026-12-17.", InboxEditError.BadDate.message)
    }

    @Test
    fun `a corrected payload still passes the devices own check`() {
        val fixed = InboxSheetModel.corrected(receiptPayload, mapOf("merchant" to "Local Shop"))
        assertEquals("Local Shop", InboxPayloads.receipt(fixed).merchant)
        val plan = InboxSheetModel.corrected(tripPayload, mapOf("plans.0.title" to "Zetter Townhouse"))
        assertEquals(
            "Zetter Townhouse",
            InboxPayloads
                .trip(plan)
                .plans
                .first()
                .title,
        )
    }

    @Test
    fun `undo is offered only for applied actions and says what was kept`() {
        assertTrue(InboxSheetModel.canUndo(action("receipt.create", receiptPayload, state = "applied")))
        assertFalse(InboxSheetModel.canUndo(action("receipt.create", receiptPayload, state = "proposed")))
        assertFalse(InboxSheetModel.canUndo(action("receipt.create", receiptPayload, state = "undone")))
        assertEquals("You've changed this since, so it was kept.", InboxSheetModel.keptNote(1))
        assertEquals("You've changed 3 things since, so they were kept.", InboxSheetModel.keptNote(3))
    }

    @Test
    fun `a decision that did not finish gets one plain sentence`() {
        assertNull(InboxSheetModel.message(InboxDecisionOutcome.Done(action("receipt.create", receiptPayload))))
        assertNotNull(InboxSheetModel.message(InboxDecisionOutcome.Stale))
        assertNotNull(InboxSheetModel.message(InboxDecisionOutcome.Busy))
        assertTrue(InboxSheetModel.message(InboxDecisionOutcome.Failed(InboxApiError.Offline))?.contains("offline") == true)
    }

    @Test
    fun `the trip answer is kept per action and answers an ambiguity`() {
        val choices = InboxTripChoices(InMemoryPreferenceStore())
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val trip = UUID.randomUUID()
        assertNull(choices.choice(first))
        choices.set(InboxTripChoice.Trip(trip), first)
        choices.set(InboxTripChoice.NewTrip, second)
        assertEquals(InboxTripChoice.Trip(trip), choices.choice(first))
        assertEquals(InboxTripChoice.NewTrip, choices.choice(second))
        choices.clear(first)
        assertNull(choices.choice(first))
        assertEquals(InboxTripChoice.NewTrip, choices.choice(second))
    }

    // S1-L9

    @Test
    fun `the review shows every field that will be written`() {
        val trip =
            obj(
                "new_ids" to
                    obj(
                        "trip" to text("33333333-0000-4000-8000-000000000009"),
                        "plans" to array(text("33333333-0000-4000-8000-000000000001"), text("33333333-0000-4000-8000-000000000002")),
                    ),
                "new_trip" to
                    obj(
                        "title" to text("Lisbon"),
                        "destination" to text("Lisbon"),
                        "start_date" to text("2026-12-20"),
                        "end_date" to text("2026-12-23"),
                    ),
                "plans" to
                    array(
                        obj(
                            "kind" to text("flight"),
                            "title" to text("BA 501"),
                            "starts_at" to text("2026-12-20T09:30:00+00:00"),
                            "ends_at" to text("2026-12-20T12:45:00+00:00"),
                        ),
                        obj(
                            "kind" to text("hotel"),
                            "title" to text("Hotel Avenida"),
                            "start_date" to text("2026-12-20"),
                            "end_date" to text("2026-12-23"),
                        ),
                    ),
            )
        val plan = InboxSheetModel.fields(action("trip.add_plans", trip), locale)
        assertEquals("Lisbon", plan.first { it.id == "new_trip.destination" }.value)
        assertEquals("2026-12-20 to 2026-12-23", plan.first { it.id == "new_trip.dates" }.value)
        assertEquals("2026-12-20 12:45", plan.first { it.id == "plans.0.until" }.value)
        assertEquals("2026-12-23", plan.first { it.id == "plans.1.until" }.value)
        val receipt =
            obj(
                "new_ids" to
                    obj(
                        "receipt" to text("22222222-0000-4000-8000-000000000002"),
                        "items" to array(text("22222222-0000-4000-8000-000000000003")),
                    ),
                "merchant" to text("S"),
                "purchased_on" to text("2026-12-17"),
                "currency" to text("GBP"),
                "total_minor" to number(350),
                "items" to array(obj("name" to text("Milk"), "quantity" to number(2), "total_minor" to number(350))),
            )
        assertTrue(
            InboxSheetModel
                .fields(action("receipt.create", receipt), locale)
                .first { it.id == "lines.0" }
                .value
                .startsWith("Milk"),
        )
        val recipe =
            obj(
                "new_ids" to obj("recipe" to text("44444444-0000-4000-8000-000000000001")),
                "title" to text("Dal"),
                "source_url" to text("https://example.com/dal"),
                "servings" to number(4),
                "ingredients" to array(text("1 cup lentils")),
                "steps" to array(text("Boil.")),
                "suggested_items" to array(obj("name" to text("lentils"), "status" to text("not_on_list"))),
            )
        val fields = InboxSheetModel.fields(action("recipe.create", recipe), locale)
        assertEquals("https://example.com/dal", fields.first { it.id == "source_url" }.value)
        assertEquals("1 cup lentils", fields.first { it.id == "ingredients.0" }.value)
        assertEquals("Boil.", fields.first { it.id == "steps.0" }.value)
        assertEquals("lentils", fields.first { it.id == "suggested.0" }.value)
        val link =
            InboxSheetModel.fields(
                action(
                    "list.add_link",
                    obj(
                        "new_ids" to obj("item" to text("55555555-0000-4000-8000-000000000001")),
                        "url" to text("https://a.example"),
                        "list_hint" to text("Gifts"),
                    ),
                ),
                locale,
            )
        assertEquals("Gifts", link.first { it.id == "list_hint" }.value)
    }
}
