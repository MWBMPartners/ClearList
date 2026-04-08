//
//  AppIntentsStartShoppingIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Start shopping"
//  Opens Clearlist so the user can tap "Start Shopping" on their grocery list.
//

import AppIntents
import Combine
import Foundation

struct StartShoppingIntent: AppIntent {

    static let title: LocalizedStringResource = "Start Shopping"
    static let description = IntentDescription(
        "Open Clearlist to start shopping.",
        categoryName: "Lists"
    )

    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard findGrocerySnapshot() != nil else {
            throw GroceryIntentError.noGroceryList
        }

        return .result(dialog: "Opening Clearlist. Tap Start Shopping to begin!")
    }
}
