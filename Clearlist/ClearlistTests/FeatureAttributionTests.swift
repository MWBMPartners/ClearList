//
//  FeatureAttributionTests.swift
//  ClearlistTests
//
//  "Added 2 min ago by Xavier": who added a shared item and when — stamped on
//  the first push, taken from the server on remote inserts, kept consistent
//  with CloudKit duplicate cleanup, shown under each item, and the one-time
//  display-name prompt's gate. No network.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

private func memoryContext() throws -> ModelContext {
    let container = try ModelContainer(for: ClearList.self, ListItem.self,
        configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    let context = ModelContext(container)
    context.autosaveEnabled = false
    return context
}

private func remote(_ id: UUID = UUID(), addedBy: String? = nil, createdAt: String? = nil) -> RemoteListItem {
    RemoteListItem(id: id.uuidString, listId: UUID().uuidString, name: "Milk", emoji: "🥛",
                   quantity: 1, unit: "each", category: "dairy", sortOrder: 0, isChecked: false,
                   checkedAt: nil, checkedBy: nil, notes: nil, price: nil, recipeSource: nil,
                   deletedAt: nil, updatedAt: "2026-10-14T09:30:15Z", lastModifiedBy: nil,
                   addedBy: addedBy, createdAt: createdAt)
}

// MARK: - Stamping on the first push

@MainActor
@Suite struct FirstPushAttributionTests {
    @Test func anInsertIsAttributedToTheAdderOnce() {
        let item = ListItem(name: "Milk")
        let row = ItemAttribution.firstPushRow(item, listID: UUID(), userID: "user-1", adderName: "  Xavier ")
        #expect(item.addedBy == "Xavier")
        #expect(row["added_by"] as? String == "Xavier")
        // A retried insert (or a later one under another name) never re-attributes.
        let retry = ItemAttribution.firstPushRow(item, listID: UUID(), userID: "user-1", adderName: "Sam")
        #expect(item.addedBy == "Xavier")
        #expect(retry["added_by"] as? String == "Xavier")
    }

    @Test func anExistingAttributionIsNeverReplaced() {
        // e.g. a collaborator's item still in a copy that is shared again.
        let item = ListItem(name: "Eggs", addedBy: "Sam")
        let row = ItemAttribution.firstPushRow(item, listID: UUID(), userID: "user-1", adderName: "Xavier")
        #expect(item.addedBy == "Sam")
        #expect(row["added_by"] as? String == "Sam")
    }

    @Test func withoutARealNameNothingIsStoredNotEvenThePlaceholder() {
        for name in [nil, "", "   \n"] as [String?] {
            let item = ListItem(name: "Bread")
            let row = ItemAttribution.firstPushRow(item, listID: UUID(), userID: nil, adderName: name)
            #expect(item.addedBy == nil)
            #expect(row["added_by"] is NSNull)
        }
        // The engine attributes with the loaded name only, never `myName`'s "Someone".
        let engine = SharedListSyncEngine.shared
        #expect(engine.myDisplayNameIfLoaded == SupabaseManager.shared.cachedDisplayName)
        if engine.myDisplayNameIfLoaded == nil { #expect(engine.myName == "Someone") }
        let item = ListItem(name: "Jam")
        _ = ItemAttribution.firstPushRow(item, listID: UUID(), userID: nil, adderName: engine.myDisplayNameIfLoaded)
        #expect(item.addedBy == engine.myDisplayNameIfLoaded)
    }

    @Test func longNamesAreBoundedToTheServerLimit() {
        let item = ListItem(name: "Rice")
        _ = ItemAttribution.firstPushRow(item, listID: UUID(), userID: nil, adderName: String(repeating: "n", count: 300))
        #expect(item.addedBy?.count == ServerBounds.displayNameLength)
    }

    @Test func personalBackupsNeverStampAndRowsKeepOneShape() throws {
        let context = try memoryContext()
        let list = ClearList(name: "Personal")
        context.insert(list)
        let plain = ListItem(name: "Tea"), named = ListItem(name: "Coffee", addedBy: "Sam")
        for item in [plain, named] {
            context.insert(item)
            list.items.append(item)
        }
        let snapshot = SupabaseSyncService.Snapshot(list, userID: "user-1")
        #expect(plain.addedBy == nil)
        let rows = Dictionary(uniqueKeysWithValues: snapshot.items.map { ($0["id"] as? String ?? "", $0) })
        #expect(rows[plain.id.uuidString]?["added_by"] is NSNull)
        #expect(rows[named.id.uuidString]?["added_by"] as? String == "Sam")
        // A bulk upsert needs identical keys in every row.
        #expect(Set(snapshot.items.map { Set($0.keys) }).count == 1)
    }
}

// MARK: - Applying remote rows

@MainActor
@Suite struct RemoteAttributionTests {
    @Test func rowsDecodeWithAndWithoutTheAttributionColumns() throws {
        let id = UUID().uuidString
        let base = """
        "id":"\(id)","list_id":"\(UUID().uuidString)","name":"Milk","quantity":1,"unit":"each",
        "category":"dairy","sort_order":0,"is_checked":false,"updated_at":"2026-10-14T09:30:15Z"
        """
        let full = try JSONDecoder().decode(RemoteListItem.self, from: Data(
            "{\(base),\"added_by\":\"Sam\",\"created_at\":\"2026-10-14T09:30:15.654321+00:00\"}".utf8))
        #expect(full.addedBy == "Sam")
        #expect(full.createdAt == "2026-10-14T09:30:15.654321+00:00")
        let older = try JSONDecoder().decode(RemoteListItem.self, from: Data("{\(base),\"added_by\":null}".utf8))
        #expect(older.addedBy == nil && older.createdAt == nil)
    }

    @Test func aRemoteInsertTakesTheNameAndTheServersCreationTime() throws {
        let item = ListItem(name: "Milk")
        let server = try #require(SupabaseTimestamp.parse("2026-10-14T09:30:15.654321+00:00"))
        let insertedAt = Date(timeIntervalSinceReferenceDate: 813_000_000.25)
        ItemAttribution.receive(remote(addedBy: "Sam", createdAt: "2026-10-14T09:30:15.654321+00:00"),
                                into: item, isNew: true, insertedAt: insertedAt)
        #expect(item.addedBy == "Sam")
        // The server's second, so every member reads the same "Added …".
        #expect(item.createdAt.timeIntervalSinceReferenceDate.rounded(.down) == server.timeIntervalSinceReferenceDate.rounded(.down))
        #expect(abs(item.createdAt.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1) - 0.25) < 0.000_01)
    }

    @Test func anUnparsableOrMissingCreationTimeKeepsTheLocalOne() {
        for stamp in [nil, "", "yesterday"] as [String?] {
            let local = Date(timeIntervalSince1970: 1_790_000_000)
            let item = ListItem(name: "Milk", createdAt: local)
            ItemAttribution.receive(remote(addedBy: nil, createdAt: stamp), into: item, isNew: true)
            #expect(item.createdAt == local)
            #expect(item.addedBy == nil)
        }
    }

    @Test func updatesOnlyFillAMissingNameAndNeverMoveTheCreationTime() {
        let local = Date(timeIntervalSince1970: 1_790_000_000)
        let item = ListItem(name: "Milk", createdAt: local)
        ItemAttribution.receive(remote(addedBy: "   ", createdAt: "2026-10-14T09:30:15Z"), into: item, isNew: false)
        #expect(item.addedBy == nil)
        ItemAttribution.receive(remote(addedBy: "Sam", createdAt: "2026-10-14T09:30:15Z"), into: item, isNew: false)
        #expect(item.addedBy == "Sam")
        ItemAttribution.receive(remote(addedBy: "Mallory", createdAt: "2026-10-14T09:30:15Z"), into: item, isNew: false)
        #expect(item.addedBy == "Sam")
        #expect(item.createdAt == local)
    }
}

// MARK: - CloudKit duplicate cleanup still agrees across devices

@MainActor
@Suite struct AttributionDedupTests {
    private let stamp = "2026-10-14T09:30:15.654321+00:00"

    /// One of the user's devices receiving the remote row at `insertedAt`.
    private func copy(_ id: UUID, insertedAt: TimeInterval) -> ListItem {
        let item = ListItem(id: id, name: "Milk")
        ItemAttribution.receive(remote(id, addedBy: "Sam", createdAt: stamp), into: item, isNew: true,
                                insertedAt: Date(timeIntervalSinceReferenceDate: insertedAt))
        return item
    }

    @Test func theServersExactTimeAloneWouldTieTwoDevicesCopies() throws {
        let server = try #require(SupabaseTimestamp.parse(stamp))
        let id = UUID()
        let a = ListItem(id: id, name: "Milk", createdAt: server), b = ListItem(id: id, name: "Milk", createdAt: server)
        // Neither precedes: each device could keep a different copy and delete the other.
        #expect(!SharedCopyDeduplicator.precedes(a, b) && !SharedCopyDeduplicator.precedes(b, a))
    }

    @Test func everyDeviceKeepsTheSameCopyOfARemoteInsert() throws {
        let id = UUID()
        // Device 1 inserted its copy 0.12 s past a second, device 2 0.48 s past
        // one; after CloudKit mirroring each store holds both, in either order.
        var survivors: [Date] = []
        for firstInserted in [0.12, 0.48] {
            let context = try memoryContext()
            let list = ClearList(id: UUID(), name: "Groceries")
            list.isSharedRemotely = true
            list.sharedAccountScope = "account-a"
            list.shareRole = "editor"
            context.insert(list)
            for fraction in [firstInserted, 0.6 - firstInserted] {
                let item = copy(id, insertedAt: 813_000_100 + fraction)
                context.insert(item)
                list.items.append(item)
            }
            try context.save()
            _ = SharedCopyDeduplicator.run(in: context, scope: "account-a", currentList: { _ in nil }, currentItem: { _ in nil })
            try context.save()
            let remaining = try context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id }))
            #expect(remaining.count == 1)
            survivors += remaining.map(\.createdAt)
        }
        #expect(survivors.count == 2 && survivors[0] == survivors[1])
        #expect(abs(survivors[0].timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1) - 0.12) < 0.000_01)
    }

    @Test func theAddersOwnCopyStillWinsOverARemoteCopy() throws {
        let server = try #require(SupabaseTimestamp.parse(stamp))
        let id = UUID()
        // Created locally, then stored by the server a moment later.
        let original = ListItem(id: id, name: "Milk", addedBy: "Sam", createdAt: server.addingTimeInterval(-1.5))
        let mirrored = copy(id, insertedAt: 813_000_100.9)
        #expect(SharedCopyDeduplicator.precedes(original, mirrored))
    }
}

