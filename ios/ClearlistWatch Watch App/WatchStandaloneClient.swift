//
//  WatchStandaloneClient.swift
//  ClearlistWatch
//
//  A Family Setup Watch with no phone talks to the server itself (docs/widgets/DESIGN.md §8.6, W36). REST with the
//  API_CONTRACT §0.1 headers: Sign in with Apple (§1.1) with a refresh that runs once at a time (§1.2); pulls of the
//  account's live lists, their items and members (RLS decides what it sees); writes for ticks (§5.3), adds (§5.2) and
//  reviews (§3.39); and Join with a Code (§3.44). BUILT BUT OFF: nothing starts it while `CLEARLIST_WATCH_STANDALONE` is
//  not set (DESIGN §13), and the server's own switch is off too, which `WatchJoinCode` handles.
//

import Foundation

// MARK: - Transport

/// What the client needs from the network, so tests can answer for it.
protocol WatchTransport {
    func send(_ request: URLRequest) async throws -> (data: Data, status: Int)
}

struct URLSessionWatchTransport: WatchTransport {
    func send(_ request: URLRequest) async throws -> (data: Data, status: Int) {
        let (data, response) = try await URLSession.shared.data(for: request)
        return (data, (response as? HTTPURLResponse)?.statusCode ?? 0)
    }
}

/// A non-2xx answer: the status, and the `code`, `message` and `hint` of Supabase's error body.
struct WatchHTTPError: Error, Equatable {
    let status: Int
    let code: String?
    let message: String?
    let hint: String?

    init(status: Int, body: Data) {
        self.status = status
        let object = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
        code = object?["code"] as? String
        message = (object?["message"] as? String) ?? (object?["error"] as? String) ?? (object?["msg"] as? String)
        hint = object?["hint"] as? String
    }
}

enum WatchClientError: Error, Equatable {
    case notSignedIn
    case badReply
}

// MARK: - Rows

/// A `grocery_lists` row, as much as the Watch reads (API_CONTRACT §2.1, §13.1).
nonisolated struct WatchRemoteList: Decodable, Equatable {
    var id: String
    var user_id: String?
    var name: String
    var emoji: String?
    var list_type: String?
    var accent_color_hex: String?
    var is_pinned: Bool?
    var is_archived: Bool?
    var deleted_at: String?
    var layout: String?
    var event_at: String?
    var rule_members_add: Bool?
    var rule_members_tick: Bool?
    var rule_tick_approval: Bool?
    var rule_members_clear: Bool?
    var rule_members_delete_own: Bool?
}

/// A `list_items` row (API_CONTRACT §2.2, §2.2a).
nonisolated struct WatchRemoteItem: Decodable, Equatable {
    var id: String
    var list_id: String
    var name: String
    var emoji: String?
    var quantity: Double?
    var unit: String?
    var category: String?
    var sort_order: Int?
    var is_checked: Bool
    var added_by: String?
    var user_id: String?
    var assignee_id: String?
    var assignee_name: String?
    var due_at: String?
    var deleted_at: String?
    var crossed_out_at: String?
    var tick_pending_by: String?
    var tick_pending_at: String?
    var tick_pending_name: String?
    var removed_at: String?
}

/// The members state of `clearlist_list_members` (§3.31), the part the Watch reads.
nonisolated struct WatchMembers: Decodable, Equatable {
    struct Member: Decodable, Equatable {
        var userId: String
        var role: String?
        var displayName: String?
    }
    var myRole: String
    var canManageMembers: Bool
    var members: [Member]

    func name(of user: String) -> String? { members.first { $0.userId.lowercased() == user.lowercased() }?.displayName }
}

// MARK: - Snapshots

