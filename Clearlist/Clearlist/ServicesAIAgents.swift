//
//  ServicesAIAgents.swift
//  Clearlist
//
//  Bring-your-own AI agents (docs/ai-agent-spec.md): a person connects their
//  own AI app (Claude, ChatGPT/Dots…) to the `mcp` Edge Function and lets it
//  work through lists they choose. Clearlist never calls an AI model; the
//  database decides what an agent may see and do (20261022120000_ai_agents).
//
//  This file: the status and mode vocabulary, applying the server's AI state
//  to the local models, the API calls, and `AIAgents`, which hides every AI
//  screen until the server supports them.
//

import Foundation
import SwiftData

// MARK: - Vocabulary

/// An item's AI state (list_items.ai_status).
enum AIStatus: String, CaseIterable {
    case idle, queued, working
    case needsInput = "needs_input"
    case done, failed

    init(_ raw: String) { self = AIStatus(rawValue: raw) ?? .idle }

    var title: String {
        switch self {
        case .idle: return "Not queued"
        case .queued: return "Waiting for your AI"
        case .working: return "Your AI is on it"
        case .needsInput: return "Your AI has a question"
        case .done: return "Done by your AI"
        case .failed: return "Your AI couldn't do this"
        }
    }

    var symbol: String {
        switch self {
        case .idle: return "circle.dashed"
        case .queued: return "clock"
        case .working: return "ellipsis.circle"
        case .needsInput: return "questionmark.circle.fill"
        case .done: return "sparkles"
        case .failed: return "exclamationmark.triangle.fill"
        }
    }
}

/// What an agent may do on a list (grocery_lists.ai_mode).
enum AIMode: String, CaseIterable, Identifiable {
    case readOnly = "read_only"
    case canComplete = "can_complete"
    case canCompleteAndNote = "can_complete_and_note"

    var id: String { rawValue }
    init(_ raw: String) { self = AIMode(rawValue: raw) ?? .readOnly }

    var title: String {
        switch self {
        case .readOnly: return "Read only"
        case .canComplete: return "Can tick off"
        case .canCompleteAndNote: return "Can tick off & add notes"
        }
    }

    var detail: String {
        switch self {
        case .readOnly: return "Your AI can read this list but not change anything."
        case .canComplete: return "Your AI works through items one at a time, ticks them off and saves a result."
        case .canCompleteAndNote: return "As above, and it can add notes to items. It never changes or removes what's there."
        }
    }

    /// Items wait for an agent only when it may tick them off.
    var queuesItems: Bool { self != .readOnly }
}

extension ListItem {
    var ai: AIStatus { AIStatus(aiStatus) }
}

extension ClearList {
    var ai: AIMode { AIMode(aiMode) }
    /// AI settings are the owner's: the list's owner, or anyone's personal list.
    var ownsAISettings: Bool { !isSharedRemotely || shareRole == "owner" }
    /// Shared with other people (not just synced for the owner's AI).
    var isSharedWithPeople: Bool { isSharedRemotely && !sharedForAIOnly }
    /// Items the person's AI finished: they leave the list for "Done by AI".
    var aiDoneItems: [ListItem] { items.filter { $0.isChecked && $0.ai == .done } }
    /// Ticked items that weren't done by AI: the "Collected" section.
    var plainCollectedItems: [ListItem] { items.filter { $0.isChecked && $0.ai != .done } }
    /// The AI is waiting for an answer on this list (its queue is paused).
    var aiHasQuestion: Bool { aiEnabled && items.contains { $0.ai == .needsInput && !$0.isChecked } }
}

/// The first line of an agent's text, for one-line previews.
func aiFirstLine(_ text: String?) -> String? {
    let line = text?.split(whereSeparator: \.isNewline).first.map(String.init)?
        .trimmingCharacters(in: .whitespaces)
        .replacingOccurrences(of: "**", with: "")
    return line?.isEmpty == false ? line : nil
}

// MARK: - Applying the server's AI state

