//
//  AppIntentsCheckOffItemIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Check off milk from my grocery list"
//  Fuzzy-matches the item name and toggles it via the App Group queue.
//

import AppIntents
import Foundation

struct CheckOffItemIntent: AppIntent {

    static let title: LocalizedStringResource = "Check Off Item"
    static let description = IntentDescription(
        "Mark an item as checked on your grocery list.",
        categoryName: "Lists"
    )

    @Parameter(title: "Item Name", description: "The item to check off.")
    var itemName: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canCheckOff else {
            throw AISettings.permissionDeniedError(for: "Checking off items")
        }

        let snapshot = try grocerySnapshot(writable: true)

        let target = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        let unchecked = snapshot.items.filter { !$0.isChecked }

        // Exact match first, then prefix, then contains
        let match = unchecked.first(where: {
            $0.name.lowercased() == target
        }) ?? unchecked.first(where: {
            $0.name.lowercased().hasPrefix(target)
        }) ?? unchecked.first(where: {
            $0.name.localizedCaseInsensitiveContains(target)
        })

        guard let item = match else {
            return .result(dialog: "I couldn't find \"\(itemName)\" on your grocery list.")
        }

        guard let scope = snapshot.accountScope else { throw AppGroupInboxError.accountChanged }
        try CompanionInbox.enqueueToggle(listID: snapshot.id, itemID: item.id, checked: true, accountScope: scope)

        return .result(dialog: "Checked off \(item.emoji) \(item.name).")
    }
}
