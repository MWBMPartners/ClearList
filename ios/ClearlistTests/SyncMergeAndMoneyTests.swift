//
//  SyncMergeAndMoneyTests.swift
//  ClearlistTests
//
//  Shared-item three-way merge, PATCH bodies, penny-exact totals, and the
//  pending swipe-delete record.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

@MainActor
@Suite struct SyncedItemFieldsTests {
    private func fields(_ configure: (ListItem) -> Void = { _ in }) -> SyncedItemFields {
        let item = ListItem(name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        configure(item)
        return SyncedItemFields(item)
    }

    @Test func withoutABaseTheRemoteVersionWins() {
        let remote = fields { $0.name = "Oat Milk" }
        let local = fields { $0.quantity = 3 }
        #expect(remote.merging(localEdits: local, since: nil) == remote)
    }

    @Test func localEditsSurviveAnUnrelatedRemoteChange() {
        let base = fields()
        let remote = fields { $0.name = "Oat Milk" }
        let local = fields { $0.quantity = 3 }

        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.name == "Oat Milk")
        #expect(merged.quantity == 3)
    }

    @Test func checkedStateTravelsWithWhoAndWhen() {
        let base = fields()
        let checkedAt = Date(timeIntervalSince1970: 1_700_000_000)
        let local = fields {
            $0.isChecked = true
            $0.checkedBy = "Xav"
            $0.checkedAt = checkedAt
        }
        let remote = fields { $0.notes = "semi-skimmed" }

        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.isChecked)
        #expect(merged.checkedBy == "Xav")
        #expect(merged.checkedAt == 1_700_000_000)
        #expect(merged.notes == "semi-skimmed")
    }

    @Test func patchContainsOnlyChangedColumns() {
        let base = fields()
        let edited = fields { $0.quantity = 2; $0.notes = nil; $0.estimatedPrice = 1.25 }

        let patch = edited.changes(since: base)
        #expect(Set(patch.keys) == ["quantity", "price"])
        #expect(patch["quantity"] as? Double == 2)
        #expect(patch["price"] as? Double == 1.25)
    }

    @Test func clearingAFieldSendsNull() {
        let base = fields { $0.notes = "2 pints" }
        let edited = fields { $0.notes = nil }
        #expect(edited.changes(since: base)["notes"] is NSNull)
    }

    @Test func checkingSendsAllThreeCheckColumns() {
        let base = fields()
        let edited = fields { $0.isChecked = true; $0.checkedBy = "Sam"; $0.checkedAt = Date() }
        let patch = edited.changes(since: base)
        #expect(patch["is_checked"] as? Bool == true)
        #expect(patch["checked_by"] as? String == "Sam")
        #expect(patch["checked_at"] is String)
    }

    @Test func subSecondTimestampDifferencesAreNotEdits() {
        let whole = Date(timeIntervalSince1970: 1_700_000_000)
        let a = fields { $0.isChecked = true; $0.checkedAt = whole }
        let b = fields { $0.isChecked = true; $0.checkedAt = whole.addingTimeInterval(0.4) }
        #expect(a == b)
        #expect(b.changes(since: a).isEmpty)
    }

    @Test func applyWritesMergedValuesToTheItem() {
        let item = ListItem(name: "Milk", category: .dairy)
        let target = fields { $0.name = "Butter"; $0.quantity = 2; $0.isChecked = true }
        target.apply(to: item)
        #expect(item.name == "Butter")
        #expect(item.quantity == 2)
        #expect(item.isChecked)
        #expect(SyncedItemFields(item) == target)
    }
}

@Suite struct MoneyTests {
    @Test func sumsArePennyExact() {
        #expect([0.1, 0.2].moneySum == 0.3)
        #expect(Array(repeating: 0.1, count: 10).moneySum == 1.0)
        #expect([19.99, 5.01, 0.35].moneySum == 25.35)
    }

