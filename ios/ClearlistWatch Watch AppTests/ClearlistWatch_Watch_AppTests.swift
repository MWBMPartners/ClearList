//
//  ClearlistWatch_Watch_AppTests.swift
//  ClearlistWatch Watch AppTests
//
//  What the Watch does with the phone's application context and toggle receipts.
//

import Foundation
import Testing
import WatchConnectivity
@testable import ClearlistWatch_Watch_App

// MARK: - Parsing

struct PhoneListsContextTests {
    @Test func aContextWithoutAnAccountScopeIsIgnored() {
        #expect(PhoneListsContext([:]) == nil)
        #expect(PhoneListsContext(["accountScope": 7, "groceryListID": "g"]) == nil)
    }

    @Test func aContextReadsItsScopeListsAndGroceryList() {
        let data = Data([1, 2, 3])
        let context = PhoneListsContext(["accountScope": "acct-a", "lists": data, "groceryListID": "g1"])
        #expect(context?.accountScope == "acct-a")
        #expect(context?.lists == data)
        #expect(context?.groceryListID == "g1")
    }

    @Test func missingOrWronglyTypedFieldsFallBackToEmpty() {
        let context = PhoneListsContext(["accountScope": "", "lists": "not data", "groceryListID": 5])
        #expect(context?.accountScope == "")
        #expect(context?.lists == nil)
        #expect(context?.groceryListID == "")
    }
}

struct PhoneToggleReceiptTests {
    @Test func anAcceptedReceiptNamesTheToggle() {
        let id = UUID()
        let receipt = PhoneToggleReceipt(["type": "queueAccepted", "operationID": id.uuidString, "accountScope": "acct-a"])
        #expect(receipt?.accepted == true)
        #expect(receipt?.operationID == id)
        #expect(receipt?.accountScope == "acct-a")
        #expect(receipt?.message == nil)
    }

    @Test func aRejectedReceiptCarriesTheReason() {
        let id = UUID()
        let receipt = PhoneToggleReceipt(["type": "queueRejected", "operationID": id.uuidString,
                                          "accountScope": "acct-a", "message": "Read-only list"])
        #expect(receipt?.accepted == false)
        #expect(receipt?.operationID == id)
        #expect(receipt?.message == "Read-only list")
    }

    @Test func otherMessagesAreNotReceipts() {
        #expect(PhoneToggleReceipt([:]) == nil)
        #expect(PhoneToggleReceipt(["type": "requestSync"]) == nil)
        #expect(PhoneToggleReceipt(["type": 3]) == nil)
    }

    @Test func anOlderPhoneNamesNoToggle() {
        let receipt = PhoneToggleReceipt(["type": "queueRejected", "operationID": "not-a-uuid"])
        #expect(receipt?.accepted == false)
        #expect(receipt?.operationID == nil)
        #expect(receipt?.accountScope == nil)
    }
}

// MARK: - Applying a context

@MainActor
@Suite(.serialized)
struct WatchContextApplyTests {
    private let directory = FileManager.default.temporaryDirectory
        .appendingPathComponent("watch-tests-\(UUID().uuidString)", isDirectory: true)

