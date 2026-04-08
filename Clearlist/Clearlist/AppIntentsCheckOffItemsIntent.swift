//
//  AppIntentsCheckOffItemsIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Check off items in Clearlist"
//  Checks off items from any list (not just grocery) via fuzzy matching.
//

import AppIntents
import Combine
import Foundation

struct CheckOffItemsIntent: AppIntent {

    static let title: LocalizedStringResource = "Check Off Items"
    static let description = IntentDescription(
        "Check off items from any list in Clearlist.",
        categoryName: "Lists"
    )

    @Parameter(title: "List Name")
    var listName: String

    @Parameter(title: "Items", description: "Comma-separated item names to check off.")
    var itemNames: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canCheckOff else {
            throw AISettings.permissionDeniedError(for: "Checking off items")
        }

        let api = ClearlistLocalAPI()
        let allLists = api.listAll()

        guard let list = allLists.first(where: {
            $0.name.localizedCaseInsensitiveCompare(listName) == .orderedSame
        }) ?? allLists.first(where: {
            $0.name.localizedCaseInsensitiveContains(listName)
        }) else {
            return .result(dialog: "No list named '\(listName)' found.")
        }

        let names = itemNames
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }

        var checked: [String] = []
        var notFound: [String] = []
        for name in names {
            if api.checkOff(itemName: name, in: list.id) {
                checked.append(name)
            } else {
                notFound.append(name)
            }
        }

        var msg = ""
        if !checked.isEmpty {
            msg += "Checked off \(checked.joined(separator: ", "))."
        }
        if !notFound.isEmpty {
            msg += " Couldn't find: \(notFound.joined(separator: ", "))."
        }

        return .result(dialog: IntentDialog(stringLiteral: msg.trimmingCharacters(in: .whitespaces)))
    }
}
