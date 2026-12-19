//
//  LiveActivityRemoteStateTests.swift
//  ClearlistTests
//
//  The Shopping Live Activity's remote counts (docs/widgets/DESIGN.md W27, §6.1): the push carries only
//  `{"checkedCount","totalItems"}`; the rows come from this device's own snapshot; `canTick`; the island's accent;
//  and the Now and Next Directions link.
//

import Foundation
import Testing
@testable import Clearlist

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

@Suite struct LiveActivityRemoteStateTests {
    private let attributes = ShoppingActivityAttributes(listID: "L1", listName: "Groceries", listEmoji: "🛒",
                                                        totalItems: 12, accentColorHex: "#34C759", mode: .solo)

    private func snapshot(items: [WidgetItemSnapshot], id: String = "L1") -> [WidgetListSnapshot] {
        [WidgetListSnapshot(id: id, name: "Groceries", emoji: "🛒", accentColorHex: "#34C759", isPinned: false,
                            budget: 0, estimatedSpend: 0, eventDate: nil, items: items)]
    }

    private func item(_ id: String, _ name: String, checked: Bool = false, tick: String? = nil) -> WidgetItemSnapshot {
        WidgetItemSnapshot(id: id, name: name, emoji: "🥛", quantity: 1, unit: "", isChecked: checked, category: nil, tick: tick)
    }

