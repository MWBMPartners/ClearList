//
//  Round2SyncTests.swift
//  ClearlistTests
//
//  Round-2 collaboration fixes: timestamp conversions that used to trap,
//  stale shared-list metadata, paged pulls, token-refresh retry, invite and
//  household list identity, and display-name validation. No network.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

// MARK: - R2-J3-09: Date → whole seconds never traps

@MainActor
@Suite struct EpochSecondsCrashTests {
    @Test func nonFiniteAndHugeDatesConvertWithoutTrapping() {
        #expect(ServerBounds.epochSeconds(Date(timeIntervalSince1970: .nan)) == nil)
        #expect(ServerBounds.epochSeconds(Date(timeIntervalSince1970: .infinity)) == nil)
        #expect(ServerBounds.epochSeconds(Date(timeIntervalSince1970: -.infinity)) == nil)
        #expect(ServerBounds.epochSeconds(Date(timeIntervalSince1970: 1e300)) == ServerBounds.latestEpochSecond)
        #expect(ServerBounds.epochSeconds(Date(timeIntervalSince1970: -1e300)) == 0)
        #expect(ServerBounds.epochSeconds(.distantPast) == 0)
        #expect(ServerBounds.epochSeconds(.distantFuture) == Int(Date.distantFuture.timeIntervalSince1970))
        #expect(ServerBounds.epochSeconds(Date(timeIntervalSince1970: 1_790_000_000.9)) == 1_790_000_000)
        #expect(ServerBounds.date(epochSeconds: .max) == Date(timeIntervalSince1970: TimeInterval(ServerBounds.latestEpochSecond)))
        #expect(ServerBounds.date(epochSeconds: .min) == Date(timeIntervalSince1970: 0))
    }

    /// A companion's `requestedAt` lands in `checkedAt`; every shared save and
    /// personal backup builds SyncedItemFields from it.
    @Test func everySyncPathSurvivesAnAbsurdCheckedAt() throws {
        for date in [Date(timeIntervalSince1970: .nan), Date(timeIntervalSince1970: 1e300), .distantFuture, .distantPast,
                     Date(timeIntervalSinceReferenceDate: .infinity)] {
            let item = ListItem(name: "Milk")
            item.isChecked = true
            item.checkedAt = date
            let fields = SyncedItemFields(item)
            // Full-row upserts and field PATCHes encode as ordinary JSON.
            _ = try SupabaseManager.jsonBody(fields.fullBodyFields)
            var base = fields
            base.isChecked = false
            _ = try SupabaseManager.jsonBody(fields.changes(since: base))
            _ = try SupabaseManager.jsonBody(SupabaseRows.item(item, listID: UUID(), userID: nil))
            // Applying server state back to the model replaces an unrepresentable date.
            fields.apply(to: item)
            if let checkedAt = item.checkedAt { #expect(checkedAt.timeIntervalSince1970.isFinite) }
            #expect(SyncedItemFields(item) == fields)
        }
    }

    @Test func aRemoteCheckedAtOutsideTheRangeIsClamped() {
        let item = ListItem(name: "Milk")
        let remote = RemoteListItem(id: item.id.uuidString, listId: UUID().uuidString, name: "Milk", emoji: nil,
                                    quantity: 1, unit: "each", category: "dairy", sortOrder: 0, isChecked: true,
                                    checkedAt: "1900-01-01T00:00:00Z", checkedBy: "Sam", notes: nil, price: nil,
                                    recipeSource: nil, deletedAt: nil, updatedAt: "2026-10-06T12:00:00Z", lastModifiedBy: nil)
        #expect(SyncedItemFields(remote, fallback: item).checkedAt == 0)
    }
}

// MARK: - R2-J3-02: stale shared-list metadata never overwrites the server

@MainActor
@Suite struct StaleSharedMetadataTests {
    private let stale = SyncedListMetadata(name: "Weekly shop", emoji: "🛒", accentColorHex: "#007AFF", budget: nil)
    private let server = SyncedListMetadata(name: "Xmas shop", emoji: "🎄", accentColorHex: "#FF0000", budget: 150)