/// The lists as the Watch shows them, from the rows: the same rules as the phone's `widgetSnapshots` (W10, W12), with
/// `ItemRules` from `ModelsItemRules.swift`.
enum WatchSnapshotBuilder {
    static func make(lists: [WatchRemoteList], items: [String: [WatchRemoteItem]], members: [String: WatchMembers],
                     me: String, scope: String) -> [WidgetListSnapshot] {
        let me = me.lowercased()
        return lists.filter { $0.deleted_at == nil && $0.is_archived != true && $0.layout != "group" }.map { list in
            let state = members[list.id.lowercased()]
            let isOwner = list.user_id?.lowercased() == me
            let actor: ItemActor
            if let state { actor = ItemActor(role: state.myRole, isAdmin: state.canManageMembers, userID: me) }
            else if isOwner { actor = ItemActor(role: "owner", isAdmin: true, userID: me) }
            else { actor = ItemActor(role: "editor", isAdmin: false, userID: me) }
            let rules = ListRules(membersAdd: list.rule_members_add ?? true, membersTick: list.rule_members_tick ?? true,
                                  tickApproval: list.rule_tick_approval ?? false, membersClear: list.rule_members_clear ?? true,
                                  membersDeleteOwn: list.rule_members_delete_own ?? true)
            let shared = (state?.members.count ?? 0) > 1 || !isOwner
            let isAdmin = ItemRules.canReview(actor)
            let rows = (items[list.id.lowercased()] ?? [])
                .filter { $0.deleted_at == nil && $0.removed_at == nil && $0.crossed_out_at == nil }
                .sorted { ($0.sort_order ?? 0) < ($1.sort_order ?? 0) }
            let snapshotItems = rows.map { item -> WidgetItemSnapshot in
                let pending = item.tick_pending_by != nil && !item.is_checked
                let mine = pending && item.tick_pending_by?.lowercased() == me
                let facts = RuleItemFacts(addedBy: item.user_id, isTicked: item.is_checked, isPending: pending)
                let adder: String? = shared && item.user_id?.lowercased() != me ? item.added_by.flatMap { $0.isEmpty ? nil : $0 } : nil
                return WidgetItemSnapshot(
                    id: item.id.lowercased(), name: item.name, emoji: item.emoji ?? "", quantity: item.quantity ?? 1,
                    unit: item.unit ?? "each", isChecked: item.is_checked, category: item.category,
                    isPending: pending ? true : nil, tick: ItemRules.widgetTick(actor, rules, facts),
                    pendingMine: mine ? true : nil,
                    pendingBy: pending && (isAdmin || mine) ? item.tick_pending_name : nil,
                    pendingAt: pending ? WatchTimestamps.date(item.tick_pending_at) : nil,
                    addedBy: adder, assignee: item.assignee_name,
                    assignedToMe: item.assignee_id?.lowercased() == me ? true : nil,
                    dueAt: WatchTimestamps.date(item.due_at))
            }
            return WidgetListSnapshot(
                id: list.id.lowercased(), name: list.name, emoji: list.emoji ?? "", accentColorHex: list.accent_color_hex ?? "#007AFF",
                isPinned: list.is_pinned ?? false, eventDate: WatchTimestamps.date(list.event_at), items: snapshotItems,
                accountScope: scope, isReadOnly: actor.isViewer, listType: list.list_type, isShared: shared,
                canAdd: ItemRules.canAdd(actor, rules), isAdmin: isAdmin, needsApproval: shared && rules.tickApproval)
        }
    }
}

/// The server's timestamps: `2026-10-27T12:34:56.123456+00:00` or a whole-second `Z` (API_CONTRACT §0.3).
enum WatchTimestamps {
    static func date(_ string: String?) -> Date? {
        guard let string else { return nil }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        if let date = plain.date(from: string) ?? fractional.date(from: string) { return date }
        // Microseconds: the formatter takes at most milliseconds, so cut the fraction to three digits.
        guard let dot = string.firstIndex(of: "."),
              let end = string[dot...].firstIndex(where: { $0 == "+" || $0 == "Z" || $0 == "-" }) else { return nil }
        let digits = string[string.index(after: dot)..<end].prefix(3)
        return fractional.date(from: String(string[..<dot]) + "." + digits + string[end...])
    }

    /// What the client sends: whole seconds, UTC, a `Z`.
    static func string(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.string(from: date)
    }
}

