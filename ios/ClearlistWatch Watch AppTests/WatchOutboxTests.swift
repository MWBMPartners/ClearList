//
//  WatchOutboxTests.swift
//  ClearlistWatch Watch AppTests
//
//  The Watch's outbox (docs/widgets/DESIGN.md W32, W33): the three kinds, the messages built from them, what the
//  phone's answers do, and what waits while the phone is out of reach (S57).
//

import Foundation
import Testing
import WatchConnectivity
@testable import ClearlistWatch_Watch_App

@MainActor
@Suite(.serialized)
struct WatchOutboxTests {
    /// The manager with `lists` applied for `scope`.
    private func ready(_ scope: String, _ lists: [WidgetListSnapshot], outbox: WatchTestOutbox) async throws -> WatchConnectivityManager {
        let manager = WatchConnectivityManager.shared
        await outbox.deliver(try WatchFixtures.context(scope, lists: lists, version: 2), to: manager) {
            manager.lists.first?.accountScope == scope
        }
        return manager
    }

    private func receipt(_ type: String, _ id: UUID, _ scope: String, message: String? = nil) -> [String: Any] {
        var reply: [String: Any] = ["type": type, "operationID": id.uuidString, "accountScope": scope]
        if let message { reply["message"] = message }
        return reply
    }

    private func settle(_ manager: WatchConnectivityManager, until done: () -> Bool) async {
        for _ in 0..<100 where !done() { try? await Task.sleep(nanoseconds: 50_000_000) }
    }

    // MARK: Adding

    @Test func anAddIsQueuedOncePerNameAndWaitsOffline() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-add", [WatchFixtures.list(scope: "acct-add", items: [])], outbox: outbox)
        #expect(manager.add(listID: "L1", text: "eggs, bread and butter") == 3)
        let queued = try AppGroupService.readWatchAddQueue(accountScope: "acct-add")
        #expect(queued.map(\.payload.text) == ["eggs", "bread", "butter"])
        #expect(queued.allSatisfy { $0.payload.listID == "L1" })
        #expect(manager.waitingCount == 3, "the list says how many wait to send")

