//
//  ViewsBillsListView.swift
//  Clearlist
//
//  A list's bills, or every personal bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.6): each with
//  its date, total and where the device's user stands, newest first. Scan Bill and Add Bill start new ones.
//

import SwiftUI
import SwiftData

struct BillsListView: View {
    enum Scope {
        /// The bills of one list (a sheet with its own navigation stack).
        case list(ClearList)
        /// A trip screen's bills (seams review S1): its node's and everything below it (`TripBills.scope`, the node
        /// first), in a section per list when there's more than one. New bills go on the node.
        case trip(node: ClearList, scope: [ClearList])
        /// Every personal bill (pushed from Receipts).
        case personal
    }

    let scope: Scope

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    /// Keeps personal bills live.
    @Query(sort: \Bill.createdAt, order: .reverse) private var localBills: [Bill]
    @ObservedObject private var engine = SharedListSyncEngine.shared

    @State private var showScanner = false
    @State private var showManual = false
    @State private var showExpense = false
    @State private var showBalances = false
    @State private var showRecurring = false
    @State private var pending: BillRef?
    @State private var opened: BillRef?
    @State private var pushed: BillRef?
    @State private var deleting: BillSnapshot?
    @State private var errorMessage: String?

    /// The list new bills go on (and whose people name them).
    private var list: ClearList? {
        switch scope {
        case .list(let list): list
        case .trip(let node, _): node
        case .personal: nil
        }
    }
    private var isShared: Bool { list?.isSharedRemotely == true }

    private var store: BillStore { BillStores.store(for: list, context: modelContext) }

    /// The lists whose bills show (one for a list, the node's scope for a trip screen).
    private var lists: [ClearList] {
        switch scope {
        case .list(let list): [list]
        case .trip(let node, let scope): scope.isEmpty ? [node] : scope
        case .personal: []
        }
    }

    /// A trip screen over more than one list shows a section per list that has bills.
    private var sections: [TripBills.Section]? {
        guard case .trip = scope, lists.count > 1 else { return nil }
        _ = localBills.count
        let store = self.store
        return TripBills.sections(scope: lists) { store.bills(listID: $0) }
    }

    private var bills: [BillSnapshot] {
        _ = localBills.count
        switch scope {
        case .personal: return LocalBillStore(context: modelContext).allBills()
        case .list(let list): return store.bills(listID: list.id)
        case .trip: return lists.flatMap { store.bills(listID: $0.id) }
        }
    }

    /// Owners and editors start bills on a shared list; on a personal list everyone can.
    private var canCreate: Bool {
        guard let list else { return true }
        if list.isSharedRemotely { return SharedBills.shared.canCreate(listID: list.id) }
        return !list.isSharedViewer
    }

    var body: some View {
        switch scope {
        case .list, .trip:
            NavigationStack { screen.toolbar { doneButton } }
        case .personal:
            screen
        }
    }

    /// Done top right, as on every other sheet.
    private var doneButton: some ToolbarContent {
        ToolbarItem(placement: .confirmationAction) {
            BarButton("Done", systemImage: "checkmark") { dismiss() }
                .accessibilityIdentifier("bills-done")
        }
    }

