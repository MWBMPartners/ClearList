package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.PaymentRow
import com.mwbm.clearlist.core.featureslogic.SettlementAlertRoute
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// What the Balances screen's buttons do (holiday plan M8, docs/plans/designs/M8-balances.md §3.5, §9.3, §9.10): Confirm, "I haven't
// received it", Cancel Payment, Remove Payment and their Undo, and what the recipient's prompt opens. A payment's rows are answered,
// taken back and brought back as a whole, with one call each; the toast says what happened and, when it can be undone, which rows an
// Undo brings back. iOS: ServicesBalanceActions.swift, UtilitiesBalancePending.swift:214-266.

/** The recipient's side of the two-sided settlement ([SharedBills]; iOS `PaymentAnswering`). */
public interface PaymentAnswering {
    public suspend fun confirm(settlement: BillSettlementSnapshot)

    public suspend fun decline(settlement: BillSettlementSnapshot)
}

/** A line under the screen ("Payment removed.") with an Undo that brings [undo] back (iOS `PaymentToast`). */
public data class PaymentToast(
    val message: String,
    val undo: List<BillSettlementSnapshot>?,
    val id: UUID = UUID.randomUUID(),
)

/** iOS `BalanceActions` (ServicesBalanceActions.swift:24-65). */
public class BalanceActions(
    private val store: BillStore,
    /** Null on a personal scope, where nothing waits for anyone. */
    private val answerer: PaymentAnswering?,
) {
    /** "Confirm": the whole payment counts (one answer for the group). */
    public suspend fun confirm(row: PaymentRow): PaymentToast {
        val first = row.rows.firstOrNull()
        if (!row.canConfirm || answerer == null || first == null) throw BillStoreError.PaymentForbidden()
        answerer.confirm(first)
        return PaymentToast(CONFIRMED, null)
    }

    /** "I haven't received it" / "Not Yet" (after its alert): final, the whole payment. */
    public suspend fun decline(row: PaymentRow) {
        val first = row.rows.firstOrNull()
        if (!row.canDecline || answerer == null || first == null) throw BillStoreError.PaymentForbidden()
        answerer.decline(first)
    }

    /** "Cancel Payment": takes the whole pending payment back; Undo records it again. */
    public suspend fun cancel(row: PaymentRow): PaymentToast {
        if (!row.canCancel || !store.canRemove(row.rows)) throw BillStoreError.PaymentForbidden()
        store.remove(row.rows)
        return PaymentToast(CANCELLED, if (store.canRestore(row.rows)) row.rows else null)
    }

    /** "Remove Payment" on a confirmed payment (every row of its group). */
    public suspend fun remove(payment: List<BillSettlementSnapshot>): PaymentToast {
        if (!store.canRemove(payment)) throw BillStoreError.PaymentForbidden()
        store.remove(payment)
        return PaymentToast(REMOVED, if (store.canRestore(payment)) payment else null)
    }

    /** The toast's Undo. */
    public suspend fun restore(payment: List<BillSettlementSnapshot>) {
        if (!store.canRestore(payment)) throw BillStoreError.PaymentForbidden()
        store.restore(payment)
    }

    public companion object {
        public const val CONFIRMED: String = "Payment confirmed."
        public const val CANCELLED: String = "Payment cancelled."
        public const val REMOVED: String = "Payment removed."
    }
}

/** What the recipient's prompt opens on the Balances screen now (§9.10; iOS `PaymentPromptChoice`). */
public sealed interface PaymentPromptChoice {
    /** The payment a refused record pointed at ("...waiting for you to confirm it"): open it and clear the request. */
    public data class Request(
        val settlement: BillSettlementSnapshot,
        val request: SettlementPromptRequest,
    ) : PaymentPromptChoice

    /** That payment hasn't loaded yet: nothing now (the pull brings it). */
    public data object WaitingForRequest : PaymentPromptChoice

    /** The payment a tapped alert named, which is mine to answer: open it even if it was asked about before. */
    public data class Focus(
        val settlement: BillSettlementSnapshot,
    ) : PaymentPromptChoice

    /** The first payment waiting for me that this session hasn't asked about. */
    public data class Next(
        val settlement: BillSettlementSnapshot,
    ) : PaymentPromptChoice

    public data object None : PaymentPromptChoice

    public companion object {
        /**
         * In that order. [focus] is the alert's payment (a row's or a group's id) until its prompt has been considered
         * ([focusConsidered]); [live] the scope's live settlements; [toConfirm] one row per payment waiting for me
         * ([SharedBills.toConfirm]), oldest first; [asked] the payments asked about this session (by group, else id).
         */
        public fun choose(
            request: SettlementPromptRequest?,
            listIds: List<UUID>,
            focus: UUID?,
            focusConsidered: Boolean,
            live: List<BillSettlementSnapshot>,
            canAnswer: (BillSettlementSnapshot) -> Boolean,
            toConfirm: List<BillSettlementSnapshot>,
            asked: Set<UUID>,
        ): PaymentPromptChoice {
            if (request != null && request.listId in listIds) {
                val settlement = live.firstOrNull { it.id == request.settlementId } ?: return WaitingForRequest
                return Request(settlement, request)
            }
            if (focus != null && !focusConsidered) {
                val settlement = live.firstOrNull { it.id == focus || it.groupId == focus }
                if (settlement != null && canAnswer(settlement)) return Focus(settlement)
            }
            toConfirm.firstOrNull { (it.groupId ?: it.id) !in asked }?.let { return Next(it) }
            return None
        }
    }
}

/**
 * The payments the recipient's prompt has already asked about this session (§9.10: once per payment). Forgotten with the account
 * ([SharedBills.resetForAccountTransition]; iOS `PaymentPromptMemory`).
 */
public class PaymentPromptMemory {
    private val askedSet: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    public val asked: Set<UUID> get() = askedSet.toSet()

    /** The first payment of [candidates] (one row per payment, as `toConfirm` gives them) not asked about yet. */
    public fun next(candidates: List<BillSettlementSnapshot>): BillSettlementSnapshot? =
        candidates.firstOrNull { (it.groupId ?: it.id) !in askedSet }

    public fun markAsked(settlement: BillSettlementSnapshot) {
        askedSet.add(settlement.groupId ?: settlement.id)
    }

    public fun reset() {
        askedSet.clear()
    }
}

/**
 * The screen on top's wait for the payment [stored] names (iOS `SettlementAlertRoute.wait`, UtilitiesBalancePending.swift:196-211):
 * [known] (its scope's live and declined settlements, read afresh each time) is looked at up to [attempts] times, with [pause]
 * between (false once cancelled): 40 × 0.5 s, so 20 s while the list's payments load.
 */
public suspend fun SettlementAlertRoute.wait(
    stored: String,
    attempts: Int = SettlementAlertRoute.ATTEMPTS,
    known: () -> List<BillSettlementSnapshot>,
    pause: suspend () -> Boolean,
): SettlementAlertRoute.Wait {
    repeat(attempts) {
        match(stored, known())?.let { return SettlementAlertRoute.Wait.Found(it.groupId ?: it.id) }
        if (!pause()) return SettlementAlertRoute.Wait.Cancelled
    }
    return SettlementAlertRoute.Wait.GaveUp
}