    init() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        AppGroupService.inboxDirectoryForTesting = directory
    }

    private func finish() {
        try? AppGroupService.deactivateAccountScope()
        AppGroupService.inboxDirectoryForTesting = nil
        try? FileManager.default.removeItem(at: directory)
    }

    private func list(_ scope: String, checked: Bool) -> WidgetListSnapshot {
        WidgetListSnapshot(id: "L1", name: "Shop", emoji: "🛒", accentColorHex: "#34C759", isPinned: true,
                           items: [WidgetItemSnapshot(id: "I1", name: "Milk", emoji: "🥛", quantity: 1, unit: "",
                                                      isChecked: checked, category: nil)],
                           accountScope: scope, isReadOnly: false)
    }

    private func context(_ scope: String, lists: [WidgetListSnapshot], grocery: String = "L1") throws -> [String: Any] {
        ["accountScope": scope, "lists": try JSONEncoder().encode(lists), "groceryListID": grocery]
    }

    /// Hands the manager a context as WatchConnectivity would, and waits for its main-actor hop.
    private func deliver(_ context: [String: Any], to manager: WatchConnectivityManager,
                         until done: () -> Bool) async {
        manager.session(WCSession.default, didReceiveApplicationContext: context)
        for _ in 0..<100 where !done() { try? await Task.sleep(nanoseconds: 50_000_000) }
    }

    @Test func aContextReplacesTheListsAndGroceryList() async throws {
        defer { finish() }
        let manager = WatchConnectivityManager.shared
        await deliver(try context("acct-a", lists: [list("acct-a", checked: false)]), to: manager) {
            manager.lists.first?.accountScope == "acct-a"
        }
        #expect(manager.lists.map(\.id) == ["L1"])
        #expect(manager.groceryListID == "L1")
        #expect(manager.groceryList?.name == "Shop")
        #expect(manager.lists.first?.items.first?.isChecked == false)
    }

    @Test func anOptimisticToggleSurvivesTheNextContext() async throws {
        defer { finish() }
        let manager = WatchConnectivityManager.shared
        let ready = try context("acct-b", lists: [list("acct-b", checked: false)])
        await deliver(ready, to: manager) { manager.lists.first?.accountScope == "acct-b" }
        // The Watch checked Milk and the phone has not acknowledged it yet.
        try AppGroupService.enqueueOrderedToggle(
            ToggleQueueItem(listID: "L1", itemID: "I1", targetChecked: true, requestedAt: .now), accountScope: "acct-b")
        // The phone's next context still shows Milk unchecked.
        await deliver(ready, to: manager) { manager.lists.first?.items.first?.isChecked == true }
        #expect(manager.lists.first?.items.first?.isChecked == true, "the unacknowledged check stays")
        #expect(try AppGroupService.readToggleQueue(accountScope: "acct-b").count == 1)
    }

    @Test func aContextForAnotherAccountDiscardsTheOldAccountsToggles() async throws {
        defer { finish() }
        let manager = WatchConnectivityManager.shared
        await deliver(try context("acct-c", lists: [list("acct-c", checked: false)]), to: manager) {
            manager.lists.first?.accountScope == "acct-c"
        }
        try AppGroupService.enqueueOrderedToggle(
            ToggleQueueItem(listID: "L1", itemID: "I1", targetChecked: true, requestedAt: .now), accountScope: "acct-c")
        #expect(try AppGroupService.readToggleQueue(accountScope: "acct-c").count == 1)

        await deliver(try context("acct-d", lists: [list("acct-d", checked: false)]), to: manager) {
            manager.lists.first?.accountScope == "acct-d"
        }
        #expect(manager.lists.first?.accountScope == "acct-d")
        #expect(manager.lists.first?.items.first?.isChecked == false, "the old account's check is not shown")
        // Its queue is closed while another account is active; bring it back to see that nothing was left in it.
        #expect(throws: AppGroupInboxError.self) { try AppGroupService.readToggleQueue(accountScope: "acct-c") }
        try AppGroupService.activateAccountScope("acct-c")
        #expect(try AppGroupService.readToggleQueue(accountScope: "acct-c").isEmpty, "and is forgotten")
    }

    @Test func aContextWhoseListsBelongToAnotherScopeIsDropped() async throws {
        defer { finish() }
        let manager = WatchConnectivityManager.shared
        await deliver(try context("acct-e", lists: [list("acct-e", checked: false)]), to: manager) {
            manager.lists.first?.accountScope == "acct-e"
        }
        await deliver(try context("acct-f", lists: [list("acct-other", checked: true)]), to: manager) {
            manager.lists.first?.accountScope != "acct-e"
        }
        #expect(manager.lists.first?.accountScope == "acct-e", "the mismatched context changed nothing")
    }

    @Test func aSignOutContextClearsTheLists() async throws {
        defer { finish() }
        let manager = WatchConnectivityManager.shared
        await deliver(try context("acct-g", lists: [list("acct-g", checked: false)]), to: manager) {
            manager.lists.first?.accountScope == "acct-g"
        }
        await deliver(["accountScope": ""], to: manager) { manager.lists.isEmpty }
        #expect(manager.lists.isEmpty)
        #expect(manager.groceryListID == "")
        #expect(manager.isReadyForChanges == false)
    }
}

// MARK: - Why a list is dimmed

struct WatchListUnavailableNoteTests {
    @Test func aDimmedListSaysWhy() {
        #expect(WatchListDetailView.unavailableNote(ready: true, allowsChanges: true) == nil)
        #expect(WatchListDetailView.unavailableNote(ready: false, allowsChanges: true) == "Waiting for your iPhone.")
        #expect(WatchListDetailView.unavailableNote(ready: true, allowsChanges: false) == "View only.")
        #expect(WatchListDetailView.unavailableNote(ready: false, allowsChanges: false) == "View only.")
    }
}
