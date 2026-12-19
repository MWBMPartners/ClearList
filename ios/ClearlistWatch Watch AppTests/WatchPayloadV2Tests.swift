//
//  WatchPayloadV2Tests.swift
//  ClearlistWatch Watch AppTests
//
//  Context v2 (docs/widgets/DESIGN.md W32): the style and the next plans, and an older phone's context still working.
//

import Foundation
import Testing
import WatchConnectivity
@testable import ClearlistWatch_Watch_App

struct PhoneContextV2ParsingTests {
    @Test func aContextFromBeforeV2IsVersionOneWithNothingNew() {
        let context = PhoneListsContext(["accountScope": "a", "lists": Data([1]), "groceryListID": "g"])
        #expect(context?.version == 1)
        #expect(context?.style == nil)
        #expect(context?.nowNext == nil)
        #expect(context?.nowNextEntries().isEmpty == true)
    }

    @Test func aV2ContextCarriesTheStyleAndTheNextPlans() throws {
        let plans = [WatchFixtures.plan("p1", start: .now.addingTimeInterval(600))]
        let context = PhoneListsContext(try WatchFixtures.context("a", lists: [], version: 2, style: "ledger", nowNext: plans))
        #expect(context?.version == 2)
        #expect(context?.style == "ledger")
        #expect(context?.nowNextEntries().map(\.planID) == ["p1"])
    }

    @Test func anUnknownStyleIsDroppedAndTheWatchStaysNative() {
        let context = PhoneListsContext(["accountScope": "a", "style": "neon"])
        #expect(context?.style == nil)
        #expect(WatchLook(styleRaw: context?.style).style == .native)
    }

    @Test func atMostFourPlansAreRead() throws {
        let plans = (1...6).map { WatchFixtures.plan("p\($0)", start: .now.addingTimeInterval(Double($0) * 600)) }
        let context = PhoneListsContext(try WatchFixtures.context("a", lists: [], version: 2, nowNext: plans))
        #expect(context?.nowNextEntries().map(\.planID) == ["p1", "p2", "p3", "p4"])
    }

    @Test func unreadablePlansAreNoPlans() {
        let context = PhoneListsContext(["accountScope": "a", "v": 2, "nowNext": Data("not json".utf8)])
        #expect(context?.nowNextEntries().isEmpty == true)
    }
}

@MainActor
@Suite(.serialized)
struct WatchContextV2ApplyTests {
    @Test func aV2ContextSetsTheStyleAndThePlansAndWritesThemForComplications() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = WatchConnectivityManager.shared
        let plans = [WatchFixtures.plan("p1", start: .now.addingTimeInterval(3_600))]
        let lists = [WatchFixtures.list(scope: "acct-v2", items: [WatchFixtures.item("I1")])]
        await outbox.deliver(try WatchFixtures.context("acct-v2", lists: lists, version: 2, style: "soft", nowNext: plans), to: manager) {
            manager.appStyleRaw == "soft"
        }
        #expect(manager.appStyleRaw == "soft")
        #expect(manager.nowNext.map(\.planID) == ["p1"])
        // The complications read what the Watch app wrote.
        #expect(AppGroupService.readWidgetStyleRaw() == "soft")
        #expect(AppGroupService.readNowNext().map(\.planID) == ["p1"])
        #expect(AppGroupService.readWidgetData().map(\.id) == ["L1"])
    }

    @Test func anOlderPhonesContextLeavesTheStyleAndPlansAlone() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = WatchConnectivityManager.shared
        let lists = [WatchFixtures.list(scope: "acct-v1", items: [WatchFixtures.item("I1")])]
        await outbox.deliver(try WatchFixtures.context("acct-v1", lists: lists, version: 2, style: "tint",
                                                       nowNext: [WatchFixtures.plan("p9", start: .now.addingTimeInterval(900))]), to: manager) {
            manager.appStyleRaw == "tint"
        }
        await outbox.deliver(try WatchFixtures.context("acct-v1", lists: lists + [WatchFixtures.list("L2", scope: "acct-v1", items: [])]), to: manager) {
            manager.lists.count == 2
        }
        #expect(manager.lists.count == 2, "the v1 lists were applied")
        #expect(manager.appStyleRaw == "tint", "no style key: the style stays")
        #expect(manager.nowNext.map(\.planID) == ["p9"], "no v key: the plans stay")
    }

    @Test func aComplicationTransferAppliesTheWholeContext() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = WatchConnectivityManager.shared
        let lists = [WatchFixtures.list(scope: "acct-cx", items: [WatchFixtures.item("I1"), WatchFixtures.item("I2")])]
        var info = try WatchFixtures.context("acct-cx", lists: lists, version: 2, style: "compact")
        info["type"] = "context"
        await outbox.deliverUserInfo(info, to: manager) { manager.lists.first?.items.count == 2 }
        #expect(manager.lists.first?.items.count == 2)
        #expect(manager.appStyleRaw == "compact")
    }

    @Test func aSignOutContextClearsThePlansToo() async throws {
        let outbox = try WatchTestOutbox()
        defer { outbox.finish() }
        let manager = WatchConnectivityManager.shared
        let lists = [WatchFixtures.list(scope: "acct-so", items: [WatchFixtures.item("I1")])]
        await outbox.deliver(try WatchFixtures.context("acct-so", lists: lists, version: 2,
                                                       nowNext: [WatchFixtures.plan("p1", start: .now.addingTimeInterval(900))]), to: manager) {
            !manager.nowNext.isEmpty
        }
        await outbox.deliver(["accountScope": ""], to: manager) { manager.lists.isEmpty }
        #expect(manager.nowNext.isEmpty)
    }
}
