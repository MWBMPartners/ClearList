package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.BillRules
import com.mwbm.clearlist.core.data.BillStore
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import java.util.Locale
import java.util.UUID

// Saving an edited bill without undoing anyone else's edits (holiday plan M7, docs/plans/designs/M7-bills.md §7.2: "two
// managers editing different fields don't clobber each other"). The editor keeps the snapshot it was loaded from
// ([BillEditorForm.baseline]); a save diffs the form against THAT, field by field, and applies only those changes onto the
// bill as it is now. Lines or people someone else added stay; header fields the user didn't touch keep their current value; a
// change to a line someone else deleted is skipped, with a note. The whole edit is checked first (every intermediate state,
// in the order the steps run), and each step that lands is written back into the form so a second Save after a failure never
// repeats it. A port of iOS UtilitiesBillEditPlan.swift.

/** The bill's four extras (iOS `BillExtraKind`, :17-29). */
public enum class BillExtraKind {
    SERVICE,
    TIP,
    TAX,
    DISCOUNT,
    ;

    public fun of(bill: BillSnapshot): BillMath.Extra =
        when (this) {
            SERVICE -> bill.service
            TIP -> bill.tip
            TAX -> bill.tax
            DISCOUNT -> bill.discount
        }

    public fun set(
        bill: BillSnapshot,
        extra: BillMath.Extra,
    ): BillSnapshot =
        when (this) {
            SERVICE -> bill.copy(service = extra)
            TIP -> bill.copy(tip = extra)
            TAX -> bill.copy(tax = extra)
            DISCOUNT -> bill.copy(discount = extra)
        }
}

/** One header field the user changed (iOS `BillHeaderChange`, :32-60). */
public sealed interface BillHeaderChange {
    public data class Merchant(
        val value: String?,
    ) : BillHeaderChange

    public data class Date(
        val value: String?,
    ) : BillHeaderChange

    public data class Currency(
        val value: String,
    ) : BillHeaderChange

    public data class Mode(
        val value: BillMode,
    ) : BillHeaderChange

    /** Who paid (null: nobody, for everyone-pays-at-the-table), by the editor's key for the person. */
    public data class Payer(
        val key: Person.Key?,
    ) : BillHeaderChange

    public data class ExtraAmount(
        val kind: BillExtraKind,
        val amount: Long,
    ) : BillHeaderChange

    public data class ExtraSplit(
        val kind: BillExtraKind,
        val split: BillSplit,
    ) : BillHeaderChange

    public data class ReceiptTotal(
        val value: Long?,
    ) : BillHeaderChange

    /** This change written onto [bill]; [place] resolves a person's key to their place on the bill. */
    public fun apply(
        bill: BillSnapshot,
        place: (Person.Key) -> UUID?,
    ): BillSnapshot =
        when (this) {
            is Merchant -> bill.copy(merchant = value)
            is Date -> bill.copy(billDate = value)
            is Currency -> bill.copy(currency = value)
            is Mode -> bill.copy(mode = value)
            is Payer -> bill.copy(payerParticipantId = key?.let(place))
            is ExtraAmount -> kind.set(bill, kind.of(bill).copy(amountMinor = amount))
            is ExtraSplit -> kind.set(bill, kind.of(bill).copy(split = split))
            is ReceiptTotal -> bill.copy(receiptTotalMinor = value)
        }
}

