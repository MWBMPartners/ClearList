//
//  CompanionReviewTests.swift
//  ClearlistTests
//
//  The Chores widget's approvals (docs/widgets/DESIGN.md W17 to W19) against a fake `ReviewBackend`: success, the offline
//  queue and its drain, 401, 42501 and other errors, the notices, the optimistic snapshot and its revert, and the
//  extension's fallback that queues without a session. No network. Android ports each under the same name
//  (`CompanionReviewsTest`).
//

import Foundation
import Testing
@testable import Clearlist

private let listID = "00000000-0000-4000-a000-0000000000a1"
private let milk = "00000000-0000-4000-a000-0000000000b1"
private let eggs = "00000000-0000-4000-a000-0000000000b2"
private let bread = "00000000-0000-4000-a000-0000000000b3"
private let someTime = Date(timeIntervalSince1970: 1_800_000_000)

@MainActor
private final class FakeReviewBackend: ReviewBackend {
    var hasSession = true
    var result: Result<GroupWire.ReviewReply, Error> = .success(GroupWire.ReviewReply(confirmed: [milk]))
    var delay: Duration?
    var calls: [(list: UUID, items: [UUID], action: GroupWire.ReviewAction)] = []
    var refreshed: [UUID] = []

    func review(listID: UUID, items: [UUID], action: GroupWire.ReviewAction) async throws -> GroupWire.ReviewReply {
        calls.append((listID, items, action))
        if let delay { try await Task.sleep(for: delay) }
        return try result.get()
    }

    func didReview(listID: UUID, handled: Int) async { refreshed.append(listID) }
}

/// A shared chores list the person runs, with two waiting ticks and one open item, on the sandboxed App Group.
@MainActor
private struct Rig {
    let sandbox: IntentSandbox
    let backend = FakeReviewBackend()
    let scope = IntentSandbox.scope

    init(admin: Bool = true) throws {
        sandbox = try IntentSandbox()
        UserDefaults(suiteName: AppGroup.identifier)?.removeObject(forKey: "clearlist.widgetNotices")
        func item(_ id: String, _ name: String, pending: Bool) -> WidgetItemSnapshot {
            var item = WidgetItemSnapshot(id: id, name: name, emoji: "🧹", quantity: 1, unit: "each", isChecked: false,
                                          isPending: pending ? true : nil, tick: pending ? "pending" : "allowed")
            if pending { item.pendingBy = "Mia"; item.pendingAt = someTime }
            return item
        }
        var list = IntentSandbox.list("Home chores", id: listID, items: [item(milk, "Bins", pending: true), item(eggs, "Dishes", pending: true),
                                                                          item(bread, "Plants", pending: false)])
        list.isAdmin = admin; list.isShared = true; list.needsApproval = true; list.canAdd = true
        sandbox.store([list])
    }

    func close() {
        UserDefaults(suiteName: AppGroup.identifier)?.removeObject(forKey: "clearlist.widgetNotices")
        sandbox.restore()
    }

    var items: [WidgetItemSnapshot] { AppGroupService.readWidgetData().first?.items ?? [] }
    func item(_ id: String) -> WidgetItemSnapshot? { items.first { $0.id == id } }
    var notice: String? { CompanionReviewSupport.liveNotice(at: .now, in: AppGroupService.readWidgetNotices()) }
    var queue: [ReviewQueueItem] { ((try? AppGroupService.readReviewQueue(accountScope: scope)) ?? []).map(\.payload) }

    func perform(_ ids: [String] = [milk], timeout: Duration = .seconds(5)) async -> CompanionReview.Outcome {
        await CompanionReview.perform(listID: listID, itemIDs: ids, accountScope: scope, backend: backend, timeout: timeout)
    }
}

@MainActor
@Suite(.serialized, .appGroupExclusive) struct CompanionReviewTests {

    // MARK: Success

    @Test func anApprovalShowsAtOnceAndTheServerIsAskedToConfirm() async throws {
        let rig = try Rig(); defer { rig.close() }
        let outcome = await rig.perform()
        #expect(outcome == .approved)
        #expect(rig.backend.calls.count == 1 && rig.backend.calls[0].action == .confirm)
        #expect(rig.backend.calls[0].list == UUID(uuidString: listID) && rig.backend.calls[0].items == [UUID(uuidString: milk)!])
        let done = try #require(rig.item(milk))
        #expect(done.isChecked && done.isPending == nil && done.pendingBy == nil && done.pendingAt == nil && done.tick == "allowed")
        // The other waiting tick and the open item are untouched.
        #expect(rig.item(eggs)?.isPending == true && rig.item(bread)?.isChecked == false)
        #expect(rig.backend.refreshed == [UUID(uuidString: listID)!])
        #expect(rig.queue.isEmpty && rig.notice == nil)
    }

    @Test func aLaterSuccessClearsTheEarlierNotice() async throws {
        let rig = try Rig(); defer { rig.close() }
        CompanionReviewSupport.writeNotice(CompanionReviewSupport.failedNotice, accountScope: rig.scope)
        #expect(rig.notice == CompanionReviewSupport.failedNotice)
        _ = await rig.perform()
        #expect(rig.notice == nil)
    }

