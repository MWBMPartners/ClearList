//
//  UtilitiesTripAISheet.swift
//  Clearlist
//
//  The rules of the Suggest Itinerary sheet and of the trip-admin rows (AI trips I3), pure so the tests pass plain
//  values in. No SwiftUI and no store. Android: `core/features-logic` (`TripAiSheetViewModelTest`,
//  `TripAdminRowsTest`).
//
//  • STEPS. `.scope` → `.consent` (skipped while the trip's consent is "always", or this run's consent is still in
//    force) → `.questions` → `.progress` → `.done`. The sheet never reaches `.questions` before consent: the model
//    gets there only after the server accepted a consent for the run.
//  • SCOPE. What a run reads: the planning stops of the chosen part of the trip (the stops with no stop below
//    them), at most 10, and at most 7 days. A stop without dates can't be planned: it is named so it can be
//    fixed. The days are the snapshot's own (`TripAISnapshot.Node.startDate…endDate`, in the stop's zone), so the
//    app and the server agree on them.
//  • PREFERENCES. Every control stays inside the bounds of §3.3, so the server's `invalid_preferences` can't
//    happen from the form.
//  • ADMINS. Which badge and which actions a member's row shows, by the viewer's role.
//

import Foundation

// MARK: - Steps

nonisolated enum TripAISheetStep: Equatable, Sendable {
    case scope, consent, questions, progress, done

    /// Whether the sheet asks for consent after the scope: not while the trip's consent is "always", nor while an
    /// earlier questionnaire of this person still holds a consent in force.
    static func needsConsentStep(state: TripAIState?, now: Date) -> Bool {
        guard let state else { return true }
        if state.consent.always { return false }
        return openQuestionnaire(state, now: now) == nil
    }

    /// The caller's own questionnaire whose consent is still in force (`consentExpiresAt` is only there for the
    /// caller's run).
    static func openQuestionnaire(_ state: TripAIState, now: Date) -> TripAIRun? {
        guard let run = state.run, run.mine, run.statusValue == .questions,
              let until = run.consentExpiresAt, until > now else { return nil }
        return run
    }
}

/// What the sheet starts as, from the trip's held state.
nonisolated enum TripAISheetEntry: Equatable, Sendable {
    /// Nothing is running: choose a scope.
    case start
    /// The caller's own generation is running (started on another device, or before the sheet was closed).
    case mine(TripAIRun)
    /// Another admin's run is live: the sheet shows it, with no Generate button.
    case someoneElse(runner: UUID, TripAIRun)

    static func of(_ state: TripAIState?) -> TripAISheetEntry {
        guard let run = state?.run else { return .start }
        switch run.statusValue {
        case .generating: return run.mine ? .mine(run) : .someoneElse(runner: run.requestedBy, run)
        case .questions: return run.mine ? .start : .someoneElse(runner: run.requestedBy, run)
        default: return .start
        }
    }
}

/// How a finished run reads in `.done`.
nonisolated enum TripAIRunResult: Equatable, Sendable {
    case ready(count: Int)
    case cancelled
    case failed(String)
}

// MARK: - Scope

nonisolated enum TripAIScopeKind: String, CaseIterable, Identifiable, Sendable {
    case wholeTrip, thisStop, thisDay, selectedDays

    var id: String { rawValue }

    var title: String {
        switch self {
        case .wholeTrip: return TripAIText.scopeWholeTrip
        case .thisStop: return TripAIText.scopeThisStop
        case .thisDay: return TripAIText.scopeThisDay
        case .selectedDays: return TripAIText.scopeSelectedDays
        }
    }
}

nonisolated enum TripAIScopeProblem: Error, Equatable, Sendable {
    /// More than 7 days.
    case tooManyDays(Int)
    /// More than 10 stops.
    case tooManyStops(Int)
    /// Nothing with dates to plan.
    case noDays
    /// Stops in scope without dates (or a place to read them in): they have to be fixed first.
    case incomplete([UUID])
    /// "Selected Days" with no day chosen.
    case nothingChosen
}

