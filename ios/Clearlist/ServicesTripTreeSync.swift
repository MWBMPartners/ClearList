//
//  ServicesTripTreeSync.swift
//  Clearlist
//
//  The decisions of the sync engine's tree layer (holiday plan M5,
//  docs/plans/designs/M5-trips.md §4), as functions of their inputs so they're
//  unit-tested without a server or a configured engine: what a tree pull means
//  for this device's copy (`TripTreeSync.plan`), the realtime bindings of a
//  tree's one channel, where each channel event goes, the lists a lifecycle
//  change reaches, and the queue of stop deletes. `SharedListSyncEngine` applies
//  them. Android: `core/sync/…/TripTreeSync.kt`.
//

import Foundation
import SwiftData

/// What one tree pull means for this device's copy of the tree.
struct TreePlan: Equatable {
    /// Live remote stops missing here, parents before children.
    var create: [RemoteList] = []
    /// Live on both sides: merge metadata and structure.
    var update: [(local: UUID, remote: RemoteList)] = []
    /// Local stops to delete (each listed, children before parents; no tombstones sent): tombstoned on the
    /// server, or (members only) gone from the tree, and everything below them.
    var remove: [UUID] = []
    /// Owner only: local live stops the server lacks and was never seen to hold (an offline add, or a stop
    /// another of the owner's devices made that reached this one through iCloud first). Parents first.
    var upload: [UUID] = []
    /// Owner only: local stops the server held but no longer has in this tree (another of the owner's devices
    /// moved it out, or it was hard-deleted). Detached as personal top-level lists, children first, never
    /// deleted: on the owner's devices a local delete is mirrored by iCloud to every other device, including
    /// the one whose moved-out copy it is (Deviation from the design's `remove`, see SYNC_SPEC §2.10).
    var detach: [UUID] = []

    var isEmpty: Bool { create.isEmpty && update.isEmpty && remove.isEmpty && upload.isEmpty && detach.isEmpty }
    var createIDs: [String] { create.map { $0.id.lowercased() } }
    var updateIDs: [UUID] { update.map(\.local) }

    static func == (a: TreePlan, b: TreePlan) -> Bool {
        a.createIDs == b.createIDs && a.updateIDs == b.updateIDs
            && a.update.map { $0.remote.id.lowercased() } == b.update.map { $0.remote.id.lowercased() }
            && a.remove == b.remove && a.upload == b.upload && a.detach == b.detach
    }
}

/// Where a channel event goes (`SharedListSyncEngine.handleRemoteChange`, §4.5): by row, not by channel.
enum TreeRoute: Equatable {
    /// A `list_items` row of this tree's list.
    case item(listID: UUID)
    /// The channel's own list (the root).
    case root
    /// A list below the root (`root_list_id` = the root): through `plan` with the single row.
    case treeList
    case activity
    case shares
    /// Another tree's row, or one this app can't read (a hard DELETE carries only the key).
    case drop
}

/// What to do with a queued stop delete after a send (§4.6).
enum ListDeleteOutcome: Equatable {
    /// Any 2xx: done (a row already gone matches nothing and still answers 204).
    case done
    /// 401, 5xx, offline: send again later.
    case keep
    /// Any other 4xx: the stop is no longer ours to delete.
    case drop
}

/// A stop delete waiting to be sent: `PATCH grocery_lists?id=eq.<stop>` `{"deleted_at": deletedAt}`
/// (`SupabaseManager.softDeleteListOnly`). The instant is the delete's, so a retry sends the same one.
struct QueuedListDelete: Codable, Equatable {
    let listID: String
    let deletedAt: String
}

/// The persisted stop deletes (`clearlist.coopQueue.<scope>.listDeletes`). Older stores have no such key,
/// and a value without `listDeletes` decodes as empty.
struct ListDeleteQueue: Codable, Equatable {
    private(set) var listDeletes: [QueuedListDelete] = []

    init(listDeletes: [QueuedListDelete] = []) { self.listDeletes = listDeletes }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        listDeletes = try container.decodeIfPresent([QueuedListDelete].self, forKey: .listDeletes) ?? []
    }

    /// One delete per list: the first instant is kept.
    mutating func enqueue(_ delete: QueuedListDelete) {
        guard !contains(delete.listID) else { return }
        listDeletes.append(delete)
    }

    mutating func remove(listID: String) {
        listDeletes.removeAll { $0.listID.lowercased() == listID.lowercased() }
    }

    func contains(_ listID: String) -> Bool {
        listDeletes.contains { $0.listID.lowercased() == listID.lowercased() }
    }
}

enum TripTreeSync {
    // MARK: Pull

