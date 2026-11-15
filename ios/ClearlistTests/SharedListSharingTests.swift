//
//  SharedListSharingTests.swift
//  ClearlistTests
//
//  Sharing a list end to end (simplify run TB4, IOS-T27): the first share, minting and revoking invite links,
//  joining, and a member's role change and removal, through a real `SharedListSyncEngine` on `TreeDevice` (an
//  in-memory store, the `TreeServer` transport, no socket). The sharing tables are answered through
//  `TreeServer.intercept` (`answersSharing`) as PostgREST and their policies answer them
//  (20260611111837_cooperative_lists_hardening, accept_invite of 20260927100300): an insert the policy refuses is a
//  403 (42501); an update or delete it doesn't allow touches no row and still succeeds. No network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

/// `share_invites` as the server holds it, shared by every device's server in a test. The token is kept as sent so
/// `accept_invite` can find it (the real table keeps only its hash, and never sends it back).
@MainActor
final class InviteRows {
    private(set) var rows: [[String: Any]] = []

    /// Stores an inserted row: the server's id (lowercase) and creation order, unused and unrevoked.
    func insert(_ body: [String: Any]) -> [String: Any] {
        var row = body
        row["id"] = UUID().uuidString.lowercased()
        row["list_id"] = (body["list_id"] as? String)?.lowercased() ?? ""
        row["created_at"] = String(format: "2026-11-15T10:%02d:00+00:00", rows.count)
        row["used_by"] = NSNull()
        row["revoked_at"] = NSNull()
        rows.append(row)
        return row.filter { $0.key != "token" }
    }

    /// A live single-use link of `list`, made by `owner` (on another device: no token is kept here).
    func seed(token: String, list: UUID, by owner: String, role: String) {
        _ = insert(["list_id": lower(list), "invited_by": owner, "role": role, "token": token,
                    "expires_at": "2099-01-01T00:00:00Z"])
    }

    func row(_ id: String) -> [String: Any]? { rows.first { $0["id"] as? String == id.lowercased() } }

    fileprivate func update(_ index: Int, _ fields: [String: Any]) {
        for (key, value) in fields { rows[index][key] = value }
    }
}

extension TreeServer {
    /// Answers the sharing tables (before the routes `intercept` already had, which still answer the rest):
    /// - `share_invites`: the owner inserts (`invited_by` must be the caller), reads and revokes; the read applies the
    ///   `list_id`, `used_by=is.null`, `revoked_at=is.null` and `expires_at=gt.` filters it's sent, and its order.
    /// - `rpc/accept_invite`: the function's checks in its order (unknown token, expired, revoked, used, list gone, no
    ///   longer shared, already a member), then the caller's membership with the invite's role, and the link used.
    /// - `list_shares` writes on `members`: the owner bootstraps their own row (once: then 409); only the owner updates;
    ///   a member deletes their own row, the owner anyone's.
    func answersSharing(invites: InviteRows) {
        let earlier = intercept
        intercept = { [unowned self] request in
            if let answer = self.sharingAnswer(request, invites: invites) { return answer }
            return try await earlier?(request)
        }
    }

