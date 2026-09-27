//
//  AppIntentsGetItemPriceHistoryIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Price history in Clearlist"
//  Returns the price history for a specific grocery item.
//

import AppIntents
import Foundation

struct GetItemPriceHistoryIntent: AppIntent {

    static let title: LocalizedStringResource = "Get Item Price History"
    static let description = IntentDescription(
        "Check the price history for a specific grocery item.",
        categoryName: "Analytics"
    )

    @Parameter(title: "Item Name")
    var itemName: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadSpending, for: "Reading spending data")

        let prices = aiExportBlob()?.itemPriceHistories?[itemName.lowercased()]?.map(\.price) ?? []
        guard let min = prices.min(), let max = prices.max() else {
            return .result(dialog: "No price history found for \"\(itemName)\". Scan receipts in Clearlist to track prices.")
        }

        let avg = prices.reduce(0, +) / Double(prices.count)
        return .result(dialog: "\(itemName): avg \(avg.asCurrency), range \(min.asCurrency)–\(max.asCurrency) over \(prices.count) purchases.")
    }
}
