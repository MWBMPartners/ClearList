//
//  Cycle1SyncEngineTests.swift
//  ClearlistTests
//
//  Shared-list sync hardening: untrusted remote numbers, request-body
//  encoding, channel reference counting, coalesced reconcile passes, and the
//  SwiftData behaviour the delete pass relies on. No network or singletons.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

@MainActor
@Suite struct ServerBoundsClampTests {
    private func remoteItem(quantity: Double, price: Double?) -> RemoteListItem {
        RemoteListItem(id: UUID().uuidString, listId: UUID().uuidString, name: "Milk", emoji: "🥛",
                       quantity: quantity, unit: "each", category: "dairy", sortOrder: 3,
                       isChecked: false, checkedAt: nil, checkedBy: nil, notes: nil, price: price,
                       recipeSource: nil, deletedAt: nil, updatedAt: "2026-09-27T10:00:00Z", lastModifiedBy: nil)
    }

    private func remoteList(budget: Double?) -> RemoteList {
        RemoteList(id: UUID().uuidString, userId: UUID().uuidString, name: "Groceries", emoji: "🛒",
                   listType: "grocery", accentColorHex: "#34C759", budget: budget,
                   deletedAt: nil, updatedAt: "2026-09-27T10:00:00Z", lastModifiedBy: nil)
    }

    @Test func nonFiniteOrOutOfRangeQuantitiesAreClampedBeforeReachingTheItem() {
        let item = ListItem(name: "Milk", quantity: 2, category: .dairy, sortOrder: 0)
        let cases: [(Double, Double)] = [(.nan, 1), (.infinity, 1), (-.infinity, 1),
                                         (-3, 0), (250_000, 100_000), (2.5, 2.5), (0, 0)]
        for (incoming, expected) in cases {
            let fields = SyncedItemFields(remoteItem(quantity: incoming, price: nil), fallback: item)
            #expect(fields.quantity == expected, "remote quantity \(incoming)")
            fields.apply(to: item)
            #expect(item.quantity == expected)
        }
    }

    @Test func pricesMustBeFiniteAndNonNegative() {
        let item = ListItem(name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        item.estimatedPrice = 1.2
        #expect(SyncedItemFields(remoteItem(quantity: 1, price: .nan), fallback: item).price == nil)
        #expect(SyncedItemFields(remoteItem(quantity: 1, price: .infinity), fallback: item).price == nil)
        #expect(SyncedItemFields(remoteItem(quantity: 1, price: -4), fallback: item).price == 0)
        #expect(SyncedItemFields(remoteItem(quantity: 1, price: 3.49), fallback: item).price == 3.49)
        #expect(SyncedItemFields(remoteItem(quantity: 1, price: nil), fallback: item).price == nil)
    }

    @Test func decodedRowsOutsideTheAppsRangeAreClamped() throws {
        let json = """
        {"id":"\(UUID().uuidString)","list_id":"\(UUID().uuidString)","name":"Eggs","emoji":null,
         "quantity":999999.99,"unit":"each","category":"dairy","sort_order":0,"is_checked":false,
         "price":-2.5,"updated_at":"2026-09-27T10:00:00.123456+00:00"}
        """
        let remote = try JSONDecoder().decode(RemoteListItem.self, from: Data(json.utf8))
        let fields = SyncedItemFields(remote, fallback: ListItem(name: "Eggs"))
        #expect(fields.quantity == 100_000)
        #expect(fields.price == 0)
    }

    @Test func remoteBudgetIsClampedWhenMergedIntoTheList() {
        #expect(SyncedListMetadata(remoteList(budget: .infinity)).budget == nil)
        #expect(SyncedListMetadata(remoteList(budget: .nan)).budget == nil)
        #expect(SyncedListMetadata(remoteList(budget: -20)).budget == 0)
        #expect(SyncedListMetadata(remoteList(budget: 80)).budget == 80)

        let list = ClearList(name: "Groceries")
        list.budget = 50
        var journal = ListMetadataJournal()
        let merged = journal.receive(SyncedListMetadata(remoteList(budget: .infinity)),
                                     local: SyncedListMetadata(list), listID: list.id)
        merged.apply(to: list)
        #expect(list.budget == nil)
        #expect(journal.pending.isEmpty)
    }
}

@MainActor
@Suite struct RequestBodyEncodingTests {
    @Test func nonFiniteNumbersFailAsAnEncodingErrorInsteadOfRaising() {
        #expect(throws: SupabaseError.self) { try SupabaseManager.jsonBody(["quantity": Double.nan]) }
        #expect(throws: SupabaseError.self) { try SupabaseManager.jsonBody([["price": Double.infinity]]) }
        #expect(throws: SupabaseError.self) { try SupabaseManager.jsonBody(["nested": ["budget": -Double.infinity]]) }
    }