    @Test func emptySumIsZero() {
        #expect([Double]().moneySum == 0)
    }

    @Test func roundsToCents() {
        // Each amount in a sum is rounded to the nearest penny first.
        #expect([2.499].moneySum == 2.5)
        #expect([3.14159].moneySum == [3.14].moneySum)
    }
}

@Suite(.serialized) struct PendingItemDeleteTests {
    @Test func recordAndClear() {
        let id = UUID()
        PendingItemDelete.record(id)
        #expect(PendingItemDelete.recordedID == id)
        PendingItemDelete.clear()
        #expect(PendingItemDelete.recordedID == nil)
    }
}

/// Exercises the same context-bound observer used by SharedListSyncEngine,
/// including real SwiftData saves. No singleton, credentials, or networking.
@MainActor
@Suite struct SharedListSaveObserverTests {
    private func makeContainer() throws -> ModelContainer {
        try ModelContainer(
            for: ClearList.self, ListItem.self, AppliedInboxOperation.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        )
    }

    @Test func mixedEntityInsertsAndUpdatesRouteItemsAndListsWithoutForcedCasts() throws {
        let container = try makeContainer()
        let context = ModelContext(container)
        context.autosaveEnabled = false
        var received: [SharedListSaveObserver.Changes] = []
        let observer = SharedListSaveObserver(context: context) { received.append($0) }
        defer { observer.stop() }

        let list = ClearList(name: "Shared groceries")
        list.isSharedRemotely = true
        let item = ListItem(name: "Milk")
        context.insert(list)
        list.addItem(item)
        context.insert(item)
        let marker = AppliedInboxOperation(operationID: UUID(), accountScope: "guest")
        context.insert(marker)
        try context.save()

        let inserted = try #require(received.last)
        #expect(inserted.items.map(\.id) == [item.id])
        #expect(inserted.lists.map(\.id) == [list.id])
        #expect(inserted.deletedIdentifiers.isEmpty)

        received.removeAll()
        item.quantity = 2
        list.name = "Updated shared groceries"
        marker.accountScope = "another-scope"
        try context.save()
        let updated = try #require(received.last)
        #expect(updated.items.map(\.id) == [item.id])
        #expect(updated.lists.map(\.id) == [list.id])
        #expect(updated.items.first?.quantity == 2)
        #expect(updated.lists.first?.name == "Updated shared groceries")
    }

    @Test func anotherContextsSaveCannotScheduleTheConfiguredContextsModels() throws {
        let container = try makeContainer()
        let context = ModelContext(container)
        let otherContext = ModelContext(container)
        context.autosaveEnabled = false
        otherContext.autosaveEnabled = false
        let list = ClearList(name: "Local")
        context.insert(list)
        try context.save()
        var deliveries = 0
        let observer = SharedListSaveObserver(context: context) { _ in deliveries += 1 }
        defer { observer.stop() }

        otherContext.insert(ClearList(name: "Other context"))
        try otherContext.save()
        #expect(deliveries == 0)

        // Even a foreign notification containing one of our identifiers must
        // be rejected before model resolution or outbound scheduling.
        NotificationCenter.default.post(name: ModelContext.didSave, object: otherContext, userInfo: [
            ModelContext.NotificationKey.updatedIdentifiers: [list.persistentModelID]
        ])
        NotificationCenter.default.post(name: ModelContext.didSave, object: nil, userInfo: [
            ModelContext.NotificationKey.updatedIdentifiers: [list.persistentModelID]
        ])
        #expect(deliveries == 0)
        list.name = "Ours changed"
        try context.save()
        #expect(deliveries == 1)
    }