/// The planning stops and days of one trip's snapshot, and what each scope choice resolves to.
nonisolated struct TripAIScopePlanner: Equatable, Sendable {
    let trip: UUID
    let nodes: [TripAISnapshot.Node]

    init(trip: UUID, snapshot: TripAISnapshot.Snapshot) {
        self.trip = trip
        self.nodes = snapshot.nodes
    }

    private var byID: [UUID: TripAISnapshot.Node] { Dictionary(nodes.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first }) }

    func name(of id: UUID) -> String { byID[id]?.name ?? "" }

    /// The stops a run plans: nodes with nothing below them (the trip itself when it has no stops).
    var planningStops: [TripAISnapshot.Node] {
        let parents = Set(nodes.compactMap(\.parentId))
        return nodes.filter { !parents.contains($0.id) }
    }

    /// The planning stops at or below `id`.
    func planningStops(under id: UUID) -> [TripAISnapshot.Node] {
        var below: Set<UUID> = [id]
        var grew = true
        while grew {
            grew = false
            for node in nodes where node.parentId.map(below.contains) == true && below.insert(node.id).inserted { grew = true }
        }
        return planningStops.filter { below.contains($0.id) }
    }

    /// The days of a node: its first to its last date (`TripTime.dayLimit` at most); none without a start.
    func days(of node: TripAISnapshot.Node) -> [String] {
        guard let start = node.startDate, TripTime.parseDay(start) != nil else { return [] }
        let end = node.endDate.flatMap { TripTime.parseDay($0) != nil ? $0 : nil } ?? start
        var out: [String] = []
        var day = start
        while day <= end, out.count < TripTime.dayLimit {
            out.append(day)
            guard let next = TripTime.addingDays(1, to: day) else { break }
            day = next
        }
        return out
    }

    /// Every day the planning stops cover, sorted.
    var tripDays: [String] { Array(Set(planningStops.flatMap(days(of:)))).sorted() }

    /// The days a stop-scoped or whole-trip run covers.
    func days(of stops: [TripAISnapshot.Node]) -> [String] { Array(Set(stops.flatMap(days(of:)))).sorted() }

    /// Whether "Whole Trip" can be chosen at all: no more than 7 days and 10 stops.
    var wholeTripFits: Bool {
        let days = tripDays
        return !days.isEmpty && days.count <= TripAITaxonomy.maxScopeDays && planningStops.count <= TripAITaxonomy.maxScopeStops
    }

    /// The scope kinds on offer: "This Stop" only from a stop.
    func kinds(openedAtStop stop: UUID?) -> [TripAIScopeKind] {
        TripAIScopeKind.allCases.filter { $0 != .thisStop || (stop != nil && stop != trip) }
    }

    /// What a choice sends, or why it can't.
    func resolve(_ kind: TripAIScopeKind, stop: UUID?, day: String?, selected: Set<String>) -> Result<TripAIScope, TripAIScopeProblem> {
        switch kind {
        case .wholeTrip:
            return fromStops(planningStops)
        case .thisStop:
            guard let stop else { return .failure(.noDays) }
            return fromStops(planningStops(under: stop))
        case .thisDay:
            guard let day else { return .failure(.noDays) }
            return fromDays([day])
        case .selectedDays:
            guard !selected.isEmpty else { return .failure(.nothingChosen) }
            return fromDays(selected.sorted())
        }
    }

    private func fromStops(_ stops: [TripAISnapshot.Node]) -> Result<TripAIScope, TripAIScopeProblem> {
        let missing = stops.filter { days(of: $0).isEmpty }.map(\.id)
        guard missing.isEmpty else { return .failure(.incomplete(missing)) }
        let days = days(of: stops)
        guard !days.isEmpty else { return .failure(.noDays) }
        guard days.count <= TripAITaxonomy.maxScopeDays else { return .failure(.tooManyDays(days.count)) }
        guard stops.count <= TripAITaxonomy.maxScopeStops else { return .failure(.tooManyStops(stops.count)) }
        return .success(TripAIScope(listIds: stops.map(\.id), days: days))
    }

    private func fromDays(_ chosen: [String]) -> Result<TripAIScope, TripAIScopeProblem> {
        guard chosen.count <= TripAITaxonomy.maxScopeDays else { return .failure(.tooManyDays(chosen.count)) }
        let covering = planningStops.filter { stop in !Set(days(of: stop)).isDisjoint(with: chosen) }
        guard !covering.isEmpty else {
            // Days no stop has: stops without dates are the reason when there are any.
            let missing = planningStops.filter { days(of: $0).isEmpty }.map(\.id)
            return .failure(missing.isEmpty ? .noDays : .incomplete(missing))
        }
        guard covering.count <= TripAITaxonomy.maxScopeStops else { return .failure(.tooManyStops(covering.count)) }
        return .success(TripAIScope(listIds: covering.map(\.id), days: chosen))
    }

    /// Whether another day can be added to a "Selected Days" choice: at most 7, each a day the trip has.
    func canSelect(_ day: String, in selected: Set<String>) -> Bool {
        selected.contains(day) || selected.count < TripAITaxonomy.maxScopeDays
    }
}

