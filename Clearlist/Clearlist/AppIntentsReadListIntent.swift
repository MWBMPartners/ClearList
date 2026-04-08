//
//  AppIntentsReadListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Read a list in Clearlist"
//  Reads items from any list by name via App Group snapshot data.
//

import AppIntents
import Combine
import Foundation

struct ReadListIntent: AppIntent {

    static let title: LocalizedStringResource = "Read List"
    static let description = IntentDescription(
        "Read items from any list in Clearlist.",
        categoryName: "Lists"
    )

    @Parameter(title: "List Name")
    var listName: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canReadLists else {
            throw AISettings.permissionDeniedError(for: "Reading lists")
        }

        let api = ClearlistLocalAPI()
        let allLists = api.listAll()

        guard let list = allLists.first(where: {
            $0.name.localizedCaseInsensitiveCompare(listName) == .orderedSame
        }) ?? allLists.first(where: {
            $0.name.localizedCaseInsensitiveContains(listName)
        }) else {
            let available = allLists.map { "\($0.emoji) \($0.name)" }.joined(separator: ", ")
            let hint = available.isEmpty ? "Open Clearlist first to sync your lists." : "Available: \(available)"
            return .result(dialog: "No list named '\(listName)' found. \(hint)")
        }

        let items = api.listItems(listID: list.id)
        let unchecked = items.filter { !$0.isChecked }

        if unchecked.isEmpty {
            return .result(dialog: "\(list.emoji) \(list.name) is all done! \(list.checkedItems) items checked off.")
        }

        let names = unchecked.map(\.name)
        let itemList: String
        if names.count <= 10 {
            itemList = ListFormatter.localizedString(byJoining: names)
        } else {
            let first10 = ListFormatter.localizedString(byJoining: Array(names.prefix(10)))
            itemList = "\(first10), and \(names.count - 10) more"
        }

        return .result(dialog: "\(list.emoji) \(list.name) — \(unchecked.count) items remaining: \(itemList).")
    }
}
