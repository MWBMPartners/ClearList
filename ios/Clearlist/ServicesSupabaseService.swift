//
//  ServicesSupabaseService.swift
//  Clearlist
//
//  SupabaseSyncService — the personal-list backup to Supabase, run on launch
//  and every foreground. All auth and REST plumbing lives in SupabaseManager.
//

import Foundation
import SwiftData
import CryptoKit

// MARK: - Personal backup

/// Uploads personal lists (not shared ones, which SharedListSyncEngine owns)
/// that changed since this account's last successful backup. CloudKit remains
/// the authoritative device sync; Supabase gets an eventually-consistent copy.
@MainActor
enum SupabaseSyncService {

    /// One personal list's rows, captured before any request: the model may
    /// be deleted while the upload is suspended.
    struct Snapshot {
        let listID: String
        let list: [String: Any]
        let items: [[String: Any]]
        /// Content hash of the rows; unchanged means nothing to upload. Marked (`structureMark`) when the row
        /// carries a shape, so the next backup knows the server holds one.
        let fingerprint: String

        /// `previous` is this device's last backed-up fingerprint of the list (nil for none).
        init(_ list: ClearList, userID: String, previous: String? = nil) {
            list.fitServerBounds()
            for item in list.items { item.fitServerBounds() }
            listID = list.id.uuidString
            // Only the owner writes these rows, so each carries every optional
            // column, null when unset: a value cleared since the last backup is
            // cleared on the server too, and can't return if the list is shared.
            // The tree's structure goes only once set (`backup`): a device that
            // hasn't yet received a move into a shared trip must never move the
            // list back out. The one exception is this device's own last backup
            // having sent a shape: the four nulls then reshape the row, so a list
            // moved out of a personal trip leaves it (review 2, S3).
            let row = SupabaseRows.list(list, userID: userID, soleWriter: true, backup: true)
            self.list = Self.hadStructure(previous)
                ? SupabaseRows.list(list, userID: userID, soleWriter: true, backup: true, structureBackedUp: true) : row
            // Relationship order isn't stable across launches; the fingerprint must be.
            items = list.items.sorted { $0.id.uuidString < $1.id.uuidString }
                .map { SupabaseRows.item($0, listID: list.id, userID: userID, soleWriter: true, backup: true) }
            // `try?` can't catch JSONSerialization's exception for an invalid
            // object, so check first (rows are bounded; this is a backstop, and
            // jsonBody refuses such rows at upload time). The hash leaves the
            // nulls out: once they've landed, the next backup's row (without
            // them) is unchanged.
            let rows = [row, items] as [Any]
            let canonical = JSONSerialization.isValidJSONObject(rows)
                ? (try? JSONSerialization.data(withJSONObject: rows, options: .sortedKeys)) ?? Data()
                : Data()
            let hash = Data(SHA256.hash(data: canonical)).base64EncodedString()
            fingerprint = SyncedListMetadata(list).hasStructure ? Self.structureMark + hash : hash
        }

        private init(listID: String, list: [String: Any], items: [[String: Any]], fingerprint: String) {
            self.listID = listID
            self.list = list
            self.items = items
            self.fingerprint = fingerprint
        }

        /// The same rows without the tree's structure columns: what a backup sends when the server keeps the row's
        /// shape (a tree refusal: a stop with bills stays in its trip, a shape a stale copy would undo). The rest of
        /// the list and its items still back up, under the same fingerprint, so the refused shape isn't sent again
        /// until the list changes (seams review S3).
        func droppingStructure() -> Snapshot {
            Snapshot(listID: listID, list: list.filter { !SyncedListMetadata.structureColumnNames.contains($0.key) },
                     items: items, fingerprint: fingerprint)
        }

        /// The list alone, out of its folder: the server takes a list into a folder only from none (`in_other_group`).
        func outOfItsFolder() -> Snapshot {
            Snapshot(listID: listID, list: list.merging(["group_id": NSNull()]) { $1 }, items: [], fingerprint: fingerprint)
        }

        /// Prefixes the fingerprint of a row that sent a shape (base64 never holds a ":"). Fingerprints from
        /// before it read as shapeless: no nulls are sent for them.
        static let structureMark = "tree:"