// MARK: - Regenerating

nonisolated enum TripAIRegenerate {
    /// The suggested drafts a new run for `scope` would replace: still waiting for a decision, on a stop of the
    /// scope, untimed or on one of its days. Accepted drafts are plans now and are never replaced. At most 50
    /// (the server's `replaceIds` bound), oldest first.
    static func replaceable(in state: TripAIState?, scope: TripAIScope) -> [TripAISuggestion] {
        guard let state else { return [] }
        let stops = Set(scope.listIds), days = Set(scope.days)
        let drafts = state.suggestions.filter { draft in
            draft.statusValue == .suggested && stops.contains(draft.listId) && (draft.dayDate.map(days.contains) ?? true)
        }
        return Array(drafts.sorted { ($0.createdAt, $0.id.uuidString) < ($1.createdAt, $1.id.uuidString) }.prefix(TripAITaxonomy.maxReplaceIDs))
    }
}

// MARK: - Questions

/// The form's answers, kept inside the server's bounds by construction (`preferences.isValid`).
nonisolated struct TripAIPreferenceDraft: Equatable, Sendable {
    var interests: Set<String> = []
    var transport: Set<String> = ["walk"]
    var pace = "balanced"
    var budget = "medium"
    private(set) var startHour = 9
    private(set) var endHour = 18
    private(set) var maxWalkMinutes = 60
    var avoid: Set<String> = []
    var children = false
    var stepFree = false
    var meals = false

    static let startHours = 6...20
    static let walkSteps = Array(stride(from: 0, through: 240, by: 15))
    /// The longest a day may run is from `startHour` to 23; the shortest is two hours.
    static func endHours(after start: Int) -> ClosedRange<Int> { (start + 2)...23 }

    var endHours: ClosedRange<Int> { Self.endHours(after: startHour) }

    mutating func setStartHour(_ hour: Int) {
        startHour = min(max(hour, Self.startHours.lowerBound), Self.startHours.upperBound)
        endHour = min(max(endHour, endHours.lowerBound), endHours.upperBound)
    }

    mutating func setEndHour(_ hour: Int) {
        endHour = min(max(hour, endHours.lowerBound), endHours.upperBound)
    }

    mutating func setMaxWalk(_ minutes: Int) {
        let stepped = (min(max(minutes, 0), 240) / 15) * 15
        maxWalkMinutes = stepped
    }

    /// Transport needs at least one way to get around.
    mutating func toggleTransport(_ id: String) {
        if transport.contains(id) {
            guard transport.count > 1 else { return }
            transport.remove(id)
        } else if TripAITaxonomy.transports.contains(id) {
            transport.insert(id)
        }
    }

    mutating func toggleInterest(_ id: String) {
        if interests.contains(id) { interests.remove(id) } else if TripAITaxonomy.interests.contains(id) { interests.insert(id) }
    }

    mutating func toggleAvoid(_ id: String) {
        if avoid.contains(id) { avoid.remove(id) } else if TripAITaxonomy.avoids.contains(id), avoid.count < 5 { avoid.insert(id) }
    }

    /// Drops an answer the server's questions no longer offer.
    mutating func restrict(to questions: TripAIQuestions) {
        interests.formIntersection(questions.interests)
        avoid.formIntersection(questions.avoid)
    }

    /// The wire form, each list in the taxonomy's order.
    var preferences: TripAIPreferences {
        TripAIPreferences(interests: TripAITaxonomy.interests.filter(interests.contains),
                          transport: TripAITaxonomy.transports.filter(transport.contains),
                          pace: pace, budget: budget, startHour: startHour, endHour: endHour,
                          maxWalkMinutes: maxWalkMinutes, avoid: TripAITaxonomy.avoids.filter(avoid.contains),
                          children: children, stepFree: stepFree, meals: meals)
    }

    /// At least one interest, and everything else is within bounds already.
    var canGenerate: Bool { preferences.isValid }
}

