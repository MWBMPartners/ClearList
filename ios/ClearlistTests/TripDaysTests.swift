//
//  TripDaysTests.swift
//  ClearlistTests
//
//  Days and time for trips (holiday plan M5, docs/plans/designs/M5-trips.md §5): the vectors in TripVectors.json,
//  which Android's TripTimeTest reads too. `TripVectors` is shared with ReflowTests and PlanTextParserTests.
//

import Foundation
import Testing
@testable import Clearlist

// MARK: - The shared vectors

/// TripVectors.json, read as untyped JSON (unknown keys, like "about", are ignored).
enum TripVectors {
    static let root: [String: Any] = {
        // A folder-synced test file, so it's in the test bundle; else read it beside this source.
        let url = Bundle(for: TripVectorsBundleToken.self).url(forResource: "TripVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("TripVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("TripVectors.json: \(error)")
        }
    }()

    static func rows(_ section: String, _ key: String? = nil) -> [[String: Any]] {
        if let key { return ((root[section] as! [String: Any])[key]) as! [[String: Any]] }
        return root[section] as! [[String: Any]]
    }

    static func time(_ key: String) -> [[String: Any]] { rows("time", key) }

    static func zone(_ id: String) -> TimeZone { TimeZone(identifier: id)! }

    /// A UTC instant "yyyy-MM-ddTHH:mm:ssZ".
    static func instant(_ text: String) -> Date { ISO8601DateFormatter().date(from: text)! }

    static func text(_ instant: Date) -> String { ISO8601DateFormatter().string(from: instant) }
}

private final class TripVectorsBundleToken {}

// MARK: - Tests

@MainActor
@Suite struct TripDaysTests {
    private func zone(_ row: [String: Any]) -> TimeZone { TripVectors.zone(row["zone"] as! String) }

    /// The days of a vector's range: noon of its first and last day, read back through `TripTime.days`.
    private func days(_ row: [String: Any]) -> [String] {
        let zone = zone(row)
        let start = TripTime.noon(day: row["startDay"] as! String, zone: zone)
        let end = TripTime.noon(day: row["endDay"] as! String, zone: zone)
        return TripTime.days(start: start, end: end, zone: zone)
    }

    private func dayRows(_ names: Set<String>) -> [[String: Any]] {
        TripVectors.time("days").filter { names.contains($0["name"] as! String) }
    }

    @Test func daysComeFromTheStopsRangeInItsZone() {
        for row in dayRows(["days", "one day"]) {
            #expect(days(row) == row["expect"] as! [String], "\(row["name"]!)")
        }
        #expect(days(dayRows(["days"])[0]).count == 4)
    }

    @Test func dstDaysAreStillOneDayEach() {
        for row in dayRows(["spring forward", "fall back"]) {
            #expect(days(row) == row["expect"] as! [String], "\(row["name"]!)")
            #expect(days(row).count == 3)
        }
    }

    @Test func theSameInstantIsADifferentDayInOtherZones() {
        for row in TripVectors.time("localDate") {
            let instant = TripVectors.instant(row["instant"] as! String)
            #expect(TripTime.localDate(instant, zone: zone(row)) == row["expect"] as! String, "\(row)")
        }
    }

    @Test func minutesOfTheDayAreLocalWallMinutes() {
        for row in TripVectors.time("minuteOfDay") {
            let instant = TripVectors.instant(row["instant"] as! String)
            #expect(TripTime.minuteOfDay(instant, zone: zone(row)) == row["expect"] as! Int, "\(row)")
        }
    }

    private func instantRow(_ row: [String: Any]) -> Date? {
        TripTime.instant(day: row["day"] as! String, minute: row["minute"] as! Int, zone: zone(row))
    }

    private func checkInstants(_ names: Set<String>) {
        for row in TripVectors.time("instant") where names.contains(row["name"] as! String) {
            let expected = (row["expect"] as? String).map(TripVectors.instant)
            #expect(instantRow(row) == expected, "\(row["name"]!)")
        }
    }

    @Test func localTimesThatDontExistMoveForward() { checkInstants(["gap", "midnight before the gap", "plain"]) }

    @Test func repeatedLocalTimesTakeTheFirst() { checkInstants(["repeat"]) }

    @Test func halfHourDSTZones() { checkInstants(["half-hour DST"]) }

    @Test func rangesAreStoredAtLocalNoon() {
        checkInstants(["noon", "noon London", "not a date", "not a date either"])
        let tokyo = TripVectors.zone("Asia/Tokyo")
        let noon = TripTime.noon(day: "2026-06-02", zone: tokyo)!
        #expect(TripTime.localDate(noon, zone: tokyo) == "2026-06-02")
        // Noon survives a zone error of up to 11 hours without changing the date.
        #expect(TripTime.localDate(noon, zone: TripVectors.zone("Pacific/Honolulu")) == "2026-06-01")
        #expect(TripTime.localDate(noon.addingTimeInterval(-11 * 3600), zone: tokyo) == "2026-06-02")
        #expect(TripTime.localDate(noon.addingTimeInterval(11 * 3600), zone: tokyo) == "2026-06-02")
    }

    @Test func dayNumbersCountFromTheTripsFirstDay() {
        for row in TripVectors.time("dayNumber") {
            #expect(TripTime.dayNumber(row["day"] as! String, in: row["days"] as! [String]) == row["expect"] as? Int, "\(row)")
        }
    }

    @Test func tripDaysAreTheSortedUnion() {
        let row = (TripVectors.root["time"] as! [String: Any])["tripDays"] as! [String: Any]
        #expect(TripTime.tripDays(row["nodes"] as! [[String]]) == row["expect"] as! [String])
        #expect(TripTime.tripDays([]) == [])
    }

    @Test func movingKeepsTheTimeOfDay() {
        for row in TripVectors.time("moveTime") {
            let moved = TripTime.moveTime(TripVectors.instant(row["instant"] as! String), from: TripVectors.zone(row["from"] as! String),
                                          toDay: row["toDay"] as! String, in: TripVectors.zone(row["to"] as! String))
            #expect(moved.map(TripVectors.text) == row["expect"] as? String, "\(row["name"]!)")
        }
    }

    @Test func rezoningKeepsWallClockTimes() {
        for row in TripVectors.time("rezone") {
            let moved = TripTime.rezone(TripVectors.instant(row["instant"] as! String), from: TripVectors.zone(row["from"] as! String),
                                        to: TripVectors.zone(row["to"] as! String))
            #expect(moved.map(TripVectors.text) == row["expect"] as? String, "\(row["name"]!)")
        }
    }

    @Test func stopsWithoutDatesHaveNoDays() {
        let london = TripVectors.zone("Europe/London")
        #expect(TripTime.days(start: nil, end: nil, zone: london) == [])
        #expect(TripTime.days(start: nil, end: Date(), zone: london) == [])
    }

    @Test func daysAreCappedAt92() {
        let row = dayRows(["limit"])[0]
        let all = days(row)
        #expect(all.count == row["count"] as! Int)
        #expect(all.first == row["first"] as? String)
        #expect(all.last == row["last"] as? String)
        #expect(TripTime.days(start: Date(), end: Date().addingTimeInterval(400 * 86_400), zone: zone(row)).count == 92)
    }
}
