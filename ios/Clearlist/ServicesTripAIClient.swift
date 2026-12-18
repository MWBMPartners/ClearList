//
//  ServicesTripAIClient.swift
//  Clearlist
//
//  The AI trip calls (AI trips I1; API_CONTRACT §3.22–§3.28 RPCs and §3.30 Edge ops), each through
//  `SupabaseManager.billRequest` so a test's stubbed transport answers them. A call returns what the server
//  returned, decoded, or throws a `TripAIError` (a refusal's code and hint, or trouble reaching the server).
//  Nothing here decides what to send: the store does (`state.mode` says whether a `localSnapshot` goes, and
//  `consent` and `cancel` have no parameter for one at all, so no trip data can leave before consent).
//  Android: `core/network` `TripAiClient.kt`.
//

import Foundation

@MainActor
struct TripAIClient {
    var supabase: SupabaseManager

    /// RPCs are quick reads and small writes; Edge ops answer at once now that generation is asynchronous.
    nonisolated static let rpcTimeout: TimeInterval = 30
    nonisolated static let edgeTimeout: TimeInterval = 45

    // MARK: Plumbing

    private func call(_ path: String, _ body: [String: Any], timeout: TimeInterval) async throws -> Data {
        let reply: (status: Int, data: Data)
        do {
            reply = try await supabase.billRequest(path: path, method: "POST", body: body, timeout: timeout)
        } catch {
            throw TripAIError.from(thrown: error)
        }
        guard (200..<300).contains(reply.status) else { throw TripAIError.from(status: reply.status, data: reply.data) }
        return reply.data
    }

    private func rpc(_ path: String, _ body: [String: Any]) async throws -> Data {
        try await call(path, body, timeout: Self.rpcTimeout)
    }

    private func edge(_ body: [String: Any]) async throws -> Data {
        try await call(TripAIWire.edgePath, body, timeout: Self.edgeTimeout)
    }

    // MARK: Availability (§3.22)

    /// Once per signed-in session: the state of the zero uuid. True when the server has the feature, false for
    /// `PGRST202`, nil when the answer says nothing (offline, a 5xx).
    func probe() async -> Bool? {
        guard let reply = try? await supabase.billRequest(path: TripAIWire.statePath, method: "POST",
                                                          body: TripAIWire.probeBody, timeout: Self.rpcTimeout) else { return nil }
        return TripAIWire.availability(status: reply.status, data: reply.data)
    }

    // MARK: RPCs (§3.22–§3.28)

    func state(trip: UUID) async throws -> TripAIState {
        try TripAIWire.state(from: try await rpc(TripAIWire.statePath, TripAIWire.stateBody(trip: trip)))
    }

    func vote(suggestion: UUID, revision: Int, value: TripAIVote?) async throws -> TripAISuggestion {
        try TripAIWire.suggestion(from: try await rpc(TripAIWire.votePath,
                                                      TripAIWire.voteBody(suggestion: suggestion, revision: revision, value: value)))
    }

    func poll(suggestion: UUID, revision: Int, open: Bool) async throws -> TripAISuggestion {
        try TripAIWire.suggestion(from: try await rpc(TripAIWire.pollPath,
                                                      TripAIWire.pollBody(suggestion: suggestion, revision: revision, open: open)))
    }

    func discard(items: [TripAIItem]) async throws -> TripAIState {
        try TripAIWire.state(from: try await rpc(TripAIWire.discardPath, TripAIWire.discardBody(items: items)))
    }

    func restore(suggestion: UUID, revision: Int) async throws -> TripAIState {
        try TripAIWire.state(from: try await rpc(TripAIWire.restorePath,
                                                 TripAIWire.restoreBody(suggestion: suggestion, revision: revision)))
    }

    /// True when anything was still in force.
    func revokeConsent(trip: UUID) async throws -> Bool {
        try TripAIWire.revoked(from: try await rpc(TripAIWire.revokePath, TripAIWire.revokeBody(trip: trip)))
    }

    func setAdmin(trip: UUID, member: UUID, enabled: Bool) async throws -> TripAIAdmins {
        try TripAIWire.admins(from: try await rpc(TripAIWire.adminPath,
                                                  TripAIWire.adminBody(trip: trip, member: member, enabled: enabled)))
    }

    // MARK: Edge ops (§3.30)

    /// Records consent and opens a questionnaire session. Never carries trip data.
    func consent(trip: UUID, mode: TripAIConsentMode) async throws -> TripAIState {
        try TripAIWire.state(from: try await edge(TripAIWire.consentBody(trip: trip, mode: mode)))
    }

    func questions(trip: UUID, run: UUID, scope: TripAIScope, localSnapshot: [String: Any]?) async throws
        -> (state: TripAIState, questions: TripAIQuestions) {
        let data = try await edge(TripAIWire.questionsBody(trip: trip, run: run, scope: scope, localSnapshot: localSnapshot))
        return (try TripAIWire.state(from: data), try TripAIWire.questions(from: data))
    }

    /// 202 while generating, 200 when ready: either way the state.
    func generate(trip: UUID, run: UUID, preferences: TripAIPreferences, replaceIds: [UUID],
                  localSnapshot: [String: Any]?) async throws -> TripAIState {
        try TripAIWire.state(from: try await edge(TripAIWire.generateBody(trip: trip, run: run, preferences: preferences,
                                                                         replaceIds: replaceIds, localSnapshot: localSnapshot)))
    }

    /// Ends a questionnaire or a generation. Never carries trip data.
    func cancel(trip: UUID, run: UUID) async throws -> TripAIState {
        try TripAIWire.state(from: try await edge(TripAIWire.cancelBody(trip: trip, run: run)))
    }

    func accept(trip: UUID, items: [TripAIItem], acknowledgeChecks: Bool, localSnapshot: [String: Any]?) async throws
        -> (state: TripAIState, acceptedItemIds: [UUID: UUID]) {
        let data = try await edge(TripAIWire.acceptBody(trip: trip, items: items, acknowledgeChecks: acknowledgeChecks,
                                                        localSnapshot: localSnapshot))
        return (try TripAIWire.state(from: data), try TripAIWire.acceptedItemIDs(from: data))
    }

    func edit(trip: UUID, suggestion: UUID, revision: Int, changes: TripAIChanges, acknowledgeChecks: Bool,
              localSnapshot: [String: Any]?) async throws -> TripAIState {
        try TripAIWire.state(from: try await edge(TripAIWire.editBody(trip: trip, suggestion: suggestion, revision: revision,
                                                                     changes: changes, acknowledgeChecks: acknowledgeChecks,
                                                                     localSnapshot: localSnapshot)))
    }
}
