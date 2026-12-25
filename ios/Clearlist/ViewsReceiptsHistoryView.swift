//
//  ViewsReceiptsHistoryView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData

// MARK: - Receipts, over Lists or Home

/// The section, or one receipt, as a sheet of its own.
struct ReceiptsSheet: View {
    var opening = ReceiptsOpening()

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    private var receipt: Receipt? {
        guard let id = opening.receipt else { return nil }
        return (try? modelContext.fetch(FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == id })))?.first
    }

    var body: some View {
        NavigationStack {
            Group {
                if let receipt { ReceiptDetailView(receipt: receipt) } else { ReceiptsHistoryView(search: opening.search) }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }.accessibilityIdentifier("receipts-done")
                }
            }
        }
        .tint(Theme.current.accent)
        .appStyled()
    }
}

// MARK: - Receipts History View

/// Every receipt's information, newest month first: from Lists' header, Home's bar and Insights. Its search looks at
/// everything a receipt says (`ReceiptSearch`). Words are OWNER REVIEW.
///
/// Identifiers: `receipts-button` (Lists), `receipts-done`, `receipts-bills`, `receipts-split-bill`, `receipts-scan`,
/// `receipt-row-<shop>`.
struct ReceiptsHistoryView: View {

    @Environment(\.modelContext) private var modelContext

    @Query(sort: \Receipt.receiptDate, order: .reverse)
    private var allReceipts: [Receipt]

    @State private var searchText: String
    /// What each receipt can be found by, read once.
    @State private var texts: [UUID: String] = [:]
    @State private var selectedSort: ReceiptSort = .dateNewest
    @State private var showScanner = false
    @State private var openedReceipt: Receipt?
    /// Personal bills (Split a Bill, M7): their count shows the Bills row.
    @Query private var personalBills: [Bill]
    @State private var showBillScanner = false
    @State private var pendingBill: BillRef?
    @State private var openBill: BillRef?

    init(search: String = "") { _searchText = State(initialValue: search) }

    private var receipts: [Receipt] { allReceipts.filter { !$0.isDeleted } }

    private func shown(_ all: [Receipt]) -> [Receipt] {
        let found = searchText.isEmpty ? all
            : all.filter { ReceiptSearch.matches(searchText, text: texts[$0.id] ?? ReceiptSearch.text(of: $0.record)) }
        switch selectedSort {
        case .dateNewest:   return found.sorted { $0.receiptDate > $1.receiptDate }
        case .dateOldest:   return found.sorted { $0.receiptDate < $1.receiptDate }
        case .totalHighest: return found.sorted { Self.sortAmount($0) > Self.sortAmount($1) }
        case .totalLowest:  return found.sorted { Self.sortAmount($0) < Self.sortAmount($1) }
        }
    }

    /// A NaN total (from an older or synced row) would break the sort's ordering.
    static func sortAmount(_ receipt: Receipt) -> Double {
        ReceiptAmount.sanitized(receipt.total) ?? 0
    }

    /// A month's receipts together while they are in the order of their days; one run of them by total.
    private struct Run: Identifiable {
        let id: String
        var receipts: [Receipt]
        var total: Double { receipts.map(\.total).moneySum }
    }

    private func runs(_ shown: [Receipt]) -> [Run] {
        guard selectedSort == .dateNewest || selectedSort == .dateOldest else { return [Run(id: "", receipts: shown)] }
        var runs: [Run] = []
        for receipt in shown {
            let month = receipt.receiptDate.formatted(.dateTime.month(.wide).year())
            if runs.last?.id == month { runs[runs.count - 1].receipts.append(receipt) } else { runs.append(Run(id: month, receipts: [receipt])) }
        }
        return runs
    }

