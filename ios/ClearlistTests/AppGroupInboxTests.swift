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
@Suite(.serialized, .appGroupExclusive) struct AppGroupSnapshotTests {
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

// MARK: - IOS-T23: removing one account's App Group data, and the signed-out App Group

/// On a sandboxed App Group (`IntentSandbox`: a temp inbox, "alice" active, the shared defaults put back after; the Now
/// and Next key, which it doesn't hold, is put back here). The inbox is switched between accounts directly
/// (`AppGroupInbox.activate`), as the app's activation would, without its pre-upgrade migration.
@MainActor
@Suite(.serialized, .appGroupExclusive) struct AppGroupAccountRemovalTests {
    /// The shared keys the companions read: the lists Siri names, the widget's lists, spending, the grocery list, the
    /// AI export, Now and Next.
    private let snapshotKeys = ["clearlist.sharedLists", "clearlist.widgetData", "clearlist.spendingSummary",
                                "clearlist.groceryListID", "clearlist.aiExport", "clearlist.tripNowNext"]
    private var lists: [WidgetListSnapshot] { [IntentSandbox.list("Groceries", items: [IntentSandbox.item("Milk")])] }
    private let plan = NowNextEntry(tripID: "trip", tripName: "Italy", tripEmoji: "🧭", accentColorHex: "#2DD4BF", stopID: "rome",
                                    day: "2026-11-20", planID: "plan", planName: "Colosseum",
                                    start: Date(timeIntervalSince1970: 1_795_000_000), leaveBy: nil,
                                    caption: "Next · Colosseum · 11:00", startText: "11:00", journey: nil, modeSymbol: nil)
    private let toggle = ToggleQueueItem(listID: "id-Groceries", itemID: "i-Milk", targetChecked: true,
                                         requestedAt: Date(timeIntervalSince1970: 1_794_480_000))

    private func sandboxed(_ body: (AppGroupInbox, UserDefaults) throws -> Void) throws {
        let sandbox = try IntentSandbox()
        let shared = try #require(UserDefaults(suiteName: AppGroup.identifier))
        let nowNextKey = "clearlist.tripNowNext"
        let savedNowNext = shared.object(forKey: nowNextKey)
        defer {
            if let savedNowNext { shared.set(savedNowNext, forKey: nowNextKey) } else { shared.removeObject(forKey: nowNextKey) }
            sandbox.restore()
        }
        try body(AppGroupInbox(directory: sandbox.directory), shared)
    }

    private func importing(_ name: String) -> ImportQueueItem {
        ImportQueueItem(listID: "id-Groceries", items: [ImportItem(name: name)], recipeSource: nil,
                        addedAt: Date(timeIntervalSince1970: 1_794_480_000))
    }

    /// Writes everything the companions read, for `scope` (the active account).
    private func writeSnapshots(_ scope: String) {
        #expect(AppGroupService.writeWidgetData(lists, accountScope: scope))
        #expect(AppGroupService.writeGroceryListID("id-Groceries", accountScope: scope))
        AppGroupService.syncLists([ListSummary(id: "id-Groceries", name: "Groceries", emoji: "🛒", accentColorHex: "#34C759",
                                               accountScope: scope)], accountScope: scope)
        AppGroupService.writeSpendingSummary(SpendingSummary(thisMonthTotal: 42.5, lastMonthTotal: 30, thisWeekTotal: 12,
                                                             thisMonthTripCount: 3, currency: "GBP", syncedAt: .distantPast),
                                             accountScope: scope)
        #expect(AppGroupService.writeNowNext([plan], accountScope: scope))
        AppGroupService.writeAIExport(Data("{}".utf8), accountScope: scope)
    }

    /// Whether every snapshot reads back as written.
    private var snapshotsRead: Bool {
        AppGroupService.readWidgetData() == lists && AppGroupService.readGroceryListID() == "id-Groceries"
            && AppGroupService.readLists().map(\.id) == ["id-Groceries"] && AppGroupService.readNowNext() == [plan]
            && AppGroupService.readSpendingSummary()?.thisMonthTotal == 42.5 && AppGroupService.readAIExport() == Data("{}".utf8)
    }

