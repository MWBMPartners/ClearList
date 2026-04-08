//
//  AppIntentsReadGroceryListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "What's on my grocery list?"
//  Reads unchecked items from the grocery list via App Group snapshot data.
//

import AppIntents
import Combine
import Foundation

struct ReadGroceryListIntent: AppIntent {

    static let title: LocalizedStringResource = "Read Grocery List"
    static let description = IntentDescription(
        "Read the unchecked items on your grocery list.",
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

        let unchecked = snapshot.items.filter { !$0.isChecked }

        if unchecked.isEmpty {
            return .result(dialog: "Your grocery list is empty. Nothing left to get!")
        }

        let names = unchecked.map(\.name)
        let itemList: String
        if names.count <= 10 {
            itemList = ListFormatter.localizedString(byJoining: names)
        } else {
            let first10 = ListFormatter.localizedString(byJoining: Array(names.prefix(10)))
            itemList = "\(first10), and \(names.count - 10) more"
        }

        return .result(dialog: "You have \(unchecked.count) items: \(itemList).")
    }
}
