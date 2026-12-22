//
//  ServicesAskClient.swift
//  Clearlist
//
//  Ask ClearList's server calls (ClearList V2 P5-1; android/docs/API_CONTRACT.md §17): `POST /functions/v1/assistant`,
//  each through `SupabaseManager.billRequest` (the pattern `TripAIClient` uses), so every call carries the person's
//  session and a test's stub answers it. `AskTransport` is the seam. Nothing here logs: questions and answers are
//  never written anywhere.
//
//  A proposal is kept as the JSON the server sent (`InboxJSON`), because approving sends it back unchanged.
//  Android: `core/network` (to be written).
//

import Foundation

// MARK: - Transport

@MainActor
protocol AskTransport {
    func post(_ body: [String: Any], timeout: TimeInterval) async throws -> (status: Int, data: Data)
}

struct SupabaseAskTransport: AskTransport {
    var supabase: SupabaseManager

    func post(_ body: [String: Any], timeout: TimeInterval) async throws -> (status: Int, data: Data) {
        try await supabase.billRequest(path: "/functions/v1/assistant", method: "POST", body: body, timeout: timeout)
    }
}

// MARK: - Wire types

nonisolated struct AskStatus: Equatable, Sendable {
    var available: Bool
    var consent: Bool
    var consentVersion: Int
}

/// A record as a proposal names it.
nonisolated struct AskBound: Equatable, Sendable {
    let type: String
    let id: String
    let revision: String
    let shared: Bool

    init(type: String, id: String, revision: String, shared: Bool) {
        self.type = type; self.id = id; self.revision = revision; self.shared = shared
    }

    init?(_ json: InboxJSON?) {
        guard let type = json?["type"]?.string, let id = json?["id"]?.string, let revision = json?["revision"]?.string,
              case .bool(let shared)? = json?["shared"] else { return nil }
        self.init(type: type, id: id, revision: revision, shared: shared)
    }

    var json: InboxJSON {
        .object(["type": .string(type), "id": .string(id), "revision": .string(revision), "shared": .bool(shared)])
    }
}

/// One proposed change, held as it came.
nonisolated struct AskProposal: Equatable, Sendable {
    var raw: InboxJSON

    var action: String { raw["action"]?.string ?? "" }
    var target: AskBound? { AskBound(raw["target"]) }
    var needsApproval: Bool { raw["needsApproval"] != .bool(false) }
    func text(_ name: String) -> String? { raw["params"]?[name]?.string }
    func lines(_ name: String) -> [String] { raw["params"]?[name]?.array?.compactMap(\.string) ?? [] }
    func ref(_ name: String) -> AskBound? { AskBound(raw["params"]?[name]) }

    private func setting(_ key: String, _ value: InboxJSON) -> AskProposal {
        guard var object = raw.object else { return self }
        object[key] = value
        return AskProposal(raw: .object(object))
    }

    /// The same proposal with these fields. An empty optional field goes back as the server sent it: null or [].
    func with(params changes: [String: InboxJSON]) -> AskProposal {
        setting("params", .object((raw["params"]?.object ?? [:]).merging(changes) { _, new in new }))
    }

    /// The same proposal for the target as it stands now.
    func with(targetRevision revision: String) -> AskProposal {
        guard let target else { return self }
        return setting("target", AskBound(type: target.type, id: target.id, revision: revision, shared: target.shared).json)
    }
}

nonisolated struct AskFact: Equatable, Sendable {
    let name: String
    let value: String
    let source: String
    let quote: String
}

nonisolated struct AskResult: Equatable, Sendable {
    var requestID: String
    var kind: String
    var text: String
    var facts: [AskFact] = []
    var proposals: [AskProposal] = []
    var missing: [String] = []
    var contradictions: [String] = []
    var sources: [String] = []
    /// One for each proposal, nil for one that only reads.
    var approvals: [String?] = []
}

nonisolated struct AskApproval: Equatable, Sendable {
    var state: String
    var undo: String?
    var key: String
}

// MARK: - Failures (§17.6)