        /// Whether the backup that recorded `fingerprint` sent a shape.
        static func hadStructure(_ fingerprint: String?) -> Bool { fingerprint?.hasPrefix(structureMark) == true }
    }

    /// The snapshots a backup sends, each against this device's last backed-up fingerprint of its list.
    static func backupSnapshots(of lists: [ClearList], scope: String, userID: String, uploaded: [String: String]) -> [Snapshot] {
        backedUp(lists, scope: scope).map { Snapshot($0, userID: userID, previous: uploaded[$0.id.uuidString]) }
    }

    /// The table writers, injectable so tests can count requests.
    struct Uploader {
        var lists: ([[String: Any]]) async throws -> Void
        var items: ([[String: Any]]) async throws -> Void
    }

    /// Safe to call on every foreground: upserts are idempotent, and a call that
    /// overlaps another (e.g. Settings adopting lists mid-backup) still uploads
    /// what it sees.
    static func syncAll(context: ModelContext) async {
        let manager = SupabaseManager.shared
        let lease = AccountOperation.lease ?? manager.accountLease
        guard (try? manager.validate(lease)) != nil else { return }
        await AccountOperation.$lease.withValue(lease) {
            guard manager.isAuthenticated, let userID = manager.currentUserId else { return }
            let fetched = try? context.fetch(FetchDescriptor<ClearList>())
            let lists = fetched ?? []
            // Shared lists sync through SharedListSyncEngine. Backing them up here
            // would push stale local snapshots over collaborators' newer edits.
            let key = "clearlist.backup.\(lease.scope).fingerprints"
            var uploaded = UserDefaults.standard.dictionary(forKey: key) as? [String: String] ?? [:]
            // A personal list's details or purpose wait until the server is known to take them.
            if !UniversalColumns.live, backedUp(lists, scope: manager.accountScope).contains(where: {
                $0.purpose?.isEmpty == false || $0.items.contains { $0.factsJSON?.isEmpty == false }
            }) {
                await manager.probeUniversalColumns()
                guard (try? manager.validate(lease)) != nil else { return }
            }
            let snapshots = backupSnapshots(of: lists, scope: manager.accountScope, userID: userID, uploaded: uploaded)
            let before = Set(uploaded.keys.map { $0.lowercased() })
            let landed = await upload(snapshots, uploaded: &uploaded,
                                      using: Uploader(lists: manager.upsertBackupListRows, items: manager.upsertListItemRows))
            guard (try? manager.validate(lease)) != nil else { return }
            UserDefaults.standard.set(uploaded, forKey: key)
            // GDPR DEV-05 (API_CONTRACT 8.1): after the uploads, prune what this device no longer holds. A list is
            // forgotten only when it is gone from the local store; a failed fetch forgets nothing.
            var pending = PrunePending.load(scope: lease.scope)
            if fetched != nil {
                pending.forget = forgetting(pending.forget, backedUpBefore: before, lists: lists)
            }
            await prune(snapshots, uploaded: uploaded, landed: landed, pending: &pending,
                        using: Pruner(call: manager.backupPrune))
            guard (try? manager.validate(lease)) != nil else { return }
            pending.save(scope: lease.scope)
        }
    }

    // MARK: Prune (clearlist_backup_prune, API_CONTRACT 8.1)

    /// What the server still has to be told, per account: lists to prune to their sent item ids, lists to forget.
    /// Lowercase ids. `forget` is `clearlist.backup.<scope>.forget`, `lists` is `clearlist.backup.<scope>.prune`.
    struct PrunePending: Equatable {
        var lists: Set<String> = []
        var forget: Set<String> = []

        static func defaultsKey(scope: String) -> String { "clearlist.backup.\(scope).forget" }
        static func listsKey(scope: String) -> String { "clearlist.backup.\(scope).prune" }

        static func load(scope: String, defaults: UserDefaults = .standard) -> PrunePending {
            PrunePending(lists: Set(defaults.stringArray(forKey: listsKey(scope: scope)) ?? []),
                         forget: Set(defaults.stringArray(forKey: defaultsKey(scope: scope)) ?? []))
        }

        func save(scope: String, defaults: UserDefaults = .standard) {
            defaults.set(forget.sorted(), forKey: Self.defaultsKey(scope: scope))
            defaults.set(lists.sorted(), forKey: Self.listsKey(scope: scope))
        }
    }