    @Test func validBodiesRoundTrip() throws {
        let data = try SupabaseManager.jsonBody(["quantity": 2.5, "notes": NSNull(), "is_checked": true])
        let decoded = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(decoded["quantity"] as? Double == 2.5)
        #expect(decoded["notes"] is NSNull)
        #expect(decoded["is_checked"] as? Bool == true)
    }
}

@MainActor
@Suite struct ListSubscriberCountsTests {
    @Test func channelClosesOnlyWhenTheLastPresenterLeaves() {
        var counts = ListSubscriberCounts()
        let listID = UUID()
        var closes: [Bool] = []
        counts.add(listID)                      // list screen
        counts.add(listID)                      // shopping mode presented over it
        closes.append(counts.remove(listID))    // list screen disappears under the cover
        closes.append(counts.remove(listID))    // shopping mode dismissed: last presenter
        counts.add(listID)                      // list screen reappears
        closes.append(counts.remove(listID))
        #expect(closes == [false, true, true])
    }

    @Test func releasingAChannelNoPresenterCountedClosesIt() {
        // share/join open a channel without a presenter; the screen that
        // then goes away must still close it, as before reference counting.
        var counts = ListSubscriberCounts()
        let closes = counts.remove(UUID())
        #expect(closes)
    }

    @Test func forgettingAListDropsOnlyThatListsPresenters() {
        var counts = ListSubscriberCounts()
        let forgotten = UUID(), other = UUID()
        counts.add(forgotten); counts.add(forgotten)
        counts.add(other); counts.add(other)
        counts.forget(forgotten)
        let closes = [counts.remove(forgotten), counts.remove(other), counts.remove(other)]
        #expect(closes == [true, false, true])
    }
}

@MainActor
@Suite struct CoalescingRunnerTests {
    /// Starts `run` in a task and returns once that call has registered
    /// (both sides are main-actor, so registration is synchronous).
    private func startRun(_ runner: CoalescingRunner, _ pass: @escaping @MainActor () async -> Void) async throws -> Task<Void, Never> {
        var task: Task<Void, Never>?
        await withCheckedContinuation { (started: CheckedContinuation<Void, Never>) in
            task = Task { @MainActor in
                started.resume()
                await runner.run(pass)
            }
        }
        return try #require(task)
    }

    @Test func overlappingTriggersShareOnePassPlusOneTrailingPass() async throws {
        let runner = CoalescingRunner()
        let gate = SuspendedPass()
        var passes = 0
        let pass: @MainActor () async -> Void = {
            passes += 1
            if passes == 1 { await gate.suspend() }
        }
        let first = try await startRun(runner, pass)
        await gate.waitUntilSuspended()
        let second = try await startRun(runner, pass)
        let third = try await startRun(runner, pass)
        #expect(passes == 1)

        gate.resume()
        await first.value
        await second.value
        await third.value
        #expect(passes == 2)

        await runner.run(pass)
        #expect(passes == 3)
    }

    @Test func cancelDetachesTheInFlightPassWithoutBlockingTheNextOne() async throws {
        let runner = CoalescingRunner()
        let gate = SuspendedPass()
        var passes = 0
        let stale = try await startRun(runner) {
            passes += 1
            await gate.suspend()
        }
        await gate.waitUntilSuspended()
        let joined = try await startRun(runner) { passes += 1 }

        runner.cancel()
        await runner.run { passes += 1 }
        #expect(passes == 2)

        gate.resume()
        await stale.value
        await joined.value
        #expect(passes == 2)
    }
}

/// The didSave delete pass skips items whose parent list is no longer
/// fetchable. These pin down the SwiftData behaviour that relies on.
@MainActor
@Suite struct SharedListDeletePassTests {
    private func context() throws -> ModelContext {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        context.autosaveEnabled = false
        return context
    }