nonisolated enum AskFailure: Error, Equatable, Sendable {
    /// No network, no such function, or an answer that can't be read.
    case unreachable
    case signedOut
    case unavailable
    case consentRequired(version: Int?)
    case accountUnavailable
    case notFound
    case approvalExpired
    case undoExpired
    case inProgress
    case alreadyAnswered
    case tooLarge
    case listNotPicked
    case cannotSend
    case noAnswer
    case limitReached
    case rateLimited(seconds: Int?)
    case paused
    case tryAgain
    /// `invalid_body`, `invalid_request` and anything unknown: a mistake of ours.
    case rejected

    static func from(status: Int, data: Data) -> AskFailure {
        let body = try? JSONDecoder().decode(InboxJSON.self, from: data)
        if status == 401 { return .signedOut }
        switch body?["code"]?.string {
        case "ask_unavailable": return .unavailable
        case "consent_required": return .consentRequired(version: body?["consent_version"]?.int)
        case "account_unavailable": return .accountUnavailable
        case "not_found": return .notFound
        case "approval_expired", "approval_invalid": return .approvalExpired
        case "undo_expired", "undo_invalid": return .undoExpired
        case "in_progress": return .inProgress
        case "already_answered": return .alreadyAnswered
        case "body_too_large", "too_large": return .tooLarge
        case "list_not_picked": return .listNotPicked
        case "cannot_send": return .cannotSend
        case "no_answer": return .noAnswer
        case "limit_reached": return .limitReached
        case "rate_limited": return .rateLimited(seconds: body?["retryAfter"]?.int)
        case "paused": return .paused
        case "try_again": return .tryAgain
        case "invalid_body", "invalid_request": return .rejected
        default:
            // A 404 with no code is a function that isn't deployed.
            if status == 404 { return .unreachable }
            return status >= 500 ? .tryAgain : .rejected
        }
    }

    /// Ask goes from the screen until `status` says it is there again.
    var hidesAsk: Bool { self == .unavailable || self == .accountUnavailable }

    nonisolated enum Retry: Equatable, Sendable { case sameQuestion, newQuestion, none }

    /// What "try again" means for a question that failed. `commandId` stays for one that may still be answered.
    var retry: Retry {
        switch self {
        case .unreachable, .tryAgain, .inProgress, .rateLimited, .paused, .signedOut: .sameQuestion
        case .alreadyAnswered: .newQuestion
        default: .none
        }
    }

    /// OWNER REVIEW: every message.
    var message: String {
        switch self {
        case .unreachable: "Ask ClearList couldn't be reached. Check your connection."
        case .signedOut: "Sign in again to use Ask ClearList."
        case .unavailable: "Ask ClearList isn't available."
        case .consentRequired: "Your agreement is needed before a question can be sent."
        case .accountUnavailable: "This account is being deleted."
        case .notFound: "Something in this question isn't yours any more. Nothing was sent."
        case .approvalExpired: "Look at it again and approve it again."
        case .undoExpired: "This can't be undone from here any more."
        case .inProgress: "Still working on it. Try again in a moment."
        case .alreadyAnswered: "This was already answered, but the reply didn't arrive. Asking again counts as a new question."
        case .tooLarge: "That is too much to ask about at once. Ask about less."
        case .listNotPicked: "A shared list here needs choosing before it can be sent."
        case .cannotSend: "This holds something that can't be sent, such as a card number."
        case .noAnswer: "There is no answer to that."
        case .limitReached: "You've used all your questions for this month."
        case .rateLimited(let seconds):
            seconds.map { "Too many questions at once. Wait \($0) seconds." } ?? "Too many questions at once. Wait a moment."
        case .paused: "Ask ClearList is resting. Try again later."
        case .tryAgain: "Couldn't answer. Try again."
        case .rejected: "ClearList couldn't send that."
        }
    }
}

// MARK: - The client

@MainActor
struct AskClient {
    var transport: any AskTransport

    /// A model's answer takes longer than the rest.
    nonisolated static let askTimeout: TimeInterval = 75
    nonisolated static let timeout: TimeInterval = 30

