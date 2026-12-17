//
//  ServicesTripAIStore.swift
//  Clearlist
//
//  AI trip suggestions' state, per account and trip (AI trips I1; API_CONTRACT §3.22), modelled on
//  `ServicesSharedVotes.swift`: server state, not SwiftData.
//
//  • AVAILABILITY. Once per signed-in session the store asks the state RPC about the zero uuid: 200 (or a 403,
//    which only an existing function gives) means the server has the feature, 404 `PGRST202` means it doesn't
//    and every AI control stays hidden. An inconclusive answer is asked again.
//  • STATE. The last state of each trip is held and cached in `Library/Caches/trip-ai/<account>/<trip>.json`
//    (the state object as the server sent it, re-encoded), so a trip shows its suggestions offline. A reply older
//    than the one held (`serverTime`) is dropped, so a slow poll can't undo an action's answer.
//  • POLLING. A trip on screen is polled through the cheap state RPC (no realtime): every 30 s while a run is
//    generating or a poll is open, else every 120 s. One poller per trip however many screens ask, none for a
//    trip off screen, signed out, or on a server without the feature.
//  • ACTIONS. `perform` is online-only (a mutation never queues). It decides from the trip's held `state.mode`
//    whether the trip's snapshot goes: only a local trip's, only for `questions`, `generate`, `accept` and
//    `edit`, and the snapshot is built only then, so nothing leaves the device before consent (`consent` and
//    `cancel` carry none, whatever the mode). After a refusal the state is read again instead of retrying.
//  • LOCAL TRIPS. A fresh state of a local trip is handed to `onLocalState` (the screens apply accepted drafts
//    through `TripAILocalApply`).
//  • ACCOUNT. Sign-out, an account switch or an account's deletion drops every state, the cache and the
//    applied ledgers.
//

import Foundation
import Observation

/// How often a visible trip is polled.
nonisolated enum TripAIPolling {
    static let active: Duration = .seconds(30)
    static let idle: Duration = .seconds(120)

    /// 30 s while a run is generating or a poll is open on the trip, else 120 s.
    static func interval(for state: TripAIState?) -> Duration {
        guard let state else { return idle }
        return state.run?.isGenerating == true || state.polling ? active : idle
    }
}

/// What a person can ask of a trip's AI planning (everything the screens do except reading).
nonisolated enum TripAIAction: Equatable, Sendable {
    case vote(suggestion: UUID, revision: Int, value: TripAIVote?)
    case poll(suggestion: UUID, revision: Int, open: Bool)
    case discard([TripAIItem])
    case restore(suggestion: UUID, revision: Int)
    case revokeConsent
    case setAdmin(member: UUID, enabled: Bool)
    case consent(TripAIConsentMode)
    case questions(run: UUID, scope: TripAIScope)
    case generate(run: UUID, preferences: TripAIPreferences, replaceIds: [UUID])
    case cancel(run: UUID)
    case accept(items: [TripAIItem], acknowledgeChecks: Bool)
    case edit(suggestion: UUID, revision: Int, changes: TripAIChanges, acknowledgeChecks: Bool)

    /// The same request with the person's yes to unchecked places and travel times (`checks_required`, §3.30): only
    /// `accept` and `edit` carry it.
    var acknowledgingChecks: TripAIAction {
        switch self {
        case .accept(let items, _): return .accept(items: items, acknowledgeChecks: true)
        case .edit(let id, let revision, let changes, _): return .edit(suggestion: id, revision: revision, changes: changes, acknowledgeChecks: true)
        default: return self
        }
    }

    /// The ops that take the trip's snapshot when the trip is local (§3.30). `consent` and `cancel` never do.
    var takesSnapshot: Bool {
        switch self {
        case .questions, .generate, .accept, .edit: return true
        default: return false
        }
    }
}

/// What an action returned besides the state, which the store holds.
nonisolated struct TripAIOutcome: Equatable, Sendable {
    var questions: TripAIQuestions?
    /// Suggestion id → the new plan's id (`accept`).
    var acceptedItemIds: [UUID: UUID] = [:]
    var revoked: Bool?
    var admins: TripAIAdmins?
}

@MainActor @Observable
final class TripAIStore {
    static let shared = TripAIStore()

    /// Whether the server has the feature: nil until the probe answers (or after an inconclusive one).
    private(set) var isAvailable: Bool?
    /// The held state of each trip (from the server this session, or its cache).
    private(set) var states: [UUID: TripAIState] = [:]
    private(set) var busy: Set<UUID> = []
    private(set) var errors: [UUID: TripAIError] = [:]

