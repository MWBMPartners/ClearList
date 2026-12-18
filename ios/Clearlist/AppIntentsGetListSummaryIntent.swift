//
//  AppIntentsGetListSummaryIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Summarise my list in ClearList"
//  Returns a structured summary of any list.
//

import AppIntents
import Foundation

struct GetListSummaryIntent: AppIntent {

    static let title: LocalizedStringResource = "Get List Summary"
    static let description = IntentDescription(
        "Get a structured summary of any list.",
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

        let pct = spokenInt(list.progress * 100)
        return .result(dialog: "\(list.emoji) \(list.name): \(spokenItems(list.totalCount)) total, \(list.checkedCount) done (\(pct)% complete).")
    }
}