/** The fields of one line the user changed (null: untouched; iOS `BillLineChange`, :63-110). */
public data class BillLineChange(
    val name: String? = null,
    val quantity: Long? = null,
    val totalMinor: Long? = null,
    /** The price of one: null untouched, [UnitPrice] with a null value cleared. */
    val unitPrice: UnitPrice? = null,
) {
    public data class UnitPrice(
        val value: Long?,
    )

    val isEmpty: Boolean get() = name == null && quantity == null && totalMinor == null && unitPrice == null

    /**
     * The line as it is now, with these fields changed. A kept price of one that no longer adds up to the total is dropped
     * (the same rule the editor applies).
     */
    public fun applied(line: BillSnapshot.Line): BillSnapshot.Line {
        var result = line
        name?.let { result = result.copy(name = it) }
        quantity?.let { result = result.copy(quantity = it) }
        totalMinor?.let { result = result.copy(totalMinor = it) }
        unitPrice?.let { result = result.copy(unitPriceMinor = it.value) }
        val unit = result.unitPriceMinor
        if (unit != null && unit * result.quantity != result.totalMinor) result = result.copy(unitPriceMinor = null)
        return result
    }

    public companion object {
        /** What differs between the line as it was loaded and as it is now in the form. */
        public fun diff(
            original: BillSnapshot.Line,
            edited: BillSnapshot.Line,
        ): BillLineChange =
            BillLineChange(
                name = edited.name.takeIf { bounded(it) != bounded(original.name) },
                quantity = edited.quantity.takeIf { it != original.quantity },
                totalMinor = edited.totalMinor.takeIf { it != original.totalMinor },
                unitPrice = UnitPrice(edited.unitPriceMinor).takeIf { edited.unitPriceMinor != original.unitPriceMinor },
            )

        private fun bounded(name: String): String = ServerBounds.billText(name, ServerBounds.BILL_LINE_NAME_LENGTH) ?: name

        /**
         * Edit Line: only the fields the user changed in the sheet, onto the line as it is now. A line someone else removed
         * meanwhile is a note, not a silent re-add (iOS `save(original:edited:bill:through:)`, :357-372).
         */
        public suspend fun save(
            original: BillSnapshot.Line,
            edited: BillSnapshot.Line,
            bill: UUID,
            store: BillStore,
        ) {
            val current = store.bill(bill)?.line(original.id) ?: throw BillEditError.LineRemoved(original.name)
            val change = diff(original, edited)
            if (change.isEmpty) return
            store.updateLine(change.applied(current), bill)
        }
    }
}

/** Why an edit can't be saved, besides the store's own refusals (iOS `BillEditError`, :113-125). */
public sealed class BillEditError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class DiscountTooBig : BillEditError("The discount can't be more than the lines.")

    public class LineRemoved(
        public val name: String,
    ) : BillEditError("“$name” was removed by someone else, so your change to it was skipped.")
}

/** What a save will do, in the order it does it (iOS `BillEditPlan`, :128-146). */
public data class BillEditPlan(
    val steps: List<Step> = emptyList(),
    /** Changes left out, and why (shown after the save). */
    val skipped: List<String> = emptyList(),
) {
    public sealed interface Step {
        public data class RemovePerson(
            val place: UUID,
        ) : Step

        public data class AddPerson(
            val key: Person.Key,
        ) : Step

        public data class Header(
            val changes: List<BillHeaderChange>,
        ) : Step

        public data class RemoveLine(
            val line: UUID,
        ) : Step

        public data class UpdateLine(
            val line: UUID,
            val change: BillLineChange,
        ) : Step

        public data class AddLine(
            val line: BillDraft.Line,
        ) : Step
    }

    val isEmpty: Boolean get() = steps.isEmpty()
    val headerChanges: List<BillHeaderChange> get() = steps.filterIsInstance<Step.Header>().flatMap { it.changes }
}

/** What a save did. */
public data class BillEditOutcome(
    val skipped: List<String> = emptyList(),
)

private const val PAYER_GONE = "The person who paid was removed by someone else, so the payer was left as it is."

/**
 * The user's own changes, as steps to apply onto [current] (the bill as it is now): validated whole, in order (iOS
 * `BillEditorForm.plan(against:)`, :131-247). Throws the store's refusals ([BillStoreError]) or [BillEditError.DiscountTooBig].
 */
