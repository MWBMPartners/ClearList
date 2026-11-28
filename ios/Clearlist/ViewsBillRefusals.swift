//
//  ViewsBillRefusals.swift
//  Clearlist
//
//  Where a refused bill change is explained (holiday plan M7, docs/plans/designs/M7-bills.md §5.5 item 7).
//  The outbox's refusals arrive in `SharedBills.lastError`; every bill screen that can cause one shows it,
//  and clears it once shown so it isn't shown again later.
//

import SwiftUI

extension BillSyncError {
    /// Whether this refusal is about the screen's list (and its bill, when the screen has one).
    func concerns(listID: UUID?, billID: UUID?) -> Bool {
        guard let listID, self.listID == listID else { return false }
        guard let billID, let mine = self.billID else { return true }
        return mine == billID
    }
}

private struct BillRefusals: ViewModifier {
    let listID: UUID?
    let billID: UUID?
    let enabled: Bool
    let show: (String) -> Void

    func body(content: Content) -> some View {
        content.onChange(of: SharedBills.shared.lastError, initial: true) { _, error in
            guard enabled, let error, error.concerns(listID: listID, billID: billID) else { return }
            show(error.message)
            SharedBills.shared.clearError(error)
        }
    }
}

/// Shows its message in an alert.
private struct BillRefusalAlert: ViewModifier {
    let listID: UUID?
    let billID: UUID?
    let enabled: Bool
    @State private var message: String?

    func body(content: Content) -> some View {
        content
            .billRefusals(listID: listID, billID: billID, enabled: enabled) { message = $0 }
            .alert("Couldn't Change This Bill", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(message ?? "")
            }
    }
}

extension View {
    /// Hands this list's (and bill's, when given) refusals to `show`, then clears them. `enabled` false leaves them
    /// for a screen on top that shows them.
    func billRefusals(listID: UUID?, billID: UUID?, enabled: Bool = true, show: @escaping (String) -> Void) -> some View {
        modifier(BillRefusals(listID: listID, billID: billID, enabled: enabled, show: show))
    }

    /// The same, in an alert of its own.
    func billRefusalAlert(listID: UUID?, billID: UUID?, enabled: Bool = true) -> some View {
        modifier(BillRefusalAlert(listID: listID, billID: billID, enabled: enabled))
    }
}
