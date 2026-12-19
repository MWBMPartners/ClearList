//
//  AppIntentsControlIntents.swift
//  Clearlist
//
//  What a Control's button runs (docs/widgets/DESIGN.md W22). Each intent has `openAppWhenRun = true`, so `perform()`
//  runs in the app process, leaves the route in `UserDefaults.standard` (as `StartShoppingIntent` does with
//  `clearlist.openListID`) and the app, which opens on it, reads it. Compiled into the app AND the widget extension.
//

import AppIntents
import Foundation

/// The routes a Control leaves for the app.
enum ControlRoute {
    /// Asks for `action` on `listID`'s list. The action is written first, so a view that sees the list also sees it
    /// (`ListOpenAction.request`). An empty or unknown id leaves no list to open: the app just opens.
    static func openList(_ listID: String, action: ListOpenAction, in defaults: UserDefaults = .standard) {
        guard UUID(uuidString: listID) != nil else { return }
        ListOpenAction.request(action, in: defaults)
        defaults.set(listID.lowercased(), forKey: "clearlist.openListID")
    }

    static func openScanner(in defaults: UserDefaults = .standard) {
        defaults.set(true, forKey: ListOpenAction.scannerKey)
    }
}

struct OpenAddItemIntent: AppIntent {
    static let title: LocalizedStringResource = "Add to List"
    static let isDiscoverable = false
    static let openAppWhenRun = true

    @Parameter(title: "List ID") var listID: String

    init(listID: String) { self.listID = listID }
    init() { listID = "" }

    @MainActor
    func perform() async throws -> some IntentResult {
        ControlRoute.openList(listID, action: .add)
        return .result()
    }
}

struct OpenShoppingIntent: AppIntent {
    static let title: LocalizedStringResource = "Start Shopping"
    static let isDiscoverable = false
    static let openAppWhenRun = true

    @Parameter(title: "List ID") var listID: String

    init(listID: String) { self.listID = listID }
    init() { listID = "" }

    @MainActor
    func perform() async throws -> some IntentResult {
        ControlRoute.openList(listID, action: .shop)
        return .result()
    }
}

struct OpenReceiptScannerIntent: AppIntent {
    static let title: LocalizedStringResource = "Scan Receipt"
    static let isDiscoverable = false
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        ControlRoute.openScanner()
        return .result()
    }
}
