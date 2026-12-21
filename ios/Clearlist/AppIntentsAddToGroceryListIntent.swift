//
//  AppIntentsAddToGroceryListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Add milk and eggs to my grocery list"
//  Simplified version of AddItemsToListIntent that targets the grocery list automatically.
//

import AppIntents
import Foundation

struct AddToGroceryListIntent: AppIntent {

    static let title: LocalizedStringResource = "Add to Grocery List"
    static let description = IntentDescription(
        "Quickly add items to your grocery list.",
        categoryName: "Lists"
    )

    @Parameter(title: "Items", description: "Item names, comma-separated (e.g. milk, eggs, bread).")
    var itemNames: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canAddItems, for: "Adding items")

        let list = try grocerySnapshot(writable: true)

        let names = try cappedItemNames(itemNames)
        guard !names.isEmpty else { throw ClearlistIntentError.noItems }

        try ClearlistLocalAPI().addItems(to: list.id, items: names.map { ImportItem(name: $0) }, recipeSource: nil)

        let countStr = names.count == 1 ? names[0] : "\(names.count) items"
        return .result(dialog: "Added \(countStr) to \(list.emoji) \(list.name).")
    }
}