public fun BillEditorForm.plan(
    current: BillSnapshot,
    locale: Locale = Locale.getDefault(),
): BillEditPlan {
    val baseline = baseline ?: throw BillStoreError.NotFound()
    val base = baseline.bill
    val draft = draft(locale)
    val skipped = mutableListOf<String>()

    // People: only those the user added or took off.
    val removeNow = mutableListOf<UUID>()
    val removeLater = mutableListOf<UUID>()
    val adds = mutableListOf<Person.Key>()
    for (person in people) {
        val id = person.participantId
        if (id != null) {
            if (person.included || base.participant(id) == null || current.participant(id) == null) continue
            if (current.payerParticipantId == id) removeLater += id else removeNow += id
        } else if (person.included && person.person != null) {
            adds += person.key
        }
    }

    // Header: field by field against the loaded bill.
    var header = mutableListOf<BillHeaderChange>()
    val merchant = ServerBounds.billText(draft.merchant, ServerBounds.BILL_MERCHANT_LENGTH)
    if (merchant != ServerBounds.billText(base.merchant, ServerBounds.BILL_MERCHANT_LENGTH)) header += BillHeaderChange.Merchant(merchant)
    if (draft.billDate != base.billDate) header += BillHeaderChange.Date(draft.billDate)
    if (currency != base.currency) header += BillHeaderChange.Currency(currency)
    if (mode != base.mode) header += BillHeaderChange.Mode(mode)
    val formPayer: Person.Key? = if (mode == BillMode.ONE_PAID) effectivePayer else null
    if (formPayer != baseline.payerKey) header += BillHeaderChange.Payer(formPayer)
    for ((kind, extra) in listOf(
        BillExtraKind.SERVICE to draft.service,
        BillExtraKind.TIP to draft.tip,
        BillExtraKind.TAX to draft.tax,
        BillExtraKind.DISCOUNT to draft.discount,
    )) {
        val was = kind.of(base)
        if (extra.amountMinor != was.amountMinor) header += BillHeaderChange.ExtraAmount(kind, extra.amountMinor)
        if (extra.split != was.split) header += BillHeaderChange.ExtraSplit(kind, extra.split)
    }
    if (draft.receiptTotalMinor != base.receiptTotalMinor) header += BillHeaderChange.ReceiptTotal(draft.receiptTotalMinor)
    // A payer who is gone (someone else removed them) can't be chosen.
    header =
        header
            .filter { change ->
                val key = (change as? BillHeaderChange.Payer)?.key
                if (key == null || key == Person.Key.Me) return@filter true
                val id = people.firstOrNull { it.key == key }?.participantId
                if (id != null && current.participant(id) == null) {
                    skipped += PAYER_GONE
                    false
                } else {
                    true
                }
            }.toMutableList()
    // A discount that rises waits until the lines have; every other header change goes first.
    val late =
        header.filter {
            it is BillHeaderChange.ExtraAmount &&
                it.kind == BillExtraKind.DISCOUNT &&
                it.amount > current.discount.amountMinor
        }
    header.removeAll(late)

    // Lines: added, removed and edited field by field.
    val wanted = LinkedHashMap<UUID, BillDraft.Line>()
    for (line in draft.lines) wanted.putIfAbsent(line.id, line)
    val removeLines = base.lines.filter { it.id !in wanted && current.line(it.id) != null }.map { it.id }
    val updates = mutableListOf<Triple<UUID, BillLineChange, Long>>()
    val addLines = mutableListOf<BillDraft.Line>()
    for (line in draft.lines) {
        val original = base.line(line.id)
        if (original != null) {
            val edited = BillSnapshot.Line(line.id, line.name, line.quantity, line.unitPriceMinor, line.totalMinor, original.position)
            val change = BillLineChange.diff(original, edited)
            if (change.isEmpty) continue
            val now = current.line(line.id)
            if (now != null) {
                updates += Triple(line.id, change, change.applied(now).totalMinor - now.totalMinor)
            } else {
                skipped += BillEditError.LineRemoved(original.name).message.orEmpty()
            }
        } else if (current.line(line.id) == null) {
            addLines += line
        }
    }
    // Lowered totals before raised ones, so the lines never pass the bound on the way.
    updates.sortBy { it.third }

    val steps = mutableListOf<BillEditPlan.Step>()
    steps += removeNow.map { BillEditPlan.Step.RemovePerson(it) }
    steps += adds.map { BillEditPlan.Step.AddPerson(it) }
    if (header.isNotEmpty()) steps += BillEditPlan.Step.Header(header)
    steps += removeLater.map { BillEditPlan.Step.RemovePerson(it) }
    steps += removeLines.map { BillEditPlan.Step.RemoveLine(it) }
    steps += updates.map { BillEditPlan.Step.UpdateLine(it.first, it.second) }
    steps += addLines.map { BillEditPlan.Step.AddLine(it) }
    if (late.isNotEmpty()) steps += BillEditPlan.Step.Header(late)

    val plan = BillEditPlan(steps, skipped)
    validate(plan, current)
    return plan
}

