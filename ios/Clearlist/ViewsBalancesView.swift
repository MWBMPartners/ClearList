//
//  ViewsBalancesView.swift
//  Clearlist
//
//  Who owes whom (holiday plan M8, docs/plans/designs/M8-balances.md §9.3): the device user's position, the
//  Settle Up rows, the payments waiting for the other person to agree (§3.5), former members, notes and the
//  history of confirmed payments. A sheet over a list, a trip or the personal bills.
//

import SwiftUI
import SwiftData

/// What a Balances screen adds up.
enum BalanceScope: Hashable {
    /// One list's bills (shared or personal).
    case list(ClearList)
    /// A whole trip, from its root.
    case trip(rootID: UUID)
    /// The personal bills that belong to no list.
    case unlisted
}

/// Everything a Balances screen and its Settle Up sheet read, worked out once per render.
struct BalanceContext {
    var recordListID: UUID?
    var listIDs: [UUID]
    var isShared: Bool
    /// The device user's lowercase id on a shared scope.
    var me: String?
    var names: BalanceNames
    /// The scope's live settlements, as the ledger read them.
    var settlements: [BillSettlementSnapshot]
    var ledger: BalanceLedger
    var rows: [BalanceRow]
    var home: String
    var table: FxTable?
    /// The footer's caution, by what the scope's bills are (receipts, or only expenses).
    var compliance = BalanceText.compliance

    var myKey: String { names.myKey }
    /// The recorder's key for a plan's status (nil on a personal scope, where everything counts at once).
    var recorderKey: String? { isShared ? myKey : nil }
}

struct BalancesView: View {
    let scope: BalanceScope
    /// A payment's alert named this settlement: its row is scrolled to, and the confirm prompt opens when it's mine.
    var focus: UUID? = nil

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @Query private var allLists: [ClearList]
    /// Keeps a personal scope live: its bills and payments are SwiftData records.
    @Query private var localBills: [Bill]
    @Query private var localSettlements: [BillSettlement]
    @ObservedObject private var engine = SharedListSyncEngine.shared

    @State private var settle: SettleRequest?
    @State private var showExpense = false
    @State private var showBills = false
    @State private var removing: [BillSettlementSnapshot]?
    @State private var cancelling: PaymentRow?
    @State private var declining: PaymentRow?
    @State private var prompt: PaymentRow?
    @State private var toast: PaymentToast?
    @State private var toastTask: Task<Void, Never>?
    @State private var errorMessage: String?
    /// The alert's payment was scrolled to.
    @State private var focused = false
    /// The alert's payment's prompt was considered (apart from the scroll, which can come first).
    @State private var focusPrompted = false

    /// A sheet or another alert is up: the prompt waits until it closes (an alert can't show over a sheet, and it
    /// would be marked asked without being seen).
    private var isBusy: Bool { settle != nil || showExpense || showBills || removing != nil || cancelling != nil || errorMessage != nil }

    struct SettleRequest: Identifiable {
        let id = UUID()
        let row: BalanceRow
    }

    // MARK: Scope

    private var tree: [ClearList] {
        switch scope {
        case .list(let list): [list]
        case .trip(let rootID): TripTree.tree(rootID: rootID, in: allLists)
        case .unlisted: []
        }
    }

    private var root: ClearList? {
        switch scope {
        case .list(let list): list
        case .trip(let rootID): allLists.first { $0.id == rootID }
        case .unlisted: nil
        }
    }

    private var isShared: Bool { root?.isSharedRemotely == true }
    private var store: BillStore { BillStores.store(for: root, context: modelContext) }
    private var sharedStore: SharedBills { SharedBills.shared }

