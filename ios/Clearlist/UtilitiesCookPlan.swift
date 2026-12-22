//
//  UtilitiesCookPlan.swift
//  Clearlist
//
//  ClearList V2 Phase 6 (docs/clearlist-v2/BRIEF.md §2.7, journey C): the preparation schedule worked back from the
//  serving time, and where a cooking session stands given what people have tapped. Times are seconds since 1970 as
//  integers, handed in by the caller: nothing here reads a clock. A timer is the moment it ends; a step is done only
//  when a person says so. Android: `core/features-logic` `CookPlan`; the shared vectors are
//  ClearlistTests/CookPlanVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum CookPlan {
    static let maxSteps = 200
    static let maxCooks = 20
    static let maxEquipment = 100
    /// A week.
    static let maxMinutes = 10_080
    static let maxTime: Int64 = 100_000_000_000

    nonisolated struct Step: Hashable, Sendable {
        let id: String
        var dish: String = ""
        let minutes: Int
        /// false: a waiting step (baking, resting) that needs no cook.
        let handsOn: Bool
        var after: [String] = []
        /// One entry per unit held for the whole step: ["oven"], or ["hob", "hob"].
        var equipment: [String] = []
    }

    nonisolated struct Input: Hashable, Sendable {
        var steps: [Step]
        var cooks: [String]
        var equipment: [String: Int] = [:]
        var serveAt: Int64
        /// The earliest anyone can start, usually now.
        var notBefore: Int64
    }

    nonisolated enum Failure: Error, Hashable, Sendable {
        case tooManySteps, tooManyCooks, noCooks, badTime
        case duplicateCook(String)
        case badEquipmentCount(String)
        case emptyStepID
        case duplicateStep(String)
        case badDuration(String)
        /// No such equipment, or the step needs more than there is.
        case impossibleEquipment(step: String, equipment: String)
        case missingDependency(step: String, dependency: String)
        /// The steps that wait on each other, in the order given.
        case cycle([String])
    }

    nonisolated struct Planned: Hashable, Sendable {
        let id: String
        let start: Int64
        let end: Int64
        /// A suggestion; nil for a waiting step.
        let cook: String?
    }

    nonisolated struct Plan: Hashable, Sendable {
        /// In the order the steps were given.
        let steps: [Planned]
        let start: Int64
        let finish: Int64
        /// Seconds past the serving time; 0 when it can be met. Durations are never shortened to meet it.
        let lateBy: Int64
    }

    // MARK: - Scheduling

    static func validate(_ input: Input) -> Failure? {
        if input.steps.count > maxSteps { return .tooManySteps }
        if input.cooks.count > maxCooks { return .tooManyCooks }
        for time in [input.serveAt, input.notBefore] where time < -maxTime || time > maxTime { return .badTime }
        var cooks = Set<String>()
        for cook in input.cooks where !cooks.insert(cook).inserted { return .duplicateCook(cook) }
        for name in input.equipment.keys.sorted(by: { $0.utf8.lexicographicallyPrecedes($1.utf8) }) {
            guard let count = input.equipment[name], (0...maxEquipment).contains(count) else { return .badEquipmentCount(name) }
        }
        var ids = Set<String>()
        for step in input.steps {
            if step.id.isEmpty { return .emptyStepID }
            if !ids.insert(step.id).inserted { return .duplicateStep(step.id) }
            if !(1...maxMinutes).contains(step.minutes) { return .badDuration(step.id) }
            var needed: [String: Int] = [:]
            for name in step.equipment {
                needed[name, default: 0] += 1
                if needed[name, default: 0] > input.equipment[name, default: 0] {
                    return .impossibleEquipment(step: step.id, equipment: name)
                }
            }
            if step.handsOn && input.cooks.isEmpty { return .noCooks }
        }
        for step in input.steps {
            for dependency in step.after where !ids.contains(dependency) {
                return .missingDependency(step: step.id, dependency: dependency)
            }
        }
        // Peel off steps with nothing left before them, then nothing left after them; what remains is in a cycle.
        var left = ids
        var changed = true
        while changed {
            changed = false
            for step in input.steps where left.contains(step.id) {
                let before = step.after.contains { left.contains($0) }
                let followed = input.steps.contains { left.contains($0.id) && $0.after.contains(step.id) }
                if !before || !followed {
                    left.remove(step.id)
                    changed = true
                }
            }
        }
        if !left.isEmpty { return .cycle(input.steps.map(\.id).filter { left.contains($0) }) }
        return nil
    }

    /// The schedule that ends at the serving time, each step as late as it can be. A cook does one hands-on step at a
    /// time and equipment is never over-booked. When that can't start by `notBefore`, the plan starts there instead and
    /// says how late it finishes. A good order found by rule, not proof of the shortest one possible.
    static func plan(_ input: Input) -> Result<Plan, Failure> {
        if let failure = validate(input) { return .failure(failure) }
        let index = Dictionary(uniqueKeysWithValues: input.steps.enumerated().map { ($1.id, $0) })
        let before: [[Int]] = input.steps.map { step in Set(step.after.compactMap { index[$0] }).sorted() }
        var after: [[Int]] = Array(repeating: [], count: input.steps.count)
        for (i, list) in before.enumerated() {
            for p in list { after[p].append(i) }
        }
        // Backwards from the end first; the forwards order is used only when it is strictly shorter.
        var best = schedule(input, waitsFor: after, then: before)
        var mirrored = true
        let forwards = schedule(input, waitsFor: before, then: after)
        if forwards.length < best.length {
            best = forwards
            mirrored = false
        }
        let length = best.length
        let late = max(0, input.notBefore + length - input.serveAt)
        let finish = input.serveAt + late
        let start = finish - length
        let planned = input.steps.enumerated().map { i, step in
            let from = best.from[i]
            let duration = Int64(step.minutes) * 60
            let begins = mirrored ? finish - from - duration : start + from
            return Planned(id: step.id, start: begins, end: begins + duration, cook: best.cook[i].map { input.cooks[$0] })
        }
        return .success(Plan(steps: planned, start: start, finish: finish, lateBy: late))
    }

    private struct Schedule {
        /// Seconds from the end this run starts at.
        var from: [Int64]
        var cook: [Int?]
        var length: Int64
    }

    /// One pass along the graph from one end. `waitsFor` is what must be placed before a step, `then` what follows it.
    /// The step with the longest chain still ahead of it goes first (ties: the order given), at the earliest time a
    /// cook and its equipment are free.
    private static func schedule(_ input: Input, waitsFor: [[Int]], then: [[Int]]) -> Schedule {
        let n = input.steps.count
        let durations = input.steps.map { Int64($0.minutes) * 60 }
        var chain = [Int64](repeating: -1, count: n)
        func chainFrom(_ i: Int) -> Int64 {
            if chain[i] < 0 { chain[i] = durations[i] + (then[i].map(chainFrom).max() ?? 0) }
            return chain[i]
        }
        for i in 0..<n { _ = chainFrom(i) }

        var result = Schedule(from: Array(repeating: 0, count: n), cook: Array(repeating: nil, count: n), length: 0)
        var placed = [Bool](repeating: false, count: n)
        var order: [Int] = []
        var load = [Int64](repeating: 0, count: input.cooks.count)
        for _ in 0..<n {
            var pick = -1
            for i in 0..<n where !placed[i] && waitsFor[i].allSatisfy({ placed[$0] }) {
                if pick < 0 || chain[i] > chain[pick] { pick = i }
            }
            let step = input.steps[pick]
            let ready = waitsFor[pick].map { result.from[$0] + durations[$0] }.max() ?? 0
            let ends = order.map { result.from[$0] + durations[$0] }.filter { $0 > ready }.sorted()
            var needed: [String: Int] = [:]
            for name in step.equipment { needed[name, default: 0] += 1 }
            // Always found: after the last end everything is free.
            for time in [ready] + ends {
                let until = time + durations[pick]
                let overlapping = order.filter { result.from[$0] < until && result.from[$0] + durations[$0] > time }
                var cook: Int?
                if step.handsOn {
                    let busy = Set(overlapping.compactMap { result.cook[$0] })
                    // The least busy free cook, the earlier one on a tie.
                    for c in 0..<input.cooks.count where !busy.contains(c) {
                        if cook == nil || load[c] < load[cook ?? c] { cook = c }
                    }
                    if cook == nil { continue }
                }
                let moments = [time] + overlapping.map { result.from[$0] }.filter { $0 > time }
                let fits = needed.allSatisfy { name, units in
                    moments.allSatisfy { moment in
                        var used = units
                        for i in overlapping where result.from[i] <= moment && result.from[i] + durations[i] > moment {
                            used += input.steps[i].equipment.filter { $0 == name }.count
                        }
                        return used <= input.equipment[name, default: 0]
                    }
                }
                if !fits { continue }
                result.from[pick] = time
                result.cook[pick] = cook
                if let cook { load[cook] += durations[pick] }
                result.length = max(result.length, until)
                break
            }
            placed[pick] = true
            order.append(pick)
        }
        return result
    }

    // MARK: - While cooking

    nonisolated enum EventKind: Int, CaseIterable, Sendable {
        // The order events at the same second apply in.
        case started, paused, resumed, finished
        /// Takes back "done": the step is what it was before, a running timer keeping its end. Stamped no earlier than
        /// the `doneAt` it undoes, or it changes nothing.
        case reopened
    }

    nonisolated struct Event: Hashable, Sendable {
        let kind: EventKind
        let step: String
        let at: Int64
        /// The cook who tapped.
        let by: String
    }

    nonisolated enum Status: String, Sendable {
        /// Something before it isn't done.
        case blocked
        case ready, running, paused, done
    }

    nonisolated struct StepState: Hashable, Sendable {
        let id: String
        let status: Status
        /// The running timer's end.
        var endsAt: Int64?
        /// Seconds left: stored while paused, worked out from `endsAt` while running.
        var remaining: Int64?
        /// Who started it, or who marked it done.
        var by: String?
        var doneAt: Int64?
        /// Running with its time up: someone needs to look. It is not done.
        var overdue = false
        /// Ready, and the plan had it started by now.
        var lateToStart = false
    }

    nonisolated struct CookState: Hashable, Sendable {
        let id: String
        /// The hands-on step they started that isn't done; a running one before a paused one.
        let current: String?
        /// Their next suggested step that is ready.
        let next: String?
    }

    nonisolated struct Live: Hashable, Sendable {
        let steps: [StepState]
        let cooks: [CookState]
        /// Ready waiting steps, which nobody is assigned, in planned order.
        let readyWaiting: [String]
    }

    /// The same answer for the same events in any order, with repeats: they are replayed by time, kind and cook. A
    /// second start or finish changes nothing, so the first tap wins; a finish needs no start. Reopening a step that isn't
    /// done changes nothing either.
    static func live(_ input: Input, plan: Plan, events: [Event], now: Int64) -> Live {
        // A wrong clock can't overflow the subtraction.
        let now = min(max(now, -maxTime), maxTime)
        let sorted = events.sorted {
            if $0.at != $1.at { return $0.at < $1.at }
            if $0.kind != $1.kind { return $0.kind.rawValue < $1.kind.rawValue }
            return $0.by.utf8.lexicographicallyPrecedes($1.by.utf8)
        }
        var states = [String: StepState]()
        var startedBy = [String: String]()
        var beforeDone = [String: StepState]()
        let durations = Dictionary(input.steps.map { ($0.id, Int64($0.minutes) * 60) }, uniquingKeysWith: { a, _ in a })
        for event in sorted {
            guard let duration = durations[event.step], event.at >= -maxTime, event.at <= maxTime else { continue }
            let state = states[event.step]
            switch (event.kind, state?.status) {
            case (.started, nil):
                states[event.step] = StepState(id: event.step, status: .running, endsAt: event.at + duration, by: event.by)
                startedBy[event.step] = event.by
            case (.paused, .running):
                let left = max(0, (state?.endsAt ?? event.at) - event.at)
                states[event.step] = StepState(id: event.step, status: .paused, remaining: left, by: state?.by)
            case (.resumed, .paused):
                states[event.step] = StepState(id: event.step, status: .running, endsAt: event.at + (state?.remaining ?? 0),
                                               by: state?.by)
            case (.finished, nil), (.finished, .running), (.finished, .paused):
                beforeDone[event.step] = state
                states[event.step] = StepState(id: event.step, status: .done, by: event.by, doneAt: event.at)
            case (.reopened, .done):
                states[event.step] = beforeDone[event.step]
            default:
                break
            }
        }
        let planned = Dictionary(plan.steps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let steps = input.steps.map { step -> StepState in
            if var state = states[step.id] {
                if state.status == .running, let endsAt = state.endsAt {
                    state.remaining = max(0, endsAt - now)
                    state.overdue = now >= endsAt
                }
                return state
            }
            let ready = step.after.allSatisfy { states[$0]?.status == .done }
            var state = StepState(id: step.id, status: ready ? .ready : .blocked)
            state.lateToStart = ready && now > (planned[step.id]?.start ?? now)
            return state
        }
        // Planned order, then the order given.
        let inOrder = input.steps.indices.sorted {
            let a = planned[input.steps[$0].id]?.start ?? 0, b = planned[input.steps[$1].id]?.start ?? 0
            return a != b ? a < b : $0 < $1
        }
        let cooks = input.cooks.map { cook -> CookState in
            let mine = inOrder.filter { input.steps[$0].handsOn && startedBy[input.steps[$0].id] == cook }
            let current = mine.first { steps[$0].status == .running } ?? mine.first { steps[$0].status == .paused }
            let next = inOrder.first { steps[$0].status == .ready && planned[input.steps[$0].id]?.cook == cook }
            return CookState(id: cook, current: current.map { input.steps[$0].id }, next: next.map { input.steps[$0].id })
        }
        let waiting = inOrder.filter { !input.steps[$0].handsOn && steps[$0].status == .ready }.map { input.steps[$0].id }
        return Live(steps: steps, cooks: cooks, readyWaiting: waiting)
    }
}
