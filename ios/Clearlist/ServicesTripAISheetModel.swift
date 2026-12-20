//
//  ServicesTripAISheetModel.swift
//  Clearlist
//
//  The Suggest Itinerary sheet's state machine (AI trips I3; the rules are pure, in `UtilitiesTripAISheet.swift`).
//  `step` goes `.scope` → `.consent` → `.questions` → `.progress` → `.done`, and the model never reaches
//  `.questions` before the server has recorded a consent for the run (`consentGiven`), so the questions request
//  (which carries a local trip's snapshot) can't go out first. Every request goes through `TripAIStore.perform`.
//
//  • A person who already allowed this trip "always", or whose own questionnaire still holds a consent in force,
//    skips the consent step; "always" sends the consent op quietly (a run needs one).
//  • Another admin's live run shows as progress with no way to start one (`runner`); Cancel Generation works for
//    any admin.
//  • Closing the sheet during the questions cancels the questionnaire, so it doesn't block the trip's other admins.
//

import Foundation
import Observation

@MainActor @Observable
final class TripAISheetModel {
    /// How often the progress step reads the state (the store's own 30 s poll runs on top of it).
    nonisolated static let progressInterval: Duration = .seconds(4)

    let trip: UUID
    let openedAtStop: UUID?
    @ObservationIgnored let store: TripAIStore
    @ObservationIgnored private let makeSnapshot: @MainActor () -> TripAISnapshot.Snapshot
    @ObservationIgnored private let hasUnsent: @MainActor () -> Bool
    @ObservationIgnored private let memberName: (UUID) -> String?
    @ObservationIgnored private let now: () -> Date
    @ObservationIgnored var pollInterval: Duration = TripAISheetModel.progressInterval

    private(set) var snapshot: TripAISnapshot.Snapshot
    private(set) var planner: TripAIScopePlanner
    private(set) var waitingToSync: Bool

    var step: TripAISheetStep = .scope
    var kind: TripAIScopeKind
    var day: String?
    var selectedDays: Set<String> = []

    private(set) var runID: UUID?
    private(set) var consentGiven = false
    private(set) var questions: TripAIQuestions?
    var answers = TripAIPreferenceDraft()
    var replace = false
    /// Stops the server named in `trip_incomplete`.
    private(set) var incompleteFromServer: [UUID] = []
    private(set) var result: TripAIRunResult?
    private(set) var failure: String?
    private(set) var working = false
    /// Another admin's live run (their account id), when there is one.
    private(set) var runner: UUID?
    @ObservationIgnored private var lastGenerate: (preferences: TripAIPreferences, replaceIds: [UUID])?

    init(trip: UUID, openedAtStop: UUID? = nil, store: TripAIStore? = nil,
         snapshot makeSnapshot: @escaping @MainActor () -> TripAISnapshot.Snapshot,
         hasUnsent: @escaping @MainActor () -> Bool = { false },
         memberName: @escaping (UUID) -> String? = { _ in nil },
         now: @escaping () -> Date = Date.init) {
        self.trip = trip
        self.openedAtStop = openedAtStop
        self.store = store ?? .shared
        self.makeSnapshot = makeSnapshot
        self.hasUnsent = hasUnsent
        self.memberName = memberName
        self.now = now
        let snap = makeSnapshot()
        snapshot = snap
        let planner = TripAIScopePlanner(trip: trip, snapshot: snap)
        self.planner = planner
        waitingToSync = hasUnsent()
        let atStop = openedAtStop != nil && openedAtStop != trip
        kind = atStop ? .thisStop : (planner.wholeTripFits ? .wholeTrip : .selectedDays)
        day = planner.tripDays.first
        applyEntry()
    }

    // MARK: Reading

    var state: TripAIState? { store.state(for: trip) }

    var scopeKinds: [TripAIScopeKind] { planner.kinds(openedAtStop: openedAtStop) }

    var scopeResult: Result<TripAIScope, TripAIScopeProblem> {
        planner.resolve(kind, stop: openedAtStop, day: day, selected: selectedDays)
    }

    var scope: TripAIScope? { try? scopeResult.get() }

