//
//  ViewsReceiptDetailView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData
import Combine
import Charts

// MARK: - Receipt Detail View

struct ReceiptDetailView: View {

    let receipt: Receipt

    @Environment(\.dismiss)      private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var showDeleteAlert = false
    @State private var showBuyAgain = false
    @State private var receiptNutritionData: [ReceiptItemNutrition] = []
    // Grocery split (M9.9): Split This Receipt, then `Split With` when several lists could take it.
    @State private var showSplitWith = false
    @State private var splitWithPick: ClearList?
    @State private var splitStage: GrocerySplitStage?
    @State private var splitRequest: GrocerySplitRequest?
    @State private var existingSplit: (bill: BillSnapshot, list: ClearList)?
    /// The shared lists this receipt can be split on, worked out when the screen appears and when the server's extras
    /// answer changes, never while drawing (see `updateSplitLists`).
    @State private var splitLists: [ClearList] = []

    @Query private var loyaltyCards: [LoyaltyCard]
    @Query private var householdMembers: [HouseholdMember]
    @Query(filter: #Predicate<ClearList> { $0.isArchived == false && $0.parentListID == nil && $0.isTemplate == false },
           sort: \ClearList.updatedAt, order: .reverse)
    private var storedLists: [ClearList]

    /// Where Buy Again adds items: the newest editable grocery list, else any editable list.
    /// Templates and view-only shares never receive purchases.
    static func buyAgainTarget(in lists: [ClearList]) -> ClearList? {
        let candidates = lists.filter {
            $0.isEverydayList && !$0.isTemplate && $0.isVisibleToCurrentAccount && !$0.isSharedViewer && !$0.isProject
        }
        return candidates.first { $0.listType == .grocery } ?? candidates.first
    }

    private let accentColor = AppTheme.brand

    private var loyaltyCard: LoyaltyCard? {
        guard let cardId = receipt.loyaltyCardId else { return nil }
        return loyaltyCards.first { $0.id == cardId }
    }

    private var shoppedBy: HouseholdMember? {
        guard let memberId = receipt.householdMemberId else { return nil }
        return householdMembers.first { $0.id == memberId }
    }

    private var groupedItems: [(category: AisleCategory, items: [ReceiptItem])] {
        let grouped = Dictionary(grouping: receipt.uniqueItems) { $0.category }
        return AisleCategory.allCases.compactMap { cat in
            guard let items = grouped[cat], !items.isEmpty else { return nil }
            return (cat, items.sorted { $0.name < $1.name })
        }
    }

