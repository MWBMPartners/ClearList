//
//  ServicesInflationTrackerService.swift
//  Clearlist
//
//  Inflation tracking and receipt insights — analyzes price changes over time
//  at item, category, and basket level. Builds on existing AnalyticsService
//  receipt data.
//

import Foundation
import SwiftData

// MARK: - Data Types

struct BasketInflation: Identifiable {
    let id = UUID()
    let periodLabel: String
    let startDate: Date
    let endDate: Date
    let basketCost: Double
    let previousBasketCost: Double
    let changePercent: Double
    let itemCount: Int
}

struct CategoryInflation: Identifiable {
    let id = UUID()
    let category: AisleCategory
    let currentAvg: Double
    let previousAvg: Double
    let changePercent: Double
    let itemCount: Int
}

struct ItemInflationDetail: Identifiable {
    let id = UUID()
    let itemName: String
    let emoji: String
    let currentPrice: Double
    let previousPrice: Double
    let changePercent: Double
    let priceHistory: [PricePoint]
    let purchaseCount: Int
}

struct PricePoint: Identifiable {
    let id = UUID()
    let date: Date
    let price: Double
    let storeName: String
}

struct InflationSummary {
    let overallChangePercent: Double
    let basketInflation: [BasketInflation]
    let categoryInflation: [CategoryInflation]
    let biggestIncreases: [ItemInflationDetail]
    let biggestDecreases: [ItemInflationDetail]
    let stableItems: Int
    let totalItemsTracked: Int
    let periodLabel: String
}

// MARK: - Inflation Tracker Service

struct InflationTrackerService {

    // MARK: Full Summary

    /// Computes a comprehensive inflation summary comparing the recent period
    /// against the previous equivalent period.
    static func summary(
        months: Int = 3,
        in context: ModelContext
    ) -> InflationSummary? {
        let calendar = Calendar.current
        let now = Date.now
        guard let recentStart = calendar.date(byAdding: .month, value: -months, to: now),
              let previousStart = calendar.date(byAdding: .month, value: -months * 2, to: now)
        else { return nil }

        let recentReceipts = fetchReceipts(from: recentStart, to: now, in: context)
        let previousReceipts = fetchReceipts(from: previousStart, to: recentStart, in: context)

        guard !recentReceipts.isEmpty, !previousReceipts.isEmpty else { return nil }

        // Item-level price data
        let recentPrices = buildPriceMap(from: recentReceipts)
        let previousPrices = buildPriceMap(from: previousReceipts)

        // Find items that appear in both periods
        let commonItems = Set(recentPrices.keys).intersection(Set(previousPrices.keys))
        guard !commonItems.isEmpty else { return nil }

        // Item inflation details
        var increases: [ItemInflationDetail] = []
        var decreases: [ItemInflationDetail] = []
        var stableCount = 0

        for name in commonItems {
            guard let recent = recentPrices[name], let previous = previousPrices[name] else { continue }
            let recentAvg = recent.prices.reduce(0, +) / Double(recent.prices.count)
            let previousAvg = previous.prices.reduce(0, +) / Double(previous.prices.count)
            guard previousAvg > 0 else { continue }

            let changePct = ((recentAvg - previousAvg) / previousAvg) * 100

            let history = recent.history + previous.history
            let detail = ItemInflationDetail(
                itemName: name.capitalized,
                emoji: recent.emoji,
                currentPrice: recentAvg,
                previousPrice: previousAvg,
                changePercent: changePct,
                priceHistory: history.sorted { $0.date < $1.date },
                purchaseCount: recent.prices.count + previous.prices.count
            )

            if changePct >= 5 {
                increases.append(detail)
            } else if changePct <= -5 {
                decreases.append(detail)
            } else {
                stableCount += 1
            }
        }

        // Overall basket inflation
        let recentBasket = commonItems.compactMap { name -> Double? in
            guard let r = recentPrices[name] else { return nil }
            return r.prices.reduce(0, +) / Double(r.prices.count)
        }.reduce(0, +)

        let previousBasket = commonItems.compactMap { name -> Double? in
            guard let p = previousPrices[name] else { return nil }
            return p.prices.reduce(0, +) / Double(p.prices.count)
        }.reduce(0, +)

        let overallChange = previousBasket > 0
            ? ((recentBasket - previousBasket) / previousBasket) * 100 : 0

        // Monthly basket inflation
        let basketInflation = monthlyBasketInflation(
            commonItems: commonItems,
            months: months,
            in: context
        )

        // Category inflation
        let categoryInflation = categoryLevelInflation(
            recentReceipts: recentReceipts,
            previousReceipts: previousReceipts
        )

        let periodLabel = months == 1 ? "month" : "\(months) months"

        return InflationSummary(
            overallChangePercent: overallChange,
            basketInflation: basketInflation,
            categoryInflation: categoryInflation.sorted { abs($0.changePercent) > abs($1.changePercent) },
            biggestIncreases: increases.sorted { $0.changePercent > $1.changePercent }.prefix(10).map { $0 },
            biggestDecreases: decreases.sorted { $0.changePercent < $1.changePercent }.prefix(10).map { $0 },
            stableItems: stableCount,
            totalItemsTracked: commonItems.count,
            periodLabel: periodLabel
        )
    }