// MARK: - Join codes

/// "Join with a Code" (W37, API_CONTRACT §3.44). Every answer the server can give, as something the Watch can say.
enum WatchJoinCode {
    enum Outcome: Equatable {
        /// The invite was accepted for this account; the list to open.
        case joined(listID: String)
        /// A reply the server gave about the invite itself ("This invite has been revoked"). The code is spent.
        case refused(String)
        /// Unknown, expired or already used; or malformed.
        case invalidCode
        /// 10 tries an hour.
        case rateLimited
        /// The server's switch for standalone watches is off (the default), or the server lacks the feature.
        case off
        /// Anything else (the network, a signed-out session).
        case failed(String)

        /// What the Watch says. OWNER REVIEW; none of it is a promise.
        var message: String? {
            switch self {
            case .joined: return nil
            case .refused(let text): return text
            case .invalidCode: return "That code didn't work. Ask for a new one."
            case .rateLimited: return "Too many tries. Wait an hour."
            case .off: return "Joining with a code isn't available yet."
            case .failed(let text): return text
            }
        }
    }

    /// The server's normalisation (§3.44): upper-case, no spaces or dashes, `O` is `0`, `I` and `L` are `1`.
    static func normalize(_ typed: String) -> String {
        String(typed.uppercased().filter { !$0.isWhitespace && $0 != "-" }
            .map { $0 == "O" ? "0" : ($0 == "I" || $0 == "L" ? "1" : $0) })
    }

    /// Crockford base32 without I, L, O and U.
    static let alphabet = Set("0123456789ABCDEFGHJKMNPQRSTVWXYZ")

    /// Whether `typed` is ten symbols of the alphabet once normalised.
    static func isWellFormed(_ typed: String) -> Bool {
        let code = normalize(typed)
        return code.count == 10 && code.allSatisfy { alphabet.contains($0) }
    }

    /// "ABCDE-FGHJK" while typing.
    static func display(_ typed: String) -> String {
        let code = String(normalize(typed).filter { alphabet.contains($0) }.prefix(10))
        return code.count > 5 ? code.prefix(5) + "-" + code.dropFirst(5) : code
    }

    /// An error the RPC raised, as an outcome: matched on the error's `code` or `hint`, not on the HTTP status.
    static func outcome(for error: WatchHTTPError) -> Outcome {
        let tags = [error.code, error.hint].compactMap { $0 }
        if tags.contains("0A000") || tags.contains("join_codes_off") || tags.contains("PGRST202") { return .off }
        if tags.contains("rate_limited") { return .rateLimited }
        if tags.contains("22023") || tags.contains("invalid_code") { return .invalidCode }
        return .failed(error.message ?? "Couldn't join. Try again.")
    }

    /// The RPC's reply: `accept_invite`'s (§3.1), or `{"error":…,"code":"invalid_code"}`.
    static func outcome(forReply data: Data) -> Outcome {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return .failed("Couldn't join. Try again.") }
        if (object["code"] as? String) == "invalid_code" { return .invalidCode }
        if let error = object["error"] as? String { return .refused(error) }
        if object["success"] as? Bool == true, let list = object["list_id"] as? String { return .joined(listID: list.lowercased()) }
        return .failed("Couldn't join. Try again.")
    }
}

// MARK: - The client

/// What a tick's reply says (API_CONTRACT §5.3 "Tick PATCH, new apps").
enum WatchTickReply: Equatable {
    case applied
    /// Pending: the rules hold it for an admin to approve.
    case pending
    /// The rules refused it: revert and pull again.
    case refused
    /// No live row matched: the item is gone.
    case gone
}

@MainActor
final class WatchStandaloneClient {
    static let baseURL = URL(string: "https://awflqeelefizohkgcopn.supabase.co")!
    /// The public anon key (API_CONTRACT §0): access is enforced by RLS.
    static let anonKey = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M"