    var body: some View {
        Group {
            // Deleted here (then dismissed) or by iCloud on another device: never read it.
            if ListViewSafety.isAvailable(receipt, in: modelContext) {
                detailContent
            } else {
                Theme.current.canvas.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(receipt, in: modelContext) { dismiss() }
        }
    }

    private var detailContent: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                headerCard
                itemsSection
                totalsCard
                nutritionSummarySection
                actionsSection
                Color.clear.frame(height: 40)
            }
        }
        .background(Theme.current.canvas)
        // The header card names the store; the bar doesn't repeat it.
        .navigationTitle("Receipt")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarTrailing) {
                ShareLink(item: receipt.exportText) {
                    Image(systemName: "square.and.arrow.up")
                }
            }
            #else
            ToolbarItem(placement: .automatic) {
                ShareLink(item: receipt.exportText) {
                    Image(systemName: "square.and.arrow.up")
                }
            }
            #endif
        }
        .alert("Delete Receipt?", isPresented: $showDeleteAlert) {
            Button("Delete", role: .destructive) {
                guard ListViewSafety.isAvailable(receipt, in: modelContext) else { dismiss(); return }
                modelContext.delete(receipt)
                try? modelContext.save()
                dismiss()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This will permanently remove this receipt and all its items.")
        }
        .sheet(isPresented: $showBuyAgain) {
            if let targetList = Self.buyAgainTarget(in: storedLists) {
                BuyAgainSheet(
                    targetList: targetList,
                    accentColor: Color(hex: targetList.accentColorHex),
                    preselectedReceipt: receipt
                )
            } else {
                NoBuyAgainListView()
            }
        }
        .sheet(isPresented: $showSplitWith, onDismiss: {
            if let list = splitWithPick { splitWithPick = nil; Task { await routeSplit(on: list) } }
        }) {
            GrocerySplitWithSheet(lists: splitLists) { splitWithPick = $0 }
        }
        .grocerySplitPresentation(
            stage: $splitStage, request: $splitRequest,
            split: {}, openSplit: { openExistingSplit() }, declined: {}, sheetClosed: {})
        .task {
            loadNutritionData()
            updateSplitLists()
        }
        .onChange(of: SharedBills.shared.extrasAvailable) { updateSplitLists() }
    }

    // MARK: Grocery split (M9.9)

    private var splitReceipt: GrocerySplit.Receipt { GrocerySplitFlow.snapshot(of: receipt) }

    /// The shared lists this receipt can be split on (newest first). Kept in state rather than worked out while drawing:
    /// reading every list and the receipt's lines in `body` made the screen redraw with any change to them, and on the
    /// Pro Max the lazy stack then kept re-laying out the bottom of the receipt (a hang at 100% CPU, M9d review).
    private func updateSplitLists() {
        splitLists = GrocerySplitFlow.eligibleLists(storedLists, receipt: splitReceipt, bills: .shared)
    }

    private func startSplit() {
        updateSplitLists()
        let lists = splitLists
        if lists.count == 1 {
            Task { await routeSplit(on: lists[0]) }
        } else if lists.count > 1 {
            showSplitWith = true
        }
    }

    /// Pulls the list's bills, then opens the split already there for this receipt, or the split sheet.
    private func routeSplit(on list: ClearList) async {
        await SharedBills.shared.refresh(listIDs: [list.id])
        let snapshot = splitReceipt
        switch GrocerySplitFlow.offer(receipt: snapshot, target: list, bills: .shared) {
        case .none:
            break
        case .offer:
            splitRequest = GrocerySplitRequest(target: list, kind: .split(snapshot))
        case .alreadySplit(let bill):
            existingSplit = (bill, list)
            splitStage = .alreadySplit
        }
    }

    private func openExistingSplit() {
        guard let (bill, list) = existingSplit else { return }
        splitRequest = GrocerySplitRequest(target: list, kind: .open(GrocerySplitFlow.ref(of: bill, in: list)))
    }

    // MARK: Header Card

    private var headerCard: some View {
        VStack(spacing: 12) {
            HStack(spacing: 12) {
                Text(receipt.storeEmoji)
                    .appFont(size: 40)

                VStack(alignment: .leading, spacing: 4) {
                    Text(receipt.storeName)
                        .appFont(size: 22, weight: .bold)
                    Text(receipt.receiptDate.formatted(date: .long, time: .omitted))
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                if receipt.isFullyVerified {
                    Image(systemName: "checkmark.seal.fill")
                        .appFont(size: 22)
                        .foregroundStyle(.green)
                        .accessibilityLabel("Verified")
                }
            }

            if let method = receipt.paymentMethod {
                HStack(spacing: 6) {
                    Image(systemName: paymentIcon(for: method))
                        .foregroundStyle(.secondary)
                    Text(method)
                        .appFont(size: 14)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
            }

            if let address = receipt.storeAddress {
                HStack(spacing: 6) {
                    Image(systemName: "location")
                        .foregroundStyle(.secondary)
                    Text(address)
                        .appFont(size: 14)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
            }

            if let member = shoppedBy {
                HStack(spacing: 6) {
                    Text(member.emoji)
                    Text("Shopped by \(member.name)")
                        .appFont(size: 14)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
            }

            if let card = loyaltyCard {
                let points = card.estimatedPoints(for: receipt.total)
                let value = card.estimatedValue(for: receipt.total)
                HStack(spacing: 6) {
                    Text(card.emoji)
                    Text("~\(String(format: "%.0f", points)) \(card.pointsName)")
                        .appFont(size: 14, weight: .medium)
                        .foregroundStyle(Color(hex: card.accentColorHex))
                    Text("(~\((value).asCurrency))")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
            }
        }
        .padding(16)
        .cardStyle()
        .padding(.horizontal, 16)
        .padding(.top, 8)
    }

    // MARK: Items Section

    private var itemsSection: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Items")
                    .textCase(.uppercase)
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(.secondary)
                Spacer()
                Text("^[\(receipt.itemCount) item](inflect: true)")
                    .appFont(size: 13)
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 16)
            .padding(.top, 20)
            .padding(.bottom, 8)

            VStack(spacing: 0) {
                ForEach(groupedItems, id: \.category) { group in
                    // Category header
                    HStack(spacing: 8) {
                        Text(group.category.emoji)
                            .appFont(size: 16)
                        Text(group.category.displayName)
                            .appFont(size: 14, weight: .semibold)
                            .foregroundStyle(.secondary)
                        Spacer()
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(Theme.current.canvas)

                    // Items
                    ForEach(group.items) { item in
                        detailItemRow(item)
                        Divider().padding(.leading, 52)
                    }
                }
            }
            .cardStyle()
            .padding(.horizontal, 16)
        }
    }

    private func detailItemRow(_ item: ReceiptItem) -> some View {
        HStack(spacing: 12) {
            Text(item.emoji)
                .appFont(size: 28)
                .frame(minWidth: 36)

            VStack(alignment: .leading, spacing: 2) {
                Text(item.name)
                    .appFont(size: 16, weight: .medium)
                    .lineLimit(2)

                if item.quantity > 1 {
                    Text("\(item.quantity) × \(item.formattedUnitPrice)")
                        .appFont(size: 13)
                        .foregroundStyle(.tertiary)
                }
            }

            Spacer()

            Text(item.formattedPrice)
                .appFont(size: 16, weight: .semibold)
                .monospacedDigit()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
    }

    // MARK: Totals Card

    private var totalsCard: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Totals")
                    .textCase(.uppercase)
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(.secondary)
                Spacer()
            }
            .padding(.horizontal, 16)
            .padding(.top, 20)
            .padding(.bottom, 8)

            VStack(spacing: 8) {
                if let sub = receipt.subtotal {
                    totalDetailRow(label: "Subtotal", value: sub)
                }
                if let tax = receipt.tax {
                    totalDetailRow(label: "Tax/VAT", value: tax)
                }
                Divider()
                HStack {
                    Text("Total")
                        .appFont(size: 18, weight: .bold)
                    Spacer()
                    Text(receipt.total.asCurrency)
                        .appFont(size: 22, weight: .bold)
                        .monospacedDigit()
                }
            }
            .padding(16)
            .cardStyle()
            .padding(.horizontal, 16)
        }
    }

    private func totalDetailRow(label: String, value: Double) -> some View {
        HStack {
            Text(label)
                .appFont(size: 15)
                .foregroundStyle(.secondary)
            Spacer()
            Text("\((value).asCurrency)")
                .appFont(size: 15)
                .monospacedDigit()
        }
    }

    // MARK: Nutrition Summary

    @ViewBuilder
    private var nutritionSummarySection: some View {
        if !receiptNutritionData.isEmpty {
            VStack(spacing: 0) {
                HStack {
                    Text("Nutrition (Estimated)")
                        .textCase(.uppercase)
                        .appFont(size: 13, weight: .semibold)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 20)
                .padding(.bottom, 8)

                VStack(spacing: 16) {
                    // Total estimated calories
                    if let totalCal = receipt.estimatedTotalCalories, totalCal.isFinite {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Estimated Total")
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)
                                HStack(alignment: .firstTextBaseline, spacing: 4) {
                                    Text("\(totalCal, specifier: "%.0f")")
                                        .appFont(size: 28, weight: .bold, design: .rounded)
                                        .monospacedDigit()
                                    Text("kcal")
                                        .appFont(size: 15)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                        }
                    }

                    // Macro donut chart
                    let macros = aggregateMacros()
                    if macros.protein + macros.carbs + macros.fat > 0 {
                        Chart {
                            SectorMark(angle: .value("Protein", macros.protein), innerRadius: .ratio(0.6))
                                .foregroundStyle(Color(hex: "#FF3B30"))
                                .annotation(position: .overlay) {
                                    if macros.protein > 0 {
                                        Text("P").font(.app(.caption2)).fontWeight(.bold).foregroundStyle(.white)
                                    }
                                }
                            SectorMark(angle: .value("Carbs", macros.carbs), innerRadius: .ratio(0.6))
                                .foregroundStyle(Color(hex: "#007AFF"))
                                .annotation(position: .overlay) {
                                    if macros.carbs > 0 {
                                        Text("C").font(.app(.caption2)).fontWeight(.bold).foregroundStyle(.white)
                                    }
                                }
                            SectorMark(angle: .value("Fat", macros.fat), innerRadius: .ratio(0.6))
                                .foregroundStyle(Color(hex: "#FFCC00"))
                                .annotation(position: .overlay) {
                                    if macros.fat > 0 {
                                        // Black on the yellow (white was 1.5:1).
                                        Text("F").font(.app(.caption2)).fontWeight(.bold).foregroundStyle(.black)
                                    }
                                }
                        }
                        .frame(height: 140)

                        // Legend
                        HStack(spacing: 16) {
                            macroLegend(label: "Protein", value: macros.protein, color: Color(hex: "#FF3B30"))
                            macroLegend(label: "Carbs", value: macros.carbs, color: Color(hex: "#007AFF"))
                            macroLegend(label: "Fat", value: macros.fat, color: Color(hex: "#FFCC00"))
                        }
                    }

                    // Nutri-Score distribution
                    let scoreDist = nutriScoreDistribution()
                    if !scoreDist.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Nutri-Score Distribution")
                                .appFont(size: 13, weight: .semibold)
                                .foregroundStyle(.secondary)
                            HStack(spacing: 4) {
                                ForEach(scoreDist, id: \.score) { entry in
                                    VStack(spacing: 2) {
                                        Text("\(entry.count)")
                                            .font(.app(.caption2))
                                            .fontWeight(.semibold)
                                        Text(entry.score.displayName)
                                            .font(.app(.caption2))
                                            .fontWeight(.bold)
                                            .foregroundStyle(Color(hex: entry.score.letterHex))
                                            .frame(width: 24, height: 24)
                                            .background(Color(hex: entry.score.colorHex), in: RoundedRectangle(cornerRadius: 4))
                                    }
                                }
                            }
                        }
                    }

                    // NOVA breakdown
                    let novaDist = novaDistribution()
                    if !novaDist.isEmpty {
                        let total = novaDist.reduce(0) { $0 + $1.count }
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Processing Level (NOVA)")
                                .appFont(size: 13, weight: .semibold)
                                .foregroundStyle(.secondary)

                            GeometryReader { geo in
                                HStack(spacing: 0) {
                                    ForEach(novaDist, id: \.group) { entry in
                                        let fraction = Double(entry.count) / Double(max(total, 1))
                                        Rectangle()
                                            .fill(Color(hex: entry.group.colorHex))
                                            .frame(width: geo.size.width * fraction)
                                    }
                                }
                                .clipShape(Capsule())
                            }
                            .frame(height: 12)

                            HStack(spacing: 12) {
                                ForEach(novaDist, id: \.group) { entry in
                                    HStack(spacing: 4) {
                                        Circle().fill(Color(hex: entry.group.colorHex)).frame(width: 8, height: 8)
                                        Text("\(entry.group.displayName) (\(entry.count))")
                                            .font(.app(.caption2))
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }

                    // Disclaimer
                    HStack(alignment: .top, spacing: 6) {
                        Image(systemName: "info.circle")
                            .foregroundStyle(.tertiary)
                            .font(.app(.caption))
                        Text("Nutritional data is estimated using Open Food Facts. Values may vary.")
                            .font(.app(.caption2))
                            .foregroundStyle(.tertiary)
                    }
                }
                .padding(16)
                .cardStyle()
                .padding(.horizontal, 16)
            }
        }
    }

    private func macroLegend(label: String, value: Double, color: Color) -> some View {
        HStack(spacing: 4) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text("\(label) \(value, specifier: "%.0f")g")
                .font(.app(.caption))
                .foregroundStyle(.secondary)
        }
    }

    /// Copies the figures out of the cache rows: a refetch replaces rows, and a row kept
    /// in state would be read after it was deleted.
    private func loadNutritionData() {
        guard ListViewSafety.isAvailable(receipt, in: modelContext) else { return }
        let lines = receipt.uniqueItems.filter(\.isPurchaseLine)
        let cache = NutritionService.cachedEntries(for: Set(lines.map(\.normalizedName)), in: modelContext)
        receiptNutritionData = lines.compactMap { item in
            guard let entry = cache[item.normalizedName], !entry.isEmptyResult else { return nil }
            return ReceiptItemNutrition(name: item.name, emoji: item.emoji, quantity: item.safeQuantity, cache: entry)
        }
    }

    private func aggregateMacros() -> (protein: Double, carbs: Double, fat: Double) {
        var p: Double = 0, c: Double = 0, f: Double = 0
        for item in receiptNutritionData {
            let multiplier = 2.0 * Double(item.quantity) // 200g default
            p += item.protein * multiplier
            c += item.carbs * multiplier
            f += item.fat * multiplier
        }
        return (p, c, f)
    }

    private func nutriScoreDistribution() -> [(score: NutriScore, count: Int)] {
        var counts: [NutriScore: Int] = [:]
        for item in receiptNutritionData where item.nutriScore != .unknown {
            counts[item.nutriScore, default: 0] += 1
        }
        return [NutriScore.a, .b, .c, .d, .e].compactMap { score in
            guard let count = counts[score] else { return nil }
            return (score, count)
        }
    }

    private func novaDistribution() -> [(group: NOVAGroup, count: Int)] {
        var counts: [NOVAGroup: Int] = [:]
        for item in receiptNutritionData {
            if let nova = item.nova {
                counts[nova, default: 0] += 1
            }
        }
        return NOVAGroup.allCases.compactMap { group in
            guard let count = counts[group] else { return nil }
            return (group, count)
        }
    }

    // MARK: Actions

    private var actionsSection: some View {
        VStack(spacing: 12) {
            if let notes = receipt.notes, !notes.isEmpty {
                HStack {
                    Text("Notes")
                        .appFont(size: 13, weight: .semibold)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
                Text(notes)
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
            }

            Button {
                showBuyAgain = true
            } label: {
                Label("Buy Again…", systemImage: "cart.badge.plus")
                    .appFont(size: 15, weight: .medium)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(Theme.current.field,
                                in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            .buttonStyle(.tactile)

            if !splitLists.isEmpty {
                Button(action: startSplit) {
                    Label("Split This Receipt…", systemImage: "person.2")
                        .appFont(size: 15, weight: .medium)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(Theme.current.field,
                                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }
                .buttonStyle(.tactile)
                .accessibilityIdentifier("receipt-detail-split")
            }

            Button(role: .destructive) {
                showDeleteAlert = true
            } label: {
                Label("Delete Receipt", systemImage: "trash")
                    .appFont(size: 15, weight: .medium)
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(Color.red.opacity(0.08),
                                in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            .buttonStyle(.tactile)
        }
        .padding(.horizontal, 16)
        .padding(.top, 20)
    }

    // MARK: Helpers

    private func paymentIcon(for method: String) -> String {
        let lower = method.lowercased()
        if lower.contains("apple") { return "apple.logo" }
        if lower.contains("cash")  { return "banknote" }
        if lower.contains("card") || lower.contains("visa") || lower.contains("mastercard") {
            return "creditcard"
        }
        if lower.contains("contactless") { return "wave.3.right" }
        return "creditcard"
    }
}

// MARK: - Buy Again Without a List

/// Shown instead of Buy Again when there is no list it could add to.
private struct NoBuyAgainListView: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ContentUnavailableView(
                "No List to Add To",
                systemImage: "cart.badge.questionmark",
                description: Text("Create a shopping list first, then use Buy Again to add this receipt's items to it.")
            )
            .barsStayPut()
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium])
    }
}

// MARK: - Receipt Item Nutrition

/// One receipt line's nutrition, copied out of its cache row (plain values only).
struct ReceiptItemNutrition: Identifiable {
    let id = UUID()
    let name: String
    let emoji: String
    let quantity: Int
    let protein: Double
    let carbs: Double
    let fat: Double
    let nutriScore: NutriScore
    let nova: NOVAGroup?

    init(name: String, emoji: String, quantity: Int, cache: NutritionCache) {
        self.name = name
        self.emoji = emoji
        self.quantity = quantity
        self.protein = cache.plausibleProtein
        self.carbs = cache.plausibleCarbs
        self.fat = cache.plausibleFat
        self.nutriScore = cache.nutriScore
        self.nova = cache.nova
    }
}

// MARK: - Preview

#Preview("Receipt Detail") {
    NavigationStack {
        ReceiptDetailView(receipt: {
            let r = Receipt(storeName: "Tesco Express", receiptDate: .now, total: 32.47)
            return r
        }())
    }
    .modelContainer(.preview)
}