    private func sharingAnswer(_ request: URLRequest, invites: InviteRows) -> (Data, URLResponse)? {
        guard let url = request.url else { return nil }
        let method = request.httpMethod ?? "GET"
        let table = url.path.replacingOccurrences(of: "/rest/v1/", with: "")
        let query = Dictionary((url.query ?? "").split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
        func eq(_ key: String) -> String? {
            query[key].flatMap { $0.hasPrefix("eq.") ? String($0.dropFirst(3)).lowercased() : nil }
        }
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }
        let fields = body as? [String: Any] ?? [:]
        let me = userID.lowercased()

        switch (method, table) {
        case ("POST", "share_invites"):
            guard let list = (fields["list_id"] as? String)?.lowercased(),
                  (fields["invited_by"] as? String)?.lowercased() == me, role(of: me, on: list) == "owner" else {
                return answer(403, ["code": "42501",
                                    "message": "new row violates row-level security policy for table \"share_invites\""])
            }
            return answer(201, [invites.insert(fields)])
        case ("GET", "share_invites"):
            guard let list = eq("list_id"), role(of: me, on: list) == "owner" else { return answer(200, [[String: Any]]()) }
            var rows = invites.rows.filter { ($0["list_id"] as? String) == list }
            if query["used_by"] == "is.null" { rows = rows.filter { !($0["used_by"] is String) } }
            if query["revoked_at"] == "is.null" { rows = rows.filter { !($0["revoked_at"] is String) } }
            if let after = query["expires_at"], after.hasPrefix("gt."), let now = SupabaseTimestamp.parse(String(after.dropFirst(3))) {
                rows = rows.filter { (SupabaseTimestamp.parse($0["expires_at"] as? String) ?? .distantPast) > now }
            }
            if query["order"] == "created_at.desc" {
                rows.sort { ($0["created_at"] as? String ?? "") > ($1["created_at"] as? String ?? "") }
            }
            return answer(200, rows.map { $0.filter { $0.key != "token" } })
        case ("PATCH", "share_invites"):
            guard let id = eq("id") else { return answer(200, [[String: Any]]()) }
            for (index, row) in invites.rows.enumerated()
            where row["id"] as? String == id && role(of: me, on: row["list_id"] as? String ?? "") == "owner" {
                invites.update(index, fields)
            }
            return answer(204, [[String: Any]]())
        case ("POST", "rpc/accept_invite"):
            return answer(200, accept(token: (fields["p_token"] as? String ?? "").trimmingCharacters(in: .whitespaces),
                                      invites: invites, me: me))
        case ("POST", "list_shares"):
            guard let list = (fields["list_id"] as? String)?.lowercased(), (fields["user_id"] as? String)?.lowercased() == me,
                  fields["role"] as? String == "owner", string(lists[list], "user_id") == me else {
                return answer(403, ["code": "42501",
                                    "message": "new row violates row-level security policy for table \"list_shares\""])
            }
            if role(of: me, on: list) != nil {
                return answer(409, ["code": "23505", "message": "duplicate key value violates unique constraint"])
            }
            var row = fields
            row["id"] = "m-\(me)"
            row["list_id"] = list
            members[list, default: []].append(row)
            return answer(201, [[String: Any]]())
        case ("PATCH", "list_shares"):
            guard let list = eq("list_id"), let user = eq("user_id") else { return nil }
            if role(of: me, on: list) == "owner" {
                for (index, row) in (members[list] ?? []).enumerated() where (row["user_id"] as? String)?.lowercased() == user {
                    for (key, value) in fields { members[list]?[index][key] = value }
                }
            }
            return answer(204, [[String: Any]]())
        case ("DELETE", "list_shares"):
            guard let list = eq("list_id"), let user = eq("user_id") else { return nil }
            if user == me || role(of: me, on: list) == "owner" {
                members[list]?.removeAll { ($0["user_id"] as? String)?.lowercased() == user }
            }
            return answer(204, [[String: Any]]())
        default:
            return nil
        }
    }

    /// `accept_invite`'s reply for `token`, read by `me`.
    private func accept(token: String, invites: InviteRows, me: String) -> [String: Any] {
        guard !token.isEmpty, let index = invites.rows.firstIndex(where: { $0["token"] as? String == token }) else {
            return ["error": "This invite link is not valid"]
        }
        let invite = invites.rows[index]
        if (SupabaseTimestamp.parse(invite["expires_at"] as? String) ?? .distantPast) <= Date() { return ["error": "This invite has expired"] }
        if invite["revoked_at"] is String { return ["error": "This invite has been revoked"] }
        if invite["used_by"] is String { return ["error": "This invite has already been used"] }
        let list = invite["list_id"] as? String ?? ""
        guard let row = lists[list], !(row["deleted_at"] is String) else { return ["error": "This list no longer exists"] }
        let owner = string(row, "user_id") ?? ""
        guard owner == (invite["invited_by"] as? String)?.lowercased(), role(of: owner, on: list) == "owner" else {
            return ["error": "This list is no longer shared"]
        }
        func reply(role: String, alreadyMember: Bool) -> [String: Any] {
            ["success": true, "already_member": alreadyMember, "role": role, "list_id": list, "list_name": row["name"] ?? NSNull(),
             "list_emoji": row["emoji"] ?? NSNull(), "list_type": row["list_type"] ?? NSNull(),
             "accent_color_hex": row["accent_color_hex"] ?? NSNull(), "budget": row["budget"] ?? NSNull(), "owner_id": owner]
        }
        if let existing = owner == me ? "owner" : role(of: me, on: list) { return reply(role: existing, alreadyMember: true) }
        let role = invite["role"] as? String ?? "editor"
        members[list, default: []].append(["id": "m-\(me)", "list_id": list, "user_id": me, "role": role, "display_name": "Sam"])
        invites.update(index, ["used_by": me])
        return reply(role: role, alreadyMember: false)
    }