    // MARK: Failures

    @Test func noNetworkQueuesTheReviewAndKeepsTheApproval() async throws {
        let rig = try Rig(); defer { rig.close() }
        rig.backend.result = .failure(URLError(.notConnectedToInternet))
        #expect(await rig.perform([milk, eggs]) == .queued)
        #expect(rig.queue.count == 1 && rig.queue[0].listID == listID && rig.queue[0].itemIDs == [milk, eggs] && rig.queue[0].action == "confirm")
        #expect(rig.item(milk)?.isChecked == true && rig.item(eggs)?.isChecked == true)
        #expect(rig.notice == nil)
    }

    @Test func noAnswerWithinTheLimitQueuesIt() async throws {
        let rig = try Rig(); defer { rig.close() }
        rig.backend.delay = .seconds(2)
        #expect(await rig.perform(timeout: .milliseconds(50)) == .queued)
        #expect(rig.queue.count == 1 && rig.item(milk)?.isChecked == true)
    }

    @Test func aSignedOutServerRevertsAndAsksToSignIn() async throws {
        let rig = try Rig(); defer { rig.close() }
        rig.backend.result = .failure(SupabaseError.httpError(statusCode: 401, message: "JWT expired"))
        #expect(await rig.perform() == .refused(notice: "Sign in to ClearList to approve."))
        #expect(rig.item(milk)?.isPending == true && rig.item(milk)?.isChecked == false && rig.item(milk)?.pendingBy == "Mia")
        #expect(rig.notice == "Sign in to ClearList to approve." && rig.queue.isEmpty)
    }

    @Test func noSessionRevertsAndAsksToSignInWithoutCalling() async throws {
        let rig = try Rig(); defer { rig.close() }
        rig.backend.hasSession = false
        #expect(await rig.perform() == .refused(notice: "Sign in to ClearList to approve."))
        #expect(rig.backend.calls.isEmpty && rig.item(milk)?.isPending == true)
    }

    @Test func notAdminOnTheServerRevertsAndSaysSo() async throws {
        let rig = try Rig(); defer { rig.close() }
        rig.backend.result = .failure(GroupError(refusal: .notAdmin))
        #expect(await rig.perform() == .refused(notice: "You can't approve ticks on Home chores any more."))
        #expect(rig.item(milk)?.isPending == true && rig.notice == "You can't approve ticks on Home chores any more.")
    }

    @Test func anyOtherErrorRevertsWithTheGenericLine() async throws {
        let rig = try Rig(); defer { rig.close() }
        rig.backend.result = .failure(SupabaseError.decodingFailed("x"))
        #expect(await rig.perform() == .refused(notice: "Couldn't approve. Open ClearList to try again."))
        #expect(rig.item(milk)?.isPending == true && rig.queue.isEmpty)
    }

    @Test func aSnapshotWithoutAdminRightsStopsBeforeAnyCall() async throws {
        let rig = try Rig(admin: false); defer { rig.close() }
        #expect(await rig.perform() == .refused(notice: "You can't approve ticks on Home chores any more."))
        #expect(rig.backend.calls.isEmpty && rig.item(milk)?.isPending == true && rig.item(milk)?.isChecked == false)
    }

    @Test func anUnknownListStopsWithoutAName() async throws {
        let rig = try Rig(); defer { rig.close() }
        let outcome = await CompanionReview.perform(listID: "00000000-0000-4000-a000-0000000000ff", itemIDs: [milk],
                                                    accountScope: rig.scope, backend: rig.backend)
        #expect(outcome == .refused(notice: "You can't approve ticks on this list any more."))
        #expect(rig.backend.calls.isEmpty)
    }

    // MARK: Draining the queue

