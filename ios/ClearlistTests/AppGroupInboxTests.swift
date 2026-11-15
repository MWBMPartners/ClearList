import Foundation
import Testing
@testable import Clearlist

struct AppGroupInboxTests {
    @Test func watchUpgradesOldPendingTogglesBeforeAllocatingNewSequence() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        let oldID = UUID()
        let old = ToggleQueueItem(listID: "list", itemID: "item", targetChecked: true, requestedAt: .now)
        try inbox.enqueue(old, kind: "toggle", scope: "alice", id: oldID)
        try inbox.enqueueOrderedToggle(ToggleQueueItem(listID: "list", itemID: "item", targetChecked: false,
            requestedAt: .distantPast), kind: "toggle", scope: "alice")
        let ordered = try inbox.orderedToggles(kind: "toggle", scope: "alice")
        #expect(ordered[0].id == oldID)
        #expect(ordered.map(\.payload.sourceSequence) == [1, 2])
        try inbox.acknowledge(ids: Set(ordered.map(\.id)), kind: "toggle", scope: "alice")
        let restarted = AppGroupInbox(directory: inbox.directory)
        try restarted.enqueueOrderedToggle(old, kind: "toggle", scope: "alice")
        #expect(try restarted.orderedToggles(kind: "toggle", scope: "alice").first?.payload.sourceSequence == 3)
    }

    private func store() throws -> AppGroupInbox {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        return AppGroupInbox(directory: directory)
    }

    @Test func acknowledgementDoesNotRemoveArrivalsAfterRead() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        try inbox.enqueue("first", kind: "import", scope: "alice")
        let batch = try inbox.read(String.self, kind: "import", scope: "alice")
        try inbox.enqueue("second", kind: "import", scope: "alice")
        try inbox.acknowledge(ids: Set(batch.map(\.id)), kind: "import", scope: "alice")
        #expect(try inbox.read(String.self, kind: "import", scope: "alice").map(\.payload) == ["second"])
    }

    @Test func staleScopeCannotWriteReadOrAcknowledgeAnotherAccount() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        try inbox.enqueue("private", kind: "import", scope: "alice")
        let pending = try inbox.read(String.self, kind: "import", scope: "alice")
        try inbox.deactivate()
        #expect(throws: (any Error).self) { try inbox.enqueue("stale", kind: "import", scope: "alice") }
        try inbox.activate(scope: "bob")
        #expect(throws: (any Error).self) { try inbox.read(String.self, kind: "import", scope: "alice") }
        #expect(throws: (any Error).self) { try inbox.acknowledge(ids: Set(pending.map(\.id)), kind: "import", scope: "alice") }
        #expect(try inbox.read(String.self, kind: "import", scope: "bob").isEmpty)
        try inbox.activate(scope: "alice")
        #expect(try inbox.read(String.self, kind: "import", scope: "alice").map(\.payload) == ["private"])
    }

    @Test func migrationCommitsOnceAndKeepsCapturedLegacyOwner() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        var migrations = 0
        let legacy = AppGroupInbox.Operation(id: UUID(), accountScope: "alice", kind: "import",
                                            payload: try JSONEncoder().encode("legacy"))
        try inbox.activate(scope: "bob") { migrations += 1; return [legacy] }
        try inbox.activate(scope: "alice") { migrations += 1; return [legacy] }
        #expect(migrations == 1)
        #expect(try inbox.read(String.self, kind: "import", scope: "alice").map(\.payload) == ["legacy"])
    }

    /// R2-J4-17: the Watch drops toggles for an account the phone no longer uses.
    @Test func discardingKeepsOnlyTheActiveAccountsOperationsOfThatKind() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        try inbox.enqueue("alice toggle", kind: "toggle", scope: "alice")
        try inbox.enqueue("alice import", kind: "import", scope: "alice")
        try inbox.activate(scope: "bob")
        try inbox.enqueue("bob toggle", kind: "toggle", scope: "bob")

        #expect(try inbox.discardOperations(kind: "toggle", exceptScope: "bob") == 1)
        #expect(try inbox.read(String.self, kind: "toggle", scope: "bob").map(\.payload) == ["bob toggle"])
        #expect(try inbox.discardOperations(kind: "toggle", exceptScope: "bob") == 0)
        try inbox.activate(scope: "alice")
        #expect(try inbox.read(String.self, kind: "toggle", scope: "alice").isEmpty)
        #expect(try inbox.read(String.self, kind: "import", scope: "alice").map(\.payload) == ["alice import"])
    }

    @Test func redeliveryAfterAcknowledgementDoesNotRepeatAnOperation() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        let id = UUID()
        try inbox.activate(scope: "alice")
        try inbox.enqueue("toggle", kind: "toggle", scope: "alice", id: id)
        try inbox.acknowledge(ids: [id], kind: "toggle", scope: "alice")
        try inbox.enqueue("toggle", kind: "toggle", scope: "alice", id: id)
        #expect(try inbox.read(String.self, kind: "toggle", scope: "alice").isEmpty)
    }

    @Test func corruptionFailsClosedWithoutOverwritingInbox() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        let url = inbox.directory.appendingPathComponent("inbox.json")
        let damaged = Data("not-json".utf8)
        try damaged.write(to: url)
        #expect(throws: (any Error).self) { try inbox.enqueue("new", kind: "import", scope: "alice") }
        #expect(try Data(contentsOf: url) == damaged)
    }

    @Test func independentWritersDoNotLoseConcurrentUpdates() async throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        try await withThrowingTaskGroup(of: Void.self) { group in
            for writer in 0..<8 {
                group.addTask {
                    let independent = AppGroupInbox(directory: inbox.directory)
                    for index in 0..<20 {
                        try independent.enqueue("\(writer)-\(index)", kind: "import", scope: "alice")
                    }
                }
            }
            try await group.waitForAll()
        }
        let result = try inbox.read(String.self, kind: "import", scope: "alice")
        #expect(Set(result.map(\.payload)).count == 160)
    }
    @Test func deletingAnAccountKeepsOtherAccountsPendingChanges() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        try inbox.enqueue("a", kind: "import", scope: "alice")
        try inbox.activate(scope: "bob")
        try inbox.enqueue("b", kind: "import", scope: "bob")
        try inbox.removeAccountData(scope: "alice")
        #expect(try inbox.activeScope() == "bob")
        #expect(try inbox.read(String.self, kind: "import", scope: "bob").map(\.payload) == ["b"])
        try inbox.activate(scope: "alice")
        #expect(try inbox.read(String.self, kind: "import", scope: "alice").isEmpty)
    }

    @Test func legacyOrViewerSnapshotsCannotEnableCompanionChanges() {
        var snapshot = WidgetListSnapshot.sampleData
        #expect(!snapshot.allowsChanges)
        snapshot.isReadOnly = true
        #expect(!snapshot.allowsChanges)
        snapshot.isReadOnly = false
        #expect(snapshot.allowsChanges)
    }

    @Test func unknownLegacyOwnerRemainsAvailableForExplicitRecoveryWithoutRebinding() throws {
        let inbox = try store()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        let payload = ImportQueueItem(listID: UUID().uuidString, items: [ImportItem(name: "Milk")], recipeSource: nil, addedAt: .now)
        let operation = AppGroupInbox.Operation(id: UUID(), accountScope: "legacy-unassigned", kind: "import",
                                               payload: try JSONEncoder().encode(payload))
        try inbox.activate(scope: "bob") { [operation] }
        #expect(try inbox.read(ImportQueueItem.self, kind: "import", scope: "bob").isEmpty)
        let retained = try inbox.quarantinedOperations()
        #expect(retained.count == 1)
        #expect(try JSONDecoder().decode(ImportQueueItem.self, from: retained[0].payload).listID == payload.listID)
        try inbox.activate(scope: "alice")
        #expect(try inbox.quarantinedOperations().first?.id == operation.id)
    }

}

