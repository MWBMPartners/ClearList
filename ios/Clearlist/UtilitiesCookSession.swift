//
//  UtilitiesCookSession.swift
//  Clearlist
//
//  Cooking and Cooking together (ClearList V2 P6-4, P6-5; docs/clearlist-v2/ARCHITECTURE.md A6): what a session holds
//  and what follows from it. The plan and the taps are all that is kept; where each step stands is always `CookPlan`
//  replaying them with a time passed in. The wire is android/docs/API_CONTRACT.md §16.6. Words are OWNER REVIEW.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network, no clock.
//

import Foundation

// MARK: - What is cooked

/// One recipe to cook, at the servings wanted (nil: as written).
nonisolated struct CookingDish: Hashable, Sendable {
    var document: RecipeDocument
    var servings: Int? = nil
}

/// The plan everyone's phone schedules from (`clearlist_cook_start`'s `p_plan`). These keys and no others: a recipe's
/// dietary notes have nowhere to go. A step's time or `handsOn` is nil only when cooking alone without a schedule.
nonisolated struct CookPayload: Codable, Hashable, Sendable {
    nonisolated struct Dish: Codable, Hashable, Sendable {
        var key: String
        var title: String
        var servings: Int?
        var ingredients: [String]
    }

    nonisolated struct Step: Codable, Hashable, Sendable, Identifiable {
        var id: String
        var dish: String
        var text: String
        var minutes: Int?
        var handsOn: Bool?
        var after: [String]
        var equipment: [String]
    }

    var version = 1
    var serveAt: Int64
    var equipment: [String: Int]
    var dishes: [Dish]
    var steps: [Step]

    static let maxBytes = 300_000
    static let maxDishes = 20

    /// Every step has its time and says whether it needs a cook.
    var isComplete: Bool { steps.allSatisfy { $0.minutes != nil && $0.handsOn != nil } }

    func dishTitle(_ key: String) -> String { dishes.first { $0.key == key }?.title ?? "" }

    /// The dishes' recipes as a plan. `serveAt` is set by the caller; `equipment` starts as `suggestedEquipment`.
    static func make(_ dishes: [CookingDish], serveAt: Int64 = 0) -> CookPayload {
        var result = CookPayload(serveAt: serveAt, equipment: [:], dishes: [], steps: [])
        for (number, dish) in dishes.prefix(maxDishes).enumerated() {
            let key = self.key(number)
            let doc = dish.document
            result.dishes.append(Dish(key: key, title: doc.title, servings: dish.servings ?? doc.servings,
                                      ingredients: doc.ingredients.map { line($0, from: doc.servings, to: dish.servings) }))
            for (index, step) in doc.steps.enumerated() {
                result.steps.append(Step(id: "\(key)/\(step.id)", dish: key, text: step.text, minutes: step.minutes,
                                         handsOn: step.handsOn, after: doc.waits(index).map { "\(key)/\($0)" },
                                         equipment: step.equipment))
            }
        }
        result.equipment = suggestedEquipment(result.steps)
        return result
    }

    /// Cooking step by step: nothing to fill in first and no schedule. Each step has its recipe's time, else the first its
    /// words give, as a timer that waits for a tap.
    static func stepByStep(_ dishes: [CookingDish]) -> CookPayload {
        var result = make(dishes)
        for index in result.steps.indices {
            result.steps[index].minutes = result.steps[index].minutes ?? timers(result.steps[index].text).first
            result.steps[index].handsOn = nil
        }
        return result
    }

    /// The times a step's words give, in minutes, longest end of a range, each once.
    static func timers(_ text: String) -> [Int] {
        var seen: Set<Int> = []
        return RecipeReading.durations(text).map(\.high).filter { (1...CookPlan.maxMinutes).contains($0) && seen.insert($0).inserted }
    }

    static func key(_ number: Int) -> String { String(UnicodeScalar(UInt8(97 + number % 26))) }

    /// One of each thing named, four hob rings, and never fewer than one step needs. A suggestion the person can change.
    static func suggestedEquipment(_ steps: [Step]) -> [String: Int] {
        var result: [String: Int] = [:]
        for step in steps {
            var needed: [String: Int] = [:]
            for name in step.equipment { needed[name, default: 0] += 1 }
            for (name, count) in needed {
                let usual = name.lowercased() == "hob" ? 4 : 1
                result[name] = max(result[name] ?? usual, count)
            }
        }
        return result
    }

    /// An ingredient line for the servings wanted: as written unless its amount and both servings are known.
    static func line(_ ingredient: RecipeDocument.Ingredient, from: Int?, to: Int?) -> String {
        guard let from, let to, from != to, ingredient.amount != nil,
              let scaled = RecipeMath.scale(ingredient.read, from: Int64(from), to: Int64(to)),
              let amount = scaled.amount else { return ingredient.text }
        func word(_ unit: RecipeMath.Unit) -> String { unit == .l ? "L" : unit == .floz ? "fl oz" : unit.rawValue }
        let shown = RecipeMath.show(amount, unit: scaled.unit)
        var text = shown.rounded ? "about \(shown.text)" : shown.text
        if let pack = scaled.pack { text += " × \(RecipeMath.show(.init(pack.amount), unit: pack.unit).text) \(word(pack.unit))" }
        if let unit = scaled.unit { text += " \(word(unit))" }
        text += " \(ingredient.name)"
        if let note = ingredient.note { text += ", \(note)" }
        if ingredient.optional { text += " (optional)" }
        return RecipeDocument.prefix(text, RecipeDocument.maxIngredientLine)
    }

    /// The text the server stores.
    func encoded() -> String? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        guard let data = try? encoder.encode(self), data.count <= Self.maxBytes else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func decode(_ text: String) -> CookPayload? {
        try? JSONDecoder().decode(CookPayload.self, from: Data(text.utf8))
    }
}

