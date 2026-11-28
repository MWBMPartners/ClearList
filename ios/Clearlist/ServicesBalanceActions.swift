//
//  ServicesBalanceActions.swift
//  Clearlist
//
//  What the Balances screen's buttons do (holiday plan M8, docs/plans/designs/M8-balances.md §3.5, §9.3,
//  §9.10): Confirm, "I haven't received it", Cancel Payment, Remove Payment and their Undo. A payment's rows are
//  answered, taken back and brought back as a whole, with one call each; the toast says what happened and, when it
//  can be undone, which rows an Undo brings back.
//

import Foundation

/// The recipient's side of the two-sided settlement (`SharedBills`).
@MainActor protocol PaymentAnswering: AnyObject {
    func confirm(settlement: BillSettlementSnapshot) throws
    func decline(settlement: BillSettlementSnapshot) throws
}

extension SharedBills: PaymentAnswering {}

/// A line under the screen ("Payment removed.") with an Undo that brings `undo` back.
struct PaymentToast: Equatable, Identifiable {
    let id = UUID()
    var message: String
    var undo: [BillSettlementSnapshot]?
}

@MainActor struct BalanceActions {
    let store: BillStore
    /// Nil on a personal scope, where nothing waits for anyone.
    let answerer: PaymentAnswering?

    /// "Confirm": the whole payment counts (one answer for the group).
    func confirm(_ row: PaymentRow) throws -> PaymentToast {
        guard row.canConfirm, let answerer, let first = row.rows.first else { throw BillStoreError.paymentForbidden }
        try answerer.confirm(settlement: first)
        return PaymentToast(message: "Payment confirmed.", undo: nil)
    }

    /// "I haven't received it" / "Not Yet" (after its alert): final, the whole payment.
    func decline(_ row: PaymentRow) throws {
        guard row.canDecline, let answerer, let first = row.rows.first else { throw BillStoreError.paymentForbidden }
        try answerer.decline(settlement: first)
    }

    /// "Cancel Payment": takes the whole pending payment back; Undo records it again.
    func cancel(_ row: PaymentRow) throws -> PaymentToast {
        guard row.canCancel, store.canRemove(row.rows) else { throw BillStoreError.paymentForbidden }
        try store.remove(settlements: row.rows)
        return PaymentToast(message: "Payment cancelled.", undo: store.canRestore(row.rows) ? row.rows : nil)
    }

    /// "Remove Payment" on a confirmed payment (every row of its group).
    func remove(_ payment: [BillSettlementSnapshot]) throws -> PaymentToast {
        guard store.canRemove(payment) else { throw BillStoreError.paymentForbidden }
        try store.remove(settlements: payment)
        return PaymentToast(message: "Payment removed.", undo: store.canRestore(payment) ? payment : nil)
    }

    /// The toast's Undo.
    func restore(_ payment: [BillSettlementSnapshot]) throws {
        guard store.canRestore(payment) else { throw BillStoreError.paymentForbidden }
        try store.restore(settlements: payment)
    }
}
