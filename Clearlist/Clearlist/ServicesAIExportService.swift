//
//  ServicesAIExportService.swift
//  Clearlist
//
//  Generates a structured JSON blob (AIExportBlob) with all user data
//  for AI intents to read. Called from ContentView on each foreground.
//  Respects individual AI sub-toggles.
//

import Foundation
import SwiftData

struct AIExportService {

    /// Generate and write the full AI export blob to App Group.
    /// Called from ContentView on every foreground if AI is enabled.
    static func syncAIExport(in context: ModelContext, accountScope: String? = nil) {
        guard AISettings.isEnabled else {
            // Clear stale export data if user disabled AI
            AppGroupService.writeAIExport(Data(), accountScope: accountScope)
            return
        }

        let blob = generateExportBlob(in: context)
        guard let data = try? JSONEncoder().encode(blob) else { return }
        AppGroupService.writeAIExport(data, accountScope: accountScope)
    }

    // MARK: - Private

    private static func generateExportBlob(in context: ModelContext) -> AIExportBlob {
        let calendar = Calendar.current
        let now = Date.now
        let monthStart = calendar.dateInterval(of: .month, for: now)?.start ?? now
        let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: monthStart) ?? now
        let weekStart = calendar.dateInterval(of: .weekOfYear, for: now)?.start ?? now
        let threeMonthsAgo = calendar.date(byAdding: .month, value: -3, to: now) ?? now

        // Lists
        var exportLists: [AIExportList]?
        if AISettings.canReadLists {
            let allLists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            exportLists = allLists.filter { $0.isVisibleToCurrentAccount && !$0.isArchived && !$0.isTemplate }.map { list in
                AIExportList(
                    id: list.id.uuidString,
                    name: list.name,
                    emoji: list.emoji,
                    type: list.listType.rawValue,
                    totalItems: list.totalCount,
                    checkedItems: list.checkedCount,
                    items: list.items.map { item in
                        AIExportItem(
                            name: item.name,
                            emoji: item.emoji,
                            quantity: item.quantity,
                            unit: item.unit,
                            isChecked: item.isChecked,
                            category: item.category.rawValue
                        )
                    }
                )
            }
        }

        // Spending
        var exportSpending: AIExportSpending?
        if AISettings.canReadSpending {
            let thisMonth = AnalyticsService.totalSpend(from: monthStart, to: now, in: context)
            let lastMonth = AnalyticsService.totalSpend(from: lastMonthStart, to: monthStart, in: context)
            let thisWeek = AnalyticsService.totalSpend(from: weekStart, to: now, in: context)
            let trips = AnalyticsService.tripCount(from: monthStart, to: now, in: context)

            let categories = AnalyticsService.categoryBreakdown(from: threeMonthsAgo, to: now, in: context)
            let stores = AnalyticsService.storeComparison(from: threeMonthsAgo, to: now, in: context)

            exportSpending = AIExportSpending(
                thisMonthTotal: thisMonth,
                lastMonthTotal: lastMonth,
                thisWeekTotal: thisWeek,
                tripCount: trips,
                currency: "GBP",
                categoryBreakdown: categories.map {
                    AIExportCategorySpend(category: $0.category.displayName, amount: $0.amount, percentage: $0.percentage)
                },
                storeBreakdown: stores.map {
                    AIExportStoreSpend(store: $0.store, totalSpend: $0.totalSpend,
                                       tripCount: $0.tripCount, averageSpend: $0.averageSpend)
                }
            )
        }

        // Nutrition
        var exportNutrition: AIExportNutrition?
        if AISettings.canReadSpending,
           let nutri = AnalyticsService.nutritionSummary(from: threeMonthsAgo, to: now, in: context) {
            exportNutrition = AIExportNutrition(
                avgCaloriesPerShop: nutri.avgCaloriesPerShop,
                totalProtein: nutri.totalProtein,
                totalCarbs: nutri.totalCarbs,
                totalFat: nutri.totalFat,
                nutriScoreDistribution: Dictionary(uniqueKeysWithValues:
                    nutri.nutriScoreDistribution.map { ($0.key.rawValue, $0.value) }
                ),
                receiptCount: nutri.receiptCount
            )
        }

        // Recent purchases (last 20 receipts)
        var exportPurchases: [AIExportPurchase]?
        if AISettings.canReadSpending {
            let recentReceipts = (try? context.fetch(
                FetchDescriptor<Receipt>(
                    sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
                )
            )) ?? []
            exportPurchases = recentReceipts.prefix(20).map { r in
                AIExportPurchase(
                    date: r.receiptDate,
                    store: r.storeName,
                    total: r.total,
                    itemCount: r.items.count
                )
            }
        }

        // Top item price histories (top 20 items)
        var priceHistories: [String: [AIExportPricePoint]]?
        if AISettings.canReadSpending {
            var histories: [String: [AIExportPricePoint]] = [:]
            let topItems = AnalyticsService.topItems(limit: 20, from: threeMonthsAgo, to: now, in: context)
            for topItem in topItems {
                let history = AnalyticsService.itemPriceHistory(
                    normalizedName: topItem.name,
                    from: threeMonthsAgo, to: now, in: context
                )
                histories[topItem.name.lowercased()] = history.map {
                    AIExportPricePoint(date: $0.date, price: $0.price)
                }
            }
            priceHistories = histories
        }

        return AIExportBlob(
            lists: exportLists,
            spending: exportSpending,
            nutrition: exportNutrition,
            recentPurchases: exportPurchases,
            itemPriceHistories: priceHistories,
            exportedAt: now
        )
    }
}
