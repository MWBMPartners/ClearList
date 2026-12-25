//
//  CookTimerTests.swift
//  ClearlistTests
//
//  Cooking step by step: the timers ready on each step, what their alerts say, and `CookTimerVectors.json`. Made-up data.
//

import Foundation
import Testing
@testable import Clearlist

private struct Vectors: Decodable {
    struct Step: Decodable { var text: String, minutes: Int?, times: [Int], timer: Int?, label: String }
    struct Change: Decodable { var name: String, minutes: Int, status: String, remaining: Int64?, past: Int64?, change: Int, expect: Int }
    var steps: [Step], changes: [Change]

    static func load() throws -> Vectors {
        try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: vectorURL("CookTimerVectors.json")))
    }
}

struct CookTimerTests {
    private func document(_ steps: [RecipeDocument.Step]) -> RecipeDocument {
        var document = RecipeDocument()
        document.title = "Tomato Pasta"
        document.steps = steps
        return document
    }

    private func state(_ payload: CookPayload, at now: Int64 = 1_000) -> CookSessionState {
        CookSessionState(payload: payload, startedAt: now, cooks: ["me"], me: "me",
                         anchor: CookAnchor(time: now, clock: CookClock(wall: now, mono: 0, boot: "")))
    }

    @Test func eachStepHasItsTimerAndWhatItIsFor() throws {
        for c in try Vectors.load().steps {
            #expect(CookPayload.timers(c.text) == c.times, "\(c.text)")
            let payload = CookPayload.stepByStep([CookingDish(document: document([.init(id: "1", text: c.text, minutes: c.minutes, handsOn: true)]))])
            #expect(payload.steps.first?.minutes == c.timer, "\(c.text)")
            #expect(!state(payload).isScheduled, "nothing to fill in, no schedule")
            #expect(CookingText.label(c.text, minutes: c.timer) == c.label, "\(c.text)")
        }
    }

    @Test func aTimerIsMadeLongerOrShorter() throws {
        for c in try Vectors.load().changes {
            var payload = CookPayload(serveAt: 0, equipment: [:], dishes: [], steps: [])
            payload.steps = [.init(id: "a/1", dish: "a", text: "Simmer", minutes: c.minutes, handsOn: nil, after: [], equipment: [])]
            let status: CookPlan.Status = c.status == "running" ? .running : c.status == "paused" ? .paused : .ready
            let now: Int64 = 5_000
            let step = CookPlan.StepState(id: "a/1", status: status, endsAt: status == .running ? now + (c.remaining ?? 0) - (c.past ?? 0) : nil,
                                          remaining: c.remaining)
            #expect(state(payload).timer(step, changedBy: c.change, now: now) == c.expect, "\(c.name)")
        }
    }

    /// Two timers run at once while the cook is on a third step, and each alert says which it is.
    @Test func timersRunOnAndTheirAlertsSayWhatTheyAreFor() {
        let steps = ["Simmer the tomatoes for 10 minutes.", "Boil the spaghetti for 12 minutes.", "Chop the basil."]
        let payload = CookPayload.stepByStep([CookingDish(document: document(steps.enumerated().map { .init(id: "\($0 + 1)", text: $1) }))])
        var state = state(payload)
        state.events = [CookEvent(id: "e1", kind: "started", step: "a/1", at: 1_000, by: "me"),
                        CookEvent(id: "e2", kind: "started", step: "a/2", at: 1_060, by: "me"),
                        CookEvent(id: "e3", kind: "finished", step: "a/3", at: 1_070, by: "me")]
        #expect(CookAlert.wanted(state, now: 1_100) == [
            CookAlert(id: "clearlist.cook.a/1", seconds: 500, title: "Time's up: Simmer the tomatoes", body: "Tomato Pasta. Check the food."),
            CookAlert(id: "clearlist.cook.a/2", seconds: 680, title: "Time's up: Boil the spaghetti", body: "Tomato Pasta. Check the food."),
        ])
    }
}
