//
//  TripCalendarTests.swift
//  ClearlistTests
//
//  Calendar export (holiday plan M9b §2): the `.ics` text byte for byte on the shared vectors in IcsVectors.json
//  (which Android's TripCalendarTest reads too), and the rules the vectors can't show on their own.
//

import Foundation
import Testing
@testable import Clearlist

private enum IcsVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: IcsVectorsBundleToken.self).url(forResource: "IcsVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("IcsVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("IcsVectors.json: \(error)")
        }
    }()

    static var cases: [[String: Any]] { root["cases"] as! [[String: Any]] }

    static func named(_ name: String) -> [String: Any] { cases.first { $0["name"] as? String == name }! }

    static func date(_ iso: String) -> Date {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.date(from: iso)!
    }

    private static func place(_ value: Any?) -> Place? {
        guard let p = value as? [String: Any] else { return nil }
        return Place(name: p["name"] as! String, address: p["address"] as? String,
                     latitude: p["lat"] as! Double, longitude: p["lng"] as! Double)
    }

    static func snapshot(_ row: [String: Any]) -> TripCalendar.Snapshot {
        let trip = row["trip"] as! [String: Any]
        let device = row["deviceZone"] as! String
        let nodes = (trip["nodes"] as! [[String: Any]]).map { n in
            TripCalendar.Node(id: UUID(uuidString: n["id"] as! String)!, parent: (n["parent"] as? String).flatMap(UUID.init(uuidString:)),
                              name: n["name"] as! String, zoneID: n["zone"] as? String ?? device,
                              firstDay: n["firstDay"] as? String, lastDay: n["lastDay"] as? String,
                              place: place(n["place"]), order: n["order"] as! Int)
        }
        let plans = (trip["plans"] as! [[String: Any]]).map { p in
            TripCalendar.Plan(id: UUID(uuidString: p["id"] as! String)!, node: UUID(uuidString: p["node"] as! String)!,
                              name: p["name"] as! String, dayDate: p["dayDate"] as? String,
                              startAt: (p["startAt"] as? String).map(date), endAt: (p["endAt"] as? String).map(date),
                              durationMinutes: p["durationMinutes"] as? Int, place: place(p["place"]),
                              bookingRef: p["bookingRef"] as? String, costMinor: p["costMinor"] as? Int,
                              currency: p["currency"] as? String, notes: p["notes"] as? String, link: p["link"] as? String,
                              crossedOut: p["crossedOut"] as! Bool, sortOrder: p["sortOrder"] as! Int)
        }
        return TripCalendar.Snapshot(title: row["title"] as! String, exportedAt: date(row["exportedAt"] as! String),
                                     nodes: nodes, plans: plans)
    }

    static func scope(_ row: [String: Any]) -> TripCalendar.Scope {
        let s = row["scope"] as! [String: Any]
        if s["kind"] as! String == "trip" { return .trip }
        return .day(node: UUID(uuidString: s["node"] as! String)!, day: s["day"] as! String)
    }

    static func ics(_ row: [String: Any]) -> String? { TripCalendar.ics(snapshot(row), scope: scope(row)) }
}

private final class IcsVectorsBundleToken {}

@MainActor
@Suite struct TripCalendarTests {
    @Test func icsVectorsMatch() {
        #expect(IcsVectors.cases.count == 19)
        for row in IcsVectors.cases {
            let name = row["name"] as! String
            let snapshot = IcsVectors.snapshot(row)
            let scope = IcsVectors.scope(row)
            #expect(TripCalendar.ics(snapshot, scope: scope) == row["ics"] as? String, "\(name)")
            var number: Int?
            if case .day(_, let day) = scope { number = TripCalendar.dayNumber(day, nodes: snapshot.nodes) }
            #expect(TripCalendar.fileName(title: snapshot.title, dayNumber: number) == row["fileName"] as? String, "\(name) file name")
        }
    }

    @Test func theNormativeCasesAreThere() {
        for name in ["london-day", "two-zones-fall-back", "lord-howe-half-hour", "utc-device"] {
            #expect(IcsVectors.named(name)["ics"] as? String != nil, "\(name)")
        }
        #expect(IcsVectors.named("empty")["ics"] is NSNull, "Only Ideas and crossed-out plans give nothing")
    }

