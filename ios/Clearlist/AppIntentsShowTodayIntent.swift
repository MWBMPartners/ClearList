//
//  AppIntentsShowTodayIntent.swift
//  Clearlist
//
//  "Show Today" and "Open a List" (ClearList V2 G9). Both only open the app where asked; nothing is read out or changed.
//  No Siri phrase: the app's ten App Shortcuts are taken. Words are OWNER REVIEW.
//

import AppIntents
import Foundation

struct ShowTodayIntent: AppIntent {
    /// ContentView shows Home when it sees this.
    static let openKey = "clearlist.openToday"

    static let title: LocalizedStringResource = "Show Today"
    static let description = IntentDescription("Open ClearList on what's on today.", categoryName: "Lists")
    static let openAppWhenRun = true
    static var isDiscoverable: Bool { V2Flags.isOffered }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard V2Flags.shell() else { return .result(dialog: "Today isn't turned on in ClearList.") }
        UserDefaults.standard.set(true, forKey: Self.openKey)
        return .result(dialog: "Opening today.")
    }
}

struct OpenNamedListIntent: AppIntent {
    static let title: LocalizedStringResource = "Open a List"
    static let description = IntentDescription("Open one of your lists in ClearList.", categoryName: "Lists")
    static let openAppWhenRun = true
    static var isDiscoverable: Bool { V2Flags.isOffered }

    @Parameter(title: "List")
    var list: ListEntity

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard V2Flags.shell() else { return .result(dialog: "This isn't turned on in ClearList.") }
        guard AppGroupService.readWidgetData().contains(where: { $0.id == list.id }) else {
            return .result(dialog: "That list isn't on this iPhone any more.")
        }
        // HomeView observes this key and navigates to the list.
        UserDefaults.standard.set(list.id, forKey: "clearlist.openListID")
        return .result(dialog: "Opening \(list.name).")
    }
}