    private var screen: some View {
        let bills = self.bills
        let names = BillNames.forList(list?.id, engine: engine)
        return Group {
            if bills.isEmpty {
                ContentUnavailableView("No Bills Yet", systemImage: "person.2",
                                       description: Text("Scan a bill to split it with the people you were with."))
                    .accessibilityIdentifier("bills-empty")
            } else if let sections {
                List {
                    ForEach(sections) { section in
                        Section {
                            ForEach(section.bills) { bill in
                                row(bill, names: names)
                            }
                            .styledRow()
                        } header: {
                            Text(section.list.name)
                                .textCase(nil)
                                .accessibilityAddTraits(.isHeader)
                        }
                    }
                }
                .styledList()
            } else {
                List {
                    ForEach(bills) { bill in
                        row(bill, names: names)
                    }
                    .styledRow()
                }
                .styledList()
            }
        }
        .stage { $0
            .navigationTitle("Bills")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                if canCreate {
                    #if canImport(UIKit)
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { showScanner = true } label: { BarIcon("Scan Bill", systemImage: "camera.fill") }
                            .accessibilityIdentifier("bills-scan")
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { showManual = true } label: { BarIcon("Add Bill", systemImage: "plus") }
                            .accessibilityIdentifier("bills-add")
                    }
                    #else
                    ToolbarItem(placement: .automatic) {
                        Button { showManual = true } label: { Label("Add Bill", systemImage: "plus") }
                            .accessibilityIdentifier("bills-add")
                    }
                    #endif
                }
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarTrailing) { moreMenu }
                #else
                ToolbarItem(placement: .automatic) { moreMenu }
                #endif
            }
            .navigationDestination(item: $pushed) { ref in
                BillClaimView(ref: ref, embedded: true)
            }
            .navigationDestination(isPresented: $showRecurring) {
                if let list { RecurringBillsView(list: list) }
            }
            .modifier(BalanceSheets(scope: balanceScope, expenseList: list, routeListIDs: [], showBalances: $showBalances,
                                    showExpense: $showExpense))
        }
        .stage { $0
            .sheet(item: $opened) { ref in BillClaimView(ref: ref) }
            #if canImport(UIKit)
            .sheet(isPresented: $showScanner, onDismiss: openPending) {
                ReceiptScannerView(targetList: list, purpose: .bill, onBillSaved: { pending = $0 })
            }
            #endif
            .sheet(isPresented: $showManual, onDismiss: openPending) {
                NavigationStack {
                    BillEditorView(mode: .new(BillDraft(currency: CurrencyFormat.currencyCode), list: list)) { ref in
                        pending = ref
                        showManual = false
                    }
                }
            }
            .alert("Delete This Bill?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } })) {
                Button("Delete Bill", role: .destructive) {
                    if let deleting {
                        do { try store.delete(bill: deleting.id) } catch {
                            errorMessage = ErrorText.message(for: error)
                        }
                    }
                    deleting = nil
                }
                Button("Cancel", role: .cancel) { deleting = nil }
            } message: {
                Text(isShared ? "It's removed for everyone on the list." : "This can't be undone.")
            }
            .alert("Couldn't Change This Bill", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(errorMessage ?? "")
            }
            // Refusals of changes made from here (a swipe-delete), or that arrive while the list is showing.
            .billRefusals(listID: list?.id, billID: nil, enabled: pushed == nil && opened == nil && !showManual && !showScanner) {
                errorMessage = $0
            }
        }
        .stage { $0
            .task {
                if let list, list.isSharedRemotely { SharedBills.shared.open(listIDs: lists.map(\.id)) }
            }
        }
    }

    // MARK: More (M8 §9.2)

    private var balanceScope: BalanceScope {
        switch scope {
        case .list(let list): .list(list)
        case .trip(let node, _): .trip(rootID: node.treeRootID)
        case .personal: .unlisted
        }
    }

    private var isTrip: Bool { if case .trip = scope { true } else { false } }

    /// Add Expense where bills can be started (a shared list once the server has balances), Balances, and Recurring
    /// Bills on a shared list that isn't in a trip.
    private var moreMenu: some View {
        let expense = canCreate && (isShared ? SharedBills.shared.balancesAvailable == true : true)
        let recurring = isShared && !isTrip && SharedBills.shared.balancesAvailable == true
        return Menu {
            if expense {
                Button { showExpense = true } label: { Label("Add Expense…", systemImage: "plus.circle") }
                    .accessibilityIdentifier("bills-add-expense")
            }
            Button { showBalances = true } label: { Label("Balances", systemImage: "arrow.left.arrow.right") }
                .accessibilityIdentifier("bills-balances")
            if recurring {
                Button { showRecurring = true } label: { Label("Recurring Bills", systemImage: "repeat") }
                    .accessibilityIdentifier("bills-recurring")
            }
        } label: { BarIcon("More", systemImage: "ellipsis.circle") }
        .accessibilityLabel("More")
        .accessibilityIdentifier("bills-more")
    }

    private func openPending() {
        guard let ref = pending else { return }
        pending = nil
        opened = ref
    }

    private func row(_ bill: BillSnapshot, names: BillNames) -> some View {
        let ref = BillRef(id: bill.id, listID: bill.listID, isShared: isShared)
        let store = ref.store(in: modelContext)
        let result = bill.result
        let me = store.myParticipantID(in: bill)
        let title = bill.merchant ?? "Bill"
        let parts = [BillText.dateText(bill.billDate),
                     result.map { MinorUnits.text($0.total, code: bill.currency) },
                     BillText.position(bill, result: result, me: me, names: names)].compactMap { $0 }
        let subtitle = (parts + (bill.isOpen ? [] : ["Closed"])).joined(separator: " · ")
        return Button { pushed = ref } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.app(.body, weight: .semibold)).foregroundStyle(Theme.current.text)
                    Text(subtitle).font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.forward")
                    .font(.app(.footnote, weight: .semibold))
                    .foregroundStyle(Theme.current.textTertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(title), \(subtitle)")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("bill-row-\(title)")
        .swipeActions {
            if store.canManage(bill) {
                Button(role: .destructive) { deleting = bill } label: { Label("Delete Bill", systemImage: "trash") }
            }
        }
    }
}