private fun participantKind(key: Person.Key): BillSnapshot.Participant.Kind =
    when (key) {
        is Person.Key.Member -> BillSnapshot.Participant.Kind.Member(key.userId)
        is Person.Key.Guest -> BillSnapshot.Participant.Kind.Guest
        else -> BillSnapshot.Participant.Kind.Me
    }

/**
 * Runs the plan on a copy of [current] with the stores' own rules, step by step: any refusal comes before anything is
 * queued, and every intermediate state is a valid bill (iOS `validate`, :249-297).
 */
private fun BillEditorForm.validate(
    plan: BillEditPlan,
    current: BillSnapshot,
) {
    var bill = current
    val placeholders = HashMap<Person.Key, UUID>()
    for (person in people) person.participantId?.let { placeholders[person.key] = it }
    for (step in plan.steps) {
        when (step) {
            is BillEditPlan.Step.RemovePerson -> {
                if (bill.payerParticipantId == step.place) throw BillStoreError.ChoosePayerFirst()
                bill =
                    bill.copy(
                        participants = bill.participants.filter { it.id != step.place },
                        claims = bill.claims.filter { it.participantId != step.place },
                    )
            }
            is BillEditPlan.Step.AddPerson -> {
                val id = UUID.randomUUID()
                placeholders[step.key] = id
                val added =
                    BillSnapshot.Participant(
                        id,
                        participantKind(step.key),
                        people.firstOrNull { it.key == step.key }?.name,
                        BillRules.nextPosition(bill.participants.map { it.position }),
                    )
                bill = bill.copy(participants = bill.participants + added)
                BillRules.requireWithinBounds(bill)
            }
            is BillEditPlan.Step.Header -> {
                var edited = bill
                for (change in step.changes) edited = change.apply(edited) { placeholders[it] }
                var updated = BillRules.header(edited, bill)
                val payer = updated.payerParticipantId
                if (payer != null &&
                    updated.participant(payer) == null
                ) {
                    updated = updated.copy(payerParticipantId = bill.payerParticipantId)
                }
                BillRules.requireWithinBounds(updated)
                bill = updated
            }
            is BillEditPlan.Step.RemoveLine ->
                bill = bill.copy(lines = bill.lines.filter { it.id != step.line }, claims = bill.claims.filter { it.lineId != step.line })
            is BillEditPlan.Step.UpdateLine -> {
                val now = bill.line(step.line) ?: continue
                val line = BillRules.boundedLine(step.change.applied(now)) ?: continue
                BillRules.requireQuantityHoldsClaims(line, bill)
                bill = bill.copy(lines = bill.lines.map { if (it.id == step.line) line else it })
                BillRules.requireWithinBounds(bill)
            }
            is BillEditPlan.Step.AddLine -> {
                val new =
                    BillSnapshot.Line(
                        step.line.id,
                        step.line.name,
                        step.line.quantity,
                        step.line.unitPriceMinor,
                        step.line.totalMinor,
                        BillRules.nextPosition(bill.lines.map { it.position }),
                    )
                val bounded = BillRules.boundedLine(new) ?: continue
                bill = bill.copy(lines = bill.lines + bounded)
                BillRules.requireWithinBounds(bill)
            }
        }
    }
    if (BillMath.Problem.DiscountExceedsItems in bill.problems && BillMath.Problem.DiscountExceedsItems !in current.problems) {
        throw BillEditError.DiscountTooBig()
    }
}

/**
 * Saves the user's changes onto the stored bill. Plans against the bill as it is now, applies each step through the store,
 * and reports every step that lands through [landed] (the form with the new places' ids and the loaded snapshot moved on), so
 * pressing Save again after a failure carries on instead of repeating what was done (iOS `save(through:bill:)`, :299-340).
 */