    /// The pending forget set after a run: the lists this device backed up before that are gone from the local store.
    /// A list that is archived, a template, shared or in another account's scope still exists, so it is never forgotten
    /// (it merely stops being backed up); and an id that is back on the device leaves the set.
    static func forgetting(_ pending: Set<String>, backedUpBefore: Set<String>, lists: [ClearList]) -> Set<String> {
        let existing = Set(lists.filter { !$0.isDeleted }.map { $0.id.uuidString.lowercased() })
        return pending.union(backedUpBefore).subtracting(existing)
    }

    /// The prune call, injectable so tests can count and fail it. The reply's status and body are read as any REST answer.
    struct Pruner {
        var call: (_ lists: [[String: Any]], _ forget: [String]) async throws -> (status: Int, data: Data)
    }

    static let pruneListsPerCall = 200
    static let pruneForgetPerCall = 500
    static let pruneItemsPerList = 10_000

    /// Sends the prune for lists whose rows landed (this run, or an earlier run whose prune failed) and for the
    /// forgotten ones. Never for a list whose current rows aren't on the server (`uploaded` doesn't hold its
    /// fingerprint), so the server never loses an item it hasn't been sent. Quiet: a failure keeps the pending ids
    /// for the next run, `PGRST202` (no RPC yet) sends nothing more, and only a code is ever logged.
    static func prune(_ snapshots: [Snapshot], uploaded: [String: String], landed: [String], pending: inout PrunePending,
                      using pruner: Pruner) async {
        let current = Set(snapshots.map { $0.listID.lowercased() })
        pending.lists.formUnion(landed.map { $0.lowercased() })
        pending.lists.formIntersection(current)
        let entries: [(id: String, entry: [String: Any])] = snapshots
            .filter { pending.lists.contains($0.listID.lowercased()) && uploaded[$0.listID] == $0.fingerprint }
            .compactMap { snapshot in
                let ids = Array(Set(snapshot.items.compactMap { ($0["id"] as? String)?.lowercased() })).sorted()
                guard ids.count <= pruneItemsPerList else { return nil }
                return (snapshot.listID.lowercased(), ["list_id": snapshot.listID.lowercased(), "item_ids": ids])
            }
        let forget = pending.forget.sorted()
        guard !entries.isEmpty || !forget.isEmpty else { return }
        let listChunks = stride(from: 0, to: entries.count, by: pruneListsPerCall).map { Array(entries[$0..<min($0 + pruneListsPerCall, entries.count)]) }
        let forgetChunks = stride(from: 0, to: forget.count, by: pruneForgetPerCall).map { Array(forget[$0..<min($0 + pruneForgetPerCall, forget.count)]) }
        for index in 0..<max(listChunks.count, forgetChunks.count) {
            let lists = index < listChunks.count ? listChunks[index] : []
            let ids = index < forgetChunks.count ? forgetChunks[index] : []
            let reply: (status: Int, data: Data)
            do { reply = try await pruner.call(lists.map(\.entry), ids) } catch { return }
            if (200..<300).contains(reply.status) {
                pending.lists.subtract(lists.map(\.id))
                pending.forget.subtract(ids)
                continue
            }
            let code = BillWire.errorCode(reply.data)
            #if DEBUG
            print("SupabaseSyncService: backup prune answered \(reply.status) \(code ?? "-")")
            #endif
            if reply.status == 404, code == "PGRST202" { return }
            if reply.status == 400, code == "22023" {
                // A client bug: the whole call was refused. Drop it so it isn't resent every run.
                pending.lists.subtract(lists.map(\.id))
                pending.forget.subtract(ids)
                continue
            }
            return
        }
    }