        // The session isn't activated here (no phone), so nothing was sent and everything is still queued.
        let messages = try WatchOutbox.messages(scope: "acct-add")
        #expect(messages.map(\.kind) == [.add, .add, .add])
        let payload = try #require(messages.first?.payload)
        #expect(payload["type"] as? String == "add")
        #expect(payload["listID"] as? String == "L1")
        #expect(payload["text"] as? String == "eggs")
        #expect(payload["accountScope"] as? String == "acct-add")
        #expect(payload["operationID"] as? String == messages.first?.id.uuidString)
    }

    @Test func aListThatForbidsAddingQueuesNothing() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let closed = WatchFixtures.list(scope: "acct-closed", items: [], canAdd: false)
        let manager = try await ready("acct-closed", [closed], outbox: outbox)
        #expect(manager.add(listID: "L1", text: "eggs") == 0)
        #expect(try AppGroupService.readWatchAddQueue(accountScope: "acct-closed").isEmpty)
        #expect(manager.syncError != nil)
        manager.syncError = nil
    }

    @Test func aListFromAnOlderPhoneCannotBeAddedTo() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let old = WatchFixtures.list(scope: "acct-old", items: [], canAdd: nil)
        let manager = try await ready("acct-old", [old], outbox: outbox)
        #expect(WatchTick.canAdd(old) == false, "an older phone wouldn't read an add")
        #expect(manager.add(listID: "L1", text: "eggs") == 0)
        manager.syncError = nil
    }

    @Test func anAcceptedAddLeavesTheQueue() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-acc", [WatchFixtures.list(scope: "acct-acc", items: [])], outbox: outbox)
        manager.add(listID: "L1", text: "eggs")
        let id = try #require(try AppGroupService.readWatchAddQueue(accountScope: "acct-acc").first?.id)
        await outbox.deliverUserInfo(receipt("queueAccepted", id, "acct-acc"), to: manager) { manager.waitingCount == 0 }
        #expect(try AppGroupService.readWatchAddQueue(accountScope: "acct-acc").isEmpty)
        #expect(manager.waitingCount == 0)
    }

    @Test func aRefusedAddIsDroppedWithTheReason() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-ref", [WatchFixtures.list(scope: "acct-ref", items: [])], outbox: outbox)
        manager.add(listID: "L1", text: "eggs")
        let id = try #require(try AppGroupService.readWatchAddQueue(accountScope: "acct-ref").first?.id)
        let before = manager.rejections
        await outbox.deliverUserInfo(receipt("queueRejected", id, "acct-ref", message: "Only admins can add items to this list."),
                                     to: manager) { manager.waitingCount == 0 }
        #expect(try AppGroupService.readWatchAddQueue(accountScope: "acct-ref").isEmpty, "it would be refused every time")
        #expect(manager.syncError == "Only admins can add items to this list.")
        #expect(manager.rejections == before + 1)
        manager.syncError = nil
    }

    // MARK: Reviewing

    private func approvalList(_ scope: String) -> WidgetListSnapshot {
        WatchFixtures.list(scope: scope, items: [
            WatchFixtures.item("I1", "Tidy room", pending: true, by: "Sam Jones", pendingAt: .now.addingTimeInterval(-60)),
            WatchFixtures.item("I2", "Dishes", pending: true, by: "Alex", pendingAt: .now.addingTimeInterval(-30)),
        ], admin: true, approval: true, shared: true)
    }

    @Test func anApprovalLeavesAtOnceAndIsQueuedForThePhone() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-rev", [approvalList("acct-rev")], outbox: outbox)
        manager.review(listID: "L1", itemIDs: ["I1"], action: "confirm")
        let first = try #require(manager.lists.first?.items.first)
        #expect(first.isChecked && first.isPending == nil, "ticked now, no longer waiting")

        let messages = try WatchOutbox.messages(scope: "acct-rev")
        #expect(messages.map(\.kind) == [.review])
        let payload = try #require(messages.first?.payload)
        #expect(payload["type"] as? String == "review")
        #expect(payload["action"] as? String == "confirm")
        #expect(payload["itemIDs"] as? [String] == ["i1"])
        #expect(payload["listID"] as? String == "l1")
        #expect(ChoresModel.make(lists: manager.lists, mode: .toApprove, now: .now).approvals.map(\.item.id) == ["I2"])
    }

    @Test func aQueuedApprovalStaysShownWhenTheNextContextStillListsItAsWaiting() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let list = approvalList("acct-rev2")
        let manager = try await ready("acct-rev2", [list], outbox: outbox)
        manager.review(listID: "L1", itemIDs: ["I1"], action: "reject")
        await outbox.deliver(try WatchFixtures.context("acct-rev2", lists: [list], version: 2), to: manager) { false }
        let first = try #require(manager.lists.first?.items.first)
        #expect(first.isPending == nil && !first.isChecked, "rejected: back to unticked, no longer waiting")
    }

    @Test func aRefusedReviewComesBackWithTheReason() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-rev3", [approvalList("acct-rev3")], outbox: outbox)
        manager.review(listID: "L1", itemIDs: ["I1"], action: "confirm")
        let id = try #require(try AppGroupService.readWatchReviewQueue(accountScope: "acct-rev3").first?.id)
        await outbox.deliverUserInfo(receipt("queueRejected", id, "acct-rev3", message: "You can't approve ticks on Chores any more."),
                                     to: manager) { manager.lists.first?.items.first?.isPending == true }
        let first = try #require(manager.lists.first?.items.first)
        #expect(first.isPending == true && !first.isChecked, "the row is back")
        #expect(try AppGroupService.readWatchReviewQueue(accountScope: "acct-rev3").isEmpty)
        #expect(manager.syncError == "You can't approve ticks on Chores any more.")
        manager.syncError = nil
    }

    @Test func anAcceptedReviewLeavesTheQueueAndStaysDone() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-rev4", [approvalList("acct-rev4")], outbox: outbox)
        manager.review(listID: "L1", itemIDs: ["I2"], action: "confirm")
        let id = try #require(try AppGroupService.readWatchReviewQueue(accountScope: "acct-rev4").first?.id)
        await outbox.deliverUserInfo(receipt("queueAccepted", id, "acct-rev4"), to: manager) {
            ((try? AppGroupService.readWatchReviewQueue(accountScope: "acct-rev4")) ?? []).isEmpty
        }
        #expect(try AppGroupService.readWatchReviewQueue(accountScope: "acct-rev4").isEmpty)
        #expect(manager.lists.first?.items.last?.isChecked == true)
    }

    @Test func aMemberCannotReview() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        var list = approvalList("acct-rev5")
        list.isAdmin = false
        let manager = try await ready("acct-rev5", [list], outbox: outbox)
        manager.review(listID: "L1", itemIDs: ["I1"], action: "confirm")
        #expect(try AppGroupService.readWatchReviewQueue(accountScope: "acct-rev5").isEmpty)
        #expect(manager.lists.first?.items.first?.isPending == true)
        manager.syncError = nil
    }

    // MARK: Ticking

    @Test func aTickTheRulesHoldForApprovalShowsTheClockAtOnce() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let child = WatchFixtures.list(scope: "acct-kid", items: [WatchFixtures.item("I1", "Tidy room", tick: "pending")],
                                       approval: true, shared: true)
        let manager = try await ready("acct-kid", [child], outbox: outbox)
        manager.toggleItem(listID: "L1", itemID: "I1", currentlyChecked: false)
        let item = try #require(manager.lists.first?.items.first)
        #expect(item.isPending == true && item.pendingMine == true && !item.isChecked, "waiting, not ticked")
        // The next context from the phone still shows it unticked, and the queued tick keeps it waiting.
        await outbox.deliver(try WatchFixtures.context("acct-kid", lists: [child], version: 2), to: manager) { false }
        #expect(manager.lists.first?.items.first?.isPending == true)
        #expect(ListWidgetModel.left(try #require(manager.lists.first)) == 1, "a waiting tick still counts as left")
    }

    @Test func anAllowedTickShowsTicked() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-tk", [WatchFixtures.list(scope: "acct-tk", items: [WatchFixtures.item("I1")])], outbox: outbox)
        manager.toggleItem(listID: "L1", itemID: "I1", currentlyChecked: false)
        #expect(manager.lists.first?.items.first?.isChecked == true)
        #expect(try WatchOutbox.messages(scope: "acct-tk").map(\.kind) == [.toggle])
    }

    // MARK: Every kind together

    @Test func theOutboxKeepsEveryKindAndForgetsOtherAccounts() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let list = WatchFixtures.list(scope: "acct-all", items: [WatchFixtures.item("I1"),
            WatchFixtures.item("I2", pending: true, by: "Sam")], admin: true, approval: true, shared: true)
        let manager = try await ready("acct-all", [list], outbox: outbox)
        manager.toggleItem(listID: "L1", itemID: "I1", currentlyChecked: false)
        manager.add(listID: "L1", text: "eggs")
        manager.review(listID: "L1", itemIDs: ["I2"], action: "confirm")
        #expect(try WatchOutbox.messages(scope: "acct-all").map(\.kind) == [.toggle, .add, .review])

        let other = WatchFixtures.list(scope: "acct-all-2", items: [WatchFixtures.item("I1")])
        await outbox.deliver(try WatchFixtures.context("acct-all-2", lists: [other], version: 2), to: manager) {
            manager.lists.first?.accountScope == "acct-all-2"
        }
        #expect(try WatchOutbox.messages(scope: "acct-all-2").isEmpty, "the old account's operations can never be accepted")
        try AppGroupService.activateAccountScope("acct-all")
        #expect(try WatchOutbox.messages(scope: "acct-all").isEmpty)
    }

    @Test func aReceiptClearsWhicheverKindItNames() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = try await ready("acct-rc", [WatchFixtures.list(scope: "acct-rc", items: [WatchFixtures.item("I1")])], outbox: outbox)
        manager.toggleItem(listID: "L1", itemID: "I1", currentlyChecked: false)
        manager.add(listID: "L1", text: "eggs")
        let messages = try WatchOutbox.messages(scope: "acct-rc")
        #expect(WatchOutbox.kind(of: messages[0].id, scope: "acct-rc") == .toggle)
        #expect(WatchOutbox.kind(of: messages[1].id, scope: "acct-rc") == .add)
        await outbox.deliverUserInfo(receipt("queueAccepted", messages[1].id, "acct-rc"), to: manager) {
            (try? WatchOutbox.messages(scope: "acct-rc").count) == 1
        }
        #expect(try WatchOutbox.messages(scope: "acct-rc").map(\.kind) == [.toggle])
    }
}
