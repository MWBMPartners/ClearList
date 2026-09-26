//
//  AppIntentsAddItemsToListIntent.swift
//  Clearlist
//
//  Siri Shortcut / Spotlight intent: "Add items to a Clearlist list."
//  Uses the App Group queue so no SwiftData access is needed in the intent process.
//  Items are processed into SwiftData the next time the main app is foregrounded.
//

import AppIntents
import Foundation

// MARK: - Add Items Intent

struct AddItemsToListIntent: AppIntent {

    static let title: LocalizedStringResource = "Add Items to List"
    static let description = IntentDescription(
        "Add one or more grocery or to-do items to a list in Clearlist.",
        categoryName: "Lists"
    )

    /// The exact (or partial) list name — matched case-insensitively against the
    /// list summaries cached in the shared App Group UserDefaults.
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
        guard AISettings.canAddItems else {
            throw AISettings.permissionDeniedError(for: "Adding items")
        }

        // 1. Find the target list from the App Group cache (populated by the main app on every launch).
        let allLists = AppGroupService.readLists()
        guard
            let list = allLists.first(where: {
                $0.name.localizedCaseInsensitiveCompare(listName) == .orderedSame
            }) ?? allLists.first(where: {
                $0.name.localizedCaseInsensitiveContains(listName)
            })
        else {
            let available = allLists.map { "\($0.emoji) \($0.name)" }.joined(separator: ", ")
            let hint = available.isEmpty ? "Open Clearlist first to sync your lists." : "Available: \(available)"
            throw IntentError.listNotFound(listName, hint: hint)
        }

        // 2. Parse item names.
        let names = itemNames
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }

        guard !names.isEmpty else {
            throw IntentError.noItems
        }

        // 3. Write to the import queue — the main app processes this on next foreground.
        let entry = ImportQueueItem(
            listID: list.id,
            items: names.map { ImportItem(name: $0) },
            recipeSource: recipeSource.flatMap { $0.isEmpty ? nil : $0 },
            addedAt: Date()
        )
        guard let scope = list.accountScope else { throw AppGroupInboxError.accountChanged }
        try AppGroupService.enqueue(entry, accountScope: scope)

        // 4. Confirm to the user.
        let countStr = names.count == 1 ? "1 item" : "\(names.count) items"
        let recipe = recipeSource.flatMap { $0.isEmpty ? nil : $0 }
        let suffix = recipe.map { " from \($0)" } ?? ""
        return .result(dialog: "Added \(countStr)\(suffix) to \(list.emoji) \(list.name). Open Clearlist to see them.")
    }
}

// MARK: - Errors

private enum IntentError: LocalizedError {
    case listNotFound(String, hint: String)
    case noItems

    var errorDescription: String? {
        switch self {
        case .listNotFound(let name, let hint):
            return "No list named '\(name)' found. \(hint)"
        case .noItems:
            return "No item names were provided."
        }
    }
}