    private func sharedList(in context: ModelContext) throws -> (ClearList, [ListItem]) {
        let list = ClearList(name: "Shared groceries")
        list.isSharedRemotely = true
        context.insert(list)
        let items = [ListItem(name: "Milk"), ListItem(name: "Eggs")]
        for item in items {
            list.addItem(item)
            context.insert(item)
        }
        try context.save()
        return (list, items)
    }

    private func listIsFetchable(_ id: UUID, in context: ModelContext) -> Bool {
        let matches = (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id }))) ?? []
        return matches.contains { !$0.isDeleted }
    }

    @Test func deletingTheWholeListDeliversItsItemsWithTheListAlreadyGone() throws {
        let context = try context()
        let (list, items) = try sharedList(in: context)
        let listID = list.id
        let itemIdentifiers = Set(items.map(\.persistentModelID))
        var deletedItems: Set<PersistentIdentifier> = []
        var parentFetchable: Bool?
        let observer = SharedListSaveObserver(context: context) { changes in
            deletedItems = Set(changes.deletedIdentifiers).intersection(itemIdentifiers)
            parentFetchable = self.listIsFetchable(listID, in: context)
        }
        defer { observer.stop() }

        context.delete(list)
        try context.save()
        #expect(deletedItems == itemIdentifiers)
        #expect(parentFetchable == false)
    }

    @Test func deletingOneItemLeavesItsListFetchableSoTheTombstoneIsSent() throws {
        let context = try context()
        let (list, items) = try sharedList(in: context)
        let listID = list.id
        var deleted: [PersistentIdentifier] = []
        var parentFetchable: Bool?
        let observer = SharedListSaveObserver(context: context) { changes in
            deleted = changes.deletedIdentifiers
            parentFetchable = self.listIsFetchable(listID, in: context)
        }
        defer { observer.stop() }

        let removed = items[0]
        let removedID = removed.persistentModelID
        list.removeItem(removed)
        context.delete(removed)
        try context.save()
        #expect(deleted == [removedID])
        #expect(parentFetchable == true)
    }
}

@MainActor
@Suite struct SharedCopyDeduplicatorTests {
    private let scope = "account-a"

    private func context() throws -> ModelContext {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        context.autosaveEnabled = false
        return context
    }

    private func sharedList(_ id: UUID, createdAt: TimeInterval, in context: ModelContext,
                            scope: String? = nil, items: [ListItem] = []) -> ClearList {
        let list = ClearList(id: id, name: "Groceries", createdAt: Date(timeIntervalSince1970: createdAt))
        list.isSharedRemotely = true
        list.sharedAccountScope = scope ?? self.scope
        list.shareRole = "editor"
        context.insert(list)
        for item in items {
            list.items.append(item)
            context.insert(item)
        }
        return list
    }

    private func item(_ id: UUID, _ name: String = "Milk", createdAt: TimeInterval) -> ListItem {
        ListItem(id: id, name: name, createdAt: Date(timeIntervalSince1970: createdAt))
    }