// MARK: - Time

/// The device's clocks at one moment, in whole seconds. `mono` goes on through sleep and ignores changes to the phone's
/// time; it starts again when the phone does, which `boot` tells.
nonisolated struct CookClock: Codable, Hashable, Sendable {
    var wall: Int64
    var mono: Int64
    var boot: String

    /// Seconds from `earlier` to this: by the clock that can't be changed, unless the phone restarted in between.
    func seconds(since earlier: CookClock) -> Int64 {
        boot == earlier.boot && mono >= earlier.mono ? mono - earlier.mono : wall - earlier.wall
    }
}

/// What the session's time was when `clock` was read: the server's on a shared session, the phone's on one's own.
nonisolated struct CookAnchor: Codable, Hashable, Sendable {
    var time: Int64
    var clock: CookClock

    func now(_ at: CookClock) -> Int64 { time + at.seconds(since: clock) }
}

// MARK: - The session

nonisolated struct CookEvent: Codable, Hashable, Sendable {
    var id: String
    var kind: String
    var step: String
    var at: Int64
    var by: String?
    var seq: Int = 0

    var planKind: CookPlan.EventKind? { CookPlan.EventKind(wire: kind) }
}

/// A tap not yet stored by the server. It is shown at once, at `at`; the server is told how long ago `clock` was.
nonisolated struct CookQueuedTap: Codable, Hashable, Sendable {
    var id: String
    var kind: String
    var step: String
    var at: Int64
    var clock: CookClock
    /// The last `seq` held at the tap.
    var seen: Int
}

nonisolated extension CookPlan.EventKind {
    init?(wire: String) {
        guard let kind = Self.allCases.first(where: { $0.wire == wire }) else { return nil }
        self = kind
    }

    var wire: String { String(describing: self) }
}

