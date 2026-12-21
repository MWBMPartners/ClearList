//
//  AppIntentsCreateListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Create a new list in ClearList"
//  Queues list creation via App Group for the main app to process.
//

import AppIntents
import Foundation

struct CreateListIntent: AppIntent {

    static let title: LocalizedStringResource = "Create List"
    static let description = IntentDescription(
        "Create a new list in ClearList.",
        categoryName: "Lists"
    )

    @Parameter(title: "List Name")
    var listName: String

    @Parameter(title: "List Type", description: "grocery, todo, packing, gift, or general.")
    var listType: String?

    @Parameter(title: "Items", description: "Comma-separated items to add.")
    var items: String?

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canCreateLists, for: "Creating lists")

        let itemNames = try cappedItemNames(items)
        try ClearlistLocalAPI().createList(name: listName, type: listType ?? "general", items: itemNames)

        let countStr = itemNames.isEmpty ? "" : " with \(spokenItems(itemNames.count))"
        return .result(dialog: "Creating \(listName)\(countStr). Open ClearList to see it.")
    }
}