    private func lists(_ id: UUID, in context: ModelContext) throws -> [ClearList] {
        try context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id }))
    }

    private func items(_ id: UUID, in context: ModelContext) throws -> [ListItem] {
        try context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id }))
    }

    @Test func duplicateListsMergeIntoTheEarliestWithItemsReparentedAndDeduped() throws {
        let context = try context()
        let listID = UUID(), milkID = UUID(), eggsID = UUID()
        // The later copy is inserted first: store order must not decide.
        let later = sharedList(listID, createdAt: 2_000, in: context,
                               items: [item(milkID, createdAt: 2_000), item(eggsID, "Eggs", createdAt: 2_000)])
        later.isPinned = true
        let earlier = sharedList(listID, createdAt: 1_000, in: context, items: [item(milkID, createdAt: 1_000)])
        try context.save()

        let outcome = SharedCopyDeduplicator.run(in: context, scope: scope, currentList: { _ in nil }, currentItem: { _ in nil })
        try context.save()

        let remaining = try lists(listID, in: context)
        #expect(remaining.count == 1)
        #expect(remaining.first === earlier)
        #expect(Set(earlier.items.map(\.id)) == [milkID, eggsID])
        #expect(earlier.items.count == 2)
        #expect(try items(milkID, in: context).map(\.createdAt) == [Date(timeIntervalSince1970: 1_000)])
        #expect(try items(eggsID, in: context).first?.list === earlier)
        #expect(earlier.isPinned)
        #expect(outcome.touchedListIDs == [listID])
    }

    @Test func removedDuplicatesAreNeverTombstoneCandidates() throws {
        let context = try context()
        let listID = UUID(), milkID = UUID()
        let survivorItem = item(milkID, createdAt: 1_000)
        _ = sharedList(listID, createdAt: 1_000, in: context, items: [survivorItem, item(milkID, createdAt: 3_000)])
        _ = sharedList(listID, createdAt: 2_000, in: context, items: [item(milkID, createdAt: 2_000)])
        try context.save()

        // The engine's identifier index covers every shared item row.
        var index: [PersistentIdentifier: UUID] = [:]
        for row in try items(milkID, in: context) { index[row.persistentModelID] = row.id }
        var deletedInSave: [PersistentIdentifier] = []
        let observer = SharedListSaveObserver(context: context) { deletedInSave += $0.deletedIdentifiers }
        defer { observer.stop() }

        let outcome = SharedCopyDeduplicator.run(in: context, scope: scope, currentList: { _ in nil }, currentItem: { _ in nil })
        for id in outcome.deleted { index.removeValue(forKey: id) }
        try context.save()

        // One duplicate list and two duplicate item rows; no cascaded extras.
        #expect(outcome.deleted.count == 3)
        #expect(Set(deletedInSave) == Set(outcome.deleted))
        #expect(deletedInSave.allSatisfy { index[$0] == nil })
        #expect(index.keys.map { $0 } == [survivorItem.persistentModelID])
        #expect(try items(milkID, in: context).count == 1)
    }

    @Test func survivorTakesTheStateTheEngineWasMaintaining() throws {
        let context = try context()
        let listID = UUID(), milkID = UUID()
        let survivorItem = item(milkID, createdAt: 1_000)
        let maintained = item(milkID, createdAt: 2_000)
        maintained.quantity = 4
        maintained.isChecked = true
        maintained.checkedBy = "Sam"
        let survivorList = sharedList(listID, createdAt: 1_000, in: context, items: [survivorItem])
        let maintainedList = sharedList(listID, createdAt: 2_000, in: context, items: [maintained])
        maintainedList.name = "Weekly shop"
        maintainedList.shareRole = "revoked"
        maintainedList.isArchived = true
        try context.save()

        _ = SharedCopyDeduplicator.run(in: context, scope: scope,
                                       currentList: { _ in maintainedList }, currentItem: { _ in maintained })
        try context.save()

        #expect(try lists(listID, in: context).count == 1)
        #expect(survivorList.name == "Weekly shop")
        #expect(survivorList.shareRole == "revoked")
        #expect(survivorList.isArchived)
        #expect(try items(milkID, in: context).count == 1)
        #expect(survivorItem.quantity == 4)
        #expect(survivorItem.isChecked)
        #expect(survivorItem.checkedBy == "Sam")
    }

    @Test func personalListsAndOtherAccountsCopiesAreLeftAlone() throws {
        let context = try context()
        let personalID = UUID(), sharedID = UUID()
        for createdAt in [1_000.0, 2_000.0] {
            context.insert(ClearList(id: personalID, name: "Personal", createdAt: Date(timeIntervalSince1970: createdAt)))
        }
        _ = sharedList(sharedID, createdAt: 1_000, in: context)
        _ = sharedList(sharedID, createdAt: 2_000, in: context, scope: "account-b")
        try context.save()

        let outcome = SharedCopyDeduplicator.run(in: context, scope: scope, currentList: { _ in nil }, currentItem: { _ in nil })
        try context.save()

        #expect(outcome.deleted.isEmpty)
        #expect(try lists(personalID, in: context).count == 2)
        #expect(try lists(sharedID, in: context).count == 2)
    }

    @Test func survivorOrderIgnoresSubMillisecondDifferencesAndBreaksTiesByContent() {
        let t = 1_700_000_000.0
        let first = ListItem(name: "Apples", sortOrder: 5, createdAt: Date(timeIntervalSince1970: t + 0.0001))
        let second = ListItem(name: "Bananas", sortOrder: 0, createdAt: Date(timeIntervalSince1970: t))
        // Same millisecond: the name decides, identically on every device.
        #expect(SharedCopyDeduplicator.precedes(first, second))
        #expect(!SharedCopyDeduplicator.precedes(second, first))
        let older = ListItem(name: "Zucchini", createdAt: Date(timeIntervalSince1970: t - 1))
        #expect(SharedCopyDeduplicator.precedes(older, first))
    }
}