/// Everything kept on disk. The timers follow from it, so they survive the app being closed.
nonisolated struct CookSessionState: Codable, Hashable, Sendable {
    var payload: CookPayload
    var startedAt: Int64
    /// In the plan's order. A deleted account leaves a placeholder, so nobody's steps move.
    var cooks: [String]
    var me: String
    var names: [String: String] = [:]
    var offProject: Set<String> = []
    var projectID: UUID? = nil
    var sessionID: String? = nil
    var canTap = true
    /// The server's taps on a shared session; this device's own on a session alone.
    var events: [CookEvent] = []
    var queue: [CookQueuedTap] = []
    var lastSeq = 0
    var anchor: CookAnchor
    /// When the server's session ends by itself; nil alone.
    var expiresAt: Int64? = nil
    /// Alone, step by step: the step on screen, so that closing the app doesn't lose the place.
    var shown: String? = nil

    var isShared: Bool { projectID != nil }
    /// False: a step has no time or the steps can't be put in order, so they are only listed and ticked off.
    var isScheduled: Bool { payload.isComplete && CookPlan.validate(input) == nil }
    /// Alone, one step after another, at the cook's own pace.
    var isStepByStep: Bool { !isShared && !isScheduled }

    /// What `CookPlan` is given. Without a schedule, the missing answers are stand-ins that are never shown: no timer is
    /// offered for such a step (`isTimed`) and nothing is planned.
    var input: CookPlan.Input {
        let complete = payload.isComplete
        let steps = payload.steps.enumerated().map { index, step in
            CookPlan.Step(id: step.id, dish: payload.dishTitle(step.dish), minutes: step.minutes ?? 1,
                          handsOn: step.handsOn ?? true,
                          after: complete ? step.after : (index == 0 ? [] : [payload.steps[index - 1].id]),
                          equipment: complete ? step.equipment : [])
        }
        return CookPlan.Input(steps: steps, cooks: cooks, equipment: payload.equipment, serveAt: payload.serveAt,
                              notBefore: startedAt)
    }

    var plan: CookPlan.Plan {
        if payload.isComplete, case .success(let plan) = CookPlan.plan(input) { return plan }
        return CookPlan.Plan(steps: [], start: startedAt, finish: startedAt, lateBy: 0)
    }

    var allEvents: [CookPlan.Event] {
        let stored = events.compactMap { event in
            event.planKind.map { CookPlan.Event(kind: $0, step: event.step, at: event.at, by: event.by ?? "") }
        }
        let queued = queue.compactMap { tap in
            CookPlan.EventKind(wire: tap.kind).map { CookPlan.Event(kind: $0, step: tap.step, at: tap.at, by: me) }
        }
        return stored + queued
    }

    func live(plan: CookPlan.Plan, now: Int64) -> CookPlan.Live {
        CookPlan.live(input, plan: plan, events: allEvents, now: now)
    }

    /// Whether a step runs a timer. Without a schedule, only one whose time is known.
    func isTimed(_ step: String) -> Bool { payload.steps.first { $0.id == step }?.minutes != nil }

    /// Over: 12 hours after the serving time, as the server ends a shared one.
    func isExpired(now: Int64) -> Bool { now >= (expiresAt ?? max(payload.serveAt, startedAt) + 12 * 3600) }

    /// A tap's time on this phone: now, and after whatever it has of that step, so the replay keeps the order tapped.
    func stamp(step: String, now: Int64) -> Int64 {
        let last = (events.filter { $0.step == step }.map(\.at) + queue.filter { $0.step == step }.map(\.at)).max()
        return max(now, (last ?? now - 1) + 1)
    }

    /// Whether `kind` would change anything, so a second tap on a button is nothing.
    static func allows(_ kind: CookPlan.EventKind, _ status: CookPlan.Status) -> Bool {
        switch kind {
        case .started: status == .ready || status == .blocked
        case .paused: status == .running
        case .resumed: status == .paused
        case .finished: status != .done
        case .reopened: status == .done
        }
    }

    /// The name to show for a cook or for who tapped.
    func name(_ id: String?) -> String {
        guard let id, !id.isEmpty else { return CookingText.someone }
        if id == me { return CookingText.you }
        return names[id] ?? CookingText.someone
    }

    /// Equipment a step would need while running or paused steps already hold it.
    func clashes(starting step: String, live: CookPlan.Live) -> [String] {
        guard let wanted = payload.steps.first(where: { $0.id == step }) else { return [] }
        let busy = Set(live.steps.filter { $0.id != step && ($0.status == .running || $0.status == .paused) }.map(\.id))
        let held = payload.steps.filter { busy.contains($0.id) }.flatMap(\.equipment)
        return Set(wanted.equipment).filter { name in
            let units = wanted.equipment.filter { $0 == name }.count + held.filter { $0 == name }.count
            return units > payload.equipment[name, default: 0]
        }.sorted()
    }

    /// How long `step`'s timer is once made `change` minutes longer or shorter. One already started keeps at least a minute
    /// to go.
    func timer(_ step: CookPlan.StepState, changedBy change: Int) -> Int {
        let minutes = payload.steps.first { $0.id == step.id }?.minutes ?? 0
        let isStarted = step.status == .running || step.status == .paused
        let change = isStarted ? max(change, -Int(max(0, (step.remaining ?? 0) - 60) / 60)) : change
        return min(max(1, minutes + change), CookPlan.maxMinutes)
    }

    /// The step to show large: the one picked, else what this cook has in hand or should do next, else whatever is open.
    func focus(live: CookPlan.Live, picked: String?) -> String? {
        for step in [picked, isStepByStep ? shown : nil] {
            if let step, payload.steps.contains(where: { $0.id == step }) { return step }
        }
        let mine = live.cooks.first { $0.id == me }
        if let step = mine?.current ?? mine?.next ?? live.readyWaiting.first { return step }
        // Something to do before someone else's timer.
        return (live.steps.first { $0.status == .ready } ?? live.steps.first { $0.status == .running }
            ?? live.steps.first { $0.status == .paused } ?? live.steps.first { $0.status == .blocked })?.id
    }

    /// The open step to show after `step`: this cook's in planned order, else any.
    func upNext(after step: String?, live: CookPlan.Live, plan: CookPlan.Plan) -> String? {
        let starts = Dictionary(plan.steps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let open = live.steps.enumerated().filter { $0.element.id != step && ($0.element.status == .ready || $0.element.status == .blocked) }
            .sorted { a, b in
                let x = starts[a.element.id]?.start ?? 0, y = starts[b.element.id]?.start ?? 0
                return x != y ? x < y : a.offset < b.offset
            }.map(\.element.id)
        return open.first { starts[$0]?.cook == me } ?? open.first
    }
}

// MARK: - Notifications

/// A timer's alert. It says which timer it was (the owner, 25 December 2026), as the cook may be on another step by then.
nonisolated struct CookAlert: Hashable, Sendable {
    let id: String
    let seconds: Int64
    let title: String
    let body: String

    static let prefix = "clearlist.cook."
    static let max = 20

    /// The alerts that should be pending: one for each running timer with time left. None for someone only watching.
    static func wanted(_ state: CookSessionState?, now: Int64) -> [CookAlert] {
        guard let state, state.canTap, !state.isExpired(now: now) else { return [] }
        return state.live(plan: state.plan, now: now).steps
            .filter { $0.status == .running && state.isTimed($0.id) && ($0.remaining ?? 0) > 0 }
            .compactMap { now in
                state.payload.steps.first { $0.id == now.id }.map { step in
                    CookAlert(id: prefix + step.id, seconds: now.remaining ?? 0,
                              title: "Time's up: \(CookingText.label(step.text, minutes: step.minutes))",
                              body: CookingText.alertBody(state.payload.dishTitle(step.dish)))
                }
            }
            .sorted { $0.seconds != $1.seconds ? $0.seconds < $1.seconds : $0.id < $1.id }
            .prefix(max).map { $0 }
    }
}

// MARK: - The wire

/// What `clearlist_cook_start` and `_sync` answer (§16.6).
nonisolated struct CookReply: Decodable, Hashable, Sendable {
    nonisolated struct Cook: Decodable, Hashable, Sendable {
        var id: String?
        var onProject: Bool
    }

    var sessionId: String?
    var now: Int64
    var startedAt: Int64?
    var expiresAt: Int64?
    var endedAt: Int64?
    /// Only when `p_after` was 0.
    var plan: String?
    var cooks: [Cook]?
    var events: [CookEvent]?

    private enum CodingKeys: String, CodingKey { case sessionId, now, startedAt, expiresAt, endedAt, plan, cooks, events }

    static func decode(_ data: Data) -> CookReply? { try? JSONDecoder().decode(CookReply.self, from: data) }

    /// Cooks as `CookPlan` takes them: a distinct placeholder for each null id.
    var cookIDs: [String] {
        (cooks ?? []).enumerated().map { $1.id?.lowercased() ?? "gone-\($0)" }
    }
}

nonisolated extension CookEvent {
    private enum CodingKeys: String, CodingKey { case id, kind, step, at, by, seq }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id).lowercased()
        kind = try c.decode(String.self, forKey: .kind)
        step = try c.decode(String.self, forKey: .step)
        at = try c.decode(Int64.self, forKey: .at)
        by = try c.decodeIfPresent(String.self, forKey: .by)?.lowercased()
        seq = try c.decodeIfPresent(Int.self, forKey: .seq) ?? 0
    }
}