    /// What a pull of `rootID`'s tree (`fetchTree`, every row with `root_list_id` = the root, tombstones
    /// included) means for `local`, this device's synced copies of the tree's lists (the root may be among
    /// them; it's skipped). `hasBaseline` says whether the server was seen to hold a list
    /// (`ListMetadataJournal.hasServerBaseline`: a seeded assumption doesn't count). `complete` is false for
    /// a single realtime row, which says nothing about the lists it doesn't name.
    ///
    /// | Local | Remote | Outcome |
    /// |---|---|---|
    /// | — | live | `create` |
    /// | live | live | `update` (without a baseline the server's copy wins: `ListMetadataJournal.receive`) |
    /// | live | tombstoned | `remove` |
    /// | live, has a baseline | absent | member: `remove`; owner: `detach` |
    /// | live, no baseline | absent | owner: `upload`; member: nothing |
    /// | — | tombstoned | nothing |
    /// | live, its parent removed, or missing here and remotely | — | `remove` |
    static func plan(rootID: UUID, remote: [RemoteList], local: [ClearList], hasBaseline: (UUID) -> Bool,
                     isOwner: Bool, complete: Bool = true) -> TreePlan {
        let root = rootID.uuidString.lowercased()
        var rows: [UUID: RemoteList] = [:]
        var order: [UUID] = []
        for row in remote {
            guard let id = UUID(uuidString: row.id), id != rootID, row.rootListID?.lowercased() == root else { continue }
            if rows[id] == nil { order.append(id) }
            rows[id] = row
        }
        let live = local.filter { !$0.isDeleted && $0.id != rootID }
        let localByID = TripTree.index(live)
        func parent(_ id: UUID) -> UUID? {
            if let row = rows[id], row.deletedAt == nil { return row.parentListID.flatMap(UUID.init(uuidString:)) }
            return localByID[id]?.parentListID
        }
        func depth(_ id: UUID) -> Int {
            var depth = 1
            var current = id
            while let up = parent(current), up != rootID, depth < TripLayout.maxDepth + 1 {
                depth += 1
                current = up
            }
            return depth
        }

        var plan = TreePlan()
        var gone: Set<UUID> = []
        for id in order {
            guard let row = rows[id] else { continue }
            if row.deletedAt != nil {
                if localByID[id] != nil { gone.insert(id) }
            } else if localByID[id] != nil {
                plan.update.append((id, row))
            } else {
                plan.create.append(row)
            }
        }
        var detach: Set<UUID> = []
        if complete {
            for list in live where rows[list.id] == nil {
                if hasBaseline(list.id) {
                    if isOwner { detach.insert(list.id) } else { gone.insert(list.id) }
                } else if isOwner {
                    plan.upload.append(list.id)
                }
            }
            // A list whose parent is neither the root, nor here, nor live in the pull can't stay in the tree.
            for list in live where !gone.contains(list.id) && !detach.contains(list.id) {
                guard let up = list.parentListID, up != rootID, localByID[up] == nil else { continue }
                if rows[up]?.deletedAt != nil || rows[up] == nil { gone.insert(list.id) }
            }
        }
        // Everything below a removed list goes with it (deletion wins, §4.8).
        var changed = true
        while changed {
            changed = false
            for list in live where !gone.contains(list.id) {
                if let up = list.parentListID, gone.contains(up) { gone.insert(list.id); changed = true }
            }
        }
        detach.subtract(gone)
        plan.update.removeAll { gone.contains($0.local) || detach.contains($0.local) }
        plan.upload.removeAll { gone.contains($0) }
        let position = Dictionary(order.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        func createKey(_ row: RemoteList) -> (Int, Int) {
            let id = UUID(uuidString: row.id) ?? rootID
            return (depth(id), position[id] ?? 0)
        }
        plan.create.sort { createKey($0) < createKey($1) }
        plan.upload = plan.upload.sorted { (depth($0), $0.uuidString) < (depth($1), $1.uuidString) }
        plan.remove = gone.sorted { (depth($0), $0.uuidString) > (depth($1), $1.uuidString) }
        plan.detach = detach.sorted { (depth($0), $0.uuidString) > (depth($1), $1.uuidString) }
        return plan
    }

    // MARK: Realtime

    /// The `postgres_changes` of a tree's one channel (topic `realtime:coop:<root>`, §4.5). A tree with only
    /// its root gets the single-list bindings, byte for byte; otherwise items and activity of every live list
    /// (lowercase, sorted, in one `in.(…)`), the root's row, the rows below it, and the root's memberships.
    static func bindings(rootID: UUID, listIDs: [UUID]) -> [RealtimePostgresBinding] {
        let root = rootID.uuidString.lowercased()
        let ids = Array(Set(listIDs.map { $0.uuidString.lowercased() } + [root])).sorted()
        guard ids != [root] else {
            return [RealtimePostgresBinding(event: "*", table: "list_items", filter: "list_id=eq.\(root)"),
                    RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "id=eq.\(root)"),
                    RealtimePostgresBinding(event: "INSERT", table: "list_activity", filter: "list_id=eq.\(root)"),
                    RealtimePostgresBinding(event: "*", table: "list_shares", filter: "list_id=eq.\(root)")]
        }
        let all = "in.(\(ids.joined(separator: ",")))"
        return [RealtimePostgresBinding(event: "*", table: "list_items", filter: "list_id=\(all)"),
                RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "id=eq.\(root)"),
                RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "root_list_id=eq.\(root)"),
                RealtimePostgresBinding(event: "INSERT", table: "list_activity", filter: "list_id=\(all)"),
                RealtimePostgresBinding(event: "*", table: "list_shares", filter: "list_id=eq.\(root)")]
    }

    /// Where an event on `rootID`'s channel goes. `treeRootOf` answers a synced list's root (nil for none).
    static func route(table: String, record: [String: Any], rootID: UUID, treeRootOf: (UUID) -> UUID?) -> TreeRoute {
        func id(_ key: String) -> UUID? { (record[key] as? String).flatMap(UUID.init(uuidString:)) }
        switch table {
        case "list_items":
            guard let listID = id("list_id") else { return .drop }
            return listID == rootID || treeRootOf(listID) == rootID ? .item(listID: listID) : .drop
        case "grocery_lists":
            if id("id") == rootID { return .root }
            return id("root_list_id") == rootID ? .treeList : .drop
        case "list_activity": return .activity
        case "list_shares": return .shares
        default: return .drop
        }
    }

    // MARK: Lifecycle

    /// The lists a lifecycle change of `rootID`'s tree reaches (Stop Sharing, delete, leave, revocation, a
    /// role change): the root first, then its stops by depth.
    static func lifecycleTargets(rootID: UUID, in lists: [ClearList]) -> [ClearList] {
        TripTree.tree(rootID: rootID, in: lists)
    }

    /// Lost access to a tree (§4.7): every list becomes a revoked, read-only copy; the root is archived and
    /// the stops stay filed under it, so the Archive shows the trip.
    static func revoke(_ tree: [ClearList]) {
        for list in tree {
            list.shareRole = "revoked"
            if list.isStop { list.fileUnderTrip() } else if !list.isArchived { list.isArchived = true }
        }
    }

    /// How a role change moves a copy's write access: a demotion to viewer drops unsent edits, a promotion
    /// from viewer seeds baselines (`SharedListSyncEngine.setShareRole`).
    enum RoleChange: Equatable { case none, demoted, promoted }

    static func roleChange(from old: String?, to new: String) -> RoleChange {
        let couldEdit = old != nil && old != "viewer" && old != "revoked"
        let canEdit = new != "viewer" && new != "revoked"
        if couldEdit && !canEdit { return .demoted }
        if !couldEdit && canEdit { return .promoted }
        return .none
    }

    /// Stop Sharing's local detach for lists leaving a shared tree (a refused upload, a stop moved out, one
    /// another owner device moved away): each becomes a personal top-level list, no longer filed, with new
    /// ids for it and its items, so the copies can't collide with the server's rows. Nothing is deleted.
    @discardableResult
    static func detach(_ lists: [ClearList]) -> [UUID: UUID] {
        let live = lists.filter { !$0.isDeleted }
        for list in live {
            if list.parentListID != nil { list.parentListID = nil }
            if list.rootListID != nil { list.rootListID = nil }
            if list.sortOrderInParent != nil { list.sortOrderInParent = nil }
            list.unfileFromTrip()
            list.isSharedRemotely = false
            list.sharedAccountScope = nil
            list.shareRole = nil
            list.shareOwnerId = nil
            list.markAsUpdated()
        }
        return TripTreeEdits.reidentify(live)
    }

    /// After a structure change applied to `list` (a pull, a snap-back): a list that gained a parent is
    /// filed under its trip; one that left its trip (`wasStop`) is an everyday list again.
    static func refile(_ list: ClearList, wasStop: Bool) {
        if list.isStop { list.fileUnderTrip() } else if wasStop { list.unfileFromTrip() }
    }

    // MARK: Outbound

    /// A stop delete's outcome after `error` (nil: the PATCH answered 2xx).
    static func listDeleteOutcome(after error: Error?) -> ListDeleteOutcome {
        guard let error else { return .done }
        guard case SupabaseError.httpError(let status, _) = error else { return .keep }
        if status == 401 || status >= 500 || status < 400 { return .keep }
        return .drop
    }

    /// The deletes for a subtree the owner is deleting (§4.6): one for its top, and none when the server
    /// never held it; the server deletes everything below.
    static func listDeletes(forDeleting top: UUID, serverHasIt: Bool, at date: Date) -> [QueuedListDelete] {
        guard serverHasIt else { return [] }
        return [QueuedListDelete(listID: top.uuidString.lowercased(), deletedAt: SupabaseTimestamp.string(from: date))]
    }
}