/// Item AI state arrives with the row (pull or realtime) and is applied as
/// sent: only the agent and the queue functions change it, and the app never
/// pushes it back. Rows from a server without the AI columns change nothing.
enum AIItemState {
    @discardableResult
    static func receive(_ remote: RemoteListItem, into item: ListItem) -> Bool {
        guard let status = remote.aiStatus else { return false }
        let changed = item.aiStatus != status
        if changed { item.aiStatus = status }
        if item.aiResult != remote.aiResult { item.aiResult = remote.aiResult }
        if item.aiQuestion != remote.aiQuestion { item.aiQuestion = remote.aiQuestion }
        if item.aiAnswer != remote.aiAnswer { item.aiAnswer = remote.aiAnswer }
        if item.aiClaimedBy != remote.aiClaimedBy { item.aiClaimedBy = remote.aiClaimedBy }
        return changed
    }
}

/// The owner's AI settings arrive with the list row.
enum AIListSettings {
    static func receive(_ remote: RemoteList, into list: ClearList) {
        if let enabled = remote.aiEnabled, list.aiEnabled != enabled { list.aiEnabled = enabled }
        if let mode = remote.aiMode, list.aiMode != mode { list.aiMode = mode }
        if remote.aiEnabled != nil, list.aiBrief != remote.aiBrief { list.aiBrief = remote.aiBrief }
        if let own = remote.aiOnlyOwnItems, list.aiOnlyOwnItems != own { list.aiOnlyOwnItems = own }
        if let paused = remote.aiPaused, list.aiPaused != paused { list.aiPaused = paused }
    }

    /// What the app shows the moment the owner saves. Which items join or
    /// leave the queue is the server's call; those changes arrive live.
    @MainActor static func apply(_ settings: AIListSettingsValue, to list: ClearList) {
        list.aiEnabled = settings.enabled
        list.aiMode = settings.mode.rawValue
        list.aiBrief = settings.brief
        list.aiOnlyOwnItems = settings.onlyOwnItems
    }
}

/// The settings the AI sheet edits.
struct AIListSettingsValue: Equatable {
    var enabled = false
    var mode = AIMode.canComplete
    var brief: String? = nil
    var onlyOwnItems = true

    init(enabled: Bool = false, mode: AIMode = .canComplete, brief: String? = nil, onlyOwnItems: Bool = true) {
        self.enabled = enabled; self.mode = mode; self.brief = brief; self.onlyOwnItems = onlyOwnItems
    }

    init(_ list: ClearList) {
        self.init(enabled: list.aiEnabled, mode: list.aiEnabled ? list.ai : .canComplete,
                  brief: list.aiBrief, onlyOwnItems: list.aiOnlyOwnItems)
    }

    static let briefLimit = 2_000
}

// MARK: - Server shapes

struct AICapabilities: Decodable, Equatable {
    let version: Int
    let consentedAt: String?
    let callsPerMinute: Int
    let callsPerDay: Int
    let slackBridge: Bool

    enum CodingKeys: String, CodingKey {
        case version
        case consentedAt = "consented_at"
        case callsPerMinute = "calls_per_minute"
        case callsPerDay = "calls_per_day"
        case slackBridge = "slack_bridge"
    }
}

/// The Slack bridge as the owner sees it: never the URL, only its end.
struct AISlackHook: Decodable, Equatable {
    let last4: String
    let mention: String?
}

struct AIListSettingsReply: Decodable {
    let enabled: Bool
    let mode: String
    let brief: String?
    let onlyOwnItems: Bool
    let slack: AISlackHook?

    enum CodingKeys: String, CodingKey {
        case enabled, mode, brief, slack
        case onlyOwnItems = "only_own_items"
    }
}

/// One connected AI app: Supabase Auth's OAuth grant, plus what the consent
/// page recorded and when it was last used. Any website can register an app
/// calling itself "Claude", so `name` is the one the database worked out
/// (verified, "App on your computer (…)" or "Unverified app (host)"), and
/// `redirectHost` is where it sends people back.
struct ConnectedAIApp: Identifiable, Equatable {
    let clientID: String
    var name: String
    var permissions: [String]
    var connectedAt: Date?
    var lastUsedAt: Date?
    var verified = false
    var redirectHost: String?