    // MARK: Monthly Basket Inflation

    private static func monthlyBasketInflation(
        commonItems: Set<String>,
        months: Int,
        in context: ModelContext
    ) -> [BasketInflation] {
        let calendar = Calendar.current
        var results: [BasketInflation] = []

        for i in 0..<months {
            guard let monthEnd = calendar.date(byAdding: .month, value: -i, to: .now),
                  let monthStart = calendar.date(byAdding: .month, value: -1, to: monthEnd),
                  let prevMonthStart = calendar.date(byAdding: .month, value: -1, to: monthStart)
            else { continue }

            let currentReceipts = fetchReceipts(from: monthStart, to: monthEnd, in: context)
            let previousReceipts = fetchReceipts(from: prevMonthStart, to: monthStart, in: context)

            let currentPrices = buildPriceMap(from: currentReceipts)
            let previousPrices = buildPriceMap(from: previousReceipts)

            let overlap = Set(currentPrices.keys).intersection(commonItems)
            guard !overlap.isEmpty else { continue }

            let currentTotal = overlap.compactMap { name -> Double? in
                guard let p = currentPrices[name] else { return nil }
                return p.prices.reduce(0, +) / Double(p.prices.count)
            }.reduce(0, +)

            let previousTotal = overlap.compactMap { name -> Double? in
                guard let p = previousPrices[name] else { return nil }
                return p.prices.reduce(0, +) / Double(p.prices.count)
            }.reduce(0, +)

            let change = previousTotal > 0 ? ((currentTotal - previousTotal) / previousTotal) * 100 : 0

            let formatter = DateFormatter()
            formatter.dateFormat = "MMM yyyy"

            results.append(BasketInflation(
                periodLabel: formatter.string(from: monthStart),
                startDate: monthStart,
                endDate: monthEnd,
                basketCost: currentTotal,
                previousBasketCost: previousTotal,
                changePercent: change,
                itemCount: overlap.count
            ))
        }

        return results.reversed()
    }

    // MARK: Category-Level Inflation

    private static func categoryLevelInflation(
        recentReceipts: [Receipt],
        previousReceipts: [Receipt]
    ) -> [CategoryInflation] {
        let recentByCategory = buildCategoryPriceMap(from: recentReceipts)
        let previousByCategory = buildCategoryPriceMap(from: previousReceipts)

        let commonCategories = Set(recentByCategory.keys).intersection(Set(previousByCategory.keys))

        return commonCategories.compactMap { cat in
            guard let recent = recentByCategory[cat],
                  let previous = previousByCategory[cat],
                  previous.avg > 0 else { return nil }

            let changePct = ((recent.avg - previous.avg) / previous.avg) * 100
            return CategoryInflation(
                category: cat,
                currentAvg: recent.avg,
                previousAvg: previous.avg,
                changePercent: changePct,
                itemCount: recent.count
            )
        }
    }

    // MARK: - Private Helpers

    private struct ItemPriceData {
        let emoji: String
        var prices: [Double]
        var history: [PricePoint]
    }

    private static func buildPriceMap(from receipts: [Receipt]) -> [String: ItemPriceData] {
        var map: [String: ItemPriceData] = [:]
        for receipt in receipts {
            for item in receipt.items {
                var entry = map[item.normalizedName, default: ItemPriceData(emoji: item.emoji, prices: [], history: [])]
                entry.prices.append(item.unitPrice)
                entry.history.append(PricePoint(
                    date: receipt.receiptDate,
                    price: item.unitPrice,
                    storeName: receipt.storeName
                ))
                map[item.normalizedName] = entry
            }
        }
        return map
    }

    private static func buildCategoryPriceMap(from receipts: [Receipt]) -> [AisleCategory: (avg: Double, count: Int)] {
        var categoryTotals: [AisleCategory: (total: Double, count: Int)] = [:]
        for receipt in receipts {
            for item in receipt.items {
                let existing = categoryTotals[item.category, default: (0, 0)]
                categoryTotals[item.category] = (existing.total + item.unitPrice, existing.count + 1)
            }
        }
        return categoryTotals.mapValues { ($0.total / Double(max($0.count, 1)), $0.count) }
    }

    private static func fetchReceipts(from start: Date, to end: Date, in context: ModelContext) -> [Receipt] {
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate >= start && $0.receiptDate <= end },
            sortBy: [SortDescriptor(\Receipt.receiptDate, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
    }
}
