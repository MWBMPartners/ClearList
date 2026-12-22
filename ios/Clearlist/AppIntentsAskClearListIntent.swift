//
//  AppIntentsAskClearListIntent.swift
//  Clearlist
//
//  "Ask ClearList" (ClearList V2 G4): opens the app with the words in the Ask field. It never sends them: the person
//  sees what would go and taps Send, as from anywhere else. No Siri phrase: the app's ten App Shortcuts are taken.
//

import AppIntents
import Foundation

struct AskClearListIntent: AppIntent {

    static let title: LocalizedStringResource = "Ask ClearList"
    static let description = IntentDescription("Open ClearList with your question ready to check. Nothing is sent until you tap Send.",
                                               categoryName: "Ask")
    static let openAppWhenRun = true
    static var isDiscoverable: Bool { V2Flags.isOffered }

    @Parameter(title: "Question")
    var question: String?

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard V2Flags.shell() else { return .result(dialog: "Ask ClearList isn't turned on in ClearList.") }
        // ContentView opens the field when it sees this.
        AskShortcut.request(question ?? "")
        return .result(dialog: "Opening ClearList.")
    }
}