    var id: String { clientID }

    /// "Verified", or "Unverified · evil.example" so the person sees where it really goes.
    var trustLabel: String {
        if verified { return "Verified" }
        let host = redirectHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return host.isEmpty ? "Unverified" : "Unverified · \(host)"
    }

    var permissionSummary: String {
        let canTick = permissions.contains("items:complete"), canNote = permissions.contains("items:note")
        switch (canTick, canNote) {
        case (true, true): return "Can read AI lists, tick off items and add notes"
        case (true, false): return "Can read AI lists and tick off items"
        case (false, true): return "Can read AI lists and add notes"
        case (false, false): return "Can read AI lists"
        }
    }
}

/// Supabase Auth's grant listing (GET /auth/v1/user/oauth/grants). Accepts
/// both the flat shape in the docs and a nested `client` object.
struct OAuthGrantRow: Decodable {
    let clientID: String
    let clientName: String?
    let scopes: [String]
    let createdAt: String?

    private enum Keys: String, CodingKey { case client, client_id, client_name, scopes, scope, created_at, granted_at }
    private enum ClientKeys: String, CodingKey { case id, name }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        if let nested = try? c.nestedContainer(keyedBy: ClientKeys.self, forKey: .client) {
            clientID = try nested.decode(String.self, forKey: .id)
            clientName = try nested.decodeIfPresent(String.self, forKey: .name)
        } else {
            clientID = try c.decode(String.self, forKey: .client_id)
            clientName = try c.decodeIfPresent(String.self, forKey: .client_name)
        }
        if let list = try? c.decode([String].self, forKey: .scopes) {
            scopes = list
        } else {
            scopes = (try c.decodeIfPresent(String.self, forKey: .scope))?.split(separator: " ").map(String.init) ?? []
        }
        createdAt = try c.decodeIfPresent(String.self, forKey: .created_at) ?? c.decodeIfPresent(String.self, forKey: .granted_at)
    }
}

struct AIClientPermissionRow: Decodable {
    let clientID: String
    let clientName: String?
    let scopes: [String]
    let grantedAt: String?
    let lastUsedAt: String?
    /// Set by the database from Supabase Auth's record of the app, never by the page.
    let verified: Bool?
    let redirectHost: String?

    enum CodingKeys: String, CodingKey {
        case scopes, verified
        case clientID = "client_id"
        case clientName = "client_name"
        case grantedAt = "granted_at"
        case lastUsedAt = "last_used_at"
        case redirectHost = "redirect_host"
    }
}

/// One ai_audit_log row.
struct AIActivityRow: Decodable, Identifiable, Equatable {
    let id: Int
    let actor: String
    let action: String
    let detail: Detail
    let createdAt: String

    struct Detail: Decodable, Equatable {
        var item: String? = nil
        var list: String? = nil
        var clientName: String? = nil
        var claimedBy: String? = nil
        var summary: String? = nil
        var question: String? = nil
        var answer: String? = nil
        var reason: String? = nil
        var status: String? = nil
        var mode: String? = nil
        var enabled: Bool? = nil
        var explanation: String? = nil

        enum CodingKeys: String, CodingKey {
            case item, list, summary, question, answer, reason, status, mode, enabled, explanation
            case clientName = "client_name"
            case claimedBy = "claimed_by"
        }
    }

    enum CodingKeys: String, CodingKey {
        case id, actor, action, detail
        case createdAt = "created_at"
    }
}

/// When a connected app last looked at a list (ai_list_checks).
struct AIListCheck: Decodable, Equatable {
    let listID: UUID
    let clientName: String?
    let checkedAt: Date

    enum CodingKeys: String, CodingKey {
        case listID = "list_id"
        case clientName = "client_name"
        case checkedAt = "checked_at"
    }

    init(listID: UUID, clientName: String?, checkedAt: Date) {
        self.listID = listID; self.clientName = clientName; self.checkedAt = checkedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        listID = try c.decode(UUID.self, forKey: .listID)
        clientName = try c.decodeIfPresent(String.self, forKey: .clientName)
        guard let date = SupabaseTimestamp.parse(try c.decode(String.self, forKey: .checkedAt)) else {
            throw DecodingError.dataCorruptedError(forKey: .checkedAt, in: c, debugDescription: "Unreadable time")
        }
        checkedAt = date
    }

