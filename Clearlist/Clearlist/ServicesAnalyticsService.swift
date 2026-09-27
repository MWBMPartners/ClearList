//
//  ServicesAnalyticsService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import SwiftData

// MARK: - Analytics Data Types

struct ItemStats {
    let name: String
    let emoji: String
    let averagePrice: Double
    let minPrice: Double
    let maxPrice: Double
    let purchaseCount: Int
    let totalSpend: Double
    let averageDaysBetween: Double?
    let averageQuantity: Double
    let cheapestStore: String?
}

struct SpendingPoint: Identifiable {
    let id = UUID()
    let date: Date
    let amount: Double
    let tripCount: Int
}

struct CategorySpend: Identifiable {
    let id = UUID()
    let category: AisleCategory
    let amount: Double
    let percentage: Double
}

struct StoreSpend: Identifiable {
    let id = UUID()
    let store: String
    let averageSpend: Double
    let tripCount: Int
    let totalSpend: Double
}

struct TopItem: Identifiable {
    let id = UUID()
    let name: String
    let emoji: String
    let count: Int
    let totalSpend: Double
}

struct PriceChange: Identifiable {
    let id = UUID()
    let name: String
    let emoji: String
    let changePercent: Double
    let oldPrice: Double
    let newPrice: Double
}

// MARK: - Analytics Service

/// Spending, item, loyalty, household and nutrition aggregations. Aggregations take a
/// newest-first receipt array so one fetch (or a view's `@Query`) feeds every figure on a
/// screen; the `in:` forms fetch for callers that need a single figure.
struct AnalyticsService {

    // MARK: Receipts

    /// Receipts dated in the half-open range `startDate..<endDate`, newest first, so
    /// adjacent periods (this month / last month) never both count a boundary receipt.
    static func fetchReceipts(from startDate: Date, to endDate: Date, in context: ModelContext) -> [Receipt] {
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> {
                $0.receiptDate >= startDate && $0.receiptDate < endDate
            },
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
    }

    /// The receipts in a newest-first array dated in `startDate..<endDate`.
    static func receipts(_ receipts: [Receipt], from startDate: Date, to endDate: Date) -> [Receipt] {
        receipts.filter { $0.receiptDate >= startDate && $0.receiptDate < endDate }
    }

    /// Whether a `ModelContext.didSave` notification touched any model analytics read.
    static func touchesAnalyticsData(_ notification: Notification) -> Bool {
        let keys: [ModelContext.NotificationKey] = [.insertedIdentifiers, .updatedIdentifiers, .deletedIdentifiers]
        return keys.contains { key in
            (notification.savedIdentifiers(key) ?? []).contains { analyticsEntities.contains($0.entityName) }
        }
    }

    private static let analyticsEntities: Set<String> = [
        "Receipt", "ReceiptItem", "LoyaltyCard", "HouseholdMember", "PurchaseHistory", "NutritionCache",
    ]

    // MARK: Totals

    static func totalSpend(_ receipts: [Receipt]) -> Double {
        receipts.map(\.total).moneySum
    }

    // MARK: Overview

    struct Overview {
        let monthTotal: Double
        let monthTrips: Int
        /// Last month up to the same point, so the change % compares like with like.
        let lastMonthToDateTotal: Double
        /// Calendar months so far this year, including the current one.
        let monthsThisYear: Int
        let yearTotal: Double
        let topMonth: SpendingPoint?
        let monthlyLoyaltyPoints: Double
    }

    /// This month, the same span of last month, and this year, from newest-first receipts
    /// reaching back at least to the start of last month and of this year.
    static func overview(_ receipts: [Receipt], cards: [LoyaltyCard], now: Date = .now) -> Overview {
        let calendar = Calendar.current
        let monthStart = calendar.dateInterval(of: .month, for: now)?.start ?? now
        let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: monthStart) ?? monthStart
        let lastMonthToDate = min(calendar.date(byAdding: .month, value: -1, to: now) ?? monthStart, monthStart)
        let yearStart = calendar.dateInterval(of: .year, for: now)?.start ?? now