    @Test func everyLineIsAtMost75OctetsAndEndsInCRLF() {
        for row in IcsVectors.cases {
            guard let ics = row["ics"] as? String else { continue }
            let name = row["name"] as! String
            #expect(ics.hasSuffix("\r\n"), "\(name) ends in CRLF")
            var lines = ics.components(separatedBy: "\r\n")
            #expect(lines.removeLast().isEmpty, "\(name): nothing after the last CRLF")
            for line in lines {
                #expect(line.utf8.count <= 75, "\(name): \(line)")
                #expect(!line.contains("\n") && !line.contains("\r"), "\(name): a bare line end")
                #expect(!line.isEmpty, "\(name): an empty line")
            }
            #expect(!ics.hasPrefix("\u{FEFF}"), "No BOM")
        }
    }

    @Test func foldingNeverSplitsAScalar() {
        let long = "SUMMARY:" + String(repeating: "東", count: 40) + String(repeating: "🗼", count: 30) + "e\u{301}x"
        let physical = TripCalendar.fold(long)
        #expect(physical.count > 3)
        for (index, line) in physical.enumerated() {
            #expect(line.utf8.count <= 75)
            if index > 0 { #expect(line.hasPrefix(" ")) }
        }
        #expect(physical.enumerated().map { $0.offset == 0 ? $0.element : String($0.element.dropFirst()) }.joined() == long, "Unfolding restores it")
        // 22 three-byte scalars after "SUMMARY:" make 74 octets; the 23rd would make 77.
        let japanese = TripCalendar.fold("SUMMARY:" + String(repeating: "あ", count: 30))
        #expect(japanese[0].unicodeScalars.count == 8 + 22)
        #expect(japanese[0].utf8.count == 74)
        // Exactly 75 is not folded; 76 is.
        #expect(TripCalendar.fold(String(repeating: "a", count: 75)).count == 1)
        #expect(TripCalendar.fold(String(repeating: "a", count: 76)) == [String(repeating: "a", count: 75), " a"])
        // A four-byte scalar at the edge moves whole to the next line.
        let edge = TripCalendar.fold(String(repeating: "a", count: 73) + "🗼")
        #expect(edge == [String(repeating: "a", count: 73), " 🗼"])
    }

    @Test func textEscapesBackslashFirst() {
        #expect(TripCalendar.text("a\\b;c,d\ne") == "a\\\\b\\;c\\,d\\ne")
        #expect(TripCalendar.text("\\;") == "\\\\\\;", "A backslash is escaped once, not again by the semicolon's")
        #expect(TripCalendar.text("one\r\ntwo\rthree\nfour") == "one\\ntwo\\nthree\\nfour")
        #expect(TripCalendar.text("a\tb") == "a b")
        #expect(TripCalendar.text("x\u{0}\u{7}\u{B}\u{1F}\u{7F}\u{80}\u{9F}y") == "xy")
        #expect(TripCalendar.text("quote \" stays") == "quote \" stays")
        #expect(TripCalendar.text("é 🗼 ・") == "é 🗼 ・", "Other scalars are untouched")
    }

    @Test func uidIsTheRecordIDSoReexportsUpdate() {
        let row = IcsVectors.named("two-zones-fall-back")
        let trip = IcsVectors.ics(row)!
        for id in ["55555555-5555-4555-8555-555555555555", "bbbbbbbb-0000-4000-8000-000000000002"] {
            #expect(trip.contains("UID:\(id)\r\n"))
        }
        let london = IcsVectors.named("london-day")
        let dayText = IcsVectors.ics(london)!
        var wholeTrip = london
        wholeTrip["scope"] = ["kind": "trip"]
        let tripText = IcsVectors.ics(wholeTrip)!
        let uid = "UID:11111111-1111-4111-8111-111111111111\r\n"
        #expect(dayText.contains(uid) && tripText.contains(uid), "A plan exported in a day file and in the trip file is one event")
        #expect(tripText.contains("UID:aaaaaaaa-0000-4000-8000-000000000001\r\n"), "The stop banner's UID is the node's")
    }

    @Test func sequenceGrowsWithTheExportTime() {
        var row = IcsVectors.named("london-day")
        func sequence(_ at: String) -> Int {
            row["exportedAt"] = at
            let ics = IcsVectors.ics(row)!
            let line = ics.components(separatedBy: "\r\n").first { $0.hasPrefix("SEQUENCE:") }!
            return Int(line.dropFirst(9))!
        }
        #expect(sequence("2026-11-12T10:00:00Z") == 454_200)
        #expect(sequence("2026-11-12T10:00:59Z") == 454_200)
        #expect(sequence("2026-11-12T10:01:00Z") == 454_201)
        #expect(sequence("2026-01-01T00:00:00Z") == 0)
        #expect(sequence("2025-06-01T00:00:00Z") == 0, "Never negative")
    }

    @Test func vtimezoneListsEveryTransitionInTheSpan() {
        let ics = IcsVectors.ics(IcsVectors.named("london-both-transitions"))!
        let zone = ics.components(separatedBy: "BEGIN:VTIMEZONE\r\n")[1].components(separatedBy: "END:VTIMEZONE\r\n")[0]
        #expect(zone == """
        TZID:Europe/London\r
        BEGIN:STANDARD\r
        DTSTART:19700101T000000\r
        TZOFFSETFROM:+0000\r
        TZOFFSETTO:+0000\r
        END:STANDARD\r
        BEGIN:DAYLIGHT\r
        DTSTART:20260329T010000\r
        TZOFFSETFROM:+0000\r
        TZOFFSETTO:+0100\r
        END:DAYLIGHT\r
        BEGIN:STANDARD\r
        DTSTART:20261025T020000\r
        TZOFFSETFROM:+0100\r
        TZOFFSETTO:+0000\r
        END:STANDARD\r

        """)
        #expect(ics.components(separatedBy: "BEGIN:VTIMEZONE").count == 2, "One VTIMEZONE for the zone")
        // A span with no clock change lists only the first observance.
        let london = TimeZone(identifier: "Europe/London")!
        let winter = TripTime.epoch(IcsVectors.date("2026-12-01T10:00:00Z"))
        let lines = TripCalendar.vtimezone(id: "Europe/London", zone: london, spans: [(winter, winter + 3_600)])
        #expect(lines.filter { $0 == "BEGIN:STANDARD" || $0 == "BEGIN:DAYLIGHT" }.count == 1)
        // Dublin's winter offset is its smallest, so it's STANDARD there too, whatever ICU's DST flag says.
        let dublin = IcsVectors.ics(IcsVectors.named("dublin-both-transitions"))!
        #expect(dublin.contains("BEGIN:DAYLIGHT\r\nDTSTART:20260329T010000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0100\r\n"))
        #expect(dublin.contains("TZOFFSETFROM:+0100\r\nTZOFFSETTO:+0000\r\nEND:STANDARD"))
        // Offsets: ±HHMM, with seconds only when they exist.
        #expect(TripCalendar.offsetText(-18_000) == "-0500")
        #expect(TripCalendar.offsetText(0) == "+0000")
        #expect(TripCalendar.offsetText(37_800) == "+1030")
        #expect(TripCalendar.offsetText(-4_001) == "-010641")
    }

    @Test func fixedOffsetZoneWritesUTC() {
        for id in ["UTC", "GMT", "Etc/UTC", "Etc/GMT", "GMT+0900", "+09:00", "UTC-3", "", "Not/AZone"] {
            #expect(TripCalendar.isUTCLike(id) || TimeZone(identifier: id) == nil, "\(id)")
        }
        for id in ["Europe/London", "Etc/GMT-3", "America/Argentina/Buenos_Aires", "Asia/Kolkata"] {
            #expect(!TripCalendar.isUTCLike(id), "\(id)")
        }
        let fixed = IcsVectors.ics(IcsVectors.named("fixed-offset-writes-utc"))!
        #expect(fixed.contains("DTSTART:20260602T010000Z\r\n") && fixed.contains("DTEND:20260602T013000Z\r\n"))
        #expect(!fixed.contains("VTIMEZONE") && !fixed.contains("TZID"))
        var unknown = IcsVectors.named("fixed-offset-writes-utc")
        var trip = unknown["trip"] as! [String: Any]
        var nodes = trip["nodes"] as! [[String: Any]]
        nodes[0]["zone"] = "Nowhere/Land"
        trip["nodes"] = nodes
        unknown["trip"] = trip
        #expect(IcsVectors.ics(unknown)!.contains("DTSTART:20260602T010000Z"), "A zone the system doesn't know reads as UTC")
        let etc = IcsVectors.ics(IcsVectors.named("etc-gmt-minus-3"))!
        #expect(etc.contains("TZID:Etc/GMT-3\r\n") && etc.contains("DTSTART;TZID=Etc/GMT-3:20260602T040000"))
    }

    @Test func ideasAndCrossedOutPlansAreLeftOut() {
        let london = IcsVectors.ics(IcsVectors.named("london-day"))!
        #expect(!london.contains("Kew Gardens"), "An Idea with a remembered time")
        #expect(!london.contains("Shard"), "A crossed-out plan")
        #expect(london.components(separatedBy: "BEGIN:VEVENT").count == 3)
        #expect(IcsVectors.ics(IcsVectors.named("empty")) == nil)
        // A checked plan is exported like any other.
        let id = UUID()
        let node = UUID()
        let snapshot = TripCalendar.Snapshot(
            title: "T", exportedAt: IcsVectors.date("2026-11-12T10:00:00Z"),
            nodes: [TripCalendar.Node(id: node, name: "T", zoneID: "UTC", firstDay: "2026-06-01", lastDay: "2026-06-01")],
            plans: [TripCalendar.Plan(id: id, node: node, name: "Done", dayDate: "2026-06-01")])
        #expect(TripCalendar.ics(snapshot, scope: .day(node: node, day: "2026-06-01"))?.contains("SUMMARY:Done") == true)
        #expect(TripCalendar.ics(snapshot, scope: .day(node: node, day: "2026-06-02")) == nil, "Another day has nothing")
        #expect(TripCalendar.ics(snapshot, scope: .day(node: UUID(), day: "2026-06-01")) == nil, "Another stop has nothing")
    }

    @Test func eventFieldsFollowTheRules() {
        // Order: stops by first day, then plans by day, untimed before timed, start, sort order.
        let day = IcsVectors.ics(IcsVectors.named("day-scope-zones-and-order"))!
        let summaries = day.components(separatedBy: "\r\n").filter { $0.hasPrefix("SUMMARY:") }
        #expect(summaries == ["SUMMARY:Untimed a", "SUMMARY:Untimed b", "SUMMARY:Earlier", "SUMMARY:Same time b", "SUMMARY:Later"])
        #expect(day.contains("X-WR-CALNAME:Day order · Day 2\r\n"))
        // A zero-length plan has no DTEND; an overnight one ends on the next local day.
        let zero = IcsVectors.ics(IcsVectors.named("zero-length"))!
        #expect(zero.contains("DTSTART;TZID=Europe/London:20260602T100000") && !zero.contains("DTEND;TZID"))
        #expect(IcsVectors.ics(IcsVectors.named("overnight"))!.contains("DTEND;TZID=Europe/London:20260603T023000"))
        // Costs at the ISO exponent, without symbols or grouping.
        #expect(TripCalendar.costText(2_400, code: "GBP") == "24.00 GBP")
        #expect(TripCalendar.costText(5, code: "GBP") == "0.05 GBP")
        #expect(TripCalendar.costText(3_500, code: "JPY") == "3500 JPY")
        #expect(TripCalendar.costText(12_346, code: "KWD") == "12.346 KWD")
        #expect(TripCalendar.costText(-500, code: "KWD") == "-0.500 KWD")
        #expect(TripCalendar.costText(123_456_789, code: "USD") == "1234567.89 USD")
        // Location: the address follows the name unless it starts with it.
        #expect(TripCalendar.location(Place(name: "Tokyo", address: "Japan", latitude: 0, longitude: 0)) == "Tokyo, Japan")
        #expect(TripCalendar.location(Place(name: "Tokyo", address: "TOKYO, Japan", latitude: 0, longitude: 0)) == "Tokyo")
        #expect(TripCalendar.location(Place(name: "Tokyo", address: "", latitude: 0, longitude: 0)) == "Tokyo")
        #expect(TripCalendar.title(rootName: "Trip", dayNumber: 3) == "Trip · Day 3")
        #expect(TripCalendar.title(rootName: "Trip", dayNumber: nil) == "Trip")
    }

    @Test func fileNameIsSanitised() {
        #expect(TripCalendar.fileName(title: "a/b:c*?", dayNumber: nil) == "a-b-c--.ics")
        #expect(TripCalendar.fileName(title: "London weekend", dayNumber: 2) == "London weekend - Day 2.ics")
        #expect(TripCalendar.fileName(title: "  a \t\n b\u{A0} \u{3000}c  ", dayNumber: nil) == "a -- b c.ics", "Controls become dashes, whitespace runs one space")
        #expect(TripCalendar.fileName(title: "x   y", dayNumber: nil) == "x y.ics")
        #expect(TripCalendar.fileName(title: "", dayNumber: nil) == "Trip.ics")
        #expect(TripCalendar.fileName(title: " \u{3000} ", dayNumber: 4) == "Trip - Day 4.ics")
        #expect(TripCalendar.fileName(title: "\"<>|\\", dayNumber: nil) == "-----.ics")
        let long = String(repeating: "n", count: 80)
        #expect(TripCalendar.fileName(title: long, dayNumber: nil) == String(repeating: "n", count: 60) + ".ics")
        // The cut falls on a grapheme boundary: a family emoji is 7 scalars and never half-kept.
        let family = "👨‍👩‍👧‍👦"
        let cut = TripCalendar.sanitisedName(String(repeating: "a", count: 55) + family)
        #expect(cut == String(repeating: "a", count: 55), "55 + 7 scalars is over 60")
        #expect(TripCalendar.sanitisedName(String(repeating: "a", count: 53) + family) == String(repeating: "a", count: 53) + family)
    }
}