    var body: some View {
        let theme = Theme.current
        page(theme)
            .navigationTitle("Receipts")
            .toolbar(removing: .title)
            .inlineTitle()
            // Item-based: this screen is pushed by a view-destination link, and a value pushed
            // onto the path (`navigationDestination(for:)`) replaced it, so receipts wouldn't open.
            .pushes(item: $openedReceipt) { receipt in
                ReceiptDetailView(receipt: receipt).styleTabBarVisibility()
            }
            .searchable(text: $searchText, prompt: "Search stores or items")
            .toolbar { buttons }
            .task(id: allReceipts.map(\.persistentModelID)) { await read() }
            .sheet(isPresented: $showScanner) {
                #if canImport(UIKit)
                ReceiptScannerView()
                #endif
            }
            .sheet(isPresented: $showBillScanner, onDismiss: {
                guard let ref = pendingBill else { return }
                pendingBill = nil
                openBill = ref
            }) {
                #if canImport(UIKit)
                ReceiptScannerView(purpose: .bill, onBillSaved: { pendingBill = $0 })
                #endif
            }
            .sheet(item: $openBill) { BillClaimView(ref: $0) }
    }

    private func read() async {
        for (index, receipt) in receipts.enumerated() where !receipt.isDeleted && texts[receipt.id] == nil {
            if index % 20 == 19 { await Task.yield() }
            guard !Task.isCancelled, !receipt.isDeleted else { continue }
            texts[receipt.id] = ReceiptSearch.text(of: receipt.record)
        }
    }

    @ToolbarContentBuilder
    private var buttons: some ToolbarContent {
        #if canImport(UIKit)
        let side = ToolbarItemPlacement.topBarTrailing
        #else
        let side = ToolbarItemPlacement.automatic
        #endif
        if !receipts.isEmpty {
            ToolbarItem(placement: side) {
                Menu {
                    Picker("Sort", selection: $selectedSort) {
                        ForEach(ReceiptSort.allCases) { sort in
                            Label(sort.label, systemImage: sort.icon).tag(sort)
                        }
                    }
                } label: {
                    BarIcon("Sort", systemImage: "arrow.up.arrow.down.circle")
                }
                .accessibilityLabel("Sort Receipts")
            }
        }
        ToolbarItem(placement: side) {
            Button { showBillScanner = true } label: { BarIcon("Split a Bill", systemImage: "person.2") }
                .accessibilityIdentifier("receipts-split-bill")
        }
        #if canImport(UIKit)
        ToolbarItem(placement: side) {
            Button { showScanner = true } label: { BarIcon("Scan Receipt", systemImage: "camera.fill") }
                .accessibilityIdentifier("receipts-scan")
        }
        #endif
    }

    // MARK: The page

    private func page(_ theme: Theme) -> some View {
        let all = receipts
        let shown = shown(all)
        return PageScroll {
            if searchText.isEmpty { PageTitle("Receipts") }
            if all.isEmpty {
                PageSection("No receipts yet", note: "ClearList keeps what a receipt says: the shop, the date, each item and its price. It doesn’t keep the photo.") {
                    PageAction("Scan Receipt…", symbol: "camera.fill") { showScanner = true }
                }
                billsRow
            } else if shown.isEmpty {
                // As Home's search says it: a search nothing matches isn't a blank page.
                ContentUnavailableView("No Results for \u{201C}\(searchText)\u{201D}", systemImage: "magnifyingglass",
                                       description: Text("Try a different store or item."))
            } else {
                if searchText.isEmpty {
                    month(all, theme)
                    billsRow
                }
                ForEach(runs(shown)) { run in
                    VStack(alignment: .leading, spacing: 8) {
                        if !run.id.isEmpty {
                            AdaptiveButtons(spacing: 8) {
                                StyleSectionTitle(title: run.id, hasRule: false)
                                Text(run.total.asCurrency).appNumberFont(size: theme.noteSize, weight: .medium).foregroundStyle(theme.textSecondary)
                            }
                        }
                        PageRows(items: run.receipts, isPlain: true, hex: { RecipeHue.hex($0.storeName) }) { row($0, theme) }
                    }
                }
            }
        }
    }