@MainActor
@Suite struct SharedPullCursorTests {
    @Test func aForcedListPullsInFullUntilTheWindowEndsWithoutLosingItsCursor() throws {
        let suiteName = "cycle1.cursor.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let cursor = SharedPullCursor(defaults: defaults, scope: "account-a")
        let forced = UUID(), other = UUID()
        let stamp = Date(timeIntervalSince1970: 1_000)
        let now = Date(timeIntervalSince1970: 5_000)
        cursor.advance(forced, to: stamp)
        cursor.advance(other, to: stamp)
        // Same key as before, so existing installs keep their delta position.
        #expect(defaults.object(forKey: "clearlist.sharedSync.account-a.\(forced.uuidString)") as? Date == stamp)

        cursor.forceFullPull(forced, until: now.addingTimeInterval(3600))
        #expect(cursor.pullStart(for: forced, now: now) == nil)
        #expect(cursor.pullStart(for: forced, now: now.addingTimeInterval(3599)) == nil)
        #expect(cursor.pullStart(for: other, now: now) == stamp)
        #expect(cursor.lastSync(for: forced) == stamp)

        #expect(cursor.pullStart(for: forced, now: now.addingTimeInterval(3601)) == stamp)
        #expect(cursor.pullStart(for: forced, now: now) == stamp)   // expired window was cleared

        cursor.forceFullPull(forced, until: now.addingTimeInterval(3600))
        cursor.forget(forced)
        #expect(cursor.pullStart(for: forced, now: now) == nil)
        #expect(cursor.lastSync(for: forced) == nil)
        cursor.advance(forced, to: stamp)
        #expect(cursor.pullStart(for: forced, now: now) == stamp)   // forget also ended the window
    }
}

@MainActor
@Suite struct JournalNumberSanitisingTests {
    @Test func nonFiniteLocalValuesCannotStopTheJournalPersisting() throws {
        let item = ListItem(name: "Milk")
        item.quantity = .nan
        item.estimatedPrice = .infinity
        let fields = SyncedItemFields(item)
        #expect(fields.quantity == 1)
        #expect(fields.price == nil)
        #expect(fields == SyncedItemFields(item))   // NaN no longer makes every comparison an "edit"

        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: UUID(), fields: fields, baseline: nil)
        let restored = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(journal))
        #expect(restored.entries[item.id.uuidString]?.fields.quantity == 1)

        let list = ClearList(name: "Groceries")
        list.budget = -.infinity
        var metadata = ListMetadataJournal()
        metadata.record(SyncedListMetadata(list), listID: list.id)
        let restoredMetadata = try JSONDecoder().decode(ListMetadataJournal.self, from: JSONEncoder().encode(metadata))
        #expect(restoredMetadata.pending[list.id.uuidString]?.fields.budget == nil)
    }
}

// MARK: - IOS-T14: the engine collapses CloudKit duplicates of a shared list

/// `removeCloudKitDuplicates` in a reconcile pass, on a real engine (`TreeDevice`, TripTreeEngineTests.swift).
@MainActor
@Suite(.serialized) final class SharedCopyCollapseEngineTests {
    private let device: TreeDevice
    private nonisolated let scope: String

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    private func copy(_ id: UUID, createdAt: TimeInterval, items: [(UUID, String)]) -> ClearList {
        let list = ClearList(id: id, name: "Groceries", emoji: "🧭", accentColorHex: "#2DD4BF",
                             createdAt: Date(timeIntervalSince1970: createdAt))
        list.backupAccountScope = scope
        list.isSharedRemotely = true
        list.sharedAccountScope = scope
        list.shareRole = "editor"
        list.shareOwnerId = "00000000-0000-0000-0000-0000000000a1"
        device.context.insert(list)
        for (itemID, name) in items {
            let item = ListItem(id: itemID, name: name, createdAt: Date(timeIntervalSince1970: createdAt))
            device.context.insert(item)
            item.list = list
        }
        return list
    }

    /// The items' offline queues as stored: deletes waiting to be sent, and the journal's deletions.
    private func queuedDeletes() throws -> Int {
        let defaults = UserDefaults.standard
        let deletes = defaults.data(forKey: "clearlist.coopQueue.\(scope).deletes")
            .flatMap { try? JSONSerialization.jsonObject(with: $0) as? [Any] } ?? []
        let journal = try defaults.data(forKey: "clearlist.coopQueue.\(scope).itemJournal")
            .map { try JSONDecoder().decode(OfflineItemJournal.self, from: $0) }
        return deletes.count + (journal?.deletions.count ?? 0)
    }