    @Test func aRemoteStateDecodesFromJustTheTwoCounts() throws {
        let state = try JSONDecoder().decode(ShoppingActivityAttributes.ContentState.self,
                                             from: Data(#"{"checkedCount":7,"totalItems":12}"#.utf8))
        #expect(state.checkedCount == 7)
        #expect(state.totalItems == 12)
        #expect(state.currentAisleItems == nil)
        #expect(state.estimatedTotal == nil)
        #expect(state.currentAisle == nil)
    }

    @Test func aSoloRemoteStateDrawsTheFirstThreeUntickedRowsFromTheDevicesSnapshot() throws {
        let state = try JSONDecoder().decode(ShoppingActivityAttributes.ContentState.self,
                                             from: Data(#"{"checkedCount":7,"totalItems":12}"#.utf8))
        let list = snapshot(items: [item("1", "Milk", checked: true), item("2", "Eggs"), item("3", "Bread", tick: "refused"),
                                    item("4", "Rice", tick: "allowed"), item("5", "Tea"), item("6", "Jam")])
        let drawn = state.fillingRemoteRows(attributes, snapshot: list)
        #expect(drawn.currentAisleItems?.map(\.name) == ["Eggs", "Rice", "Tea"])
        #expect(drawn.currentAisleItems?.allSatisfy { $0.listID == "L1" && !$0.isChecked && $0.isTickable } == true)
        #expect(drawn.checkedCount == 7 && drawn.totalItems == 12)
        #expect(drawn.estimatedTotal == nil, "the basket total stays hidden until the app's next local update")
        #expect(ShoppingActivityPresentation(attributes, drawn).nextItem?.name == "Eggs")
    }

    @Test func otherStatesAreLeftAsTheyAre() {
        let list = snapshot(items: [item("2", "Eggs")])
        let withRows = ShoppingActivityAttributes.ContentState(
            checkedCount: 1, currentAisle: nil,
            currentAisleItems: [LiveActivityItem(id: "x", listID: "L1", name: "Mine", emoji: "", isChecked: false)], totalItems: 12)
        #expect(withRows.fillingRemoteRows(attributes, snapshot: list) == withRows)
        // Everything collected: nothing to show.
        let done = ShoppingActivityAttributes.ContentState(checkedCount: 12, currentAisle: nil, totalItems: 12)
        #expect(done.fillingRemoteRows(attributes, snapshot: list) == done)
        // Combined and receipt-scan activities show counts only.
        for mode in [ShoppingActivityAttributes.ShoppingMode.combined, .receiptScan] {
            let other = ShoppingActivityAttributes(listID: "L1", listName: "Both", listEmoji: "🧺", totalItems: 12,
                                                   accentColorHex: "#34C759", mode: mode)
            let counts = ShoppingActivityAttributes.ContentState(checkedCount: 3, currentAisle: nil, totalItems: 12)
            #expect(counts.fillingRemoteRows(other, snapshot: list) == counts, "\(mode)")
        }
        // A snapshot of another list gives nothing to draw.
        let counts = ShoppingActivityAttributes.ContentState(checkedCount: 3, currentAisle: nil, totalItems: 12)
        #expect(counts.fillingRemoteRows(attributes, snapshot: snapshot(items: [item("2", "Eggs")], id: "OTHER")) == counts)
    }

    @Test func canTickReadsAsTrueWhenAnOlderStateHasNone() throws {
        let old = try JSONDecoder().decode(LiveActivityItem.self,
                                           from: Data(#"{"id":"1","listID":"L","name":"Milk","emoji":"🥛","isChecked":false}"#.utf8))
        #expect(old.canTick == nil)
        #expect(old.isTickable)
        let refused = LiveActivityItem(id: "1", listID: "L", name: "Milk", emoji: "", isChecked: false, canTick: false)
        #expect(!refused.isTickable)
        let round = try JSONDecoder().decode(LiveActivityItem.self, from: JSONEncoder().encode(refused))
        #expect(round == refused)
        // Absent when nil, so an old build's decode and the 4 KB limit are untouched.
        let plain = try JSONEncoder().encode(LiveActivityItem(id: "1", listID: "L", name: "Milk", emoji: "", isChecked: false))
        #expect(!String(decoding: plain, as: UTF8.self).contains("canTick"))
    }

    @Test func theLeftCountAndItsWords() {
        let state = ShoppingActivityAttributes.ContentState(checkedCount: 7, currentAisle: nil, totalItems: 12)
        let presentation = ShoppingActivityPresentation(attributes, state)
        #expect(presentation.left == 5)
        #expect(presentation.leftText == "5 left")
        let done = ShoppingActivityPresentation(attributes, .init(checkedCount: 12, currentAisle: nil, totalItems: 12))
        #expect(done.left == 0 && done.leftText == "Done")
    }

    // MARK: Now and Next: Directions

    @Test func aPlanWithAPlaceCarriesADirectionsLinkAndOneWithoutDoesNot() {
        let trip = "11111111-1111-1111-1111-111111111111", planID = "22222222-2222-2222-2222-222222222222"
        var plan = NowNextPlan(id: planID, tripID: trip, stopID: "s1", day: "2026-06-02", name: "Tower", placeName: "Tower of London",
                               start: 1_780_000_000, zoneID: "Europe/London")
        #expect(NowNextText.state(plan).directionsLink == nil)
        plan.hasPlaceCoordinates = true
        #expect(NowNextText.state(plan).directionsLink == "clearlist://directions?trip=\(trip)&plan=\(planID)")
        let entry = NowNextText.entry(plan, trip: NowNextTrip(name: "Spring", emoji: "🧭", accentColorHex: "#2DD4BF"))
        #expect(entry.directionsLink == "clearlist://directions?trip=\(trip)&plan=\(planID)")
        #expect(DeepLinkRoute.parse(URL(string: entry.directionsLink!)!) == .directions(trip: trip, plan: planID))
    }

    @Test func olderSnapshotsAndStatesWithoutALinkStillDecode() throws {
        let entry = NowNextEntry(tripID: "t", tripName: "T", tripEmoji: "🧭", accentColorHex: "#2DD4BF", stopID: "s", day: "2026-06-02",
                                 planID: "p", planName: "P", start: .now, leaveBy: nil, caption: "c", startText: "11:00",
                                 journey: nil, modeSymbol: nil)
        var json = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(entry)) as? [String: Any])
        json.removeValue(forKey: "directionsLink")
        let decoded = try JSONDecoder().decode(NowNextEntry.self, from: JSONSerialization.data(withJSONObject: json))
        #expect(decoded.directionsLink == nil)
    }
}
#endif

@Suite struct ActivityLookTests {
    @Test func theIslandAccentFollowsW31() {
        // Ledger: a fixed near-white.
        #expect(WidgetLook.islandAccentHex(listHex: "#34C759", style: .ledger) == "#EDEDED")
        // The others: the dark base shade, lifted until it reads on black (3:1).
        for style in [AppStyle.native, .tint, .soft, .compact] {
            for hex in ["#34C759", "#007AFF", "#5856D6", "#636366", "#FFCC00"] {
                let accent = WidgetLook.islandAccentHex(listHex: hex, style: style)
                #expect(AccentContrast.ratio(accent, "#000000") >= AccentContrast.minimum, "\(style) \(hex) -> \(accent)")
            }
        }
    }
}
