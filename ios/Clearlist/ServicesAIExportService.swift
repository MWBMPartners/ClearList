//
//  ServicesAIExportService.swift
//  Clearlist
//
//  Builds the spending summary (Siri) and the structured AI export blob
//  (AIExportBlob) that AI intents read from the App Group. Respects the
//  individual AI sub-toggles. The receipt-derived parts are the expensive
//  ones, so ContentView recomputes them only when receipts change.
//

import Foundation
import SwiftData

enum AIExportService {

    /// The AI export's receipt-derived sections, kept between exports.
    struct ReceiptSections {
        let spending: AIExportSpending
        let nutrition: AIExportNutrition?
        let recentPurchases: [AIExportPurchase]
        let itemPriceHistories: [String: [AIExportPricePoint]]
    }

    /// Siri's spending summary, plus the AI sections when AI may read spending, from
    /// one receipt fetch (and the 20 latest receipts and their nutrition rows for AI).
    static func receiptData(in context: ModelContext, includingAI: Bool = AISettings.canReadSpending,
                            now: Date = .now) -> (summary: SpendingSummary, sections: ReceiptSections?) {
        let calendar = Calendar.current
        let monthStart = calendar.dateInterval(of: .month, for: now)?.start ?? now
        let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: monthStart) ?? monthStart
        let weekStart = calendar.dateInterval(of: .weekOfYear, for: now)?.start ?? now
        let threeMonthsAgo = calendar.date(byAdding: .month, value: -3, to: now) ?? now
        let earliest = min(lastMonthStart, weekStart, includingAI ? threeMonthsAgo : .distantFuture)
        let receipts = AnalyticsService.fetchReceipts(from: earliest, to: now, in: context)
        func total(from start: Date, to end: Date) -> Double {
            AnalyticsService.totalSpend(AnalyticsService.receipts(receipts, from: start, to: end))
        }
        let summary = SpendingSummary(
            thisMonthTotal: total(from: monthStart, to: now),
            lastMonthTotal: total(from: lastMonthStart, to: monthStart),
            thisWeekTotal: total(from: weekStart, to: now),
            thisMonthTripCount: AnalyticsService.receipts(receipts, from: monthStart, to: now).count,
            currency: CurrencyFormat.currencyCode,
            syncedAt: now
        )
        guard includingAI else { return (summary, nil) }

        let quarter = AnalyticsService.receipts(receipts, from: threeMonthsAgo, to: now)
        let nutrition = AnalyticsService.nutritionReport(quarter, in: context).map { report in
            AIExportNutrition(
                avgCaloriesPerShop: report.summary.avgCaloriesPerShop,
                totalProtein: report.summary.totalProtein,
                totalCarbs: report.summary.totalCarbs,
                totalFat: report.summary.totalFat,
                nutriScoreDistribution: Dictionary(uniqueKeysWithValues:
                    report.summary.nutriScoreDistribution.map { ($0.key.rawValue, $0.value) }
                ),
                receiptCount: report.summary.receiptCount
            )
        }
        var recent = FetchDescriptor<Receipt>(sortBy: [SortDescriptor(\.receiptDate, order: .reverse)])
        recent.fetchLimit = 20

        let sections = ReceiptSections(
            spending: AIExportSpending(
                thisMonthTotal: summary.thisMonthTotal,
                lastMonthTotal: summary.lastMonthTotal,
                thisWeekTotal: summary.thisWeekTotal,
                tripCount: summary.thisMonthTripCount,
                currency: summary.currency,
                categoryBreakdown: AnalyticsService.categoryBreakdown(quarter).map {
                    AIExportCategorySpend(category: $0.category.displayName, amount: $0.amount, percentage: $0.percentage)
                },
                storeBreakdown: AnalyticsService.storeComparison(quarter).map {
                    AIExportStoreSpend(store: $0.store, totalSpend: $0.totalSpend,
                                       tripCount: $0.tripCount, averageSpend: $0.averageSpend)
                }
            ),
            nutrition: nutrition,
            recentPurchases: ((try? context.fetch(recent)) ?? []).map {
                AIExportPurchase(date: $0.receiptDate, store: $0.storeName, total: $0.total, itemCount: $0.items.count)
            },
            itemPriceHistories: topItemPriceHistories(quarter)
        )
        return (summary, sections)
    }

    /// Price history of the 20 most-bought items, keyed by lowercased name, oldest
    /// first, gathered in one pass over `receipts`.
    static func topItemPriceHistories(_ receipts: [Receipt]) -> [String: [AIExportPricePoint]] {
        let top = AnalyticsService.topItems(receipts, limit: 20)
        var points: [String: [AIExportPricePoint]] = Dictionary(uniqueKeysWithValues: top.map { ($0.name, []) })
        for receipt in receipts {
            for item in receipt.items where points[item.normalizedName] != nil {
                points[item.normalizedName]?.append(AIExportPricePoint(date: receipt.receiptDate, price: item.unitPrice))
            }
        }
        return Dictionary(top.map { ($0.name.lowercased(), (points[$0.name] ?? []).sorted { $0.date < $1.date }) },
                          uniquingKeysWith: { _, last in last })
    }

    /// Nil unless AI may read lists.
    static func exportLists(_ lists: [ClearList]) -> [AIExportList]? {
        guard AISettings.canReadLists else { return nil }
        return exported(lists)
    }

    /// What AI reads of `lists`. Crossed-out items are left out, as from every
    /// other companion (decision D3).
    static func exported(_ lists: [ClearList]) -> [AIExportList] {
        lists.map { list in
            AIExportList(
                id: list.id.uuidString,
                name: list.name,
                emoji: list.emoji,
                type: list.listType.rawValue,
                totalItems: list.countedCount,
                checkedItems: list.checkedCount,
                items: list.items.filter { !$0.isCrossedOut }.map { item in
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

    /// Writes the blob for AI intents, or clears it when AI is off.
    static func write(lists: [AIExportList]?, sections: ReceiptSections?, accountScope: String) {
        guard AISettings.isEnabled else {
            AppGroupService.writeAIExport(Data(), accountScope: accountScope)
            return
        }
        let blob = AIExportBlob(
            lists: lists,
            spending: sections?.spending,
            nutrition: sections?.nutrition,
            recentPurchases: sections?.recentPurchases,
            itemPriceHistories: sections?.itemPriceHistories,
            exportedAt: .now
        )
        guard let data = try? JSONEncoder().encode(blob) else { return }
        AppGroupService.writeAIExport(data, accountScope: accountScope)
    }
}