    /// `user`'s role on `list` from its membership rows (none set: no member).
    private func role(of user: String, on list: String) -> String? {
        members[list.lowercased()]?.first { ($0["user_id"] as? String)?.lowercased() == user.lowercased() }?["role"] as? String
    }

    private func answer(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8)
        return (data, HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }
}

@MainActor
@Suite(.serialized) final class SharedListSharingTests {
    private let device: TreeDevice
    private let invites = InviteRows()
    private nonisolated let scope: String
    private static let olive = "00000000-0000-4000-8000-0000000000a1"
    private static let ann = "00000000-0000-4000-8000-0000000000a2"
    private static let ben = "00000000-0000-4000-8000-0000000000a3"

    init() throws {
        device = try TreeDevice()
        scope = device.scope
        device.server.answersSharing(invites: invites)
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    private func path(_ write: (method: String, path: String, body: Any)) -> String { "\(write.method) \(write.path)" }

    private func same(_ body: Any?, _ expected: [String: Any]) -> Bool {
        (body as? NSDictionary).map { $0.isEqual(to: expected) } ?? false
    }

    private func memberRows(_ list: UUID) -> [String] {
        (device.server.members[lower(list)] ?? []).map { "\($0["id"] as? String ?? "?"):\($0["role"] as? String ?? "?")" }
    }

    // MARK: Sharing

    /// The first share: the profile's name is read, then the list's row goes up as its owner's alone (every column),
    /// the owner's membership with that name (and the name refreshed on it), every item (each with its adder), and
    /// last the invite, with the role chosen and a fresh token kept on this device only. The copy is shared and
    /// owned here, its channel joined, and the server holds every item: the next edit sends only itself.
    @Test func shareUploadsRowsAndMintsInvite() async throws {
        let list = ClearList(name: "Party", emoji: "🎁", accentColorHex: "#007AFF")
        list.backupAccountScope = AccountDataMigration.unassignedBackup
        list.isPinned = true
        device.context.insert(list)
        let milk = device.plan("Milk", in: list)
        let cake = device.plan("Cake", in: list)
        cake.addedBy = "Grandma"
        try await device.start()
        device.server.answersItemPatches()
        device.server.answersSharing(invites: invites)
        let listID = list.id, me = device.scope

        let invite = try await device.engine.shareList(list, inviteRole: "viewer")
        defer { InviteTokenStore.remove(forInvite: invite.id) }
        await device.engine.settle()

        #expect(device.server.log.first == "GET /rest/v1/clearlist_profiles?id=eq.\(me)&select=display_name")
        let writes = device.server.writes
        #expect(writes.map(path) == ["POST /rest/v1/grocery_lists", "POST /rest/v1/list_shares", "PATCH /rest/v1/list_shares",
                                     "POST /rest/v1/list_items", "POST /rest/v1/share_invites"])
        guard writes.count == 5 else { return }

        let rows = try #require(writes[0].body as? [[String: Any]])
        #expect(rows.count == 1)
        let row = try #require(rows.first)
        #expect(row["id"] as? String == listID.uuidString && row["user_id"] as? String == me && row["name"] as? String == "Party")
        #expect(row["is_pinned"] as? Bool == true && row["is_archived"] as? Bool == false)
        #expect(row["event_place"] is NSNull && row["parent_list_id"] is NSNull)

        #expect(same(writes[1].body, ["list_id": listID.uuidString, "user_id": me, "role": "owner", "display_name": "Sam"]))
        #expect(device.server.log.contains("PATCH /rest/v1/list_shares?list_id=eq.\(listID.uuidString)&user_id=eq.\(me)"))
        #expect(same(writes[2].body, ["display_name": "Sam"]))

