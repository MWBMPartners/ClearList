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

    private let accentColor = Color(hex: "#2DD4BF")

    private var filteredReceipts: [Receipt] {
        var result = allReceipts

        if !searchText.isEmpty {
            let query = searchText.lowercased()
            result = result.filter { receipt in
                receipt.storeName.lowercased().contains(query) ||
                receipt.items.contains { $0.name.lowercased().contains(query) }
            }
        }

        switch selectedSort {
        case .dateNewest:   return result.sorted { $0.receiptDate > $1.receiptDate }
        case .dateOldest:   return result.sorted { $0.receiptDate < $1.receiptDate }
        case .totalHighest: return result.sorted { $0.total > $1.total }
        case .totalLowest:  return result.sorted { $0.total < $1.total }
        }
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
                    Image(systemName: "arrow.up.arrow.down.circle")
                }
            }

            ToolbarItem(placement: .topBarTrailing) {
                Button { showScanner = true } label: {
                    Image(systemName: "camera.fill")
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
            #endif
        }
        .sheet(isPresented: $showScanner) {
            #if canImport(UIKit)
            ReceiptScannerView()
            #endif
        }
    }

    // MARK: Receipt List

    private var receiptList: some View {
        ScrollView {
            LazyVStack(spacing: 12) {
                // Monthly summary
                monthlySummaryCard

                ForEach(filteredReceipts) { receipt in
                    NavigationLink(value: receipt.id) {
                        ReceiptCardView(receipt: receipt)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 20)
        }
        .background(Color.systemGroupedBackground)
        .navigationDestination(for: UUID.self) { id in
            if let receipt = allReceipts.first(where: { $0.id == id }) {
                ReceiptDetailView(receipt: receipt)
            }
        }
    }

    // MARK: Monthly Summary Card

    private var monthlySummaryCard: some View {
        let calendar = Calendar.current
        let monthStart = calendar.dateInterval(of: .month, for: .now)?.start ?? .now
        let monthReceipts = allReceipts.filter { $0.receiptDate >= monthStart }
        let monthTotal = monthReceipts.map(\.total).moneySum

        return VStack(spacing: 8) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text("This Month")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.secondary)
                    Text("\((monthTotal).asCurrency)")
                        .font(.system(size: 28, weight: .bold))
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 4) {
                    Text("\(monthReceipts.count) trip\(monthReceipts.count == 1 ? "" : "s")")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.secondary)
                    if monthReceipts.count > 0 {
                        Text("avg \((monthTotal / Double(monthReceipts.count)).asCurrency)/trip")
                            .font(.system(size: 13))
                            .foregroundStyle(.tertiary)
                    }
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 20) {
            Spacer()

            Image(systemName: "doc.text.viewfinder")
                .font(.system(size: 56))
                .foregroundStyle(accentColor.opacity(0.6))

            VStack(spacing: 8) {
                Text("No Receipts Yet")
                    .font(.system(size: 22, weight: .bold))
                Text("Scan your first receipt to start\ntracking your spending.")
                    .font(.system(size: 16))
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

    #if canImport(UIKit)
    @Environment(\.displayScale) private var displayScale
    @State private var thumbnail: UIImage?
    #endif

    var body: some View {
        HStack(spacing: 14) {
            // Receipt thumbnail or store emoji
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Color.systemFill)
                    .frame(width: 54, height: 54)

                #if canImport(UIKit)
                if let img = thumbnail ?? ReceiptImage.cachedThumbnail(for: receipt.id) {
                    Image(uiImage: img)
                        .resizable()
                        .scaledToFill()
                        .frame(width: 54, height: 54)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                } else {
                    Text(receipt.storeEmoji)
                        .font(.system(size: 28))
                }
                #else
                Text(receipt.storeEmoji)
                    .font(.system(size: 28))
                #endif
            }

            VStack(alignment: .leading, spacing: 4) {
                Text(receipt.storeName)
                    .font(.system(size: 16, weight: .semibold))
                    .lineLimit(1)

                HStack(spacing: 6) {
                    Text(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted))
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)

                    Text("·")
                        .foregroundStyle(.tertiary)

                    Text("\(receipt.itemCount) items")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            VStack(alignment: .trailing, spacing: 4) {
                Text(receipt.total.asCurrency)
                    .font(.system(size: 18, weight: .bold))
                    .monospacedDigit()

                if receipt.isFullyVerified {
                    Image(systemName: "checkmark.seal.fill")
                        .font(.system(size: 14))
                        .foregroundStyle(.green)
                }
            }
        }
        .padding(14)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        #if canImport(UIKit)
        .task(id: receipt.id) {
            thumbnail = await ReceiptImage.thumbnail(for: receipt, side: 54 * displayScale)
        }
        #endif
    }
}

#if canImport(UIKit)
/// Stored receipt photos are downscaled; list cards show a small thumbnail that is
/// decoded off the main thread once per receipt and then served from memory.
enum ReceiptImage {
    static let maxDimension: CGFloat = 1600
    static let maxBytes = 500_000

    private static let thumbnails = NSCache<NSUUID, UIImage>()

    static func cachedThumbnail(for receiptID: UUID) -> UIImage? {
        thumbnails.object(forKey: receiptID as NSUUID)
    }

    /// Aspect-filled to `side` pixels on the shorter edge.
    static func thumbnail(for receipt: Receipt, side: CGFloat) async -> UIImage? {
        let id = receipt.id
        if let cached = cachedThumbnail(for: id) { return cached }
        guard let data = receipt.receiptImageData, let image = UIImage(data: data),
              image.size.width > 0, image.size.height > 0 else { return nil }
        let scale = min(1, side / min(image.size.width, image.size.height))
        let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        guard let thumbnail = await image.byPreparingThumbnail(ofSize: size) else { return nil }
        thumbnails.setObject(thumbnail, forKey: id as NSUUID)
        return thumbnail
    }
}
#endif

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
