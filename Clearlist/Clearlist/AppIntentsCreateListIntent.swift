//
//  AppIntentsCreateListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Create a new list in Clearlist"
//  Queues list creation via App Group for the main app to process.
//

import AppIntents
import Combine
import Foundation

struct CreateListIntent: AppIntent {

    static let title: LocalizedStringResource = "Create List"
    static let description = IntentDescription(
        "Create a new list in Clearlist.",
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
        guard AISettings.canCreateLists else {
            throw AISettings.permissionDeniedError(for: "Creating lists")
        }

        let api = ClearlistLocalAPI()
        let type = listType ?? "general"
        let itemNames = items?
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty } ?? []

        api.createList(name: listName, type: type, emoji: nil, items: itemNames)

        let countStr = itemNames.isEmpty ? "" : " with \(itemNames.count) items"
        return .result(dialog: "Creating \(listName)\(countStr). Open Clearlist to see it.")
    }
}
