//
//  ViewsSettleUpSheet.swift
//  Clearlist
//
//  Settle Up (holiday plan M8, docs/plans/designs/M8-balances.md §9.4): record that a debt was paid, in part or
//  in full, in its own currency or all currencies between two people at once; open the payee's Monzo, PayPal or
//  Revolut link. A payment to another member waits for them to confirm it ("Mark as Sent"); one that counts at
//  once (they're a guest or have left, you're the one receiving, or it's a personal list) is "Mark as Paid".
//

import SwiftUI
import SwiftData

struct SettleUpSheet: View {
    let context: BalanceContext
    let row: BalanceRow
    /// The trip's root (or the list) whose members' payment links are read; nil on a personal scope.
    let linksRoot: UUID?

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase

    @State private var amountText = ""
    @State private var convert = false
    @State private var links: [String: PaymentHandles]?
    @State private var linkChoice: PendingLink?
    @State private var openedLink: PendingLink?
    @State private var openedAt: Date?
    @State private var showReturnPrompt = false
    @State private var copied: String?
    @State private var errorMessage: String?
    @State private var loaded = false

    /// A provider's link, built and waiting for its confirmation.
    struct PendingLink: Identifiable {
        let id = UUID()
        let provider: PaymentProvider
        let url: URL
        let payee: String
        let amountText: String
    }

    // MARK: What it records

    private var names: BalanceNames { context.names }
    private var ledger: BalanceLedger { context.ledger }
    private var remaining: Int64 { BalanceRowState.remaining(row, in: ledger) }

    private var other: String? {
        if names.isMe(row.from) { return row.to }
        if names.isMe(row.to) { return row.from }
        return nil
    }

    /// "Settle Everything in GBP" (§2.6): offered between me and one other person across several currencies.
    private var convertedPlan: ConvertedPlan? {
        guard let other, let table = context.table, !BalanceRowState.pairHasPending(context.myKey, other, in: ledger) else { return nil }
        return SettleUp.converted(me: context.myKey, other: other, transfers: context.rows, home: context.home, table: table)
    }

    private var converting: ConvertedPlan? { convert ? convertedPlan : nil }

    private var parsed: Int64? { MinorUnits.parse(amountText, code: row.currency) }
    private var amountInRange: Bool { parsed.map { (1...remaining).contains($0) } ?? false }

    private var plan: SettlementPlan? {
        if let converting { return SettleUp.plan(converting, parties: ledger.parties, recorder: context.recorderKey) }
        guard let parsed, amountInRange else { return nil }
        return SettleUp.plan(row, amount: parsed, parties: ledger.parties, recorder: context.recorderKey)
    }

    private var tooLarge: Bool { converting == nil && amountInRange && plan == nil }

    private var waits: Bool { plan?.status == .pending }

    /// Who the payment goes to and who pays, following the converted plan when it's on.
    private var payerKey: String { converting?.payer ?? row.from }
    private var payeeKey: String { converting.map { $0.payer == $0.me ? $0.other : $0.me } ?? row.to }

    private var payAmount: (minor: Int64, currency: String)? {
        if let converting { return (converting.paid, converting.paidCurrency) }
        guard let parsed, amountInRange else { return nil }
        return (parsed, row.currency)
    }

    private var balancesUnavailable: Bool { context.isShared && SharedBills.shared.balancesAvailable == false }

    private var store: BillStore { context.isShared ? SharedBills.shared : LocalBillStore(context: modelContext) }

    // MARK: Body

