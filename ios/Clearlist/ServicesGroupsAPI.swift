//
//  ServicesGroupsAPI.swift
//  Clearlist
//
//  The wire of list groups, List Rules, approvals and the "Done and removed" history (docs/groups/DESIGN.md §3.2 10,
//  §4: `clearlist_set_list_rules`, `_review_ticks`, `_item_history`, `_restore_items`, `_empty_item_history`,
//  `_group_add_list`, `_group_remove_list`). Pure where it can be (bodies, replies, refusals: tests read them),
//  and one extension of `SupabaseManager` that sends them.
//
//  A refusal is never a surprise: `GroupRefusal` names it, `message` puts it in words (OWNER REVIEW, no promises), and
//  a server without the migrations (404 PGRST202) reads as `.unavailable`, so every control stays hidden there.
//

import Foundation

nonisolated enum GroupWire {
    static let setRulesPath = "/rest/v1/rpc/clearlist_set_list_rules"
    static let reviewPath = "/rest/v1/rpc/clearlist_review_ticks"
    static let historyPath = "/rest/v1/rpc/clearlist_item_history"
    static let restorePath = "/rest/v1/rpc/clearlist_restore_items"
    static let emptyPath = "/rest/v1/rpc/clearlist_empty_item_history"
    static let addListPath = "/rest/v1/rpc/clearlist_group_add_list"
    static let removeListPath = "/rest/v1/rpc/clearlist_group_remove_list"

    private static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

    static func setRulesBody(list: UUID, rules: ListRules) -> [String: Any] {
        ["p_list": lower(list), "p_rules": rules.wire, "p_follow_group": false]
    }

    /// Back to the group's rules.
    static func followGroupBody(list: UUID) -> [String: Any] { ["p_list": lower(list), "p_follow_group": true] }

    enum ReviewAction: String, Sendable { case confirm, reject, withdraw }

    static func reviewBody(list: UUID, items: [UUID], action: ReviewAction) -> [String: Any] {
        ["p_list": lower(list), "p_items": items.prefix(500).map(lower), "p_action": action.rawValue]
    }

    static func historyBody(list: UUID, before: String?, limit: Int = 100) -> [String: Any] {
        var body: [String: Any] = ["p_list": lower(list), "p_limit": min(max(limit, 1), 200)]
        if let before { body["p_before"] = before }
        return body
    }

    static func restoreBody(list: UUID, items: [UUID]) -> [String: Any] {
        ["p_list": lower(list), "p_items": items.prefix(100).map(lower)]
    }

    static func emptyBody(list: UUID) -> [String: Any] { ["p_list": lower(list)] }
    static func addListBody(group: UUID, list: UUID) -> [String: Any] { ["p_group": lower(group), "p_list": lower(list)] }
    static func removeListBody(list: UUID) -> [String: Any] { ["p_list": lower(list)] }

    // MARK: Replies

    /// `clearlist_set_list_rules`'s reply.
    struct RulesReply: Equatable, Sendable {
        /// The root whose rules were set (a stop's: its trip), and the group the list is in.
        var listID: String? = nil
        var groupID: String? = nil
        /// The server's own name for the stored values: `everyday`, `chores` or `custom` (never computed on the device).
        var preset: String? = nil
        var rules: ListRules
        var followGroup: Bool
        var inGroup: Bool
        var rev: Int
    }

    static func rulesReply(_ data: Data) -> RulesReply? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        return RulesReply(listID: (object["listId"] as? String)?.lowercased(),
                          groupID: (object["groupId"] as? String)?.lowercased(),
                          preset: object["preset"] as? String,
                          rules: ListRules(wire: object["rules"] as? [String: Any]),
                          followGroup: (object["followGroup"] as? Bool) ?? false,
                          inGroup: (object["inGroup"] as? Bool) ?? false,
                          rev: (object["rev"] as? Int) ?? 0)
    }

    /// `clearlist_review_ticks`'s reply: the ids that were confirmed, rejected or withdrawn.
    struct ReviewReply: Equatable, Sendable {
        var confirmed: [String] = [], rejected: [String] = [], withdrawn: [String] = [], skipped: [String] = []
        var handled: Int { confirmed.count + rejected.count + withdrawn.count }
    }

    static func reviewReply(_ data: Data) -> ReviewReply {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        func ids(_ key: String) -> [String] { (object?[key] as? [String]) ?? [] }
        return ReviewReply(confirmed: ids("confirmed"), rejected: ids("rejected"), withdrawn: ids("withdrawn"),
                           skipped: ids("skipped"))
    }

    /// `clearlist_item_history`'s reply.
    struct HistoryReply: Equatable, Sendable {
        var entries: [HistoryEntry]
        var cursor: String?
        var canEmpty: Bool
        /// Per entry: may this person restore it (the server's own answer).
        var restorable: Set<String>
    }

    static func historyReply(_ data: Data) -> HistoryReply? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let rows = object["entries"] as? [[String: Any]] else { return nil }
        var restorable: Set<String> = []
        let entries: [HistoryEntry] = rows.compactMap { row in
            guard let id = row["id"] as? String else { return nil }
            if (row["canRestore"] as? Bool) == true { restorable.insert(id.lowercased()) }
            return HistoryEntry(
                id: id.lowercased(), name: (row["name"] as? String) ?? "", emoji: (row["emoji"] as? String) ?? "",
                addedBy: (row["addedById"] as? String)?.lowercased(), addedByName: row["addedBy"] as? String,
                tickedByName: row["checkedBy"] as? String,
                tickedAt: SupabaseTimestamp.parse(row["checkedAt"] as? String),
                removedByName: row["removedBy"] as? String,
                removedAt: SupabaseTimestamp.parse(row["removedAt"] as? String),
                kind: (row["kind"] as? String) ?? "removed", isPurged: false)
        }
        return HistoryReply(entries: entries, cursor: object["cursor"] as? String,
                            canEmpty: (object["canEmpty"] as? Bool) ?? false, restorable: restorable)
    }

    /// `clearlist_group_add_list`'s reply: `{groupId, listId, ownerId, moved}`. `ownerId` is who owns the list now: a
    /// group admin's list goes to the group's owner (GB-01).
    struct AddListReply: Equatable, Sendable {
        var groupID: String?, listID: String?, ownerID: String?
        var moved: Bool
    }

    static func addListReply(_ data: Data) -> AddListReply {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        return AddListReply(groupID: (object?["groupId"] as? String)?.lowercased(), listID: (object?["listId"] as? String)?.lowercased(),
                            ownerID: (object?["ownerId"] as? String)?.lowercased(), moved: (object?["moved"] as? Bool) ?? true)
    }

    /// `clearlist_group_remove_list`'s reply: `groupId` is the group the list left (null when it wasn't in one).
    static func removedFromGroupID(_ data: Data) -> String? {
        ((try? JSONSerialization.jsonObject(with: data)) as? [String: Any])?["groupId"] as? String
    }

    static func restoredIDs(_ data: Data) -> [String] {
        ((try? JSONSerialization.jsonObject(with: data)) as? [String: Any])?["restored"] as? [String] ?? []
    }

    // MARK: Refusals

    /// Why the server said no.
    enum Refusal: Equatable, Sendable {
        /// 404 PGRST202: the migrations aren't live.
        case unavailable
        case notAdmin, ownerOnly, forbidden
        /// 22023 `invalid_request`: a null argument, or `clearlist_set_trip_admin` on a stop or a list in a group.
        case invalidRequest
        /// 23514 `clearlist_tree:` with a hint (§4 hints, D13, D14).
        case structure(String)
        /// 23514 `clearlist_rules:`.
        case rules
        case other(Int)
    }

    static func refusal(status: Int, data: Data) -> Refusal {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        let code = object?["code"] as? String, hint = object?["hint"] as? String
        let message = (object?["message"] as? String) ?? ""
        if status == 404 && code == "PGRST202" { return .unavailable }
        if code == "42501" {
            switch hint {
            case "not_admin": return .notAdmin
            case "owner_only": return .ownerOnly
            default: return .forbidden
            }
        }
        if code == "22023" { return .invalidRequest }
        if code == "23514" {
            if message.hasPrefix("clearlist_rules:") { return .rules }
            if message.hasPrefix("clearlist_tree:") { return .structure(hint ?? "") }
        }
        return .other(status)
    }

    // OWNER REVIEW: every refusal text. No promises.
    static func message(for refusal: Refusal) -> String {
        switch refusal {
        case .unavailable: return "This isn't available yet. Update ClearList and try again later."
        case .notAdmin: return "Only admins can do this."
        case .ownerOnly: return "Only the owner can do this."
        case .forbidden: return "You can't do this on this list."
        case .rules: return "The list rules don't allow this."
        case .invalidRequest: return "Admins of a list in a folder are the folder's. Change them on the folder."
        case .other: return "That didn't go through. Try again."
        case .structure(let hint):
            switch hint {
            case "has_bills": return "A list with bills can't move in or out of a shared folder."
            case "too_many": return "A folder holds up to \(GroupLayout.maxLists) lists."
            case "in_other_group": return "Remove the list from its folder first."
            case "has_children", "in_group": return "That can't go in this folder."
            case "group_top_level": return "A folder can't go in a folder."
            case "deleted": return "That list was deleted."
            case "other_owner": return "Only the folder's owner can add a list owned by someone else."
            case "group_missing", "not_a_group": return "That folder isn't there any more."
            default: return "That didn't go through. Try again."
            }
        }
    }
}

