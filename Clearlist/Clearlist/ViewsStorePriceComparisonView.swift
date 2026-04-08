//
//  ViewsStorePriceComparisonView.swift
//  Clearlist
//
//  Store price comparison view — shows which stores are cheapest for which
//  items, with per-item breakdowns and store ranking summaries.
//

import SwiftUI
import Combine
import SwiftData
import Charts

// MARK: - Store Price Comparison View

struct StorePriceComparisonView: View {

    @Environment(\.modelContext) private var modelContext

    @State private var comparisons: [ItemPriceComparison] = []
    @State private var storeRankings: [OverallStoreSummary] = []
    @State private var searchText = ""
    @State private var selectedSection: PriceSection = .rankings

    private let accentColor = Color(hex: "#2DD4BF")

    private var filteredComparisons: [ItemPriceComparison] {
        guard !searchText.isEmpty else { return comparisons }
        return comparisons.filter {
            $0.itemName.localizedCaseInsensitiveContains(searchText)
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 16) {
                sectionPicker

                switch selectedSection {
                case .rankings: rankingsSection
                case .items:    itemsSection
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle("Price Comparison")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .searchable(text: $searchText, prompt: "Search items")
        .task { loadData() }
    }

    // MARK: Section Picker

    private var sectionPicker: some View {
        Picker("View", selection: $selectedSection) {
            Text("Store Rankings").tag(PriceSection.rankings)
            Text("Item Prices").tag(PriceSection.items)
        }
        .pickerStyle(.segmented)
    }

    // MARK: Rankings Section

    @ViewBuilder
    private var rankingsSection: some View {
        if storeRankings.isEmpty {
            emptyState
        } else {
            ForEach(storeRankings) { store in
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text(store.storeName)
                            .font(.headline)
                        Spacer()
                        Text("\(store.cheapestItemCount) cheapest")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(accentColor)
                    }

                    HStack(spacing: 16) {
                        statPill(
                            label: "Items Tracked",
                            value: "\(store.totalItemsTracked)"
                        )
                        statPill(
                            label: "Avg Savings",
                            value: String(format: "%.1f%%", store.averageSavingsPercent)
                        )
                    }

                    // Win rate bar
                    let winRate = store.totalItemsTracked > 0
                        ? Double(store.cheapestItemCount) / Double(store.totalItemsTracked) : 0
                    GeometryReader { geo in
                        ZStack(alignment: .leading) {
                            Capsule().fill(Color.systemGray4).frame(height: 6)
                            Capsule().fill(accentColor).frame(width: geo.size.width * winRate, height: 6)
                        }
                    }
                    .frame(height: 6)
                }
                .padding(14)
                .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12))
            }
        }
    }

    // MARK: Items Section

    @ViewBuilder
    private var itemsSection: some View {
        if filteredComparisons.isEmpty {
            emptyState
        } else {
            ForEach(filteredComparisons) { comparison in
                itemComparisonCard(comparison)
            }
        }
    }

    private func itemComparisonCard(_ comparison: ItemPriceComparison) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(comparison.emoji)
                    .font(.title2)
                Text(comparison.itemName)
                    .font(.headline)
                Spacer()
                if comparison.potentialSavings > 0 {
                    Text("Save \(formatPrice(comparison.potentialSavings))")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(Color.green, in: Capsule())
                }
            }

            ForEach(comparison.stores) { store in
                HStack {
                    let isCheapest = store.storeName == comparison.cheapestStore
                    if isCheapest {
                        Image(systemName: "crown.fill")
                            .font(.system(size: 10))
                            .foregroundStyle(.yellow)
                    }
                    Text(store.storeName)
                        .font(.system(size: 14, weight: isCheapest ? .semibold : .regular))
                        .foregroundStyle(isCheapest ? .primary : .secondary)

                    Spacer()

                    Text(formatPrice(store.averagePrice))
                        .font(.system(size: 14, weight: .medium, design: .monospaced))
                        .foregroundStyle(isCheapest ? accentColor : .primary)

                    Text("(\(store.purchaseCount)x)")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 2)
            }
        }
        .padding(14)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12))
    }

    // MARK: Helpers

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "tag.fill")
                .font(.system(size: 40))
                .foregroundStyle(.secondary)
            Text("No Comparisons Yet")
                .font(.headline)
            Text("Scan receipts from different stores to see price comparisons across stores.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(40)
    }

    private func statPill(label: String, value: String) -> some View {
        VStack(spacing: 2) {
            Text(value)
                .font(.system(size: 15, weight: .semibold))
            Text(label)
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
        }
    }

    private func formatPrice(_ price: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = "GBP"
        return formatter.string(from: NSNumber(value: price)) ?? String(format: "%.2f", price)
    }

    private func loadData() {
        comparisons = StorePriceComparisonService.allItemComparisons(in: modelContext)
        storeRankings = StorePriceComparisonService.storeRankings(in: modelContext)
    }
}

// MARK: - Section Enum

private enum PriceSection: String, CaseIterable {
    case rankings, items
}