// MARK: - IOS-T20: the App Group snapshots the widget, the Watch and Siri read, by account

/// On a sandboxed App Group (`IntentSandbox`, IntentPerformTests.swift: a temp inbox, "alice" active, the shared
/// defaults put back after; the Now and Next key, which it doesn't hold, is put back here).
@MainActor
@Suite(.serialized) struct AppGroupSnapshotTests {
    @Test func widgetSnapshotRoundTripsAndOtherScopeReadsEmpty() throws {
        let sandbox = try IntentSandbox()
        let shared = try #require(UserDefaults(suiteName: AppGroup.identifier))
        let nowNextKey = "clearlist.tripNowNext"
        let savedNowNext = shared.object(forKey: nowNextKey)
        defer {
            if let savedNowNext { shared.set(savedNowNext, forKey: nowNextKey) } else { shared.removeObject(forKey: nowNextKey) }
            sandbox.restore()
        }
        let alice = IntentSandbox.scope
        let inbox = AppGroupInbox(directory: sandbox.directory)
        let lists = [IntentSandbox.list("Groceries", items: [IntentSandbox.item("Milk"), IntentSandbox.item("Eggs", checked: true)])]
        let plan = NowNextEntry(tripID: "trip", tripName: "Italy", tripEmoji: "🧭", accentColorHex: "#2DD4BF", stopID: "rome",
                                day: "2026-11-20", planID: "plan", planName: "Colosseum",
                                start: Date(timeIntervalSince1970: 1_795_000_000), leaveBy: nil,
                                caption: "Next · Colosseum · 11:00", startText: "11:00", journey: nil, modeSymbol: nil)

        #expect(AppGroupService.writeWidgetData(lists, accountScope: alice))
        #expect(!AppGroupService.writeWidgetData(lists, accountScope: alice))          // the same bytes: not rewritten
        #expect(AppGroupService.writeGroceryListID("id-Groceries", accountScope: alice))
        AppGroupService.syncLists([ListSummary(id: "id-Groceries", name: "Groceries", emoji: "🛒", accentColorHex: "#34C759",
                                               accountScope: alice)])
        AppGroupService.writeSpendingSummary(SpendingSummary(thisMonthTotal: 42.5, lastMonthTotal: 30, thisWeekTotal: 12,
                                                             thisMonthTripCount: 3, currency: "GBP", syncedAt: .distantPast),
                                             accountScope: alice)
        #expect(AppGroupService.writeNowNext([plan], accountScope: alice))
        AppGroupService.writeAIExport(Data("{}".utf8), accountScope: alice)
        #expect(AppGroupService.readWidgetData() == lists && AppGroupService.readGroceryListID() == "id-Groceries")
        #expect(AppGroupService.readLists().map(\.id) == ["id-Groceries"] && AppGroupService.readNowNext() == [plan])
        #expect(AppGroupService.readSpendingSummary()?.thisMonthTotal == 42.5 && AppGroupService.readAIExport() == Data("{}".utf8))

        // Another account can't write over them while alice is active...
        var bobs = lists
        bobs[0].items = [IntentSandbox.item("Bob's tea")]
        #expect(!AppGroupService.writeWidgetData(bobs, accountScope: "bob"))
        #expect(!AppGroupService.writeGroceryListID("bob-list", accountScope: "bob"))
        #expect(AppGroupService.readWidgetData() == lists && AppGroupService.readGroceryListID() == "id-Groceries")

        // ...and once bob is the active account, none of alice's reads back.
        try inbox.activate(scope: "bob")
        #expect(AppGroupService.readWidgetData().isEmpty && AppGroupService.readGroceryListID() == nil)
        #expect(AppGroupService.readLists().isEmpty && AppGroupService.readNowNext().isEmpty)
        #expect(AppGroupService.readSpendingSummary() == nil && AppGroupService.readAIExport() == nil)

        // Back on alice they're still there; signed out (no account), nothing reads and nothing is written.
        try inbox.activate(scope: alice)
        #expect(AppGroupService.readWidgetData() == lists && AppGroupService.readNowNext() == [plan])
        try inbox.deactivate()
        #expect(AppGroupService.readWidgetData().isEmpty && AppGroupService.readGroceryListID() == nil)
        #expect(!AppGroupService.writeWidgetData(bobs) && !AppGroupService.writeWidgetData(bobs, accountScope: alice))

        // A snapshot that doesn't decode reads as none.
        try inbox.activate(scope: alice)
        shared.set(Data("not json".utf8), forKey: "clearlist.widgetData")
        #expect(AppGroupService.readWidgetData().isEmpty)
        #expect(AppGroupService.writeWidgetData(lists) && AppGroupService.readWidgetData() == lists)
    }
}