// MARK: - Sheets of a list's screen

/// The bill sheets of `ListDetailView` and the trip screens (kept apart so their modifier chains stay small): Scan
/// Bill, the list's bills (`billsScope`, else the list's own), and a bill's claim screen, which opens once a
/// just-saved bill's scanner has closed.
struct BillSheets: ViewModifier {
    let list: ClearList
    var billsScope: BillsListView.Scope? = nil
    @Binding var showScanner: Bool
    @Binding var showBills: Bool
    @Binding var openBill: BillRef?
    @Binding var pendingBill: BillRef?
    let onDismiss: () -> Void

    func body(content: Content) -> some View {
        content
            #if canImport(UIKit)
            .sheet(isPresented: $showScanner, onDismiss: openPending) {
                ReceiptScannerView(targetList: list, purpose: .bill, onBillSaved: { pendingBill = $0 })
            }
            #endif
            .sheet(isPresented: $showBills, onDismiss: onDismiss) { BillsListView(scope: billsScope ?? .list(list)) }
            .sheet(item: $openBill, onDismiss: onDismiss) { BillClaimView(ref: $0) }
    }

    private func openPending() {
        onDismiss()
        guard let ref = pendingBill else { return }
        pendingBill = nil
        openBill = ref
    }
}

/// "Pick what you had at …" with Pick and Dismiss (M7 §5.2), above a shared list's items or a trip screen's
/// content: the newest open bill the user is on and has picked nothing of.
struct BillPickBanner: View {
    let bill: BillSnapshot
    let accent: Color
    let onPick: () -> Void
    let onDismiss: () -> Void

    @Environment(\.self) private var environment

    var body: some View {
        let theme = Theme.current
        HStack(spacing: 10) {
            Image(systemName: "person.2.crop.square.stack")
                .foregroundStyle(accent)
            Text(BillText.pickText(merchant: bill.merchant))
                .font(.app(.subheadline, weight: .semibold))
                .foregroundStyle(theme.text)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
            Button("Pick", action: onPick)
                .font(.app(.subheadline, weight: .semibold))
                .buttonStyle(.borderedProminent)
                .tint(accent)
                .foregroundStyle(accent.textOnFill(in: environment))
            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.app(.footnote, weight: .semibold))
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // The ✕ keeps its 32 pt place in the banner; its tap target reaches 6 pt past it.
            .padding(-6)
            .foregroundStyle(theme.textSecondary)
            .accessibilityLabel("Dismiss")
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(theme.surface)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("bill-pick-banner")
    }
}

/// The pick banners the user dismissed, by bill id, oldest first (`UserDefaults`, key `clearlist.dismissedBillBanners`).
/// Only the newest `limit` dismissals are kept: a banner only matters while its bill is open.
enum BillBannerStore {
    static let key = "clearlist.dismissedBillBanners"
    static let limit = 300

    static func dismissed(_ defaults: UserDefaults = .standard) -> Set<UUID> {
        Set(ordered(defaults))
    }

    /// The dismissed ids, oldest dismissal first.
    static func ordered(_ defaults: UserDefaults = .standard) -> [UUID] {
        (defaults.stringArray(forKey: key) ?? []).compactMap(UUID.init(uuidString:))
    }

    /// Remembers `id` as the newest dismissal.
    static func dismiss(_ id: UUID, _ defaults: UserDefaults = .standard) {
        var ids = ordered(defaults).filter { $0 != id }
        ids.append(id)
        defaults.set(ids.suffix(limit).map(\.uuidString), forKey: key)
    }

    /// Stores `ids`: the ones already remembered keep their order, new ones count as the newest dismissals.
    static func save(_ ids: Set<UUID>, _ defaults: UserDefaults = .standard) {
        let known = ordered(defaults).filter(ids.contains)
        let fresh = ids.subtracting(known).sorted { $0.sortsBefore($1) }
        defaults.set((known + fresh).suffix(limit).map(\.uuidString), forKey: key)
    }
}
