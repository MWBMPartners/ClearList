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
        guard AISettings.canAddItems else {
            throw AISettings.permissionDeniedError(for: "Adding items")
        }

        let allLists = AppGroupService.readLists()

        // Find the grocery list
        let groceryID = AppGroupService.readGroceryListID() ?? ""
        guard let list = allLists.first(where: { $0.id == groceryID })
                ?? allLists.first
        else {
            throw GroceryIntentError.noGroceryList
        }

        let names = itemNames
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        guard !names.isEmpty else {
            throw GroceryIntentError.noItems
        }

        guard let scope = list.accountScope else { throw AppGroupInboxError.accountChanged }
        try AppGroupService.enqueue(ImportQueueItem(
            listID: list.id,
            items: names.map { ImportItem(name: $0) },
            recipeSource: nil,
            addedAt: .now
        ), accountScope: scope)

        let countStr = names.count == 1 ? names[0] : "\(names.count) items"
        return .result(dialog: "Added \(countStr) to \(list.emoji) \(list.name).")
    }
}