    /// A fresh state of a local trip: the screens apply its accepted drafts (`TripAILocalApply`). Never called
    /// for a state read from the cache.
    @ObservationIgnored var onLocalState: (@MainActor (TripAIState) -> Void)?

    @ObservationIgnored private let supabase: SupabaseManager
    @ObservationIgnored private let cacheDirectory: URL
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let now: () -> Date
    @ObservationIgnored private let sleep: (Duration) async -> Bool
    @ObservationIgnored private var probeTask: Task<Void, Never>?
    @ObservationIgnored private var refreshing: Set<UUID> = []
    @ObservationIgnored private var visible: [UUID: Int] = [:]
    #if DEBUG
    @ObservationIgnored private var seededScope: String?
    @ObservationIgnored private var seededReplace: [UUID] = []
    #endif
    @ObservationIgnored private var pollers: [UUID: (token: UUID, task: Task<Void, Never>)] = [:]

    private convenience init() {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("trip-ai", isDirectory: true)
        self.init(supabase: .shared, cacheDirectory: caches)
    }

    /// `sleep` waits a duration and answers whether to go on (false once cancelled); tests pass their own to
    /// run the polling without waiting.
    init(supabase: SupabaseManager, cacheDirectory: URL, defaults: UserDefaults = .standard,
         now: @escaping () -> Date = Date.init,
         sleep: @escaping (Duration) async -> Bool = { duration in (try? await Task.sleep(for: duration)) != nil }) {
        self.supabase = supabase
        self.cacheDirectory = cacheDirectory
        self.defaults = defaults
        self.now = now
        self.sleep = sleep
    }

    private var client: TripAIClient { TripAIClient(supabase: supabase) }
    private var scope: String { supabase.accountScope }
    /// The account the applied ledgers belong to (a UI test's seeded one stands in for the signed-in one).
    var ledgerScope: String {
        #if DEBUG
        if let seededScope { return seededScope }
        #endif
        return scope
    }
    private var canRun: Bool { supabase.isAuthenticated && !supabase.hasPendingAccountDeletion }
    /// Whether the AI controls count the person as signed in (a UI test's seeded account stands in for one).
    var isSignedIn: Bool {
        #if DEBUG
        if seededScope != nil { return true }
        #endif
        return canRun
    }

    // MARK: Reading

    /// The trip's held state (nil before the first answer or a cached copy).
    func state(for trip: UUID) -> TripAIState? { states[trip] }

    /// Whether an action on the trip is waiting for the server.
    func isBusy(_ trip: UUID) -> Bool { busy.contains(trip) }

    /// The last action's refusal, until the next one starts.
    func error(_ trip: UUID) -> TripAIError? { errors[trip] }

    func clearError(_ trip: UUID) { errors[trip] = nil }

    // MARK: Availability

    /// Asks the server once per signed-in session whether it has the feature (again after an inconclusive answer).
    func probeIfNeeded() async {
        guard isAvailable == nil, canRun else { return }
        if let probeTask { return await probeTask.value }
        let lease = supabase.accountLease
        let task = Task { [weak self] in
            guard let self else { return }
            let answer = await self.client.probe()
            guard lease == self.supabase.accountLease else { return }
            self.isAvailable = answer
        }
        probeTask = task
        await task.value
        probeTask = nil
    }

    // MARK: Opening, reading and polling

    /// A trip's screen opened: its cached state shows at once when nothing is held, then it's read.
    func open(trip: UUID) async {
        loadCacheIfNeeded(trip)
        await probeIfNeeded()
        await refresh(trip: trip)
    }

    /// Reads the trip's state (also after a foreground or an action elsewhere). A failure keeps what's held:
    /// polling and opening are quiet about trouble.
    func refresh(trip: UUID) async {
        #if DEBUG
        if seededScope != nil { seededAdvance(trip); return }
        #endif
        guard canRun, isAvailable != false, !busy.contains(trip), refreshing.insert(trip).inserted else { return }
        defer { refreshing.remove(trip) }
        loadCacheIfNeeded(trip)
        do {
            try await fetchState(trip)
        } catch TripAIError.unavailable {
            isAvailable = false
        } catch {
            // Offline or refused: the held state stays.
        }
    }