    var problem: TripAIScopeProblem? {
        if case .failure(let problem) = scopeResult { return problem }
        return nil
    }

    /// The stops to fix: the server's `trip_incomplete` ones, else the ones the scope itself lacks dates for.
    var incompleteStops: [UUID] {
        if !incompleteFromServer.isEmpty { return incompleteFromServer }
        if case .incomplete(let ids)? = problem { return ids }
        return []
    }

    var canContinue: Bool { scope != nil && !waitingToSync && !working }

    /// The drafts the new run would replace, for the scope chosen.
    var replacements: [TripAISuggestion] {
        scope.map { TripAIRegenerate.replaceable(in: state, scope: $0) } ?? []
    }

    var needsConsent: Bool { TripAISheetStep.needsConsentStep(state: state, now: now()) }

    /// "Sam is generating suggestions" (or the nameless words).
    var otherRunText: String {
        runner.flatMap(memberName).map(TripAIText.someoneIsGenerating) ?? TripAIText.someoneElseIsGenerating
    }

    /// The trip as it stands now (also after the person fixed a stop): the days, the stops and the sync state.
    func refreshTrip() {
        snapshot = makeSnapshot()
        planner = TripAIScopePlanner(trip: trip, snapshot: snapshot)
        waitingToSync = hasUnsent()
        incompleteFromServer = []
        if kind == .wholeTrip, !planner.wholeTripFits, planner.tripDays.count > TripAITaxonomy.maxScopeDays { kind = .selectedDays }
        if day == nil || !planner.tripDays.contains(day ?? "") { day = planner.tripDays.first }
        selectedDays.formIntersection(planner.tripDays)
    }

    /// Only whether the trip's changes have reached the server (the scope step checks this every couple of seconds).
    func refreshSync() { waitingToSync = hasUnsent() }

    /// "Selected Days": add or take away a day (at most 7).
    func toggle(day: String) {
        if selectedDays.contains(day) { selectedDays.remove(day) } else if planner.canSelect(day, in: selectedDays) { selectedDays.insert(day) }
    }

    // MARK: Moving on

    /// The scope step's Next.
    func next() async {
        guard step == .scope, let scope, !waitingToSync, !working else { return }
        failure = nil
        incompleteFromServer = []
        if needsConsent {
            step = .consent
            return
        }
        if let open = TripAISheetStep.openQuestionnaire(state ?? emptyState, now: now()) {
            runID = open.id
            consentGiven = true
            await askQuestions(scope)
        } else {
            await record(.always, scope: scope)
        }
    }

    /// Allow Once / Always Allow for This Trip.
    func allow(_ mode: TripAIConsentMode) async {
        guard step == .consent, let scope, !working else { return }
        failure = nil
        await record(mode, scope: scope)
    }

    private var emptyState: TripAIState { TripAIState(tripId: trip, mode: .local, ownerId: UUID(), serverTime: now()) }

    /// Records the consent (which opens the run), then asks for the questions.
    private func record(_ mode: TripAIConsentMode, scope: TripAIScope) async {
        working = true
        defer { working = false }
        guard await store.perform(.consent(mode), trip: trip) != nil else { return fail() }
        guard let run = state?.run, run.mine, run.statusValue == .questions else { return fail() }
        runID = run.id
        consentGiven = true
        await askQuestions(scope)
    }

    private func askQuestions(_ scope: TripAIScope) async {
        // Never before a consent recorded for this run.
        guard consentGiven, let runID else { return }
        working = true
        defer { working = false }
        let snapshot = makeSnapshot
        let outcome = await store.perform(.questions(run: runID, scope: scope), trip: trip, localSnapshot: { snapshot().json })
        guard let found = outcome?.questions else { return fail() }
        questions = found
        answers.restrict(to: found)
        step = .questions
    }

    /// Generate Suggestions.
    func generate() async {
        guard step == .questions, consentGiven, let runID, scope != nil, answers.canGenerate, !working else { return }
        failure = nil
        let preferences = answers.preferences
        let ids = replace ? replacements.map(\.id) : []
        working = true
        defer { working = false }
        let snapshot = makeSnapshot
        let outcome = await store.perform(.generate(run: runID, preferences: preferences, replaceIds: ids), trip: trip,
                                          localSnapshot: { snapshot().json })
        guard outcome != nil else { return fail() }
        lastGenerate = (preferences, ids)
        result = nil
        step = .progress
        syncFromState()
    }

