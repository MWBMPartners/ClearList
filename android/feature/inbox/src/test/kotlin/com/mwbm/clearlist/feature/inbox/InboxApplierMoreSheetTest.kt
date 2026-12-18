package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID

/**
 * The sheet's side of the Stage 2 behaviour (iOS InboxApplierMoreTests, InboxReconcileApplyTests: the cases that read
 * `InboxSheetModel`): an expense and a split as one choice, the flags that keep an item in review, the new kinds' fields, typed drafts
 * as a quiet note, and what a reconciling apply says it kept. The words are pinned to the iOS files.
 */
class InboxApplierMoreSheetTest {
    private fun id(value: UUID = UUID.randomUUID()): JsonElement = text(value.toString())

    private fun expense(bill: UUID = UUID.randomUUID()): JsonObject =
        obj(
            "new_ids" to obj("bill" to id(bill), "line" to id()),
            "title" to text("Dishoom"),
            "spent_on" to text("2026-12-10"),
            "currency" to text("GBP"),
            "amount_minor" to number(4250),
        )

    private fun split(bill: UUID = UUID.randomUUID()): JsonObject =
        obj(
            "new_ids" to obj("bill" to id(bill), "lines" to array(id(), id())),
            "merchant" to text("Dishoom"),
            "billed_on" to text("2026-12-10"),
            "currency" to text("GBP"),
            "lines" to
                array(
                    obj("name" to text("House black daal"), "quantity" to number(2), "total_minor" to number(2400)),
                    obj("name" to text("Chai"), "total_minor" to number(650)),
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
    ): JsonObject =
        obj(
            "new_ids" to obj("items" to array(*names.map { id() }.toTypedArray())),
            "items" to array(*names.map { obj("name" to text(it)) }.toTypedArray()),
            *(if (hint != null) arrayOf("list_hint" to text(hint)) else emptyArray()),
        )

    private fun actionRow(
        kind: String,
        state: String = "proposed",
        payload: JsonElement = obj(),
        match: JsonElement? = null,
    ): InboxActionRow =
        InboxActionRow(
            id = UUID.randomUUID().toString(),
            importId = UUID.randomUUID().toString(),
            kind = kind,
            payload = payload,
            match = match,
            state = state,
            version = 1,
        )

    @Test
    fun `the row shows an expense and a split of one bill as one choice`() {
        val bill = UUID.randomUUID()
        val solo = actionRow("expense.create", payload = expense(bill))
        val shared = actionRow("bill.draft_split", payload = split(bill))
        val unrelated = actionRow("bill.draft_split", payload = split())
        val pairs = InboxSheetModel.alternatives(listOf(solo, shared, unrelated))
        assertTrue(pairs.size == 1 && pairs[0].expense.id == solo.id && pairs[0].split.id == shared.id && pairs[0].bill == bill)
        // Once one is decided, nothing is paired and the dismissed one is hidden.
        val dismissed = shared.copy(state = "dismissed")
        assertTrue(InboxSheetModel.alternatives(listOf(solo, dismissed)).isEmpty() && InboxSheetModel.isHiddenAlternative(dismissed))
        assertFalse(InboxSheetModel.isHiddenAlternative(solo))
        assertTrue(InboxSheetModel.destination(solo).contains("expense") && InboxSheetModel.destination(shared).contains("private"))
    }

    @Test
    fun `the flags that keep an item in review show one line each`() {
        val flagged =
            actionRow(
                "trip.add_plans",
                match =
                    obj(
                        "policy_reasons" to array(text("low_evidence"), text("not_booked")),
                        "flags" to array(text("zone_assumed"), text("recurrence_ignored"), text("truncated")),
                    ),
            )
        val notes = InboxSheetModel.reviewFlagNotes(flagged)
        assertEquals(4, notes.size)
        assertTrue(notes.contains("Only the first date was added."))
        assertTrue(notes.contains("This lists an event but doesn't show a booking."))
        assertTrue(notes.all { !it.contains("\n") })
        // Other reasons say nothing here, and a decided action shows no flag.
        assertTrue(
            InboxSheetModel
                .reviewFlagNotes(
                    actionRow("trip.add_plans", match = obj("policy_reasons" to array(text("low_evidence")))),
                ).isEmpty(),
        )
        assertTrue(InboxSheetModel.reviewFlagNotes(flagged.copy(state = "applied")).isEmpty())
        assertTrue(InboxSheetModel.reviewFlagNotes(actionRow("trip.add_plans")).isEmpty())
    }

    @Test
    fun `fields show the new kinds and edits to their dates are checked`() {
        val solo = actionRow("expense.create", payload = expense())
        val fields = InboxSheetModel.fields(solo, Locale.UK)
        assertEquals(listOf("title", "spent_on", "amount"), fields.map { it.id })
        assertTrue(fields.first { it.id == "title" }.isEditable)
        assertTrue(fields.first { it.id == "amount" }.value.contains("42"))
        assertTrue(InboxSheetModel.fields(actionRow("bill.draft_split", payload = split()), Locale.UK).any { it.id == "total" })
        assertEquals(
            listOf("items.0.name", "list_hint"),
            InboxSheetModel.fields(actionRow("list.add_items", payload = items(listOf("Eggs"), "Weekly")), Locale.UK).map { it.id },
        )
        assertThrows(InboxEditError.BadDate::class.java) { InboxSheetModel.corrected(solo.payload, mapOf("spent_on" to "10/12/2026")) }
        val corrected = InboxSheetModel.corrected(solo.payload, mapOf("spent_on" to "2026-12-11", "title" to "Dishoom Covent Garden"))
        assertEquals(null as Any?, InboxPayloads.validate("expense.create", corrected))
    }

    @Test
    fun `typed drafts show a quiet note and are never a proposal`() {
        for (kind in listOf("budget.expense", "place.save", "reminder.suggest")) {
            val draft = actionRow(kind)
            assertTrue(InboxSheetModel.isSavedForLater(draft))
            assertFalse(row(actions = listOf(draft)).hasProposal)
        }
        assertEquals("Saved for later", InboxSheetModel.SAVED_FOR_LATER_NOTE)
        assertFalse(InboxSheetModel.isSavedForLater(actionRow("expense.create")))
    }

    @Test
    fun `a reconciling apply says what it kept`() {
        val plan = "00000000-0000-4000-8000-000000000301"
        val report = InboxReconcileReport(kept = mapOf(plan to listOf("place")))
        assertEquals(
            listOf("Kept your edit to the place of BA 501 (gate B7)."),
            InboxSheetModel.reconcileNotes(report, mapOf(plan to "BA 501 (gate B7)")),
        )
        val ticked = InboxReconcileReport(kept = mapOf(plan to listOf("cancelled")), total = "kept", missing = listOf("x", "y"))
        val notes = InboxSheetModel.reconcileNotes(ticked, mapOf(plan to "Hotel Avenida"))
        assertEquals("You've ticked Hotel Avenida as done, so it wasn't marked as cancelled.", notes[0])
        assertEquals("Kept your edit to the receipt total.", notes[1])
        assertEquals("2 items aren't on this device any more, so they were skipped.", notes[2])
        // A review note stands alone: the records are gone.
        assertEquals(
            listOf("gone"),
            InboxSheetModel.reconcileNotes(InboxReconcileReport(review = "gone", missing = listOf("x")), emptyMap()),
        )
        assertTrue(InboxSheetModel.reconcileNotes(null, emptyMap()).isEmpty())
    }

    @Test
    fun `reconciling rows show the plan before and after and ask their question`() {
        val plan = "00000000-0000-4000-8000-000000000301"
        val update =
            actionRow(
                "trip.update_plans",
                payload =
                    obj(
                        "plans" to
                            array(
                                obj(
                                    "id" to text(plan),
                                    "changes" to
                                        array(obj("field" to text("title"), "from" to text("BA 501"), "to" to text("BA 502"))),
                                ),
                            ),
                    ),
            )
        val fields = InboxSheetModel.fields(update, Locale.UK, mapOf(plan to "BA 501 to Lisbon"))
        assertEquals(listOf("Updated" to "BA 501 to Lisbon", "Title" to "BA 501 → BA 502"), fields.map { it.label to it.value })
        val cancel = actionRow("trip.cancel_plans", payload = obj("plans" to array(obj("id" to text(plan)))))
        assertEquals("Mark this plan as cancelled?", InboxSheetModel.reconcileQuestion(cancel))
        assertEquals(InboxRowGroup.QUESTIONS, InboxSheetModel.group(row(actions = listOf(cancel))))
        val refund =
            actionRow(
                "receipt.refund",
                payload =
                    obj(
                        "currency" to text("GBP"),
                        "amount_minor" to number(1250),
                        "refunded_on" to text("2026-12-10"),
                        "changes" to array(obj("field" to text("total_minor"), "from" to number(5000), "to" to number(3750))),
                    ),
            )
        assertEquals(listOf("refund", "refunded_on", "total"), InboxSheetModel.fields(refund, Locale.UK).map { it.id })
        assertEquals("Add this refund to your receipt?", InboxSheetModel.reconcileQuestion(refund))
    }

    @Test
    fun `the new rows words and identifiers are the iOS ones`() {
        val reconcile = IosSources.swift("UtilitiesInboxReconcileText.swift")
        val kotlin = java.io.File("src/main/kotlin/com/mwbm/clearlist/feature/inbox/InboxReconcileText.kt").readText()
        val literals =
            Regex("\"((?:[^\"\\\\\\n]|\\\\.)*)\"")
                .findAll(kotlin)
                .map { it.groupValues[1] }
                .filter { it.length >= 4 && '$' !in it && !it.startsWith("}") && !it.startsWith("\\u") && '{' !in it && ')' !in it }
                .toSet()
        assertTrue("found ${literals.size}", literals.size > 15)
        val missing = literals.filter { !reconcile.contains(it) }
        assertTrue("not in the iOS reconcile text: $missing", missing.isEmpty())
        val views = IosSources.swift("ViewsInboxRow.swift") + IosSources.swift("ViewsInboxReconcile.swift")
        for (tag in listOf(
            "inbox-saved-later-",
            "inbox-flag-",
            "inbox-reconcile-note-",
            "inbox-alternatives-",
            "inbox-alternative-just-me-",
            "inbox-alternative-split-",
            "inbox-alternative-dismiss-",
            "inbox-list-question-",
            "inbox-list-option-",
            "inbox-question-",
        )) {
            assertTrue(tag, views.contains("\"$tag"))
        }
        val model = IosSources.swift("UtilitiesInboxSheetModel.swift")
        for (word in listOf(
            InboxSheetModel.ALTERNATIVE_PROMPT,
            InboxSheetModel.JUST_ME_LABEL,
            InboxSheetModel.SPLIT_IT_LABEL,
            InboxSheetModel.LIST_QUESTION_PROMPT,
            InboxSheetModel.NO_LIST_NOTE,
            InboxSheetModel.SAVED_FOR_LATER_NOTE,
        )) {
            assertTrue(word, model.contains("\"$word\""))
        }
    }
}