    /// Two devices each kept a copy of a shared list and iCloud brought both here. The pass keeps the earliest, with
    /// every item once; the removed copy's rows are never tombstoned (the survivor keeps their ids); and the list
    /// pulls in full for an hour, so a row a two-device dedupe lost comes back. Its delta position is kept.
    @Test func duplicatesCollapseAndForceFullPullForAnHour() async throws {
        let listID = UUID(), milkID = UUID(), eggsID = UUID()
        let owner = "00000000-0000-0000-0000-0000000000a1"
        let survivor = copy(listID, createdAt: 1_000, items: [(milkID, "Milk")])
        _ = copy(listID, createdAt: 2_000, items: [(milkID, "Milk"), (eggsID, "Eggs")])
        let other = copy(UUID(), createdAt: 1_500, items: [])
        let cursor = SharedPullCursor(defaults: .standard, scope: scope)
        let stamp = Date(timeIntervalSince1970: 1_790_000_000)
        cursor.advance(listID, to: stamp)
        cursor.advance(other.id, to: stamp)
        for id in [listID, other.id] {
            device.server.put(id, name: "Groceries", parent: nil, root: nil, owner: owner, layout: nil)
        }
        device.server.putItem(milkID, name: "Milk", in: listID)
        device.server.putItem(eggsID, name: "Eggs", in: listID)
        // The items were synced before (their baselines are stored), so only the collapse can force a full pull.
        var journal = OfflineItemJournal()
        for (id, name) in [(milkID, "Milk"), (eggsID, "Eggs")] {
            journal.remember(SyncedItemFields(ListItem(id: id, name: name)), itemID: id, listID: listID)
        }
        UserDefaults.standard.set(try JSONEncoder().encode(journal), forKey: "clearlist.coopQueue.\(scope).itemJournal")

        try device.context.save()
        device.server.offline = true                    // the pass needs no server
        device.engine.configure(context: device.context)
        await device.engine.settle()
        let collapsedAt = Date()

        let copies = try device.context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.id == listID }))
        #expect(copies.count == 1 && copies.first === survivor)
        #expect(Set(survivor.items.map(\.id)) == [milkID, eggsID] && survivor.items.count == 2)
        #expect(device.server.count("PATCH /rest/v1/list_items") == 0)
        #expect(try queuedDeletes() == 0)
        let until = try #require(UserDefaults.standard.object(forKey: "clearlist.sharedSync.\(scope).\(listID.uuidString).fullPullUntil") as? Date)
        #expect(abs(until.timeIntervalSince(collapsedAt) - 3_600) < 120)
        #expect(cursor.lastSync(for: listID) == stamp)
        #expect(UserDefaults.standard.object(forKey: "clearlist.sharedSync.\(scope).\(other.id.uuidString).fullPullUntil") == nil)

        device.server.offline = false
        device.server.clearLog()
        await device.engine.reconcileUnit(listID)
        await device.engine.reconcileUnit(other.id)
        await device.engine.settle()
        let pulls = device.server.log.filter { $0.hasPrefix("GET /rest/v1/list_items?") }
        let collapsedPull = try #require(pulls.first { $0.contains("list_id=eq.\(listID.uuidString)") })
        let otherPull = try #require(pulls.first { $0.contains("list_id=eq.\(other.id.uuidString)") })
        #expect(pulls.count == 2)
        #expect(!collapsedPull.contains("updated_at=gt.") && otherPull.contains("updated_at=gt."))
        #expect(device.server.count("PATCH /rest/v1/list_items") == 0 && Set(survivor.items.map(\.id)) == [milkID, eggsID])
    }
}

@MainActor
private final class SuspendedPass {
    private var pass: CheckedContinuation<Void, Never>?
    private var observer: CheckedContinuation<Void, Never>?

    func suspend() async {
        await withCheckedContinuation { continuation in
            pass = continuation
            observer?.resume()
            observer = nil
        }
    }

    func waitUntilSuspended() async {
        if pass != nil { return }
        await withCheckedContinuation { observer = $0 }
    }

    func resume() {
        pass?.resume()
        pass = nil
    }
}