    /// The auditor's scenario (audit2/j3/main.swift): a revoked copy rejoined
    /// after forgetList dropped its baseline. Its autosave records the stale
    /// copy with no baseline; the first pull must take the server's values and
    /// leave nothing to PATCH.
    @Test func aStaleCopyRecordedWithoutBaselineLosesToTheServer() {
        var journal = ListMetadataJournal()
        let listID = UUID()
        journal.record(stale, listID: listID)
        let merged = journal.receive(server, local: stale, listID: listID)
        #expect(merged == server)
        #expect(journal.pending.isEmpty)
        #expect(server.merging(local: stale, baseline: nil) == server)
    }

    /// The fix proper: activation adopts the server's copy before the
    /// autosave, so the save that follows has nothing to send.
    @Test func adoptingTheServersCopyLeavesTheActivationSaveNothingToSend() throws {
        var journal = ListMetadataJournal()
        let list = ClearList(name: "Weekly shop", emoji: "🛒")
        server.apply(to: list)
        journal.adopt(SyncedListMetadata(list), listID: list.id)
        journal.record(SyncedListMetadata(list), listID: list.id)   // the autosave after activation
        #expect(journal.pending.isEmpty)

        list.name = "Christmas food"                                // a real edit afterwards
        journal.record(SyncedListMetadata(list), listID: list.id)
        let entry = try #require(journal.pending[list.id.uuidString])
        #expect(entry.fields.changes(since: entry.baseline).keys.sorted() == ["name"])
    }

    @Test func adoptionDiscardsAStaleUnsentEdit() {
        var journal = ListMetadataJournal()
        let listID = UUID()
        journal.record(stale, listID: listID)
        journal.adopt(server, listID: listID)
        #expect(journal.pending.isEmpty)
        #expect(journal.receive(server, local: server, listID: listID) == server)
        #expect(journal.pending.isEmpty)
    }

    /// A shared list without any baseline (iCloud delivery, lost journal): the
    /// seed makes the next pull take every field the user didn't edit.
    @Test func aSeededBaselineSendsOnlyRealEditsAndTakesTheServerForTheRest() throws {
        var journal = ListMetadataJournal()
        let list = ClearList(name: "Weekly shop", emoji: "🛒")
        let seeded = journal.seedMissingBaseline(SyncedListMetadata(list), listID: list.id)
        let reseeded = journal.seedMissingBaseline(server, listID: list.id)
        #expect(seeded)
        #expect(!reseeded)     // never replaces one
        list.emoji = "🥕"
        journal.record(SyncedListMetadata(list), listID: list.id)
        let sent = try #require(journal.pending[list.id.uuidString])
        #expect(sent.fields.changes(since: sent.baseline).keys.sorted() == ["emoji"])

        let merged = journal.receive(server, local: SyncedListMetadata(list), listID: list.id)
        #expect(merged.name == "Xmas shop")
        #expect(merged.accentColorHex == "#FF0000")
        #expect(merged.budget == 150)
        #expect(merged.emoji == "🥕")
        let next = try #require(journal.pending[list.id.uuidString])
        #expect(next.fields.changes(since: next.baseline).keys.sorted() == ["emoji"])
    }

    @Test func aSeedNeverOverridesAPendingEdit() {
        var journal = ListMetadataJournal()
        let listID = UUID()
        journal.record(stale, listID: listID)
        let seeded = journal.seedMissingBaseline(server, listID: listID)
        #expect(!seeded)
        #expect(journal.acknowledged.isEmpty)
    }
}

// MARK: - R2-J3-03: pulls page past PostgREST's row cap

@MainActor
@Suite struct PagedPullTests {
    private func row(_ n: Int, stamp: String) -> RemoteListItem {
        RemoteListItem(id: String(format: "00000000-0000-4000-8000-%012d", n), listId: "list", name: "Item \(n)", emoji: nil,
                       quantity: 1, unit: "each", category: "other", sortOrder: n, isChecked: false, checkedAt: nil,
                       checkedBy: nil, notes: nil, price: nil, recipeSource: nil, deletedAt: nil,
                       updatedAt: stamp, lastModifiedBy: nil)
    }

    /// A server holding `rows` sorted by (updated_at, id) that applies the
    /// keyset cursor and cuts every response at `cap` rows (max_rows).
    @MainActor private final class StubServer {
        let rows: [RemoteListItem]
        let cap: Int
        var requests: [SupabaseManager.ItemPageCursor?] = []
        init(rows: [RemoteListItem], cap: Int) {
            self.rows = rows.sorted { ($0.updatedAt, $0.id) < ($1.updatedAt, $1.id) }
            self.cap = cap
        }
        func page(after cursor: SupabaseManager.ItemPageCursor?, limit: Int) -> [RemoteListItem] {
            requests.append(cursor)
            let remaining = rows.filter { row in
                guard let cursor else { return true }
                return (row.updatedAt, row.id) > (cursor.updatedAt, cursor.id)
            }
            return Array(remaining.prefix(min(limit, cap)))
        }
    }

