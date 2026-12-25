//
//  UtilitiesCookGlance.swift
//  Clearlist
//
//  The one line of a cooking session the Live Activity and the Watch show (ClearList V2 G9): the step in hand and its
//  timer, and no more of the recipe.
//

import Foundation

nonisolated extension CookingGlance {
    static let maxText = 200

    /// Nil when nothing is cooking or every step is done.
    static func make(_ state: CookSessionState?, now: Int64) -> CookingGlance? {
        guard let state, !state.isExpired(now: now) else { return nil }
        let live = state.live(plan: state.plan, now: now)
        // Step by step, the timer that ends first says more than the step the cook has moved on to.
        let timer = !state.isStepByStep ? nil : live.steps.filter { $0.status == .running && state.isTimed($0.id) }
            .min { ($0.remaining ?? 0) < ($1.remaining ?? 0) }?.id
        let shown = state.focus(live: live, picked: nil).flatMap { id in live.steps.first { $0.id == id && $0.status != .done }?.id }
        guard let focus = timer ?? shown ?? live.steps.first(where: { $0.status != .done })?.id,
              let number = state.payload.steps.firstIndex(where: { $0.id == focus }),
              let step = live.steps.first(where: { $0.id == focus }), step.status != .done else { return nil }
        let timed = state.isTimed(focus)
        let status: Status = switch step.status {
        case .running: .running
        case .paused: .paused
        case .blocked: .waiting
        case .ready, .done: .ready
        }
        let remaining = timed && (status == .running || status == .paused) ? max(0, step.remaining ?? 0) : nil
        return CookingGlance(
            stepID: focus, text: RecipeDocument.prefix(state.payload.steps[number].text, maxText), number: number + 1,
            total: state.payload.steps.count, status: status, remaining: remaining.map(Int.init),
            endsAt: status == .running ? remaining.map { Date(timeIntervalSince1970: TimeInterval(state.wallTime(now) + $0)) } : nil,
            expiresAt: Date(timeIntervalSince1970: TimeInterval(state.wallTime(state.expiresAt ?? max(state.payload.serveAt, state.startedAt) + 12 * 3600))),
            canTap: state.canTap)
    }
}

nonisolated extension CookSessionState {
    /// A session time on this phone's clock, which a shared session's server may not agree with.
    func wallTime(_ time: Int64) -> Int64 { time - anchor.time + anchor.clock.wall }
}
