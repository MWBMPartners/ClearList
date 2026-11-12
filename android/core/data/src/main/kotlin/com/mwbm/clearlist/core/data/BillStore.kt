package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

// The bill stores (holiday plan M7, docs/plans/designs/M7-bills.md §5.1; iOS ServicesBillStore.swift): one API for the bill
// screens whichever tier a bill lives on. A shared list's bills go through [SharedBills] (server rows, a read cache and an
// offline outbox); a personal list's bills, and Receipts ▸ Split a Bill, go through [PersonalBillStore] (Room, written at
// once; `RoomBillStore` in `:core:database`). Both apply the same rules ([BillRules]): a closed bill changes only by being
// reopened or deleted, managers edit it, everyone else claims only for themselves, and nothing passes the server's bounds.

/** Someone to put on a bill (iOS `BillPerson`, ServicesBillStore.swift:17-25). */
public sealed interface BillPerson {
    /** The device's user: "You" on a personal bill, their membership on a shared one. */
    public data object Me : BillPerson

    /** A member of the shared list (shared bills only). */
    public data class Member(
        val userId: String,
    ) : BillPerson

    /** A guest, by name (bounded to [ServerBounds.BILL_GUEST_NAME_LENGTH]). */
    public data class Guest(
        val name: String,
    ) : BillPerson
}

/**
 * Why a bill change was refused before it was made (iOS `BillStoreError`, ServicesBillStore.swift:27-62); [message] is
 * the text the screens show, iOS's `errorDescription` word for word (`IosBillSourcesTest`). The outbox's refusals arrive
 * in [SharedBills.lastError] instead.
 */
public sealed class BillStoreError(
    message: String,
) : Exception(message) {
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

    /** A claim on a line a manager removed meanwhile (the outbox's refusal, M7 review N1; ServicesBillStore.swift:39-40, :57). */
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
     * Saves a new bill from [draft] (bounded first) with [people] (the device's user is always on it) and returns it.
     * [payer] (one of [people]) is who paid in [BillMode.ONE_PAID].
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

    // Settlements (M8 builds the UI)

    /** The settlements recorded on [listId] (null: those of no list), newest first. */
    public suspend fun settlements(listId: UUID?): List<BillSettlementSnapshot>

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

/** Which store a list's bills use (iOS `BillStores.store(for:context:)`, ServicesBillStore.swift:103-108). */
public class BillStores(
    private val shared: SharedBills,
    private val personal: PersonalBillStore,
) {
    /** The server's for a shared list, the device's otherwise (also for no list). */
    public fun store(list: ClearList?): BillStore = if (list?.isSharedRemotely == true) shared else personal
}

/** The checks both stores make before a change (iOS `BillRules`, ServicesBillStore.swift:110-186; M7 §1.1, §1.4, §2.5, §7.5). */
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
        val updated = bill.copy(claims = input.claims)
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
}
