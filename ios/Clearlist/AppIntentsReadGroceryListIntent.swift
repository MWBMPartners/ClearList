//
//  AppIntentsReadGroceryListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "What's on my grocery list?"
//  Reads unchecked items from the grocery list via App Group snapshot data.
//

import AppIntents
import Foundation

struct ReadGroceryListIntent: AppIntent {

    static let title: LocalizedStringResource = "Read Grocery List"
    static let description = IntentDescription(
        "Read the unchecked items on your grocery list.",
        categoryName: "Lists"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadLists, for: "Reading lists")

        let snapshot = try grocerySnapshot()

        let unchecked = snapshot.items.filter { !$0.isChecked }

        if unchecked.isEmpty {
            return .result(dialog: "Your grocery list is empty. Nothing left to get!")
        }

        return .result(dialog: "You have \(spokenItems(unchecked.count)): \(spokenList(unchecked.map(\.name))).")
    }
}
