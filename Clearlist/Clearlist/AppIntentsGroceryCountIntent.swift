//
//  AppIntentsGroceryCountIntent.swift
//  Clearlist
//
//  Siri Shortcut: "How many items are on my grocery list?"
//

import AppIntents
import Combine
import Foundation

struct GroceryCountIntent: AppIntent {

    static let title: LocalizedStringResource = "Grocery List Count"
    static let description = IntentDescription(
        "Check how many items remain on your grocery list.",
        categoryName: "Lists"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canReadLists else {
            throw AISettings.permissionDeniedError(for: "Reading lists")
        }

        guard let snapshot = findGrocerySnapshot() else {
            throw GroceryIntentError.noGroceryList
        }

        let unchecked = snapshot.items.filter { !$0.isChecked }.count
        let total = snapshot.items.count

        if unchecked == 0 && total > 0 {
            return .result(dialog: "All \(total) items are checked off. You're all done!")
        } else if total == 0 {
            return .result(dialog: "Your grocery list is empty.")
        }

        return .result(dialog: "You have \(unchecked) items left on your grocery list.")
    }
}
