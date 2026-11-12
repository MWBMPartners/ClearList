//
//  PlanBoundsTests.swift
//  ClearlistTests
//
//  `ServerBounds` for trips and plans (holiday plan M5, docs/plans/designs/M5-trips.md §1.6): the vectors both
//  platforms pin, so a value the app stores is a value the server's CHECKs take. Android: `core/common`
//  `ServerBoundsTest` (also on ART through `:compat:device`).
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct PlanBoundsTests {
    @Test func bookingRefsAreOneTrimmedLine() {
        #expect(ServerBounds.bookingRef("  AB C\n123\u{7}  ") == "AB C 123")
        #expect(ServerBounds.bookingRef(String(repeating: "A", count: 250))?.unicodeScalars.count == 200)
        #expect(ServerBounds.bookingRef("A\t\u{85}\u{2028}B\r\nC") == "A B C")      // every White_Space run is one space
        #expect(ServerBounds.bookingRef("A \u{7} B") == "A B")                        // a control doesn't break a run
        #expect(ServerBounds.bookingRef("A\u{9F}B\u{0}C\u{7F}") == "ABC")              // C0 and C1 controls go
        #expect(ServerBounds.bookingRef(" \n\u{7} ") == nil && ServerBounds.bookingRef(nil) == nil)
        // A cut leaves no trailing space, and an emoji is never split.
        #expect(ServerBounds.bookingRef(String(repeating: "x", count: 199) + " yz") == String(repeating: "x", count: 199))
        let emoji = String(repeating: "a", count: 199) + "👍🏽"
        #expect(ServerBounds.bookingRef(emoji) == String(repeating: "a", count: 199))
        // Idempotent, so a bounded value never looks like an edit.
        for raw in ["  AB C\n123\u{7}  ", "A \u{7} B", String(repeating: "Ž ", count: 150), "PNR\u{85}7XK2"] {
            let once = ServerBounds.bookingRef(raw)
            #expect(ServerBounds.bookingRef(once) == once, "\(raw)")
        }
    }

    @Test func costsNeedBothPartsWithinRange() {
        #expect(ServerBounds.cost(1250, "gbp")! == (1250, "GBP"))
        #expect(ServerBounds.cost(0, "EUR")! == (0, "EUR"))
        #expect(ServerBounds.cost(ServerBounds.maxMinor, "JPY")! == (1_000_000_000, "JPY"))
        #expect(ServerBounds.cost(1250, "GB") == nil)
        #expect(ServerBounds.cost(-1, "GBP") == nil)
        #expect(ServerBounds.cost(1_000_000_001, "GBP") == nil)
        #expect(ServerBounds.cost(nil, "GBP") == nil && ServerBounds.cost(1250, nil) == nil)
        #expect(ServerBounds.cost(1250, "GBPX") == nil && ServerBounds.cost(1250, "G8P") == nil)
        #expect(ServerBounds.cost(1250, "ßbp") == nil && ServerBounds.cost(1250, "ＧＢＰ") == nil)   // ASCII letters only
    }

    @Test func dayDatesMustBeRealDates() {
        #expect(ServerBounds.dayDate("2026-02-29") == nil)
        #expect(ServerBounds.dayDate("2028-02-29") == "2028-02-29")
        #expect(ServerBounds.dayDate("2000-02-29") == "2000-02-29" && ServerBounds.dayDate("1900-02-29") == nil)
        #expect(ServerBounds.dayDate("٢٠٢٦-٠٦-٠٢") == nil)                         // ASCII digits only
        #expect(ServerBounds.dayDate("2026-06-31") == nil && ServerBounds.dayDate("2026-13-01") == nil)
        #expect(ServerBounds.dayDate("2026-6-2") == nil && ServerBounds.dayDate("2026-06-02T00:00") == nil)
        #expect(ServerBounds.dayDate("1969-12-31") == nil && ServerBounds.dayDate("1970-01-01") == "1970-01-01")
        #expect(ServerBounds.dayDate("9999-12-31") == "9999-12-31" && ServerBounds.dayDate(nil) == nil)
    }

    @Test func planTimesDropAnEndWithoutAStart() {
        #expect(ServerBounds.planTimes(start: 100, end: 50, duration: 30) == (100, nil, 30))
        #expect(ServerBounds.planTimes(start: 100, end: 200, duration: 30) == (100, 200, nil))
        #expect(ServerBounds.planTimes(start: nil, end: 200, duration: 30) == (nil, nil, 30))
        #expect(ServerBounds.planTimes(start: 100, end: 100, duration: nil) == (100, 100, nil))
        #expect(ServerBounds.planTimes(start: 0, end: 604_800, duration: 5) == (0, 604_800, nil))   // exactly a week
        #expect(ServerBounds.planTimes(start: 0, end: 604_801, duration: 5) == (0, nil, 5))
        #expect(ServerBounds.planTimes(start: 100, end: nil, duration: 0) == (100, nil, nil))
        #expect(ServerBounds.planTimes(start: 100, end: nil, duration: 10_081) == (100, nil, nil))
        #expect(ServerBounds.duration(10_080) == 10_080 && ServerBounds.duration(1) == 1 && ServerBounds.duration(0) == nil)
    }

    @Test func layoutsAndTravelModesAreLowercaseWords() {
        #expect(ServerBounds.layout("itinerary") == "itinerary" && ServerBounds.layout("board") == "board")
        #expect(ServerBounds.layout("Itinerary") == nil && ServerBounds.layout("") == nil && ServerBounds.layout("road trip") == nil)
        #expect(ServerBounds.layout(String(repeating: "a", count: 32)) != nil && ServerBounds.layout(String(repeating: "a", count: 33)) == nil)
        #expect(ServerBounds.travelMode("walk") == "walk" && ServerBounds.travelMode("Walk") == nil)
        #expect(ServerBounds.travelMode(String(repeating: "a", count: 16)) != nil && ServerBounds.travelMode(String(repeating: "a", count: 17)) == nil)
        #expect(ServerBounds.travelMode("métro") == nil && ServerBounds.travelMode(nil) == nil)
        #expect(ServerBounds.sortOrderInParent(5_000_000) == 1_000_000 && ServerBounds.sortOrderInParent(-5_000_000) == -1_000_000)
    }

    @Test func fitServerBoundsCoversPlanFields() {
        let item = ListItem(name: "Colosseum")
        item.place = Place(name: "  Colosseum  ", latitude: 41.8902104567, longitude: 12.4922312345, appleMapsID: "bad id",
                           timeZoneID: "Europe/Rome")
        item.bookingRef = "  AB C\n123\u{7}  "
        item.costMinor = 1_800
        item.currency = "eur"
        item.startAt = Date(timeIntervalSince1970: 1_780_389_000)
        item.endAt = Date(timeIntervalSince1970: 1_780_389_000 - 60)      // before the start
        item.durationMinutes = 90
        item.dayDate = "2026-02-30"
        item.travelModeToNext = "Walk"
        item.fitServerBounds()
        #expect(item.place == Place(name: "Colosseum", latitude: 41.89021, longitude: 12.492231, timeZoneID: "Europe/Rome"))
        #expect(item.bookingRef == "AB C 123")
        #expect(item.costMinor == 1_800 && item.currency == "EUR")
        #expect(item.endAt == nil && item.durationMinutes == 90 && item.startAt != nil)
        #expect(item.dayDate == nil && item.travelModeToNext == nil)

        // A cost that can't be stored goes as a pair; an end with a duration drops the duration.
        item.currency = "EURO"
        item.endAt = Date(timeIntervalSince1970: 1_780_389_000 + 3_600)
        item.fitServerBounds()
        #expect(item.costMinor == nil && item.currency == nil)
        #expect(item.endAt != nil && item.durationMinutes == nil)
        // Fitting again changes nothing.
        let fitted = SyncedItemFields(item)
        item.fitServerBounds()
        #expect(SyncedItemFields(item) == fitted)

        // Lists: the layout and the order.
        let list = ClearList(name: "Trip")
        list.layout = "Itinerary"
        list.sortOrderInParent = 2_000_000
        list.fitServerBounds()
        #expect(list.layout == nil && list.sortOrderInParent == 1_000_000)
    }
}
