import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct OfflineItemJournalTests {
    @Test func queuedEditSurvivesRestartAndMergesUnrelatedRemoteChange() throws {
        let item = ListItem(name: "Milk", quantity: 1)
        let base = SyncedItemFields(item)
        item.quantity = 3
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: UUID(), fields: SyncedItemFields(item), baseline: base)

        var restored = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(journal))
        var remote = base
        remote.name = "Oat milk"
        let mergeResult = restored.merge(remote: remote, itemID: item.id)
        let merged = try #require(mergeResult)
        #expect(merged.name == "Oat milk")
        #expect(merged.quantity == 3)
        let pending = try #require(restored.entries[item.id.uuidString])
        #expect(pending.baseline == remote)
        #expect(pending.fields.changes(since: remote).keys.sorted() == ["quantity"])
        restored.acknowledge(itemID: item.id, sent: pending)
        #expect(restored.entries.isEmpty)
    }

    @Test func olderRequestCannotAcknowledgeANewerEdit() throws {
        let item = ListItem(name: "Milk")
        let base = SyncedItemFields(item)
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: UUID(), fields: base, baseline: base)
        let first = try #require(journal.entries[item.id.uuidString])
        item.quantity = 2
        journal.record(itemID: item.id, listID: UUID(), fields: SyncedItemFields(item), baseline: base)
        journal.acknowledge(itemID: item.id, sent: first)
        #expect(journal.entries[item.id.uuidString]?.fields.quantity == 2)
    }

    @Test func pendingInsertWithoutBaselineKeepsItsLocalFields() throws {
        let item = ListItem(name: "Milk", quantity: 3)
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: UUID(), fields: SyncedItemFields(item), baseline: nil)
        var remote = SyncedItemFields(item)
        remote.quantity = 1
        let mergeResult = journal.merge(remote: remote, itemID: item.id)
        let merged = try #require(mergeResult)
        #expect(merged.quantity == 3)
    }

    @Test func acknowledgedBaselineSurvivesRestartBeforeANewOfflineEdit() throws {
        let item = ListItem(name: "Milk", quantity: 1)
        let listID = UUID()
        let base = SyncedItemFields(item)
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: listID, fields: base, baseline: nil)
        let sent = try #require(journal.entries[item.id.uuidString])
        journal.acknowledge(itemID: item.id, sent: sent)
        #expect(journal.entries.isEmpty)

        var restored = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(journal))
        item.quantity = 3
        restored.record(itemID: item.id, listID: listID, fields: SyncedItemFields(item), baseline: nil)
        var remote = base
        remote.name = "Oat milk"
        let result = restored.merge(remote: remote, itemID: item.id)
        let merged = try #require(result)
        #expect(merged.name == "Oat milk")
        #expect(merged.quantity == 3)
        #expect(restored.entries[item.id.uuidString]?.fields.changes(since: remote).keys.sorted() == ["quantity"])
    }

    @Test func legacyJournalWithoutAcknowledgedKeyStillDecodes() throws {
        let restored = try JSONDecoder().decode(OfflineItemJournal.self, from: Data("{\"entries\":{}}".utf8))
        #expect(restored.entries.isEmpty)
        #expect(restored.acknowledged.isEmpty)
    }

    @Test func upgradeSeedsOnlyRowsWithoutPendingEditsBeforeOfflineChanges() throws {
        let item = ListItem(name: "Milk", quantity: 1)
        let listID = UUID()
        var journal = OfflineItemJournal()
        let baseline = SyncedItemFields(item)
        let blockedSeed = journal.seedMissingBaseline(baseline, itemID: item.id, listID: listID, hasLegacyPendingEdit: true)
        #expect(!blockedSeed)
        #expect(journal.acknowledged.isEmpty)
        let seeded = journal.seedMissingBaseline(baseline, itemID: item.id, listID: listID, hasLegacyPendingEdit: false)
        #expect(seeded)
        item.quantity = 3
        journal.record(itemID: item.id, listID: listID, fields: SyncedItemFields(item), baseline: nil)
        var remote = baseline
        remote.name = "Oat milk"
        let result = journal.merge(remote: remote, itemID: item.id)
        let merged = try #require(result)
        #expect(merged.name == "Oat milk")
        #expect(merged.quantity == 3)
    }

    @Test func deletingAPendingEditPersistsATombstoneInsteadOfRestoringTheItem() throws {
        let item = ListItem(name: "Milk")
        let listID = UUID()
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: listID, fields: SyncedItemFields(item), baseline: nil)
        let sent = try #require(journal.entries[item.id.uuidString])
        journal.recordDeletion(itemID: item.id, listID: listID)
        // A previously started write completing after the deletion cannot
        // acknowledge away the tombstone or restore the pending insertion.
        journal.acknowledge(itemID: item.id, sent: sent)
        var restored = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(journal))
        #expect(restored.entries.isEmpty)
        #expect(restored.acknowledged.isEmpty)
        #expect(restored.deletions[item.id.uuidString] == listID)
        restored.acknowledgeDeletion(itemID: item.id)
        #expect(restored.deletions.isEmpty)
    }

    @Test func serialSenderSendsAReversalAfterTheSuspendedRequestCompletes() async throws {
        let item = ListItem(name: "Milk", quantity: 1)
        let listID = UUID()
        var server = SyncedItemFields(item)
        var journal = OfflineItemJournal()
        journal.remember(server, itemID: item.id, listID: listID)
        let coordinator = SerialItemPushCoordinator()
        let gate = SuspendedItemRequest()
        var requests: [Double] = []
        item.quantity = 2
        journal.record(itemID: item.id, listID: listID, fields: SyncedItemFields(item), baseline: nil)

        let sending = Task { @MainActor in
            await coordinator.flush(itemID: item.id, next: { journal.entries[item.id.uuidString] }, send: { entry in
                requests.append(entry.fields.quantity)
                if requests.count == 1 { await gate.suspend() }
                if let baseline = entry.baseline {
                    let patch = entry.fields.changes(since: baseline)
                    if let quantity = patch["quantity"] as? Double { server.quantity = quantity }
                } else { server = entry.fields }
            }, acknowledge: { journal.acknowledge(itemID: item.id, sent: $0) })
        }
        await gate.waitUntilSuspended()
        item.quantity = 1
        journal.record(itemID: item.id, listID: listID, fields: SyncedItemFields(item),
                       baseline: coordinator.sentFields[item.id])
        await coordinator.flush(itemID: item.id, next: { journal.entries[item.id.uuidString] }, send: { _ in
            Issue.record("A second request started before the first completed")
        }, acknowledge: { journal.acknowledge(itemID: item.id, sent: $0) })
        #expect(requests == [2])
        #expect(!journal.entries.isEmpty)
        gate.resume()
        await sending.value
        #expect(requests == [2, 1])
        #expect(server.quantity == 1)
        #expect(journal.entries.isEmpty)
        #expect(journal.acknowledged[item.id.uuidString]?.fields.quantity == 1)
    }

    @Test func deletionWaitsForAnInFlightInsertBeforeRemovingItsTombstone() async {
        let item = ListItem(name: "Milk")
        let listID = UUID()
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: listID, fields: SyncedItemFields(item), baseline: nil)
        let coordinator = SerialItemPushCoordinator()
        let gate = SuspendedItemRequest()
        var serverHasItem = false
        var operations: [String] = []
        let inserting = Task { @MainActor in
            await coordinator.flush(itemID: item.id, next: { journal.entries[item.id.uuidString] }, send: { _ in
                await gate.suspend()
                serverHasItem = true
                operations.append("insert")
            }, acknowledge: { journal.acknowledge(itemID: item.id, sent: $0) })
        }
        await gate.waitUntilSuspended()
        journal.recordDeletion(itemID: item.id, listID: listID)
        var deleting: Task<Void, Never>?
        await withCheckedContinuation { (started: CheckedContinuation<Void, Never>) in
            deleting = Task { @MainActor in
                started.resume()
                await coordinator.waitUntilIdle(itemID: item.id)
                serverHasItem = false
                operations.append("delete")
                journal.acknowledgeDeletion(itemID: item.id)
            }
        }
        #expect(operations.isEmpty)
        #expect(journal.deletions[item.id.uuidString] == listID)
        gate.resume()
        await inserting.value
        await deleting?.value
        #expect(operations == ["insert", "delete"])
        #expect(!serverHasItem)
        #expect(journal.entries.isEmpty)
        #expect(journal.deletions.isEmpty)
    }
}

@MainActor
private final class SuspendedItemRequest {
    private var request: CheckedContinuation<Void, Never>?
    private var observer: CheckedContinuation<Void, Never>?

    func suspend() async {
        await withCheckedContinuation { continuation in
            request = continuation
            observer?.resume()
            observer = nil
        }
    }

    func waitUntilSuspended() async {
        if request != nil { return }
        await withCheckedContinuation { observer = $0 }
    }

    func resume() {
        request?.resume()
        request = nil
    }
}