    /// A screen of the trip appeared: one poller runs for the trip while any screen shows it.
    func startPolling(trip: UUID) {
        visible[trip, default: 0] += 1
        guard pollers[trip] == nil else { return }
        let token = UUID()
        pollers[trip] = (token, Task { [weak self] in await self?.pollLoop(trip, token: token) })
    }

    /// A screen of the trip went away: the poller stops with the last one.
    func stopPolling(trip: UUID) {
        let remaining = (visible[trip] ?? 1) - 1
        guard remaining <= 0 else { visible[trip] = remaining; return }
        visible[trip] = nil
        pollers[trip]?.task.cancel()
        pollers[trip] = nil
    }

    func isPolling(trip: UUID) -> Bool { pollers[trip] != nil }

    private func pollLoop(_ trip: UUID, token: UUID) async {
        defer { if pollers[trip]?.token == token { pollers[trip] = nil } }
        while !Task.isCancelled, canRun {
            await probeIfNeeded()
            if isAvailable == false { return }
            await refresh(trip: trip)
            guard await sleep(TripAIPolling.interval(for: states[trip])), !Task.isCancelled,
                  (visible[trip] ?? 0) > 0 else { return }
        }
    }

    private func fetchState(_ trip: UUID) async throws {
        let lease = supabase.accountLease
        let state = try await client.state(trip: trip)
        guard lease == supabase.accountLease else { throw TripAIError.cancelled }
        hold(state, for: trip)
    }

    // MARK: Acting

    /// Does `action` on `trip` and holds the state it returns. Nil when it didn't happen: the reason is
    /// `error(trip)` (offline, a refusal) or nothing at all (another action on the trip is under way, or no
    /// account). `localSnapshot` builds the trip's snapshot; it's called only for a local trip's `questions`,
    /// `generate`, `accept` or `edit`, after the trip's mode is known.
    @discardableResult
    func perform(_ action: TripAIAction, trip: UUID, localSnapshot: (@MainActor () -> [String: Any]?)? = nil) async -> TripAIOutcome? {
        #if DEBUG
        if seededScope != nil { return seededPerform(action, trip: trip) }
        #endif
        guard canRun, busy.insert(trip).inserted else { return nil }
        errors[trip] = nil
        defer { busy.remove(trip) }
        let lease = supabase.accountLease
        do {
            var snapshot: [String: Any]?
            if action.takesSnapshot {
                if states[trip] == nil { try await fetchState(trip) }
                guard let mode = states[trip]?.mode else { throw TripAIError.offline }
                if mode == .local {
                    guard let built = localSnapshot?() else { throw TripAIError.snapshotRequired }
                    snapshot = built
                }
            }
            let outcome = try await run(action, trip: trip, snapshot: snapshot)
            guard lease == supabase.accountLease else { return nil }
            return outcome
        } catch {
            guard lease == supabase.accountLease else { return nil }
            let failure = TripAIError.from(thrown: error)
            if failure == .cancelled { return nil }
            errors[trip] = failure
            if failure == .unavailable { isAvailable = false }
            if case .runActive(let other?) = failure { hold(other, for: trip) }
            if failure.refreshesState { try? await fetchState(trip) }
            return nil
        }
    }

    private func run(_ action: TripAIAction, trip: UUID, snapshot: [String: Any]?) async throws -> TripAIOutcome {
        var outcome = TripAIOutcome()
        switch action {
        case .vote(let suggestion, let revision, let value):
            merge(try await client.vote(suggestion: suggestion, revision: revision, value: value), into: trip)
        case .poll(let suggestion, let revision, let open):
            merge(try await client.poll(suggestion: suggestion, revision: revision, open: open), into: trip)
        case .discard(let items):
            hold(try await client.discard(items: items), for: trip)
        case .restore(let suggestion, let revision):
            hold(try await client.restore(suggestion: suggestion, revision: revision), for: trip)
        case .revokeConsent:
            outcome.revoked = try await client.revokeConsent(trip: trip)
            try? await fetchState(trip)
        case .setAdmin(let member, let enabled):
            outcome.admins = try await client.setAdmin(trip: trip, member: member, enabled: enabled)
            try? await fetchState(trip)
        case .consent(let mode):
            hold(try await client.consent(trip: trip, mode: mode), for: trip)
        case .questions(let run, let scope):
            let reply = try await client.questions(trip: trip, run: run, scope: scope, localSnapshot: snapshot)
            hold(reply.state, for: trip)
            outcome.questions = reply.questions
        case .generate(let run, let preferences, let replaceIds):
            hold(try await client.generate(trip: trip, run: run, preferences: preferences, replaceIds: replaceIds,
                                           localSnapshot: snapshot), for: trip)
        case .cancel(let run):
            hold(try await client.cancel(trip: trip, run: run), for: trip)
        case .accept(let items, let acknowledgeChecks):
            let reply = try await client.accept(trip: trip, items: items, acknowledgeChecks: acknowledgeChecks, localSnapshot: snapshot)
            hold(reply.state, for: trip)
            outcome.acceptedItemIds = reply.acceptedItemIds
        case .edit(let suggestion, let revision, let changes, let acknowledgeChecks):
            hold(try await client.edit(trip: trip, suggestion: suggestion, revision: revision, changes: changes,
                                       acknowledgeChecks: acknowledgeChecks, localSnapshot: snapshot), for: trip)
        }
        return outcome
    }

