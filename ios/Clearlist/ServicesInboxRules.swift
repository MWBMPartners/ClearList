//
//  ServicesInboxRules.swift
//  Clearlist
//
//  Learned rules as the device reads and edits them (S2-02; CONTRACT 14). Settings ▸ Smart Inbox ▸ Learned Rules binds
//  to `InboxRulesModel`; the inbox sheet's "Always do this" calls `InboxRulesAPI.fromAction`. Six server RPCs:
//  `inbox_rules`, `inbox_rule_edit`, `inbox_rule_disable`, `inbox_rule_reset`, `inbox_rules_reset` and
//  `inbox_rule_from_action`, each through the same transport as the other inbox RPCs, so a test's fake answers them.
//
//  The server decides every state and writes every explanation; nothing here works one out. Nothing is logged.
//  Android: `core/network` (twin).
//

import Foundation
import Observation

/// One learned or explicit rule, as `inbox_rules` shapes it.
nonisolated struct InboxRule: Decodable, Equatable, Identifiable, Sendable {
    let id: UUID
    /// `explicit` (the person stated it) or `learned`.
    var origin: String
    /// `booking`, `receipt`, `recipe` or `link`.
    var domain: String
    /// How the rule matches: `merchant` or `host`.
    var signal: String
    var label: String
    /// `file` or `dismiss`.
    var outcome: String
    var fields: InboxJSON?
    var support: Int
    var against: Int
    var expiresAt: String?
    var disabledAt: String?
    var lastUsedAt: String?
    var version: Int
    /// `active`, `suggested`, `conflict`, `expired` or `disabled`.
    var state: String
    /// How many more supporting choices a learned rule needs before it acts.
    var needed: Int
    /// One or two sentences, in the app's words, written by the server.
    var explanation: String

    enum CodingKeys: String, CodingKey {
        case id, origin, domain, signal, label, outcome, fields, support, against, version, state, needed, explanation
        case expiresAt = "expires_at", disabledAt = "disabled_at", lastUsedAt = "last_used_at"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        origin = try c.decodeIfPresent(String.self, forKey: .origin) ?? "learned"
        domain = try c.decodeIfPresent(String.self, forKey: .domain) ?? ""
        signal = try c.decodeIfPresent(String.self, forKey: .signal) ?? ""
        label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        outcome = try c.decodeIfPresent(String.self, forKey: .outcome) ?? "file"
        fields = try c.decodeIfPresent(InboxJSON.self, forKey: .fields)
        support = try c.decodeIfPresent(Int.self, forKey: .support) ?? 0
        against = try c.decodeIfPresent(Int.self, forKey: .against) ?? 0
        expiresAt = try c.decodeIfPresent(String.self, forKey: .expiresAt)
        disabledAt = try c.decodeIfPresent(String.self, forKey: .disabledAt)
        lastUsedAt = try c.decodeIfPresent(String.self, forKey: .lastUsedAt)
        version = try c.decodeIfPresent(Int.self, forKey: .version) ?? 1
        state = try c.decodeIfPresent(String.self, forKey: .state) ?? "suggested"
        needed = try c.decodeIfPresent(Int.self, forKey: .needed) ?? 0
        explanation = try c.decodeIfPresent(String.self, forKey: .explanation) ?? ""
    }

    init(id: UUID = UUID(), origin: String = "learned", domain: String = "link", signal: String = "host", label: String,
         outcome: String = "file", fields: InboxJSON? = nil, support: Int = 0, against: Int = 0, version: Int = 1,
         state: String = "suggested", needed: Int = 0, explanation: String = "") {
        self.id = id; self.origin = origin; self.domain = domain; self.signal = signal; self.label = label
        self.outcome = outcome; self.fields = fields; self.support = support; self.against = against
        self.version = version; self.state = state; self.needed = needed; self.explanation = explanation
    }

    /// The list a link rule files into, if it names one.
    var listHint: String? { fields?["list_hint"]?.string }
}

nonisolated struct InboxRulesReply: Decodable, Equatable, Sendable {
    var automation: Bool
    var rules: [InboxRule]

    init(automation: Bool = false, rules: [InboxRule] = []) { self.automation = automation; self.rules = rules }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        automation = try c.decodeIfPresent(Bool.self, forKey: .automation) ?? false
        rules = try c.decodeIfPresent([InboxRule].self, forKey: .rules) ?? []
    }

    enum CodingKeys: String, CodingKey { case automation, rules }
}