    private var context: BalanceContext {
        _ = localBills.count + localSettlements.count
        let listIDs = tree.map(\.id)
        let bills: [BillSnapshot]
        let settlements: [BillSettlementSnapshot]
        if isShared {
            bills = listIDs.flatMap { sharedStore.bills(listID: $0) }
            settlements = listIDs.flatMap { sharedStore.settlements(listID: $0) }
        } else if case .unlisted = scope {
            let local = LocalBillStore(context: modelContext)
            bills = local.allBills().filter { $0.listID == nil }
            settlements = local.settlements(listID: nil)
        } else {
            let local = LocalBillStore(context: modelContext)
            bills = listIDs.flatMap { local.bills(listID: $0) }
            settlements = listIDs.flatMap { local.settlements(listID: $0) }
        }
        let me = isShared ? SupabaseManager.shared.currentUserId?.lowercased() : nil
        var members: [String: String] = [:]
        var onList: Set<String>?
        if isShared, let rootID = root?.id {
            let list = engine.members(of: rootID)
            for member in list { if let name = member.displayName, !name.isEmpty { members[member.userId] = name } }
            if !list.isEmpty { onList = Set(list.map { $0.userId.lowercased() }) }
        }
        let myKey = me.map(PartyKey.member) ?? PartyKey.me
        let names = BalanceNames(myKey: myKey, members: members, onList: onList)
        let ledger = BalanceMath.ledger(bills: bills, settlements: settlements)
        let recordListID: UUID? = switch scope {
        case .list(let list): list.id
        case .trip(let rootID): rootID
        case .unlisted: nil
        }
        return BalanceContext(recordListID: recordListID, listIDs: listIDs, isShared: isShared, me: me, names: names,
                              settlements: settlements, ledger: ledger, rows: ledger.rows(myKey: myKey), home: CurrencyFormat.currencyCode,
                              table: FxRates.shared.table, compliance: BalanceText.complianceText(sources: bills.map(\.source)))
    }

    private var billsScope: BillsListView.Scope {
        switch scope {
        case .list(let list): .list(list)
        case .trip: root.map { .trip(node: $0, scope: tree) } ?? .personal
        case .unlisted: .personal
        }
    }

    /// Owners and editors of a shared scope, anyone on a personal one, never a read-only view.
    private var canAddExpense: Bool {
        guard let root else { return true }
        if root.isSharedRemotely { return sharedStore.canCreateExpense(listID: root.id) }
        return !root.isSharedViewer
    }

    // MARK: Body

    var body: some View {
        let context = self.context
        NavigationStack {
            screen(context)
                .navigationTitle("Balances")
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar {
                    if canAddExpense {
                        #if canImport(UIKit)
                        ToolbarItem(placement: .topBarTrailing) {
                            Button { showExpense = true } label: { BarIcon("Add Expense", systemImage: "plus") }
                                .accessibilityIdentifier("balances-add-expense")
                        }
                        #else
                        ToolbarItem(placement: .automatic) {
                            Button { showExpense = true } label: { Label("Add Expense", systemImage: "plus") }
                                .accessibilityIdentifier("balances-add-expense")
                        }
                        #endif
                    }
                    // Done top right, as on every other sheet.
                    ToolbarItem(placement: .confirmationAction) {
                        BarButton("Done", systemImage: "checkmark") { dismiss() }
                            .accessibilityIdentifier("balances-done")
                    }
                }
        }
        .sheet(item: $settle) { request in
            SettleUpSheet(context: self.context, row: request.row, linksRoot: root?.id)
        }
        .sheet(isPresented: $showExpense) {
            NavigationStack { QuickExpenseSheet(list: root) { showExpense = false } }
        }
        .sheet(isPresented: $showBills) { BillsListView(scope: billsScope) }
        .task(id: tree.map(\.id)) {
            if isShared { sharedStore.open(listIDs: tree.map(\.id)) }
        }
        .task(id: context.rows.map(\.currency)) { await refreshRates() }
    }

    private func refreshRates() async {
        let home = CurrencyFormat.currencyCode
        let context = self.context
        let foreign = context.rows.contains { $0.currency != home } || context.ledger.position(of: context.myKey).keys.contains { $0 != home }
        if foreign, SupabaseManager.shared.isAuthenticated { await FxRates.shared.refreshIfNeeded() }
    }

    // MARK: Screen

