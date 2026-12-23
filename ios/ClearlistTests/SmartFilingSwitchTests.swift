//
//  SmartFilingSwitchTests.swift
//  ClearlistTests
//
//  Home and Lists show the inbox as soon as Smart Filing is turned on, and are drawn again for nothing else in the settings.
//

import Foundation
import Observation
import os
import Testing
@testable import Clearlist

@MainActor
struct SmartFilingSwitchTests {
    private func suite(_ name: String = #function) throws -> (UserDefaults, String) {
        let name = "SmartFilingSwitchTests.\(name).\(UUID().uuidString)"
        return (try #require(UserDefaults(suiteName: name)), name)
    }

    /// What is written through another store of the same settings, as Settings once did, is heard too.
    @Test func turningItOnIsHeardWhoeverWritesIt() async throws {
        let (defaults, name) = try suite()
        defer { defaults.removePersistentDomain(forName: name) }
        let filing = SmartFilingSwitch(defaults: defaults)
        #expect(!filing.isOn)
        InboxSmartFiling.setEnabled(true, in: UserDefaults(suiteName: name))
        for _ in 0..<100 where !filing.isOn { try await Task.sleep(for: .milliseconds(20)) }
        #expect(filing.isOn)
        InboxSmartFiling.setEnabled(false, in: defaults)
        for _ in 0..<100 where filing.isOn { try await Task.sleep(for: .milliseconds(20)) }
        #expect(!filing.isOn)
    }

    @Test func anotherSettingAnnouncesNothing() async throws {
        let (defaults, name) = try suite()
        defer { defaults.removePersistentDomain(forName: name) }
        let filing = SmartFilingSwitch(defaults: defaults)
        let announced = OSAllocatedUnfairLock(initialState: 0)
        withObservationTracking { _ = filing.isOn } onChange: { announced.withLock { $0 += 1 } }
        for n in 0..<5 { defaults.set(n, forKey: "another.setting") }
        InboxSmartFiling.setEnabled(false, in: defaults)
        try await Task.sleep(for: .milliseconds(200))
        #expect(announced.withLock { $0 } == 0)
        InboxSmartFiling.setEnabled(true, in: defaults)
        for _ in 0..<100 where !filing.isOn { try await Task.sleep(for: .milliseconds(20)) }
        #expect(announced.withLock { $0 } == 1)
    }

    /// A screen left alone while nothing of its own changes is drawn again for another person or another currency.
    @Test func aScreenIsDrawnAgainForAnotherPersonOrCurrency() {
        let shown = ShownFor(userID: "a", currency: "GBP")
        #expect(shown == ShownFor(userID: "a", currency: "GBP"))
        #expect(shown != ShownFor(userID: "b", currency: "GBP"))
        #expect(shown != ShownFor(userID: nil, currency: "GBP"))
        #expect(shown != ShownFor(userID: "a", currency: "EUR"))
    }
}
