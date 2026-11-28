//
//  ViewsPaymentLinksSection.swift
//  Clearlist
//
//  Settings ▸ Payments (holiday plan M8, docs/plans/designs/M8-balances.md §9.8, §5.1): the user's own Monzo,
//  PayPal and Revolut handles, so the people they share lists with can pay them back. Saved on submit and on
//  leaving the field; clearing a field sends null. ClearList never handles the money.
//

import SwiftUI

struct PaymentLinksSection: View {
    @State private var service = PaymentLinksService.shared
    @State private var texts: [PaymentProvider: String] = [:]
    @State private var errors: [PaymentProvider: String] = [:]
    @State private var failed = false
    @FocusState private var focus: PaymentProvider?

    private var unavailable: Bool { service.mineState == .unavailable || service.isAvailable == false }

    var body: some View {
        Section {
            ForEach(PaymentProvider.allCases, id: \.self) { provider in row(provider) }
            if unavailable {
                Text("Payment links aren't available yet.")
                    .font(.app(.footnote)).foregroundStyle(Theme.current.textSecondary)
                    .accessibilityIdentifier("payments-unavailable")
            } else if failed {
                Text("Couldn't save your payment link. Try again.")
                    .font(.app(.footnote)).foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("payments-save-failed")
            }
        } header: {
            Label("Payments", systemImage: "creditcard")
        } footer: {
            Text("Add your own payment links so people on your shared lists can pay you back. Only people you share a list with can see them. ClearList never handles the money.")
        }
        .task {
            await service.loadMine()
            for provider in PaymentProvider.allCases where texts[provider] == nil { texts[provider] = service.mine[provider] ?? "" }
        }
        .onChange(of: focus) { old, _ in if let old { Task { await commit(old) } } }
    }

    private func row(_ provider: PaymentProvider) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(provider.name)
            HStack(spacing: 2) {
                Text(prefix(provider)).foregroundStyle(Theme.current.textSecondary)
                TextField("username", text: Binding(get: { texts[provider] ?? "" }, set: {
                    texts[provider] = $0
                    errors[provider] = nil
                }))
                #if canImport(UIKit)
                .textInputAutocapitalization(.never)
                .keyboardType(.asciiCapable)
                #endif
                .autocorrectionDisabled()
                .focused($focus, equals: provider)
                .submitLabel(.done)
                .onSubmit { Task { await commit(provider) } }
                .disabled(unavailable)
                .accessibilityLabel(provider.name)
                .accessibilityHint(errors[provider] ?? "")   // the rule it broke, read with the field (§9.9)
                .accessibilityIdentifier("payments-\(provider.rawValue)")
            }
            if let error = errors[provider] {
                Text(error).font(.app(.footnote)).foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("payments-error-\(provider.rawValue)")
            }
        }
    }

    private func prefix(_ provider: PaymentProvider) -> String { provider.domain + "/" }

    /// The rule shown under a field whose handle the provider wouldn't take. Internal for the tests (TB1 IOS-T05).
    static func rule(_ provider: PaymentProvider) -> String {
        switch provider {
        case .monzo: return "Use 2 to 40 letters, numbers or hyphens."
        case .paypal: return "Use up to 20 letters or numbers."
        case .revolut: return "Use 3 to 32 letters or numbers."
        }
    }

    private func commit(_ provider: PaymentProvider) async {
        let typed = texts[provider] ?? ""
        let stored = service.mine[provider] ?? ""
        switch PaymentLinks.normalise(provider, typed) {
        case .invalid:
            errors[provider] = Self.rule(provider)
            return
        case .cleared:
            if stored.isEmpty { texts[provider] = ""; return }
        case .handle(let handle):
            texts[provider] = handle
            if handle == stored { return }
        }
        switch await service.set(provider, handle: typed) {
        case .saved: failed = false; texts[provider] = service.mine[provider] ?? ""
        case .invalid: errors[provider] = Self.rule(provider)
        case .failed: failed = true
        case .unavailable: failed = false
        }
    }
}