    /// Removing an account's data (account deletion) drops its pending changes and the ids of those it applied, and
    /// nothing of another account's or of the held pre-account changes. The account that's active stays active, with its
    /// snapshots, when another is removed; removing the active account's signs the companions out and drops the snapshots.
    @Test func removeAccountDataDropsOnlyThatScope() throws {
        try sandboxed { inbox, shared in
            let alice = IntentSandbox.scope
            let bobsApplied = UUID(), alicesApplied = UUID()
            try inbox.activate(scope: "bob")
            try AppGroupService.enqueue(importing("Tea"), accountScope: "bob")
            #expect(try AppGroupService.enqueueToggle(toggle, accountScope: "bob", operationID: bobsApplied))
            try AppGroupService.clearToggleQueue(processedIDs: [bobsApplied], accountScope: "bob")
            try inbox.activate(scope: "legacy-unassigned")
            try inbox.enqueue(importing("From before accounts"), kind: "clearlist.importQueue", scope: "legacy-unassigned")
            try inbox.activate(scope: alice)
            try AppGroupService.enqueue(importing("Milk"), accountScope: alice)
            try AppGroupService.enqueueCreateList(CreateListQueueItem(name: "Party", listTypeRaw: "general", emoji: nil, itemNames: ["Cake"],
                                                                      requestedAt: .distantPast), accountScope: alice)
            #expect(try AppGroupService.enqueueToggle(toggle, accountScope: alice, operationID: alicesApplied))
            try AppGroupService.clearToggleQueue(processedIDs: [alicesApplied], accountScope: alice)
            writeSnapshots(alice)
            #expect(try AppGroupService.pendingOperationCount(accountScope: alice) == 2)

            // Bob's removal, while alice is active: only bob's go.
            try AppGroupService.removeAccountData(scope: "bob")
            #expect(try AppGroupService.activeAccountScope() == alice)
            #expect(snapshotsRead)
            #expect(try AppGroupService.readQueue(accountScope: alice).flatMap { $0.payload.items.map(\.name) } == ["Milk"])
            #expect(try AppGroupService.readCreateListQueue(accountScope: alice).map(\.payload.name) == ["Party"])
            #expect(try !AppGroupService.enqueueToggle(toggle, accountScope: alice, operationID: alicesApplied), "Still applied")
            #expect(try AppGroupService.quarantinedOperationCount() == 1)
            try inbox.activate(scope: "bob")
            #expect(try AppGroupService.pendingOperationCount(accountScope: "bob") == 0)
            #expect(try AppGroupService.enqueueToggle(toggle, accountScope: "bob", operationID: bobsApplied), "Its applied ids are forgotten")
            try inbox.activate(scope: alice)

            // Alice's removal, the active account: hers go, no account is active, and the snapshots go.
            try AppGroupService.removeAccountData(scope: alice)
            #expect(throws: AppGroupInboxError.unavailable) { try AppGroupService.activeAccountScope() }
            for key in snapshotKeys { #expect(shared.object(forKey: key) == nil, "\(key)") }
            #expect(try AppGroupService.quarantinedOperationCount() == 1)
            try inbox.activate(scope: "bob")
            #expect(try AppGroupService.readToggleQueue(accountScope: "bob").map(\.id) == [bobsApplied])
            try inbox.activate(scope: alice)
            #expect(try AppGroupService.pendingOperationCount(accountScope: alice) == 0)
            #expect(try AppGroupService.enqueueToggle(toggle, accountScope: alice, operationID: alicesApplied), "Its applied ids are forgotten")
        }
    }

    /// Signed out (`deactivateAccountScope`, on every sign-out and account switch): no account is active, the
    /// companions' snapshots are gone, every write is refused (snapshots, and each kind of change) and so is every read
    /// of the queues; the changes already queued are kept for the account's return.
    @Test func deactivateRejectsWrites() throws {
        try sandboxed { inbox, shared in
            let alice = IntentSandbox.scope
            try AppGroupService.enqueue(importing("Milk"), accountScope: alice)
            writeSnapshots(alice)
            #expect(snapshotsRead)

            try AppGroupService.deactivateAccountScope()
            #expect(throws: AppGroupInboxError.unavailable) { try AppGroupService.activeAccountScope() }
            for key in snapshotKeys { #expect(shared.object(forKey: key) == nil, "\(key)") }
            #expect(AppGroupService.readWidgetData().isEmpty && AppGroupService.readGroceryListID() == nil && AppGroupService.readLists().isEmpty)
            #expect(AppGroupService.readNowNext().isEmpty && AppGroupService.readSpendingSummary() == nil && AppGroupService.readAIExport() == nil)

            // Writes: none lands, for the old account or for none named.
            #expect(!AppGroupService.writeWidgetData(lists, accountScope: alice) && !AppGroupService.writeWidgetData(lists))
            #expect(!AppGroupService.writeGroceryListID("id-Groceries", accountScope: alice) && !AppGroupService.writeNowNext([plan]))
            AppGroupService.syncLists([ListSummary(id: "id-Groceries", name: "Groceries", emoji: "🛒", accentColorHex: "#34C759",
                                                   accountScope: alice)], accountScope: alice)
            AppGroupService.writeSpendingSummary(SpendingSummary(thisMonthTotal: 1, lastMonthTotal: 0, thisWeekTotal: 1,
                                                                 thisMonthTripCount: 1, currency: "GBP", syncedAt: .distantPast))
            AppGroupService.writeAIExport(Data("{}".utf8), accountScope: alice)
            for key in snapshotKeys { #expect(shared.object(forKey: key) == nil, "\(key) written while signed out") }
            #expect(throws: AppGroupInboxError.accountChanged) { try AppGroupService.enqueue(importing("Eggs"), accountScope: alice) }
            #expect(throws: AppGroupInboxError.accountChanged) { try AppGroupService.enqueueToggle(toggle, accountScope: alice) }
            #expect(throws: AppGroupInboxError.accountChanged) { try AppGroupService.enqueueOrderedToggle(toggle, accountScope: alice) }
            #expect(throws: AppGroupInboxError.accountChanged) {
                try AppGroupService.enqueueTravelImport(TravelImportItem(destination: "Rome", tripTypeRaw: "city", weatherCategoryRaw: "warm",
                                                                         rawText: "Rome"), accountScope: alice)
            }
            #expect(throws: AppGroupInboxError.accountChanged) {
                try AppGroupService.enqueueCreateList(CreateListQueueItem(name: "Party", listTypeRaw: "general", emoji: nil, itemNames: [],
                                                                          requestedAt: .distantPast), accountScope: alice)
            }
            #expect(throws: AppGroupInboxError.accountChanged) { try AppGroupService.readQueue(accountScope: alice) }
            #expect(throws: AppGroupInboxError.accountChanged) { try AppGroupService.pendingOperationCount(accountScope: alice) }
            #expect(throws: AppGroupInboxError.accountChanged) { try AppGroupService.clearQueue(processedIDs: [], accountScope: alice) }

            // The account back: its queued change is there to apply; the snapshots come from the app again.
            try inbox.activate(scope: alice)
            #expect(try AppGroupService.readQueue(accountScope: alice).flatMap { $0.payload.items.map(\.name) } == ["Milk"])
            #expect(AppGroupService.readWidgetData().isEmpty)
        }
    }
}