    var body: some View {
        NavigationStack {
            Form {
                headerSection
                amountSection
                paySection
                markSection
                footerSection
            }
            .styledList()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Settle Up")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                        .accessibilityIdentifier("settle-cancel")
                }
            }
            .task { await load() }
            .onChange(of: scenePhase) { _, phase in
                guard phase == .active, let openedAt, Date().timeIntervalSince(openedAt) < 30 * 60, openedLink != nil else { return }
                self.openedAt = nil
                showReturnPrompt = true
            }
            .confirmationDialog(linkChoice.map { "Open \($0.provider.domain)?" } ?? "",
                                isPresented: Binding(get: { linkChoice != nil }, set: { if !$0 { linkChoice = nil } }),
                                titleVisibility: .visible, presenting: linkChoice) { link in
                Button("Open \(link.provider.domain)") {
                    openedLink = link
                    openedAt = Date()
                    openURL(link.url)
                }
                Button("Cancel", role: .cancel) {}
            } message: { link in
                Text(link.provider == .revolut
                     ? "You're paying \(link.payee) \(link.amountText) with Revolut. Enter the amount there: Revolut links don't include it. ClearList doesn't see or handle the payment."
                     : "You're paying \(link.payee) \(link.amountText) with \(link.provider.name). ClearList doesn't see or handle the payment.")
            }
            .alert(openedLink.map { "Did you pay \($0.payee) \($0.amountText)?" } ?? "", isPresented: $showReturnPrompt) {
                Button(waits ? "Mark as Sent" : "Mark as Paid") { record() }
                Button("Not Yet", role: .cancel) {}
            }
            .alert("Couldn't Record This Payment", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(errorMessage ?? "")
            }
        }
    }

    private func load() async {
        guard !loaded else { return }
        loaded = true
        amountText = PaymentLinks.amountText(remaining, code: row.currency)
        if context.isShared, let linksRoot { links = await PaymentLinksService.shared.links(listID: linksRoot) }
    }

    // MARK: Sections

    private var headerSection: some View {
        let title = BalanceText.settleTitle(from: payerKey, to: payeeKey, names: names, ledger: ledger)
        return Section {
            Text(title)
                .font(.app(.title3, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("settle-title")
        }
        .styledRow()
    }

    @ViewBuilder
    private var amountSection: some View {
        Section {
            if let converting {
                ForEach(converting.amounts.keys.sorted(), id: \.self) { code in
                    if let part = BalanceText.part(converting, currency: code) {
                        Text(part).accessibilityIdentifier("settle-part-\(code)")
                    }
                }
                Text(BalanceText.planTotal(converting)).fontWeight(.semibold)
                    .accessibilityIdentifier("settle-total")
                if let table = context.table {
                    Text(BalanceText.rates(table)).font(.app(.footnote)).foregroundStyle(Theme.current.textSecondary)
                }
            } else {
                HStack {
                    Text("Amount")
                    Spacer(minLength: 8)
                    TextField("0.00", text: $amountText)
                        #if canImport(UIKit)
                        .keyboardType(.decimalPad)
                        #endif
                        .multilineTextAlignment(.trailing)
                        .accessibilityLabel("Amount")
                        .accessibilityHint(amountInRange ? "" : BalanceText.amountLimit(remaining, currency: row.currency))
                        .accessibilityIdentifier("settle-amount")
                }
                if !amountInRange {
                    Text(BalanceText.amountLimit(remaining, currency: row.currency))
                        .font(.app(.footnote)).foregroundStyle(Color.warningText)
                }
                if tooLarge {
                    Text(BillStoreError.paymentTooLarge.errorDescription ?? "").font(.app(.footnote)).foregroundStyle(Color.warningText)
                }
            }
            if convertedPlan != nil {
                Toggle(BalanceText.convertToggle(home: context.home), isOn: $convert)
                    // Its state, then the total: a custom value replaces the switch's on/off (§9.9).
                    .accessibilityValue(convertedPlan.map { BalanceText.convertValue($0, isOn: convert) } ?? "")
                    .accessibilityIdentifier("settle-convert")
            }
        }
        .styledRow()
    }

    /// Pay With (§9.4): only when I'm paying and the payee has links, or to say they have none. Nothing at all
    /// otherwise (a guest, a personal list, links still loading or not on this server): no empty "Pay With" header.
    @ViewBuilder
    private var paySection: some View {
        if !balancesUnavailable, names.isMe(payerKey), let target = payAmount {
            let payeeID = PartyKey.userID(payeeKey)
            let handles = payeeID.flatMap { links?[$0] }
            if let handles, !handles.isEmpty {
                Section {
                    ForEach(handles.providers.filter { $0.isOffered(currency: target.currency) }, id: \.self) { provider in
                        payButton(provider, handles: handles, amount: target)
                    }
                    Button { copy(target) } label: { Label("Copy Amount", systemImage: "doc.on.doc") }
                        .accessibilityIdentifier("settle-copy-amount")
                    if let copied { Text("Copied \(copied)").font(.app(.footnote)).foregroundStyle(Theme.current.textSecondary) }
                } header: {
                    Text("Pay With").textCase(nil)
                }
                .styledRow()
            } else if payeeID != nil, links != nil, PaymentLinksService.shared.isAvailable != false {
                Section {
                    Text("\(names.name(payeeKey, in: ledger)) hasn't added a payment link.")
                        .foregroundStyle(Theme.current.textSecondary)
                        .accessibilityIdentifier("settle-no-links")
                } header: {
                    Text("Pay With").textCase(nil)
                }
                .styledRow()
            }
        }
    }

    private func payButton(_ provider: PaymentProvider, handles: PaymentHandles, amount: (minor: Int64, currency: String)) -> some View {
        Button {
            guard let handle = handles[provider],
                  let url = PaymentLinks.url(provider, handle: handle, amountMinor: amount.minor, currency: amount.currency) else { return }
            linkChoice = PendingLink(provider: provider, url: url, payee: names.name(payeeKey, in: ledger),
                                     amountText: MinorUnits.text(amount.minor, code: amount.currency))
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(provider.name)
                Text(provider.domain).font(.app(.footnote)).foregroundStyle(Theme.current.textSecondary)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Pay with \(provider.name), opens \(provider.domain)")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("settle-pay-\(provider.rawValue)")
    }

    private func copy(_ target: (minor: Int64, currency: String)) {
        let text = PaymentLinks.amountText(target.minor, code: target.currency)
        #if canImport(UIKit)
        OutgoingShare.copy(text)
        #endif
        copied = text
    }

    private var markSection: some View {
        Section {
            if balancesUnavailable {
                Text("Payments on shared lists aren't available yet.")
                    .foregroundStyle(Theme.current.textSecondary)
                    .accessibilityIdentifier("settle-unavailable")
            } else {
                Button(waits ? "Mark as Sent" : "Mark as Paid") { record() }
                    .fontWeight(.semibold)
                    .disabled(plan == nil)
                    .accessibilityIdentifier("settle-mark-paid")
                if waits {
                    Text("\(confirmerName) will be asked to confirm it.")
                        .font(.app(.footnote)).foregroundStyle(Theme.current.textSecondary)
                        .accessibilityIdentifier("settle-confirm-note")
                }
            }
        }
        .styledRow()
    }

    /// The person who confirms a payment waiting for them: its recipient, or a converted plan's other person.
    private var confirmerName: String { names.name(converting?.other ?? row.to, in: ledger) }

    private var footerSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 6) {
                Label(BalanceText.compliance, systemImage: "info.circle")
                Text("ClearList doesn't handle payments. Links open the provider's own app or website.")
                    .accessibilityIdentifier("settle-disclaimer")
            }
            .font(.app(.footnote))
            .foregroundStyle(Theme.current.textSecondary)
        }
        .listRowBackground(Color.clear)
    }

    private func record() {
        guard let plan else { return }
        do {
            try store.record(plan, listID: context.recordListID)
            dismiss()
        } catch {
            errorMessage = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
    }
}
