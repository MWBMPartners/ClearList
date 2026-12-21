//
//  AppIntentsCheckOffItemsIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Check off items in ClearList"
//  Checks off items from any list (not just grocery) via fuzzy matching.
//

import AppIntents
import Foundation

struct CheckOffItemsIntent: AppIntent {

    static let title: LocalizedStringResource = "Check Off Items"
    static let description = IntentDescription(
        "Check off items from any list in ClearList.",
        categoryName: "Lists"
    )

    @Parameter(title: "List Name")
    var listName: String

    @Parameter(title: "Items", description: "Item names to check off, separated by commas or \"and\".")
    var itemNames: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canCheckOff, for: "Checking off items")

        let list: WidgetListSnapshot
        do { list = try listSnapshot(named: listName, writable: true) }
        catch { return .result(dialog: "\(error.localizedDescription)") }

        let names = try cappedItemNames(itemNames)
        guard !names.isEmpty else {
            return .result(dialog: "\(ClearlistIntentError.noItems.localizedDescription) Say the items to check off, separated by commas.")
        }

        let matches = try ClearlistLocalAPI().checkOff(names, in: list)
        let checked = zip(names, matches).compactMap { $1 == nil ? nil : $0 }
        let notFound = zip(names, matches).compactMap { $1 == nil ? $0 : nil }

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