/// A call that didn't give a session (§16.7).
nonisolated enum CookRefusal: Error, Hashable, Sendable {
    /// Not on the project, or it is gone: drop the queue and the local copy.
    case forbidden
    /// A viewer: drop the queue and go on watching.
    case readOnly
    /// The server has no cooking together yet.
    case unavailable
    case notAProject, notACook, tooMany, invalid
    /// No answer, signed out, or "try again later": keep the queue.
    case offline

    static func from(status: Int, data: Data) -> CookRefusal {
        let body = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        if status == 404, body?["code"] as? String == "PGRST202" { return .unavailable }
        switch body?["hint"] as? String {
        case "forbidden": return .forbidden
        case "read_only": return .readOnly
        case "not_a_project": return .notAProject
        case "not_a_cook": return .notACook
        case "too_many": return .tooMany
        case "invalid_request": return .invalid
        default: return .offline
        }
    }

    var message: String {
        switch self {
        case .forbidden: CookingText.removed
        case .readOnly: CookingText.viewerNow
        case .unavailable: "Cooking together isn't available yet. You can still cook on this phone."
        case .notAProject: "Cooking together needs a shared project."
        case .notACook: "Someone chosen to cook can no longer edit this project. Try again."
        case .tooMany: "That's too many for today. Try again tomorrow, or cook on this phone."
        case .invalid: "These recipes are too long to cook together. You can still cook on this phone."
        case .offline: "Couldn't reach ClearList. Check your connection and try again."
        }
    }
}