    /// The lists a backup sends, parents first (M5 §4.10): every eligible top-level list that isn't archived
    /// or a template, each followed by its eligible live stops by depth, whatever their (filed) archive flag.
    /// A stop of an ineligible trip, or an orphan, is never backed up; `upsertListRows` sends them by depth.
    static func backedUp(_ lists: [ClearList], scope: String) -> [ClearList] {
        // A group root goes whenever one of its lists does, archived or not: archiving a group archives its root only,
        // and a list can't be stored before its group (docs/groups/DESIGN.md D16, §4 §8).
        let groupsInUse = Set(lists.filter { !$0.isDeleted && !$0.isArchived && $0.parentListID == nil && $0.isEligibleForBackup(in: scope) }
            .compactMap(\.groupID))
        let roots = lists.filter {
            !$0.isDeleted && ((!$0.isArchived && !$0.isTemplate) || ($0.isGroup && groupsInUse.contains($0.id)))
                && $0.parentListID == nil && $0.isEligibleForBackup(in: scope)
        }
        var seen: Set<UUID> = []
        return roots.flatMap { root in
            [root] + TripTree.descendants(of: root.id, in: lists).filter { !$0.isTemplate && $0.isEligibleForBackup(in: scope) }
        }.filter { seen.insert($0.id).inserted }
    }

    /// Sends every snapshot whose fingerprint differs from `uploaded` in one
    /// bulk upsert per table and records what landed. A bulk statement is
    /// all-or-nothing, so when the server rejects it (HTTP 4xx: one bad row)
    /// each list is retried as its own bulk upsert; one whose shape the tree
    /// guard refuses goes again without it (`droppingStructure`), so the rest
    /// of it still backs up and it isn't retried every foreground. Offline or a
    /// server error stops the run and the next foreground retries. Lists that
    /// no longer exist are dropped from `uploaded`.
    /// Returns the ids of the lists whose rows landed in this run (for the prune).
    @discardableResult
    static func upload(_ snapshots: [Snapshot], uploaded: inout [String: String], using uploader: Uploader) async -> [String] {
        let current = Set(snapshots.map(\.listID))
        uploaded = uploaded.filter { current.contains($0.key) }
        let changed = snapshots.filter { uploaded[$0.listID] != $0.fingerprint }
        guard !changed.isEmpty else { return [] }
        var landed: [String] = []
        do {
            try await send(changed, using: uploader)
            for snapshot in changed { uploaded[snapshot.listID] = snapshot.fingerprint; landed.append(snapshot.listID) }
        } catch where isRejection(error) {
            for snapshot in changed {
                do {
                    try await send([snapshot], using: uploader)
                    uploaded[snapshot.listID] = snapshot.fingerprint
                    landed.append(snapshot.listID)
                } catch let error as SupabaseError where error.isTreeRefusal {
                    do {
                        let changedFolder = error.treeRefusalReason == "in_other_group" ? await changeFolder(snapshot, using: uploader) : false
                        if !changedFolder { try await send([snapshot.droppingStructure()], using: uploader) }
                        uploaded[snapshot.listID] = snapshot.fingerprint
                        landed.append(snapshot.listID)
                    } catch where isRejection(error) {
                        continue
                    } catch {
                        return landed
                    }
                } catch where isRejection(error) {
                    continue
                } catch {
                    return landed
                }
            }
        } catch {
            return landed
        }
        return landed
    }

    /// Out of the folder the server has it in, then into this one. False if either half failed.
    private static func changeFolder(_ snapshot: Snapshot, using uploader: Uploader) async -> Bool {
        do {
            try await send([snapshot.outOfItsFolder()], using: uploader)
            try await send([snapshot], using: uploader)
            return true
        } catch { return false }
    }

    private static func send(_ snapshots: [Snapshot], using uploader: Uploader) async throws {
        // Lists first — items FK-reference them. Items go in chunks of 400.
        try await uploader.lists(snapshots.map(\.list))
        let rows = snapshots.flatMap(\.items)
        for start in stride(from: 0, to: rows.count, by: 400) {
            try await uploader.items(Array(rows[start..<min(start + 400, rows.count)]))
        }
    }

    /// The server refused the rows themselves (not auth, not connectivity).
    private static func isRejection(_ error: Error) -> Bool {
        guard case SupabaseError.httpError(let status, _) = error else { return false }
        return (400..<500).contains(status) && status != 401
    }
}

extension SupabaseManager {
    /// The backup's list rows. A server without the projects migration takes them without the project columns: the
    /// device keeps those, and every other list still backs up.
    func upsertBackupListRows(_ rows: [[String: Any]]) async throws {
        do {
            try await upsertListRows(rows)
        } catch let error as SupabaseError where error.isMissingProjectColumns {
            try await upsertListRows(rows.map { $0.filter { !$0.key.hasPrefix("project_") } })
        }
    }
}
