//
//  AppIntentsGetNutritionProfileIntent.swift
//  Clearlist
//
//  Siri Shortcut: "My nutrition profile in Clearlist"
//  Returns nutrition summary from scanned receipts.
//

import AppIntents
import Combine
import Foundation

struct GetNutritionProfileIntent: AppIntent {

    static let title: LocalizedStringResource = "Get Nutrition Profile"
    static let description = IntentDescription(
        "Get your nutrition summary from scanned receipts.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canReadSpending else {
            throw AISettings.permissionDeniedError(for: "Reading nutrition data")
        }

        let api = ClearlistLocalAPI()
        guard let profile = api.nutritionProfile() else {
            return .result(dialog: "No nutrition data available. Scan receipts in Clearlist so it can analyse your purchases.")
        }

        let cal = Int(profile.avgCaloriesPerShop)
        let p = Int(profile.totalProtein)
        let c = Int(profile.totalCarbs)
        let f = Int(profile.totalFat)

        return .result(dialog: "Avg \(cal) cal/shop. Total macros: \(p)g protein, \(c)g carbs, \(f)g fat across \(profile.receiptCount) receipts.")
    }
}
