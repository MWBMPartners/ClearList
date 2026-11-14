package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.SwiftText
import java.time.Instant
import java.util.Locale
import java.util.UUID

// What the Balances screen shows of payments the two people haven't both agreed to yet (holiday plan M8,
// docs/plans/designs/M8-balances.md §3.5, §9.3 "Waiting to Be Confirmed", §9.10): one row per payment (a group's rows
// together), its words and actions by who the device's user is, the history of confirmed payments, and the route a tapped
// alert takes. A port of iOS's UtilitiesBalancePending.swift, pure; its tests are BalanceScreensTest.

/** One payment under "Waiting to Be Confirmed": a pending payment (its rows together by group) or a declined one. */
public data class PaymentRow(
    /** The payment's first row by id. */
    val id: UUID,
    /** Every row of the payment (the group's, else the one). */
    val rows: List<BillSettlementSnapshot>,
    val role: Role,
    /** A converted settle-up (the paid fields are set). */
    val converted: Boolean,
    val text: String,
    /** "Alex" (who gets told "I haven't received it"). */
    val payerName: String,
    /** "Sam" (who confirms it). */
    val confirmerName: String,
    val date: Instant?,
) {
    public enum class Role {
        /** The device's user is the one who confirms it: Confirm / I haven't received it. */
        TO_CONFIRM,

        /** The device's user recorded it and waits: Cancel Payment. */
        WAITING,

        /** Declined: its payer or recorder is told, and can Dismiss. */
        DECLINED,

        /** Someone else's: no actions. */
        OTHERS,
    }

    val canConfirm: Boolean get() = role == Role.TO_CONFIRM
    val canDecline: Boolean get() = role == Role.TO_CONFIRM
    val canCancel: Boolean get() = role == Role.WAITING
    val canDismiss: Boolean get() = role == Role.DECLINED

    /** "I haven't received it", or "Not Yet" for a converted settle-up. */
    val declineLabel: String get() = if (converted) "Not Yet" else "I haven't received it"

    /** The decline alert's title (§9.3). */
    val declineTitle: String
        get() = if (converted) "Tell $payerName you're not settled up?" else "Tell $payerName you haven't received it?"

    /** The decline alert's confirming button. */
    val declineButton: String get() = if (converted) "Not Settled" else "I Haven't Received It"

    /** The recipient's prompt (§9.10): its message. */
    val promptMessage: String get() = if (converted) "Confirm it if that's right." else "Confirm it once the money has arrived."
}

/** iOS `PaymentRows` (UtilitiesBalancePending.swift:52-133). */
public object PaymentRows {
    /**
     * The "Waiting to Be Confirmed" rows: the scope's live pending payments, and the declined ones the device's user paid or
     * recorded ([declined], already limited to 30 days and not dismissed), one per payment. Order: mine to answer first, then mine
     * waiting, then declined, then others', each by date descending, then id. [me] is the device's lowercase user id; null (a
     * personal scope) has nothing to wait for.
     */
    public fun rows(
        live: List<BillSettlementSnapshot>,
        declined: List<BillSettlementSnapshot>,
        me: String?,
        names: BalanceNames,
        ledger: BalanceLedger,
        locale: Locale = Locale.getDefault(),
    ): List<PaymentRow> {
        val mine = me?.let(SwiftText::lowercased) ?: return emptyList()
        val rows = mutableListOf<PaymentRow>()
        for (payment in group(live.filter(BalanceMath::isPending))) rows += row(payment, false, mine, names, ledger, locale)
        for (payment in group(declined)) rows += row(payment, true, mine, names, ledger, locale)
        return rows.sortedWith { first, second ->
            when {
                first.role != second.role -> first.role.ordinal.compareTo(second.role.ordinal)
                first.date != second.date -> (second.date ?: Instant.MIN).compareTo(first.date ?: Instant.MIN)
                else -> first.id.toString().compareTo(second.id.toString())
            }
        }
    }

    /** The rows by payment: a group's rows together (by id), else one each. */
    public fun group(settlements: List<BillSettlementSnapshot>): List<List<BillSettlementSnapshot>> {
        val order = mutableListOf<UUID>()
        val byKey = HashMap<UUID, MutableList<BillSettlementSnapshot>>()
        for (settlement in settlements.sortedBy { it.id.toString() }) {
            val key = settlement.groupId ?: settlement.id
            if (key !in byKey) order += key
            byKey.getOrPut(key) { mutableListOf() } += settlement
        }
        return order.mapNotNull { byKey[it] }
    }

    /** The payment's amount: a converted group's paid total, else the rows added up. */
    public fun amount(payment: List<BillSettlementSnapshot>): Pair<Long, String> {
        val first = payment[0]
        val minor = first.paidMinor
        val currency = first.paidCurrency
        if (minor != null && currency != null) return minor to currency
        var total = 0L
        for (settlement in payment) total += settlement.amountMinor
        return total to first.currency
    }