    @Test func everyRowArrivesOnceAcrossPagesEvenWhenTimestampsTie() async throws {
        // 1,203 rows; hundreds share one microsecond-precision timestamp across
        // the page boundaries. Unpaged, the old pull got only the first 1,000.
        var rows: [RemoteListItem] = []
        for n in 0..<1_203 {
            let stamp = n < 300 ? "2026-10-01T09:00:00.000001+00:00"
                : n < 900 ? "2026-10-02T09:00:00.123456+00:00"
                : String(format: "2026-10-03T09:%02d:00.000000+00:00", n % 60)
            rows.append(row(n, stamp: stamp))
        }
        let server = StubServer(rows: rows, cap: 1_000)
        let pulled = try await SupabaseManager.collectPages(pageSize: SupabaseManager.itemPageSize) { cursor in
            server.page(after: cursor, limit: SupabaseManager.itemPageSize)
        }
        #expect(pulled.count == 1_203)
        #expect(Set(pulled.map(\.id)).count == 1_203)
        #expect(pulled.map(\.id) == server.rows.map(\.id))
        #expect(server.requests.count == 3)
        #expect(SupabaseManager.itemPageSize < 1_000)
    }

    @Test func anExactMultipleEndsWithOneEmptyPage() async throws {
        let rows = (0..<1_000).map { row($0, stamp: "2026-10-01T09:00:00+00:00") }
        let server = StubServer(rows: rows, cap: 1_000)
        let pulled = try await SupabaseManager.collectPages(pageSize: 500) { server.page(after: $0, limit: 500) }
        #expect(pulled.count == 1_000)
        #expect(server.requests.count == 3)
    }

    @Test func aServerIgnoringTheCursorFailsInsteadOfLoopingOrApplyingAPartialPull() async {
        let rows = (0..<10).map { row($0, stamp: "2026-10-01T09:00:00+00:00") }
        var calls = 0
        await #expect(throws: SupabaseError.self) {
            _ = try await SupabaseManager.collectPages(pageSize: 5) { _ in
                calls += 1
                return Array(rows.prefix(5))
            }
        }
        #expect(calls == 2)
    }

    @Test func theKeysetFilterKeepsMicrosecondsAndIsQuerySafe() throws {
        let cursor = SupabaseManager.ItemPageCursor(updatedAt: "2026-10-06T12:00:00.123456+00:00",
                                                    id: "0E8D2C4A-0000-4000-8000-000000000001")
        let filter = try #require(SupabaseManager.keysetFilter(after: cursor))
        #expect(!filter.contains("+") && !filter.contains("\"") && !filter.contains("&") && !filter.contains(","))
        #expect(filter.removingPercentEncoding ==
                "(updated_at.gt.\"2026-10-06T12:00:00.123456+00:00\",and(updated_at.eq.\"2026-10-06T12:00:00.123456+00:00\",id.gt.0e8d2c4a-0000-4000-8000-000000000001))")
        #expect(URL(string: "https://example.test/rest/v1/list_items?or=\(filter)") != nil)
        #expect(SupabaseManager.queryValue("ab+c&limit=1") == "ab%2Bc%26limit%3D1")
    }
}

// MARK: - R2-J3-10: a lost refresh response is retried once with the same token

@MainActor
@Suite struct RefreshRetryTests {
    @Test func aLostResponseIsRetriedOnceImmediately() async throws {
        var calls = 0
        let value = try await SupabaseManager.retryingOnceOnNetworkLoss { () async throws -> Int in
            calls += 1
            if calls == 1 { throw URLError(.networkConnectionLost) }
            return 42
        }
        #expect(value == 42)
        #expect(calls == 2)
    }

