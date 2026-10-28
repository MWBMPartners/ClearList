import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ListMetadataJournalTests {
    @Test func offlineRenameSurvivesRestartWithoutOverwritingRemoteBudget() throws {
        let list = ClearList(name: "Groceries")
        list.budget = 20
        let baseline = SyncedListMetadata(list)
        var journal = ListMetadataJournal()
        _ = journal.receive(baseline, local: baseline, listID: list.id)
        list.name = "Weekend shop"
        journal.record(SyncedListMetadata(list), listID: list.id)
        var restored = try JSONDecoder().decode(ListMetadataJournal.self, from: JSONEncoder().encode(journal))
        var remote = baseline
        remote.budget = 40
        let merged = restored.receive(remote, local: SyncedListMetadata(list), listID: list.id)
        #expect(merged.name == "Weekend shop")
        #expect(merged.budget == 40)
        let entry = try #require(restored.pending[list.id.uuidString])
        #expect(entry.fields.changes(since: entry.baseline).keys.sorted() == ["name"])
        restored.acknowledge(entry, listID: list.id)
        #expect(restored.pending.isEmpty)
    }

    @Test func clearingBudgetWritesExplicitNull() {
        let list = ClearList(name: "Groceries")
        list.budget = 20
        let baseline = SyncedListMetadata(list)
        list.budget = nil
        let patch = SyncedListMetadata(list).changes(since: baseline)
        #expect(patch.keys.sorted() == ["budget"])
        #expect(patch["budget"] is NSNull)
    }

    @Test func acknowledgementOfOlderRequestRetainsAReversal() throws {
        let list = ClearList(name: "Groceries")
        let baseline = SyncedListMetadata(list)
        var journal = ListMetadataJournal()
        _ = journal.receive(baseline, local: baseline, listID: list.id)
        list.name = "Weekend shop"
        journal.record(SyncedListMetadata(list), listID: list.id)
        let sent = try #require(journal.pending[list.id.uuidString])
        journal.record(baseline, listID: list.id)
        journal.acknowledge(sent, listID: list.id)
        let reversal = try #require(journal.pending[list.id.uuidString])
        #expect(reversal.fields.changes(since: reversal.baseline)["name"] as? String == "Groceries")
        journal.acknowledge(reversal, listID: list.id)
        #expect(journal.pending.isEmpty)
    }

    @Test func unchangedRemotePullDoesNotCreateAnOutboundEcho() {
        let list = ClearList(name: "Groceries")
        let fields = SyncedListMetadata(list)
        var journal = ListMetadataJournal()
        _ = journal.receive(fields, local: fields, listID: list.id)
        journal.record(fields, listID: list.id)
        #expect(journal.pending.isEmpty)
    }
}