/// A refusal the person is shown.
struct GroupError: LocalizedError {
    let refusal: GroupWire.Refusal
    var errorDescription: String? { GroupWire.message(for: refusal) }
}

extension SupabaseManager {
    private func groupRPC(_ path: String, _ body: [String: Any]) async throws -> Data {
        let reply = try await billRequest(path: path, method: "POST", body: body)
        guard (200..<300).contains(reply.status) else {
            throw GroupError(refusal: GroupWire.refusal(status: reply.status, data: reply.data))
        }
        return reply.data
    }

    @discardableResult
    func setListRules(listID: UUID, rules: ListRules) async throws -> GroupWire.RulesReply? {
        GroupWire.rulesReply(try await groupRPC(GroupWire.setRulesPath, GroupWire.setRulesBody(list: listID, rules: rules)))
    }

    @discardableResult
    func resetListRulesToGroup(listID: UUID) async throws -> GroupWire.RulesReply? {
        GroupWire.rulesReply(try await groupRPC(GroupWire.setRulesPath, GroupWire.followGroupBody(list: listID)))
    }

    @discardableResult
    func reviewTicks(listID: UUID, items: [UUID], action: GroupWire.ReviewAction) async throws -> GroupWire.ReviewReply {
        GroupWire.reviewReply(try await groupRPC(GroupWire.reviewPath, GroupWire.reviewBody(list: listID, items: items, action: action)))
    }

