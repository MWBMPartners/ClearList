//
//  ServicesInboxAPI.swift
//  Clearlist
//
//  The Smart Inbox device RPCs (CONTRACT.md section 11) and capture-key registration (S1-01), each through
//  `SupabaseManager.billRequest` (the pattern `TripAIClient` uses), so every call carries the user's session,
//  validates the account lease, and a test's stub answers it. `InboxTransport` is the seam: production uses
//  `SupabaseInboxTransport`; tests pass a fake server.
//
//  • The five device RPCs answer `{action, import, unresolved}` (decide, claim, ack, undo) or the state poll.
//    A refusal carries `hint`; `InboxAPIError.refused` names it, and nothing branches on message text.
//  • The capture key's secret is never logged and never leaves `InboxKeychain`.
//  • Account scoping: a request made under one account's lease throws `CancellationError` (mapped to
//    `.cancelled`) if the account changes while it is out.
//  Android: `core/network` (S1-11 twin).
//

import Foundation

// MARK: - JSON value

/// Any JSON, so an action's payload and a row's loose fields travel untouched and are re-encoded as they came.
nonisolated enum InboxJSON: Codable, Equatable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([InboxJSON])
    case object([String: InboxJSON])

    init(from decoder: Decoder) throws {
        let single = try decoder.singleValueContainer()
        if single.decodeNil() { self = .null }
        else if let value = try? single.decode(Bool.self) { self = .bool(value) }
        else if let value = try? single.decode(Double.self) { self = .number(value) }
        else if let value = try? single.decode(String.self) { self = .string(value) }
        else if let value = try? single.decode([InboxJSON].self) { self = .array(value) }
        else { self = .object(try single.decode([String: InboxJSON].self)) }
    }

    func encode(to encoder: Encoder) throws {
        var single = encoder.singleValueContainer()
        switch self {
        case .null: try single.encodeNil()
        case .bool(let value): try single.encode(value)
        case .number(let value): try single.encode(value)
        case .string(let value): try single.encode(value)
        case .array(let value): try single.encode(value)
        case .object(let value): try single.encode(value)
        }
    }

    subscript(key: String) -> InboxJSON? {
        if case .object(let value) = self { return value[key] }
        return nil
    }

    var string: String? { if case .string(let value) = self { return value }; return nil }
    var array: [InboxJSON]? { if case .array(let value) = self { return value }; return nil }
    var object: [String: InboxJSON]? { if case .object(let value) = self { return value }; return nil }
    var double: Double? { if case .number(let value) = self { return value }; return nil }
    /// A whole number, nil for a fraction (a `servings` of 2.5 is not valid).
    var int: Int? {
        guard case .number(let value) = self, value == value.rounded(), abs(value) <= 9_007_199_254_740_991 else { return nil }
        return Int(value)
    }

    /// For `JSONSerialization` (the request body).
    var foundation: Any {
        switch self {
        case .null: return NSNull()
        case .bool(let value): return value
        case .number(let value): return value == value.rounded() && abs(value) < 9e15 ? Int(value) as Any : value
        case .string(let value): return value
        case .array(let value): return value.map(\.foundation)
        case .object(let value): return value.mapValues(\.foundation)
        }
    }
}

// MARK: - Rows

/// An import as `inbox_state` shapes it (the fields the device uses; the rest are ignored).
nonisolated struct InboxImportRow: Codable, Equatable, Identifiable, Sendable {
    let id: UUID
    var captureID: UUID?
    var itemID: UUID?
    var channel: String?
    var kind: String?
    var status: String
    var lane: String?
    var domain: String?
    var duplicateOf: UUID?
    var source: InboxJSON?
    var url: String?
    var textPreview: String?
    var deviceID: UUID?
    var capturedAt: String?
    var lastError: String?
    var resolvedAt: String?
    var createdAt: String?
    var updatedAt: String?
    var original: InboxJSON?
    /// From `inbox_state_v2` only (API_CONTRACT §15.1), kept as sent so an unknown field or word can't break a page.
    var details: InboxJSON?
    /// From `inbox_state_v2` only: what the last confirmation the person filed for this booking said (§15.1).
    var booking: InboxJSON? = nil
    /// From `inbox_state_v2` only (§19.4): what the general reading understood, and where the capture was started. The
    /// reading's words are a stranger's: shown as text, never followed.
    var understanding: InboxJSON? = nil
    var origin: InboxJSON? = nil

    enum CodingKeys: String, CodingKey {
        case id, channel, kind, status, lane, domain, source, url, original, details, booking, understanding, origin
        case captureID = "capture_id", itemID = "item_id", duplicateOf = "duplicate_of", textPreview = "text_preview"
        case deviceID = "device_id", capturedAt = "captured_at", lastError = "last_error", resolvedAt = "resolved_at"
        case createdAt = "created_at", updatedAt = "updated_at"
    }

    /// What the reading said of the thing `action` would save: the subject its details came from.
    func subject(of action: InboxActionRow) -> InboxJSON? {
        let subjects = understanding?["subjects"]?.array ?? [], index = action.applyPayload["facts"]?["source"]?["subject"]?.int ?? 0
        return subjects.indices.contains(index) ? subjects[index] : nil
    }
}