    /// "Claude", or "Your AI" when the app never said its name.
    var agent: String { clientName.flatMap { $0.isEmpty ? nil : $0 } ?? "Your AI" }

    /// Queued work the agent hasn't looked at for this long suggests its schedule stopped.
    static let quietAfter: TimeInterval = 3 * 60 * 60
}

// MARK: - Plain-English activity

enum AIActivityText {
    /// "Claude ticked off ‘Find a plumber’".
    static func sentence(_ row: AIActivityRow, names: [String: String] = [:]) -> String {
        let d = row.detail
        let who: String
        switch row.actor {
        case "user": who = "You"
        case "system": who = "Clearlist"
        default: who = d.clientName ?? names[row.actor] ?? "Your AI app"
        }
        let item = d.item.map { "‘\($0)’" } ?? "an item"
        let list = d.list.map { "‘\($0)’" } ?? "a list"
        switch row.action {
        case "claimed": return "\(who) started \(item)"
        case "completed": return "\(who) ticked off \(item)"
        case "note_added": return "\(who) added a note to \(item)"
        case "asked": return "\(who) asked about \(item)" + (d.question.map { ": \($0)" } ?? "")
        case "released": return d.status == "failed" ? "\(who) couldn't do \(item)" : "\(who) handed back \(item)"
        case "claim_expired":
            let agent = d.claimedBy.flatMap { names[$0] } ?? "Your AI app"
            return d.status == "failed" ? "\(item) stopped after 3 tries" : "\(item) went back in the queue: \(agent) stopped responding"
        case "could_not_do": return "\(who) couldn't do \(item)" + (d.explanation.map { ": \($0)" } ?? "")
        case "answered": return "You answered about \(item)"
        case "redo": return "You sent \(item) back to redo" + (d.answer.map { ": \($0)" } ?? "")
        case "paused": return "You paused AI on \(list)"
        case "resumed": return "You resumed AI on \(list)"
        case "retried": return "You retried \(item)"
        case "settings_changed":
            guard d.enabled == true else { return "You turned AI off for \(list)" }
            return "You let your AI work on \(list) (\(AIMode(d.mode ?? "").title.lowercased()))"
        case "consented": return "You turned on AI agent access"
        case "app_connected": return "You connected \(d.clientName ?? "an AI app")"
        case "app_disconnected": return "You disconnected \(d.clientName ?? "an AI app")"
        case "slack_connected": return "You connected Slack to \(list)"
        case "slack_disconnected": return "You disconnected Slack"
        default: return "\(who): \(row.action.replacingOccurrences(of: "_", with: " "))"
        }
    }

    static func symbol(_ action: String) -> String {
        switch action {
        case "completed": return "checkmark.circle.fill"
        case "claimed": return "play.circle"
        case "note_added": return "note.text"
        case "asked": return "questionmark.circle"
        case "released", "claim_expired": return "arrow.uturn.backward.circle"
        case "could_not_do": return "exclamationmark.bubble"
        case "answered", "retried", "redo": return "arrow.clockwise.circle"
        case "paused", "resumed": return "pause.circle"
        case "app_connected", "app_disconnected": return "link"
        case "slack_connected", "slack_disconnected": return "bubble.left.and.bubble.right"
        default: return "gearshape"
        }
    }
}

// MARK: - Connecting an agent

enum AIConnect {
    /// The MCP server URL people paste into their AI app.
    static let serverURL = "\(SupabaseManager.Config.supabaseURL)/functions/v1/mcp"
    static let policyVersion = "2026-10-22"
    static let privacyURL = URL(string: "https://clearl1st.mwbm.io/privacy")!

