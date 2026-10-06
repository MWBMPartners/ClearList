//
//  ViewsBasketTrackerView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData
import Combine
import Charts

// MARK: - Basket Tracker View

struct BasketTrackerView: View {

    @Environment(\.modelContext) private var modelContext
    @Query(sort: \TrackedBasket.createdAt, order: .reverse) private var baskets: [TrackedBasket]
    @Query(sort: \Receipt.receiptDate, order: .reverse) private var receipts: [Receipt]

    @State private var showCreateSheet = false
    @State private var selectedBasket: TrackedBasket?
    @State private var basketToDelete: TrackedBasket?

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        Group {
            if baskets.isEmpty {
                emptyState
            } else {
                basketList
            }
        }
        .navigationTitle("Basket Tracker")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarTrailing) {
                Button { showCreateSheet = true } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Create Basket")
            }
            #else
            ToolbarItem(placement: .automatic) {
                Button { showCreateSheet = true } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Create Basket")
            }
            #endif
        }
        .sheet(isPresented: $showCreateSheet) {
            CreateBasketSheet()
        }
        .confirmationDialog(
            "Delete \"\(basketToDelete.flatMap { ListViewSafety.isAvailable($0, in: modelContext) ? $0.name : nil } ?? "basket")\"?",
            isPresented: Binding(
                get: { basketToDelete != nil },
                set: { if !$0 { basketToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: basketToDelete
        ) { basket in
            Button("Delete", role: .destructive) {
                // Sync may already have removed it while the dialog was up.
                if ListViewSafety.isAvailable(basket, in: modelContext) { modelContext.delete(basket) }
                basketToDelete = nil
            }
            Button("Cancel", role: .cancel) { basketToDelete = nil }
        } message: { _ in
            Text("The basket and its tracked items will be removed. Your receipts won't be affected.")
        }
        .navigationDestination(item: $selectedBasket) { basket in
            BasketDetailView(basket: basket)
        }
    }

    // MARK: Basket List

    private var basketList: some View {
        let latestPrices = BasketCost.latestPrices(in: receipts)
        return List {
            ForEach(baskets) { basket in
                Button { selectedBasket = basket } label: {
                    basketCard(basket, latestPrices: latestPrices)
                }
                .buttonStyle(.plain)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                    Button {
                        basketToDelete = basket
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                    .tint(.red)
                }
            }
        }
        .listStyle(.plain)
    }

    private func basketCard(_ basket: TrackedBasket, latestPrices: [String: (price: Double, store: String)]) -> some View {
        let prices = Set(basket.trackedItems.map(\.normalizedItemName)).compactMap { latestPrices[$0]?.price }
        let latestCost = prices.isEmpty ? nil : prices.moneySum

        return HStack(spacing: 14) {
            Text(basket.emoji)
                .font(.system(size: 32))

            VStack(alignment: .leading, spacing: 3) {
                Text(basket.name)
                    .font(.system(size: 16, weight: .semibold))
                Text("\(basket.trackedItems.count) items")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
            }

            Spacer()

            if let cost = latestCost {
                Text("\((cost).asCurrency)")
                    .font(.system(size: 16, weight: .bold))
                    .monospacedDigit()
                    .foregroundStyle(accentColor)
            }

            Image(systemName: "chevron.right")
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(.quaternary)
        }
        .padding(14)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "basket.fill")
                .font(.system(size: 48))
                .foregroundStyle(accentColor.opacity(0.6))
            Text("Track Basket Costs")
                .font(.system(size: 20, weight: .bold))
            Text("Create a basket of items you buy regularly\nand track how the total cost changes.")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button { showCreateSheet = true } label: {
                Label("Create Basket", systemImage: "plus")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                    .background(accentColor, in: Capsule())
            }
            .buttonStyle(.plain)
            Spacer()
            Spacer()
        }
    }
}

// MARK: - Create Basket Sheet