    /// Cancel Generation (the caller's own run or another admin's).
    func cancelGeneration() async {
        guard step == .progress, !working, let id = runID ?? state?.run?.id else { return }
        working = true
        defer { working = false }
        guard await store.perform(.cancel(run: id), trip: trip) != nil else { return fail() }
        syncFromState(cancelled: true)
    }

    /// The sheet closes: a questionnaire nobody will answer stops blocking the trip's other admins.
    func abandon() async {
        guard step == .questions || step == .consent, consentGiven, let id = runID else { return }
        _ = await store.perform(.cancel(run: id), trip: trip)
    }

    /// Try Again after a failed run: the same answers when this sheet has them and the consent still holds, else from
    /// the start.
    func retry() async {
        guard step == .done, case .failed? = result else { return }
        guard let lastGenerate, consentGiven, let runID else { return restart() }
        working = true
        defer { working = false }
        let snapshot = makeSnapshot
        let outcome = await store.perform(.generate(run: runID, preferences: lastGenerate.preferences, replaceIds: lastGenerate.replaceIds),
                                          trip: trip, localSnapshot: { snapshot().json })
        guard outcome != nil else {
            if case .consentRequired? = store.error(trip) { restart() }
            return fail()
        }
        result = nil
        step = .progress
        syncFromState()
    }

    /// Back to the scope with nothing carried over.
    func restart() {
        step = .scope
        runID = nil
        consentGiven = false
        questions = nil
        result = nil
        lastGenerate = nil
        runner = nil
        refreshTrip()
        applyEntry()
    }

    // MARK: Progress

    /// Reads the state again and follows the run (the progress step's loop).
    func poll() async {
        await store.refresh(trip: trip)
        syncFromState()
    }

    /// The progress step's loop: reads the state until the run ends or the step changes.
    func watch() async {
        while step == .progress, !Task.isCancelled {
            guard (try? await Task.sleep(for: pollInterval)) != nil else { return }
            await poll()
        }
    }

    private func applyEntry() {
        switch TripAISheetEntry.of(state) {
        case .start:
            runner = nil
        case .mine(let run):
            runner = nil
            runID = run.id
            consentGiven = true
            step = .progress
        case .someoneElse(let who, _):
            runner = who
            step = .progress
        }
    }

    /// Follows the held state on the progress step: a ready run ends in `.done` with what it made; another
    /// admin's run that has ended returns to the scope.
    private func syncFromState(cancelled: Bool = false) {
        guard step == .progress else { return }
        let run = state?.run
        if runner != nil {
            if let run, run.statusValue == .generating || run.statusValue == .questions, !run.mine { return }
            runner = nil
            restart()
            return
        }
        guard let run, run.id == runID else {
            if cancelled { result = .cancelled; step = .done }
            return
        }
        switch run.statusValue {
        case .generating, .questions, nil:
            return
        case .ready:
            let fresh = (state?.suggestions ?? []).filter { $0.statusValue == .suggested && $0.createdAt >= run.createdAt }
            result = .ready(count: fresh.count)
        case .cancelled:
            result = .cancelled
        case .failed:
            result = .failed(TripAIText.runError(run.error))
        case .expired:
            result = .failed(TripAIText.runError("consent_revoked"))
        }
        step = .done
    }

    private func fail() {
        let error = store.error(trip)
        failure = error?.message ?? TripAIText.tryAgain
        switch error {
        case .tripIncomplete(let ids)?:
            incompleteFromServer = ids
            step = .scope
        case .consentRequired?, .scopeInvalid?, .runNotFound?:
            restart()
            failure = error?.message
        case .runActive?:
            applyEntry()
        case .tripChanged?:
            refreshTrip()
        default:
            // A questions request that failed after the consent went through: back to the scope, where Next
            // picks the same questionnaire up.
            if step == .consent, consentGiven { step = .scope }
        }
    }
}
