//
//  AppIntentsStartCookingIntent.swift
//  Clearlist
//
//  "Start Cooking" (ClearList V2): opens the app on what is already cooking, else on a choice of recipe. Nothing starts
//  without a tap there. No Siri phrase: the app's ten App Shortcuts are taken.
//

import AppIntents
import Foundation

struct StartCookingIntent: AppIntent {

    static let title: LocalizedStringResource = "Start Cooking"
    static let description = IntentDescription("Open ClearList to choose a recipe and cook it.", categoryName: "Cooking")
    static let openAppWhenRun = true
    static var isDiscoverable: Bool { V2Flags.isOffered }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard V2Flags.shell() else { return .result(dialog: "Cooking isn't turned on in ClearList.") }
        // ContentView opens cooking when it sees this.
        UserDefaults.standard.set(true, forKey: CookingEngine.openKey)
        return .result(dialog: "Opening cooking.")
    }
}