// MARK: - Row subtitle

@MainActor
@Suite struct ItemRowAddedTextTests {
    @Test func sharedListsNameWhoAddedTheItem() {
        #expect(ItemAttribution.addedText(relative: "2 min ago", addedBy: "Xavier", isShared: true) == "Added 2 min ago by Xavier")
    }

    @Test func sharedItemsWithoutANameShowOnlyTheTime() {
        #expect(ItemAttribution.addedText(relative: "2 min ago", addedBy: nil, isShared: true) == "Added 2 min ago")
        #expect(ItemAttribution.addedText(relative: "2 min ago", addedBy: "  ", isShared: true) == "Added 2 min ago")
    }

    @Test func personalListsNeverShowAName() {
        #expect(ItemAttribution.addedText(relative: "2 min ago", addedBy: "Xavier", isShared: false) == "Added 2 min ago")
        #expect(ItemAttribution.addedText(relative: "2 min ago", addedBy: nil, isShared: false) == "Added 2 min ago")
    }
}

// MARK: - Display-name prompt gate

@Suite struct DisplayNamePromptGateTests {
    @Test func onlyASignedInUserWithoutANameIsAskedAndOnlyOnce() {
        #expect(DisplayNamePrompt.isNeeded(signedIn: true, displayName: nil, alreadyAsked: false))
        #expect(DisplayNamePrompt.isNeeded(signedIn: true, displayName: " \n", alreadyAsked: false))
        #expect(!DisplayNamePrompt.isNeeded(signedIn: true, displayName: "Xavier", alreadyAsked: false))
        #expect(!DisplayNamePrompt.isNeeded(signedIn: false, displayName: nil, alreadyAsked: false))
        #expect(!DisplayNamePrompt.isNeeded(signedIn: true, displayName: nil, alreadyAsked: true))
    }
}