    @Test func stoppingOrReleasingObserverEndsActualSaveDelivery() throws {
        let container = try makeContainer()
        var context: ModelContext? = ModelContext(container)
        context?.autosaveEnabled = false
        var deliveries = 0
        var observer: SharedListSaveObserver? = SharedListSaveObserver(context: try #require(context)) { _ in
            deliveries += 1
        }
        weak var releasedObserver = observer
        do {
            let list = ClearList(name: "Groceries")
            context?.insert(list)
            try context?.save()
            #expect(deliveries == 1)

            observer?.stop()
            observer?.stop() // Reset/teardown is idempotent.
            list.name = "Stopped"
            try context?.save()
            #expect(deliveries == 1)
            observer = nil
            #expect(releasedObserver == nil)

            // Releasing an active observer must also remove its subscription.
            observer = SharedListSaveObserver(context: try #require(context)) { _ in deliveries += 1 }
            releasedObserver = observer
            list.name = "Active again"
            try context?.save()
            #expect(deliveries == 2)
            observer = nil
            #expect(releasedObserver == nil)
            list.name = "Released"
            try context?.save()
            #expect(deliveries == 2)
        }
        // Other main-queue notification subscribers may retain the context
        // until delivery; only our observer must release synchronously.
        context = nil
    }

    @Test func deletedIdentifiersRemainAvailableWithoutResolvingDeletedModels() throws {
        let container = try makeContainer()
        let context = ModelContext(container)
        context.autosaveEnabled = false
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        context.insert(list)
        list.addItem(item)
        context.insert(item)
        try context.save()
        let deletedID = item.persistentModelID
        var received: [SharedListSaveObserver.Changes] = []
        let observer = SharedListSaveObserver(context: context) { received.append($0) }
        defer { observer.stop() }

        list.removeItem(item)
        context.delete(item)
        try context.save()
        let changes = try #require(received.last)
        #expect(changes.items.isEmpty)
        #expect(changes.deletedIdentifiers.contains(deletedID))
        #expect(changes.lists.map(\.id) == [list.id])

        // Defensive handling if a producer reports an identifier as updated
        // and deleted together: never fault an already removed model.
        received.removeAll()
        NotificationCenter.default.post(name: ModelContext.didSave, object: context, userInfo: [
            ModelContext.NotificationKey.updatedIdentifiers.rawValue: [deletedID],
            ModelContext.NotificationKey.deletedIdentifiers.rawValue: [deletedID]
        ])
        #expect(received.count == 1)
        #expect(received.first?.items.isEmpty == true)
        #expect(received.first?.deletedIdentifiers == [deletedID])
    }
}

@MainActor
@Suite struct SharedListModelLifetimeTests {
    private func context() throws -> ModelContext {
        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        context.autosaveEnabled = false
        return context
    }

    @Test func requestResumptionRejectsADeletedRetainedList() async throws {
        let context = try context()
        let list = ClearList(name: "Shared")
        context.insert(list)
        try context.save()
        let requestID = list.id
        try SharedListModelLifetime.require(list, in: context, id: requestID)

        // A remote removal or another window can delete the list while a
        // request is suspended. The exact production guard must reject the
        // retained model before a response reads its invalidated properties.
        let deletion = Task { @MainActor in
            context.delete(list)
            try context.save()
        }
        try await deletion.value
        #expect(throws: CancellationError.self) {
            try SharedListModelLifetime.require(list, in: context, id: requestID)
        }
    }

    @Test func requestResumptionRejectsARepurposedPersonalCopyButAllowsLiveEdits() async throws {
        let context = try context()
        let list = ClearList(name: "Shared")
        context.insert(list)
        try context.save()
        let requestID = list.id
        let edit = Task { @MainActor in list.name = "Renamed" }
        await edit.value
        try SharedListModelLifetime.require(list, in: context, id: requestID)
        #expect(list.name == "Renamed")
        let unshare = Task { @MainActor in
            list.isSharedRemotely = false
            list.id = UUID()
            try context.save()
        }
        try await unshare.value
        #expect(throws: CancellationError.self) {
            try SharedListModelLifetime.require(list, in: context, id: requestID)
        }
    }
}