    private let transport: WatchTransport
    private let store: WatchSessionStore
    private let now: () -> Date
    private(set) var session: WatchSession?
    /// The person's own name on each list, from its members (for `checked_by` and `added_by`).
    private var myNames: [String: String] = [:]
    /// The refresh in progress: Supabase rotates refresh tokens, so callers share one (§1.2).
    private var refreshing: Task<WatchSession, Error>?

    init(transport: WatchTransport? = nil, store: WatchSessionStore? = nil,
         now: @escaping () -> Date = { .now }) {
        self.transport = transport ?? URLSessionWatchTransport()
        self.store = store ?? WatchKeychain()
        self.now = now
        session = self.store.load()
    }

    var isSignedIn: Bool { session != nil }
    var userID: String? { session?.userId.lowercased() }

    func myName(in listID: String) -> String? { myNames[listID.lowercased()] }

    // MARK: Auth

    /// §1.1: the Apple identity token and the raw (unhashed) nonce.
    @discardableResult
    func signIn(identityToken: String, rawNonce: String) async throws -> WatchSession {
        let body = try JSONSerialization.data(withJSONObject: ["provider": "apple", "id_token": identityToken, "nonce": rawNonce])
        let reply = try await authRequest("id_token", body: body)
        guard reply.status == 200 else { throw WatchHTTPError(status: reply.status, body: reply.data) }
        return try accept(reply.data)
    }

    func signOut() {
        refreshing?.cancel()
        refreshing = nil
        session = nil
        store.clear()
    }

    /// A session good for at least 60 more seconds, refreshed first when it isn't (§0.1).
    func validSession() async throws -> WatchSession {
        guard let session else { throw WatchClientError.notSignedIn }
        if session.expiresAt > now().addingTimeInterval(60) { return session }
        return try await refresh()
    }

    /// §1.2. One refresh at a time. A transport failure is tried once more at once (the reply may have been lost, and the
    /// server accepts a reused token for a moment); a 400 or 401 means the token is gone, and the Watch signs out.
    func refresh() async throws -> WatchSession {
        if let refreshing { return try await refreshing.value }
        guard let token = session?.refreshToken else { throw WatchClientError.notSignedIn }
        let task = Task { @MainActor [self] () throws -> WatchSession in
            defer { refreshing = nil }
            let body = try JSONSerialization.data(withJSONObject: ["refresh_token": token])
            var reply: (data: Data, status: Int)
            do { reply = try await authRequest("refresh_token", body: body) }
            catch { reply = try await authRequest("refresh_token", body: body) }
            if reply.status == 400 || reply.status == 401 {
                signOut()
                throw WatchClientError.notSignedIn
            }
            guard reply.status == 200 else { throw WatchHTTPError(status: reply.status, body: reply.data) }
            return try accept(reply.data)
        }
        refreshing = task
        return try await task.value
    }

