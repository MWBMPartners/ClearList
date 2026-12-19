import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite(.appGroupExclusive) struct ExtensionItemMutationTests {
    @Test func reversedWatchDeliveryCannotUndoNewerIntentAfterStoreReload() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let outbox = AppGroupInbox(directory: directory.appendingPathComponent("watch"))
        try outbox.activate(scope: "alice")
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        item.list = list
        let sameClock = Date(timeIntervalSince1970: 100)
        // Identical wall-clock timestamps still have a strict durable order.
        try outbox.enqueueOrderedToggle(ToggleQueueItem(listID: list.id.uuidString,
            itemID: item.id.uuidString, targetChecked: true, requestedAt: sameClock), kind: "toggle", scope: "alice")
        let restartedWatch = AppGroupInbox(directory: outbox.directory)
        try restartedWatch.enqueueOrderedToggle(ToggleQueueItem(listID: list.id.uuidString,
            itemID: item.id.uuidString, targetChecked: false, requestedAt: sameClock), kind: "toggle", scope: "alice")
        let sent = try restartedWatch.orderedToggles(kind: "toggle", scope: "alice")
        #expect(sent.map(\.payload.sourceSequence) == [1, 2])
        #expect(sent[0].payload.sourceID == sent[1].payload.sourceID)

        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(url: directory.appendingPathComponent("phone.store"), cloudKitDatabase: .none))
        let context = ModelContext(container)
        context.insert(list)
        context.insert(item)
        // Online message 2 arrives before delayed background transfer 1.
        #expect(ExtensionItemMutation.apply(sent[1].payload, to: item))
        try context.save()
        let restored = ModelContext(container)
        let reloaded = try #require(restored.fetch(FetchDescriptor<ListItem>()).first)
        #expect(!ExtensionItemMutation.apply(sent[0].payload, to: reloaded))
        #expect(!reloaded.isChecked)
        #expect(!ExtensionItemMutation.apply(sent[1].payload, to: reloaded))
        #expect(reloaded.checkedAt == nil)
    }

    @Test func independentSourcesKeepTheirOwnSequenceAndPhoneEditsRemainUsable() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        item.list = list
        func toggle(_ source: String, _ sequence: Int64, checked: Bool) -> ToggleQueueItem {
            ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString,
                targetChecked: checked, requestedAt: .now, sourceID: source, sourceSequence: sequence)
        }
        #expect(ExtensionItemMutation.apply(toggle("watch-a", 10, checked: true), to: item))
        item.toggleChecked() // Phone edits do not reset the Watch high-water mark.
        #expect(!item.isChecked)
        #expect(!ExtensionItemMutation.apply(toggle("watch-a", 9, checked: true), to: item))
        #expect(ExtensionItemMutation.apply(toggle("watch-b", 1, checked: true), to: item))
        #expect(ExtensionItemMutation.apply(toggle("watch-a", 11, checked: false), to: item))
        #expect(!item.isChecked)
    }

    @Test func viewerCannotCheckOffThroughAnExtension() {
        let list = ClearList(name: "Shared")
        list.isSharedRemotely = true
        list.shareRole = "viewer"
        let item = ListItem(name: "Milk")
        item.list = list
        let toggle = ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: true, requestedAt: .now)
        #expect(!ExtensionItemMutation.apply(toggle, to: item))
        #expect(!item.isChecked)
    }

    @Test func toggleMustMatchTheOwningList() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        item.list = list
        let toggle = ToggleQueueItem(listID: UUID().uuidString, itemID: item.id.uuidString, targetChecked: true, requestedAt: .now)
        #expect(!ExtensionItemMutation.apply(toggle, to: item))
        #expect(!item.isChecked)
    }

    @Test func checkAndUncheckKeepMetadataConsistent() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk", checkedBy: "Previous shopper")
        item.list = list
        let date = Date(timeIntervalSince1970: 123456)
        #expect(ExtensionItemMutation.apply(ToggleQueueItem(listID: list.id.uuidString.lowercased(), itemID: item.id.uuidString, targetChecked: true, requestedAt: date), to: item))
        #expect(item.isChecked)
        #expect(item.checkedAt == date)
        #expect(item.checkedBy == nil)
        #expect(ExtensionItemMutation.apply(ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: false, requestedAt: date), to: item))
        #expect(!item.isChecked)
        #expect(item.checkedAt == nil)
    }
}