        let items = try #require(writes[3].body as? [[String: Any]])   // in the list's (unordered) item order
        let addedBy = Dictionary(items.map { ($0["id"] as? String ?? "?", $0["added_by"] as? String ?? "-") },
                                 uniquingKeysWith: { first, _ in first })
        #expect(items.count == 2 && addedBy == [milk.id.uuidString: "Sam", cake.id.uuidString: "Grandma"])
        #expect(items.allSatisfy { $0["list_id"] as? String == listID.uuidString && $0["user_id"] as? String == me })

        let sent = try #require(writes[4].body as? [String: Any])
        #expect(Set(sent.keys) == ["list_id", "invited_by", "role", "token", "expires_at"])
        #expect(sent["list_id"] as? String == listID.uuidString && sent["invited_by"] as? String == me && sent["role"] as? String == "viewer")
        let token = try #require(sent["token"] as? String)
        #expect(token.count == 32 && token.allSatisfy { "0123456789abcdef".contains($0) })
        let expires = try #require(SupabaseTimestamp.parse(sent["expires_at"] as? String))
        #expect(abs(expires.timeIntervalSinceNow - 7 * 24 * 3600) < 120)

        #expect(invite.role == "viewer" && invite.listId == lower(listID))
        #expect(InviteTokenStore.token(forInvite: invite.id) == token)
        #expect(invite.joinURLString == ShareLinks.listInvite(token: token))

        #expect(list.isSharedRemotely && list.shareRole == "owner" && list.shareOwnerId == me)
        #expect(list.sharedAccountScope == me && list.backupAccountScope == me)
        #expect(milk.addedBy == "Sam" && cake.addedBy == "Grandma")
        #expect(device.engine.hasServerBaseline(listID) && device.engine.boundBindings(listID) != nil)
        #expect(device.engine.members(of: listID).map { "\($0.userId):\($0.role):\($0.displayName ?? "-")" } == ["\(me):owner:Sam"])

