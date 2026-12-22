//
//  AppIntentsCookingNextStepIntent.swift
//  Clearlist
//
//  "Next Step" (ClearList V2): says what is in hand and what comes next, from the same session the screen shows. It
//  marks nothing done. The words are the recipe's, so the phone must be unlocked.
//

import AppIntents
import Foundation

struct CookingNextStepIntent: AppIntent {

    static let title: LocalizedStringResource = "Next Cooking Step"
    static let description = IntentDescription("Hear the step you're on and the one after it.", categoryName: "Cooking")
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication
    static var isDiscoverable: Bool { V2Flags.isOffered }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard V2Flags.shell() else { return .result(dialog: "Cooking isn't turned on in ClearList.") }
        let engine = CookingEngine.shared
        engine.restore()
        await engine.sync()
        return .result(dialog: IntentDialog(stringLiteral: Self.words(engine.state, now: engine.now)))
    }

    static func words(_ state: CookSessionState?, now: Int64) -> String {
        guard let state else { return "Nothing is cooking." }
        let plan = state.plan
        let live = state.live(plan: plan, now: now)
        guard let focus = state.focus(live: live, picked: nil),
              let step = state.payload.steps.first(where: { $0.id == focus }),
              let status = live.steps.first(where: { $0.id == focus }) else { return CookingText.allDone }
        var words: [String] = []
        if status.status == .running, state.isTimed(focus) {
            words.append(status.overdue ? CookingText.timeUp : "Timer: \(CookingText.spoken(status.remaining ?? 0)).")
        }
        words.append("Now: \(step.text)")
        if let next = state.upNext(after: focus, live: live, plan: plan),
           let after = state.payload.steps.first(where: { $0.id == next }) {
            words.append("Then: \(after.text)")
        }
        return words.joined(separator: " ")
    }
}
