//
//  ServicesTripTreeSync.swift
//  Clearlist
//
//  The decisions of the sync engine's tree layer (holiday plan M5,
//  docs/plans/designs/M5-trips.md §4), as functions of their inputs so they're
//  unit-tested without a server or a configured engine: what a tree pull means
//  for this device's copy (`TripTreeSync.plan`), how the pull is fetched, the
//  realtime bindings of a tree's one channel and when to rebind and catch up,
//  where each channel event goes, a unit's lists and role targets, sharing a
//  trip's clean-up, re-adopting stops iCloud brought after a share, the checks
//  an upload makes before and after it lands, and the queue of stop deletes.
//  `SharedListSyncEngine` applies them. Android: `core/sync/…/TripTreeSync.kt`.
//

import CryptoKit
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
    /// another of the owner's devices made that reached this one through iCloud first). Parents first. Each is
    /// checked against its row before it's sent (`TripTreeSync.uploadChecks`).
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
    /// 401, 408, 409, 429, 5xx, offline: send again later.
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

/// What an upload does with one list once it has read the list's row (`TripTreeSync.uploadCheck`).
enum TreeUploadCheck: Equatable {
    /// Send it: its sole-writer row, then its items.
    case upload
    /// Its id is a tombstone outside this tree, which an upsert can't revive (merge-duplicates keeps
    /// `deleted_at`): new ids (`TripTreeSync.readoptedID`), then send.
    case reidentify
    /// The server already has it under this root (another device uploaded it after this pull's snapshot): take
    /// the server's copy, send nothing.
    case adopt
    /// Tombstoned under this root: deletion wins; it's deleted here, nothing is sent.
    case remove
    /// Its row lives outside this tree and this device didn't put it here: a copy iCloud brought of a stop
    /// another device moved out (or of a move another device hasn't sent yet). Nothing is sent; iCloud or that
    /// device settles it.
    case wait
}

/// What sharing a trip does with a live row under its root that isn't in the local tree (`shareCleanup`).
enum ShareCleanup: Equatable {
    /// A personal list on this device (moved out of the trip since its backup): its sole-writer row, with its
    /// own shape.
    case reshape(UUID)
    /// A shared copy on this device in another of the owner's trips (moved there, upload pending): its upload
    /// there, now.
    case upload(UUID, root: UUID)
    /// No list of this account on this device has it (deleted while the trip was personal): tombstoned.
    case tombstone(String)
}

/// How a tree pull's `update` is applied to a local copy (`TripTreeSync.updateAction`).
enum TreeUpdateAction: Equatable {
    /// A tracked copy with the root's role: merged against its baseline (`applyRemoteList`).
    case merge
    /// A copy the engine doesn't track yet, or whose role differs from the root's (a rejoin): taken anew.
    case adopt
}

/// The outcome of uploading list rows (`TripTreeSync.uploadRows`).
struct TreeUploadResult: Equatable {
    /// The server holds them now.
    var accepted: [UUID] = []
    /// Refused by the tree guard (HTTP 400, `23514 clearlist_tree:`): detached, never retried.
    var refused: [UUID] = []
    /// The reply showed `deleted_at`: the upsert met a tombstone (`uploadCheck` reads it as `remove`).
    var tombstoned: [UUID] = []
    /// Offline or a server error: the rest waits for the next pull.
    var stopped = false
}

/// The tree pulls owed to channels that joined again with new bindings (`SharedListSyncEngine`'s rebind): a
/// re-join isn't a reconnect (`RealtimeClient` reports no missed changes), but events on any list during the
/// switch, and a new stop's plans until the switch, are only in a pull. Each is run once the join is
/// acknowledged.
struct TreeCatchUps {
    private var pending: Set<UUID> = []

    /// `rootID`'s channel joined again with new bindings.
    mutating func rebound(_ rootID: UUID) { pending.insert(rootID) }

    /// `rootID`'s channel's join was acknowledged: whether a tree pull is owed (once).
    mutating func joined(_ rootID: UUID) -> Bool { pending.remove(rootID) != nil }

    mutating func forget(_ rootID: UUID) { pending.remove(rootID) }
}

enum TripTreeSync {
    // MARK: Pull