    private func row(_ receipt: Receipt, _ theme: Theme) -> some View {
        let hex = RecipeHue.hex(receipt.storeName)
        return Button { openedReceipt = receipt } label: {
            PageRow(title: receipt.storeName, detail: "\(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted)) · \(items(receipt))") {
                if theme.style != .ledger { ColorMarker(hex: hex, symbol: "receipt", size: 34) }
            } trailing: {
                HStack(spacing: 6) {
                    Text(receipt.total.asCurrency).appNumberFont(size: theme.bodySize, weight: .semibold)
                        .foregroundStyle(theme.style == .tint ? PageColors(hex).accent : theme.text)
                    if receipt.isFullyVerified {
                        Image(systemName: "checkmark.seal.fill").appFont(size: 13).foregroundStyle(PageColors(hex).accent)
                    }
                }
            }
        }
        .buttonStyle(.plain)
        // One spoken line, in the order a person says it, instead of a dot and the pieces.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(receipt.storeName), \(receipt.receiptDate.formatted(date: .long, time: .omitted)), \(items(receipt)), \(receipt.total.asCurrency)\(receipt.isFullyVerified ? ", verified" : "")")
        .accessibilityHint("Shows the receipt")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("receipt-row-\(receipt.storeName)")
    }

    private func items(_ receipt: Receipt) -> String { receipt.itemCount == 1 ? "1 item" : "\(receipt.itemCount) items" }

    /// The month so far, as the page's one big figure.
    private func month(_ all: [Receipt], _ theme: Theme) -> some View {
        let start = Calendar.current.dateInterval(of: .month, for: .now)?.start ?? .now
        let mine = all.filter { $0.receiptDate >= start }
        let total = mine.map(\.total).moneySum
        let detail = mine.isEmpty ? "No receipts so far" : (mine.count == 1 ? "1 shop" : "\(mine.count) shops, \((total / Double(mine.count)).asCurrency) on average")
        return PageSection("This Month") {
            VStack(alignment: .leading, spacing: 4) {
                Text(total.asCurrency)
                    .appNumberFont(size: theme.style == .ledger ? 56 : theme.style == .compact ? 26 : 34, weight: theme.style == .ledger ? .light : .bold)
                    .foregroundStyle(theme.text)
                    .minimumScaleFactor(0.5)
                    .lineLimit(1)
                Text(detail).appFont(size: theme.style == .compact ? 13 : 15).foregroundStyle(theme.textSecondary)
            }
            .padding(.vertical, 12)
            .accessibilityElement(children: .combine)
        }
    }

    /// Personal bills, while there are any (M7).
    @ViewBuilder private var billsRow: some View {
        if !personalBills.isEmpty {
            PageCard {
                NavigationLink {
                    Pushed { BillsListView(scope: .personal).styleTabBarVisibility() }
                } label: {
                    PageRow(title: "Bills") {
                        Image(systemName: "person.2").appFont(size: 17).iconColumn(24).foregroundStyle(Theme.current.accent)
                    } trailing: {
                        Text("\(personalBills.count)").appNumberFont(size: Theme.current.bodySize).foregroundStyle(Theme.current.textSecondary)
                        PageChevron()
                    }
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Bills, \(personalBills.count)")
                .accessibilityAddTraits(.isButton)
                .accessibilityIdentifier("receipts-bills")
            }
        }
    }
}

// MARK: - Sort Options

private enum ReceiptSort: String, CaseIterable, Identifiable {
    case dateNewest, dateOldest, totalHighest, totalLowest

    var id: String { rawValue }

    var label: String {
        switch self {
        case .dateNewest:   return "Newest First"
        case .dateOldest:   return "Oldest First"
        case .totalHighest: return "Highest Total"
        case .totalLowest:  return "Lowest Total"
        }
    }

    var icon: String {
        switch self {
        case .dateNewest:   return "calendar.badge.clock"
        case .dateOldest:   return "calendar"
        case .totalHighest: return "arrow.up"
        case .totalLowest:  return "arrow.down"
        }
    }
}

// MARK: - Preview

#Preview("Receipts History") {
    NavigationStack {
        ReceiptsHistoryView()
    }
    .modelContainer(.preview)
}
