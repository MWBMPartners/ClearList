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
        try AISettings.require(AISettings.canCheckOff, for: "Checking off items")

        let snapshot = try grocerySnapshot(writable: true)
        guard LinkConfirmationCopy.acceptableItemNames([itemName]) else { throw ClearlistIntentError.tooManyItems }
        guard let item = try ClearlistLocalAPI().checkOff([itemName], in: snapshot).first ?? nil else {
            return .result(dialog: "I couldn't find \"\(itemName)\" on your grocery list.")
        }

        return .result(dialog: "Checked off \(item.emoji) \(item.name).")
    }
}
