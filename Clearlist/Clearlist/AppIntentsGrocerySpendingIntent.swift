//
//  AppIntentsGrocerySpendingIntent.swift
//  Clearlist
//
//  Siri Shortcut: "How much did I spend on groceries this month?"
//  Reads pre-computed spending data from App Group.
//

import AppIntents
import Combine
import Foundation

struct GrocerySpendingIntent: AppIntent {

    static let title: LocalizedStringResource = "Grocery Spending"
    static let description = IntentDescription(
        "Check your grocery spending for this month.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canReadSpending else {
            throw AISettings.permissionDeniedError(for: "Reading spending data")
        }

        guard let summary = AppGroupService.readSpendingSummary() else {
            return .result(dialog: "No spending data available yet. Open Clearlist and scan some receipts first.")
        }

        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = summary.currency

        let amount = formatter.string(from: NSNumber(value: summary.thisMonthTotal)) ?? "£0"
        let trips = summary.thisMonthTripCount
        let tripsText = trips == 1 ? "1 shopping trip" : "\(trips) shopping trips"

        return .result(dialog: "You've spent \(amount) on groceries this month across \(tripsText).")
    }
}