/// An action as `inbox_state` and the writers shape it.
nonisolated struct InboxActionRow: Codable, Equatable, Identifiable, Sendable {
    let id: UUID
    var importID: UUID
    var ordinal: Int?
    var kind: String
    var payload: InboxJSON
    var match: InboxJSON?
    var question: InboxJSON?
    var policy: InboxJSON?
    var state: String
    var version: Int
    var claimDevice: UUID?
    var claimUntil: String?
    /// New record id (lower case) -> its fingerprint when it was inserted.
    var appliedIDs: [String: String?]?
    var undoID: UUID?
    var undoneAt: String?
    var createdAt: String?
    var updatedAt: String?
    /// From `inbox_state_v2` and the choice writers only (API_CONTRACT §15.1), kept as sent (`InboxChoiceRow` reads them).
    var apply: InboxJSON?
    var destination: InboxJSON?
    var askedAgain: InboxJSON?
    var undo: InboxJSON?
    /// The account whose session fetched this row. Never on the wire: the store stamps it, so a row fetched
    /// under one account is never applied under another.
    var accountScope: String = ""

    enum CodingKeys: String, CodingKey {
        case id, ordinal, kind, payload, match, question, policy, state, version, apply, destination, undo
        case askedAgain = "asked_again"
        case importID = "import_id", claimDevice = "claim_device", claimUntil = "claim_until", appliedIDs = "applied_ids"
        case undoID = "undo_id", undoneAt = "undone_at", createdAt = "created_at", updatedAt = "updated_at"
    }

    /// Where the worker's rerun replaced it, it shows nowhere.
    var isLive: Bool { state != "superseded" }
}

nonisolated struct InboxStateReply: Decodable, Equatable, Sendable {
    var cursor: String?
    var more: Bool
    var unresolved: Int
    var counts: [String: Int]
    var imports: [InboxImportRow]
    var actions: [InboxActionRow]
    var serverTime: String?
    /// `inbox_state_v2` only: whether choosing a destination is available to this person now.
    var destinations = false
    /// This person's captures get the general reading (§19.4): only then is a capture's `origin` sent.
    var universal = false

    enum CodingKeys: String, CodingKey {
        case cursor, more, unresolved, counts, imports, actions, destinations, universal
        case serverTime = "server_time"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        cursor = try c.decodeIfPresent(String.self, forKey: .cursor)
        more = try c.decodeIfPresent(Bool.self, forKey: .more) ?? false
        unresolved = try c.decodeIfPresent(Int.self, forKey: .unresolved) ?? 0
        counts = try c.decodeIfPresent([String: Int].self, forKey: .counts) ?? [:]
        imports = try c.decodeIfPresent([InboxImportRow].self, forKey: .imports) ?? []
        actions = try c.decodeIfPresent([InboxActionRow].self, forKey: .actions) ?? []
        serverTime = try c.decodeIfPresent(String.self, forKey: .serverTime)
        destinations = (try? c.decodeIfPresent(Bool.self, forKey: .destinations)) ?? false
        universal = (try? c.decodeIfPresent(Bool.self, forKey: .universal)) ?? false
    }

    init(cursor: String?, more: Bool = false, unresolved: Int = 0, counts: [String: Int] = [:],
         imports: [InboxImportRow] = [], actions: [InboxActionRow] = [], serverTime: String? = nil) {
        self.cursor = cursor; self.more = more; self.unresolved = unresolved; self.counts = counts
        self.imports = imports; self.actions = actions; self.serverTime = serverTime
    }
}

