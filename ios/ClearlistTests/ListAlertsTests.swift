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
}