        let thisMonth = Self.receipts(receipts, from: monthStart, to: now)
        let thisYear = Self.receipts(receipts, from: yearStart, to: now)
        return Overview(
            monthTotal: totalSpend(thisMonth),
            monthTrips: thisMonth.count,
            lastMonthToDateTotal: totalSpend(Self.receipts(receipts, from: lastMonthStart, to: lastMonthToDate)),
            monthsThisYear: calendar.component(.month, from: now),
            yearTotal: totalSpend(thisYear),
            topMonth: spendOverTime(thisYear, interval: .month).max { $0.amount < $1.amount },
            monthlyLoyaltyPoints: loyaltyPointsSummary(thisMonth, cards: cards).reduce(0) { $0 + $1.totalPoints }
        )
    }

    // MARK: Spend Over Time

    static func spendOverTime(_ receipts: [Receipt], interval: Calendar.Component) -> [SpendingPoint] {
        let calendar = Calendar.current
        var grouped: [Date: (amount: Double, count: Int)] = [:]

        for receipt in receipts {
            let periodStart = calendar.dateInterval(of: interval, for: receipt.receiptDate)?.start ?? receipt.receiptDate
            let existing = grouped[periodStart, default: (0, 0)]
            grouped[periodStart] = (existing.amount + receipt.total, existing.count + 1)
        }

        return grouped.map { SpendingPoint(date: $0.key, amount: $0.value.amount, tripCount: $0.value.count) }
            .sorted { $0.date < $1.date }
    }

    // MARK: Item Price History

    static func itemPriceHistory(_ receipts: [Receipt], normalizedName: String) -> [(date: Date, price: Double)] {
        var history: [(date: Date, price: Double)] = []
        for receipt in receipts {
            for item in receipt.items where item.normalizedName == normalizedName {
                history.append((date: receipt.receiptDate, price: item.unitPrice))
            }
        }
        return history.sorted { $0.date < $1.date }
    }

    // MARK: Item Stats

    /// `normalizedName` must come from `ReceiptScannerService.publicNormalizeName`.
    static func itemStats(normalizedName: String, in context: ModelContext) -> ItemStats? {
        itemStats(fetchReceipts(from: .distantPast, to: .distantFuture, in: context), normalizedName: normalizedName)
    }

    static func itemStats(_ receipts: [Receipt], normalizedName: String) -> ItemStats? {
        var prices: [Double] = []
        var lineTotals: [Double] = []
        var quantities: [Int] = []
        var dates: [Date] = []
        var storePrices: [String: (total: Double, count: Int)] = [:]
        var emoji = "📦"

        for receipt in receipts {
            for item in receipt.items where item.normalizedName == normalizedName {
                prices.append(item.unitPrice)
                lineTotals.append(item.totalPrice)
                quantities.append(item.quantity)
                dates.append(receipt.receiptDate)
                emoji = item.emoji
                let existing = storePrices[receipt.storeName, default: (0, 0)]
                storePrices[receipt.storeName] = (existing.total + item.unitPrice, existing.count + 1)
            }
        }

        guard !prices.isEmpty else { return nil }

        return ItemStats(
            name: normalizedName,
            emoji: emoji,
            averagePrice: prices.reduce(0, +) / Double(prices.count),
            minPrice: prices.min() ?? 0,
            maxPrice: prices.max() ?? 0,
            purchaseCount: prices.count,
            totalSpend: lineTotals.moneySum,
            averageDaysBetween: averageDaysBetween(dates.sorted()),
            averageQuantity: Double(quantities.reduce(0, +)) / Double(quantities.count),
            cheapestStore: cheapestStore(storePrices)
        )
    }

    // MARK: Category Breakdown

    static func categoryBreakdown(_ receipts: [Receipt]) -> [CategorySpend] {
        var totals: [AisleCategory: Double] = [:]
        for receipt in receipts {
            for item in receipt.items {
                totals[item.category, default: 0] += item.totalPrice
            }
        }

        let grandTotal = totals.values.moneySum
        guard grandTotal > 0 else { return [] }

        return totals.map { cat, amount in
            CategorySpend(category: cat, amount: amount, percentage: amount / grandTotal * 100)
        }.sorted { $0.amount > $1.amount }
    }

    // MARK: Store Comparison

    static func storeComparison(_ receipts: [Receipt]) -> [StoreSpend] {
        var storeData: [String: (total: Double, count: Int)] = [:]
        for receipt in receipts {
            let existing = storeData[receipt.storeName, default: (0, 0)]
            storeData[receipt.storeName] = (existing.total + receipt.total, existing.count + 1)
        }

        return storeData.map { store, data in
            StoreSpend(
                store: store,
                averageSpend: data.total / Double(data.count),
                tripCount: data.count,
                totalSpend: data.total
            )
        }.sorted { $0.totalSpend > $1.totalSpend }
    }

    // MARK: Top Items

    static func topItems(_ receipts: [Receipt], limit: Int = 10) -> [TopItem] {
        var itemData: [String: (emoji: String, count: Int, totalSpend: Double)] = [:]
        for receipt in receipts {
            for item in receipt.items {
                let existing = itemData[item.normalizedName, default: (item.emoji, 0, 0)]
                itemData[item.normalizedName] = (
                    existing.emoji,
                    existing.count + 1,
                    existing.totalSpend + item.totalPrice
                )
            }
        }

        return Array(
            itemData.map { name, data in
                TopItem(name: name, emoji: data.emoji, count: data.count, totalSpend: data.totalSpend)
            }
            .sorted { $0.count > $1.count }
            .prefix(limit)
        )
    }

    // MARK: Price Changes

    /// Average unit price in the older vs newer half of the receipts (5%+ changes only). The
    /// split is the midpoint of the receipts' own dates, so an open-ended period still has two halves.
    static func priceChanges(_ receipts: [Receipt]) -> [PriceChange] {
        guard let newest = receipts.first?.receiptDate,
              let oldest = receipts.last?.receiptDate else { return [] }
        let midpoint = oldest.addingTimeInterval(newest.timeIntervalSince(oldest) / 2)

        var oldPrices: [String: (emoji: String, prices: [Double])] = [:]
        var newPrices: [String: (emoji: String, prices: [Double])] = [:]

        for receipt in receipts {
            let isOlder = receipt.receiptDate < midpoint
            for item in receipt.items {
                if isOlder {
                    var existing = oldPrices[item.normalizedName, default: (item.emoji, [])]
                    existing.prices.append(item.unitPrice)
                    oldPrices[item.normalizedName] = existing
                } else {
                    var existing = newPrices[item.normalizedName, default: (item.emoji, [])]
                    existing.prices.append(item.unitPrice)
                    newPrices[item.normalizedName] = existing
                }
            }
        }

        var changes: [PriceChange] = []

        for (name, newData) in newPrices {
            guard let oldData = oldPrices[name] else { continue }
            let avgOld = oldData.prices.reduce(0, +) / Double(oldData.prices.count)
            let avgNew = newData.prices.reduce(0, +) / Double(newData.prices.count)
            guard avgOld > 0 else { continue }
            let changePct = ((avgNew - avgOld) / avgOld) * 100

            if abs(changePct) >= 5 { // Only report 5%+ changes
                changes.append(PriceChange(
                    name: name,
                    emoji: newData.emoji,
                    changePercent: changePct,
                    oldPrice: avgOld,
                    newPrice: avgNew
                ))
            }
        }

        return changes.sorted { abs($0.changePercent) > abs($1.changePercent) }
    }

    // MARK: Loyalty Points

    struct LoyaltyPointsSummary: Identifiable {
        let id = UUID()
        let cardName: String
        let emoji: String
        let accentHex: String
        let pointsName: String
        let totalPoints: Double
        let totalValue: Double
    }

    static func loyaltyPointsSummary(_ receipts: [Receipt], cards: [LoyaltyCard]) -> [LoyaltyPointsSummary] {
        var spendByCard: [UUID: Double] = [:]
        for receipt in receipts {
            guard let cardId = receipt.loyaltyCardId else { continue }
            spendByCard[cardId, default: 0] += receipt.total
        }

        return cards.compactMap { card in
            guard let spend = spendByCard[card.id], spend > 0 else { return nil }
            return LoyaltyPointsSummary(
                cardName: card.cardName,
                emoji: card.emoji,
                accentHex: card.accentColorHex,
                pointsName: card.pointsName,
                totalPoints: card.estimatedPoints(for: spend),
                totalValue: card.estimatedValue(for: spend)
            )
        }
    }

    static func loyaltyPointsOverTime(
        _ receipts: [Receipt],
        interval: Calendar.Component,
        cards: [LoyaltyCard]
    ) -> [SpendingPoint] {
        let calendar = Calendar.current
        let cardsById = Dictionary(cards.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })

        var grouped: [Date: Double] = [:]
        for receipt in receipts {
            guard let cardId = receipt.loyaltyCardId,
                  let card = cardsById[cardId] else { continue }
            let periodStart = calendar.dateInterval(of: interval, for: receipt.receiptDate)?.start ?? receipt.receiptDate
            grouped[periodStart, default: 0] += card.estimatedPoints(for: receipt.total)
        }

        return grouped.map { SpendingPoint(date: $0.key, amount: $0.value, tripCount: 0) }
            .sorted { $0.date < $1.date }
    }

    // MARK: Household Analytics

    struct MemberSpend: Identifiable {
        let id = UUID()
        let memberId: UUID
        let memberName: String
        let emoji: String
        let colorHex: String
        let totalSpend: Double
        let tripCount: Int
        let favouriteStore: String?
    }

    static func householdBreakdown(_ receipts: [Receipt], members: [HouseholdMember]) -> [MemberSpend] {
        let membersById = Dictionary(members.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var data: [UUID: (total: Double, count: Int, stores: [String: Int])] = [:]

        for receipt in receipts {
            guard let memberId = receipt.householdMemberId else { continue }
            var existing = data[memberId, default: (0, 0, [:])]
            existing.total += receipt.total
            existing.count += 1
            existing.stores[receipt.storeName, default: 0] += 1
            data[memberId] = existing
        }

        return data.compactMap { memberId, info in
            guard let member = membersById[memberId] else { return nil }
            return MemberSpend(
                memberId: memberId,
                memberName: member.name,
                emoji: member.emoji,
                colorHex: member.colorHex,
                totalSpend: info.total,
                tripCount: info.count,
                favouriteStore: info.stores.max(by: { $0.value < $1.value })?.key
            )
        }.sorted { $0.totalSpend > $1.totalSpend }
    }

    // MARK: - Nutrition Analytics

    struct NutritionSummary {
        let avgCaloriesPerShop: Double
        let totalProtein: Double
        let totalCarbs: Double
        let totalFat: Double
        let nutriScoreDistribution: [NutriScore: Int]
        let novaDistribution: [NOVAGroup: Int]
        let receiptCount: Int
    }

    struct NutriScorePoint: Identifiable {
        let id = UUID()
        let date: Date
        let averageScore: Double
    }

    struct CategoryNutrition: Identifiable {
        let id = UUID()
        let category: AisleCategory
        let calories: Double
        let caloriePercentage: Double
    }

    struct ItemNutrition: Identifiable {
        let id = UUID()
        let name: String
        let emoji: String
        let nutriScore: NutriScore
        let purchaseCount: Int
    }

    struct NutritionReport {
        let summary: NutritionSummary
        let categoryNutrition: [CategoryNutrition]
        let leaderboard: (best: [ItemNutrition], watch: [ItemNutrition])
    }

    /// Nutrition summary, calories by category and the best/watch leaderboards in one pass,
    /// reading cache rows for just these receipts' items in one fetch. Nil without receipts.
    /// Estimates assume a 200 g serving per unit bought.
    static func nutritionReport(_ receipts: [Receipt], in context: ModelContext) -> NutritionReport? {
        guard !receipts.isEmpty else { return nil }
        let cache = nutritionCache(for: receipts, in: context)

        var totalCal: Double = 0
        var totalP: Double = 0
        var totalC: Double = 0
        var totalF: Double = 0
        var scoreDist: [NutriScore: Int] = [:]
        var novaDist: [NOVAGroup: Int] = [:]
        var caloriesByCategory: [AisleCategory: Double] = [:]
        var scoredItems: [String: (emoji: String, score: NutriScore, count: Int)] = [:]

        for receipt in receipts {
            for item in receipt.items {
                guard let entry = cache[item.normalizedName], !entry.isEmptyResult else { continue }
                let mult = 2.0 * Double(item.quantity)
                let calories = (entry.caloriesPer100g ?? 0) * mult
                totalCal += calories
                totalP += (entry.proteinPer100g ?? 0) * mult
                totalC += (entry.carbsPer100g ?? 0) * mult
                totalF += (entry.fatPer100g ?? 0) * mult
                caloriesByCategory[item.category, default: 0] += calories
                if let nova = entry.nova {
                    novaDist[nova, default: 0] += 1
                }
                guard entry.nutriScore != .unknown else { continue }
                scoreDist[entry.nutriScore, default: 0] += 1
                let existing = scoredItems[item.normalizedName, default: (item.emoji, entry.nutriScore, 0)]
                scoredItems[item.normalizedName] = (existing.emoji, existing.score, existing.count + item.quantity)
            }
        }

        let summary = NutritionSummary(
            avgCaloriesPerShop: totalCal / Double(receipts.count),
            totalProtein: totalP,
            totalCarbs: totalC,
            totalFat: totalF,
            nutriScoreDistribution: scoreDist,
            novaDistribution: novaDist,
            receiptCount: receipts.count
        )

        let categories: [CategoryNutrition] = totalCal > 0
            ? caloriesByCategory.map { cat, cal in
                CategoryNutrition(category: cat, calories: cal, caloriePercentage: (cal / totalCal) * 100)
            }.sorted { $0.calories > $1.calories }
            : []

        var best: [ItemNutrition] = []
        var watch: [ItemNutrition] = []
        for (name, data) in scoredItems {
            let item = ItemNutrition(name: name, emoji: data.emoji, nutriScore: data.score, purchaseCount: data.count)
            switch data.score {
            case .a, .b: best.append(item)
            case .d, .e: watch.append(item)
            default: break
            }
        }
        best.sort { $0.purchaseCount > $1.purchaseCount }
        watch.sort { $0.purchaseCount > $1.purchaseCount }

        return NutritionReport(
            summary: summary,
            categoryNutrition: categories,
            leaderboard: (Array(best.prefix(10)), Array(watch.prefix(10)))
        )
    }

    static func nutriScoreTrend(
        _ receipts: [Receipt],
        interval: Calendar.Component,
        in context: ModelContext
    ) -> [NutriScorePoint] {
        let calendar = Calendar.current
        let cache = nutritionCache(for: receipts, in: context)
        var grouped: [Date: (total: Double, count: Int)] = [:]

        for receipt in receipts {
            let periodStart = calendar.dateInterval(of: interval, for: receipt.receiptDate)?.start ?? receipt.receiptDate
            for item in receipt.items {
                guard let entry = cache[item.normalizedName],
                      !entry.isEmptyResult,
                      entry.nutriScore != .unknown else { continue }
                let existing = grouped[periodStart, default: (0, 0)]
                grouped[periodStart] = (existing.total + Double(entry.nutriScore.numericValue), existing.count + 1)
            }
        }

        return grouped.map { date, data in
            NutriScorePoint(date: date, averageScore: data.total / Double(max(data.count, 1)))
        }.sorted { $0.date < $1.date }
    }

    /// Cache rows for the items on `receipts`, fetched by name in one query.
    private static func nutritionCache(for receipts: [Receipt], in context: ModelContext) -> [String: NutritionCache] {
        NutritionService.cachedEntries(for: Set(receipts.flatMap { $0.items.map(\.normalizedName) }), in: context)
    }

    // MARK: - Check-Off Frequency Analytics

    struct CheckOffFrequencyItem: Identifiable {
        let id = UUID()
        let name: String
        let emoji: String
        let checkOffCount: Int
        let averageDaysBetween: Double?
        let lastCheckedOff: Date?
        let averagePrice: Double?
        let averageQuantity: Double?
        let cheapestStore: String?
    }

    /// Top items by check-off frequency from grocery lists, enriched with pricing from
    /// `receipts` (the same period, newest first) dated within a day of a check-off.
    /// Only list check-offs count (`listName != nil`); older builds also wrote a history
    /// row per receipt line, which would double count every scanned purchase.
    static func checkOffFrequency(
        _ receipts: [Receipt],
        limit: Int = 10,
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [CheckOffFrequencyItem] {
        let descriptor = FetchDescriptor<PurchaseHistory>(
            predicate: #Predicate<PurchaseHistory> {
                $0.purchasedAt >= startDate && $0.purchasedAt < endDate && $0.listName != nil
            }
        )
        guard let records = try? context.fetch(descriptor), !records.isEmpty else { return [] }

        var itemData: [String: (emoji: String, dates: [Date])] = [:]
        for record in records {
            var existing = itemData[record.itemName, default: (record.emoji ?? "📦", [])]
            existing.dates.append(record.purchasedAt)
            if let emoji = record.emoji { existing.emoji = emoji }
            itemData[record.itemName] = existing
        }

        // Rank first, then cross-reference receipts only for the items shown.
        return itemData
            .sorted { $0.value.dates.count > $1.value.dates.count }
            .prefix(limit)
            .map { checkOffItem(name: $0.key, emoji: $0.value.emoji, dates: $0.value.dates, receipts: receipts) }
    }

    /// Detailed check-off stats for a single item. `normalizedName` is a
    /// `PurchaseHistory.itemName` key (lowercased, trimmed); `receipts` may be any
    /// newest-first superset of the check-off days, since matching is by date.
    static func checkOffItemDetail(
        normalizedName: String,
        receipts: [Receipt],
        in context: ModelContext
    ) -> CheckOffFrequencyItem? {
        let descriptor = FetchDescriptor<PurchaseHistory>(
            predicate: #Predicate<PurchaseHistory> { $0.itemName == normalizedName && $0.listName != nil }
        )
        guard let records = try? context.fetch(descriptor), !records.isEmpty else { return nil }

        let emoji = records.last(where: { $0.emoji != nil })?.emoji ?? "📦"
        return checkOffItem(name: normalizedName, emoji: emoji, dates: records.map(\.purchasedAt), receipts: receipts)
    }

    private static func checkOffItem(name: String, emoji: String, dates: [Date], receipts: [Receipt]) -> CheckOffFrequencyItem {
        let sortedDates = dates.sorted()
        let matched = crossReferenceReceipts(receipts, itemName: name, checkOffDates: sortedDates)
        return CheckOffFrequencyItem(
            name: name,
            emoji: emoji,
            checkOffCount: dates.count,
            averageDaysBetween: averageDaysBetween(sortedDates),
            lastCheckedOff: sortedDates.last,
            averagePrice: average(matched.prices),
            averageQuantity: average(matched.quantities),
            cheapestStore: cheapestStore(matched.storePrices)
        )
    }

    // MARK: Price Alert

    /// Returns the median unit price for an item from the last 6 months of receipt history.
    /// Needs ≥ 2 data points to be reliable; returns nil otherwise.
    static func recentMedianPrice(for normalizedName: String, in context: ModelContext) -> Double? {
        let sixMonthsAgo = Calendar.current.date(byAdding: .month, value: -6, to: .now) ?? .distantPast
        let receipts = fetchReceipts(from: sixMonthsAgo, to: .now, in: context)
        var prices: [Double] = []
        for receipt in receipts {
            for item in receipt.items where item.normalizedName == normalizedName {
                prices.append(item.unitPrice)
            }
        }
        guard prices.count >= 2 else { return nil }
        let sorted = prices.sorted()
        let mid = sorted.count / 2
        return sorted.count.isMultiple(of: 2)
            ? (sorted[mid - 1] + sorted[mid]) / 2.0
            : sorted[mid]
    }

    // MARK: - Private Helpers

    private static func average(_ values: [Double]) -> Double? {
        values.isEmpty ? nil : values.reduce(0, +) / Double(values.count)
    }

    /// Compute average days between sorted dates. Returns nil if fewer than 2 dates.
    private static func averageDaysBetween(_ sortedDates: [Date]) -> Double? {
        guard sortedDates.count >= 2,
              let first = sortedDates.first,
              let last = sortedDates.last else { return nil }
        let totalDays = Calendar.current.dateComponents(
            [.day], from: first, to: last
        ).day ?? 0
        return Double(totalDays) / Double(sortedDates.count - 1)
    }

    /// Cross-reference receipts against check-off dates using pre-computed day boundaries.
    /// Uses a Set of day-ordinals for O(1) date matching instead of nested iteration.
    private static func crossReferenceReceipts(
        _ receipts: [Receipt],
        itemName: String,
        checkOffDates: [Date]
    ) -> (prices: [Double], quantities: [Double], storePrices: [String: (total: Double, count: Int)]) {
        let calendar = Calendar.current
        let receiptKey = ReceiptScannerService.publicNormalizeName(itemName)

        // Build a Set of day-ordinals (±1 day) from check-off dates for O(1) lookup
        var matchDays = Set<Int>()
        for date in checkOffDates {
            let day = calendar.ordinality(of: .day, in: .era, for: date) ?? 0
            matchDays.insert(day - 1)
            matchDays.insert(day)
            matchDays.insert(day + 1)
        }

        var prices: [Double] = []
        var quantities: [Double] = []
        var storePrices: [String: (total: Double, count: Int)] = [:]

        for receipt in receipts {
            let receiptDay = calendar.ordinality(of: .day, in: .era, for: receipt.receiptDate) ?? 0
            guard matchDays.contains(receiptDay) else { continue }

            for receiptItem in receipt.items where receiptItem.normalizedName == receiptKey {
                prices.append(receiptItem.unitPrice)
                quantities.append(Double(receiptItem.quantity))
                let existing = storePrices[receipt.storeName, default: (0, 0)]
                storePrices[receipt.storeName] = (existing.total + receiptItem.unitPrice, existing.count + 1)
            }
        }

        return (prices, quantities, storePrices)
    }

    /// Store with the lowest average unit price, from per-store (sum of unit prices, count).
    /// Ties resolve alphabetically so the result is stable.
    private static func cheapestStore(_ storePrices: [String: (total: Double, count: Int)]) -> String? {
        storePrices.min(by: {
            ($0.value.total / Double($0.value.count), $0.key) < ($1.value.total / Double($1.value.count), $1.key)
        })?.key
    }

    // MARK: Frequently Bought Together

    /// A single co-occurring item result.
    struct FrequentlyBoughtItem: Identifiable {
        let id = UUID()
        let name: String
        let normalizedName: String
        let emoji: String
        let coOccurrenceCount: Int
        /// Fraction of receipts containing `targetName` that also contain this item (0–1).
        let coOccurrenceRate: Double
    }

    /// Returns items that most often appear in the same receipt as `targetNormalizedName`.
    /// Only considers receipts from the past `lookbackDays` days (default 365).
    /// Requires at least `minCoOccurrences` shared receipts to be returned.
    static func frequentlyBoughtTogether(
        with targetNormalizedName: String,
        limit: Int = 8,
        lookbackDays: Int = 365,
        minCoOccurrences: Int = 2,
        in context: ModelContext
    ) -> [FrequentlyBoughtItem] {
        let start = Calendar.current.date(byAdding: .day, value: -lookbackDays, to: .now) ?? .distantPast
        let receipts = fetchReceipts(from: start, to: .now, in: context)

        // Find receipts that contain the target item
        let matchingReceipts = receipts.filter { receipt in
            receipt.items.contains { $0.normalizedName == targetNormalizedName }
        }
        guard !matchingReceipts.isEmpty else { return [] }

        // Count co-occurrences
        var coOccurrences: [String: (name: String, emoji: String, count: Int)] = [:]
        for receipt in matchingReceipts {
            for item in receipt.items where item.normalizedName != targetNormalizedName {
                let existing = coOccurrences[item.normalizedName, default: (item.name, item.emoji, 0)]
                coOccurrences[item.normalizedName] = (existing.name, existing.emoji, existing.count + 1)
            }
        }

        let totalBaskets = Double(matchingReceipts.count)
        return coOccurrences
            .filter { $0.value.count >= minCoOccurrences }
            .map { normName, data in
                FrequentlyBoughtItem(
                    name: data.name,
                    normalizedName: normName,
                    emoji: data.emoji,
                    coOccurrenceCount: data.count,
                    coOccurrenceRate: Double(data.count) / totalBaskets
                )
            }
            .sorted { $0.coOccurrenceCount > $1.coOccurrenceCount }
            .prefix(limit)
            .map { $0 }
    }

    // MARK: Suggested Budget

    /// Returns a suggested budget for a new list based on the average total of the
    /// last `sampleCount` receipts (default 5), rounded to the nearest £5.
    /// Returns nil when there is insufficient receipt history.
    static func suggestedBudget(
        sampleCount: Int = 5,
        in context: ModelContext
    ) -> Double? {
        // Fetch the most recent receipts by date
        var descriptor = FetchDescriptor<Receipt>(
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        descriptor.fetchLimit = sampleCount
        guard let recent = try? context.fetch(descriptor),
              recent.count >= 2 else { return nil }

        let average = recent.map(\.total).reduce(0, +) / Double(recent.count)
        guard average > 0 else { return nil }

        // Round to the nearest £5 so it looks like a human chose it
        let rounded = (average / 5.0).rounded() * 5.0
        return max(5, rounded)
    }
}