/// What decide, claim, ack and undo answer.
nonisolated struct InboxActionReply: Decodable, Equatable, Sendable {
    var action: InboxActionRow
    var `import`: InboxImportRow?
    var unresolved: Int?
}

/// What dismissing a whole import answers.
nonisolated struct InboxImportReply: Decodable, Equatable, Sendable {
    var `import`: InboxImportRow
    var unresolved: Int?
}

nonisolated struct InboxCaptureRegistration: Decodable, Equatable, Sendable {
    let keyID: UUID
    let token: String
    let expiresAt: String?

    enum CodingKeys: String, CodingKey { case keyID = "key_id", token, expiresAt = "expires_at" }
}

// MARK: - Errors

nonisolated enum InboxAPIError: Error, Equatable, Sendable {
    /// What a refusal's `hint` says (CONTRACT section 11.6).
    enum Hint: String, Sendable {
        case notFound = "not_found", staleVersion = "stale_version", claimed, alreadyApplied = "already_applied"
        case invalidState = "invalid_state", invalidPayload = "invalid_payload", invalidRequest = "invalid_request"
        /// Choosing a destination (API_CONTRACT §15.6).
        case unavailable, destinationUnavailable = "destination_unavailable", notChosen = "not_chosen"
        case accountUnavailable = "account_unavailable", rateLimited = "rate_limited", unknown
    }

    /// No session, or the session was refused (401, or a 403 that names no hint).
    case unauthorized
    case offline
    case cancelled
    case server(status: Int)
    case refused(Hint, details: String?)
    /// The answer couldn't be read.
    case malformed

    /// `details` of a `stale_version` or `claimed` refusal, as the server's JSON.
    var detailsObject: [String: InboxJSON]? {
        guard case .refused(_, let details?) = self, let data = details.data(using: .utf8) else { return nil }
        return (try? JSONDecoder().decode(InboxJSON.self, from: data))?.object
    }

    static func from(status: Int, data: Data) -> InboxAPIError {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        if status == 401 { return .unauthorized }
        if let hint = object["hint"] as? String, !hint.isEmpty {
            return .refused(Hint(rawValue: hint) ?? .unknown, details: object["details"] as? String)
        }
        if status == 403 { return .unauthorized }
        return status >= 500 ? .server(status: status) : .refused(.unknown, details: nil)
    }

    static func from(thrown error: Error) -> InboxAPIError {
        if let known = error as? InboxAPIError { return known }
        if error is CancellationError { return .cancelled }
        if error is URLError { return .offline }
        if case SupabaseError.notAuthenticated = error { return .unauthorized }
        return .offline
    }
}

// MARK: - Transport

/// One POST to `/rest/v1/rpc/<name>` with named arguments.
@MainActor
protocol InboxTransport {
    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data)
}

@MainActor
struct SupabaseInboxTransport: InboxTransport {
    var supabase: SupabaseManager
    static let timeout: TimeInterval = 30

    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        try await supabase.billRequest(path: "/rest/v1/rpc/\(name)", method: "POST", body: body, timeout: Self.timeout)
    }
}

// MARK: - The RPCs

@MainActor
struct InboxAPI {
    var transport: InboxTransport

    enum Decision: String, Sendable { case confirm, correct, dismiss, needsReview = "needs_review" }

