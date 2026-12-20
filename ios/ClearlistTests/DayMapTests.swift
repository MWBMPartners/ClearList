//
//  DayMapTests.swift
//  ClearlistTests
//
//  The Day map's rules (holiday plan M9a §3.2, §5.2) on the shared vectors in DayMapVectors.json (which Android's
//  DayMapTest reads a copy of): which plans are pins, their numbers and modes, the next stop, the caption and the links.
//

import Foundation
import Testing
@testable import Clearlist

private final class DayMapVectorsBundleToken {}

private enum DayMapVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: DayMapVectorsBundleToken.self).url(forResource: "DayMapVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("DayMapVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("DayMapVectors.json: \(error)")
        }
    }()

    static let defaultMode = TravelMode(rawValue: root["defaultMode"] as! String)!

    static var plans: [DayMapPlan] {
        (root["plans"] as! [[String: Any]]).map { row in
            let lat = row["lat"] as? Double, lng = row["lng"] as? Double
            return DayMapPlan(id: row["id"] as! String, name: row["name"] as! String,
                              point: lat.flatMap { lat in lng.map { TravelPoint(lat: lat, lng: $0) } },
                              start: row["start"] as? Int, checked: row["checked"] as! Bool, crossedOut: row["crossedOut"] as! Bool,
                              travelModeToNext: row["travelModeToNext"] as? String)
        }
    }

    static var pins: [DayMapPin] { DayMap.pins(plans, defaultMode: defaultMode) }
    static func rows(_ key: String) -> [[String: Any]] { root[key] as! [[String: Any]] }
}

private func plan(_ id: String, at point: TravelPoint? = TravelPoint(lat: 51.5, lng: -0.1), crossedOut: Bool = false, mode: String? = nil,
                  start: Int? = nil, checked: Bool = false) -> DayMapPlan {
    DayMapPlan(id: id, name: "Plan \(id)", point: point, start: start, checked: checked, crossedOut: crossedOut, travelModeToNext: mode)
}

@Suite struct DayMapTests {
    @Test func pinsFollowTheVectors() {
        let expected = DayMapVectors.rows("pins")
        let pins = DayMapVectors.pins
        #expect(pins.map(\.id) == expected.map { $0["id"] as! String })
        #expect(pins.map(\.number) == expected.map { $0["number"] as! Int })
        #expect(pins.map(\.modeIn.rawValue) == expected.map { $0["modeIn"] as! String })
        // The names the sheet shows come along.
        #expect(pins.map(\.name) == ["Plan A", "Plan B", "Plan C", "Plan E", "Plan F"])
    }

    @Test func pinsKeepOnlyPlacedPlansThatAreNotCrossedOutAndNumberFromOne() {
        let pins = DayMap.pins([plan("x", at: nil), plan("a", crossedOut: true), plan("b"), plan("c")], defaultMode: .drive)
        #expect(pins.map(\.id) == ["b", "c"])
        #expect(pins.map(\.number) == [1, 2])
        #expect(DayMap.pins([], defaultMode: .walk).isEmpty)
    }

    @Test func eachPinTakesTheModeOfThePinBeforeIt() {
        // A crossed-out or unplaced plan between two pins doesn't hand over its mode; the pin before does.
        let pins = DayMap.pins([plan("a", mode: "transit"), plan("gone", crossedOut: true, mode: "drive"), plan("none", at: nil, mode: "drive"),
                                plan("b", mode: "bogus"), plan("c")], defaultMode: .drive)
        #expect(pins.map(\.modeIn) == [.drive, .transit, .drive])
    }

    @Test func unplacedCountIgnoresCrossedOut() {
        #expect(DayMap.unplacedCount(DayMapVectors.plans) == DayMapVectors.root["unplacedCount"] as! Int)
        #expect(DayMap.unplacedCount([plan("x", at: nil), plan("y", at: nil, crossedOut: true), plan("z")]) == 1)
        #expect(DayMap.unplacedCount([]) == 0)
    }

    @Test func nextStopFollowsTheVectors() {
        for row in DayMapVectors.rows("nextStop") {
            var pins = DayMapVectors.pins
            if row["allChecked"] as? Bool == true { pins = pins.map { var pin = $0; pin.checked = true; return pin } }
            let result = DayMap.nextStop(pins, isToday: row["isToday"] as! Bool, now: row["now"] as! Int)
            #expect(result == row["result"] as? String, "\(row["case"] as? String ?? "")")
        }
        #expect(DayMap.nextStop([], isToday: true, now: 0) == nil)
    }

    @Test func nextStopOnTodayStartsAfterTheLastStartedPinAndSkipsDoneOnes() {
        let pins = DayMap.pins([plan("a", start: 100), plan("b", start: 200, checked: true), plan("c"), plan("d", start: 300)], defaultMode: .walk)
        #expect(DayMap.nextStop(pins, isToday: true, now: 100) == "c", "Started at now counts as started; b is done")
        #expect(DayMap.nextStop(pins, isToday: true, now: 99) == "a")
        #expect(DayMap.nextStop(pins, isToday: true, now: 300) == "a", "Nothing unchecked after d: the first unchecked")
        #expect(DayMap.nextStop(pins, isToday: false, now: 300) == "a")
    }

    @Test func captionSaysNextStopOnlyToday() {
        let pins = DayMapVectors.pins
        let now = DayMapVectors.rows("nextStop")[0]["now"] as! Int // 11:00, next stop B
        let b = pins[1]
        #expect(DayMap.caption(b, pins: pins, isToday: true, now: now) == "Next plan")
        #expect(DayMap.caption(b, pins: pins, isToday: false, now: now) == "Plan 2 of 5")
        #expect(DayMap.caption(pins[2], pins: pins, isToday: true, now: now) == "Plan 3 of 5")
        #expect(DayMap.caption(pins[0], pins: pins, isToday: true, now: now) == "Plan 1 of 5")
    }

    @Test func linksFollowTheVectors() {
        let rows = DayMapVectors.rows("links")
        #expect(rows.count == 6)
        for row in rows {
            let point = TravelPoint(lat: row["lat"] as! Double, lng: row["lng"] as! Double)
            let mode = TravelMode(rawValue: row["mode"] as! String)!
            #expect(DayMap.appleMaps(to: point, mode: mode)?.absoluteString == row["apple"] as? String)
            #expect(DayMap.googleMaps(to: point, mode: mode)?.absoluteString == row["google"] as? String)
        }
    }

    @Test func mapButtonNeedsAPlacedPlan() {
        #expect(DayMap.isAvailable(DayMapVectors.plans))
        #expect(!DayMap.isAvailable([]))
        #expect(!DayMap.isAvailable([plan("x", at: nil)]))
        #expect(!DayMap.isAvailable([plan("a", crossedOut: true), plan("x", at: nil)]))
        #expect(DayMap.isAvailable([plan("x", at: nil), plan("a")]))
        #expect(TripFeatures.dayMap, "The Map button is switched on")
    }

    @Test func theWordsMatchTheDesign() {
        #expect(DayMapText.unplaced(1) == "1 plan without a place isn't on the map.")
        #expect(DayMapText.unplaced(2) == "2 plans without a place aren't on the map.")
        #expect(DayMapText.pinLabel(number: 3, text: "Tower") == "Plan 3, Tower")
        #expect(DayMapText.emptyTitle == "No Places on This Day")
        #expect(DayMapText.emptyMessage == "Add a place to a plan to see it on the map.")
    }
}