/// `{rule}`: what edit, disable and from-action answer.
private nonisolated struct InboxRuleReply: Decodable, Sendable { var rule: InboxRule }

/// The rules RPCs. `transport` is the seam: production posts through the user's session.
@MainActor
struct InboxRulesAPI {
    var transport: InboxTransport

    static var live: InboxRulesAPI {
        #if DEBUG
        if UITestInboxSeed.isActive { return InboxRulesAPI(transport: UITestInboxSeed.server) }
        #endif
        return InboxRulesAPI(transport: SupabaseInboxTransport(supabase: SupabaseManager.shared))
    }

    private func send(_ name: String, _ body: [String: Any]) async throws -> Data {
        let reply: (status: Int, data: Data)
        do { reply = try await transport.rpc(name, body) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        return reply.data
    }

    private func call<T: Decodable>(_ name: String, _ body: [String: Any], as type: T.Type) async throws -> T {
        let data = try await send(name, body)
        do { return try JSONDecoder().decode(T.self, from: data) }
        catch { throw InboxAPIError.malformed }
    }

    func rules() async throws -> InboxRulesReply { try await call("inbox_rules", [:], as: InboxRulesReply.self) }

    /// `changes` holds any of `outcome` and `fields`; `[:]` keeps the target (accepting a suggestion, or confirming a
    /// paused or expired rule). The rule becomes the person's own.
    func edit(_ rule: InboxRule, changes: [String: Any]) async throws -> InboxRule {
        try await call("inbox_rule_edit", ["p_rule": Self.id(rule.id), "p_version": rule.version, "p_changes": changes], as: InboxRuleReply.self).rule
    }

    func setDisabled(_ rule: InboxRule, _ disabled: Bool) async throws -> InboxRule {
        try await call("inbox_rule_disable", ["p_rule": Self.id(rule.id), "p_version": rule.version, "p_disabled": disabled], as: InboxRuleReply.self).rule
    }

    /// Forgets the rule and what it learned from. A rule that is already gone counts as done.
    func reset(_ rule: InboxRule) async throws {
        do { _ = try await send("inbox_rule_reset", ["p_rule": Self.id(rule.id), "p_version": rule.version]) }
        catch InboxAPIError.refused(.notFound, _) { return }
    }

    func resetAll() async throws { _ = try await send("inbox_rules_reset", [:]) }

    /// "Always do this": an explicit rule for the action's most specific scope. `no_scope` comes back as `.refused(.unknown, ...)`.
    func fromAction(_ action: UUID, outcome: String = "file", fields: [String: Any] = [:]) async throws -> InboxRule {
        try await call("inbox_rule_from_action", ["p_action": Self.id(action), "p_outcome": outcome, "p_fields": fields], as: InboxRuleReply.self).rule
    }

    private static func id(_ uuid: UUID) -> String { uuid.uuidString.lowercased() }
}

/// What a rule offers the person, by state, and the words for it.
nonisolated enum InboxRulesText {
    enum Action: String, Equatable, Sendable { case use, edit, pause, resume, reset }

    static func stateLabel(_ state: String) -> String {
        switch state {
        case "active": return "Active"
        case "suggested": return "Suggested"
        case "conflict", "disabled": return "Paused"
        case "expired": return "Expired"
        default: return "Suggested"
        }
    }

    /// The buttons a rule in [state] shows, in order. Reset is always last.
    static func actions(for state: String) -> [Action] {
        switch state {
        case "active": return [.edit, .pause, .reset]
        case "suggested": return [.use, .edit, .reset]
        case "conflict": return [.use, .edit, .reset]
        case "expired": return [.use, .reset]
        case "disabled": return [.resume, .reset]
        default: return [.reset]
        }
    }

    static func title(_ action: Action) -> String {
        switch action {
        case .use: return "Use This Rule"
        case .edit: return "Edit…"
        case .pause: return "Pause"
        case .resume: return "Resume"
        case .reset: return "Reset"
        }
    }

    /// What a rule does, in one line.
    static func target(_ rule: InboxRule) -> String {
        if rule.outcome == "dismiss" { return "Suggest Dismissing" }
        if let hint = rule.listHint, !hint.isEmpty { return "File in “\(hint)”" }
        return "File"
    }

    static func scope(_ rule: InboxRule) -> String {
        switch (rule.domain, rule.signal) {
        case ("receipt", _): return "Receipts from \(rule.label)"
        case ("recipe", _): return "Recipes from \(rule.label)"
        case ("booking", _): return "Bookings from \(rule.label)"
        default: return "Links from \(rule.label)"
        }
    }

    /// The line on a row the policy filed (or held back) by a rule, from the action's stored `match.rule`.
    /// "Filed by your rule: …" only when the rule filed it; otherwise the explanation alone.
    static func ruleNote(_ action: InboxActionRow) -> String? {
        guard let rule = action.match?["rule"], let text = rule["explanation"]?.string, !text.isEmpty else { return nil }
        if case .bool(true)? = rule["automated"], action.state != "proposed" { return "Filed by your rule: \(text)" }
        return text
    }

    /// Whether the row has no rule behind it yet, so "Always do this" has something to add.
    static func canOfferAlways(_ action: InboxActionRow) -> Bool {
        guard action.state == "applied" else { return false }
        if case .bool(true)? = action.match?["rule"]?["applied"] { return false }
        return true
    }

    /// The link a confirmed action filed into, so a rule from it can remember the list.
    static func fieldsFor(_ action: InboxActionRow) -> [String: Any] {
        if action.kind == "list.add_link", let hint = action.payload["list_hint"]?.string, !hint.isEmpty { return ["list_hint": hint] }
        return [:]
    }

    static func message(for error: InboxAPIError) -> String {
        switch error {
        case .refused(.staleVersion, _): return "That rule changed on another device. It has been reloaded."
        case .refused(.notFound, _): return "That rule is already gone."
        case .refused(.invalidRequest, _): return "That rule can't be saved like that."
        case .refused(.unknown, _): return "ClearList can't make a rule from this item."
        case .offline, .server: return "ClearList couldn't reach your rules. Check your connection and try again."
        default: return "ClearList couldn't save that. Try again."
        }
    }
}

/// What Settings ▸ Smart Inbox ▸ Learned Rules shows and does.
@MainActor @Observable
final class InboxRulesModel {
    private(set) var rules: [InboxRule] = []
    private(set) var automation = false
    private(set) var isLoaded = false
    private(set) var isWorking = false
    /// A plain sentence for the last failure, or nil.
    private(set) var message: String?