    static let claudePrompt = "Every hour, check my Clearlist AI lists. For each list with queued items, claim the next item, complete it following the list's brief, and repeat until the list is empty or an item needs my input."
    static let dotsPrompt = "Keep my Clearlist AI lists moving. Whenever you check in, look at my Clearlist AI lists. For each list with queued items, claim the next item, do only that task following the list's brief, then complete it, ask me if it's unclear or needs a purchase, message or booking, or hand it back if you can't do it. Repeat until the list is empty or an item needs my input."
}

// MARK: - API

extension SupabaseManager {
    /// Nil when the server has no AI agent support yet (404).
    func fetchAICapabilities() async throws -> AICapabilities? {
        do {
            let data = try await sharingRequest(path: "/rest/v1/rpc/ai_capabilities", method: "POST", body: [String: String]())
            return try decoder.decode(AICapabilities.self, from: data)
        } catch SupabaseError.httpError(let status, _) where status == 404 {
            return nil
        }
    }

    func recordAIConsent() async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/ai_record_consent", method: "POST",
                                     body: ["p_policy_version": AIConnect.policyVersion])
    }

    func fetchAIListSettings(listID: UUID) async throws -> AIListSettingsReply {
        let data = try await sharingRequest(path: "/rest/v1/rpc/ai_list_settings", method: "POST",
                                            body: ["p_list_id": listID.uuidString.lowercased()])
        return try decoder.decode(AIListSettingsReply.self, from: data)
    }

    func setAIListSettings(listID: UUID, _ settings: AIListSettingsValue) async throws -> AIListSettingsReply {
        let body: [String: Any] = [
            "p_list_id": listID.uuidString.lowercased(),
            "p_enabled": settings.enabled,
            "p_mode": settings.mode.rawValue,
            "p_brief": settings.brief.map { $0 as Any } ?? NSNull(),
            "p_only_own_items": settings.onlyOwnItems,
        ]
        let data = try await sharingRequest(path: "/rest/v1/rpc/set_list_ai_settings", method: "POST", body: body)
        return try decoder.decode(AIListSettingsReply.self, from: data)
    }

    func setAIListPaused(listID: UUID, paused: Bool) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/set_list_ai_paused", method: "POST",
                                     body: ["p_list_id": listID.uuidString.lowercased(), "p_paused": paused])
    }

    /// Answers the agent's question (resuming the list's queue), retries, or
    /// sends a done item back with feedback (it comes off the done list).
    func requeueAIItem(itemID: UUID, answer: String?) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/ai_requeue_item", method: "POST", body: [
            "p_item_id": itemID.uuidString.lowercased(),
            "p_answer": answer.map { $0 as Any } ?? NSNull(),
        ])
    }

    func setAISlackWebhook(listID: UUID, url: String, mention: String?) async throws -> AISlackHook {
        let data = try await sharingRequest(path: "/rest/v1/rpc/ai_set_slack_webhook", method: "POST", body: [
            "p_list_id": listID.uuidString.lowercased(), "p_url": url,
            "p_mention": mention.map { $0 as Any } ?? NSNull(),
        ])
        return try decoder.decode(AISlackHook.self, from: data)
    }

    func clearAISlackWebhook(listID: UUID) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/ai_clear_slack_webhook", method: "POST",
                                     body: ["p_list_id": listID.uuidString.lowercased()])
    }

    func fetchAIActivity(limit: Int = 100) async throws -> [AIActivityRow] {
        let data = try await sharingRequest(
            path: "/rest/v1/ai_audit_log?select=id,actor,action,detail,created_at&order=created_at.desc,id.desc&limit=\(limit)",
            method: "GET")
        return try decoder.decode([AIActivityRow].self, from: data)
    }

    /// Supabase Auth's grants joined with the permissions the consent page saved.
    func fetchConnectedAIApps() async throws -> [ConnectedAIApp] {
        let grants = try decoder.decode([OAuthGrantRow].self,
                                        from: try await sharingRequest(path: "/auth/v1/user/oauth/grants", method: "GET"))
        let permissions = try decoder.decode([AIClientPermissionRow].self, from: try await sharingRequest(
            path: "/rest/v1/ai_client_permissions?select=client_id,client_name,verified,redirect_host,scopes,granted_at,last_used_at",
            method: "GET"))
        return Self.connectedAIApps(grants: grants, permissions: permissions)
    }

    /// The grant's own name is whatever the app called itself, so the
    /// database's name (and whether it's verified) wins.
    static func connectedAIApps(grants: [OAuthGrantRow], permissions: [AIClientPermissionRow]) -> [ConnectedAIApp] {
        let byClient = Dictionary(permissions.map { ($0.clientID, $0) }, uniquingKeysWith: { first, _ in first })
        return grants.map { grant in
            let saved = byClient[grant.clientID]
            return ConnectedAIApp(
                clientID: grant.clientID,
                name: saved?.clientName ?? grant.clientName ?? "AI app",
                permissions: saved?.scopes ?? ["lists:read"],
                connectedAt: SupabaseTimestamp.parse(grant.createdAt ?? saved?.grantedAt),
                lastUsedAt: SupabaseTimestamp.parse(saved?.lastUsedAt),
                verified: saved?.verified ?? false,
                redirectHost: saved?.redirectHost)
        }.sorted { ($0.lastUsedAt ?? .distantPast, $0.name) > ($1.lastUsedAt ?? .distantPast, $1.name) }
    }

    /// Revoking the grant ends the app's sessions in Supabase Auth, so it
    /// stops at its next request; then its saved permissions go too.
    func revokeAIApp(clientID: String) async throws {
        guard let id = clientID.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-_"))) else {
            throw SupabaseError.invalidURL
        }
        _ = try await sharingRequest(path: "/auth/v1/user/oauth/grants?client_id=\(id)", method: "DELETE")
        _ = try await sharingRequest(path: "/rest/v1/rpc/ai_forget_client", method: "POST", body: ["p_client_id": clientID])
    }

    /// When connected apps last looked at the AI lists this account can see.
    func fetchAIListChecks() async throws -> [AIListCheck] {
        let data = try await sharingRequest(path: "/rest/v1/ai_list_checks?select=list_id,client_name,checked_at", method: "GET")
        return try decoder.decode([AIListCheck].self, from: data)
    }

    /// Display names of connected apps by client id ("Working · Claude").
    func fetchAIClientNames() async throws -> [String: String] {
        let rows = try decoder.decode([AIClientPermissionRow].self, from: try await sharingRequest(
            path: "/rest/v1/ai_client_permissions?select=client_id,client_name,scopes,granted_at,last_used_at", method: "GET"))
        return Dictionary(rows.compactMap { row in row.clientName.map { (row.clientID, $0) } }, uniquingKeysWith: { first, _ in first })
    }
}

