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
                .map { SupabaseRows.item($0, listID: list.id, userID: userID, soleWriter: true) }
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
            let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            // Shared lists sync through SharedListSyncEngine. Backing them up here
            // would push stale local snapshots over collaborators' newer edits.
            let key = "clearlist.backup.\(lease.scope).fingerprints"
            var uploaded = UserDefaults.standard.dictionary(forKey: key) as? [String: String] ?? [:]
            let snapshots = backupSnapshots(of: lists, scope: manager.accountScope, userID: userID, uploaded: uploaded)
            await upload(snapshots, uploaded: &uploaded,
                         using: Uploader(lists: manager.upsertListRows, items: manager.upsertListItemRows))
            guard (try? manager.validate(lease)) != nil else { return }
            UserDefaults.standard.set(uploaded, forKey: key)
        }
    }

    /// The lists a backup sends, parents first (M5 §4.10): every eligible top-level list that isn't archived
    /// or a template, each followed by its eligible live stops by depth, whatever their (filed) archive flag.
    /// A stop of an ineligible trip, or an orphan, is never backed up; `upsertListRows` sends them by depth.
    static func backedUp(_ lists: [ClearList], scope: String) -> [ClearList] {
        let roots = lists.filter {
            !$0.isDeleted && !$0.isArchived && !$0.isTemplate && $0.parentListID == nil && $0.isEligibleForBackup(in: scope)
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
    static func upload(_ snapshots: [Snapshot], uploaded: inout [String: String], using uploader: Uploader) async {
        let current = Set(snapshots.map(\.listID))
        uploaded = uploaded.filter { current.contains($0.key) }
        let changed = snapshots.filter { uploaded[$0.listID] != $0.fingerprint }
        guard !changed.isEmpty else { return }
        do {
            try await send(changed, using: uploader)
            for snapshot in changed { uploaded[snapshot.listID] = snapshot.fingerprint }
        } catch where isRejection(error) {
            for snapshot in changed {
                do {
                    try await send([snapshot], using: uploader)
                    uploaded[snapshot.listID] = snapshot.fingerprint
                } catch let error as SupabaseError where error.isTreeRefusal {
                    do {
                        try await send([snapshot.droppingStructure()], using: uploader)
                        uploaded[snapshot.listID] = snapshot.fingerprint
                    } catch where isRejection(error) {
                        continue
                    } catch {
                        return
                    }
                } catch where isRejection(error) {
                    continue
                } catch {
                    return
                }
            }
        } catch {
            return
        }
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