    private func call(_ body: [String: Any], timeout: TimeInterval = AskClient.timeout) async throws -> InboxJSON {
        let reply: (status: Int, data: Data)
        do {
            reply = try await transport.post(body, timeout: timeout)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            if (error as? URLError)?.code == .cancelled { throw CancellationError() }
            throw AskFailure.unreachable
        }
        guard (200..<300).contains(reply.status) else { throw AskFailure.from(status: reply.status, data: reply.data) }
        guard let json = try? JSONDecoder().decode(InboxJSON.self, from: reply.data), json["v"]?.int == 1 else { throw AskFailure.unreachable }
        return json
    }

    private static func status(_ json: InboxJSON) throws -> AskStatus {
        guard case .bool(let available)? = json["available"], case .bool(let consent)? = json["consent"],
              let version = json["consent_version"]?.int else { throw AskFailure.unreachable }
        return AskStatus(available: available, consent: consent, consentVersion: version)
    }

    func status() async throws -> AskStatus { try Self.status(try await call(["op": "status"])) }

    /// `version`: the wording's, or nil to withdraw.
    func consent(version: Int?) async throws -> AskStatus {
        try Self.status(try await call(["op": "consent", "version": version.map { $0 as Any } ?? NSNull()]))
    }

    static func request(requestID: UUID, commandID: UUID, command: String, records: [AskContext.Record],
                        day: String, timeZone: String, locale: String) -> [String: Any] {
        [
            "schemaVersion": 1, "requestId": requestID.uuidString.lowercased(), "commandId": commandID.uuidString.lowercased(),
            "purpose": "assistant.command", "command": command,
            "context": records.map { record in
                ["ref": record.ref, "type": record.type, "id": record.id, "revision": record.revision, "shared": record.shared,
                 "title": record.title, "lines": record.lines] as [String: Any]
            },
            "evidence": [] as [Any], "day": day, "timeZone": timeZone, "locale": locale,
        ]
    }

    func ask(request: [String: Any], picked: [String]) async throws -> AskResult {
        let json = try await call(["op": "ask", "request": request, "picked": picked], timeout: Self.askTimeout)
        guard let requestID = json["requestId"]?.string, let kind = json["kind"]?.string, let text = json["text"]?.string else {
            throw AskFailure.unreachable
        }
        var result = AskResult(requestID: requestID, kind: kind, text: text)
        result.facts = (json["fields"]?.array ?? []).compactMap { field in
            guard let name = field["name"]?.string, let value = field["value"]?.string else { return nil }
            return AskFact(name: name, value: value, source: field["source"]?.string ?? "", quote: field["quote"]?.string ?? "")
        }
        result.proposals = (json["proposals"]?.array ?? []).map(AskProposal.init(raw:))
        result.missing = json["missing"]?.array?.compactMap(\.string) ?? []
        result.contradictions = json["contradictions"]?.array?.compactMap(\.string) ?? []
        result.sources = json["sources"]?.array?.compactMap(\.string) ?? []
        result.approvals = (json["approvals"]?.array ?? []).map(\.string)
        return result
    }

    func revise(requestID: String, index: Int, proposal: AskProposal, timeZone: String) async throws -> (proposal: AskProposal, token: String) {
        let json = try await call(["op": "revise", "requestId": requestID, "index": index, "proposal": proposal.raw.foundation, "timeZone": timeZone])
        guard let raw = json["proposal"], let token = json["approval"]?.string else { throw AskFailure.unreachable }
        return (AskProposal(raw: raw), token)
    }

    func approve(requestID: String, index: Int, proposal: AskProposal, token: String, timeZone: String) async throws -> AskApproval {
        let json = try await call(["op": "approve", "requestId": requestID, "index": index, "proposal": proposal.raw.foundation,
                                   "token": token, "timeZone": timeZone])
        guard let state = json["state"]?.string, let key = json["key"]?.string else { throw AskFailure.unreachable }
        return AskApproval(state: state, undo: json["undo"]?.string, key: key)
    }

    func undo(_ token: String) async throws -> (state: String, kept: Int) {
        let json = try await call(["op": "undo", "undo": token])
        guard let state = json["state"]?.string else { throw AskFailure.unreachable }
        return (state, json["kept"]?.int ?? 0)
    }
}
