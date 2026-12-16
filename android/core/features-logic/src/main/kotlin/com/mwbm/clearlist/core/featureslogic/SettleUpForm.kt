package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.MinorUnits
import java.util.Locale
import java.util.UUID

// Everything a Balances screen and its Settle Up sheet read, worked out once per render, and what the sheet records (holiday plan
// M8, docs/plans/designs/M8-balances.md §9.3, §9.4). Ports of iOS's `BalanceContext` (ViewsBalancesView.swift:29-47) and the
// computed properties of `SettleUpSheet` (ViewsSettleUpSheet.swift:44-100), pure so they can be tested.

/** What a Balances screen adds up, and who is looking at it (iOS `BalanceContext`). */
public data class BalanceContext(
    val recordListId: UUID?,
    val listIds: List<UUID>,
    val isShared: Boolean,
    /** The device user's lowercase id on a shared scope. */
    val me: String?,
    val names: BalanceNames,
    val ledger: BalanceLedger,
    val rows: List<BalanceRow>,
    val home: String,
    val table: FxTable?,
    /** The footer's caution, by what the scope's bills are (receipts, or only expenses). */
    val compliance: String = BalanceText.COMPLIANCE,
) {
    val myKey: String get() = names.myKey

    /** The recorder's key for a plan's status (null on a personal scope, where everything counts at once). */
    val recorderKey: String? get() = if (isShared) myKey else null
}

/** The Settle Up sheet's inputs and what they make (iOS `SettleUpSheet`'s computed properties). */
public data class SettleUpForm(
    val context: BalanceContext,
    val row: BalanceRow,
    val amountText: String,
    /** "Settle Everything in GBP" is on. */
    val convert: Boolean = false,
    val locale: Locale = Locale.getDefault(),
) {
    private val names: BalanceNames get() = context.names
    private val ledger: BalanceLedger get() = context.ledger

    /** What's left of the transfer once the payment already waiting for its recipient is taken off. */
    val remaining: Long get() = BalanceRowState.remaining(row, ledger)

    /** The other person of a row I'm a party to. */
    val other: String?
        get() =
            when {
                names.isMe(row.from) -> row.to
                names.isMe(row.to) -> row.from
                else -> null
            }

    /** "Settle Everything in GBP" (§2.6): offered between me and one other person across several currencies. */
    val convertedPlan: ConvertedPlan?
        get() {
            val other = other ?: return null
            val table = context.table ?: return null
            if (BalanceRowState.pairHasPending(context.myKey, other, ledger)) return null
            return SettleUp.converted(context.myKey, other, context.rows, context.home, table)
        }

    val converting: ConvertedPlan? get() = if (convert) convertedPlan else null

    val parsed: Long? get() = MinorUnits.parse(amountText, row.currency, locale)

    val amountInRange: Boolean get() = parsed?.let { it in 1..remaining } ?: false

    /** What's recorded: the converted plan, or the per-currency row (chunked above 10⁹), with its status. */
    public fun plan(groupId: UUID = UUID.randomUUID()): SettlementPlan? {
        converting?.let { return SettleUp.plan(it, ledger.parties, context.recorderKey, groupId) }
        val amount = parsed
        if (amount == null || !amountInRange) return null
        return SettleUp.plan(row, amount, ledger.parties, context.recorderKey, groupId)
    }

    /** The amount is in range but no plan can be made (a party can't be settled with, or it's too large). */
    val tooLarge: Boolean get() = converting == null && amountInRange && plan() == null

    /** The payment will wait for its recipient ("Mark as Sent"). */
    val waits: Boolean get() = plan()?.status == BillSettlementStatus.PENDING

    /** Who pays and who is paid, following the converted plan when it's on. */
    val payerKey: String get() = converting?.payer ?: row.from

    val payeeKey: String get() = converting?.let { if (it.payer == it.me) it.other else it.me } ?: row.to

    /** The amount the pay links carry: the converted total, else the typed amount. */
    val payAmount: Pair<Long, String>?
        get() {
            converting?.let { return it.paid to it.paidCurrency }
            val amount = parsed
            if (amount == null || !amountInRange) return null
            return amount to row.currency
        }

    /** The person who confirms a payment waiting for them: its recipient, or a converted plan's other person. */
    val confirmerName: String get() = names.name(converting?.other ?: row.to, ledger)
}