    /// A vote's or a poll's reply is one Suggestion: it takes its place in the held state.
    private func merge(_ draft: TripAISuggestion, into trip: UUID) {
        guard let held = states[trip] else { return }
        states[trip] = held.replacing(draft)
        writeCache(trip)
    }

    /// Holds a state from the server unless it's older than the one held.
    private func hold(_ new: TripAIState, for trip: UUID) {
        guard new.tripId == trip else { return }
        if let old = states[trip], new.serverTime < old.serverTime { return }
        states[trip] = new
        writeCache(trip)
        if new.mode == .local { onLocalState?(new) }
    }

    // MARK: Cache

    private func cacheURL(_ trip: UUID) -> URL {
        cacheDirectory.appendingPathComponent(scope, isDirectory: true).appendingPathComponent("\(TripAIStamp.lower(trip)).json")
    }

    /// `{"v":1,"scope","fetchedAt","state":{…}}`: the state as the server sent it (13 keys).
    private func writeCache(_ trip: UUID) {
        guard scope != "guest", let state = states[trip], let data = try? JSONEncoder().encode(state),
              let object = try? JSONSerialization.jsonObject(with: data) else { return }
        ScopedJSONFile.write(["v": 1, "scope": scope, "fetchedAt": Int(now().timeIntervalSince1970), "state": object], to: cacheURL(trip))
    }

    private func loadCacheIfNeeded(_ trip: UUID) {
        guard states[trip] == nil, scope != "guest",
              let object = ScopedJSONFile.read(cacheURL(trip), scope: scope)?["state"],
              JSONSerialization.isValidJSONObject(object),
              let data = try? JSONSerialization.data(withJSONObject: object),
              let state = try? JSONDecoder().decode(TripAIState.self, from: data), state.tripId == trip else { return }
        states[trip] = state
    }

    // MARK: Account lifecycle

    /// Stops polling (an account transition is starting).
    func suspend() {
        for poller in pollers.values { poller.task.cancel() }
        pollers = [:]
        visible = [:]
    }

    /// Sign-out or an account switch: every state, the cache and the applied ledgers go, nothing of the old
    /// account stays in memory, and the next account probes again.
    func resetForAccountTransition() {
        suspend()
        probeTask?.cancel(); probeTask = nil
        isAvailable = nil
        states = [:]; errors = [:]; busy = []; refreshing = []
        try? FileManager.default.removeItem(at: cacheDirectory)
        TripAILedger.removeAll(in: defaults)
    }

    /// The deleted account's state, cache and ledgers (the server deleted its drafts by cascade).
    func removeDeletedAccountData(scope deleted: String) {
        guard deleted == scope else { return }
        resetForAccountTransition()
    }

    #if DEBUG
    /// UI tests only (`-clearlist.uiTestSeedTripAI`): holds `state` with no server. Actions then change it in memory
    /// as the server would (a vote, a poll, a discard, an undo, an edit, an accept that hands a local trip its plan id).
    func seedForUITests(_ state: TripAIState, scope: String) {
        suspend()
        seededScope = scope
        isAvailable = true
        states[state.tripId] = state
    }