    private fun row(
        payment: List<BillSettlementSnapshot>,
        declined: Boolean,
        me: String,
        names: BalanceNames,
        ledger: BalanceLedger,
        locale: Locale,
    ): PaymentRow {
        val first = payment[0]
        val converted = first.paidMinor != null
        val (minor, currency) = amount(payment)
        val amountText = MinorUnits.text(minor, currency, locale)

        fun name(id: String?): String = id?.let { names.name(PartyKey.member(it), ledger) } ?: "Someone"

        fun partyName(party: BillSettlementSnapshot.Party): String = names.name(PartyKey.of(party), ledger)
        val recorder = first.createdBy?.let(SwiftText::lowercased)
        val confirmer = first.confirmerId
        val payerId = BillSettlementSnapshot.userId(first.from)
        // The person who must answer, and the one who's told: a converted settle-up's other side is its recorder.
        val confirmerName = name(confirmer)
        val payerName = if (converted) name(recorder) else partyName(first.from)
        val role: PaymentRow.Role
        val text: String
        if (declined) {
            role = PaymentRow.Role.DECLINED
            text =
                if (converted) {
                    "$confirmerName hasn't agreed to your settle-up of $amountText yet"
                } else {
                    "$confirmerName hasn't received your $amountText yet"
                }
        } else if (confirmer == me) {
            role = PaymentRow.Role.TO_CONFIRM
            text =
                when {
                    converted -> "${name(recorder)} says you're settled up: $amountText in total"
                    recorder == payerId -> "${partyName(first.from)} says they paid you $amountText"
                    else -> "${name(recorder)} says ${partyName(first.from)} paid you $amountText"
                }
        } else if (recorder == me) {
            role = PaymentRow.Role.WAITING
            text =
                when {
                    converted -> "Settled up as $amountText, waiting for $confirmerName to confirm"
                    payerId == me -> "$amountText sent, waiting for $confirmerName to confirm"
                    else ->
                        "${partyName(first.from)} paid ${partyName(first.to)} $amountText, waiting for ${partyName(first.to)} to confirm"
                }
        } else {
            role = PaymentRow.Role.OTHERS
            text = "${partyName(first.from)} paid ${partyName(first.to)} $amountText, waiting to be confirmed"
        }
        return PaymentRow(first.id, payment, role, converted, text, payerName, confirmerName, first.settledAt ?: first.createdAt)
    }
}

// The confirmed history, and the Settle Up rows' pending line

/** iOS `BalanceHistory` (UtilitiesBalancePending.swift:136-148). */
public object BalanceHistory {
    /** The payments that count (§2.4): live settlements that aren't waiting for their recipient, newest first. */
    public fun rows(settlements: List<BillSettlementSnapshot>): List<BillSettlementSnapshot> =
        BalanceMath.history(settlements.filter { !BalanceMath.isPending(it) })

    /** Every row of the payment [settlement] is part of among [all] (its group, else itself). */
    public fun payment(
        settlement: BillSettlementSnapshot,
        all: List<BillSettlementSnapshot>,
    ): List<BillSettlementSnapshot> {
        val group = settlement.groupId ?: return listOf(settlement)
        val rows = all.filter { it.groupId == group }
        return if (rows.isEmpty()) listOf(settlement) else rows.sortedBy { it.id.toString() }
    }
}

/** iOS `BalanceRowState` (UtilitiesBalancePending.swift:150-160). */
public object BalanceRowState {
    /** What's left of a transfer to settle once the payment already waiting for its recipient is taken off. */
    public fun remaining(
        row: BalanceRow,
        ledger: BalanceLedger,
    ): Long = maxOf(0L, row.amount - ledger.pendingAmount(row.from, row.to, row.currency))

    /** Whether a converted settle-up may be offered for this pair: not while a payment between them waits. */
    public fun pairHasPending(
        me: String,
        other: String,
        ledger: BalanceLedger,
    ): Boolean = ledger.pending.any { (it.from == me && it.to == other) || (it.from == other && it.to == me) }
}

/** "£10.00 waiting to be confirmed": a Settle Up row's second line when its payment is on its way (iOS `BalanceText.rowPending`). */
public fun BalanceText.rowPending(
    minor: Long,
    currency: String,
    locale: Locale = Locale.getDefault(),
): String = "${MinorUnits.text(minor, currency, locale)} waiting to be confirmed"

// A tapped alert (§9.10)

/** iOS `SettlementAlertRoute` (UtilitiesBalancePending.swift:174-212). */
public object SettlementAlertRoute {
    /** The looks [wait] takes, half a second apart: 20 s while the list's payments load. */
    public const val ATTEMPTS: Int = 40

    /** How long [wait]'s pause is. */
    public const val PAUSE_MILLIS: Long = 500

    /**
     * The payment a tapped alert's `clearlist.openSettlementID` names, among the scope's live and declined settlements: the row
     * with that id, or any row of the group it's part of. Null while it hasn't loaded.
     */
    public fun match(
        stored: String,
        settlements: List<BillSettlementSnapshot>,
    ): BillSettlementSnapshot? {
        val id = Ids.parse(SwiftText.trimmed(stored)) ?: return null
        return settlements.firstOrNull { it.id == id } ?: settlements.firstOrNull { it.groupId == id }
    }

    /** How waiting for a tapped alert's payment ended. */
    public sealed interface Wait {
        /** It loaded: open Balances focused on this payment (its group's id, else its own) and forget the key. */
        public data class Found(
            val focus: UUID,
        ) : Wait

        /** It never loaded: forget the key. */
        public data object GaveUp : Wait

        /** The screen went meanwhile: keep the key for the screen that comes next. */
        public data object Cancelled : Wait
    }
}