    @Test func refusalsAndCancellationAreNotRetried() async {
        for error: Error in [SupabaseError.httpError(statusCode: 400, message: "Invalid Refresh Token"), URLError(.cancelled)] {
            var calls = 0
            await #expect(throws: (any Error).self) {
                _ = try await SupabaseManager.retryingOnceOnNetworkLoss { () async throws -> Int in
                    calls += 1
                    throw error
                }
            }
            #expect(calls == 1)
        }
    }

    @Test func aSecondNetworkFailureKeepsTheSessionForLater() async {
        var calls = 0
        await #expect(throws: URLError.self) {
            _ = try await SupabaseManager.retryingOnceOnNetworkLoss { () async throws -> Int in
                calls += 1
                throw URLError(.timedOut)
            }
        }
        #expect(calls == 2)
    }
}

// MARK: - R2-J3-12: display names the server would refuse

@MainActor
@Suite struct DisplayNameValidationTests {
    @Test func namesOutsideTheServersLimitGetAPlainExplanation() throws {
        #expect(try SupabaseManager.validatedDisplayName("  Sam  ") == "Sam")
        #expect(try SupabaseManager.validatedDisplayName(String(repeating: "a", count: 60)).count == 60)
        for bad in ["", "   \n", String(repeating: "a", count: 61), String(repeating: "👨‍👩‍👧", count: 13)] {
            #expect(throws: SupabaseError.self) { try SupabaseManager.validatedDisplayName(bad) }
        }
        do {
            _ = try SupabaseManager.validatedDisplayName(String(repeating: "x", count: 61))
        } catch {
            #expect(error.localizedDescription == "Your name must be 1 to 60 characters long.")
            #expect(!error.localizedDescription.contains("INVALID_NAME"))
        }
    }
}

// MARK: - R2-J3-07 / R2-J3-08: list identity in the sharing and household UI

@MainActor
@Suite struct CollaborationListIdentityTests {
    private func invite(_ id: String) -> ShareInvite {
        // Decoded like the server's row.
        let json = #"{"id":"\#(id)","list_id":"l","role":"editor","expires_at":"2026-10-13T12:00:00Z"}"#
        return try! JSONDecoder().decode(ShareInvite.self, from: Data(json.utf8))
    }

    @Test func aCreatedInviteAlreadyFetchedIsNotListedTwice() {
        let loaded = [invite("b"), invite("a")]
        #expect(ShareInviteList.inserting(invite("a"), into: loaded).map(\.id) == ["b", "a"])
        #expect(ShareInviteList.inserting(invite("c"), into: loaded).map(\.id) == ["c", "b", "a"])
        #expect(ShareInviteList.unique([invite("a"), invite("b"), invite("a")]).map(\.id) == ["a", "b"])
    }

    @Test func deletingAMemberRemovedElsewhereIsANoOp() throws {
        let container = try ModelContainer(for: HouseholdMember.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let you = HouseholdMember(name: "You", isCurrentUser: true)
        let alex = HouseholdMember(name: "Alex")
        let sam = HouseholdMember(name: "Sam")
        for member in [you, alex, sam] { context.insert(member) }
        try context.save()

        let pendingAlex = PendingMemberDeletion(id: alex.id, name: alex.name)
        context.delete(alex)                 // iCloud removed Alex while the dialog was open
        try context.save()
        PendingMemberDeletion.delete(pendingAlex, in: context)
        PendingMemberDeletion.delete(PendingMemberDeletion(id: sam.id, name: "Sam"), in: context)
        PendingMemberDeletion.delete(PendingMemberDeletion(id: you.id, name: "You"), in: context)
        try context.save()
        let remaining = try context.fetch(FetchDescriptor<HouseholdMember>()).map(\.name)
        #expect(remaining == ["You"])
    }
}

// MARK: - IOS-T15 / IOS-T16: role changes, a rejoined copy, and the queues read at launch (a real engine:
// `TreeDevice`, TripTreeEngineTests.swift)

private let listOwner = "00000000-0000-0000-0000-0000000000a1"
private func lowered(_ id: UUID) -> String { id.uuidString.lowercased() }

@MainActor
@Suite(.serialized) final class SharedRoleChangeTests {
    private let device: TreeDevice
    private nonisolated let scope: String

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    /// A copy revoked earlier whose membership was granted again: the pass that finds the membership makes it a live
    /// copy (un-archived, the membership's role, the row's owner) with the server's metadata as its baseline and its
    /// items' local copies as theirs, before any pull. So nothing of the stale copy is sent, and its first edit sends
    /// only itself even while its items can't be pulled.
    @Test func rejoinedCopyIsUnarchivedAndBaselined() async throws {
        let list = device.sharedList("Weekly shop", role: "revoked", owner: listOwner)
        list.isArchived = true
        let milk = ListItem(name: "Milk")
        device.context.insert(milk)
        milk.list = list
        let key = lowered(list.id)
        device.server.put(list.id, name: "Xmas shop", parent: nil, root: nil, owner: listOwner, layout: nil)
        device.server.putItem(milk.id, name: "Oat milk", in: list.id)
        let me = device.membership("m-me", user: scope, role: "editor", of: list.id)
        device.server.myShares = [me]
        device.server.members[key] = [me, device.membership("m-owner", user: listOwner, role: "owner", of: list.id)]
        device.server.answersItemPatches()
        device.server.failsItemPulls = true
        try await device.start()

        device.engine.handleScenePhaseActive()
        await device.engine.settle()
        try device.context.save()                        // the autosave after the activation
        await device.engine.settle()
        #expect(!list.isArchived && list.archiveReason == nil && list.shareRole == "editor" && list.shareOwnerId == listOwner)
        #expect(list.name == "Xmas shop" && device.engine.hasServerBaseline(list.id))
        #expect(device.server.writes.isEmpty)

        milk.quantity = 3
        try device.context.save()
        await device.engine.settle()
        #expect(device.server.itemPatches.map { Set($0.keys) } == [["quantity"]])
        #expect(device.server.count("POST /rest/v1/list_items") == 0)
        #expect(device.server.items[key]?.first?["name"] as? String == "Oat milk")
    }

