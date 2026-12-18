//
//  AppIntentsGetNutritionProfileIntent.swift
//  Clearlist
//
//  Siri Shortcut: "My nutrition profile in ClearList"
//  Returns nutrition summary from scanned receipts.
//

import AppIntents
import Foundation

struct GetNutritionProfileIntent: AppIntent {

    static let title: LocalizedStringResource = "Get Nutrition Profile"
    static let description = IntentDescription(
        "Get your nutrition summary from scanned receipts.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadSpending, for: "Reading nutrition data")

        guard let profile = aiExportBlob()?.nutrition else {
            return .result(dialog: "No nutrition data available. Scan receipts in ClearList so it can analyse your purchases.")
        }

        // The export is external JSON to this intent: a huge or non-finite value must not trap.
        let cal = spokenInt(profile.avgCaloriesPerShop)
        let p = spokenInt(profile.totalProtein)
        let c = spokenInt(profile.totalCarbs)
        let f = spokenInt(profile.totalFat)

        let receipts = String(AttributedString(localized: "^[\(profile.receiptCount) receipt](inflect: true)").characters)
        return .result(dialog: "On average, \(cal) calories per shop. In total, \(p)g protein, \(c)g carbs and \(f)g fat across \(receipts).")
    }
}