private struct CreateBasketSheet: View {

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var name = ""
    @State private var emoji = "🛒"
    @State private var searchText = ""
    @State private var selectedItems: [SelectedBasketItem] = []
    @State private var showTemplate = true
    /// Distinct receipt item names, read once when the sheet opens rather than per keystroke.
    @State private var receiptItemNames: [(name: String, emoji: String)] = []

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        NavigationStack {
            Form {
                Section("Basket Info") {
                    TextField("Basket Name", text: $name)
                    HStack {
                        Text("Emoji")
                            .foregroundStyle(.secondary)
                        Spacer()
                        TextField("🛒", text: $emoji)
                            .multilineTextAlignment(.trailing)
                            .frame(width: 44)
                    }
                }

                Section("Items (\(selectedItems.count))") {
                    TextField("Search receipt items...", text: $searchText)

                    if !searchText.isEmpty {
                        let matches = searchReceiptItems(query: searchText)
                        ForEach(matches.prefix(8), id: \.name) { match in
                            Button {
                                addItem(name: match.name, emoji: match.emoji)
                                searchText = ""
                            } label: {
                                HStack(spacing: 8) {
                                    Text(match.emoji)
                                    Text(match.name.capitalized)
                                        .foregroundStyle(Color.primary)
                                    Spacer()
                                    Image(systemName: "plus.circle.fill")
                                        .foregroundStyle(accentColor)
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }

                    // Selected chips
                    if !selectedItems.isEmpty {
                        FlowLayout(spacing: 8) {
                            ForEach(selectedItems) { item in
                                HStack(spacing: 4) {
                                    Text(item.emoji)
                                    Text(item.displayName.capitalized)
                                        .font(.system(size: 14, weight: .medium))
                                    Button {
                                        withAnimation { selectedItems.removeAll { $0.id == item.id } }
                                    } label: {
                                        Image(systemName: "xmark.circle.fill")
                                            .font(.system(size: 14))
                                            .foregroundStyle(.secondary)
                                            .frame(width: 44, height: 44)
                                            .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .padding(-15)
                                    .accessibilityLabel("Remove \(item.displayName.capitalized)")
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(Color.secondarySystemBackground, in: Capsule())
                            }
                        }
                    }
                }

                if showTemplate && selectedItems.isEmpty {
                    Section("Quick Start") {
                        Button {
                            loadWeeklyEssentials()
                        } label: {
                            HStack {
                                Image(systemName: "sparkles")
                                    .foregroundStyle(accentColor)
                                Text("Use \"Weekly Essentials\" template")
                                    .font(.system(size: 15, weight: .medium))
                                    .foregroundStyle(Color.primary)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .task { receiptItemNames = loadReceiptItemNames() }
            .navigationTitle("Create Basket")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { saveBasket() }
                        .disabled(name.isEmpty || selectedItems.isEmpty)
                }
            }
        }
    }

    private func addItem(name: String, emoji: String) {
        let normalized = name.lowercased().trimmingCharacters(in: .whitespaces)
        guard !selectedItems.contains(where: { $0.normalizedName == normalized }) else { return }
        withAnimation {
            selectedItems.append(SelectedBasketItem(
                normalizedName: normalized,
                displayName: name,
                emoji: emoji
            ))
        }
    }

    private func loadWeeklyEssentials() {
        name = "Weekly Essentials"
        emoji = "🛒"
        showTemplate = false
        for item in TrackedBasket.weeklyEssentialsItems {
            addItem(name: item.name, emoji: item.emoji)
        }
    }

    private func searchReceiptItems(query: String) -> [(name: String, emoji: String)] {
        let q = query.lowercased()
        return receiptItemNames.filter { $0.name.contains(q) }
    }

    private func loadReceiptItemNames() -> [(name: String, emoji: String)] {
        let allReceipts = (try? modelContext.fetch(FetchDescriptor<Receipt>())) ?? []
        var seen: Set<String> = []
        return allReceipts.flatMap(\.items).compactMap { item in
            seen.insert(item.normalizedName).inserted ? (item.normalizedName, item.emoji) : nil
        }
    }

    private func saveBasket() {
        let basket = TrackedBasket(name: name, emoji: emoji)
        modelContext.insert(basket)

        for item in selectedItems {
            let tracked = TrackedBasketItem(
                normalizedItemName: item.normalizedName,
                displayName: item.displayName,
                emoji: item.emoji
            )
            tracked.basket = basket
            modelContext.insert(tracked)
        }
        dismiss()
    }
}

private struct SelectedBasketItem: Identifiable {
    let id = UUID()
    let normalizedName: String
    let displayName: String
    let emoji: String
}

// MARK: - Basket Detail View

struct BasketDetailView: View {

    let basket: TrackedBasket

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Query(sort: \Receipt.receiptDate) private var receipts: [Receipt]
    @State private var selectedPeriod: TimePeriod = .threeMonths

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        Group {
            // iCloud can delete the basket on another device while this screen is open.
            if ListViewSafety.isAvailable(basket, in: modelContext) {
                detailContent
            } else {
                Color.systemGroupedBackground.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(basket, in: modelContext) { dismiss() }
        }
    }

    private var detailContent: some View {
        let range = selectedPeriod.dateRange
        let periodReceipts = receipts.filter { $0.receiptDate >= range.start && $0.receiptDate < range.end }
        return ScrollView {
            LazyVStack(spacing: 16) {
                costOverTimeCard(periodReceipts)
                itemsCard
                highlightsCard(periodReceipts)
                Color.clear.frame(height: 20)
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle(basket.name)
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    // MARK: Cost Over Time

    private func costOverTimeCard(_ periodReceipts: [Receipt]) -> some View {
        let data = computeBasketCostOverTime(periodReceipts)

        return VStack(alignment: .leading, spacing: 12) {
            Text("Basket Cost Over Time")
                .font(.system(size: 17, weight: .bold))

            periodPicker

            if data.count >= 2 {
                // Percentage change
                if let first = data.first, let last = data.last, first.cost > 0 {
                    let change = ((last.cost - first.cost) / first.cost) * 100
                    HStack(spacing: 8) {
                        Text("\((last.cost).asCurrency)")
                            .font(.system(size: 28, weight: .bold))
                            .monospacedDigit()

                        HStack(spacing: 3) {
                            Image(systemName: change >= 0 ? "arrow.up.right" : "arrow.down.right")
                            Text("\(String(format: "%.0f", abs(change)))%")
                        }
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(change >= 0 ? .red : .green)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(
                            (change >= 0 ? Color.red : Color.green).opacity(0.12),
                            in: Capsule()
                        )
                    }
                }

                Chart(data) { point in
                    LineMark(
                        x: .value("Date", point.date),
                        y: .value("Cost", point.cost)
                    )
                    .foregroundStyle(accentColor)
                    .interpolationMethod(.catmullRom)

                    AreaMark(
                        x: .value("Date", point.date),
                        y: .value("Cost", point.cost)
                    )
                    .foregroundStyle(
                        LinearGradient(
                            colors: [accentColor.opacity(0.3), accentColor.opacity(0.05)],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
                    .interpolationMethod(.catmullRom)

                    PointMark(
                        x: .value("Date", point.date),
                        y: .value("Cost", point.cost)
                    )
                    .foregroundStyle(accentColor)
                    .symbolSize(25)
                }
                .frame(height: 200)
                .chartYAxis {
                    AxisMarks(position: .leading) { value in
                        AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
                        AxisValueLabel {
                            if let v = value.as(Double.self) {
                                Text("\((v).asCurrencyWhole)")
                                    .font(.system(size: 11))
                            }
                        }
                    }
                }
            } else {
                Text("Need more receipts to show trend")
                    .font(.system(size: 14))
                    .foregroundStyle(.secondary)
                    .frame(height: 100)
                    .frame(maxWidth: .infinity)
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private var periodPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(TimePeriod.allCases) { period in
                    Button {
                        withAnimation { selectedPeriod = period }
                    } label: {
                        Text(period.label)
                            .font(.system(size: 13, weight: .semibold))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(
                                selectedPeriod == period ? accentColor.opacity(0.15) : Color.clear,
                                in: Capsule()
                            )
                            .foregroundStyle(selectedPeriod == period ? accentColor : .secondary)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: Items Card

    private var itemsCard: some View {
        let itemPrices = BasketCost.latestPrices(in: receipts.reversed())

        return VStack(alignment: .leading, spacing: 12) {
            Text("Items")
                .font(.system(size: 17, weight: .bold))

            ForEach(basket.trackedItems) { item in
                HStack(spacing: 10) {
                    Text(item.emoji)
                        .font(.system(size: 24))

                    Text(item.displayName.capitalized)
                        .font(.system(size: 15, weight: .medium))

                    Spacer()

                    if let info = itemPrices[item.normalizedItemName] {
                        VStack(alignment: .trailing, spacing: 2) {
                            Text("\((info.price).asCurrency)")
                                .font(.system(size: 15, weight: .semibold))
                                .monospacedDigit()
                            if !info.store.isEmpty {
                                Text(info.store)
                                    .font(.system(size: 11))
                                    .foregroundStyle(.tertiary)
                            }
                        }
                    } else {
                        Text("—")
                            .foregroundStyle(.tertiary)
                    }
                }
                if item.id != basket.trackedItems.last?.id {
                    Divider()
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Highlights

    private func highlightsCard(_ periodReceipts: [Receipt]) -> some View {
        let changes = computeItemPriceChanges(periodReceipts)

        return Group {
            if let biggest = changes.max(by: { $0.change < $1.change }),
               let best = changes.min(by: { $0.change < $1.change }),
               biggest.change > 0 || best.change < 0 {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Highlights")
                        .font(.system(size: 17, weight: .bold))

                    if biggest.change > 0 {
                        HStack(spacing: 8) {
                            Text("📈")
                            Text("Biggest increase:")
                                .foregroundStyle(.secondary)
                            Text("\(biggest.emoji) \(biggest.name.capitalized)")
                                .font(.system(size: 15, weight: .medium))
                            Spacer()
                            Text("+\(String(format: "%.0f", biggest.change))%")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(.red)
                        }
                    }

                    if best.change < 0 {
                        HStack(spacing: 8) {
                            Text("📉")
                            Text("Best saving:")
                                .foregroundStyle(.secondary)
                            Text("\(best.emoji) \(best.name.capitalized)")
                                .font(.system(size: 15, weight: .medium))
                            Spacer()
                            Text("\(String(format: "%.0f", best.change))%")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(.green)
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    // MARK: Compute Helpers

    private struct BasketCostPoint: Identifiable {
        let id = UUID()
        let date: Date
        let cost: Double
    }

    private func computeBasketCostOverTime(_ receipts: [Receipt]) -> [BasketCostPoint] {
        let itemNames = Set(basket.trackedItems.map(\.normalizedItemName))
        guard !itemNames.isEmpty else { return [] }

        let observations = receipts.map { receipt in
            (date: receipt.receiptDate,
             prices: receipt.items.filter(\.isPurchaseLine).map { (name: $0.normalizedName, unitPrice: $0.unitPrice) })
        }
        return BasketCost.series(observations, trackedNames: itemNames)
            .map { BasketCostPoint(date: $0.date, cost: $0.cost) }
    }

    private struct ItemChange {
        let name: String
        let emoji: String
        let change: Double
    }

    /// Older vs newer half of `receipts` (oldest first), split at the midpoint of their own
    /// dates so an open-ended period ("All") still has two halves.
    private func computeItemPriceChanges(_ receipts: [Receipt]) -> [ItemChange] {
        guard let oldest = receipts.first?.receiptDate, let newest = receipts.last?.receiptDate else { return [] }
        let midpoint = oldest.addingTimeInterval(newest.timeIntervalSince(oldest) / 2)
        let itemNames = Set(basket.trackedItems.map(\.normalizedItemName))
        let itemEmojis = Dictionary(basket.trackedItems.map { ($0.normalizedItemName, $0.emoji) },
                                    uniquingKeysWith: { first, _ in first })

        var oldPrices: [String: [Double]] = [:]
        var newPrices: [String: [Double]] = [:]

        for receipt in receipts {
            for item in receipt.items where item.isPurchaseLine && itemNames.contains(item.normalizedName) {
                if receipt.receiptDate < midpoint {
                    oldPrices[item.normalizedName, default: []].append(item.unitPrice)
                } else {
                    newPrices[item.normalizedName, default: []].append(item.unitPrice)
                }
            }
        }

        var changes: [ItemChange] = []
        for name in itemNames {
            guard let old = oldPrices[name], !old.isEmpty,
                  let new = newPrices[name], !new.isEmpty else { continue }
            let avgOld = old.reduce(0, +) / Double(old.count)
            let avgNew = new.reduce(0, +) / Double(new.count)
            guard avgOld > 0 else { continue }
            let pct = ((avgNew - avgOld) / avgOld) * 100
            changes.append(ItemChange(name: name, emoji: itemEmojis[name] ?? "📦", change: pct))
        }

        return changes
    }
}

// MARK: - Preview

#Preview("Basket Tracker") {
    NavigationStack {
        BasketTrackerView()
    }
    .modelContainer(.preview)
}