    /// The owner made this editor a viewer: its unsent item edit and rename are dropped, not retried, and the next
    /// full pull puts the server's copy back. Made an editor again, the copy mirrors the server, so its first edit
    /// sends only itself.
    @Test func demotionDropsUnsentEdits() async throws {
        let list = device.sharedList("Weekly shop", role: "editor", owner: listOwner)
        let key = lowered(list.id)
        let milkID = UUID()
        device.server.put(list.id, name: "Weekly shop", parent: nil, root: nil, owner: listOwner, layout: nil)
        device.server.putItem(milkID, name: "Milk", in: list.id, by: listOwner)
        let owner = device.membership("m-owner", user: listOwner, role: "owner", of: list.id)
        device.server.members[key] = [device.membership("m-me", user: scope, role: "editor", of: list.id), owner]
        device.server.answersItemPatches()
        try await device.start()
        await device.engine.reconcileUnit(list.id)
        await device.engine.settle()
        let milk = try #require(list.items.first { $0.id == milkID })

        device.server.offline = true
        milk.name = "Oat milk"
        list.name = "Shopping"
        try device.context.save()
        await device.engine.settle()
        #expect(device.engine.hasUnsentItems(in: list.id))

        device.server.offline = false
        device.server.members[key] = [device.membership("m-me", user: scope, role: "viewer", of: list.id), owner]
        device.server.clearLog()
        try await device.engine.refreshMembers(listID: list.id)
        #expect(list.shareRole == "viewer" && !device.engine.hasUnsentItems(in: list.id))

        device.engine.handleScenePhaseActive()
        await device.engine.settle()
        try device.context.save()
        await device.engine.settle()
        #expect(device.server.writes.isEmpty)
        #expect(milk.name == "Milk" && list.name == "Weekly shop")

        device.server.members[key] = [device.membership("m-me", user: scope, role: "editor", of: list.id), owner]
        try await device.engine.refreshMembers(listID: list.id)
        #expect(list.shareRole == "editor")
        device.server.clearLog()
        milk.quantity = 2
        try device.context.save()
        await device.engine.settle()
        #expect(device.server.itemPatches.map { Set($0.keys) } == [["quantity"]])
        #expect(device.server.writes.count == 1)
    }
}

@MainActor
@Suite(.serialized) final class SharedQueueLoadingTests {
    private let device: TreeDevice
    private nonisolated let scope: String

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    /// An upsert queued in the old id-only format (no journal entry) for an item edited offline. At launch the item
    /// gets no assumed baseline; the first pass's full pull keeps the local edit (there's no ancestor to merge
    /// against), and the queue then sends it as a field PATCH against the pulled row.
    @Test func legacyIDOnlyUpsertKeepsLocalEdit() async throws {
        let list = device.sharedList("Groceries", role: "editor", owner: listOwner)
        let milk = ListItem(name: "Oat milk")
        device.context.insert(milk)
        milk.list = list
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: listOwner, layout: nil)
        device.server.putItem(milk.id, name: "Milk", in: list.id, by: listOwner)
        device.server.answersItemPatches()
        UserDefaults.standard.set([milk.id.uuidString], forKey: "clearlist.coopQueue.\(scope).upserts")

