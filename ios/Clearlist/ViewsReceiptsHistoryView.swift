//
//  ViewsReceiptsHistoryView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData

// MARK: - Receipts History View

struct ReceiptsHistoryView: View {

    @Environment(\.modelContext) private var modelContext

    @Query(sort: \Receipt.receiptDate, order: .reverse)
    private var allReceipts: [Receipt]

    @State private var searchText = ""
    @State private var selectedSort: ReceiptSort = .dateNewest
    @State private var showScanner = false
    @State private var openedReceipt: Receipt?
    /// Personal bills (Split a Bill, M7): their count shows the Bills row.
    @Query private var personalBills: [Bill]
    @State private var showBillScanner = false
    @State private var pendingBill: BillRef?
    @State private var openBill: BillRef?

    private let accentColor = AppTheme.brand

    private var filteredReceipts: [Receipt] {
        var result = allReceipts.filter { !$0.isDeleted }

        if !searchText.isEmpty {
            let query = searchText.lowercased()
            result = result.filter { receipt in
                receipt.storeName.lowercased().contains(query) ||
                receipt.uniqueItems.contains { $0.name.lowercased().contains(query) }
            }
        }

        switch selectedSort {
        case .dateNewest:   return result.sorted { $0.receiptDate > $1.receiptDate }
        case .dateOldest:   return result.sorted { $0.receiptDate < $1.receiptDate }
        case .totalHighest: return result.sorted { Self.sortAmount($0) > Self.sortAmount($1) }
        case .totalLowest:  return result.sorted { Self.sortAmount($0) < Self.sortAmount($1) }
        }
    }

    /// A NaN total (from an older or synced row) would break the sort's ordering.
    static func sortAmount(_ receipt: Receipt) -> Double {
        ReceiptAmount.sanitized(receipt.total) ?? 0
    }

