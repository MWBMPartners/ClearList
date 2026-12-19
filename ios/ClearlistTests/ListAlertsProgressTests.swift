//
//  ListAlertsProgressTests.swift
//  ClearlistTests
//
//  The Live Activity progress reporter (docs/widgets/DESIGN.md W28, §6.5): `ListAlerts.listChanged` asks list-notify
//  for kind `progress`, with no item ids, 3 s after the last local edit of a list. It is never saved, a 429 is retried
//  once after min(retryAfter, 10) s, and every other reply or error is dropped.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ListAlertsProgressTests {
    @MainActor
    private final class StubBackend: ListAlertsBackend {
        var isAuthenticated = true
        var accountScope = "account-1"
        var unsent = false
        var replies: [(status: Int, data: Data)] = []
        var fails = false
        private(set) var notified: [(listID: UUID, kind: String, itemIDs: [UUID])] = []
        func registerPushDevice(token: String, environment: String, key: String?) async throws {}
        func unregisterPushDevice(token: String) async throws {}
        func notifyList(listID: UUID, kind: String, itemIDs: [UUID]) async throws -> (status: Int, data: Data) {
            notified.append((listID, kind, itemIDs))
            try? await Task.sleep(for: .milliseconds(2))
            if fails { throw URLError(.notConnectedToInternet) }
            return replies.isEmpty ? (200, Data()) : replies.removeFirst()
        }
        func hasUnsentItems(in listID: UUID) -> Bool { unsent }
    }

    /// Records every wait; by default a wait passes at once, with `hold` it lasts until `release()` or cancellation.
    private final class Waits: @unchecked Sendable {
        private let lock = NSLock()
        private var seconds: [Int64] = []
        private var held: Bool
        init(hold: Bool = false) { held = hold }
        var recorded: [Int64] { lock.withLock { seconds } }
        func release() { lock.withLock { held = false } }
        func wait(_ delay: Duration) async {
            lock.withLock { seconds.append(delay.components.seconds) }
            while lock.withLock({ held }) && !Task.isCancelled { try? await Task.sleep(for: .milliseconds(2)) }
        }
    }

    private func make(_ backend: StubBackend, _ waits: Waits) -> (ListAlerts, UserDefaults) {
        let name = "ListAlertsProgressTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        return (ListAlerts(defaults: defaults, backend: backend, keyRing: PushKeyRing.isolated(),
                           sleep: { await waits.wait($0) }), defaults)
    }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test func theLimitsAreTheDesigns() {
        #expect(ListProgressTiming.debounce == .seconds(3))
        #expect(ListProgressTiming.minimumGap == .seconds(5))
        #expect(ListProgressTiming.retryCap == 10)
    }

    @Test func aBurstOfEditsSendsOneProgressReportWithNoItemIDs() async {
        let backend = StubBackend(), waits = Waits(hold: true)
        let (alerts, _) = make(backend, waits)
        let list = UUID()
        alerts.listChanged(listID: list)
        alerts.listChanged(listID: list)
        alerts.listChanged(listID: list)
        await until { waits.recorded.count == 3 }
        #expect(backend.notified.isEmpty, "nothing is sent while the debounce is open")
        waits.release()
        await until { !backend.notified.isEmpty }
        try? await Task.sleep(for: .milliseconds(50))
        #expect(backend.notified.count == 1)
        #expect(backend.notified.first?.kind == "progress")
        #expect(backend.notified.first?.listID == list)
        #expect(backend.notified.first?.itemIDs.isEmpty == true)
        #expect(waits.recorded.allSatisfy { $0 == 3 })
    }

    @Test func eachListHasItsOwnReport() async {
        let backend = StubBackend(), waits = Waits()
        let (alerts, _) = make(backend, waits)
        let a = UUID(), b = UUID()
        alerts.listChanged(listID: a)
        alerts.listChanged(listID: b)
        await until { backend.notified.count == 2 }
        #expect(Set(backend.notified.map(\.listID)) == [a, b])
    }

    @Test func aSignedOutDeviceReportsNothingAndNothingIsSaved() async {
        let backend = StubBackend(), waits = Waits()
        backend.isAuthenticated = false
        let (alerts, defaults) = make(backend, waits)
        alerts.listChanged(listID: UUID())
        try? await Task.sleep(for: .milliseconds(50))
        #expect(backend.notified.isEmpty)
        #expect(waits.recorded.isEmpty)
        #expect(defaults.data(forKey: "clearlist.listAlerts.pending") == nil)
    }

    @Test func aReportIsNeverPersistedAndLeavesNothingWaiting() async {
        let backend = StubBackend(), waits = Waits(hold: true)
        let (alerts, defaults) = make(backend, waits)
        alerts.listChanged(listID: UUID())
        await until { waits.recorded.count == 1 }
        #expect(alerts.waiting.isEmpty)
        #expect(defaults.data(forKey: "clearlist.listAlerts.pending") == nil)
        waits.release()
    }

    @Test func aTooSoonReplyIsRetriedOnceAfterTheServersWaitCappedAtTen() async {
        let backend = StubBackend(), waits = Waits()
        backend.replies = [(429, Data(#"{"retryAfter":30}"#.utf8)), (429, Data(#"{"retryAfter":30}"#.utf8))]
        let (alerts, _) = make(backend, waits)
        alerts.listChanged(listID: UUID())
        await until { backend.notified.count == 2 }
        try? await Task.sleep(for: .milliseconds(80))
        #expect(backend.notified.count == 2, "a second 429 is not retried")
        #expect(waits.recorded == [3, 10])
    }

    @Test func aShortRetryAfterIsKept() async {
        let backend = StubBackend(), waits = Waits()
        backend.replies = [(429, Data(#"{"retryAfter":4}"#.utf8))]
        let (alerts, _) = make(backend, waits)
        alerts.listChanged(listID: UUID())
        await until { backend.notified.count == 2 }
        #expect(waits.recorded == [3, 4])
    }

    @Test func everyOtherReplyAndAnyNetworkErrorIsDropped() async {
        for status in [400, 401, 403, 404, 500, 503] {
            let backend = StubBackend(), waits = Waits()
            backend.replies = [(status, Data())]
            let (alerts, _) = make(backend, waits)
            alerts.listChanged(listID: UUID())
            await until { backend.notified.count == 1 }
            try? await Task.sleep(for: .milliseconds(40))
            #expect(backend.notified.count == 1, "\(status) is not retried")
            #expect(waits.recorded == [3], "\(status)")
        }
        let backend = StubBackend(), waits = Waits()
        backend.fails = true
        let (alerts, _) = make(backend, waits)
        alerts.listChanged(listID: UUID())
        await until { backend.notified.count == 1 }
        try? await Task.sleep(for: .milliseconds(40))
        #expect(backend.notified.count == 1)
    }

    @Test func theListsOwnEditsAreAllowedToUploadFirstButNotForever() async {
        let backend = StubBackend(), waits = Waits()
        backend.unsent = true
        let (alerts, _) = make(backend, waits)
        alerts.listChanged(listID: UUID())
        await until { !backend.notified.isEmpty }
        // The first wait, then four more debounces while the edits were still uploading; then it sends anyway.
        #expect(waits.recorded == [3, 3, 3, 3, 3])
        #expect(backend.notified.count == 1)
    }

    @Test func aSecondReportWaitsOutTheFiveSecondGap() async {
        let backend = StubBackend(), waits = Waits()
        let (alerts, _) = make(backend, waits)
        let list = UUID()
        alerts.listChanged(listID: list)
        await until { backend.notified.count == 1 }
        alerts.listChanged(listID: list)
        await until { waits.recorded.count == 2 }
        // Sent a moment ago, so the next wait is the rest of the 5 s gap, not the 3 s debounce.
        #expect(waits.recorded[1] >= 4 && waits.recorded[1] <= 5)
    }
}
