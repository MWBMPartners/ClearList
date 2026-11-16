//
//  EventBoundaryTests.swift
//  ClearlistTests
//
//  IOS-T38: the widget's event countdown changes shape at fixed instants (24 hours before, the event, one hour
//  after), whatever the clock does. Across a clock change a "day before" is 23 or 25 wall-clock hours earlier,
//  and the live window is a fixed hour, in two zones, both directions.
//

import Foundation
import Testing
@testable import Clearlist

private func wallText(_ date: Date, _ zone: String) -> String {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_GB")
    formatter.timeZone = TimeZone(identifier: zone)
    formatter.dateFormat = "yyyy-MM-dd HH:mm xxx"
    return formatter.string(from: date)
}

private func event(_ zone: String, _ year: Int, _ month: Int, _ day: Int, _ hour: Int, _ minute: Int = 0) throws -> Date {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = try #require(TimeZone(identifier: zone))
    return try #require(calendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute)))
}

private func snapshot(_ event: Date?) -> WidgetListSnapshot {
    WidgetListSnapshot(id: "a", name: "Trip", emoji: "🧳", accentColorHex: "#34C759", isPinned: false, eventDate: event, items: [])
}

@Suite struct EventBoundaryTests {

    /// (zone, event local time, the day-before boundary's wall time, the end of the celebration's wall time).
    private let cases: [(zone: String, before: String, start: String, end: String)] = [
        // London springs forward at 01:00 UTC on 29 March 2026: the day before noon BST is 11:00 GMT.
        ("Europe/London", "2026-03-28 11:00 +00:00", "2026-03-29 12:00 +01:00", "2026-03-29 13:00 +01:00"),
        // ... and falls back at 01:00 UTC on 25 October: the day before noon GMT is 13:00 BST.
        ("Europe/London", "2026-10-24 13:00 +01:00", "2026-10-25 12:00 +00:00", "2026-10-25 13:00 +00:00"),
        // New York springs forward on 8 March 2026 and falls back on 1 November.
        ("America/New_York", "2026-03-07 11:00 -05:00", "2026-03-08 12:00 -04:00", "2026-03-08 13:00 -04:00"),
        ("America/New_York", "2026-10-31 13:00 -04:00", "2026-11-01 12:00 -05:00", "2026-11-01 13:00 -05:00"),
        // An event at 00:30 GMT on the spring-forward night: the hour after is 02:30 BST (01:30 UTC).
        ("Europe/London", "2026-03-28 00:30 +00:00", "2026-03-29 00:30 +00:00", "2026-03-29 02:30 +01:00"),
        // An event at 01:30 BST (the first 01:30) on the fall-back night: an hour later is 01:30 GMT (the second).
        ("Europe/London", "2026-10-24 01:30 +01:00", "2026-10-25 01:30 +01:00", "2026-10-25 01:30 +00:00"),
    ]

    @Test func boundariesAreFixedHoursFromTheEventAcrossClockChanges() throws {
        for c in cases {
            let date = try #require(ISO8601DateFormatter().date(from: Self.iso(c.start)), "\(c.start)")
            let boundaries = EventPhase.boundaries(of: date, after: date.addingTimeInterval(-3 * 86_400))
            #expect(boundaries.count == 3, "\(c.zone) \(c.start)")
            guard boundaries.count == 3 else { continue }
            #expect(boundaries[1].timeIntervalSince(boundaries[0]) == 86_400)
            #expect(boundaries[2].timeIntervalSince(boundaries[1]) == 3_600)
            #expect(wallText(boundaries[0], c.zone) == c.before, "\(c.zone) before \(c.start)")
            #expect(wallText(boundaries[1], c.zone) == c.start)
            #expect(wallText(boundaries[2], c.zone) == c.end, "\(c.zone) end \(c.start)")
        }
    }

    /// "2026-03-29 12:00 +01:00" as an ISO-8601 instant.
    private static func iso(_ wall: String) -> String {
        let parts = wall.split(separator: " ")
        return "\(parts[0])T\(parts[1]):00\(parts[2])"
    }

    @Test func theEventAtLocalTimeAlsoGivesTheSameBoundaries() throws {
        // Build the event from wall-clock parts (what a person types), then read the same three instants back.
        let date = try event("Europe/London", 2026, 3, 29, 12)
        let boundaries = EventPhase.boundaries(of: date, after: .distantPast)
        #expect(boundaries.map { wallText($0, "Europe/London") }
                == ["2026-03-28 11:00 +00:00", "2026-03-29 12:00 +01:00", "2026-03-29 13:00 +01:00"])
        let ny = try event("America/New_York", 2026, 11, 1, 12)
        #expect(EventPhase.boundaries(of: ny, after: .distantPast).map { wallText($0, "America/New_York") }
                == ["2026-10-31 13:00 -04:00", "2026-11-01 12:00 -05:00", "2026-11-01 13:00 -05:00"])
    }

    @Test func eachBoundaryIsDroppedOnceItHasPassed() throws {
        let date = try event("Europe/London", 2026, 10, 25, 12)
        let all = EventPhase.boundaries(of: date, after: .distantPast)
        #expect(all.count == 3)
        // Inside the final day: two left. At the event: only the end. Exactly at a boundary: it is not "after".
        #expect(EventPhase.boundaries(of: date, after: date.addingTimeInterval(-3_600)) == [date, all[2]])
        #expect(EventPhase.boundaries(of: date, after: all[0]) == [date, all[2]])
        #expect(EventPhase.boundaries(of: date, after: date) == [all[2]])
        #expect(EventPhase.boundaries(of: date, after: all[2]).isEmpty)
    }

    @Test func theLiveWindowIsOneFixedHourAfterTheEventInAnyZone() throws {
        for (zone, y, m, d, h, minute) in [("Europe/London", 2026, 3, 29, 0, 30), ("Europe/London", 2026, 10, 25, 0, 30),
                                           ("America/New_York", 2026, 3, 8, 1, 30), ("America/New_York", 2026, 11, 1, 0, 30)] {
            let date = try event(zone, y, m, d, h, minute)
            let live = snapshot(date)
            #expect(live.liveEvent(at: date.addingTimeInterval(-30 * 86_400)) == date, "\(zone) \(d)")
            #expect(live.liveEvent(at: date) == date)                                    // at the start: celebrating
            #expect(live.liveEvent(at: date.addingTimeInterval(3_599)) == date)
            #expect(live.liveEvent(at: date.addingTimeInterval(3_600)) == nil, "\(zone) \(d) over at +1h")
            #expect(EventPhase(date: date, now: date.addingTimeInterval(-1)) == .upcoming)
            #expect(EventPhase(date: date, now: date) == .celebrating)
            #expect(EventPhase(date: date, now: date.addingTimeInterval(3_600)) == .over)
        }
        #expect(snapshot(nil).liveEvent(at: Date()) == nil)
    }
}
