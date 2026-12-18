//
//  AppIntentsReadListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Read a list in ClearList"
//  Reads items from any list by name via App Group snapshot data.
//

import AppIntents
import Foundation

struct ReadListIntent: AppIntent {

    static let title: LocalizedStringResource = "Read List"
    static let description = IntentDescription(
        "Read items from any list in ClearList.",
        categoryName: "Lists"
    )

    @Parameter(title: "List Name")
    var listName: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try AISettings.require(AISettings.canReadLists, for: "Reading lists")

        let list: WidgetListSnapshot
        do { list = try listSnapshot(named: listName) }
        catch { return .result(dialog: "\(error.localizedDescription)") }

        let unchecked = list.items.filter { !$0.isChecked }
        if unchecked.isEmpty {
            return .result(dialog: "\(list.emoji) \(list.name) is all done! \(spokenItems(list.checkedCount)) checked off.")
        }

        return .result(dialog: "\(list.emoji) \(list.name) — \(spokenItems(unchecked.count)) remaining: \(spokenList(unchecked.map(\.name))).")
    }
}
