//
//  ServicesStorePriceComparisonService.swift
//  Clearlist
//
//  Compares item prices across stores using receipt history data.
//  Surfaces the cheapest store for each item and generates split-store
//  recommendations for optimal savings.
//

import Foundation
import SwiftData

// MARK: - Data Types

struct StorePriceEntry: Identifiable {
    let id = UUID()
    let storeName: String
    let averagePrice: Double
    let lastPrice: Double
    let lastDate: Date
    let purchaseCount: Int
    let priceRange: (min: Double, max: Double)
}

struct ItemPriceComparison: Identifiable {
    let id = UUID()
    let itemName: String
    let normalizedName: String
    let emoji: String
    let stores: [StorePriceEntry]
    let cheapestStore: String
    let mostExpensiveStore: String
    let potentialSavings: Double    // difference between most expensive and cheapest
}

struct StoreRecommendation: Identifiable {
    let id = UUID()
    let storeName: String
    let items: [RecommendedItem]
    let estimatedTotal: Double
}

struct RecommendedItem: Identifiable {
    let id = UUID()
    let itemName: String
    let emoji: String
    let price: Double
    let savingsVsAverage: Double
}

struct OverallStoreSummary: Identifiable {
    let id = UUID()
    let storeName: String
    let cheapestItemCount: Int
    let totalItemsTracked: Int
    let averageSavingsPercent: Double
}

// MARK: - Store Price Comparison Service

struct StorePriceComparisonService {

    // MARK: Item Price Comparison

    /// Returns price comparisons across stores for all items with multi-store data.
    /// Only includes items that have been purchased at 2+ different stores.
    static func allItemComparisons(
        lookbackDays: Int = 365,
        in context: ModelContext
    ) -> [ItemPriceComparison] {
        let receipts = fetchReceipts(lookbackDays: lookbackDays, in: context)
        guard !receipts.isEmpty else { return [] }

        // Build: itemName → storeName → [prices, dates]
        var itemStoreData: [String: (emoji: String, stores: [String: [(price: Double, date: Date)]])] = [:]

        for receipt in receipts {
            for item in receipt.items {
                var entry = itemStoreData[item.normalizedName, default: (item.emoji, [:])]
                entry.stores[receipt.storeName, default: []].append(
                    (price: item.unitPrice, date: receipt.receiptDate)
                )
                itemStoreData[item.normalizedName] = entry
            }
        }

        return itemStoreData.compactMap { name, data in
            // Need at least 2 stores for comparison
            guard data.stores.count >= 2 else { return nil }

            let storeEntries: [StorePriceEntry] = data.stores.map { storeName, prices in
                let sortedPrices = prices.sorted { $0.date < $1.date }
                let avg = prices.map(\.price).reduce(0, +) / Double(prices.count)
                return StorePriceEntry(
                    storeName: storeName,
                    averagePrice: avg,
                    lastPrice: sortedPrices.last?.price ?? avg,
                    lastDate: sortedPrices.last?.date ?? .now,
                    purchaseCount: prices.count,
                    priceRange: (
                        min: prices.map(\.price).min() ?? 0,
                        max: prices.map(\.price).max() ?? 0
                    )
                )
            }.sorted { $0.averagePrice < $1.averagePrice }

            let cheapest = storeEntries.first!.storeName
            let mostExpensive = storeEntries.last!.storeName
            let savings = (storeEntries.last!.averagePrice - storeEntries.first!.averagePrice)

            return ItemPriceComparison(
                itemName: name.capitalized,
                normalizedName: name,
                emoji: data.emoji,
                stores: storeEntries,
                cheapestStore: cheapest,
                mostExpensiveStore: mostExpensive,
                potentialSavings: savings
            )
        }.sorted { $0.potentialSavings > $1.potentialSavings }
    }

    // MARK: Single Item Comparison

    /// Price comparison for a specific item across all stores.
    static func comparison(
        for normalizedName: String,
        lookbackDays: Int = 365,
        in context: ModelContext
    ) -> ItemPriceComparison? {
        allItemComparisons(lookbackDays: lookbackDays, in: context)
            .first { $0.normalizedName == normalizedName }
    }

    // MARK: Store Recommendations

    /// Given a list of items, recommends which store(s) to shop at for
    /// the best total price. Returns one StoreRecommendation per store.
    static func storeRecommendations(
        for itemNames: [String],
        lookbackDays: Int = 365,
        in context: ModelContext
    ) -> [StoreRecommendation] {
        let normalized = Set(itemNames.map {
            $0.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        })

        let comparisons = allItemComparisons(lookbackDays: lookbackDays, in: context)
            .filter { normalized.contains($0.normalizedName) }

        // For each item, find the cheapest store
        var storeItems: [String: [RecommendedItem]] = [:]
        for comp in comparisons {
            guard let cheapest = comp.stores.first else { continue }
            let avgAll = comp.stores.map(\.averagePrice).reduce(0, +) / Double(comp.stores.count)
            let savings = avgAll - cheapest.averagePrice

            storeItems[cheapest.storeName, default: []].append(RecommendedItem(
                itemName: comp.itemName,
                emoji: comp.emoji,
                price: cheapest.lastPrice,
                savingsVsAverage: savings
            ))
        }

        return storeItems.map { store, items in
            StoreRecommendation(
                storeName: store,
                items: items,
                estimatedTotal: items.map(\.price).reduce(0, +)
            )
        }.sorted { $0.items.count > $1.items.count }
    }

    // MARK: Overall Store Rankings

    /// Ranks stores by how many items they're cheapest for.
    static func storeRankings(
        lookbackDays: Int = 365,
        in context: ModelContext
    ) -> [OverallStoreSummary] {
        let comparisons = allItemComparisons(lookbackDays: lookbackDays, in: context)
        guard !comparisons.isEmpty else { return [] }

        // Count how many items each store is cheapest for
        var storeCheapest: [String: Int] = [:]
        var storeTotal: [String: Int] = [:]
        var storeSavings: [String: [Double]] = [:]

        for comp in comparisons {
            for store in comp.stores {
                storeTotal[store.storeName, default: 0] += 1
            }
            if let cheapest = comp.stores.first {
                storeCheapest[cheapest.storeName, default: 0] += 1
                let avgAll = comp.stores.map(\.averagePrice).reduce(0, +) / Double(comp.stores.count)
                if avgAll > 0 {
                    let savingsPct = ((avgAll - cheapest.averagePrice) / avgAll) * 100
                    storeSavings[cheapest.storeName, default: []].append(savingsPct)
                }
            }
        }

        return storeCheapest.map { store, cheapestCount in
            let savings = storeSavings[store] ?? []
            let avgSavings = savings.isEmpty ? 0 : savings.reduce(0, +) / Double(savings.count)
            return OverallStoreSummary(
                storeName: store,
                cheapestItemCount: cheapestCount,
                totalItemsTracked: storeTotal[store] ?? 0,
                averageSavingsPercent: avgSavings
            )
        }.sorted { $0.cheapestItemCount > $1.cheapestItemCount }
    }

    // MARK: - Private

    private static func fetchReceipts(lookbackDays: Int, in context: ModelContext) -> [Receipt] {
        let start = Calendar.current.date(byAdding: .day, value: -lookbackDays, to: .now) ?? .distantPast
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate >= start },
            sortBy: [SortDescriptor(\Receipt.receiptDate, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
    }
}
