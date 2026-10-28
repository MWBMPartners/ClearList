//
//  AppIntentsGrocerySpendingIntent.swift
//  Clearlist
//
//  Siri Shortcut: "How much did I spend on groceries this month?"
//  Reads pre-computed spending data from App Group.
//

import AppIntents
import Foundation

struct GrocerySpendingIntent: AppIntent {

    static let title: LocalizedStringResource = "Grocery Spending"
    static let description = IntentDescription(
        "Check your grocery spending for this month.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadSpending, for: "Reading spending data")

        guard let summary = AppGroupService.readSpendingSummary() else {
            return .result(dialog: "No spending data available yet. Open Clearlist and scan some receipts first.")
        }

        let amount = summary.thisMonthTotal.asCurrency
        let trips = summary.thisMonthTripCount
        let tripsText = trips == 1 ? "1 shopping trip" : "\(trips) shopping trips"

        return .result(dialog: "You've spent \(amount) on groceries this month across \(tripsText).")
    }
}