// MARK: - AIAgents

/// The app's view of AI agent access: whether the server supports it (every
/// AI screen stays hidden until it does), the person's consent, and the
/// actions the AI screens take.
@MainActor @Observable
final class AIAgents {
    static let shared = AIAgents()

    private(set) var capabilities: AICapabilities?
    /// Display names of connected apps by OAuth client id.
    private(set) var clientNames: [String: String] = [:]
    /// When a connected app last looked at each list ("Claude checked 10 min ago").
    private(set) var lastChecks: [UUID: AIListCheck] = [:]
    private var checksFetchedAt: Date?
    private var checkedScope: String?

    var isAvailable: Bool { capabilities != nil }
    var hasConsented: Bool { capabilities?.consentedAt != nil }

    #if DEBUG
    /// `-ClearlistAIPreview`: AI screens with sample data and no server, for
    /// UI tests and screenshots.
    let isPreview = ProcessInfo.processInfo.arguments.contains("-ClearlistAIPreview")
    #else
    let isPreview = false
    #endif

    private var supabase: SupabaseManager { .shared }

    /// Checks once per account whether the server supports AI agents.
    func refresh(force: Bool = false) async {
        if isPreview {
            if capabilities == nil {
                capabilities = AICapabilities(version: 1, consentedAt: nil, callsPerMinute: 60, callsPerDay: 2000, slackBridge: true)
                clientNames = ["preview-claude": "Claude"]
            }
            return
        }
        guard supabase.isAuthenticated else { capabilities = nil; checkedScope = nil; lastChecks = [:]; return }
        let scope = supabase.accountScope
        guard force || checkedScope != scope else { return }
        do {
            capabilities = try await supabase.fetchAICapabilities()
            checkedScope = scope
            if capabilities != nil { clientNames = (try? await supabase.fetchAIClientNames()) ?? clientNames }
        } catch {
            // Offline or a transient error: try again next time.
        }
    }