        device.server.clearLog()
        milk.quantity = 2
        try device.context.save()
        await device.engine.settle()
        #expect(device.server.itemPatches.count == 1 && same(device.server.itemPatches.first, ["quantity": 2]))
        #expect(device.server.count("POST /rest/v1/list_items") == 0)
    }

    /// A viewer of someone else's list can't hand out links: the server refuses the invite (only the owner may make
    /// one), the refusal is passed on, nothing is kept, and the list's links can't be read either.
    @Test func viewerCannotMintAnInvite() async throws {
        let list = device.sharedList("Party", role: "viewer", owner: Self.olive)
        device.server.put(list.id, name: "Party", parent: nil, root: nil, owner: Self.olive, layout: nil)
        device.server.members[lower(list.id)] = [
            device.membership("m-olive", user: Self.olive, role: "owner", name: "Olive", of: list.id),
            device.membership("m-me", user: device.scope, role: "viewer", name: "Sam", of: list.id),
        ]
        try await device.start()

        do {
            _ = try await device.engine.createInvite(for: list, role: "editor")
            Issue.record("A viewer's invite was made")
        } catch SupabaseError.httpError(let status, _) {
            #expect(status == 403)
        }
        #expect(device.server.log == ["POST /rest/v1/share_invites?"])
        #expect(invites.rows.isEmpty)
        #expect(try await device.engine.refreshInvites(for: list).isEmpty)
        #expect(list.isSharedRemotely && list.shareRole == "viewer" && list.shareOwnerId == Self.olive)
    }

    // MARK: Joining

    /// Accepting a link makes one shared copy from the invite's details (the role it grants, the owner), pulls the list
    /// once (its row, then its items) and writes nothing back. The same link tapped again is a used link: refused,
    /// nothing changes and nothing is pulled. Another live link while already a member keeps the member's role and
    /// reuses the copy: still one list, its items once.
    @Test func joinPullsListOnce() async throws {
        let listID = UUID(), bread = UUID(), jam = UUID()
        device.server.put(listID, name: "Holiday", parent: nil, root: nil, owner: Self.olive, layout: nil)
        device.server.lists[lower(listID)]?["budget"] = 120
        device.server.putItem(bread, name: "Bread", in: listID, by: Self.olive)
        device.server.putItem(jam, name: "Jam", in: listID, by: Self.olive)
        device.server.members[lower(listID)] = [device.membership("m-olive", user: Self.olive, role: "owner", name: "Olive", of: listID)]
        invites.seed(token: "editor-link", list: listID, by: Self.olive, role: "editor")
        invites.seed(token: "viewer-link", list: listID, by: Self.olive, role: "viewer")
        try await device.start()

        let joined = try await device.engine.joinList(token: "editor-link")
        await device.engine.settle()

        func copies() throws -> [ClearList] { try device.context.fetch(FetchDescriptor<ClearList>()).filter { $0.id == listID } }
        #expect(joined == listID)
        #expect(try copies().count == 1)
        let copy = try #require(try copies().first)
        #expect(copy.name == "Holiday" && copy.emoji == "🧭" && copy.accentColorHex == "#2DD4BF" && copy.budget == 120)
        #expect(copy.isSharedRemotely && copy.shareRole == "editor" && copy.shareOwnerId == Self.olive)
        #expect(copy.sharedAccountScope == device.scope && !copy.isArchived)
        let pulled: Set<UUID> = Set(copy.items.map(\.id))
        #expect(pulled == [bread, jam] && copy.items.count == 2)
        #expect(device.server.count("POST /rest/v1/rpc/accept_invite") == 1)
        #expect(device.server.count("GET /rest/v1/grocery_lists?id=eq.") == 1)
        #expect(device.server.count("GET /rest/v1/list_items?list_id=eq.") == 1)
        #expect(device.server.writes.map(path) == ["POST /rest/v1/rpc/accept_invite"])
        #expect(same(device.server.writes.first?.body, ["p_token": "editor-link"]))
        #expect(memberRows(listID) == ["m-olive:owner", "m-\(device.scope):editor"])
        #expect(device.engine.members(of: listID).map(\.role) == ["owner", "editor"])

        device.server.clearLog()
        do {
            _ = try await device.engine.joinList(token: "editor-link")
            Issue.record("A used link was accepted")
        } catch SharedListError.joinFailed(let message) {
            #expect(message == "This invite has already been used")
        }
        await device.engine.settle()
        #expect(device.server.count("GET /rest/v1/grocery_lists") == 0 && device.server.count("GET /rest/v1/list_items") == 0)
        #expect(try copies().count == 1 && copy.shareRole == "editor" && copy.items.count == 2)

        device.server.clearLog()
        #expect(try await device.engine.joinList(token: "viewer-link") == listID)
        await device.engine.settle()
        #expect(try copies().count == 1 && copy.shareRole == "editor" && copy.items.count == 2)
        #expect(device.server.count("GET /rest/v1/grocery_lists?id=eq.") == 1)
        #expect(device.server.writes.map(path) == ["POST /rest/v1/rpc/accept_invite"])
        #expect(memberRows(listID) == ["m-olive:owner", "m-\(device.scope):editor"])
    }

    // MARK: Members

    /// The owner removes one member: one DELETE naming that member's account on the list, then the members are read
    /// again; the others stay, and the list stays shared and owned here.
    @Test func ownerRemovesOnlyThatMember() async throws {
        let list = device.sharedList("Party")
        device.server.put(list.id, name: "Party", parent: nil, root: nil, layout: nil)
        device.server.members[lower(list.id)] = [
            device.membership("m-me", user: device.scope, role: "owner", name: "Sam", of: list.id),
            device.membership("m-ann", user: Self.ann, role: "editor", name: "Ann", of: list.id),
            device.membership("m-ben", user: Self.ben, role: "viewer", name: "Ben", of: list.id),
        ]
        try await device.start()
        try await device.engine.refreshMembers(listID: list.id)
        let ann = try #require(device.engine.members(of: list.id).first { $0.userId == Self.ann })
        device.server.clearLog()

        try await device.engine.removeMember(ann, from: list)

        #expect(device.server.log == ["DELETE /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&user_id=eq.\(Self.ann)",
                                      "GET /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&order=joined_at.asc&select=*"])
        #expect(memberRows(list.id) == ["m-me:owner", "m-ben:viewer"])
        #expect(device.engine.members(of: list.id).map(\.id) == ["m-me", "m-ben"])
        #expect(list.isSharedRemotely && list.shareRole == "owner")
    }

    /// The owner changes one member's role: one PATCH of that member's row with the role alone, then the members are
    /// read again with it; nobody else's role moves.
    @Test func roleChangePatchesOnlyThatMember() async throws {
        let list = device.sharedList("Party")
        device.server.put(list.id, name: "Party", parent: nil, root: nil, layout: nil)
        device.server.members[lower(list.id)] = [
            device.membership("m-me", user: device.scope, role: "owner", name: "Sam", of: list.id),
            device.membership("m-ann", user: Self.ann, role: "editor", name: "Ann", of: list.id),
            device.membership("m-ben", user: Self.ben, role: "viewer", name: "Ben", of: list.id),
        ]
        try await device.start()
        try await device.engine.refreshMembers(listID: list.id)
        let ben = try #require(device.engine.members(of: list.id).first { $0.userId == Self.ben })
        device.server.clearLog()

        try await device.engine.updateRole(of: ben, to: "editor", in: list)

        #expect(device.server.log == ["PATCH /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&user_id=eq.\(Self.ben)",
                                      "GET /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&order=joined_at.asc&select=*"])
        #expect(same(device.server.writes.first?.body, ["role": "editor"]))
        #expect(memberRows(list.id) == ["m-me:owner", "m-ann:editor", "m-ben:editor"])
        #expect(device.engine.members(of: list.id).map(\.role) == ["owner", "editor", "editor"])
        #expect(list.shareRole == "owner")
    }

    /// An editor's removal or role change of another member reaches the server, whose policies let only the owner do
    /// either: no row is deleted or updated (and PostgREST answers success, so nothing is thrown). The members read back
    /// are as they were, and so is this copy.
    @Test func editorCannotRemoveMember() async throws {
        let list = device.sharedList("Party", role: "editor", owner: Self.olive)
        device.server.put(list.id, name: "Party", parent: nil, root: nil, owner: Self.olive, layout: nil)
        device.server.members[lower(list.id)] = [
            device.membership("m-olive", user: Self.olive, role: "owner", name: "Olive", of: list.id),
            device.membership("m-me", user: device.scope, role: "editor", name: "Sam", of: list.id),
            device.membership("m-ann", user: Self.ann, role: "editor", name: "Ann", of: list.id),
        ]
        try await device.start()
        try await device.engine.refreshMembers(listID: list.id)
        let ann = try #require(device.engine.members(of: list.id).first { $0.userId == Self.ann })
        device.server.clearLog()

        try await device.engine.removeMember(ann, from: list)
        try await device.engine.updateRole(of: ann, to: "viewer", in: list)

        let members = "GET /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&order=joined_at.asc&select=*"
        #expect(device.server.log == ["DELETE /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&user_id=eq.\(Self.ann)", members,
                                      "PATCH /rest/v1/list_shares?list_id=eq.\(list.id.uuidString)&user_id=eq.\(Self.ann)", members])
        #expect(memberRows(list.id) == ["m-olive:owner", "m-me:editor", "m-ann:editor"])
        #expect(device.engine.members(of: list.id).map(\.id) == ["m-olive", "m-me", "m-ann"])
        #expect(device.engine.members(of: list.id).map(\.role) == ["owner", "editor", "editor"])
        #expect(list.isSharedRemotely && list.shareRole == "editor" && !list.isArchived)
    }

    /// A stop's sheet manages its trip's sharing: links, roles and removals all name the trip's root, never the stop.
    @Test func aStopsSharingIsItsTrips() async throws {
        let root = device.trip()
        let rome = device.stop("Rome", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        device.server.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        device.server.members[lower(root.id)] = [
            device.membership("m-me", user: device.scope, role: "owner", name: "Sam", of: root.id),
            device.membership("m-ann", user: Self.ann, role: "editor", name: "Ann", of: root.id),
        ]
        try await device.start()
        let ann = ListShareMember(id: "m-ann", listId: lower(root.id), userId: Self.ann, role: "editor", displayName: "Ann")
        device.server.clearLog()

        let link = try await device.engine.createInvite(for: rome, role: "viewer")
        defer { InviteTokenStore.remove(forInvite: link.id) }
        #expect(try await device.engine.refreshInvites(for: rome).map(\.id) == [link.id])
        try await device.engine.updateRole(of: ann, to: "viewer", in: rome)
        try await device.engine.removeMember(ann, from: rome)

        #expect(link.listId == lower(root.id))
        #expect((device.server.writes.first?.body as? [String: Any])?["list_id"] as? String == root.id.uuidString)
        #expect(device.server.log.allSatisfy { !$0.lowercased().contains(lower(rome.id)) })
        #expect(device.server.count("PATCH /rest/v1/list_shares?list_id=eq.\(root.id.uuidString)&user_id=eq.\(Self.ann)") == 1)
        #expect(device.server.count("DELETE /rest/v1/list_shares?list_id=eq.\(root.id.uuidString)&user_id=eq.\(Self.ann)") == 1)
        #expect(memberRows(root.id) == ["m-me:owner"])
    }

    // MARK: Revoking

    /// Revoking a link: one PATCH of that invite's `revoked_at` (now), and this device forgets its token, so the link
    /// can't be sent again; the list's links no longer include it, and the others stay. Someone holding the revoked
    /// link can't join with it: their device makes, pulls and writes nothing.
    @Test func revokedInviteGone() async throws {
        let list = device.sharedList("Party")
        device.server.put(list.id, name: "Party", parent: nil, root: nil, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-me", user: device.scope, role: "owner", name: "Sam", of: list.id)]
        try await device.start()
        let editorLink = try await device.engine.createInvite(for: list, role: "editor")
        let viewerLink = try await device.engine.createInvite(for: list, role: "viewer")
        defer {
            InviteTokenStore.remove(forInvite: editorLink.id)
            InviteTokenStore.remove(forInvite: viewerLink.id)
        }
        #expect(editorLink.role == "editor" && viewerLink.role == "viewer")
        #expect(try await device.engine.refreshInvites(for: list).map(\.id) == [viewerLink.id, editorLink.id])
        let editorToken = try #require(InviteTokenStore.token(forInvite: editorLink.id))
        device.server.clearLog()

        try await device.engine.revokeInvite(editorLink)

        #expect(device.server.log == ["PATCH /rest/v1/share_invites?id=eq.\(editorLink.id)"])
        let patch = try #require(device.server.writes.first?.body as? [String: Any])
        #expect(Array(patch.keys) == ["revoked_at"])
        let revokedAt = try #require(SupabaseTimestamp.parse(patch["revoked_at"] as? String))
        #expect(abs(revokedAt.timeIntervalSinceNow) < 60)
        #expect(invites.row(editorLink.id)?["revoked_at"] as? String == patch["revoked_at"] as? String)
        #expect(InviteTokenStore.token(forInvite: editorLink.id) == nil && editorLink.joinURLString == nil)
        #expect(viewerLink.joinURLString != nil)
        #expect(try await device.engine.refreshInvites(for: list).map(\.id) == [viewerLink.id])

        // The holder's view of the same server: the list and its owner's membership are there, so only the revocation
        // stands between the link and a join.
        let holder = try TreeDevice()
        defer { TreeDevice.removeDefaults(scope: holder.scope) }
        holder.server.put(list.id, name: "Party", parent: nil, root: nil, owner: device.scope, layout: nil)
        holder.server.members[lower(list.id)] = [device.membership("m-me", user: device.scope, role: "owner", name: "Sam", of: list.id)]
        holder.server.answersSharing(invites: invites)
        try await holder.start()
        do {
            _ = try await holder.engine.joinList(token: editorToken)
            Issue.record("A revoked link was accepted")
        } catch SharedListError.joinFailed(let message) {
            #expect(message == "This invite has been revoked")
        }
        await holder.engine.settle()
        #expect(try holder.context.fetch(FetchDescriptor<ClearList>()).isEmpty)
        #expect(holder.server.log == ["GET /rest/v1/clearlist_profiles?id=eq.\(holder.scope)&select=display_name",
                                      "POST /rest/v1/rpc/accept_invite?"])
        #expect(memberRows(list.id) == ["m-me:owner"])
    }
}
