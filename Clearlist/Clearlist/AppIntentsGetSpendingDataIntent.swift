//
//  AppIntentsGetSpendingDataIntent.swift
//  Clearlist
//
//  Siri Shortcut: "My spending summary in Clearlist"
//  Returns detailed spending data with category breakdown.
//

import AppIntents
import Combine
import Foundation

struct GetSpendingDataIntent: AppIntent {

    static let title: LocalizedStringResource = "Get Spending Data"
    static let description = IntentDescription(
        "Get detailed grocery spending data.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canReadSpending else {
            throw AISettings.permissionDeniedError(for: "Reading spending data")
        }

        let api = ClearlistLocalAPI()
        guard let data = api.spendingData() else {
            return .result(dialog: "No spending data available. Scan some receipts in Clearlist first.")
        }

        let fmt = NumberFormatter()
        fmt.numberStyle = .currency
        fmt.currencyCode = data.currency

        let thisMonth = fmt.string(from: NSNumber(value: data.thisMonthTotal)) ?? "0"
        let lastMonth = fmt.string(from: NSNumber(value: data.lastMonthTotal)) ?? "0"
        let trips = data.thisMonthTripCount

        var msg = "This month: \(thisMonth) across \(trips) trip\(trips == 1 ? "" : "s"). Last month: \(lastMonth)."

        if let cats = data.categoryBreakdown?.prefix(3), !cats.isEmpty {
            let topCats = cats.map { "\($0.category) (\(Int($0.percentage))%)" }.joined(separator: ", ")
            msg += " Top categories: \(topCats)."
        }

        return .result(dialog: IntentDialog(stringLiteral: msg))
    }
}
