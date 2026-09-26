//
//  ViewsBasketTrackerView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData
import Charts

// MARK: - Basket Tracker View

struct BasketTrackerView: View {

    @Environment(\.modelContext) private var modelContext
    @Query(sort: \TrackedBasket.createdAt, order: .reverse) private var baskets: [TrackedBasket]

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
            "Delete \"\(basketToDelete?.name ?? "basket")\"?",
            isPresented: Binding(
                get: { basketToDelete != nil },
                set: { if !$0 { basketToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: basketToDelete
        ) { basket in
            Button("Delete", role: .destructive) {
                modelContext.delete(basket)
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
        List {
            ForEach(baskets) { basket in
                Button { selectedBasket = basket } label: {
                    basketCard(basket)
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

    private func basketCard(_ basket: TrackedBasket) -> some View {
        let latestCost = computeLatestCost(for: basket)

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

    // MARK: Compute Latest Cost

    private func computeLatestCost(for basket: TrackedBasket) -> Double? {
        let itemNames = Set(basket.trackedItems.map(\.normalizedItemName))
        guard !itemNames.isEmpty else { return nil }

        let allReceipts = (try? modelContext.fetch(FetchDescriptor<Receipt>(
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        ))) ?? []

        var latestPrices: [String: Double] = [:]

        for receipt in allReceipts {
            for item in receipt.items {
                if itemNames.contains(item.normalizedName), latestPrices[item.normalizedName] == nil {
                    latestPrices[item.normalizedName] = item.unitPrice
                }
            }
            if latestPrices.count == itemNames.count { break }
        }

        guard !latestPrices.isEmpty else { return nil }
        return latestPrices.values.moneySum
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
        let allReceipts = (try? modelContext.fetch(FetchDescriptor<Receipt>())) ?? []
        var seen: Set<String> = []
        var results: [(name: String, emoji: String)] = []

        for receipt in allReceipts {
            for item in receipt.items {
                if item.normalizedName.contains(q), !seen.contains(item.normalizedName) {
                    seen.insert(item.normalizedName)
                    results.append((item.normalizedName, item.emoji))
                }
            }
        }
        return results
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

    @Environment(\.modelContext) private var modelContext
    @State private var selectedPeriod: TimePeriod = .threeMonths

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 16) {
                costOverTimeCard
                itemsCard
                highlightsCard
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

    private var costOverTimeCard: some View {
        let data = computeBasketCostOverTime()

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
        let itemPrices = computeLatestItemPrices()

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

    private var highlightsCard: some View {
        let changes = computeItemPriceChanges()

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

    private func computeBasketCostOverTime() -> [BasketCostPoint] {
        let itemNames = Set(basket.trackedItems.map(\.normalizedItemName))
        guard !itemNames.isEmpty else { return [] }

        let range = selectedPeriod.dateRange
        let startDate = range.start
        let endDate = range.end
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate >= startDate && $0.receiptDate <= endDate },
            sortBy: [SortDescriptor(\.receiptDate)]
        )
        let receipts = (try? modelContext.fetch(descriptor)) ?? []

        // Track running latest prices
        var latestPrices: [String: Double] = [:]
        var points: [BasketCostPoint] = []

        for receipt in receipts {
            var updated = false
            for item in receipt.items where itemNames.contains(item.normalizedName) {
                latestPrices[item.normalizedName] = item.unitPrice
                updated = true
            }
            if updated && latestPrices.count >= max(1, itemNames.count / 2) {
                let total = latestPrices.values.moneySum
                points.append(BasketCostPoint(date: receipt.receiptDate, cost: total))
            }
        }

        return points
    }

    private func computeLatestItemPrices() -> [String: (price: Double, store: String)] {
        let itemNames = Set(basket.trackedItems.map(\.normalizedItemName))
        let descriptor = FetchDescriptor<Receipt>(
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        let receipts = (try? modelContext.fetch(descriptor)) ?? []

        var results: [String: (price: Double, store: String)] = [:]

        for receipt in receipts {
            for item in receipt.items where itemNames.contains(item.normalizedName) {
                if results[item.normalizedName] == nil {
                    results[item.normalizedName] = (item.unitPrice, receipt.storeName)
                }
            }
            if results.count == itemNames.count { break }
        }

        return results
    }

    private struct ItemChange {
        let name: String
        let emoji: String
        let change: Double
    }

    private func computeItemPriceChanges() -> [ItemChange] {
        let range = selectedPeriod.dateRange
        let startDate = range.start
        let endDate = range.end
        let midpoint = Date(timeIntervalSince1970: (startDate.timeIntervalSince1970 + endDate.timeIntervalSince1970) / 2)
        let itemNames = Set(basket.trackedItems.map(\.normalizedItemName))
        let itemEmojis = Dictionary(uniqueKeysWithValues: basket.trackedItems.map { ($0.normalizedItemName, $0.emoji) })

        let allReceipts = (try? modelContext.fetch(FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate >= startDate && $0.receiptDate <= endDate },
            sortBy: [SortDescriptor(\.receiptDate)]
        ))) ?? []

        var oldPrices: [String: [Double]] = [:]
        var newPrices: [String: [Double]] = [:]

        for receipt in allReceipts {
            for item in receipt.items where itemNames.contains(item.normalizedName) {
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

// MARK: - Flow Layout

/// Simple flow layout for chips.
private struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var x: CGFloat = 0
        var y: CGFloat = 0
        var rowHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if x + size.width > maxWidth && x > 0 {
                x = 0
                y += rowHeight + spacing
                rowHeight = 0
            }
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }

        return CGSize(width: maxWidth, height: y + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x: CGFloat = bounds.minX
        var y: CGFloat = bounds.minY
        var rowHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if x + size.width > bounds.maxX && x > bounds.minX {
                x = bounds.minX
                y += rowHeight + spacing
                rowHeight = 0
            }
            subview.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}

// MARK: - Preview

#Preview("Basket Tracker") {
    NavigationStack {
        BasketTrackerView()
    }
    .modelContainer(.preview)
}
