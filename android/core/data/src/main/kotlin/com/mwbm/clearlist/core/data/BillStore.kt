package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.QuickSplit
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

// The bill stores (holiday plan M7, docs/plans/designs/M7-bills.md §5.1; iOS ServicesBillStore.swift): one API for the bill
// screens whichever tier a bill lives on. A shared list's bills go through [SharedBills] (server rows, a read cache and an
// offline outbox); a personal list's bills, and Receipts ▸ Split a Bill, go through [PersonalBillStore] (Room, written at
// once; `RoomBillStore` in `:core:database`). Both apply the same rules ([BillRules]): a closed bill changes only by being
// reopened or deleted, managers edit it, everyone else claims only for themselves, and nothing passes the server's bounds.

/**
 * Why a bill change was refused before it was made (iOS `BillStoreError`, ServicesBillStore.swift:27-86); [message] is
 * the text the screens show, iOS's `errorDescription` word for word (`IosBillSourcesTest`). The outbox's refusals arrive
 * in [SharedBills.lastError] instead.
 */
public sealed class BillStoreError(
    message: String,
) : Exception(message),
    LocalizedError {
    /** The bill is closed: reopen it first. */
    public class Closed : BillStoreError("This bill is closed.")

    /** Only the bill's managers (its creator, the member who paid, the list's owner) can do that. */
    public class Forbidden : BillStoreError("You can't change this bill.")

    /** The bill (or its line or person) isn't there any more. */
    public class NotFound : BillStoreError("This bill isn't available any more.")

    /** The claims on a line would add up to more than all of it. */
    public class Claimed(
        public val line: String,
    ) : BillStoreError("Someone already claimed the rest of $line.")

    /** The line's quantity would drop below what's claimed of it. */
    public class UnclaimFirst(
        public val line: String,
    ) : BillStoreError("Unclaim some of $line first.")

    /** A claim on a line a manager removed meanwhile (the outbox's refusal, M7 review N1; ServicesBillStore.swift:39-40, :81). */
    public class LineRemoved(
        public val line: String,
    ) : BillStoreError("$line was removed from the bill.")

    /** An amount, or the lines together, past 1,000,000,000 minor units. */
    public class TooLarge : BillStoreError("This bill is too large to split.")

    public class TooManyLines : BillStoreError("A bill can have at most ${ServerBounds.BILL_MAX_LINES} lines.")

    public class TooManyPeople : BillStoreError("A bill can have at most ${ServerBounds.BILL_MAX_PEOPLE} people.")

    /** The payer can't be removed. */
    public class ChoosePayerFirst : BillStoreError("Choose another payer first.")

    /** Shared bills need the server's bills (an older server doesn't have them), or a signed-in account. */
    public class Unavailable : BillStoreError("Bills on shared lists aren't available yet.")

    // M8 (docs/plans/designs/M8-balances.md §8.4): payments and recurring bills (iOS ServicesBillStore.swift:49-96).

    /** Someone recorded the same payment a moment ago (`23505` "This payment was already recorded"). */
    public class AlreadyRecorded : BillStoreError("Someone already recorded this payment.")

    /** A record of the same payment is waiting for its recipient (`23505` "This payment is waiting to be confirmed"). */
    public class AlreadyPending : BillStoreError("This payment is already waiting to be confirmed.")

    /**
     * The same payment is waiting for this user to confirm it (`23505` "...waiting for you to confirm it", its id in the hint):
     * not an error, the recipient's prompt opens for that row instead ([SharedBills.confirmRequest]). It has no text.
     */
    public class ConfirmInstead(
        public val settlementId: UUID,
    ) : BillStoreError("")

    /** RLS, someone off the list, an empty PATCH, a group taken back in part, or an answer that isn't theirs. */
    public class PaymentForbidden : BillStoreError("You can't change this payment.")

    /** The guard's other refusals of a payment (its people, its currency, a group's shape). */
    public class PaymentRefused : BillStoreError("This payment couldn't be recorded.")

    /** A row past 10^9, or more than 20 rows. */
    public class PaymentTooLarge : BillStoreError("This amount is too large to record.")

    /** An answer to a payment that was cancelled, declined or undone meanwhile (`gone`). */
    public class PaymentGone : BillStoreError("This payment was cancelled.")

    /** "I haven't received it" for a payment that was already confirmed. */
    public class PaymentConfirmed : BillStoreError("This payment was already confirmed.")

    public class RecurrenceForbidden : BillStoreError("You can't change this recurring bill.")

    public class TooManyRecurrences : BillStoreError("A list can have at most ${ServerBounds.RECURRENCE_MAX_PER_LIST} recurring bills.")

    // M9.9 (docs/plans/designs/M9d-grocery-splits-optout-price.md §1.5, §1.6.2; iOS ServicesBillStore.swift `alreadySplit`).

    /** The list already has a live bill for this receipt (on this device, or the server's `23505` `bills_one_per_receipt`). */
    public class AlreadySplit : BillStoreError("This receipt is already split.")

    override fun equals(other: Any?): Boolean = other is BillStoreError && other::class == this::class && other.message == message

    override fun hashCode(): Int = message.hashCode()
}