    var body: some View {
        Group {
            if allReceipts.isEmpty {
                emptyState
            } else {
                receiptList
            }
        }
        .navigationTitle("Receipts")
        // Item-based: this screen is pushed by a view-destination link, and a value pushed
        // onto the path (`navigationDestination(for:)`) replaced it, so receipts wouldn't open.
        .navigationDestination(item: $openedReceipt) { receipt in
            ReceiptDetailView(receipt: receipt).styleTabBarVisibility()
        }
        .searchable(text: $searchText, prompt: "Search stores or items")
        .toolbar {
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarTrailing) {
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

            ToolbarItem(placement: .topBarTrailing) {
                Button { showBillScanner = true } label: {
                    BarIcon("Split a Bill", systemImage: "person.2")
                }
                .accessibilityIdentifier("receipts-split-bill")
            }

            ToolbarItem(placement: .topBarTrailing) {
                Button { showScanner = true } label: {
                    BarIcon("Scan Receipt", systemImage: "camera.fill")
                }
            }
            #else
            ToolbarItem(placement: .automatic) {
                Menu {
                    Picker("Sort", selection: $selectedSort) {
                        ForEach(ReceiptSort.allCases) { sort in
                            Label(sort.label, systemImage: sort.icon).tag(sort)
                        }
                    }
                } label: {
                    Image(systemName: "arrow.up.arrow.down.circle")
                }
            }

            ToolbarItem(placement: .automatic) {
                Button { showBillScanner = true } label: { Image(systemName: "person.2") }
                    .accessibilityLabel("Split a Bill")
                    .accessibilityIdentifier("receipts-split-bill")
            }
            #endif
        }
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

    // MARK: Receipt List

    private var receiptList: some View {
        ScrollView {
            LazyVStack(spacing: 12) {
                billsRow

                // Monthly summary
                monthlySummaryCard

                ForEach(filteredReceipts, id: \.persistentModelID) { receipt in
                    Button { openedReceipt = receipt } label: {
                        ReceiptCardView(receipt: receipt)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 20)
        }
        .background(Theme.current.canvas)
    }

    // MARK: Bills row (M7)

    /// Personal bills, while there are any: the first row, before the receipts.
    @ViewBuilder private var billsRow: some View {
        if !personalBills.isEmpty {
            NavigationLink {
                BillsListView(scope: .personal).styleTabBarVisibility()
            } label: {
                HStack(spacing: 12) {
                    Label("Bills", systemImage: "person.2")
                        .font(.app(.body, weight: .semibold))
                        .foregroundStyle(Theme.current.text)
                    Spacer()
                    Text("\(personalBills.count)")
                        .font(.app(.body))
                        .foregroundStyle(Theme.current.textSecondary)
                    Image(systemName: "chevron.forward")
                        .font(.app(.footnote, weight: .semibold))
                        .foregroundStyle(Theme.current.textTertiary)
                }
                .padding(16)
                .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: Theme.current.cardRadius, style: .continuous))
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Bills, \(personalBills.count)")
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("receipts-bills")
        }
    }

    // MARK: Monthly Summary Card

    private var monthlySummaryCard: some View {
        let calendar = Calendar.current
        let monthStart = calendar.dateInterval(of: .month, for: .now)?.start ?? .now
        let monthReceipts = allReceipts.filter { !$0.isDeleted && $0.receiptDate >= monthStart }
        let monthTotal = monthReceipts.map(\.total).moneySum

        return VStack(spacing: 8) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text("This Month")
                        .font(.app(size: 13, weight: .semibold))
                        .foregroundStyle(.secondary)
                    Text("\((monthTotal).asCurrency)")
                        .font(.app(size: 28, weight: .bold))
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 4) {
                    Text("\(monthReceipts.count) trip\(monthReceipts.count == 1 ? "" : "s")")
                        .font(.app(size: 14, weight: .medium))
                        .foregroundStyle(.secondary)
                    if monthReceipts.count > 0 {
                        Text("avg \((monthTotal / Double(monthReceipts.count)).asCurrency)/trip")
                            .font(.app(size: 13))
                            .foregroundStyle(.tertiary)
                    }
                }
            }
        }
        .padding(16)
        .cardStyle()
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 20) {
            billsRow
                .padding(.horizontal, 16)
                .padding(.top, 8)

            Spacer()

            Image(systemName: "doc.text.viewfinder")
                .font(.app(size: 56))
                .foregroundStyle(accentColor.opacity(0.6))

            VStack(spacing: 8) {
                Text("No Receipts Yet")
                    .font(.app(size: 22, weight: .bold))
                Text("Scan your first receipt to start\ntracking your spending.")
                    .font(.app(size: 16))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }

            Button {
                showScanner = true
            } label: {
                Label("Scan Receipt", systemImage: "camera.fill")
                    .accentButton(color: accentColor)
            }
            .padding(.horizontal, 48)

            Spacer()
        }
    }
}

// MARK: - Receipt Card

private struct ReceiptCardView: View {
    let receipt: Receipt

    var body: some View {
        HStack(spacing: 14) {
            Text(receipt.storeEmoji)
                .font(.app(size: 28))
                .frame(width: 54, height: 54)
                .background(Color.systemFill, in: RoundedRectangle(cornerRadius: 10, style: .continuous))

            VStack(alignment: .leading, spacing: 4) {
                Text(receipt.storeName)
                    .font(.app(size: 16, weight: .semibold))
                    .lineLimit(1)

                HStack(spacing: 6) {
                    Text(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted))
                        .font(.app(size: 13))
                        .foregroundStyle(.secondary)

                    Text("·")
                        .foregroundStyle(.tertiary)

                    Text("\(receipt.itemCount) items")
                        .font(.app(size: 13))
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            VStack(alignment: .trailing, spacing: 4) {
                Text(receipt.total.asCurrency)
                    .font(.app(size: 18, weight: .bold))
                    .monospacedDigit()

                if receipt.isFullyVerified {
                    Image(systemName: "checkmark.seal.fill")
                        .font(.app(size: 14))
                        .foregroundStyle(.green)
                }
            }
        }
        .padding(14)
        .cardStyle()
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