    func fetchItemHistory(listID: UUID, before: String? = nil) async throws -> GroupWire.HistoryReply {
        let data = try await groupRPC(GroupWire.historyPath, GroupWire.historyBody(list: listID, before: before))
        guard let reply = GroupWire.historyReply(data) else { throw SupabaseError.decodingFailed("clearlist_item_history") }
        return reply
    }

    func restoreItems(listID: UUID, items: [UUID]) async throws -> [String] {
        GroupWire.restoredIDs(try await groupRPC(GroupWire.restorePath, GroupWire.restoreBody(list: listID, items: items)))
    }

    func emptyItemHistory(listID: UUID) async throws {
        _ = try await groupRPC(GroupWire.emptyPath, GroupWire.emptyBody(list: listID))
    }

    /// Makes a member an admin of a list or group, or takes it away (`clearlist_set_trip_admin`, which accepts a group root
    /// and, with P2, any shared list).
    func setListAdmin(listID: UUID, member: UUID, enabled: Bool) async throws {
        _ = try await groupRPC(TripAIWire.adminPath, TripAIWire.adminBody(trip: listID, member: member, enabled: enabled))
    }

    @discardableResult
    func groupAddList(group: UUID, list: UUID) async throws -> GroupWire.AddListReply {
        GroupWire.addListReply(try await groupRPC(GroupWire.addListPath, GroupWire.addListBody(group: group, list: list)))
    }

    /// The id of the group the list left (nil when it wasn't in one).
    @discardableResult
    func groupRemoveList(list: UUID) async throws -> String? {
        GroupWire.removedFromGroupID(try await groupRPC(GroupWire.removeListPath, GroupWire.removeListBody(list: list)))
    }

    /// A group's lists (§5.23): the live ones and the tombstones of `known`. Servers without groups answer 400 and
    /// read as none. Nil is "couldn't read it": the caller must not read an absent list as gone.
    func fetchGroupLists(groupID: UUID, known: [UUID] = []) async throws -> [RemoteList] {
        try await groupListPull(groupID: groupID, known: known) ?? []
    }

    func groupListPull(groupID: UUID, known: [UUID] = []) async throws -> [RemoteList]? {
        let reply = try await billRequest(path: GroupTree.pullPath(groupID: groupID, known: known), method: "GET")
        guard (200..<300).contains(reply.status) else { return nil }
        return try? JSONDecoder().decode([RemoteList].self, from: reply.data)
    }

    /// Items waiting for approval on a list (the review sheet's rows). Live rows with a pending tick.
    func fetchPendingTicks(listID: UUID) async throws -> [RemoteListItem] {
        let id = listID.uuidString.lowercased()
        let reply = try await billRequest(
            path: "/rest/v1/list_items?list_id=eq.\(id)&deleted_at=is.null&tick_pending_by=not.is.null&select=*&order=tick_pending_at.asc&limit=500",
            method: "GET")
        guard (200..<300).contains(reply.status) else { return [] }
        return (try? JSONDecoder().decode([RemoteListItem].self, from: reply.data)) ?? []
    }
}
