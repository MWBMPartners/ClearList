//
//  AppIntentsGetListSummaryIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Summarise my list in Clearlist"
//  Returns a structured summary of any list.
//

import AppIntents
import Combine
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
            let hint = available.isEmpty ? "Open Clearlist first." : "Available: \(available)"
            return .result(dialog: "No list named '\(listName)' found. \(hint)")
        }

        let pct = Int(list.progress * 100)
        return .result(dialog: "\(list.emoji) \(list.name): \(list.totalItems) items total, \(list.checkedItems) done (\(pct)% complete).")
    }
}
