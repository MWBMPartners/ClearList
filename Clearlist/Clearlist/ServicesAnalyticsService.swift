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

struct AnalyticsService {

    // MARK: Total Spend

    static func totalSpend(from startDate: Date, to endDate: Date, in context: ModelContext) -> Double {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        return receipts.map(\.total).moneySum
    }

    // MARK: Trip Count

    static func tripCount(from startDate: Date, to endDate: Date, in context: ModelContext) -> Int {
        fetchReceipts(from: startDate, to: endDate, in: context).count
    }

    // MARK: Average Spend Per Trip

    static func averageSpendPerTrip(from startDate: Date, to endDate: Date, in context: ModelContext) -> Double {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        guard !receipts.isEmpty else { return 0 }
        return receipts.map(\.total).moneySum / Double(receipts.count)
    }

    // MARK: Spend Over Time

    static func spendOverTime(
        from startDate: Date,
        to endDate: Date,
        interval: Calendar.Component,
        in context: ModelContext
    ) -> [SpendingPoint] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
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

    static func itemPriceHistory(
        normalizedName: String,
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [(date: Date, price: Double)] {
        let allReceipts = fetchReceipts(from: startDate, to: endDate, in: context)
        var history: [(date: Date, price: Double)] = []

        for receipt in allReceipts {
            for item in receipt.items where item.normalizedName == normalizedName {
                history.append((date: receipt.receiptDate, price: item.unitPrice))
            }
        }

        return history.sorted { $0.date < $1.date }
    }

    // MARK: Item Stats

    /// `normalizedName` must come from `ReceiptScannerService.publicNormalizeName`.
    static func itemStats(normalizedName: String, in context: ModelContext) -> ItemStats? {
        // Only fetch receipts that actually contain this item by scanning once
        let allReceipts = fetchReceipts(from: .distantPast, to: .distantFuture, in: context)
        var prices: [Double] = []
        var lineTotals: [Double] = []
        var quantities: [Int] = []
        var dates: [Date] = []
        var storePrices: [String: (total: Double, count: Int)] = [:]
        var emoji = "📦"

        for receipt in allReceipts {
            for item in receipt.items where item.normalizedName == normalizedName {
                prices.append(item.unitPrice)
                lineTotals.append(item.totalPrice)
                quantities.append(item.quantity)
                dates.append(receipt.receiptDate)
                emoji = item.emoji
                let store = receipt.storeName
                let existing = storePrices[store, default: (0, 0)]
                storePrices[store] = (existing.total + item.unitPrice, existing.count + 1)
            }
        }

        guard !prices.isEmpty else { return nil }

        let sortedDates = dates.sorted()
        let daysBetween = Self.averageDaysBetween(sortedDates)

        return ItemStats(
            name: normalizedName,
            emoji: emoji,
            averagePrice: prices.reduce(0, +) / Double(prices.count),
            minPrice: prices.min() ?? 0,
            maxPrice: prices.max() ?? 0,
            purchaseCount: prices.count,
            totalSpend: lineTotals.moneySum,
            averageDaysBetween: daysBetween,
            averageQuantity: Double(quantities.reduce(0, +)) / Double(quantities.count),
            cheapestStore: cheapestStore(storePrices)
        )
    }

    // MARK: Category Breakdown

    static func categoryBreakdown(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [CategorySpend] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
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

    static func storeComparison(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [StoreSpend] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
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

    static func topItems(
        limit: Int = 10,
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [TopItem] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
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

    static func priceChanges(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [PriceChange] {
        // Single fetch (newest first), split in memory at the midpoint of the receipts'
        // own dates so an open-ended period ("All") still has two halves.
        let allReceipts = fetchReceipts(from: startDate, to: endDate, in: context)
        guard let newest = allReceipts.first?.receiptDate,
              let oldest = allReceipts.last?.receiptDate else { return [] }
        let midpoint = oldest.addingTimeInterval(newest.timeIntervalSince(oldest) / 2)

        var oldPrices: [String: (emoji: String, prices: [Double])] = [:]
        var newPrices: [String: (emoji: String, prices: [Double])] = [:]

        for receipt in allReceipts {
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

    // MARK: Monthly Budget

    static func monthlyProjection(
        budgetAmount: Double?,
        in context: ModelContext
    ) -> (spent: Double, projected: Double, daysRemaining: Int)? {
        let calendar = Calendar.current
        guard let monthInterval = calendar.dateInterval(of: .month, for: .now) else { return nil }

        let spent = totalSpend(from: monthInterval.start, to: .now, in: context)
        let daysSoFar = max(1, calendar.dateComponents([.day], from: monthInterval.start, to: .now).day ?? 1)
        let totalDays = calendar.dateComponents([.day], from: monthInterval.start, to: monthInterval.end).day ?? 30
        let daysRemaining = totalDays - daysSoFar

        let dailyRate = spent / Double(daysSoFar)
        let projected = dailyRate * Double(totalDays)

        return (spent: spent, projected: projected, daysRemaining: daysRemaining)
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

    static func loyaltyPointsSummary(
        from startDate: Date,
        to endDate: Date,
        cards: [LoyaltyCard],
        in context: ModelContext
    ) -> [LoyaltyPointsSummary] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)

        var pointsByCard: [UUID: Double] = [:]
        for receipt in receipts {
            guard let cardId = receipt.loyaltyCardId else { continue }
            pointsByCard[cardId, default: 0] += receipt.total
        }

        return cards.compactMap { card in
            guard let spend = pointsByCard[card.id], spend > 0 else { return nil }
            let points = card.estimatedPoints(for: spend)
            let value = card.estimatedValue(for: spend)
            return LoyaltyPointsSummary(
                cardName: card.cardName,
                emoji: card.emoji,
                accentHex: card.accentColorHex,
                pointsName: card.pointsName,
                totalPoints: points,
                totalValue: value
            )
        }
    }

    static func loyaltyPointsOverTime(
        from startDate: Date,
        to endDate: Date,
        interval: Calendar.Component,
        cards: [LoyaltyCard],
        in context: ModelContext
    ) -> [SpendingPoint] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        let calendar = Calendar.current
        let cardsById = Dictionary(uniqueKeysWithValues: cards.map { ($0.id, $0) })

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
        let averagePerTrip: Double
        let favouriteStore: String?
    }

    static func householdBreakdown(
        from startDate: Date,
        to endDate: Date,
        members: [HouseholdMember],
        in context: ModelContext
    ) -> [MemberSpend] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        let membersById = Dictionary(uniqueKeysWithValues: members.map { ($0.id, $0) })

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
            let favStore = info.stores.max(by: { $0.value < $1.value })?.key
            return MemberSpend(
                memberId: memberId,
                memberName: member.name,
                emoji: member.emoji,
                colorHex: member.colorHex,
                totalSpend: info.total,
                tripCount: info.count,
                averagePerTrip: info.count > 0 ? info.total / Double(info.count) : 0,
                favouriteStore: favStore
            )
        }.sorted { $0.totalSpend > $1.totalSpend }
    }

    /// Fetch receipts filtered by household member.
    static func totalSpendByMember(
        memberId: UUID?,
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> Double {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        if let memberId {
            return receipts.filter { $0.householdMemberId == memberId }.map(\.total).moneySum
        }
        return receipts.map(\.total).moneySum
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

    struct MacroBreakdown {
        let protein: Double
        let carbs: Double
        let fat: Double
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
        let spendPercentage: Double
    }

    struct ItemNutrition: Identifiable {
        let id = UUID()
        let name: String
        let emoji: String
        let nutriScore: NutriScore
        let purchaseCount: Int
    }

    static func nutritionSummary(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> NutritionSummary? {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        guard !receipts.isEmpty else { return nil }

        // Batch-load all unique item names, then look up nutrition once per name
        let nutritionCache = batchNutritionLookup(for: receipts, in: context)

        var totalCal: Double = 0
        var totalP: Double = 0
        var totalC: Double = 0
        var totalF: Double = 0
        var scoreDist: [NutriScore: Int] = [:]
        var novaDist: [NOVAGroup: Int] = [:]

        for receipt in receipts {
            for item in receipt.items {
                guard let cache = nutritionCache[item.normalizedName],
                      !cache.isEmptyResult else { continue }
                let mult = 2.0 * Double(item.quantity)
                totalCal += (cache.caloriesPer100g ?? 0) * mult
                totalP += (cache.proteinPer100g ?? 0) * mult
                totalC += (cache.carbsPer100g ?? 0) * mult
                totalF += (cache.fatPer100g ?? 0) * mult
                if cache.nutriScore != .unknown {
                    scoreDist[cache.nutriScore, default: 0] += 1
                }
                if let nova = cache.nova {
                    novaDist[nova, default: 0] += 1
                }
            }
        }

        return NutritionSummary(
            avgCaloriesPerShop: totalCal / Double(receipts.count),
            totalProtein: totalP,
            totalCarbs: totalC,
            totalFat: totalF,
            nutriScoreDistribution: scoreDist,
            novaDistribution: novaDist,
            receiptCount: receipts.count
        )
    }

    static func nutriScoreTrend(
        from startDate: Date,
        to endDate: Date,
        interval: Calendar.Component,
        in context: ModelContext
    ) -> [NutriScorePoint] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        let calendar = Calendar.current
        let nutritionCache = batchNutritionLookup(for: receipts, in: context)

        var grouped: [Date: (total: Double, count: Int)] = [:]

        for receipt in receipts {
            let periodStart = calendar.dateInterval(of: interval, for: receipt.receiptDate)?.start ?? receipt.receiptDate
            for item in receipt.items {
                guard let cache = nutritionCache[item.normalizedName],
                      !cache.isEmptyResult,
                      cache.nutriScore != .unknown else { continue }
                let existing = grouped[periodStart, default: (0, 0)]
                grouped[periodStart] = (existing.total + Double(cache.nutriScore.numericValue), existing.count + 1)
            }
        }

        return grouped.map { date, data in
            NutriScorePoint(date: date, averageScore: data.total / Double(max(data.count, 1)))
        }.sorted { $0.date < $1.date }
    }

    static func categoryNutrition(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> [CategoryNutrition] {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        let nutritionCache = batchNutritionLookup(for: receipts, in: context)
        var caloriesByCategory: [AisleCategory: Double] = [:]
        var spendByCategory: [AisleCategory: Double] = [:]

        for receipt in receipts {
            for item in receipt.items {
                spendByCategory[item.category, default: 0] += item.totalPrice
                guard let cache = nutritionCache[item.normalizedName],
                      !cache.isEmptyResult else { continue }
                let cal = (cache.caloriesPer100g ?? 0) * 2.0 * Double(item.quantity)
                caloriesByCategory[item.category, default: 0] += cal
            }
        }

        let totalCal = caloriesByCategory.values.reduce(0, +)
        let totalSpend = spendByCategory.values.moneySum
        guard totalCal > 0 else { return [] }

        return caloriesByCategory.map { cat, cal in
            CategoryNutrition(
                category: cat,
                calories: cal,
                caloriePercentage: (cal / totalCal) * 100,
                spendPercentage: (spendByCategory[cat, default: 0] / max(totalSpend, 1)) * 100
            )
        }.sorted { $0.calories > $1.calories }
    }

    static func nutritionLeaderboard(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> (best: [ItemNutrition], watch: [ItemNutrition]) {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        let nutritionCache = batchNutritionLookup(for: receipts, in: context)
        var items: [String: (emoji: String, score: NutriScore, count: Int)] = [:]

        for receipt in receipts {
            for item in receipt.items {
                guard let cache = nutritionCache[item.normalizedName],
                      !cache.isEmptyResult,
                      cache.nutriScore != .unknown else { continue }
                if let existing = items[item.normalizedName] {
                    items[item.normalizedName] = (
                        existing.emoji,
                        existing.score,
                        existing.count + item.quantity
                    )
                } else {
                    items[item.normalizedName] = (item.emoji, cache.nutriScore, item.quantity)
                }
            }
        }

        // Partition into best/watch in a single pass, then sort each
        var bestItems: [ItemNutrition] = []
        var watchItems: [ItemNutrition] = []

        for (name, data) in items {
            let item = ItemNutrition(name: name, emoji: data.emoji, nutriScore: data.score, purchaseCount: data.count)
            switch data.score {
            case .a, .b: bestItems.append(item)
            case .d, .e: watchItems.append(item)
            default: break
            }
        }

        bestItems.sort { $0.purchaseCount > $1.purchaseCount }
        watchItems.sort { $0.purchaseCount > $1.purchaseCount }

        return (
            Array(bestItems.prefix(10)),
            Array(watchItems.prefix(10))
        )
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

    /// Top items by check-off frequency from grocery lists, enriched with receipt pricing.
    /// Receipt data overpowers check-off data for price/quantity.
    /// Cross-checks receipt dates against check-off dates (±1 day window).
    /// Only list check-offs count (`listName != nil`); older builds also wrote a history
    /// row per receipt line, which would double count every scanned purchase.
    static func checkOffFrequency(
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

        // Group check-offs by item name
        var itemData: [String: (emoji: String, count: Int, dates: [Date])] = [:]
        for record in records {
            var existing = itemData[record.itemName, default: (record.emoji ?? "📦", 0, [])]
            existing.count += 1
            existing.dates.append(record.purchasedAt)
            if let emoji = record.emoji { existing.emoji = emoji }
            itemData[record.itemName] = existing
        }

        // Fetch all receipts in range for cross-referencing
        let allReceipts = fetchReceipts(from: startDate, to: endDate, in: context)

        return Array(
            itemData.map { name, data in
                let sortedDates = data.dates.sorted()
                let avgDays = Self.averageDaysBetween(sortedDates)

                // Pre-compute date boundaries for O(1) matching
                let (matchedPrices, matchedQuantities, storePrices) =
                    Self.crossReferenceReceipts(allReceipts, itemName: name, checkOffDates: sortedDates)

                let avgPrice = matchedPrices.isEmpty ? nil : matchedPrices.reduce(0, +) / Double(matchedPrices.count)
                let avgQty = matchedQuantities.isEmpty ? nil : matchedQuantities.reduce(0, +) / Double(matchedQuantities.count)

                return CheckOffFrequencyItem(
                    name: name,
                    emoji: data.emoji,
                    checkOffCount: data.count,
                    averageDaysBetween: avgDays,
                    lastCheckedOff: sortedDates.last,
                    averagePrice: avgPrice,
                    averageQuantity: avgQty,
                    cheapestStore: cheapestStore(storePrices)
                )
            }
            .sorted { $0.checkOffCount > $1.checkOffCount }
            .prefix(limit)
        )
    }

    /// Detailed check-off stats for a single item, enriched with receipt data.
    /// `normalizedName` is a `PurchaseHistory.itemName` key (lowercased, trimmed).
    static func checkOffItemDetail(normalizedName: String, in context: ModelContext) -> CheckOffFrequencyItem? {
        let descriptor = FetchDescriptor<PurchaseHistory>(
            predicate: #Predicate<PurchaseHistory> { $0.itemName == normalizedName && $0.listName != nil }
        )
        guard let records = try? context.fetch(descriptor), !records.isEmpty else { return nil }

        let sortedDates = records.map(\.purchasedAt).sorted()
        let avgDays = Self.averageDaysBetween(sortedDates)

        let emoji = records.last(where: { $0.emoji != nil })?.emoji ?? "📦"

        // Scope receipt fetch to actual check-off date range ± 2 days buffer
        let calendar = Calendar.current
        guard let firstDate = sortedDates.first, let lastDate = sortedDates.last else {
            return CheckOffFrequencyItem(
                name: normalizedName, emoji: emoji, checkOffCount: records.count,
                averageDaysBetween: nil, lastCheckedOff: nil,
                averagePrice: nil, averageQuantity: nil, cheapestStore: nil
            )
        }
        let bufferStart = calendar.date(byAdding: .day, value: -2, to: firstDate) ?? firstDate
        let bufferEnd = calendar.date(byAdding: .day, value: 2, to: lastDate) ?? lastDate
        let allReceipts = fetchReceipts(from: bufferStart, to: bufferEnd, in: context)

        let (matchedPrices, matchedQuantities, storePrices) =
            Self.crossReferenceReceipts(allReceipts, itemName: normalizedName, checkOffDates: sortedDates)

        let avgPrice = matchedPrices.isEmpty ? nil : matchedPrices.reduce(0, +) / Double(matchedPrices.count)
        let avgQty = matchedQuantities.isEmpty ? nil : matchedQuantities.reduce(0, +) / Double(matchedQuantities.count)

        return CheckOffFrequencyItem(
            name: normalizedName,
            emoji: emoji,
            checkOffCount: records.count,
            averageDaysBetween: avgDays,
            lastCheckedOff: sortedDates.last,
            averagePrice: avgPrice,
            averageQuantity: avgQty,
            cheapestStore: cheapestStore(storePrices)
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

    /// Receipts dated in the half-open range `startDate..<endDate`, newest first, so
    /// adjacent periods (this month / last month) never both count a boundary receipt.
    private static func fetchReceipts(from startDate: Date, to endDate: Date, in context: ModelContext) -> [Receipt] {
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> {
                $0.receiptDate >= startDate && $0.receiptDate < endDate
            },
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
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

    /// Batch-load NutritionCache for all unique item names across receipts.
    /// Single query instead of per-item N+1 lookups.
    private static func batchNutritionLookup(
        for receipts: [Receipt],
        in context: ModelContext
    ) -> [String: NutritionCache] {
        // Collect unique item names
        var names = Set<String>()
        for receipt in receipts {
            for item in receipt.items {
                names.insert(item.normalizedName)
            }
        }
        guard !names.isEmpty else { return [:] }
        NutritionService.purgeStaleCacheIfNeeded(in: context)

        // Fetch all NutritionCache entries at once
        let descriptor = FetchDescriptor<NutritionCache>()
        guard let allCaches = try? context.fetch(descriptor) else { return [:] }

        // Build lookup dictionary filtered to only names we need
        var result: [String: NutritionCache] = [:]
        for cache in allCaches where names.contains(cache.normalizedItemName) {
            result[cache.normalizedItemName] = cache
        }
        return result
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
