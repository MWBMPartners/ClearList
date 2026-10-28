//
//  AppIntentsStartShoppingIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Start shopping"
//  Opens Clearlist on the grocery list so the user can tap "Start Shopping".
//

import AppIntents
import Foundation

struct StartShoppingIntent: AppIntent {

    static let title: LocalizedStringResource = "Start Shopping"
    static let description = IntentDescription(
        "Open Clearlist to start shopping.",
        categoryName: "Lists"
    )

    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let list = try grocerySnapshot()
        // HomeView observes this key and navigates to the list.
        UserDefaults.standard.set(list.id, forKey: "clearlist.openListID")

        return .result(dialog: "Opening \(list.emoji) \(list.name). Tap Start Shopping to begin!")
    }
}
