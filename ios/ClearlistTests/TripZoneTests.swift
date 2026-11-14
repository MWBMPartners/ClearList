//
//  TripZoneTests.swift
//  ClearlistTests
//
//  The trip-wide zone note, its spoken form and the Item Details footer (holiday plan M9b §3.4), and the device
//  zone fallback (§3.3). Android's TripZoneTest pins the same strings.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct TripZoneTests {
    private let london = TimeZone(identifier: "Europe/London")!
    private let tokyo = TimeZone(identifier: "Asia/Tokyo")!
    private let kolkata = TimeZone(identifier: "Asia/Kolkata")!
    private let newYork = TimeZone(identifier: "America/New_York")!
    private let en = Locale(identifier: "en_GB")

    private func date(_ iso: String) -> Date {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.date(from: iso)!
    }

    private let june = ["2026-06-01", "2026-06-02", "2026-06-03"]
    private var viewed: Date { date("2026-11-12T10:00:00Z") }

    @Test func gmtText() {
        #expect(TripZoneText.gmt(offsetSeconds: 0) == "GMT")
        #expect(TripZoneText.gmt(offsetSeconds: 32_400) == "GMT+9")
        #expect(TripZoneText.gmt(offsetSeconds: 19_800) == "GMT+5:30")
        #expect(TripZoneText.gmt(offsetSeconds: -10_800) == "GMT-3")
        #expect(TripZoneText.gmt(offsetSeconds: 45_900) == "GMT+12:45")
        #expect(TripZoneText.gmt(offsetSeconds: -34_200) == "GMT-9:30")
        #expect(TripZoneText.gmt(offsetSeconds: 3_600) == "GMT+1")
        #expect(TripZoneText.gmt(offsetSeconds: 20_700) == "GMT+5:45")
        #expect(TripZoneText.gmt(offsetSeconds: 30) == "GMT", "Seconds are ignored")
    }

    @Test func cityFromZoneID() {
        #expect(TripZoneText.city("Asia/Kolkata") == "Kolkata")
        #expect(TripZoneText.city("America/Argentina/Buenos_Aires") == "Buenos Aires")
        #expect(TripZoneText.city("America/New_York") == "New York")
        #expect(TripZoneText.city("UTC") == nil)
        #expect(TripZoneText.city("GMT") == nil)
        #expect(TripZoneText.city("Etc/GMT-3") == nil)
        #expect(TripZoneText.city("Etc/UTC") == nil)
        #expect(TripZoneText.label(TimeZone(identifier: "Etc/GMT-3")!, at: viewed) == "GMT+3", "No city: the GMT text alone")
        #expect(TripZoneText.label(tokyo, at: viewed) == "Tokyo time (GMT+9)")
    }

    @Test func noteOnlyWhenOffsetsDiffer() {
        #expect(TripZoneText.note(stopZone: london, deviceZone: london, days: june, now: viewed) == nil)
        #expect(TripZoneText.spokenNote(stopZone: london, deviceZone: london, days: june, now: viewed, locale: en) == nil)
        #expect(TripZoneText.planFooter(stopZone: london, deviceZone: london, start: viewed, days: june, now: viewed, locale: en) == nil)
        // Same offset on the day, different zones: nothing to say.
        let dublin = TimeZone(identifier: "Europe/Dublin")!
        #expect(TripZoneText.note(stopZone: dublin, deviceZone: london, days: june, now: viewed) == nil)
    }

    @Test func noteReadsAtTheStopsDates() {
        // A London device and a Tokyo stop in June, viewed on 2026-11-12 (London is on GMT): 8 h, not 9.
        #expect(TripZoneText.note(stopZone: tokyo, deviceZone: london, days: june, now: viewed) == "Tokyo time (GMT+9) · 8 h ahead of you")
        // During the trip the reference is now: today is one of the days.
        let during = date("2026-06-02T06:00:00Z")
        #expect(TripZoneText.referenceInstant(days: june, zone: tokyo, now: during) == during)
        // Before the trip: noon of the first day; after: noon of the last.
        let early = date("2026-01-10T10:00:00Z")
        #expect(TripZoneText.referenceInstant(days: june, zone: tokyo, now: early) == TripTime.noon(day: "2026-06-01", zone: tokyo))
        #expect(TripZoneText.referenceInstant(days: june, zone: tokyo, now: viewed) == TripTime.noon(day: "2026-06-03", zone: tokyo))
        #expect(TripZoneText.referenceInstant(days: [], zone: tokyo, now: viewed) == viewed, "A stop without days reads now")
        // A New York stop in June: 5 h behind a London device (4 h of GMT-4 against GMT+1).
        #expect(TripZoneText.note(stopZone: newYork, deviceZone: london, days: june, now: viewed) == "New York time (GMT-4) · 5 h behind you")
        // No days: now (November): Tokyo is 9 h ahead of London.
        #expect(TripZoneText.note(stopZone: tokyo, deviceZone: london, days: [], now: viewed) == "Tokyo time (GMT+9) · 9 h ahead of you")
    }

    @Test func halfHourZone() {
        #expect(TripZoneText.note(stopZone: kolkata, deviceZone: london, days: june, now: viewed) == "Kolkata time (GMT+5:30) · 4 h 30 min ahead of you")
    }

    @Test func behindYou() {
        #expect(TripZoneText.note(stopZone: london, deviceZone: tokyo, days: june, now: viewed) == "London time (GMT+1) · 8 h behind you")
        #expect(TripZoneText.spokenNote(stopZone: london, deviceZone: tokyo, days: june, now: viewed, locale: en)
                == "Times are London time, 8 hours behind you")
    }

    @Test func spokenNoteSaysTheCityOrTheOffset() {
        #expect(TripZoneText.spokenNote(stopZone: tokyo, deviceZone: london, days: june, now: viewed, locale: en)
                == "Times are Tokyo time, 8 hours ahead of you")
        #expect(TripZoneText.spokenNote(stopZone: kolkata, deviceZone: london, days: june, now: viewed, locale: en)
                == "Times are Kolkata time, 4 hours, 30 minutes ahead of you")
        let fixed = TimeZone(identifier: "Etc/GMT-3")!
        #expect(TripZoneText.spokenNote(stopZone: fixed, deviceZone: london, days: june, now: viewed, locale: en)
                == "Times are GMT+3, 2 hours ahead of you")
        #expect(TripZoneText.note(stopZone: fixed, deviceZone: london, days: june, now: viewed) == "GMT+3 · 2 h ahead of you")
    }

    @Test func zonelessNoteNeedsATimedPlan() {
        #expect(TripZoneText.showsZonelessNote(hasZone: false, timedPlanCount: 1))
        #expect(!TripZoneText.showsZonelessNote(hasZone: false, timedPlanCount: 0))
        #expect(!TripZoneText.showsZonelessNote(hasZone: true, timedPlanCount: 3))
        #expect(TripZoneText.zonelessText == "Times follow this phone's time zone.")
        #expect(TripZoneText.addPlaceText == "Add a Place")
    }

    @Test func planFooterAddsYourStartTime() {
        let start = date("2026-06-02T01:00:00Z") // 10:00 in Tokyo, 02:00 in London (BST)
        #expect(TripZoneText.planFooter(stopZone: tokyo, deviceZone: london, start: nil, days: june, now: viewed, locale: en)
                == "Times are Tokyo time (GMT+9).")
        #expect(TripZoneText.planFooter(stopZone: tokyo, deviceZone: london, start: start, days: june, now: viewed, locale: en)
                == "Times are Tokyo time (GMT+9). Starts at 02:00 your time.")
    }

    @Test func deviceZoneFollowsTheSystem() {
        let node = ClearList(name: "Trip", emoji: "🧭")
        #expect(TripTree.zone(of: node, in: [node]) == TimeZone.autoupdatingCurrent, "A trip with no place reads in the system zone")
        #expect(TripTree.zone(of: node, in: [node]).identifier == TimeZone.autoupdatingCurrent.identifier)
    }
}