    /// The last look at `list` by a connected app, if any.
    func lastCheck(for list: ClearList) -> AIListCheck? {
        if isPreview, list.aiEnabled, lastChecks[list.id] == nil {
            return AIListCheck(listID: list.id, clientName: "Claude", checkedAt: Date().addingTimeInterval(-12 * 60))
        }
        return lastChecks[list.id]
    }

    /// Reloads `lastChecks` (at most every 20 seconds unless forced) and tells
    /// the widget. Quietly keeps the old values when offline.
    func refreshChecks(force: Bool = false) async {
        guard !isPreview, isAvailable, supabase.isAuthenticated else { return }
        if !force, let last = checksFetchedAt, Date().timeIntervalSince(last) < 20 { return }
        checksFetchedAt = Date()
        guard let checks = try? await supabase.fetchAIListChecks() else { return }
        let updated = Dictionary(checks.map { ($0.listID, $0) }, uniquingKeysWith: { first, _ in first })
        if updated != lastChecks {
            lastChecks = updated
            NotificationCenter.default.post(name: .aiChecksChanged, object: nil)
        }
    }

    func name(ofClient clientID: String?) -> String {
        clientID.flatMap { clientNames[$0] } ?? "your AI"
    }

    func consent() async throws {
        if !isPreview { try await supabase.recordAIConsent() }
        UserDefaults.standard.set(Date(), forKey: "clearlist.aiConsentAt")
        if let c = capabilities {
            capabilities = AICapabilities(version: c.version, consentedAt: SupabaseTimestamp.string(from: Date()),
                                          callsPerMinute: c.callsPerMinute, callsPerDay: c.callsPerDay, slackBridge: c.slackBridge)
        }
    }

    func settings(for list: ClearList) async throws -> AISlackHook? {
        guard !isPreview else { return nil }
        return try await supabase.fetchAIListSettings(listID: list.id).slack
    }

    /// Saves the owner's settings. Switching AI on for a personal list first
    /// syncs it like a shared one (with nobody invited) so the agent's work
    /// reaches every device live.
    func save(_ settings: AIListSettingsValue, for list: ClearList) async throws {
        if !isPreview {
            if settings.enabled { try await SharedListSyncEngine.shared.publishForAI(list) }
            _ = try await supabase.setAIListSettings(listID: list.id, settings)
        }
        AIListSettings.apply(settings, to: list)
        try? list.modelContext?.save()
    }

    /// "AI can see this list": switches AI on (with the list's last mode, or
    /// "Can tick off") or off. The caller asks for consent first.
    func setVisible(_ visible: Bool, for list: ClearList) async throws {
        var value = AIListSettingsValue(list)
        value.enabled = visible
        try await save(value, for: list)
    }

    /// Pauses or resumes the agent's queue; the list stays visible to it.
    func setPaused(_ paused: Bool, for list: ClearList) async throws {
        if !isPreview { try await supabase.setAIListPaused(listID: list.id, paused: paused) }
        list.aiPaused = paused
        try? list.modelContext?.save()
    }

    /// Sends a done item back to the agent with the person's feedback.
    func redo(_ item: ListItem, feedback: String?) async throws {
        if !isPreview { try await supabase.requeueAIItem(itemID: item.id, answer: feedback) }
        item.aiAnswer = feedback
        item.aiStatus = AIStatus.queued.rawValue
        item.isChecked = false
        item.checkedAt = nil
        item.checkedBy = nil
        try? item.modelContext?.save()
    }

    func answer(_ item: ListItem, with answer: String?) async throws {
        if !isPreview { try await supabase.requeueAIItem(itemID: item.id, answer: answer) }
        // The server's echo of the person's own change is skipped; show it now.
        if item.ai == .needsInput { item.aiAnswer = answer }
        item.aiStatus = AIStatus.queued.rawValue
        try? item.modelContext?.save()
    }