// MARK: - Admins

nonisolated enum TripAIAdminRules {
    enum Action: Equatable, Sendable {
        case make, remove, stepDown
    }

    /// The member rows' badges, actions and the privacy row show when the server has the feature and either the
    /// switch is on for this person or some admin already exists (so a switch turned off later keeps admins
    /// removable).
    static func shows(isAvailable: Bool?, state: TripAIState?) -> Bool {
        guard isAvailable == true, let state else { return false }
        return state.available || !delegatedAdmins(state).isEmpty
    }

    /// The admins other than the owner (who always is one).
    static func delegatedAdmins(_ state: TripAIState) -> [UUID] { state.adminIds.filter { $0 != state.ownerId } }

    static func isAdmin(_ userID: String, state: TripAIState) -> Bool {
        let id = userID.lowercased()
        return id == TripAIStamp.lower(state.ownerId) || state.adminIds.contains { TripAIStamp.lower($0) == id }
    }

    /// "Owner · Admin" for the owner, "Admin" for the others, nothing for a member who isn't one.
    static func badge(for userID: String, state: TripAIState) -> String? {
        if userID.lowercased() == TripAIStamp.lower(state.ownerId) { return TripAIText.ownerAdmin }
        return isAdmin(userID, state: state) ? TripAIText.admin : nil
    }

    /// What the viewer (`me`) can do to a member's row. The owner is never changed; an admin steps down on their
    /// own row; only the owner makes and removes the others; editors and viewers get nothing.
    static func actions(member userID: String, role: String, me: String?, state: TripAIState) -> [Action] {
        let member = userID.lowercased()
        guard member != TripAIStamp.lower(state.ownerId) else { return [] }
        let isMe = member == (me ?? "").lowercased()
        let admin = isAdmin(member, state: state)
        if isMe { return admin ? [.stepDown] : [] }
        // Only the owner appoints or removes admins (an admin only steps down).
        guard TripAIStamp.lower(state.ownerId) == (me ?? "").lowercased() else { return [] }
        if admin { return [.remove] }
        return state.available && (role == "editor" || role == "viewer") ? [.make] : []
    }

    static func title(_ action: Action) -> String {
        switch action {
        case .make: return TripAIText.makeTripAdmin
        case .remove: return TripAIText.removeAdmin
        case .stepDown: return TripAIText.stepDownAsAdmin
        }
    }

    /// The confirmation: its title and its message. Promoting a viewer says they'll also edit plans.
    static func confirmation(_ action: Action, name: String, role: String) -> (title: String, message: String) {
        switch action {
        case .make:
            let note = role == "viewer" ? " " + TripAIText.viewerBecomesEditor : ""
            return (TripAIText.makeAdminTitle(name), TripAIText.adminPowers + note)
        case .remove:
            return (TripAIText.removeAdminTitle(name), TripAIText.removeAdminNote)
        case .stepDown:
            return (TripAIText.stepDownTitle, TripAIText.stepDownNote)
        }
    }

    /// The "AI Planning Privacy" row: the caller's own permission for this trip, shown while it is "always".
    static func showsPrivacyRow(isAvailable: Bool?, state: TripAIState?) -> Bool {
        isAvailable == true && state?.consent.always == true
    }
}

// MARK: - The sparkle

nonisolated enum TripAISheetRules {
    /// Signed in, the server has the feature, the switch is on for this person and they can manage (owner or
    /// admin) a trip they can edit.
    static func showsSparkle(signedIn: Bool, isAvailable: Bool?, state: TripAIState?, readOnly: Bool) -> Bool {
        guard signedIn, !readOnly, isAvailable == true, let state else { return false }
        return state.available && state.canManage
    }

    /// The words under a scope that can't be chosen.
    static func message(for problem: TripAIScopeProblem) -> String {
        switch problem {
        case .tooManyDays: return TripAIText.scopeTooManyDays
        case .tooManyStops: return TripAIText.scopeTooManyStops
        case .noDays: return TripAIText.scopeNoDays
        case .incomplete: return TripAIText.fixStopsTitle
        case .nothingChosen: return TripAIText.scopeNothingChosen
        }
    }
}
