//
//  Cycle2SyncTests.swift
//  ClearlistTests
//
//  Sync boundary bounds, the one row-body shape per table, the incremental
//  personal backup (request counts), and coalesced journal writes.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

@MainActor
@Suite struct ServerBoundsTests {
    @Test func textIsCutByServerCharactersWithoutSplittingAnEmoji() {
        #expect(ServerBounds.text("Milk", limit: 1000) == "Milk")
        #expect(ServerBounds.text(String(repeating: "a", count: 1500), limit: 1000).count == 1000)
        // A family emoji is one Character but five Unicode scalars, which is
        // what Postgres char_length counts: it must not straddle the limit.
        let family = "👨‍👩‍👧"
        let cut = ServerBounds.text(String(repeating: "a", count: 998) + family, limit: 1000)
        #expect(cut == String(repeating: "a", count: 998))
        #expect(ServerBounds.text(String(repeating: family, count: 300), limit: 1000).unicodeScalars.count == 1000)
    }

    @Test func modelsAreBroughtWithinTheServersColumns() throws {
        let item = ListItem(name: String(repeating: "n", count: 1200), notes: String(repeating: "x", count: 12_000),
                            estimatedPrice: 1e12)
        item.quantity = .nan
        item.fitServerBounds()
        #expect(item.name.count == ServerBounds.nameLength)
        #expect(item.notes?.count == ServerBounds.notesLength)
        #expect(item.estimatedPrice == ServerBounds.maxAmount)
        #expect(item.quantity == 1)

        let list = ClearList(name: String(repeating: "L", count: 1001))
        list.budget = -5
        list.fitServerBounds()
        #expect(list.name.count == ServerBounds.nameLength)
        #expect(list.budget == 0)

        let fine = ListItem(name: "Eggs", quantity: 12, notes: "free range", estimatedPrice: 3.2)
        fine.fitServerBounds()
        #expect(fine.name == "Eggs" && fine.quantity == 12 && fine.notes == "free range" && fine.estimatedPrice == 3.2)
    }
}

@MainActor
@Suite struct SupabaseRowsTests {
    @Test func listRowCoversBothFormerShapesAndKeepsPinAndArchivePersonal() {
        let personal = ClearList(name: "Groceries", isPinned: true)
        let row = SupabaseRows.list(personal, userID: "user-1")
        #expect(Set(row.keys) == ["id", "name", "emoji", "list_type", "accent_color_hex", "is_permanent",
                                  "budget", "is_pinned", "is_archived", "user_id"])
        #expect(row["budget"] is NSNull)            // clearing a budget reaches the server
        #expect(row["is_pinned"] as? Bool == true)
        #expect(row["updated_at"] == nil)           // server-stamped

        let member = ClearList(name: "Shared")
        member.isSharedRemotely = true
        member.shareRole = "editor"
        member.budget = 40
        let memberRow = SupabaseRows.list(member, userID: nil)
        #expect(memberRow["is_pinned"] == nil && memberRow["is_archived"] == nil && memberRow["user_id"] == nil)
        #expect(memberRow["budget"] as? Double == 40)
    }

    @Test func itemRowsHaveIdenticalKeysSoABulkUpsertKeepsEveryColumn() {
        let listID = UUID()
        let bare = ListItem(name: "Milk")
        let full = ListItem(name: "Eggs", notes: "free range", estimatedPrice: 2.5, recipeSource: "Omelette")
        full.isChecked = true
        full.checkedBy = "Sam"
        full.checkedAt = Date(timeIntervalSince1970: 1_700_000_000)
        let bareRow = SupabaseRows.item(bare, listID: listID, userID: "user-1")
        let fullRow = SupabaseRows.item(full, listID: listID, userID: "user-1")
        #expect(Set(bareRow.keys) == Set(fullRow.keys))
        #expect(Set(bareRow.keys).isSuperset(of: ["id", "list_id", "user_id", "name", "emoji", "quantity", "unit",
                                                  "category", "is_checked", "source", "sort_order", "notes", "price",
                                                  "recipe_source", "checked_by", "checked_at"]))
        #expect(bareRow["updated_at"] == nil && bareRow["deleted_at"] == nil)
        #expect(bareRow["notes"] is NSNull && bareRow["price"] is NSNull)
        #expect(fullRow["checked_by"] as? String == "Sam")
        #expect(fullRow["list_id"] as? String == listID.uuidString)
    }
}

