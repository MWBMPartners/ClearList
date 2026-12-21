//
//  AppIntentsAddItemsToListIntent.swift
//  Clearlist
//
//  Siri Shortcut / Spotlight intent: "Add items to a ClearList list."
//  Uses the App Group queue so no SwiftData access is needed in the intent process.
//  Items are processed into SwiftData the next time the main app is foregrounded.
//

import AppIntents
import Foundation

// MARK: - Add Items Intent

struct AddItemsToListIntent: AppIntent {

    static let title: LocalizedStringResource = "Add Items to List"
    static let description = IntentDescription(
        "Add one or more grocery or to-do items to a list in ClearList.",
        categoryName: "Lists"
    )

    /// The exact (or partial) list name — matched case-insensitively against the
    /// list snapshots cached in the shared App Group UserDefaults.
    @Parameter(title: "List Name", description: "Name of the list to add items to.")
    var listName: String

    /// Comma-separated item names, e.g. "milk, eggs, bread".
    @Parameter(title: "Items", description: "Comma-separated item names.")
    var itemNames: String

    /// Optional: the recipe these ingredients come from.
    /// Displayed as a "From: RecipeName" tag on each item row in Clearlist.
    @Parameter(title: "Recipe", description: "Recipe name shown as attribution on each item (optional).")
    var recipeSource: String?

    // MARK: Perform

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canAddItems, for: "Adding items")

        // 1. Find the target list among those the user can change.
        let list = try listSnapshot(named: listName, writable: true)

        // 2. Parse item names.
        let names = try cappedItemNames(itemNames)
        guard !names.isEmpty else { throw ClearlistIntentError.noItems }

        // 3. Write to the import queue — a running app applies it at once, otherwise on next foreground.
        let recipe = recipeSource.flatMap { $0.isEmpty ? nil : $0 }
        try ClearlistLocalAPI().addItems(to: list.id, items: names.map { ImportItem(name: $0) }, recipeSource: recipe)

        // 4. Confirm to the user.
        let countStr = names.count == 1 ? "1 item" : "\(names.count) items"
        let suffix = recipe.map { " from \($0)" } ?? ""
        return .result(dialog: "Added \(countStr)\(suffix) to \(list.emoji) \(list.name). Open ClearList to see them.")
    }
}