    @Test func theQueueDrainsInOrderAndAcknowledgesWhatWasSent() async throws {
        let rig = try Rig(); defer { rig.close() }
        try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: [milk], action: "confirm", requestedAt: someTime), accountScope: rig.scope)
        try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: [eggs], action: "reject", requestedAt: someTime), accountScope: rig.scope)
        await CompanionReview.drain(accountScope: rig.scope, backend: rig.backend)
        #expect(rig.backend.calls.map(\.action) == [.confirm, .reject])
        #expect(rig.queue.isEmpty)
    }

    @Test func aNetworkErrorKeepsTheRestOfTheQueue() async throws {
        let rig = try Rig(); defer { rig.close() }
        try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: [milk], action: "confirm", requestedAt: someTime), accountScope: rig.scope)
        try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: [eggs], action: "confirm", requestedAt: someTime), accountScope: rig.scope)
        rig.backend.result = .failure(URLError(.timedOut))
        await CompanionReview.drain(accountScope: rig.scope, backend: rig.backend)
        #expect(rig.backend.calls.count == 1, "It stops at the first network error")
        #expect(rig.queue.count == 2)
    }

    @Test func aDefiniteRefusalAcknowledgesItAndWritesANotice() async throws {
        let rig = try Rig(); defer { rig.close() }
        try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: [milk], action: "confirm", requestedAt: someTime), accountScope: rig.scope)
        rig.backend.result = .failure(GroupError(refusal: .forbidden))
        await CompanionReview.drain(accountScope: rig.scope, backend: rig.backend)
        #expect(rig.queue.isEmpty)
        #expect(rig.notice == "You can't approve ticks on Home chores any more.")
    }

    @Test func aSignedOutDrainChangesNothing() async throws {
        let rig = try Rig(); defer { rig.close() }
        try AppGroupService.enqueueReview(ReviewQueueItem(listID: listID, itemIDs: [milk], action: "confirm", requestedAt: someTime), accountScope: rig.scope)
        rig.backend.hasSession = false
        await CompanionReview.drain(accountScope: rig.scope, backend: rig.backend)
        #expect(rig.backend.calls.isEmpty && rig.queue.count == 1)
    }

    // MARK: The extension's fallback (no conformance, no session)

    @Test func theExtensionQueuesShowsAndNeverCallsTheServer() async throws {
        let rig = try Rig(); defer { rig.close() }
        CompanionReviewSupport.queueFromExtension(listID: listID, itemIDs: [milk], accountScope: rig.scope, now: someTime)
        #expect(rig.queue == [ReviewQueueItem(listID: listID, itemIDs: [milk], action: "confirm", requestedAt: someTime)])
        #expect(rig.item(milk)?.isChecked == true && rig.item(milk)?.isPending == nil)
        #expect(rig.backend.calls.isEmpty)
    }

    @Test func theExtensionQueuesNothingForAListThePersonDoesNotRun() async throws {
        let rig = try Rig(admin: false); defer { rig.close() }
        CompanionReviewSupport.queueFromExtension(listID: listID, itemIDs: [milk], accountScope: rig.scope)
        #expect(rig.queue.isEmpty && rig.item(milk)?.isPending == true)
    }

    @Test func aRefreshFromTheStoreKeepsAQueuedApprovalShown() async throws {
        let rig = try Rig(); defer { rig.close() }
        let fromStore = AppGroupService.readWidgetData()
        let queued = [ReviewQueueItem(listID: listID.uppercased(), itemIDs: [milk.uppercased()], action: "confirm", requestedAt: someTime)]
        let shown = CompanionReviewSupport.overlay(fromStore, queue: queued)
        #expect(shown[0].items.first { $0.id == milk }?.isChecked == true && shown[0].items.first { $0.id == eggs }?.isPending == true)
        #expect(CompanionReviewSupport.overlay(fromStore, queue: []) == fromStore)
    }

    // MARK: Pieces

    @Test func itemIdsAreLowercaseValidUniqueAndCapped() {
        #expect(CompanionReviewSupport.parse("\(milk.uppercased()), \(milk) ,nope,,\(eggs)") == [milk, eggs])
        let many = (0..<80).map { _ in UUID().uuidString }.joined(separator: ",")
        #expect(CompanionReviewSupport.parse(many).count == 50)
        #expect(CompanionReviewSupport.parse("").isEmpty)
    }

    @Test func noticesExpireAndTheNewestWins() {
        let now = someTime
        let notices = [WidgetNotice(kind: "chores", text: "old", until: now.addingTimeInterval(-1)),
                       WidgetNotice(kind: "chores", text: "first", until: now.addingTimeInterval(60)),
                       WidgetNotice(kind: "other", text: "elsewhere", until: now.addingTimeInterval(60)),
                       WidgetNotice(kind: "chores", text: "second", until: now.addingTimeInterval(120))]
        #expect(CompanionReviewSupport.liveNotice(at: now, in: notices) == "second")
        #expect(CompanionReviewSupport.liveNotice(at: now.addingTimeInterval(300), in: notices) == nil)
    }

    @Test func failuresAreSortedTheWayW18SaysTheyAre() {
        #expect(CompanionReviewFailure.classify(URLError(.notConnectedToInternet)) == .network)
        #expect(CompanionReviewFailure.classify(CompanionReview.Timeout()) == .network)
        #expect(CompanionReviewFailure.classify(SupabaseError.notAuthenticated) == .signedOut)
        #expect(CompanionReviewFailure.classify(SupabaseError.httpError(statusCode: 401, message: "")) == .signedOut)
        #expect(CompanionReviewFailure.classify(GroupError(refusal: .other(401))) == .signedOut)
        #expect(CompanionReviewFailure.classify(GroupError(refusal: .notAdmin)) == .refused)
        #expect(CompanionReviewFailure.classify(GroupError(refusal: .forbidden)) == .refused)
        #expect(CompanionReviewFailure.classify(GroupError(refusal: .other(403))) == .refused)
        #expect(CompanionReviewFailure.classify(SupabaseError.httpError(statusCode: 400, message: "")) == .refused)
        #expect(CompanionReviewFailure.classify(GroupError(refusal: .other(503))) == .network)
        #expect(CompanionReviewFailure.classify(SupabaseError.decodingFailed("x")) == .other)
    }
}