    /// What a pull of `rootID`'s tree (`fetchTree`: its live rows, and tombstones of the lists this device has)
    /// means for `local`, this device's synced copies of the tree's lists (the root may be among them; it's
    /// skipped). `hasBaseline` says whether the server was seen to hold a list
    /// (`ListMetadataJournal.hasServerBaseline`: a seeded assumption doesn't count). `complete` is false for a
    /// single realtime row, which says nothing about the lists it doesn't name, and for a pull that filled its
    /// page (`isCompletePull`). `changedDuringPull` holds the lists this device confirmed, adopted, added or
    /// removed after the pull's fetch began: the snapshot is older than what the device knows of them. `asked`
    /// is the lists the fetch asked about (`treePath`'s known ids: this device's lists of the tree when it began;
    /// nil, every list): a member decides by absence only for those, as one that iCloud brought from their other
    /// iPhone since was adopted there from a server row this snapshot may predate (review 2, S2). A member's
    /// copies only ever come from the server, so one the device had when the fetch began was on the server then.
    ///
    /// | Local | Remote | Outcome |
    /// |---|---|---|
    /// | — | live | `create` |
    /// | live | live | `update` (without a baseline the server's copy wins: `ListMetadataJournal.receive`) |
    /// | live | tombstoned | `remove` (even when changed during the pull: a tombstone is final) |
    /// | live, has a baseline | absent | member: `remove`; owner: `detach` |
    /// | live, no baseline | absent | owner: `upload`; member: `remove` |
    /// | changed during the pull | live or absent | nothing |
    /// | — | tombstoned | nothing |
    /// | live, its parent tombstoned in the pull | — | `remove` |
    /// | live, its parent neither here nor in the pull | — | member: `remove`; owner: nothing (iCloud hasn't delivered the parent) |
    /// | member, not asked about (arrived after the fetch began) | absent | nothing |
    /// | below a removed list | — | `remove` |
    static func plan(rootID: UUID, remote: [RemoteList], local: [ClearList], hasBaseline: (UUID) -> Bool,
                     isOwner: Bool, complete: Bool = true, changedDuringPull: Set<UUID> = [],
                     asked: Set<UUID>? = nil) -> TreePlan {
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
            } else if changedDuringPull.contains(id) {
                continue
            } else if localByID[id] != nil {
                plan.update.append((id, row))
            } else {
                plan.create.append(row)
            }
        }
        var detach: Set<UUID> = []
        if complete {
            var waiting: Set<UUID> = []
            // A member's list the fetch didn't ask about arrived after it began: the snapshot can't speak for it.
            func unasked(_ id: UUID) -> Bool { !isOwner && asked.map { !$0.contains(id) } == true }
            // A list whose parent is neither the root, nor here, nor live in the pull: only the parent's tombstone
            // removes it on the owner's devices (iCloud may not have delivered the parent yet, and a delete here
            // would be mirrored to the device that made it). A member's copy can't stay.
            for list in live where !gone.contains(list.id) && !changedDuringPull.contains(list.id) {
                guard let up = list.parentListID, up != rootID, localByID[up] == nil else { continue }
                if let parentRow = rows[up] {
                    if parentRow.deletedAt != nil { gone.insert(list.id) }
                } else if isOwner || unasked(list.id) {
                    waiting.insert(list.id)
                } else {
                    gone.insert(list.id)
                }
            }
            for list in live where rows[list.id] == nil && !gone.contains(list.id) && !waiting.contains(list.id)
                && !changedDuringPull.contains(list.id) && !unasked(list.id) {
                if !isOwner {
                    gone.insert(list.id)
                } else if hasBaseline(list.id) {
                    detach.insert(list.id)
                } else {
                    plan.upload.append(list.id)
                }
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
        func shallowerFirst(_ first: UUID, _ second: UUID) -> Bool {
            let (firstDepth, secondDepth) = (depth(first), depth(second))
            return firstDepth != secondDepth ? firstDepth < secondDepth : first.sortsBefore(second)
        }
        plan.upload = plan.upload.sorted(by: shallowerFirst)
        plan.remove = gone.sorted { shallowerFirst($1, $0) }
        plan.detach = detach.sorted { shallowerFirst($1, $0) }
        return plan
    }

    /// A tree pull's page: a tree holds at most 50 live lists, and the tombstones asked for are only those of
    /// lists this device has, so a full page means rows may be missing.
    static let treePageLimit = 2 * TripLayout.maxLists

    /// `fetchTree`'s request (§4.9): the live rows below `rootID`, plus the tombstones of `knownIDs` (the lists
    /// of the tree on this device), ordered by id, one page. Deleted stops pile up without bound (the server's
    /// `too_many` counts only live rows), so tombstones are never fetched wholesale.
    static func treePath(rootID: UUID, knownIDs: [UUID]) -> String {
        let root = rootID.uuidString.lowercased()
        let known = Set(knownIDs.map { $0.uuidString.lowercased() }).subtracting([root]).sorted()
        let rows = known.isEmpty ? "deleted_at=is.null" : "or=(deleted_at.is.null,id.in.(\(known.joined(separator: ","))))"
        return "/rest/v1/grocery_lists?root_list_id=eq.\(root)&\(rows)&select=*&order=id.asc&limit=\(treePageLimit)"
    }

    /// Whether a pull's rows are the whole answer: a full page may have cut some off, so absence then proves
    /// nothing (`plan(complete: false)`).
    static func isCompletePull(rowCount: Int) -> Bool { rowCount < treePageLimit }

    /// The lists whose items to pull right after a plan is applied: a realtime row's new stops (their plans'
    /// events were filtered out until the channel rebinds). A tree pull pulls every list's items itself.
    static func itemPulls(after plan: TreePlan, complete: Bool) -> [UUID] {
        complete ? [] : plan.create.compactMap { UUID(uuidString: $0.id) }
    }

    /// How a pull's `update` reaches a local copy.
    static func updateAction(for list: ClearList, root: ClearList, isTracked: Bool) -> TreeUpdateAction {
        list.shareRole != root.shareRole || !isTracked ? .adopt : .merge
    }

    /// A stop of the tree this device doesn't sync yet (§4.4 `create`), or a copy taken anew: the server's
    /// metadata and shape, filed, with the root's sharing. `existing` (a revoked copy, one iCloud brought) is
    /// reused. The engine then takes the server's copy as its baseline and pulls its items in full.
    @discardableResult
    static func adoptRemote(_ remote: RemoteList, existing: ClearList?, under root: ClearList, in context: ModelContext) -> ClearList? {
        guard let id = UUID(uuidString: remote.id) else { return nil }
        let list: ClearList
        if let existing {
            list = existing
        } else {
            list = ClearList(id: id, name: remote.name, emoji: remote.emoji,
                             listType: ListType(rawValue: remote.listType) ?? .general, accentColorHex: remote.accentColorHex)
            context.insert(list)
        }
        TripTreeEdits.inheritSharing(list, from: root)
        SyncedListMetadata(remote).apply(to: list)
        list.fitServerBounds()
        refile(list, wasStop: true)
        return list
    }

    // MARK: Re-adopting stops iCloud brought after a share (owner)

    /// Personal lists of this account (`scope`, or not yet assigned) under `rootID`: made on another of the
    /// owner's devices while the trip was personal there, and brought by iCloud after this device shared it.
    /// Never uploaded and never pulled, they'd be invisible to members, and orphans after Stop Sharing.
    /// Parents first.
    static func readoptCandidates(rootID: UUID, in lists: [ClearList], scope: String) -> [ClearList] {
        var seen: Set<UUID> = []
        let found = lists.filter {
            !$0.isDeleted && !$0.isSharedRemotely && !$0.isTemplate && $0.rootListID == rootID && $0.parentListID != nil
                && ($0.backupAccountScope == scope || $0.backupAccountScope == AccountDataMigration.unassignedBackup)
                && seen.insert($0.id).inserted
        }
        func depth(_ list: ClearList) -> Int { list.parentListID == rootID ? 2 : 3 }
        return found.sorted { depth($0) != depth($1) ? depth($0) < depth($1) : $0.id.sortsBefore($1.id) }
    }

    /// The candidates join the shared tree: the root's sharing, filed. Those whose rows are `tombstoned` (the
    /// share's clean-up tombstoned what this device didn't have) take new ids, the same on every device
    /// (`readoptedID`), for them and their items; children follow their parent's new id. Returns old → new.
    @discardableResult
    static func readopt(_ candidates: [ClearList], tombstoned: Set<UUID>, under root: ClearList) -> [UUID: UUID] {
        let map = TripTreeEdits.reidentify(candidates.filter { tombstoned.contains($0.id) }, using: { readoptedID($0) })
        for list in candidates {
            if let parent = list.parentListID, let new = map[parent], list.parentListID != new { list.parentListID = new }
            TripTreeEdits.inheritSharing(list, from: root)
            list.fileUnderTrip()
        }
        return map
    }

    /// The id a list or item takes when its own is a tombstone it must live on past: a name-based UUID
    /// (version 5 layout) from SHA-256 of `"clearlist.readopt." + id` (lowercase), so every device (and Android)
    /// derives the same one and two devices re-adopting it never make two.
    static func readoptedID(_ id: UUID) -> UUID {
        let digest = Array(SHA256.hash(data: Data("clearlist.readopt.\(id.uuidString.lowercased())".utf8)))
        var b = Array(digest.prefix(16))
        b[6] = (b[6] & 0x0F) | 0x50
        b[8] = (b[8] & 0x3F) | 0x80
        return UUID(uuid: (b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]))
    }

    // MARK: Uploads (owner)

    /// What an upload does with a list, given its row now (`row`, nil when the server has none) and whether this
    /// device put it in the tree (`intended`: an add or a move here, or a re-adoption; persisted until it lands).
    ///
    /// | Row | Intended here | Otherwise |
    /// |---|---|---|
    /// | none | `upload` | `upload` |
    /// | tombstoned under this root | `remove` | `remove` |
    /// | tombstoned elsewhere | `reidentify` | `wait` |
    /// | live under this root | `upload` | `adopt` |
    /// | live elsewhere (another trip, the top level) | `upload` (it's moved) | `wait` |
    ///
    /// The same check reads an upsert's reply: a row that comes back with `deleted_at` met a tombstone.
    static func uploadCheck(row: RemoteList?, rootID: UUID, intended: Bool) -> TreeUploadCheck {
        guard let row else { return .upload }
        let here = row.rootListID?.lowercased() == rootID.uuidString.lowercased()
        if row.deletedAt != nil { return here ? .remove : (intended ? .reidentify : .wait) }
        if here { return intended ? .upload : .adopt }
        return intended ? .upload : .wait
    }

    /// `uploadCheck` for a batch, in `lists`' order: a list whose parent (in the batch) waits, waits too, and
    /// one whose parent is removed is removed with it.
    static func uploadChecks(_ lists: [ClearList], rows: [RemoteList], rootID: UUID,
                             intended: (UUID) -> Bool) -> [(id: UUID, check: TreeUploadCheck)] {
        let byID = Dictionary(rows.compactMap { row in UUID(uuidString: row.id).map { ($0, row) } }, uniquingKeysWith: { first, _ in first })
        var decided: [UUID: TreeUploadCheck] = [:]
        for list in lists.sorted(by: { TripTree.depth(of: $0, in: lists) < TripTree.depth(of: $1, in: lists) }) {
            var check = uploadCheck(row: byID[list.id], rootID: rootID, intended: intended(list.id))
            switch list.parentListID.flatMap({ decided[$0] }) {
            case .remove?: check = .remove
            case .wait?: if check != .remove { check = .wait }
            default: break
            }
            decided[list.id] = check
        }
        return lists.compactMap { list in decided[list.id].map { (list.id, $0) } }
    }

    /// Upserts list rows (`upsert` returns the stored rows), as one bulk statement; a tree refusal of the bulk
    /// is retried row by row, in order (parents first), each refused row reported once. A row that comes back
    /// tombstoned isn't accepted. Any other error stops the run.
    static func uploadRows(_ uploads: [(id: UUID, row: [String: Any])],
                           upsert: ([[String: Any]]) async throws -> [RemoteList]) async -> TreeUploadResult {
        var result = TreeUploadResult()
        func take(_ replies: [RemoteList], for batch: [(id: UUID, row: [String: Any])]) {
            let dead = Set(replies.filter { $0.deletedAt != nil }.compactMap { UUID(uuidString: $0.id) })
            for upload in batch {
                if dead.contains(upload.id) { result.tombstoned.append(upload.id) } else { result.accepted.append(upload.id) }
            }
        }
        do {
            take(try await upsert(uploads.map(\.row)), for: uploads)
        } catch let error as SupabaseError where error.isTreeRefusal {
            for upload in uploads {
                do {
                    take(try await upsert([upload.row]), for: [upload])
                } catch let error as SupabaseError where error.isTreeRefusal {
                    result.refused.append(upload.id)
                } catch {
                    result.stopped = true
                    break
                }
            }
        } catch {
            result.stopped = true
        }
        return result
    }

    // MARK: Sharing a trip

    /// What sharing a trip does with the live rows under its root (`rows`) that aren't in the local tree
    /// (`treeIDs`, lowercase): the personal backup never deletes, so a stop deleted while the trip was personal
    /// can still be a live row there; members must not get it, nor this device re-create it. `local` resolves
    /// this account's lists on the device: one that's here, whatever its sharing, keeps its own shape and is
    /// never tombstoned.
    static func shareCleanup(rows: [RemoteList], treeIDs: Set<String>, local: (UUID) -> ClearList?) -> [ShareCleanup] {
        rows.compactMap { row in
            guard row.deletedAt == nil, !treeIDs.contains(row.id.lowercased()) else { return nil }
            guard let list = UUID(uuidString: row.id).flatMap(local) else { return .tombstone(row.id.lowercased()) }
            guard list.isSharedRemotely else { return .reshape(list.id) }
            guard list.shareRole == "owner", let other = list.rootListID else { return nil }
            return .upload(list.id, root: other)
        }
    }

    // MARK: Realtime

    /// The `postgres_changes` of a tree's one channel (topic `realtime:coop:<root>`, §4.5). A plain list (not a
    /// tree, only its root) gets the single-list bindings, byte for byte; a tree (`isTree`: a trip, even
    /// without stops, so its first stop's row arrives live; or a list with stops) gets items and activity of
    /// every live list (lowercase, sorted, in one `in.(…)`), the root's row, the rows below it, and the root's
    /// memberships.
    static func bindings(rootID: UUID, listIDs: [UUID], isTree: Bool = false) -> [RealtimePostgresBinding] {
        let root = rootID.uuidString.lowercased()
        let ids = Array(Set(listIDs.map { $0.uuidString.lowercased() } + [root])).sorted()
        guard isTree || ids != [root] else {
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

    /// Whether a joined channel must join again: its bindings changed (a stop added or removed, a plain list
    /// turned into a trip or back). The engine then owes it a catch-up pull (`TreeCatchUps`).
    static func needsRebind(bound: [RealtimePostgresBinding]?, wanted: [RealtimePostgresBinding]) -> Bool {
        bound != wanted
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

    /// A lifecycle unit's lists (`SharedListSyncEngine.unitLists`: Stop Sharing, delete, leave, revocation, a
    /// role change, the channel's bindings), from `synced`, this account's shared copies on the device: the root
    /// first (when it's here), then its stops by depth, then any list of this root whose parent isn't here, so
    /// a pull can still remove or keep it.
    static func unit(rootID: UUID, in synced: [ClearList]) -> [ClearList] {
        let lists = synced.filter { !$0.isDeleted && ($0.id == rootID || $0.rootListID == rootID) }
        let tree = TripTree.tree(rootID: rootID, in: lists)
        let placed = Set(tree.map(\.id))
        var rest: Set<UUID> = []
        return tree + lists.filter { !placed.contains($0.id) && rest.insert($0.id).inserted }
    }

    /// The lists a role on `root` reaches (memberships exist only on the root, M5 §4.7): every list of its unit
    /// but revoked stops (a rejoin adopts those anew).
    static func roleTargets(of root: ClearList, unit: [ClearList]) -> [ClearList] {
        unit.filter { $0.shareRole != "revoked" || $0 === root }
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

    /// Gives `list` the role (`SharedListSyncEngine.setShareRole`) and says how its write access moved (none
    /// for a personal copy); the engine then resets a demoted copy's sync state or seeds a promoted one's.
    @discardableResult
    static func setRole(_ role: String, of list: ClearList) -> RoleChange {
        let change = list.isSharedRemotely ? roleChange(from: list.shareRole, to: role) : .none
        list.shareRole = role
        return change
    }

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
        if [401, 408, 409, 429].contains(status) || status >= 500 || status < 400 { return .keep }
        return .drop
    }

    /// Deleting `list`, a stop, with its subtree (§4.6; `SharedListSyncEngine.treeListsWillBeDeleted`): the
    /// lists to forget (deepest first) and the one tombstone for the top, always queued: a PATCH of a row the
    /// server never had matches nothing and answers 204, and a device's journal says nothing about whether
    /// another of the owner's devices uploaded it. The server deletes everything below.
    static func stopDelete(of list: ClearList, unit: [ClearList], at date: Date) -> (forget: [UUID], delete: QueuedListDelete) {
        (TripTreeEdits.subtree(of: list, in: unit).map(\.id),
         QueuedListDelete(listID: list.id.uuidString.lowercased(), deletedAt: SupabaseTimestamp.string(from: date)))
    }
}