    private func screen(_ context: BalanceContext) -> some View {
        let ledger = context.ledger
        let actions = BalanceActions(store: store, answerer: isShared ? sharedStore : nil)
        // The scope's store, as the context read it: the shared bills' on a shared scope, else the device's (no list's
        // on an unlisted one).
        let live = context.settlements
        let declined = isShared ? context.listIDs.flatMap { sharedStore.declined(listID: $0) } : []
        let pending = PaymentRows.rows(live: live, declined: declined, me: context.me, names: context.names, ledger: ledger)
        let history = BalanceHistory.rows(live)
        let unavailable = isShared && sharedStore.isAvailable == false
        return Group {
            if unavailable {
                ContentUnavailableView("Bills Aren't Available", systemImage: "arrow.left.arrow.right",
                                       description: Text(BillStoreError.unavailable.errorDescription ?? ""))
            } else if ledger.isEmpty && live.isEmpty && declined.isEmpty {
                empty
            } else {
                list(context: context, pending: pending, history: history, live: live)
            }
        }
        .safeAreaInset(edge: .bottom) {
            if let toast { toastView(toast, actions: actions) }
        }
        .alert("Couldn't Record This Payment", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(errorMessage ?? "")
        }
        .billRefusals(listID: context.recordListID, billID: nil, enabled: settle == nil && !showExpense) { errorMessage = $0 }
        .onChange(of: pending.map(\.id), initial: true) { considerPrompt(context: context) }
        .onChange(of: sharedStore.confirmRequest) { _, _ in considerPrompt(context: context) }
        .onChange(of: isBusy) { _, busy in if !busy { considerPrompt(context: context) } }
        .alert(prompt?.text ?? "", isPresented: Binding(get: { prompt != nil }, set: { if !$0 { prompt = nil } }), presenting: prompt) { row in
            Button("Confirm") { run { toast(try actions.confirm(row)) } }
                .accessibilityIdentifier("prompt-confirm")
            Button(row.declineLabel) { declining = row }
                .accessibilityIdentifier("prompt-decline")
            Button("Later", role: .cancel) {}
                .accessibilityIdentifier("prompt-later")
        } message: { row in
            Text(row.promptMessage)
        }
        .alert(declining?.declineTitle ?? "", isPresented: Binding(get: { declining != nil }, set: { if !$0 { declining = nil } }),
               presenting: declining) { row in
            Button(row.declineButton, role: .destructive) { run { try actions.decline(row) } }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("It won't count, and they can send it again.")
        }
        .alert("Cancel This Payment?", isPresented: Binding(get: { cancelling != nil }, set: { if !$0 { cancelling = nil } }),
               presenting: cancelling) { row in
            Button("Cancel Payment", role: .destructive) { run { toast(try actions.cancel(row)) } }
            Button("Keep", role: .cancel) {}
        } message: { row in
            Text("\(row.confirmerName) won't be asked to confirm it.")
        }
        .alert((removing?.count ?? 0) > 1 ? "Remove These Payments?" : "Remove This Payment?",
               isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { payment in
            Button("Remove", role: .destructive) { run { toast(try actions.remove(payment)) } }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("Balances go back to what they were before.")
        }
    }

    private var empty: some View {
        ContentUnavailableView {
            Label("No Balances Yet", systemImage: "arrow.left.arrow.right")
        } description: {
            Text("Add a bill or an expense to see who owes whom.")
        } actions: {
            if canAddExpense {
                Button("Add Expense…") { showExpense = true }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("balances-empty-add")
            }
        }
        .accessibilityIdentifier("balances-empty")
    }

    private func list(context: BalanceContext, pending: [PaymentRow], history: [BillSettlementSnapshot],
                      live: [BillSettlementSnapshot]) -> some View {
        let theme = Theme.current
        return ScrollViewReader { proxy in
            List {
                // Once nobody owes anybody, Settle Up's "Everyone's settled up." says it: the summary would repeat it.
                if !isAllSettled(context) { summarySection(context) }
                settleSection(context)
                if !pending.isEmpty { pendingSection(pending, context: context) }
                formerSection(context)
                notesSection(context)
                historySection(history, context: context, live: live)
                footerSection(context)
            }
            .styledList()
            .task(id: pending.map(\.id)) {
                guard let focus, !focused else { return }
                if let row = pending.first(where: { $0.rows.contains { $0.id == focus || $0.groupID == focus } }) {
                    focused = true
                    withAnimation { proxy.scrollTo(row.id, anchor: .center) }
                } else if let index = history.firstIndex(where: { $0.id == focus || $0.groupID == focus }) {
                    focused = true
                    withAnimation { proxy.scrollTo(history[index].id, anchor: .center) }
                }
            }
        }
        .foregroundStyle(theme.text)
    }

    // MARK: Sections

    /// Nobody owes anybody and my position is 0 (the total is nil then too).
    private func isAllSettled(_ context: BalanceContext) -> Bool {
        context.rows.isEmpty && BalanceText.summary(context.ledger, names: context.names) == [BalanceText.allSettled]
    }

    private func summarySection(_ context: BalanceContext) -> some View {
        let lines = BalanceText.summary(context.ledger, names: context.names)
        let total = BalanceText.total(context.ledger, names: context.names, home: context.home, table: context.table)
        return Section {
            VStack(alignment: .leading, spacing: 4) {
                ForEach(lines, id: \.self) { line in
                    Text(line).font(.app(.title3, weight: .semibold))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityLabel(lines.joined(separator: ", "))
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier("balances-summary")
            if let total {
                Text(total)
                    .font(.app(.subheadline))
                    .foregroundStyle(Theme.current.textSecondary)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("balances-total")
            }
        }
        .styledRow()
    }

    private func settleSection(_ context: BalanceContext) -> some View {
        Section {
            if context.rows.isEmpty {
                Text(BalanceText.everyoneSettled)
                    .foregroundStyle(Theme.current.textSecondary)
                    .accessibilityIdentifier("balances-settled")
            } else {
                ForEach(context.rows, id: \.self) { row in
                    settleRow(row, context: context)
                }
            }
        } header: {
            Text("Settle Up").textCase(nil).accessibilityAddTraits(.isHeader)
        }
        .styledRow()
    }

    private func canRecord(_ row: BalanceRow, context: BalanceContext) -> Bool {
        guard let from = SettleUp.party(row.from, parties: context.ledger.parties),
              let to = SettleUp.party(row.to, parties: context.ledger.parties) else { return false }
        if !context.isShared { return true }
        guard let listID = context.recordListID else { return false }
        return sharedStore.canRecord(from: from, to: to, listID: listID)
    }

    private func settleRow(_ row: BalanceRow, context: BalanceContext) -> some View {
        let names = context.names, ledger = context.ledger
        let text = BalanceText.row(row, names: names, ledger: ledger)
        let home = context.home
        let convertedMinor: Int64? = row.currency == home ? nil
            : context.table.flatMap { FxMath.convert(row.amount, from: row.currency, to: home, table: $0) }
        let remaining = BalanceRowState.remaining(row, in: ledger)
        let waiting = ledger.pendingAmount(from: row.from, to: row.to, currency: row.currency)
        let allowed = canRecord(row, context: context)
        let canSettle = allowed && remaining > 0
        let left = names.hasLeft(row.from) || names.hasLeft(row.to)
        let label = BalanceText.rowLabel(row, names: names, ledger: ledger, convertedMinor: convertedMinor, home: home)
            + (waiting > 0 ? ", " + BalanceText.rowPending(waiting, currency: row.currency) : "")
        return HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(text).font(.app(.body, weight: .semibold))
                if let convertedMinor {
                    Text(BalanceText.converted(convertedMinor, home: home))
                        .font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                }
                if left {
                    Text(BalanceText.leftTheList).font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                }
                if waiting > 0 {
                    Text(BalanceText.rowPending(waiting, currency: row.currency))
                        .font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .onTapGesture { if canSettle { settle = SettleRequest(row: row) } }
            .accessibilityElement(children: .ignore)
            // Plain text for VoiceOver: the bordered button beside it is the one control for settling, so one debt
            // is one focus stop plus one button, and Voice Control hears each button by its debt.
            .accessibilityLabel(label)
            .accessibilityIdentifier(BalanceText.identifier("balances-transfer", row, names: names, ledger: ledger))
            if canSettle {
                Button("Settle Up…") { settle = SettleRequest(row: row) }
                    .buttonStyle(.bordered)
                    .accessibilityLabel("Settle Up, \(text)")
                    .accessibilityIdentifier(BalanceText.identifier("balances-settle", row, names: names, ledger: ledger))
            }
        }
    }

    private func pendingSection(_ rows: [PaymentRow], context: BalanceContext) -> some View {
        let actions = BalanceActions(store: store, answerer: isShared ? sharedStore : nil)
        return Section {
            ForEach(Array(rows.enumerated()), id: \.element.id) { index, row in
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(row.text).font(.app(.body, weight: .semibold))
                        if let date = row.date, let day = BillDates.string(from: date) {
                            Text(BillText.dateText(day) ?? "")
                                .font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                        }
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(rowLabel(row))
                    // The row's actions by name, as it shows them (§9.9); the buttons stay elements of their own too.
                    .accessibilityActions {
                        if row.canConfirm {
                            Button("Confirm") { run { toast(try actions.confirm(row)) } }
                            Button(row.declineLabel) { declining = row }
                        }
                        if row.canCancel { Button("Cancel Payment") { cancelling = row } }
                        if row.canDismiss { Button("Dismiss") { sharedStore.dismissDeclined(row.rows.map(\.id)) } }
                    }
                    .accessibilityIdentifier("balances-pending-\(index)")
                    HStack(spacing: 12) {
                        if row.canConfirm {
                            Button("Confirm") { run { toast(try actions.confirm(row)) } }
                                .buttonStyle(.borderedProminent)
                                .accessibilityIdentifier("balances-pending-confirm-\(index)")
                            Button(row.declineLabel) { declining = row }
                                .buttonStyle(.bordered)
                                .accessibilityIdentifier("balances-pending-decline-\(index)")
                        }
                        if row.canCancel {
                            Button("Cancel Payment") { cancelling = row }
                                .buttonStyle(.bordered)
                                .accessibilityIdentifier("balances-pending-cancel-\(index)")
                        }
                        if row.canDismiss {
                            Button("Dismiss") { sharedStore.dismissDeclined(row.rows.map(\.id)) }
                                .buttonStyle(.bordered)
                                .accessibilityIdentifier("balances-declined-dismiss-\(index)")
                        }
                    }
                    .buttonStyle(.borderless)
                    // Large capsules, so each button is at least 44 pt tall (§13).
                    .controlSize(.large)
                    .font(.app(.subheadline, weight: .semibold))
                }
                .id(row.id)
                .accessibilityElement(children: .contain)
            }
        } header: {
            Text("Waiting to Be Confirmed").textCase(nil).accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("balances-pending")
        }
        .styledRow()
    }

    /// A waiting row reads its words and its date, and never "paid" until it's confirmed.
    private func rowLabel(_ row: PaymentRow) -> String {
        guard let date = row.date, let day = BillDates.string(from: date), let text = BillText.dateText(day) else { return row.text }
        return row.text + ", " + text
    }

    @ViewBuilder
    private func formerSection(_ context: BalanceContext) -> some View {
        let rows = context.ledger.formerRows
        if !rows.isEmpty {
            Section {
                ForEach(rows, id: \.key) { entry in
                    Text(BalanceText.former(entry.key, amount: entry.amount, currency: entry.currency, names: context.names,
                                            ledger: context.ledger))
                }
            } header: {
                Text("Former Members").textCase(nil).accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("balances-former")
            } footer: {
                Text(BalanceText.formerFooter)
            }
            .styledRow()
        }
    }

    @ViewBuilder
    private func notesSection(_ context: BalanceContext) -> some View {
        let notes = BalanceText.notes(context.ledger)
        if !notes.isEmpty {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(notes, id: \.self) { Text($0).font(.app(.subheadline)) }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("balances-notes")
                Button("Show Bills") { showBills = true }
                    .accessibilityIdentifier("balances-show-bills")
            }
            .styledRow()
        }
    }

    @ViewBuilder
    private func historySection(_ history: [BillSettlementSnapshot], context: BalanceContext,
                                live: [BillSettlementSnapshot]) -> some View {
        if !history.isEmpty {
            let actions = BalanceActions(store: store, answerer: nil)
            Section {
                ForEach(Array(history.enumerated()), id: \.element.id) { index, settlement in
                    historyRow(index: index, settlement: settlement, context: context, live: live, actions: actions)
                }
            } header: {
                Text("Payments").textCase(nil).accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("balances-history")
            }
            .styledRow()
        }
    }

    private func paymentRows(of settlement: BillSettlementSnapshot, live: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        isShared ? sharedStore.payment(of: settlement) : BalanceHistory.payment(of: settlement, in: live)
    }

    private func historyRow(index: Int, settlement: BillSettlementSnapshot, context: BalanceContext,
                            live: [BillSettlementSnapshot], actions: BalanceActions) -> some View {
        let text = BalanceText.payment(settlement, names: context.names, ledger: context.ledger)
        let together = BalanceText.settledTogether(settlement)
        let day = (settlement.settledAt ?? settlement.createdAt).flatMap(BillDates.string(from:)).flatMap { BillText.dateText($0) }
        let second = [day, together].compactMap { $0 }.joined(separator: " · ")
        let payment = paymentRows(of: settlement, live: live)
        let canRemove = store.canRemove(payment)
        return VStack(alignment: .leading, spacing: 2) {
            Text(text).font(.app(.body))
            if !second.isEmpty {
                Text(second).font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .id(settlement.id)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([text, day].compactMap { $0 }.joined(separator: ", "))
        .accessibilityActions {
            if canRemove { Button("Remove Payment") { removing = payment } }
        }
        .accessibilityIdentifier("balances-payment-\(index)")
        .swipeActions {
            if canRemove {
                Button(role: .destructive) { removing = payment } label: { Label("Remove Payment", systemImage: "trash") }
            }
        }
    }

    private func footerSection(_ context: BalanceContext) -> some View {
        let theme = Theme.current
        let home = context.home
        var currencies = Set(context.rows.map(\.currency))
        currencies.formUnion(context.ledger.position(of: context.myKey).keys)
        let foreign = currencies.filter { $0 != home }
        let converted = context.table.map { table in foreign.contains { table.has($0) && table.has(home) } } ?? false
        let missing = context.table.map { table in foreign.filter { !table.has($0) || !table.has(home) }.sorted() } ?? []
        let offline = context.isShared && context.listIDs.contains { !sharedStore.hasPulled(listID: $0) }
        return Section {
            VStack(alignment: .leading, spacing: 6) {
                Label(context.compliance, systemImage: "info.circle")
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("balances-compliance")
                if converted, let table = context.table {
                    Text(BalanceText.rates(table)).accessibilityIdentifier("balances-rates")
                }
                if let missing = BalanceText.noRate(missing) { Text(missing) }
                if offline {
                    Text("Showing what this phone last saw.").accessibilityIdentifier("balances-offline")
                }
            }
            // 13 pt at the default size, as M7's bill-compliance, and growing with Dynamic Type (§9.9).
            .font(.app(.footnote))
            .foregroundStyle(theme.textSecondary)
        }
        .listRowBackground(Color.clear)
    }

    // MARK: Prompt, toast and actions

    /// The recipient's prompt (§9.10): the payment a tapped alert named, the one a refused record pointed at, or
    /// the first payment waiting for this user that the session hasn't asked about.
    private func considerPrompt(context: BalanceContext) {
        guard isShared, prompt == nil, declining == nil, !isBusy else { return }
        let live = context.listIDs.flatMap { sharedStore.settlements(listID: $0) }
        let rows = PaymentRows.rows(live: live, declined: [], me: context.me, names: context.names, ledger: context.ledger)
        func open(_ settlement: BillSettlementSnapshot) {
            guard let row = rows.first(where: { $0.canConfirm && $0.rows.contains { $0.id == settlement.id || $0.groupID == settlement.groupID && settlement.groupID != nil } }) else { return }
            PaymentPromptMemory.markAsked(settlement)
            prompt = row
        }
        let choice = PaymentPromptChoice.choose(request: sharedStore.confirmRequest, listIDs: context.listIDs, focus: focus,
                                                focusConsidered: focusPrompted, live: live, canAnswer: sharedStore.canAnswer,
                                                toConfirm: sharedStore.toConfirm(listIDs: context.listIDs),
                                                asked: PaymentPromptMemory.asked)
        if focus != nil, !focusPrompted, live.contains(where: { $0.id == focus || $0.groupID == focus }) { focusPrompted = true }
        switch choice {
        case .request(let settlement, let request):
            sharedStore.clearConfirmRequest(request)
            open(settlement)
        case .focus(let settlement), .next(let settlement):
            open(settlement)
        case .waitingForRequest, .none:
            break
        }
    }

    private func toast(_ value: PaymentToast) {
        toastTask?.cancel()
        toast = value
        AccessibilityNotification.Announcement(value.undo == nil ? value.message : "\(value.message). Undo available.").post()
        toastTask = Task {
            try? await Task.sleep(for: .seconds(5))
            guard !Task.isCancelled else { return }
            toast = nil
        }
    }

    private func run(_ work: () throws -> Void) {
        do { try work() } catch {
            errorMessage = ErrorText.message(for: error)
        }
    }

    /// The app's one toast (§12): a tick, the message and, while the payment can be undone, Undo.
    private func toastView(_ value: PaymentToast, actions: BalanceActions) -> some View {
        var undo: (() -> Void)?
        if let restore = value.undo {
            undo = {
                run { try actions.restore(restore) }
                toastTask?.cancel()
                toast = nil
            }
        }
        return ToastBar(message: value.message, systemImage: "checkmark.circle.fill", actionTitle: "Undo",
                        messageIdentifier: "balances-toast", actionIdentifier: "balances-undo", action: undo)
            .padding(.horizontal, 16)
            .padding(.bottom, 8)
    }
}

// MARK: - Presenting it from a list, a trip or the bills

/// A screen's Balances and Add Expense sheets, and the route a tapped payment alert takes (§9.10): the screen on top
/// reads `clearlist.openSettlementID` once the payment has loaded, opens Balances over its scope, and clears the key.
struct BalanceSheets: ViewModifier {
    let scope: BalanceScope
    /// The list an expense goes on (nil: an unlisted personal expense).
    let expenseList: ClearList?
    /// Every list whose payments this screen answers for (empty: none).
    let routeListIDs: [UUID]
    @Binding var showBalances: Bool
    @Binding var showExpense: Bool
    /// After either sheet closes (a list's bill and payment counts may have changed).
    var onDismiss: () -> Void = {}

    @State private var focus: UUID?
    @State private var isShowing = false
    @AppStorage("clearlist.openSettlementID") private var openSettlementID: String = ""

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $showBalances, onDismiss: { focus = nil; onDismiss() }) { BalancesView(scope: scope, focus: focus) }
            .sheet(isPresented: $showExpense, onDismiss: onDismiss) {
                NavigationStack { QuickExpenseSheet(list: expenseList) { showExpense = false } }
            }
            .onAppear { isShowing = true }
            .onDisappear { isShowing = false }
            .task(id: "\(openSettlementID)|\(isShowing)") { await openRequestedPayment() }
    }

    /// Polled for up to 20 s while its list's payments load, then forgotten (`SettlementAlertRoute.wait`).
    private func openRequestedPayment() async {
        guard isShowing, !routeListIDs.isEmpty, !openSettlementID.isEmpty else { return }
        let lists = routeListIDs
        let outcome = await SettlementAlertRoute.wait(for: openSettlementID, known: {
            lists.flatMap { SharedBills.shared.settlements(listID: $0) + SharedBills.shared.declined(listID: $0) }
        }, pause: {
            try? await Task.sleep(for: .milliseconds(500))
            return !Task.isCancelled
        })
        switch outcome {
        case .found(let payment):
            openSettlementID = ""
            focus = payment
            showBalances = true
        case .gaveUp:
            openSettlementID = ""
        case .cancelled:
            break
        }
    }
}