/**
 * The bill screens' store (iOS `protocol BillStore`, ServicesBillStore.swift:64-101): [SharedBills] for a shared list,
 * [PersonalBillStore] otherwise ([BillStores.store]). Every change is refused with a [BillStoreError] before anything
 * changes, or applied at once (a shared bill's upload follows from its outbox). Suspending, unlike iOS: Room's reads
 * and writes, and a shared list's role (read from Room), suspend.
 */
public interface BillStore {
    /** The list's bills, newest first, now and after every change. */
    public fun observeBills(listId: UUID): Flow<List<BillSnapshot>>

    /** One bill, now and after every change; null once it has gone. */
    public fun observeBill(id: UUID): Flow<BillSnapshot?>

    /** The list's bills, newest first. */
    public suspend fun bills(listId: UUID): List<BillSnapshot>

    public suspend fun bill(id: UUID): BillSnapshot?

    /**
     * Whether the device's user manages the bill: edits it, its lines and people, claims for anyone, closes, reopens and
     * deletes it.
     */
    public suspend fun canManage(bill: BillSnapshot): Boolean

    /** Whether the device's user may set [participant]'s claims now: their own, or anyone's as a manager, on an open bill. */
    public suspend fun canClaim(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean

    /** The device user's place on the bill, if they have one. */
    public fun myParticipantId(bill: BillSnapshot): UUID?

    /**
     * Whether the device's user may say now that [participant] had none of a line (M9.10 §2.1): the bill is open and the place is
     * theirs, or they manage it and the place is a guest's or a former member's. A shared bill also waits for the extras probe
     * ([SharedBills.extrasAvailable]). iOS `canMarkHadNone(for:in:)`.
     */
    public suspend fun canMarkHadNone(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean

    /**
     * Saves a new bill from [draft] (bounded first) with [people] (the device's user is always on it) and returns it.
     * [payer] (one of [people]) is who paid in [BillMode.ONE_PAID]. Each line's `claimants` (a grocery split, M9.9 §1.5) that are on
     * the bill share it evenly ([BillMath.prefilledClaims]).
     */
    public suspend fun create(
        draft: BillDraft,
        listId: UUID?,
        people: List<BillPerson>,
        payer: BillPerson?,
        mode: BillMode,
    ): BillSnapshot

    /** One claim: [parts] of [line] (absolute; 0 unclaims) for [participant]. */
    public suspend fun setClaim(
        parts: Long,
        line: UUID,
        participant: UUID,
        bill: UUID,
    ) {
        setClaims(listOf(BillMath.Claim(line, participant, parts)), bill)
    }

    /**
     * "I didn't have any" (M9.10 §2.4): `true` marks the pair (and sets its parts to 0, in one write); `false` clears the mark,
     * leaving parts at 0. Marking needs [canMarkHadNone]; unmarking, whoever may claim for the place. Nothing changes when the
     * pair is already so. iOS `setHadNone(_:line:participant:bill:)`.
     */
    public suspend fun setHadNone(
        hadNone: Boolean,
        line: UUID,
        participant: UUID,
        bill: UUID,
    )

    /** Several absolute claims at once (Share Among, Split the Rest Evenly): all or nothing. */
    public suspend fun setClaims(
        claims: List<BillMath.Claim>,
        bill: UUID,
    )

    /**
     * The bill's own fields from [bill] (merchant, date, currency, mode, payer, extras, printed total); its lines, people
     * and claims are changed through the calls below.
     */
    public suspend fun update(bill: BillSnapshot)

    /** Adds someone (a member already on the bill isn't added twice) and returns their place's id. */
    public suspend fun addParticipant(
        person: BillPerson,
        bill: UUID,
    ): UUID

    /** Removes someone: their claims become unclaimed. */
    public suspend fun removeParticipant(
        participant: UUID,
        bill: UUID,
    )

    public suspend fun addLine(
        line: BillDraft.Line,
        bill: UUID,
    ): UUID

    public suspend fun updateLine(
        line: BillSnapshot.Line,
        bill: UUID,
    )

    public suspend fun removeLine(
        line: UUID,
        bill: UUID,
    )

    public suspend fun close(bill: UUID)

    public suspend fun reopen(bill: UUID)

    public suspend fun delete(bill: UUID)

    // M8 (docs/plans/designs/M8-balances.md §6, §8.4, §9.1; iOS ServicesBillStore.swift:149-167)

    /** The list's live settlements, newest first (null: unlisted personal ones). */
    public suspend fun settlements(listId: UUID?): List<BillSettlementSnapshot>

    /** Records a settle-up plan (§2.6): one settlement per row, one request for a group. Returns the rows' ids. */
    public suspend fun record(
        plan: SettlementPlan,
        listId: UUID?,
    ): List<UUID>

    /** Whether the device's user may take back (cancel or undo) every row of this payment. */
    public suspend fun canRemove(settlements: List<BillSettlementSnapshot>): Boolean

    /** Whether the device's user may bring back (the toast's Undo) every row of this payment. */
    public suspend fun canRestore(settlements: List<BillSettlementSnapshot>): Boolean

    /** Takes a payment back: every row of its group, at once. */
    public suspend fun remove(settlements: List<BillSettlementSnapshot>)

    /** Brings a payment taken back again: every row of its group, at once. */
    public suspend fun restore(settlements: List<BillSettlementSnapshot>)

    /** Saves a quick expense (§6): a one-line bill, split equally or by shares, closed at creation. */
    public suspend fun createExpense(
        expense: QuickExpense,
        listId: UUID?,
    ): BillSnapshot

    /** Rewrites an expense's line, people, shares and payer (managers only); it stays closed. */
    public suspend fun updateExpense(
        expense: QuickExpense,
        bill: UUID,
    )
}

/**
 * Personal bills (iOS `LocalBillStore`, ServicesBillStore.swift:190-452): on this device only, never sent to our server,
 * kept when their list is deleted (decision D14). The device's user manages every one of them. Room implements it
 * (`RoomBillStore`).
 */
public interface PersonalBillStore : BillStore {
    /** Every personal bill, whatever its list (Receipts ▸ Bills), newest first. */
    public fun observeAllBills(): Flow<List<BillSnapshot>>

    public suspend fun allBills(): List<BillSnapshot>

    /** How many personal bills there are, again after each change: a count, without reading every bill's rows. */
    public fun observeBillCount(): Flow<Int>

    /**
     * Saves [draft] as a private open bill under the ids it is given, with only "You" on it (paid by You, [mode]), and returns it:
     * for a caller whose ids were allocated elsewhere (the Smart Inbox's draft split, whose bill id the server chose; iOS
     * `LocalBillStore.insertBill`). [meId] is "You"'s place.
     */
    public suspend fun createUnder(
        draft: BillDraft,
        billId: UUID,
        meId: UUID,
        mode: BillMode,
    ): BillSnapshot

    /**
     * Every personal payment, whatever its list, newest first, now and again after every change to them, whichever screen or
     * store instance made it (Room's own flow; iOS reads them through `@Query`). The M8 milestone review: Settle Up's view
     * model holds its own environment, so a change signalled only to the Balances screen's never reached it.
     */
    public fun observeSettlements(): Flow<List<BillSettlementSnapshot>>

    // Settlements (M8 builds the UI)

    /** Records who paid whom; a party is [BillSettlementSnapshot.Party.Me] or a guest by name (bounded). Amounts are at least 1. */
    public suspend fun addSettlement(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        amountMinor: Long,
        currency: String,
        listId: UUID?,
        billId: UUID?,
        settledAt: Instant? = null,
    ): UUID

    public suspend fun deleteSettlement(id: UUID)
}

/** Which store a list's bills use (iOS `BillStores.store(for:context:)`, ServicesBillStore.swift:148-172). */
public class BillStores(
    private val shared: SharedBills,
    private val personal: PersonalBillStore,
) {
    /** The server's for a shared list, the device's otherwise (also for no list). */
    public fun store(list: ClearList?): BillStore = if (list?.isSharedRemotely == true) shared else personal
}

/** The checks both stores make before a change (iOS `BillRules`, ServicesBillStore.swift:174-252; M7 §1.1, §1.4, §2.5, §7.5). */
public object BillRules {
    public fun requireOpen(bill: BillSnapshot) {
        if (!bill.isOpen) throw BillStoreError.Closed()
    }

    /** Lines and extras within the server's bounds, or [BillStoreError.TooLarge] / [BillStoreError.TooManyLines]. */
    public fun requireWithinBounds(bill: BillSnapshot) {
        if (bill.lines.size > ServerBounds.BILL_MAX_LINES) throw BillStoreError.TooManyLines()
        if (bill.participants.size > ServerBounds.BILL_MAX_PEOPLE) throw BillStoreError.TooManyPeople()
        if (BillMath.Problem.TooLarge in bill.problems) throw BillStoreError.TooLarge()
        val printed = bill.receiptTotalMinor
        if (printed != null && printed !in 0..ServerBounds.BILL_MAX_MINOR) throw BillStoreError.TooLarge()
    }

    /**
     * [claims] written over the bill's, each for a known line and person, none past what's left of its line: the new bill,
     * or [BillStoreError.Claimed].
     */
    public fun applyingClaims(
        claims: List<BillMath.Claim>,
        bill: BillSnapshot,
    ): BillSnapshot {
        val touched = HashSet<UUID>()
        for (claim in claims) {
            if (bill.line(claim.lineId) == null || bill.participant(claim.participantId) == null) throw BillStoreError.NotFound()
            touched += claim.lineId
        }
        val input = bill.input.applying(claims.map { it.copy(parts = maxOf(0L, it.parts)) })
        // A claim clears the pair's "I didn't have any" (M9.10: a claim always wins); an unclaim keeps it.
        val updated = bill.copy(claims = input.claims, hadNone = input.hadNone)
        for (problem in BillMath.problems(updated.input)) {
            if (problem is BillMath.Problem.Overclaimed && problem.lineId in touched) {
                throw BillStoreError.Claimed(bill.line(problem.lineId)?.name ?: "this line")
            }
        }
        return updated
    }

    /** A line's new quantity mustn't drop below what's claimed of it. */
    public fun requireQuantityHoldsClaims(
        line: BillSnapshot.Line,
        bill: BillSnapshot,
    ) {
        val claimed =
            bill.claims
                .filter { it.lineId == line.id && it.parts > 0 && bill.participant(it.participantId) != null }
                .sumOf { it.parts }
        if (claimed > line.quantity * BillMath.PARTS_PER_UNIT) throw BillStoreError.UnclaimFirst(line.name)
    }

    // Grocery splits and "I didn't have any" (M9d §1.5, §2.1, §2.4; iOS ServicesBillStore.swift `BillRules`)

    /**
     * A new bill's pre-filled claims (a grocery split, §1.5): each draft line's `claimants`, as [place] maps them to the bill's
     * places (anyone not on the bill is left out; someone named twice counts once), share that line evenly. The bill with them,
     * and the claims in the order they're sent: lines in step order, people in rank order ([BillMath.prefilledClaims]). A draft
     * without claimants gives the bill back as it was.
     */
    public fun prefilling(
        draft: BillDraft,
        into: BillSnapshot,
        place: (BillPerson) -> UUID?,
    ): Prefilled {
        val groups = LinkedHashMap<UUID, List<UUID>>()
        for (line in draft.lines) {
            if (line.claimants.isEmpty() || into.line(line.id) == null) continue
            val ids = mutableListOf<UUID>()
            for (person in line.claimants) {
                val id = place(person) ?: continue
                if (into.participant(id) == null || id in ids) continue
                ids += id
            }
            if (ids.isNotEmpty()) groups[line.id] = ids
        }
        if (groups.isEmpty()) return Prefilled(into, emptyList())
        val claims = BillMath.prefilledClaims(groups, into.input).filter { it.parts > 0 }
        return Prefilled(applyingClaims(claims, into), claims)
    }

    /** What [prefilling] makes: the bill with the claims in, and the claims in the order they're sent. */
    public data class Prefilled(
        val bill: BillSnapshot,
        val claims: List<BillMath.Claim>,
    )

    /**
     * Whether the device's user may mark [participant]'s place "I didn't have any" (§2.1, decision H2): their own place
     * ([mine]), or, when they [manages] the bill, a guest's or a former member's. Never another member's, managers included (the
     * server refuses it: "Only they can say they had none"). On a personal bill that's "You" and every guest. Whether the bill is
     * open is the caller's to check.
     */
    public fun canMarkHadNone(
        participant: UUID,
        bill: BillSnapshot,
        mine: UUID?,
        manages: Boolean,
    ): Boolean {
        val person = bill.participant(participant) ?: return false
        if (participant == mine) return true
        if (!manages) return false
        return when (person.kind) {
            BillSnapshot.Participant.Kind.Guest, BillSnapshot.Participant.Kind.Former -> true
            BillSnapshot.Participant.Kind.Me, is BillSnapshot.Participant.Kind.Member -> false
        }
    }

    /**
     * Whether `setHadNone(hadNone, …)` would change nothing: the pair is already marked with no parts, or (unmarking) isn't
     * marked. A `false` on a claimed pair must not go out: it would send `{parts: 0}` and unclaim it.
     */
    public fun hasHadNone(
        hadNone: Boolean,
        line: UUID,
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean {
        val marked = BillMath.LinePerson(line, participant) in bill.hadNone
        return if (hadNone) marked && bill.parts(participant, line) == 0L else !marked
    }

    /** The bill with the pair marked (its claim goes: a mark has no parts) or unmarked (parts stay at 0). */
    public fun settingHadNone(
        hadNone: Boolean,
        line: UUID,
        participant: UUID,
        bill: BillSnapshot,
    ): BillSnapshot {
        val pair = BillMath.LinePerson(line, participant)
        return if (hadNone) {
            bill.copy(
                claims = bill.claims.filterNot { it.lineId == line && it.participantId == participant },
                hadNone = bill.hadNone + pair,
            )
        } else {
            bill.copy(hadNone = bill.hadNone - pair)
        }
    }

    /** A bounded line (name cut, quantity and amounts clamped), or null when its name is empty. */
    public fun boundedLine(line: BillSnapshot.Line): BillSnapshot.Line? {
        val name = ServerBounds.billText(line.name, ServerBounds.BILL_LINE_NAME_LENGTH) ?: return null
        return line.copy(
            name = name,
            quantity = ServerBounds.billQuantity(line.quantity),
            unitPriceMinor = line.unitPriceMinor?.let(ServerBounds::billAmount),
            totalMinor = ServerBounds.billAmount(line.totalMinor),
        )
    }

    /** A guest's name as stored, or null when nothing is left. */
    public fun guestName(name: String): String? = ServerBounds.billText(name, ServerBounds.BILL_GUEST_NAME_LENGTH)

    /** The bill's own fields from [edited] over [bill] (bounded), keeping its lines, people and claims. */
    public fun header(
        edited: BillSnapshot,
        bill: BillSnapshot,
    ): BillSnapshot =
        bill.copy(
            source = edited.source,
            mode = edited.mode,
            payerParticipantId = edited.payerParticipantId,
            currency = BillDraft.validCurrency(edited.currency) ?: bill.currency,
            merchant = ServerBounds.billText(edited.merchant, ServerBounds.BILL_MERCHANT_LENGTH),
            billDate = BillDraft.validDate(edited.billDate),
            service = edited.service,
            tip = edited.tip,
            tax = edited.tax,
            discount = edited.discount,
            receiptTotalMinor = edited.receiptTotalMinor,
        )

    /** The next position after the last one (a new line or person goes last). */
    public fun nextPosition(positions: List<Int>): Int = minOf((positions.maxOrNull() ?: -1) + 1, 10_000)

    // Quick expenses (M8 §6)

    /** A person as one store keeps them on a bill: the key that tells two people apart, the place's kind and its stored name. */
    public data class Place(
        val key: BillPerson,
        val kind: BillSnapshot.Participant.Kind,
        val name: String?,
    )

    /**
     * The bill a quick expense makes over [bill] (a new one, or the expense being edited): source `expense`, one-paid, the
     * draft's one line (an edited bill's line keeps its id), no extras, a place for each person in the split and for the payer
     * outside it (then each of [always] not yet on it), the split's parts as claims, and the payer. People already on the
     * edited bill keep their places (and positions); anyone else's place goes. [place] is how this store keeps a person (null:
     * refused). [placeId], for a new expense saved under the bill its sheet previewed: the id a new place in the split gets, from
     * the person as the sheet named them ([com.mwbm.clearlist.core.featureslogic.ExpenseForm.placeId]), so a tied penny lands
     * where the preview showed it (one already on the bill gets a fresh one). The status is the caller's (iOS
     * `BillRules.expense`, ServicesBillStore.swift:94-175).
     */
    public fun expense(
        expense: QuickExpense,
        bill: BillSnapshot,
        always: List<Place> = emptyList(),
        place: (BillPerson) -> Place?,
        placeId: ((BillPerson) -> UUID)? = null,
    ): BillSnapshot {
        val problems = expense.validate()
        if (QuickExpense.Problem.AMOUNT in problems) throw BillStoreError.TooLarge()
        val payerPerson = expense.payer
        if (problems.isNotEmpty() || payerPerson == null) throw BillStoreError.NotFound()
        // The split without repeats (someone twice is one place), each with their weight.
        val split = mutableListOf<Place>()
        val weights = mutableListOf<Long>()
        // A place's key → the person as the sheet named them.
        val named = HashMap<BillPerson, BillPerson>()
        for ((index, person) in expense.people.withIndex()) {
            val each = place(person) ?: throw BillStoreError.Forbidden()
            if (split.any { it.key == each.key }) continue
            split += each
            named[each.key] = person
            weights += expense.weights?.get(index) ?: 1L
        }
        val payer = place(payerPerson) ?: throw BillStoreError.Forbidden()
        val parts = QuickSplit.parts(weights)
        val draft = expense.draft()
        val drafted = draft.lines.firstOrNull() ?: throw BillStoreError.NotFound()
        val line =
            BillSnapshot.Line(
                id = bill.lines.firstOrNull()?.id ?: drafted.id,
                name = drafted.name,
                quantity = 1,
                unitPriceMinor = null,
                totalMinor = drafted.totalMinor,
                position = 0,
            )
        val everyone = split.toMutableList()
        for (extra in listOf(payer) + always) if (everyone.none { it.key == extra.key }) everyone += extra

        fun held(person: Place): BillSnapshot.Participant? =
            bill.participants.firstOrNull { existing ->
                when (val kind = person.kind) {
                    BillSnapshot.Participant.Kind.Me -> existing.kind == BillSnapshot.Participant.Kind.Me
                    is BillSnapshot.Participant.Kind.Member -> existing.userId == kind.userId
                    BillSnapshot.Participant.Kind.Guest -> existing.isGuest && existing.name == person.name
                    BillSnapshot.Participant.Kind.Former -> false
                }
            }
        val positions = bill.participants.map { it.position }.toMutableList()
        val ids = HashMap<BillPerson, UUID>()
        val people =
            everyone
                .map { person ->
                    val existing = held(person)
                    if (existing != null) {
                        ids[person.key] = existing.id
                        existing
                    } else {
                        val position = nextPosition(positions)
                        positions += position
                        val wanted = named[person.key]?.let { placeId?.invoke(it) }?.takeIf { id -> bill.participants.none { it.id == id } }
                        BillSnapshot.Participant(wanted ?: UUID.randomUUID(), person.kind, person.name, position).also {
                            ids[person.key] =
                                it.id
                        }
                    }
                }.sortedWith(compareBy({ it.position }, { it.id.toString().lowercase() }))
        val claims =
            split
                .zip(parts)
                .mapNotNull { (person, share) ->
                    val id = ids[person.key]
                    if (share > 0 && id != null) BillMath.Claim(line.id, id, share) else null
                }.sortedWith(compareBy({ it.lineId.toString() }, { it.participantId.toString() }))
        return bill.copy(
            source = BillSource.EXPENSE,
            mode = BillMode.ONE_PAID,
            currency = draft.currency,
            merchant = draft.merchant,
            billDate = draft.billDate,
            service = BillMath.Extra.ZERO,
            tip = BillMath.Extra.ZERO,
            tax = BillMath.Extra.ZERO,
            discount = BillMath.Extra.ZERO,
            receiptTotalMinor = null,
            lines = listOf(line),
            participants = people,
            claims = claims,
            payerParticipantId = ids[payer.key],
        )
    }

    // Settlements (M8 §2.6)

    /**
     * A plan's rows within the server's bounds: 1...20 rows of 1...10^9 each, two different people, none a former member, and a
     * converted plan's paid fields valid. [BillStoreError.PaymentTooLarge] / [BillStoreError.PaymentRefused].
     */
    public fun requireRecordable(plan: SettlementPlan) {
        if (plan.rows.isEmpty() || plan.rows.size > ServerBounds.SETTLEMENT_MAX_ROWS) throw BillStoreError.PaymentTooLarge()
        for (row in plan.rows) {
            if (row.amountMinor !in 1..ServerBounds.BILL_MAX_MINOR) throw BillStoreError.PaymentTooLarge()
            if (row.from == row.to || row.from == BillSettlementSnapshot.Party.Former || row.to == BillSettlementSnapshot.Party.Former) {
                throw BillStoreError.PaymentRefused()
            }
            if (BillDraft.validCurrency(row.currency) != row.currency) throw BillStoreError.PaymentRefused()
        }
        val paid = plan.paid ?: return
        if (paid.minor !in 0..ServerBounds.BILL_MAX_MINOR ||
            BillDraft.validCurrency(paid.currency) != paid.currency ||
            BillDraft.validDate(paid.fxDate) != paid.fxDate ||
            paid.fxDate < EARLIEST_FX_DATE
        ) {
            throw BillStoreError.PaymentRefused()
        }
    }

    /** The server's `fx_date` floor (the ECB's first day, `bill_settlements_guard`). */
    private const val EARLIEST_FX_DATE: String = "1999-01-04"
}