    private func seededPerform(_ action: TripAIAction, trip: UUID) -> TripAIOutcome? {
        guard var state = states[trip] else { return nil }
        let at = state.serverTime.addingTimeInterval(1)
        state.serverTime = at
        func change(_ id: UUID, _ edit: (inout TripAISuggestion) -> Void) {
            if let index = state.suggestions.firstIndex(where: { $0.id == id }) { edit(&state.suggestions[index]) }
        }
        var outcome = TripAIOutcome()
        switch action {
        case .vote(let id, _, let value):
            change(id) { draft in
                let before = draft.myVoteValue
                if before == .yes { draft.interested -= 1 } else if before == .no { draft.notInterested -= 1 }
                if value == .yes { draft.interested += 1 } else if value == .no { draft.notInterested += 1 }
                draft.myVote = value?.rawValue
            }
        case .poll(let id, _, let open):
            change(id) { $0.pollOpen = open }
        case .discard(let items):
            for item in items { change(item.suggestionId) { $0.status = "discarded"; $0.pollOpen = false; $0.decidedAt = at } }
        case .restore(let id, _):
            change(id) { $0.status = "suggested"; $0.validation = "stale"; $0.decidedAt = nil }
        case .accept(let items, _):
            for item in items {
                let itemID = UUID()
                change(item.suggestionId) { $0.status = "accepted"; $0.pollOpen = false; $0.decidedAt = at; $0.acceptedItemId = itemID }
                outcome.acceptedItemIds[item.suggestionId] = itemID
            }
        case .edit(let id, _, let changes, _):
            change(id) { draft in
                if let name = changes.name { draft.name = name }
                if let listId = changes.listId { draft.listId = listId }
                if let mode = changes.travelMode { draft.travelMode = mode }
                if let time = changes.time {
                    draft.dayDate = time.dayDate; draft.startAt = time.startAt; draft.endAt = time.endAt
                }
                if changes.time != nil || changes.listId != nil || changes.travelMode != nil {
                    draft.revision += 1; draft.pollOpen = false; draft.interested = 0; draft.notInterested = 0; draft.myVote = nil
                }
            }
        case .consent(let mode):
            // A questionnaire of the caller's, its consent in force for 30 minutes; "always" is kept for the trip.
            state.run = TripAIRun(id: UUID(), status: "questions", mine: true, requestedBy: state.ownerId,
                                  consentExpiresAt: at.addingTimeInterval(1800), createdAt: at.addingTimeInterval(10), updatedAt: at)
            if mode == .always { state.consent = TripAIConsent(always: true, grantedAt: at) }
        case .questions(_, let scope):
            state.run?.scope = scope
            outcome.questions = TripAIQuestions(interests: ["culture", "food", "history", "nature"], avoid: ["crowds", "long_walks"])
        case .generate(_, _, let replaceIds):
            seededReplace = replaceIds
            state.run?.status = "generating"
            state.run?.stage = "model"
        case .cancel:
            state.run?.status = "cancelled"
        case .revokeConsent:
            state.consent = TripAIConsent(always: false, grantedAt: nil)
            outcome.revoked = true
        case .setAdmin(let member, let enabled):
            state.adminIds.removeAll { $0 == member }
            if enabled { state.adminIds.append(member) }
        }
        hold(state, for: trip)
        return outcome
    }

    /// A seeded run moves one stage a read: model, places, schedule, publish, then ready with two new drafts (and
    /// the ones it replaces gone).
    private func seededAdvance(_ trip: UUID) {
        guard var state = states[trip], var run = state.run, run.status == "generating" else { return }
        let at = state.serverTime.addingTimeInterval(1)
        state.serverTime = at
        let order = ["model", "places", "schedule", "publish"]
        if let stage = run.stage, let index = order.firstIndex(of: stage), index + 1 < order.count {
            run.stage = order[index + 1]
        } else {
            run.status = "ready"
            run.stage = nil
            for index in state.suggestions.indices where seededReplace.contains(state.suggestions[index].id) {
                state.suggestions[index].status = "superseded"
            }
            let stop = run.scope?.listIds.first ?? state.suggestions.first?.listId ?? trip
            let day = run.scope?.days.first
            state.suggestions += [
                TripAISuggestion(id: UUID(), listId: stop, name: "Tate Modern", dayDate: day, zone: state.suggestions.first?.zone ?? "UTC",
                                 reason: "Free galleries on the river", createdAt: at.addingTimeInterval(60)),
                TripAISuggestion(id: UUID(), listId: stop, name: "Borough Market", zone: state.suggestions.first?.zone ?? "UTC",
                                 reason: "Lunch from the stalls", createdAt: at.addingTimeInterval(60)),
            ]
            seededReplace = []
        }
        run.updatedAt = at
        state.run = run
        hold(state, for: trip)
    }
    #endif
}