    func call<T: Decodable>(_ name: String, _ body: [String: Any], as type: T.Type) async throws -> T {
        let reply: (status: Int, data: Data)
        do { reply = try await transport.rpc(name, body) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        do { return try JSONDecoder().decode(T.self, from: reply.data) }
        catch { throw InboxAPIError.malformed }
    }

    func state(since cursor: String?, limit: Int = 100) async throws -> InboxStateReply {
        var body: [String: Any] = ["p_limit": min(max(limit, 1), 200)]
        if let cursor { body["p_since"] = cursor }
        return try await call("inbox_state", body, as: InboxStateReply.self)
    }

    func decide(action: UUID, _ decision: Decision, payload: InboxJSON? = nil, version: Int) async throws -> InboxActionReply {
        var body: [String: Any] = ["p_action": Self.id(action), "p_decision": decision.rawValue, "p_version": version]
        if let payload { body["p_payload"] = payload.foundation }
        return try await call("inbox_decide", body, as: InboxActionReply.self)
    }

    func claim(action: UUID, device: UUID) async throws -> InboxActionReply {
        try await call("inbox_claim_apply", ["p_action": Self.id(action), "p_device": Self.id(device)], as: InboxActionReply.self)
    }

    /// `applied` maps each record the device inserted to its fingerprint; `[:]` says the records were already there.
    func ack(action: UUID, device: UUID, applied: [String: String]?) async throws -> InboxActionReply {
        var body: [String: Any] = ["p_action": Self.id(action), "p_device": Self.id(device)]
        if let applied { body["p_applied"] = applied }
        return try await call("inbox_ack_applied", body, as: InboxActionReply.self)
    }

    func undo(action: UUID, version: Int) async throws -> InboxActionReply {
        try await call("inbox_undo", ["p_action": Self.id(action), "p_version": version], as: InboxActionReply.self)
    }

    /// Dismisses an import that has no action to dismiss (CONTRACT section 11.8).
    func dismissImport(_ importID: UUID) async throws -> InboxImportReply {
        try await call("inbox_dismiss_import", ["p_import": Self.id(importID)], as: InboxImportReply.self)
    }

    // MARK: Capture keys (S1-01)

    func registerCaptureKey(deviceID: UUID, label: String?) async throws -> InboxCaptureRegistration {
        var body: [String: Any] = ["p_platform": "ios", "p_device_id": Self.id(deviceID)]
        if let label { body["p_label"] = label }
        return try await call("inbox_register_capture_key", body, as: InboxCaptureRegistration.self)
    }

    func revokeCaptureKey(_ key: UUID) async throws {
        _ = try await call("inbox_revoke_capture_key", ["p_key": Self.id(key)], as: InboxJSON.self)
    }

    static func id(_ uuid: UUID) -> String { uuid.uuidString.lowercased() }
}

// MARK: - Capture key registration

/// Keeps this device's capture key alive for an account: registers on sign-in (no key stored) and again when
/// the uploader flagged a 401 (`InboxCaptureKeyFlag`), and revokes it on sign-out.
///
/// Order after a rejection (S1-10): register, save in the Keychain, clear the flag, then drain the outbox. The
/// flag is cleared only after the new key is saved, so the uploader never sends with a dead key.
@MainActor
struct InboxCaptureKeyManager {
    var api: InboxAPI
    var keychain: InboxKeychain = InboxKeychain()
    var flag: InboxCaptureKeyFlag = InboxCaptureKeyFlag()
    var deviceID: () -> UUID = { InboxDeviceID.current() }
    var label: String = "iPhone"
    /// Sends what the outbox holds (`InboxUploader.app?.drain`).
    var drain: (String) async -> Void = { scope in _ = await InboxUploader.app?.drain(scope: scope) }

    enum Result: Equatable { case alreadyRegistered, registered, failed(InboxAPIError) }

    /// Registers when there is no key for `scope` or the flag says the server refused it. Drains after a new key.
    @discardableResult
    func ensureRegistered(scope: String) async -> Result {
        guard scope != "guest" else { return .alreadyRegistered }
        if keychain.load(scope: scope) != nil, !flag.isFlagged(scope: scope) { return .alreadyRegistered }
        let registration: InboxCaptureRegistration
        do { registration = try await api.registerCaptureKey(deviceID: deviceID(), label: label) }
        catch { return .failed(InboxAPIError.from(thrown: error)) }
        guard let key = InboxCaptureKey(headerValue: registration.token) else { return .failed(.malformed) }
        do { try keychain.save(key, scope: scope) } catch { return .failed(.offline) }
        flag.clear(scope: scope)
        await drain(scope)
        return .registered
    }

    /// Before sign-out (the session is still valid): revokes this device's key and forgets it. The Keychain
    /// item goes even when the server can't be reached, so the extension stops sending at once; the key then
    /// lapses at its expiry (and registering again on this device revokes the old one).
    func revoke(scope: String) async {
        guard let key = keychain.load(scope: scope), let keyID = UUID(uuidString: key.keyID) else {
            keychain.delete(scope: scope)
            flag.clear(scope: scope)
            return
        }
        keychain.delete(scope: scope)
        flag.clear(scope: scope)
        _ = try? await api.revokeCaptureKey(keyID)
    }
}
