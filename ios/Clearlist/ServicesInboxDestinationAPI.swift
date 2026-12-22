//
//  ServicesInboxDestinationAPI.swift
//  Clearlist
//
//  The calls for choosing where an inbox item is saved (android/docs/API_CONTRACT.md §15), and what this device keeps
//  about them, per account: the choices not finished yet (so a kill between filing and acknowledging never files
//  twice) and what the person usually chooses (`DestinationLearning`; it stays here).
//

import Foundation

// MARK: - The RPCs

extension InboxAPI {
    /// `inbox_state_v2`; nil from a server without it (`404 PGRST202`), which means use `inbox_state`.
    func stateV2(since cursor: String?, limit: Int = 100) async throws -> InboxStateReply? {
        var body: [String: Any] = ["p_limit": min(max(limit, 1), 200), "p_contract": 2]
        if let cursor { body["p_since"] = cursor }
        return try await newer("inbox_state_v2", body, as: InboxStateReply.self)
    }

    /// `inbox_mark_reviewed` (§15.7); nil from a server without it, which means dismiss.
    func markReviewed(action: UUID, version: Int) async throws -> InboxActionReply? {
        try await newer("inbox_mark_reviewed", ["p_action": Self.id(action), "p_version": version], as: InboxActionReply.self)
    }

    /// `call`, or nil from a server that doesn't have the function yet.
    private func newer<T: Decodable>(_ name: String, _ body: [String: Any], as type: T.Type) async throws -> T? {
        let reply: (status: Int, data: Data)
        do { reply = try await transport.rpc(name, body) }
        catch { throw InboxAPIError.from(thrown: error) }
        if reply.status == 404, BillWire.errorCode(reply.data) == "PGRST202" { return nil }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        do { return try JSONDecoder().decode(T.self, from: reply.data) }
        catch { throw InboxAPIError.malformed }
    }

    static func wire(_ destination: Destination) -> [String: Any] {
        ["calendar": destination.calendar, "kind": destination.kind ?? NSNull(), "id": destination.id ?? NSNull()]
    }

    func choose(action: UUID, version: Int, device: UUID, destination: Destination, payload: InboxJSON? = nil) async throws -> InboxActionReply {
        var body: [String: Any] = ["p_action": Self.id(action), "p_version": version, "p_device": Self.id(device),
                                   "p_destination": Self.wire(destination)]
        if let payload { body["p_payload"] = payload.foundation }
        return try await call("inbox_choose", body, as: InboxActionReply.self)
    }

    func resume(action: UUID, device: UUID) async throws -> InboxActionReply {
        try await call("inbox_resume", ["p_action": Self.id(action), "p_device": Self.id(device)], as: InboxActionReply.self)
    }

    func release(action: UUID, device: UUID, reason: String) async throws -> InboxActionReply {
        try await call("inbox_release", ["p_action": Self.id(action), "p_device": Self.id(device), "p_reason": reason],
                       as: InboxActionReply.self)
    }

    func ackChoice(action: UUID, device: UUID, applied: [String: String]?, calendar: String?) async throws -> InboxActionReply {
        var body: [String: Any] = ["p_action": Self.id(action), "p_device": Self.id(device)]
        if let applied { body["p_applied"] = applied }
        if let calendar { body["p_calendar"] = calendar }
        return try await call("inbox_ack_choice", body, as: InboxActionReply.self)
    }

    func autonomy() async throws -> [InboxAutonomy] {
        Self.levels(try await call("inbox_autonomy", [:], as: InboxJSON.self))
    }

    func setAutonomy(type: String, level: String?) async throws -> [InboxAutonomy] {
        Self.levels(try await call("inbox_set_autonomy", ["p_type": type, "p_level": level ?? NSNull()], as: InboxJSON.self))
    }

    private static func levels(_ json: InboxJSON) -> [InboxAutonomy] {
        (json.array ?? []).compactMap { row in
            row["type"]?.string.map { InboxAutonomy(type: $0, level: row["level"]?.string, canFile: row["can_file"] == .bool(true)) }
        }
    }
}

// MARK: - Choices not finished yet

/// One entry per choice this device is filing, per account, until the server has heard all of it.
nonisolated struct InboxChoiceJournal: @unchecked Sendable {
    struct Entry: Codable, Equatable, Sendable {
        /// The list inside a chosen group.
        var list: UUID?
        /// The records filed, once saved.
        var applied: [String: String]?
        /// What the calendar editor reported, once it has.
        var calendar: String?
        /// Still to be sent with `inbox_ack_choice`.
        var unsent = false
        /// Counted by the learner.
        var learned = false
    }

    let defaults: UserDefaults
    let scope: String

    private var key: String { "clearlist.inbox.choices.\(scope)" }

    private func load() -> [String: Entry] {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode([String: Entry].self, from: $0) } ?? [:]
    }

    private func save(_ all: [String: Entry]) {
        if all.isEmpty { defaults.removeObject(forKey: key) }
        else if let data = try? JSONEncoder().encode(all) { defaults.set(data, forKey: key) }
    }

    var actionIDs: Set<UUID> { Set(load().keys.compactMap(UUID.init(uuidString:))) }

    func entry(_ action: UUID) -> Entry? { load()[action.uuidString.lowercased()] }

    func update(_ action: UUID, _ change: (inout Entry) -> Void) {
        var all = load()
        var entry = all[action.uuidString.lowercased()] ?? Entry()
        change(&entry)
        all[action.uuidString.lowercased()] = entry
        save(all)
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        save(all)
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: "clearlist.inbox.choices.\(scope)") }
}

// MARK: - What the person usually chooses

/// `DestinationLearning`'s state for one account. On this device only: it holds senders and list ids.
nonisolated struct InboxLearningStore: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String

    private var key: String { "clearlist.inbox.learning.\(scope)" }

    var state: DestinationLearningState {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(DestinationLearningState.self, from: $0) }
            ?? DestinationLearningState()
    }

    var isEmpty: Bool { state.entries.isEmpty }

    func save(_ state: DestinationLearningState) {
        if let data = try? JSONEncoder().encode(state) { defaults.set(data, forKey: key) }
    }

    /// Today as `DestinationLearning` counts days.
    private var seenKey: String { "clearlist.inbox.learnedCard.\(scope)" }

    /// What the "What I learned" card has said.
    var seen: InboxLearnedSeen {
        defaults.data(forKey: seenKey).flatMap { try? JSONDecoder().decode(InboxLearnedSeen.self, from: $0) } ?? InboxLearnedSeen()
    }

    func save(_ seen: InboxLearnedSeen) {
        if let data = try? JSONEncoder().encode(seen) { defaults.set(data, forKey: seenKey) }
    }

    static func today(_ now: Date = Date()) -> Int { CivilDate.day(TripTime.localDate(now, zone: .autoupdatingCurrent)) ?? 0 }

    /// What is learned of bookings and the card that tells of it; `FilingMemoryStore` has the rest.
    static func removeOwn(scope: String, defaults: UserDefaults) {
        defaults.removeObject(forKey: "clearlist.inbox.learning.\(scope)")
        defaults.removeObject(forKey: "clearlist.inbox.learnedCard.\(scope)")
    }

    static func removeAll(scope: String, defaults: UserDefaults) {
        removeOwn(scope: scope, defaults: defaults)
        FilingMemoryStore.removeAll(scope: scope, defaults: defaults)
    }
}