@MainActor
@Suite struct PersonalBackupTests {
    /// Counts requests; `failure` decides what each one does.
    private final class Server {
        var listRequests = 0, itemRequests = 0
        var failure: (_ lists: [[String: Any]]) -> Error? = { _ in nil }
        var total: Int { listRequests + itemRequests }

        var uploader: SupabaseSyncService.Uploader {
            .init(lists: { rows in
                self.listRequests += 1
                if let error = self.failure(rows) { throw error }
            }, items: { _ in
                self.itemRequests += 1
            })
        }
    }

    private func snapshots(_ count: Int, itemsEach: Int = 5) throws -> [SupabaseSyncService.Snapshot] {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        return (0..<count).map { index in
            let list = ClearList(name: "List \(index)")
            context.insert(list)
            for itemIndex in 0..<itemsEach {
                let item = ListItem(name: "Item \(itemIndex)")
                context.insert(item)
                list.items.append(item)
            }
            return SupabaseSyncService.Snapshot(list, userID: "user-1")
        }
    }

    @Test func unchangedListsCostNoRequestsOnlineOrOffline() async throws {
        let lists = try snapshots(20)
        let server = Server()
        var uploaded: [String: String] = [:]
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        #expect(server.total == 2)                   // first run: one bulk request per table
        #expect(uploaded.count == 20)

        server.listRequests = 0; server.itemRequests = 0
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        server.failure = { _ in URLError(.notConnectedToInternet) }
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        #expect(server.total == 0)                   // unchanged: nothing sent, online or offline
    }

    @Test func offlineStopsAfterOneRequestAndRecordsNothing() async throws {
        let lists = try snapshots(20)
        let server = Server()
        server.failure = { _ in URLError(.notConnectedToInternet) }
        var uploaded: [String: String] = [:]
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        #expect(server.total == 1)                   // no per-row fallback on a connectivity error
        #expect(uploaded.isEmpty)

        server.failure = { _ in SupabaseError.httpError(statusCode: 503, message: "busy") }
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        #expect(server.total == 2)
        #expect(uploaded.isEmpty)
    }

    @Test func aRejectedBatchFallsBackToOneBulkUpsertPerList() async throws {
        let lists = try snapshots(20)
        let bad = lists[7].listID
        let server = Server()
        server.failure = { rows in
            rows.contains { $0["id"] as? String == bad } ? SupabaseError.httpError(statusCode: 400, message: "bad row") : nil
        }
        var uploaded: [String: String] = [:]
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        // 1 rejected batch, then 20 list upserts + 19 item upserts (the bad list stops at its list row).
        #expect(server.listRequests == 21)
        #expect(server.itemRequests == 19)
        #expect(uploaded.count == 19)
        #expect(uploaded[bad] == nil)                // retried next foreground
    }

    @Test func onlyChangedListsAreSentAndDeletedOnesLeaveTheLedger() async throws {
        let lists = try snapshots(3, itemsEach: 1)
        let server = Server()
        var uploaded: [String: String] = [:]
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: server.uploader)
        uploaded[lists[1].listID] = "stale"          // list 1 changed since its backup
        uploaded["gone"] = "deleted-locally"
        server.listRequests = 0
        var sent: [[String: Any]] = []
        let recording = SupabaseSyncService.Uploader(lists: { sent += $0; server.listRequests += 1 }, items: { _ in })
        await SupabaseSyncService.upload(lists, uploaded: &uploaded, using: recording)
        #expect(server.listRequests == 1)
        #expect(sent.map { $0["id"] as? String } == [lists[1].listID])
        #expect(Set(uploaded.keys) == Set(lists.map(\.listID)))
    }
}

@MainActor
@Suite struct CoalescedWriteTests {
    private func drainMainQueue() async {
        await withCheckedContinuation { done in DispatchQueue.main.async { done.resume() } }
    }

    @Test func aPullsWorthOfRequestsIsOneWrite() async {
        var writes = 0
        let writer = CoalescedWrite { writes += 1 }
        for _ in 0..<200 { writer.request() }        // one per applied row of a 200-row pull
        #expect(writes == 0)
        await drainMainQueue()
        #expect(writes == 1)
    }

    @Test func anImmediateWriteAbsorbsThePendingRequest() async {
        var writes = 0
        let writer = CoalescedWrite { writes += 1 }
        writer.request()
        writer.now()                                 // e.g. an enqueue right before I/O
        #expect(writes == 1)
        await drainMainQueue()
        #expect(writes == 1)
        writer.request()
        await drainMainQueue()
        #expect(writes == 2)
    }
}
