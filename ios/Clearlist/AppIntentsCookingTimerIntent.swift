//
//  AppIntentsCookingTimerIntent.swift
//  Clearlist
//
//  "Cooking Timer" (ClearList V2 G9): pause, resume or mark done the step in hand, from Shortcuts or Siri. "Next" is
//  `CookingNextStepIntent`, which marks nothing. Words are OWNER REVIEW.
//

import AppIntents
import Foundation

enum CookTimerAction: String, AppEnum {
    case pause, resume, done

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Cooking Action"
    static let caseDisplayRepresentations: [CookTimerAction: DisplayRepresentation] = [
        .pause: "Pause", .resume: "Resume", .done: "Done",
    ]

    var control: CookControl.Action {
        switch self {
        case .pause: .pause
        case .resume: .resume
        case .done: .done
        }
    }
}

struct CookingTimerIntent: AppIntent {
    static let title: LocalizedStringResource = "Cooking Timer"
    static let description = IntentDescription("Pause, resume or finish the cooking step you're on.", categoryName: "Cooking")
    static var isDiscoverable: Bool { V2Flags.isOffered }

    @Parameter(title: "Action")
    var action: CookTimerAction

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard V2Flags.shell() else { return .result(dialog: "Cooking isn't turned on in ClearList.") }
        guard await CookingSurface.shared.control(action.control, step: nil) else {
            return .result(dialog: IntentDialog(stringLiteral: CookingEngine.shared.state == nil
                                                ? "Nothing is cooking." : "There's nothing to \(action.rawValue) right now."))
        }
        return .result(dialog: IntentDialog(stringLiteral: Self.words(action)))
    }

    static func words(_ action: CookTimerAction) -> String {
        switch action {
        case .pause: "Paused."
        case .resume: "Resumed."
        case .done: "Marked done."
        }
    }
}
