//
//  AppIntentsGetSpendingDataIntent.swift
//  Clearlist
//
//  Siri Shortcut: "My spending summary in ClearList"
//  Returns detailed spending data with category breakdown.
//

import AppIntents
import Foundation

struct GetSpendingDataIntent: AppIntent {

    static let title: LocalizedStringResource = "Get Spending Data"
    static let description = IntentDescription(
        "Get detailed grocery spending data.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadSpending, for: "Reading spending data")

        guard let summary = AppGroupService.readSpendingSummary() else {
            return .result(dialog: "No spending data available. Scan some receipts in ClearList first.")
        }

        let shops = String(AttributedString(localized: "^[\(summary.thisMonthTripCount) shop](inflect: true)").characters)
        var msg = "This month: \(summary.thisMonthTotal.asCurrency) across \(shops). Last month: \(summary.lastMonthTotal.asCurrency)."

        if let cats = aiExportBlob()?.spending?.categoryBreakdown?.prefix(3), !cats.isEmpty {
            let topCats = cats.map { "\($0.category) (\(spokenInt($0.percentage))%)" }.joined(separator: ", ")
            msg += " Top categories: \(topCats)."
        }

        return .result(dialog: IntentDialog(stringLiteral: msg))
    }
}