        try device.context.save()
        device.engine.configure(context: device.context)  // online: the first pass pulls before the queue is sent
        await device.engine.settle()

        #expect(milk.name == "Oat milk")
        #expect(device.server.itemPatches.map { $0 as NSDictionary } == [["name": "Oat milk"]])
        #expect(device.server.items[lowered(list.id)]?.first?["name"] as? String == "Oat milk")
        #expect(device.server.count("POST /rest/v1/list_items") == 0 && !device.engine.hasUnsentItems(in: list.id))
    }

    /// This account's queues that don't decode are dropped (and written back empty). Another account's queues, and
    /// the unscoped ones from before accounts, are never read: their delete, edit and rename of this list's rows are
    /// neither applied here nor sent with this account's token, and the other account's stay for it.
    @Test func corruptOrForeignQueuesIgnored() async throws {
        let list = device.sharedList("Groceries", role: "editor", owner: listOwner)
        let apples = ListItem(name: "Apples"), bread = ListItem(name: "Bread")
        for item in [apples, bread] {
            device.context.insert(item)
            item.list = list
        }
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: listOwner, layout: nil)
        device.server.putItem(apples.id, name: "Apples", in: list.id, by: listOwner)
        device.server.putItem(bread.id, name: "Bread", in: list.id, by: listOwner)
        device.server.answersItemPatches()

        let defaults = UserDefaults.standard
        for name in ["deletes", "itemJournal", "listMetadata", "listDeletes"] {
            defaults.set(Data("{not json".utf8), forKey: "clearlist.coopQueue.\(scope).\(name)")
        }
        defaults.set("not a list", forKey: "clearlist.coopQueue.\(scope).upserts")

        let foreign = UUID().uuidString.lowercased()
        let legacyKeys = ["deletes", "upserts", "itemJournal", "listMetadata"].map { "clearlist.coopQueue.\($0)" }
        let saved = legacyKeys.map { defaults.object(forKey: $0) }
        defer {
            for (key, value) in zip(legacyKeys, saved) {
                if let value { defaults.set(value, forKey: key) } else { defaults.removeObject(forKey: key) }
            }
            TreeDevice.removeDefaults(scope: foreign)
        }
        var journal = OfflineItemJournal()
        var edited = SyncedItemFields(bread)
        edited.name = "Hijacked"
        journal.record(itemID: bread.id, listID: list.id, fields: edited, baseline: SyncedItemFields(bread))
        var metadata = ListMetadataJournal()
        var renamed = SyncedListMetadata(list)
        renamed.name = "Hijacked list"
        metadata.record(renamed, listID: list.id)
        let deletes = try JSONSerialization.data(withJSONObject: [["itemID": apples.id.uuidString, "listID": list.id.uuidString]])
        for prefix in ["clearlist.coopQueue.\(foreign).", "clearlist.coopQueue."] {
            defaults.set(deletes, forKey: prefix + "deletes")
            defaults.set([bread.id.uuidString], forKey: prefix + "upserts")
            defaults.set(try JSONEncoder().encode(journal), forKey: prefix + "itemJournal")
            defaults.set(try JSONEncoder().encode(metadata), forKey: prefix + "listMetadata")
        }

        try device.context.save()
        device.engine.configure(context: device.context)
        await device.engine.settle()

        #expect(device.server.writes.isEmpty)
        #expect(!apples.isDeleted && apples.name == "Apples" && bread.name == "Bread" && list.name == "Groceries")
        #expect(list.items.count == 2 && !device.engine.hasUnsentItems(in: list.id))
        let own = try #require(defaults.data(forKey: "clearlist.coopQueue.\(scope).deletes"))
        #expect((try JSONSerialization.jsonObject(with: own) as? [Any])?.isEmpty == true)
        #expect(defaults.stringArray(forKey: "clearlist.coopQueue.\(scope).upserts") == [])
        #expect(defaults.data(forKey: "clearlist.coopQueue.\(foreign).deletes") == deletes)
    }
}
