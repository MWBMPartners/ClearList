//
//  AppIntentsGetItemPriceHistoryIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Price history in Clearlist"
//  Returns the price history for a specific grocery item.
//

import AppIntents
import Combine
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
        guard AISettings.canReadSpending else {
            throw AISettings.permissionDeniedError(for: "Reading spending data")
        }

        let api = ClearlistLocalAPI()
        let history = api.itemPriceHistory(itemName: itemName)

        if history.isEmpty {
            return .result(dialog: "No price history found for \"\(itemName)\". Scan receipts in Clearlist to track prices.")
        }

        let fmt = NumberFormatter()
        fmt.numberStyle = .currency
        fmt.currencyCode = "GBP"

        let prices = history.map(\.price)
        let avg = fmt.string(from: NSNumber(value: prices.reduce(0, +) / Double(prices.count))) ?? "?"
        let min = fmt.string(from: NSNumber(value: prices.min() ?? 0)) ?? "?"
        let max = fmt.string(from: NSNumber(value: prices.max() ?? 0)) ?? "?"

        return .result(dialog: "\(itemName): avg \(avg), range \(min)–\(max) over \(history.count) purchases.")
    }
}