    func connectSlack(_ url: String, mention: String?, for list: ClearList) async throws -> AISlackHook {
        guard !isPreview else { return AISlackHook(last4: String(url.suffix(4)), mention: mention) }
        return try await supabase.setAISlackWebhook(listID: list.id, url: url, mention: mention)
    }

    func disconnectSlack(for list: ClearList) async throws {
        if !isPreview { try await supabase.clearAISlackWebhook(listID: list.id) }
    }

    func activity() async throws -> [AIActivityRow] {
        guard !isPreview else { return Self.previewActivity }
        return try await supabase.fetchAIActivity()
    }

    func connectedApps() async throws -> [ConnectedAIApp] {
        guard !isPreview else {
            return [ConnectedAIApp(clientID: "preview-claude", name: "Claude", permissions: ["lists:read", "items:complete", "items:note"],
                                   connectedAt: Date().addingTimeInterval(-86_400 * 3), lastUsedAt: Date().addingTimeInterval(-600),
                                   verified: true, redirectHost: "claude.ai")]
        }
        let apps = try await supabase.fetchConnectedAIApps()
        for app in apps { clientNames[app.clientID] = app.name }
        return apps
    }

    func revoke(_ app: ConnectedAIApp) async throws {
        if !isPreview { try await supabase.revokeAIApp(clientID: app.clientID) }
    }

    private static let previewActivity: [AIActivityRow] = {
        let now = SupabaseTimestamp.string(from: Date())
        let earlier = SupabaseTimestamp.string(from: Date().addingTimeInterval(-3_600))
        return [
            AIActivityRow(id: 3, actor: "preview-claude", action: "completed",
                          detail: .init(item: "Find a plumber", clientName: "Claude"), createdAt: now),
            AIActivityRow(id: 2, actor: "preview-claude", action: "asked",
                          detail: .init(item: "Book the venue", clientName: "Claude", question: "Saturday or Sunday?"), createdAt: earlier),
            AIActivityRow(id: 1, actor: "user", action: "settings_changed",
                          detail: .init(list: "Wedding", mode: "can_complete_and_note", enabled: true), createdAt: earlier),
        ]
    }()
}

extension Notification.Name {
    /// `AIAgents.lastChecks` changed: the AI widget's snapshot is out of date.
    static let aiChecksChanged = Notification.Name("clearlist.aiChecksChanged")
}

// MARK: - Widget

/// The "AI questions" widget's snapshot: what the person's AI needs from them,
/// and how each AI list is doing. Written with the other widget data.
enum AIWidgetData {
    static func snapshot(of lists: [ClearList], checks: (ClearList) -> AIListCheck?, now: Date = Date()) -> WidgetAISnapshot {
        let calendar = Calendar.current
        let aiLists = lists.filter(\.aiEnabled)
        var questions: [WidgetAISnapshot.Question] = []
        var statuses: [WidgetAISnapshot.ListStatus] = []
        var doneToday = 0
        for list in aiLists {
            let items = list.orderedItems
            for item in items where item.ai == .needsInput && !item.isChecked {
                questions.append(.init(listID: list.id.uuidString, listName: list.name, accentColorHex: list.accentColorHex,
                                       itemID: item.id.uuidString, itemName: item.name, question: item.aiQuestion ?? ""))
            }
            doneToday += items.filter { $0.ai == .done && $0.isChecked && ($0.checkedAt.map { calendar.isDate($0, inSameDayAs: now) } ?? false) }.count
            let check = checks(list)
            statuses.append(.init(listID: list.id.uuidString, listName: list.name, accentColorHex: list.accentColorHex,
                                  queued: items.filter { $0.ai == .queued && !$0.isChecked }.count,
                                  working: items.first { $0.ai == .working }?.name,
                                  paused: list.aiPaused, agent: check?.agent, lastCheckedAt: check?.checkedAt))
        }
        return WidgetAISnapshot(questions: questions, lists: statuses, doneToday: doneToday)
    }
}
