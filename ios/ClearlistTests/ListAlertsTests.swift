//
//  ListAlertsTests.swift
//  ClearlistTests
//
//  Shared-list push alerts: what each list-notify reply means for a waiting
//  batch, the device token's form, and batches surviving a relaunch.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ListAlertsTests {
    private func defaults() -> UserDefaults {
        let name = "ListAlertsTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        return defaults
    }

    @Test func repliesDecideWhetherABatchIsDoneRetriedDroppedOrKept() {
        #expect(ListAlerts.outcome(status: 200, data: Data(#"{"sent":2}"#.utf8)) == .done)
        #expect(ListAlerts.outcome(status: 429, data: Data(#"{"retryAfter":42}"#.utf8)) == .retry(after: 43))
        #expect(ListAlerts.outcome(status: 429, data: Data()) == .retry(after: 61))
        #expect(ListAlerts.outcome(status: 429, data: Data(#"{"retryAfter":-5}"#.utf8)) == .retry(after: 2))
        #expect(ListAlerts.outcome(status: 429, data: Data(#"{"retryAfter":99999}"#.utf8)) == .retry(after: 601))
        for status in [400, 401, 403, 404, 503] {
            #expect(ListAlerts.outcome(status: status, data: Data()) == .drop, "\(status)")
        }
        for status in [500, 502, 504] {
            #expect(ListAlerts.outcome(status: status, data: Data()) == .keep, "\(status)")
        }
    }

    @Test func deviceTokensAreLowercaseHex() {
        #expect(ListAlerts.hex(Data([0x00, 0xAB, 0x0F, 0xFF])) == "00ab0fff")
        #expect(ListAlerts.hex(Data()) == "")
    }

    @Test func waitingBatchesSurviveARelaunch() throws {
        let store = defaults()
        let list = UUID(), other = UUID(), item = UUID()
        var waiting = ListAlerts.Pending(scope: "account-1")
        waiting.collected = [list]
        waiting.given = [other: [item]]
        store.set(try JSONEncoder().encode(waiting), forKey: "clearlist.listAlerts.pending")
        let alerts = ListAlerts(defaults: store)
        #expect(alerts.waiting == waiting)
        let reports = alerts.waiting.reports.map { "\($0.kind.rawValue):\($0.listID)" }.sorted()
        #expect(reports == ["collected:\(list)", "given:\(other)"].sorted())
        // Nothing saved, or something unreadable: nothing waiting.
        #expect(ListAlerts(defaults: defaults()).waiting.isEmpty)
        let corrupt = defaults()
        corrupt.set(Data("not json".utf8), forKey: "clearlist.listAlerts.pending")
        #expect(ListAlerts(defaults: corrupt).waiting.isEmpty)
    }

    @Test func signedOutDevicesCollectNothing() {
        let alerts = ListAlerts(defaults: defaults())
        alerts.itemCollected(in: UUID(), listIsDone: false)
        alerts.itemGiven(UUID(), in: UUID())
        #expect(alerts.waiting.isEmpty)
    }

    @Test func prefsDecodeTheServersShape() throws {
        let prefs = try JSONDecoder().decode(ListAlertPrefs.self, from: Data(#"{"itemsGiven":false,"itemsCollected":true}"#.utf8))
        #expect(prefs == ListAlertPrefs(itemsGiven: false, itemsCollected: true))
        #expect(ListAlertPrefs.default == ListAlertPrefs(itemsGiven: true, itemsCollected: true))
    }

    // MARK: Batching, the schedule and forgetting the device (stubs, no network)

    @MainActor
    private final class StubBackend: ListAlertsBackend {
        var isAuthenticated = true
        var accountScope = "account-1"
        var unsent = false
        var replies: [(status: Int, data: Data)] = []
        private(set) var notified: [(listID: UUID, kind: String, itemIDs: Set<UUID>)] = []
        private(set) var registered: [String] = []
        private(set) var unregistered: [String] = []
        var registerFails = false
        private(set) var keys: [String?] = []
        func registerPushDevice(token: String, environment: String, key: String?) async throws {
            if registerFails { throw URLError(.notConnectedToInternet) }
            registered.append(token)
            keys.append(key)
        }
        func unregisterPushDevice(token: String) async throws { unregistered.append(token) }
        func notifyList(listID: UUID, kind: String, itemIDs: [UUID]) async throws -> (status: Int, data: Data) {
            notified.append((listID, kind, Set(itemIDs)))
            try? await Task.sleep(for: .milliseconds(5))   // the network: others run while a report is out
            return replies.isEmpty ? (200, Data()) : replies.removeFirst()
        }
        func hasUnsentItems(in listID: UUID) -> Bool { unsent }
    }

    /// Records every wait a report asks for. By default a window passes at once; with `hold` it lasts until
    /// `release()` (or until the wait is cancelled, as a real sleep is), so batching can be watched.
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

    private func make(_ backend: StubBackend, waits: Waits) -> ListAlerts {
        ListAlerts(defaults: defaults(), backend: backend, keyRing: PushKeyRing.isolated(), sleep: { await waits.wait($0) })
    }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test func tickingSeveralItemsInTheWindowSendsOneReport() async {
        let backend = StubBackend(), waits = Waits(hold: true)
        let alerts = make(backend, waits: waits)
        let list = UUID()
        alerts.itemCollected(in: list, listIsDone: false)
        alerts.itemCollected(in: list, listIsDone: false)
        alerts.itemCollected(in: list, listIsDone: false)
        #expect(alerts.waiting.collected == [list])
        await until { waits.recorded.count == 3 }
        #expect(backend.notified.isEmpty, "nothing is sent while the window is open")
        waits.release()
        await until { !backend.notified.isEmpty && alerts.waiting.isEmpty }
        // Let any stray timer run: still one report.
        try? await Task.sleep(for: .milliseconds(50))
        #expect(backend.notified.count == 1)
        #expect(backend.notified.first?.listID == list)
        #expect(backend.notified.first?.kind == "collected")
        #expect(alerts.waiting.isEmpty)
    }

    @Test func handedOffItemsGoInOneReportPerList() async {
        let backend = StubBackend(), waits = Waits(hold: true)
        let alerts = make(backend, waits: waits)
        let list = UUID(), a = UUID(), b = UUID()
        alerts.itemGiven(a, in: list)
        alerts.itemGiven(b, in: list)
        await until { waits.recorded.count == 2 }
        #expect(backend.notified.isEmpty)
        waits.release()
        await until { !backend.notified.isEmpty && alerts.waiting.isEmpty }
        try? await Task.sleep(for: .milliseconds(50))
        #expect(backend.notified.count == 1)
        #expect(backend.notified.first?.kind == "given")
        #expect(backend.notified.first?.itemIDs == [a, b])
    }

    @Test func eachKindWaitsItsOwnWindow() async {
        let backend = StubBackend(), waits = Waits()
        let alerts = make(backend, waits: waits)
        #expect(ListAlerts.collectedPause == .seconds(90))
        #expect(ListAlerts.finishedPause == .seconds(5))
        #expect(ListAlerts.givenPause == .seconds(20))
        #expect(ListAlerts.uploadWait == .seconds(10))
        alerts.itemCollected(in: UUID(), listIsDone: false)
        await until { waits.recorded.count == 1 }
        alerts.itemCollected(in: UUID(), listIsDone: true)
        await until { waits.recorded.count == 2 }
        alerts.itemGiven(UUID(), in: UUID())
        await until { waits.recorded.count == 3 }
        alerts.itemNoted(UUID(), in: UUID())
        await until { waits.recorded.count == 4 }
        #expect(waits.recorded == [90, 5, 20, 20])
        await until { backend.notified.count == 4 }
        #expect(Set(backend.notified.map(\.kind)) == ["collected", "given", "noted"])
    }

    @Test func aReportWaitsWhileTheListsEditsAreStillUploading() async {
        let backend = StubBackend(), waits = Waits()
        backend.unsent = true
        let alerts = make(backend, waits: waits)
        alerts.itemCollected(in: UUID(), listIsDone: false)
        await until { waits.recorded.contains(10) }
        #expect(backend.notified.isEmpty)
        backend.unsent = false
        await until { !backend.notified.isEmpty }
        #expect(backend.notified.count == 1)
    }

    @Test func aTooSoonReplyRetriesAfterTheServersWait() async {
        let backend = StubBackend(), waits = Waits()
        backend.replies = [(429, Data(#"{"retryAfter":3}"#.utf8))]
        let alerts = make(backend, waits: waits)
        alerts.itemCollected(in: UUID(), listIsDone: false)
        await until { backend.notified.count == 2 && alerts.waiting.isEmpty }
        #expect(backend.notified.count == 2)
        #expect(waits.recorded == [90, 4])
    }

    @Test func offlineKeepsTheBatchAndARefusalDropsIt() async {
        let kept = StubBackend(), refused = StubBackend(), waits = Waits()
        kept.replies = [(500, Data())]
        refused.replies = [(403, Data())]
        let keeper = make(kept, waits: waits), dropper = make(refused, waits: waits)
        let list = UUID()
        keeper.itemCollected(in: list, listIsDone: false)
        dropper.itemCollected(in: list, listIsDone: false)
        await until { !kept.notified.isEmpty && !refused.notified.isEmpty && dropper.waiting.isEmpty }
        #expect(keeper.waiting.collected == [list])
        #expect(dropper.waiting.isEmpty)
    }

    @Test func anotherAccountsWaitingBatchIsLeftBehind() async {
        let backend = StubBackend(), waits = Waits()
        let store = defaults()
        var old = ListAlerts.Pending(scope: "someone-else")
        old.collected = [UUID()]
        store.set(try! JSONEncoder().encode(old), forKey: "clearlist.listAlerts.pending")
        let alerts = ListAlerts(defaults: store, backend: backend, keyRing: PushKeyRing.isolated(), sleep: { await waits.wait($0) })
        let list = UUID()
        alerts.itemCollected(in: list, listIsDone: false)
        #expect(alerts.waiting.scope == "account-1")
        #expect(alerts.waiting.collected == [list])
    }

    @Test func everyRegistrationCarriesTheKeyAndANewTokenMakesANewOne() async {
        let backend = StubBackend(), ring = PushKeyRing.isolated()
        defer { ring.deleteAll() }
        let alerts = ListAlerts(defaults: defaults(), backend: backend, keyRing: ring, sleep: { _ in })
        alerts.didRegister(deviceToken: Data([0x01]))
        await until { backend.keys.count == 1 }
        await alerts.uploadToken()   // the next launch: the same token, the same key
        #expect(backend.keys.count == 2 && backend.keys[0] != nil && backend.keys[0] == backend.keys[1])
        #expect(Data(base64Encoded: backend.keys[0]!)?.count == 32)
        alerts.didRegister(deviceToken: Data([0x02]))   // a new token
        await until { backend.keys.count == 3 }
        #expect(backend.keys[2] != nil && backend.keys[2] != backend.keys[1])
        // A registration that fails keeps its key as the current one, and sends it again.
        backend.registerFails = true
        await alerts.uploadToken()
        backend.registerFails = false
        await alerts.uploadToken()
        #expect(backend.keys.count == 4 && backend.keys[3] == backend.keys[2])
        await alerts.forgetDevice()
        #expect(ring.all().isEmpty)
    }

    @Test func aSessionEndedWithoutAnUnregisterAlsoDropsTheKeys() async {
        let backend = StubBackend(), ring = PushKeyRing.isolated()
        defer { ring.deleteAll() }
        let alerts = ListAlerts(defaults: defaults(), backend: backend, keyRing: ring, sleep: { _ in })
        alerts.didRegister(deviceToken: Data([0x03]))
        await until { backend.keys.count == 1 }
        #expect(ring.all().count == 1)
        alerts.sessionEnded()
        #expect(ring.all().isEmpty)
    }

    @Test func forgettingTheDeviceReportsWhatWaitsThenUnregistersItsToken() async {
        let backend = StubBackend(), waits = Waits()
        let alerts = make(backend, waits: waits)
        alerts.didRegister(deviceToken: Data([0xAB, 0xCD]))
        await until { backend.registered == ["abcd"] }
        let list = UUID()
        alerts.itemCollected(in: list, listIsDone: false)
        await alerts.forgetDevice()
        #expect(backend.unregistered == ["abcd"])
        #expect(backend.notified.contains { $0.listID == list && $0.kind == "collected" })
        #expect(alerts.waiting.isEmpty)
        #expect(alerts.waiting.scope == "guest")
    }

    // S2-22 (P1-L7): a token a sign-out couldn't unregister is re-keyed at the next signed-in launch or sign-in.
    @Test func aForcedSignOutLeavesTheTokenNotedAndTheNextSignInRekeysIt() async {
        let backend = StubBackend(), waits = Waits()
        let alerts = make(backend, waits: waits)
        alerts.didRegister(deviceToken: Data([0xAB, 0xCD]))
        await until { backend.registered == ["abcd"] }
        // Forced: no forgetDevice before the session ended.
        backend.isAuthenticated = false
        alerts.sessionEnded()
        #expect(alerts.tokenLeftBehind)
        // Signed out: nothing can be done yet, and the note stays.
        await alerts.resolveLeftBehindToken()
        #expect(alerts.tokenLeftBehind && backend.registered == ["abcd"])
        // Another account signs in: the token is registered to it, and the note goes.
        backend.isAuthenticated = true
        backend.accountScope = "account-2"
        await alerts.enable(prompting: false)
        #expect(backend.registered == ["abcd", "abcd"])
        #expect(!alerts.tokenLeftBehind)
    }

    @Test func aSettingsSignOutThatUnregisteredTheTokenLeavesNothingBehind() async {
        let backend = StubBackend(), waits = Waits()
        let alerts = make(backend, waits: waits)
        alerts.didRegister(deviceToken: Data([0x01, 0x02]))
        await until { backend.registered == ["0102"] }
        await alerts.forgetDevice()
        alerts.sessionEnded()
        #expect(backend.unregistered == ["0102"] && !alerts.tokenLeftBehind)
    }

    @Test func aFailedRegistrationKeepsTheNoteForTheNextLaunch() async {
        let backend = StubBackend(), waits = Waits()
        let alerts = make(backend, waits: waits)
        alerts.didRegister(deviceToken: Data([0x0A]))
        await until { backend.registered == ["0a"] }
        alerts.sessionEnded()
        backend.registerFails = true
        await alerts.resolveLeftBehindToken()
        #expect(alerts.tokenLeftBehind)
        backend.registerFails = false
        await alerts.resolveLeftBehindToken()
        #expect(!alerts.tokenLeftBehind)
    }

    @Test func forgettingTheDeviceSignedOutDoesNothing() async {
        let backend = StubBackend(), waits = Waits()
        let alerts = make(backend, waits: waits)
        alerts.didRegister(deviceToken: Data([0x01]))
        backend.isAuthenticated = false
        await alerts.forgetDevice()
        #expect(backend.unregistered.isEmpty)
        #expect(backend.registered.isEmpty)
    }
}
