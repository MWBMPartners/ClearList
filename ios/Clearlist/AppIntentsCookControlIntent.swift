//
//  AppIntentsCookControlIntent.swift
//  Clearlist
//
//  The cooking Live Activity's buttons (ClearList V2 G9). Compiled into the app AND the widget extension (project
//  membership exception). As a LiveActivityIntent it runs in the app process, where `CookingEngine` is.
//

import AppIntents
import Foundation

struct CookControlIntent: AppIntent {
    static let title: LocalizedStringResource = "Cooking Control"
    static let isDiscoverable = false

    /// `CookControl.Action`'s raw value.
    @Parameter(title: "Action") var action: String
    /// The step the button was drawn for: a late tap never lands on another one.
    @Parameter(title: "Step") var stepID: String

    init(action: String, stepID: String) {
        self.action = action
        self.stepID = stepID
    }

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        // Only the app target conforms (ServicesCookingSurface.swift).
        if let performing = self as Any as? any CookControlPerforming { await performing.performControl() }
        return .result()
    }
}

#if os(iOS)
extension CookControlIntent: LiveActivityIntent {}
#endif

protocol CookControlPerforming {
    @MainActor func performControl() async
}