    @ObservationIgnored private let api: InboxRulesAPI

    init(api: InboxRulesAPI? = nil) { self.api = api ?? .live }

    func load() async {
        do {
            let reply = try await api.rules()
            rules = reply.rules
            automation = reply.automation
            isLoaded = true
            message = nil
        } catch let error as InboxAPIError {
            message = InboxRulesText.message(for: error)
        } catch { message = "ClearList couldn't read your rules." }
    }

    /// Accepts a suggestion, or confirms a paused or expired rule, keeping its target.
    func use(_ rule: InboxRule) async { await change(rule) { try await self.api.edit(rule, changes: [:]) } }

    func edit(_ rule: InboxRule, outcome: String, listHint: String?) async {
        var changes: [String: Any] = ["outcome": outcome]
        if outcome == "file" {
            let hint = listHint?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            changes["fields"] = rule.domain == "link" && !hint.isEmpty ? ["list_hint": hint] : [:] as [String: Any]
        } else {
            changes["fields"] = [:] as [String: Any]
        }
        await change(rule) { try await self.api.edit(rule, changes: changes) }
    }

    func pause(_ rule: InboxRule) async { await change(rule) { try await self.api.setDisabled(rule, true) } }
    func resume(_ rule: InboxRule) async { await change(rule) { try await self.api.setDisabled(rule, false) } }

    func reset(_ rule: InboxRule) async {
        await run {
            try await self.api.reset(rule)
            self.rules.removeAll { $0.id == rule.id }
        }
    }

    func resetAll() async {
        await run {
            try await self.api.resetAll()
            self.rules = []
        }
    }

    /// Replaces [rule] with the server's answer, so its state and explanation are the server's.
    private func change(_ rule: InboxRule, _ work: @escaping () async throws -> InboxRule) async {
        await run {
            let updated = try await work()
            if let index = self.rules.firstIndex(where: { $0.id == rule.id }) { self.rules[index] = updated } else { self.rules.insert(updated, at: 0) }
        }
    }

    private func run(_ work: @escaping () async throws -> Void) async {
        isWorking = true
        message = nil
        defer { isWorking = false }
        do { try await work() }
        catch let error as InboxAPIError {
            message = InboxRulesText.message(for: error)
            if case .refused(.staleVersion, _) = error { await load() }
        } catch { message = "ClearList couldn't save that. Try again." }
    }
}
