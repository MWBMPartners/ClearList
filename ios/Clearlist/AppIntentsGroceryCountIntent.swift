//
//  AppIntentsGroceryCountIntent.swift
//  Clearlist
//
//  Siri Shortcut: "How many items are on my grocery list?"
//

import AppIntents
import Foundation

struct GroceryCountIntent: AppIntent {

    static let title: LocalizedStringResource = "Grocery List Count"
    static let description = IntentDescription(
        "Check how many items remain on your grocery list.",
        categoryName: "Lists"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadLists, for: "Reading lists")

        let snapshot = try grocerySnapshot()

        let unchecked = snapshot.items.filter { !$0.isChecked }.count
        let total = snapshot.items.count

        if unchecked == 0 && total > 0 {
            // "All 1 item are" doesn't agree, so one item says it its own way.
            let done = total == 1 ? "Your 1 item is checked off." : "All \(total) items are checked off."
            return .result(dialog: "\(done) You're all done!")
        } else if total == 0 {
            return .result(dialog: "Your grocery list is empty.")
        }

        return .result(dialog: "You have \(spokenItems(unchecked)) left on your grocery list.")
    }
}