    private func authRequest(_ grant: String, body: Data) async throws -> (data: Data, status: Int) {
        var request = URLRequest(url: Self.baseURL.appendingPathComponent("auth/v1/token").appending(queryItems: [URLQueryItem(name: "grant_type", value: grant)]))
        request.httpMethod = "POST"
        request.timeoutInterval = 30
        request.setValue(Self.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        return try await transport.send(request)
    }

    private func accept(_ data: Data) throws -> WatchSession {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let access = object["access_token"] as? String, let refresh = object["refresh_token"] as? String,
              let user = (object["user"] as? [String: Any])?["id"] as? String else { throw WatchClientError.badReply }
        let lifetime = (object["expires_in"] as? Double) ?? 3_600
        let session = WatchSession(accessToken: access, refreshToken: refresh, expiresAt: now().addingTimeInterval(lifetime), userId: user)
        self.session = session
        guard store.save(session) else { throw WatchClientError.badReply }
        return session
    }

    // MARK: Requests

    /// An authenticated REST or RPC call (§0.1). A 401 refreshes once and tries again.
    func send(_ method: String, path: String, body: Data? = nil, prefer: String? = nil) async throws -> Data {
        for attempt in 0..<2 {
            let session = try await (attempt == 0 ? validSession() : refresh())
            var request = URLRequest(url: URL(string: Self.baseURL.absoluteString + path)!)
            request.httpMethod = method
            request.timeoutInterval = 30
            request.setValue(Self.anonKey, forHTTPHeaderField: "apikey")
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.setValue("Bearer \(session.accessToken)", forHTTPHeaderField: "Authorization")
            if let prefer { request.setValue(prefer, forHTTPHeaderField: "Prefer") }
            request.httpBody = body
            let reply = try await transport.send(request)
            if reply.status == 401 && attempt == 0 { continue }
            guard (200..<300).contains(reply.status) else { throw WatchHTTPError(status: reply.status, body: reply.data) }
            return reply.data
        }
        throw WatchClientError.notSignedIn
    }

    func rpc(_ name: String, _ arguments: [String: Any]) async throws -> Data {
        try await send("POST", path: "/rest/v1/rpc/\(name)", body: try JSONSerialization.data(withJSONObject: arguments))
    }

    // MARK: Reading

    private static let listColumns = "id,user_id,name,emoji,list_type,accent_color_hex,is_pinned,is_archived,deleted_at,layout,event_at,rule_members_add,rule_members_tick,rule_tick_approval,rule_members_clear,rule_members_delete_own"
    private static let itemColumns = "id,list_id,name,emoji,quantity,unit,category,sort_order,is_checked,added_by,user_id,assignee_id,assignee_name,due_at,deleted_at,crossed_out_at,tick_pending_by,tick_pending_at,tick_pending_name,removed_at"

    /// The account's live lists with their items and members (§5.5, §5.6, §3.31), as the Watch's snapshots. RLS decides what
    /// the account may see. A list's items are pulled whole, in pages of 500 (a Watch's lists are short); the members call
    /// is skipped for the answer a personal list gives (a 403).
    func pull() async throws -> [WidgetListSnapshot] {
        let session = try await validSession()
        let lists = try decode([WatchRemoteList].self, try await send("GET", path: "/rest/v1/grocery_lists?select=\(Self.listColumns)&deleted_at=is.null&is_archived=eq.false&order=id.asc&limit=100"))
        var items: [String: [WatchRemoteItem]] = [:]
        var members: [String: WatchMembers] = [:]
        for list in lists where list.layout != "group" {
            let id = list.id.lowercased()
            items[id] = try await pullItems(of: id)
            do {
                let state = try decode(WatchMembers.self, try await rpc("clearlist_list_members", ["p_list": id]))
                members[id] = state
                if let name = state.name(of: session.userId) { myNames[id] = name }
            } catch let error as WatchHTTPError where error.status == 403 || error.status == 404 {
                // A personal list has no membership; a server without the RPC answers 404.
            }
        }
        return WatchSnapshotBuilder.make(lists: lists, items: items, members: members, me: session.userId, scope: session.userId.lowercased())
    }

    private func pullItems(of listID: String) async throws -> [WatchRemoteItem] {
        var all: [WatchRemoteItem] = []
        var cursor: (updated: String, id: String)?
        for _ in 0..<20 {
            var path = "/rest/v1/list_items?list_id=eq.\(listID)&deleted_at=is.null&select=\(Self.itemColumns),updated_at&order=updated_at.asc,id.asc&limit=500"
            if let cursor {
                let clause = "(updated_at.gt.\"\(cursor.updated)\",and(updated_at.eq.\"\(cursor.updated)\",id.gt.\(cursor.id)))"
                path += "&or=" + (clause.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-._~"))) ?? clause)
            }
            let data = try await send("GET", path: path)
            let page = try decode([WatchRemoteItem].self, data)
            all += page
            guard page.count == 500,
                  let last = (try? JSONSerialization.jsonObject(with: data) as? [[String: Any]])?.last,
                  let updated = last["updated_at"] as? String, let id = last["id"] as? String else { break }
            cursor = (updated.replacingOccurrences(of: "\"", with: ""), id.lowercased())
        }
        return all
    }

    private func decode<T: Decodable>(_ type: T.Type, _ data: Data) throws -> T {
        do { return try JSONDecoder().decode(type, from: data) } catch { throw WatchClientError.badReply }
    }

    // MARK: Writing

    /// A tick or untick (§5.3): the check group together, asking for the stored state back (§13.2).
    func setTick(itemID: String, checked: Bool, checkedBy: String?) async throws -> WatchTickReply {
        guard let me = userID else { throw WatchClientError.notSignedIn }
        let body: [String: Any] = ["is_checked": checked,
                                   "checked_at": checked ? WatchTimestamps.string(now()) : NSNull(),
                                   "checked_by": checked ? (checkedBy.map { $0 as Any } ?? NSNull()) : NSNull()]
        let data = try await send("PATCH", path: "/rest/v1/list_items?id=eq.\(itemID.lowercased())&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at",
                                  body: try JSONSerialization.data(withJSONObject: body), prefer: "return=representation")
        guard let rows = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] else { throw WatchClientError.badReply }
        return Self.tickReply(rows: rows, sent: checked, me: me)
    }

    /// Pending is `tick_pending_by` = me with `is_checked` false; refused is `is_checked` differing from what was sent
    /// with nothing pending of mine; no row means the item is gone.
    static func tickReply(rows: [[String: Any]], sent: Bool, me: String) -> WatchTickReply {
        guard let row = rows.first else { return .gone }
        let checked = row["is_checked"] as? Bool ?? false
        if !checked, (row["tick_pending_by"] as? String)?.lowercased() == me.lowercased() { return .pending }
        return checked == sent ? .applied : .refused
    }

    /// A minimal insert (§5.2). The server's rules decide whether the person may add (§13.2): a refusal is no error, the
    /// item just isn't there at the next pull.
    func addItem(listID: String, name: String, sortOrder: Int, addedBy: String?, id: UUID = UUID()) async throws {
        guard let me = userID else { throw WatchClientError.notSignedIn }
        let row: [String: Any] = ["id": id.uuidString.lowercased(), "list_id": listID.lowercased(), "user_id": me, "source": "manual",
                                  "added_by": addedBy ?? NSNull(), "name": name, "emoji": "", "quantity": 1, "unit": "each",
                                  "category": "other", "is_checked": false, "sort_order": sortOrder]
        _ = try await send("POST", path: "/rest/v1/list_items", body: try JSONSerialization.data(withJSONObject: [row]),
                           prefer: "resolution=merge-duplicates,return=minimal")
    }

    /// §3.39. `action` is "confirm" or "reject".
    func review(listID: String, itemIDs: [String], action: String) async throws {
        _ = try await rpc("clearlist_review_ticks", ["p_list": listID.lowercased(), "p_items": itemIDs.map { $0.lowercased() }, "p_action": action])
        await notify(listID: listID, kind: "reviewed")
    }

    /// `list-notify` (§3.12, §0.2), after a pending tick (`pending`) or a review (`reviewed`). A failure is no failure of
    /// the tick: the person who ticked is told later or not at all.
    func notify(listID: String, kind: String) async {
        guard let session = try? await validSession() else { return }
        var request = URLRequest(url: Self.baseURL.appendingPathComponent("functions/v1/list-notify"))
        request.httpMethod = "POST"
        request.timeoutInterval = 20
        request.setValue("Bearer \(session.accessToken)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try? JSONSerialization.data(withJSONObject: ["listId": listID.lowercased(), "kind": kind])
        _ = try? await transport.send(request)
    }

    /// §3.44. The code is never logged or stored.
    func redeemJoinCode(_ typed: String) async -> WatchJoinCode.Outcome {
        guard WatchJoinCode.isWellFormed(typed) else { return .invalidCode }
        do {
            return WatchJoinCode.outcome(forReply: try await rpc("clearlist_redeem_join_code", ["p_code": typed]))
        } catch let error as WatchHTTPError {
            return WatchJoinCode.outcome(for: error)
        } catch WatchClientError.notSignedIn {
            return .failed("Sign in to join a list.")
        } catch {
            return .failed("Couldn't join. Try again.")
        }
    }
}