public suspend fun BillEditorForm.save(
    store: BillStore,
    bill: UUID,
    locale: Locale = Locale.getDefault(),
    landed: (BillEditorForm) -> Unit = {},
): BillEditOutcome {
    var form = this
    val current = store.bill(bill) ?: throw BillStoreError.NotFound()
    val plan = form.plan(current, locale)
    for (step in plan.steps) {
        when (step) {
            is BillEditPlan.Step.RemovePerson -> {
                store.removeParticipant(step.place, bill)
                form = form.landedRemovedPerson(step.place)
            }
            is BillEditPlan.Step.AddPerson -> {
                val who = form.people.firstOrNull { it.key == step.key }?.person ?: continue
                val place = store.addParticipant(who, bill)
                form = form.landedAddedPerson(step.key, place)
            }
            is BillEditPlan.Step.Header -> {
                var edited = store.bill(bill) ?: throw BillStoreError.NotFound()
                val places = form.people
                for (change in step.changes) edited = change.apply(edited) { key -> places.firstOrNull { it.key == key }?.participantId }
                store.update(edited)
                form = form.landedHeader(step.changes)
            }
            is BillEditPlan.Step.RemoveLine -> {
                store.removeLine(step.line, bill)
                form =
                    form.copy(
                        baseline =
                            form.baseline?.let {
                                it.copy(
                                    bill =
                                        it.bill.copy(
                                            lines =
                                                it.bill.lines.filter { l ->
                                                    l.id !=
                                                        step.line
                                                },
                                        ),
                                )
                            },
                    )
            }
            is BillEditPlan.Step.UpdateLine -> {
                // The line as it is now: someone may have changed other fields (or removed it) since the plan.
                val now = store.bill(bill)?.line(step.line) ?: continue
                store.updateLine(step.change.applied(now), bill)
                form = form.landedUpdatedLine(step.line, step.change)
            }
            is BillEditPlan.Step.AddLine -> {
                store.addLine(step.line, bill)
                form = form.landedAddedLine(step.line)
            }
        }
        landed(form)
    }
    return BillEditOutcome(plan.skipped)
}

private fun BillEditorForm.landedRemovedPerson(place: UUID): BillEditorForm =
    copy(
        baseline =
            baseline?.let {
                it.copy(
                    bill = it.bill.copy(participants = it.bill.participants.filter { p -> p.id != place }),
                    keys =
                        it.keys - place,
                )
            },
    )

private fun BillEditorForm.landedAddedPerson(
    key: Person.Key,
    place: UUID,
): BillEditorForm {
    val index = people.indexOfFirst { it.key == key }
    if (index < 0) return this
    val person = people[index].copy(participantId = place)
    val updated = people.mapIndexed { i, p -> if (i == index) person else p }
    val base = baseline ?: return copy(people = updated)
    val position = BillRules.nextPosition(base.bill.participants.map { it.position })
    val added = BillSnapshot.Participant(place, participantKind(key), person.name, position)
    return copy(
        people = updated,
        baseline =
            base.copy(
                bill = base.bill.copy(participants = base.bill.participants + added),
                keys =
                    base.keys + (place to key),
            ),
    )
}

private fun BillEditorForm.landedHeader(changes: List<BillHeaderChange>): BillEditorForm {
    var base = baseline ?: return this
    val places = people
    for (change in changes) {
        base = base.copy(bill = change.apply(base.bill) { key -> places.firstOrNull { it.key == key }?.participantId })
        if (change is BillHeaderChange.Payer) base = base.copy(payerKey = change.key)
    }
    return copy(baseline = base)
}

private fun BillEditorForm.landedUpdatedLine(
    line: UUID,
    change: BillLineChange,
): BillEditorForm {
    val base = baseline ?: return this
    return copy(baseline = base.copy(bill = base.bill.copy(lines = base.bill.lines.map { if (it.id == line) change.applied(it) else it })))
}

private fun BillEditorForm.landedAddedLine(line: BillDraft.Line): BillEditorForm {
    val base = baseline ?: return this
    val position = BillRules.nextPosition(base.bill.lines.map { it.position })
    val added = BillSnapshot.Line(line.id, line.name, line.quantity, line.unitPriceMinor, line.totalMinor, position)
    return copy(baseline = base.copy(bill = base.bill.copy(lines = base.bill.lines + added)))
}