// MARK: - Words

/// Everything cooking says. Time passing never says anything about the food: only a person knows that.
nonisolated enum CookingText {
    static let start = "Start Cooking"
    static let together = "Cook Together"
    static let stepByStep = "Cook Step by Step"
    static let startStep = "Start Timer"
    static let startNoTimer = "Start"
    static let startAnyway = "Start Anyway"
    static let done = "Done"
    static let pause = "Pause"
    static let resume = "Resume"
    static let notDone = "Not Done"
    static let end = "End Cooking"
    static let endForAll = "End for Everyone"
    static let you = "You"
    static let someone = "Someone"
    static let timeUp = "Time's up. Check the food."
    static let allDone = "Every step is marked done."
    static let seenByAll = "Everyone on this project sees the steps and ingredients."
    static let removed = "You're no longer on this project, so cooking has stopped here. Taps that hadn't been sent were discarded."
    static let viewerNow = "You can now only watch. Taps that hadn't been sent were discarded."
    static let watching = "You're watching. Only people who can edit the project can tap."
    static let offline = "Not up to date. Your taps are saved here and sent when you're back online."
    static let offlineWatching = "Not up to date. Reconnect to see the latest."
    static let ended = "This cooking session has ended."
    static let noSchedule = "Some steps have no time, so there is no schedule. You can still cook step by step."
    static let badPlan = "These steps can't be put into a schedule. You can still cook step by step."

    static func alertBody(_ dish: String) -> String { dish.isEmpty ? "Check the food." : "\(dish). Check the food." }

    static let maxLabel = 60

    /// What a timer is for, short enough for an alert: the step's words up to the time they give, without it ("Simmer the
    /// sauce" from "Simmer the sauce for 10 minutes, then stir"). The sentence whose time is `minutes`, else the first.
    static func label(_ text: String, minutes: Int?) -> String {
        let sentences = text.split(whereSeparator: { ".!?\n".contains($0) }).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        let timed = sentences.first { sentence in RecipeReading.durations(sentence).contains { $0.high == minutes } }
        var label = timed ?? sentences.first ?? text.trimmingCharacters(in: .whitespacesAndNewlines)
        if timed != nil, let time = RecipeReading.durations(label).first(where: { $0.high == minutes }), let found = label.range(of: time.text) {
            var words = label[..<found.lowerBound].split(separator: " ").map(String.init)
            while let last = words.last, joining.contains(last.lowercased()) { words.removeLast() }
            // "After 5 minutes, add the garlic" says nothing before the time.
            if words.count > 1 || words.first.map({ !["after", "in", "within", "every"].contains($0.lowercased()) }) == true {
                label = words.joined(separator: " ")
            }
        }
        while let last = label.last, ",;: ".contains(last) { label.removeLast() }
        guard label.count > maxLabel else { return label }
        let cut = label.prefix(maxLabel)
        return (cut.lastIndex(of: " ").map { String(cut[..<$0]) } ?? String(cut)) + "…"
    }

    private static let joining: Set<String> = ["for", "about", "around", "another", "a", "further", "at", "least", "up", "to", "roughly",
                                               "approximately", "over", "and"]

    static func status(_ status: CookPlan.Status) -> String {
        switch status {
        case .blocked: "Waits for an earlier step"
        case .ready: "Can start"
        case .running: "Timer running"
        case .paused: "Paused"
        case .done: "Done"
        }
    }

    /// "4:05", "1:02:00".
    static func clock(_ seconds: Int64) -> String {
        let s = Swift.max(0, seconds)
        let tail = String(format: "%02d", s % 60)
        return s >= 3600 ? "\(s / 3600):\(String(format: "%02d", s / 60 % 60)):\(tail)" : "\(s / 60):\(tail)"
    }

    /// For VoiceOver: whole minutes, so a focused timer isn't read every second.
    static func spoken(_ seconds: Int64) -> String {
        if seconds < 60 { return "under a minute left" }
        return "about \(duration((seconds + 59) / 60 * 60)) left"
    }

    /// "1 hour 5 minutes", rounded up to a minute.
    static func duration(_ seconds: Int64) -> String {
        let minutes = (Swift.max(0, seconds) + 59) / 60
        let h = minutes / 60, m = minutes % 60
        var parts: [String] = []
        if h > 0 { parts.append(h == 1 ? "1 hour" : "\(h) hours") }
        if m > 0 || h == 0 { parts.append(m == 1 ? "1 minute" : "\(m) minutes") }
        return parts.joined(separator: " ")
    }

    /// "The oven is used by 3 steps, so they take turns." for what more than one step wants at once.
    static func sharing(_ payload: CookPayload) -> [String] {
        payload.equipment.keys.sorted().compactMap { name in
            let uses = payload.steps.filter { $0.equipment.contains(name) }.count
            let count = payload.equipment[name, default: 0]
            guard uses > count else { return nil }
            return "\(uses) steps need the \(name) and there \(count == 1 ? "is 1" : "are \(count)"), so some take turns."
        }
    }

    static func problem(_ failure: CookPlan.Failure, _ payload: CookPayload) -> String {
        switch failure {
        case .impossibleEquipment(_, let name): "A step needs more of the \(name) than you have."
        case .tooManySteps: "There are more than \(CookPlan.maxSteps) steps."
        case .cycle: "Some steps wait for each other."
        default: "Some steps don't say clearly what they wait for."
        }
    }
}
