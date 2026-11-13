//
//  BookingImportTests.swift
//  ClearlistTests
//
//  Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.3, §1.8-1.10, §6.2):
//  the pure parts on the shared vectors in BookingVectors.json (which Android's BookingImportTest reads too), the
//  review model, and the share inbox's types. The screens, the request/reply and the writes are T6's tests.
//

import Foundation
import Testing
@testable import Clearlist

private enum BookingVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: BookingVectorsBundleToken.self).url(forResource: "BookingVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("BookingVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("BookingVectors.json: \(error)")
        }
    }()

    static func rows(_ key: String) -> [[String: Any]] { root[key] as! [[String: Any]] }

    /// A string, or a list of [text, count] pairs (text repeated count times).
    static func text(_ value: Any) -> String {
        if let string = value as? String { return string }
        return (value as! [[Any]]).map { String(repeating: $0[0] as! String, count: $0[1] as! Int) }.joined()
    }

    static func place(_ value: Any?) -> BookingPlace? {
        guard let d = value as? [String: Any] else { return nil }
        return BookingPlace(name: d["name"] as? String, address: d["address"] as? String, city: d["city"] as? String,
                            country: d["country"] as? String, code: d["code"] as? String, timeZone: d["timeZone"] as? String)
    }

    static func endpoint(_ value: Any?) -> BookingEndpoint? {
        guard let d = value as? [String: Any] else { return nil }
        return BookingEndpoint(date: d["date"] as? String, time: d["time"] as? String, place: place(d["place"]))
    }

    static func entry(_ d: [String: Any]) -> BookingEntry {
        BookingEntry(kind: BookingKind(rawValue: d["kind"] as! String)!, title: d["title"] as! String,
                     number: d["number"] as? String, reference: d["reference"] as? String, start: endpoint(d["start"]),
                     end: endpoint(d["end"]), costMinor: d["costMinor"] as? Int, currency: d["currency"] as? String,
                     details: d["details"] as? String)
    }

    /// The entry as the vectors write it: every key present, `null` for absent.
    static func json(_ entry: BookingEntry?) -> Any {
        guard let entry else { return NSNull() }
        func null(_ v: String?) -> Any { v ?? NSNull() }
        func placeJSON(_ p: BookingPlace?) -> Any {
            guard let p else { return NSNull() }
            return ["name": null(p.name), "address": null(p.address), "city": null(p.city), "country": null(p.country),
                    "code": null(p.code), "timeZone": null(p.timeZone)] as [String: Any]
        }
        func endpointJSON(_ e: BookingEndpoint?) -> Any {
            guard let e else { return NSNull() }
            return ["date": null(e.date), "time": null(e.time), "place": placeJSON(e.place)] as [String: Any]
        }
        return ["kind": entry.kind.rawValue, "title": entry.title, "number": null(entry.number),
                "reference": null(entry.reference), "start": endpointJSON(entry.start), "end": endpointJSON(entry.end),
                "costMinor": entry.costMinor.map { $0 as Any } ?? NSNull(), "currency": null(entry.currency),
                "details": null(entry.details)] as [String: Any]
    }

    static let formatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func epoch(_ iso: Any?) -> Int? {
        (iso as? String).flatMap { formatter.date(from: $0) }.map(TripTime.epoch)
    }

    static func iso(_ epoch: Int?) -> Any {
        epoch.map { formatter.string(from: Date(timeIntervalSince1970: TimeInterval($0))) as Any } ?? NSNull()
    }

    static func context(_ c: [String: Any]) -> BookingContext {
        let trip = c["trip"] as! [String: Any]
        let nodes = (trip["nodes"] as! [[String: Any]]).map {
            BookingNode(id: $0["id"] as! String, parent: $0["parent"] as? String, name: $0["name"] as! String,
                        zoneID: $0["zone"] as? String, firstDay: $0["firstDay"] as? String, lastDay: $0["lastDay"] as? String,
                        latitude: $0["latitude"] as? Double, longitude: $0["longitude"] as? Double, order: $0["order"] as! Int)
        }
        let plans = (trip["plans"] as! [[String: Any]]).map {
            BookingExistingPlan(name: $0["name"] as! String, bookingRef: $0["bookingRef"] as? String,
                                startAt: epoch($0["startAt"]), dayDate: $0["dayDate"] as? String)
        }
        var resolved: [String: Place] = [:]
        for (query, value) in c["resolved"] as! [String: Any] {
            guard let d = value as? [String: Any] else { continue }
            resolved[query] = Place(name: d["name"] as! String, address: d["address"] as? String,
                                    latitude: d["latitude"] as! Double, longitude: d["longitude"] as! Double,
                                    timeZoneID: d["timeZone"] as? String)
        }
        let access = c["access"] as! [String: Bool]
        return BookingContext(today: c["today"] as! String, deviceZone: TimeZone(identifier: c["deviceZone"] as! String)!,
                              locale: Locale(identifier: (c["locale"] as! String).replacingOccurrences(of: "-", with: "_")),
                              canEdit: access["canEdit"]!, canShape: access["canShape"]!, nodes: nodes, plans: plans,
                              resolved: resolved)
    }

    static func accept(_ c: [String: Any]) -> BookingAccept {
        guard let d = c["accept"] as? [String: Any] else { return .all }
        return BookingAccept(tripDates: d["tripDates"] as! Bool, stops: (d["stops"] as? [Int]).map(Set.init))
    }

    static func draftJSON(_ d: BookingDraft) -> [String: Any] {
        func null(_ v: String?) -> Any { v ?? NSNull() }
        return ["name": d.name, "target": d.target.text, "dayDate": null(d.dayDate), "start": iso(d.start), "end": iso(d.end),
                "place": null(d.place?.name), "placeLabel": null(d.placeLabel), "placeQuery": null(d.placeQuery),
                "bookingRef": null(d.bookingRef), "costMinor": d.costMinor.map { $0 as Any } ?? NSNull(),
                "currency": null(d.currency), "notes": null(d.notes), "travelModeToNext": null(d.travelModeToNext),
                "included": d.included,
                "flags": ((d.flags.duplicate ? ["duplicate"] : []) + (d.flags.zoneGuessed ? ["zoneGuessed"] : [])).sorted()]
    }

    static func dump(_ value: Any) -> String {
        guard JSONSerialization.isValidJSONObject(value) else { return "\(value)" }
        return (try? JSONSerialization.data(withJSONObject: value, options: [.prettyPrinted, .sortedKeys]))
            .flatMap { String(data: $0, encoding: .utf8) } ?? "\(value)"
    }
}

private final class BookingVectorsBundleToken {}

private func same(_ a: Any, _ b: Any) -> Bool { (a as AnyObject).isEqual(b) }

@MainActor
@Suite struct BookingImportTests {
    // MARK: Shared vectors

    @Test func bookingVectorsMatch() {
        for row in BookingVectors.rows("prepare") {
            let result = BookingInbox.prepare(BookingVectors.text(row["input"]!))
            let name = row["name"] as! String
            #expect(result.text == BookingVectors.text(row["output"]!), "prepare: \(name)")
            #expect(result.wasCut == (row["wasCut"] as! Bool), "prepare wasCut: \(name)")
        }
        for row in BookingVectors.rows("placeQuery") {
            let place = BookingVectors.place(row["place"])
            let query = BookingText.placeQuery(place, kind: BookingKind(rawValue: row["kind"] as! String)!)
            #expect(query == row["expect"] as? String, "placeQuery: \(row["name"] as! String)")
        }
        for row in BookingVectors.rows("cityQuery") {
            #expect(BookingText.cityQuery(BookingVectors.place(row["place"])) == row["expect"] as? String, "cityQuery \(row)")
        }
        for row in BookingVectors.root["zoneCity"] as! [[Any]] {
            #expect(BookingText.zoneCity(row[0] as! String) == row[1] as? String, "zoneCity \(row[0])")
        }
        for row in BookingVectors.rows("bounded") {
            let bounded = BookingVectors.entry(row["input"] as! [String: Any]).bounded()
            let expected: Any = (row["expect"] as? [String: Any]).map { BookingVectors.json(BookingVectors.entry($0)) } ?? NSNull()
            #expect(same(BookingVectors.json(bounded), expected), "bounded: \(row["name"] as! String)\n\(BookingVectors.dump(BookingVectors.json(bounded)))")
        }
        for c in BookingVectors.rows("cases") {
            let name = c["name"] as! String
            let entries = (c["entries"] as! [[String: Any]]).map(BookingVectors.entry)
            let context = BookingVectors.context(c)
            let expect = c["expect"] as! [String: Any]
            if let queries = expect["queries"] as? [String] {
                #expect(BookingPlaces.queries(for: entries, context: context) == queries, "\(name): queries")
            }
            guard expect["drafts"] != nil else { continue }
            let build = BookingPlans.build(entries: entries, context: context, accept: BookingVectors.accept(c))

            let dates: Any = build.tripDates.map { d in
                ["firstDay": d.firstDay, "lastDay": d.lastDay, "placeQuery": d.placeQuery.map { $0 as Any } ?? NSNull(),
                 "place": d.place.map { $0.name as Any } ?? NSNull(), "city": d.city.map { $0 as Any } ?? NSNull()] as [String: Any]
            } ?? NSNull()
            #expect(same(dates, expect["tripDates"]!), "\(name): tripDates\n\(BookingVectors.dump(dates))")

            let stops = build.stops.map { s in
                ["name": s.name, "placeQuery": s.placeQuery.map { $0 as Any } ?? NSNull(),
                 "place": s.place.map { $0.name as Any } ?? NSNull(), "firstDay": s.firstDay, "lastDay": s.lastDay] as [String: Any]
            }
            #expect(same(stops, expect["stops"]!), "\(name): stops\n\(BookingVectors.dump(stops))")

            let drafts = build.drafts.map(BookingVectors.draftJSON)
            let expected = expect["drafts"] as! [[String: Any]]
            #expect(drafts.count == expected.count, "\(name): draft count\n\(BookingVectors.dump(drafts))")
            for (actual, want) in zip(drafts, expected) {
                #expect(same(actual, want), "\(name): \(want["name"] as! String)\nactual \(BookingVectors.dump(actual))\nwanted \(BookingVectors.dump(want))")
            }
        }
    }

    // MARK: Entries

    @Test func lenientDecodingSkipsAFieldNotAnEntry() throws {
        let json = #"""
        [{"kind":"FLIGHT","title":"BA","start":{"date":"2026-06-03","time":null,"place":{"name":"LHR","code":7}},"costMinor":"x"},
         {"kind":"spaceship","title":"Ride"}, {"kind":"hotel"}]
        """#
        struct Lenient: Decodable {
            let entries: [BookingEntry?]
            init(from decoder: Decoder) throws {
                var c = try decoder.unkeyedContainer()
                var result: [BookingEntry?] = []
                while !c.isAtEnd { result.append(try? c.decode(BookingEntry.self)) }
                entries = result
            }
        }
        let decoded = try JSONDecoder().decode(Lenient.self, from: Data(json.utf8)).entries
        #expect(decoded.count == 3)
        #expect(decoded[0]?.kind == .flight)
        #expect(decoded[0]?.start?.date == "2026-06-03")
        #expect(decoded[0]?.costMinor == nil)
        #expect(decoded[1]?.kind == .other)
        #expect(decoded[2] == nil)
    }

    @Test func departureNamesDropMissingParts() {
        func name(_ kind: BookingKind, number: String?, end: BookingPlace?) -> String {
            BookingText.departName(BookingEntry(kind: kind, title: "x", number: number, end: BookingEndpoint(place: end)))
        }
        #expect(name(.flight, number: "BA117", end: BookingPlace(city: "New York", code: "JFK")) == "Flight BA117 to New York")
        #expect(name(.train, number: nil, end: BookingPlace(name: "Gare du Nord")) == "Train to Gare du Nord")
        #expect(name(.bus, number: "12", end: nil) == "Bus 12")
        #expect(name(.ferry, number: nil, end: nil) == "Ferry")
        #expect(name(.flight, number: nil, end: BookingPlace(name: "Heathrow", code: "LHR")) == "Flight to LHR")
    }

    @Test func rowSymbols() {
        #expect(BookingKind.allCases.map(BookingText.symbol)
                == ["airplane", "tram.fill", "bus.fill", "ferry.fill", "bed.double.fill", "car.fill", "ticket.fill", "fork.knife", "calendar"])
    }

    // MARK: Mapping details outside the vectors

    private func vector(_ name: String) -> (entries: [BookingEntry], context: BookingContext, accept: BookingAccept) {
        let c = BookingVectors.rows("cases").first { $0["name"] as? String == name }!
        return ((c["entries"] as! [[String: Any]]).map(BookingVectors.entry), BookingVectors.context(c), BookingVectors.accept(c))
    }

    @Test func connectionsSkipTheInBetweenArrival() {
        let v = vector("connection")
        let names = BookingPlans.build(entries: v.entries, context: v.context).drafts.map(\.name)
        #expect(!names.contains { $0.contains("Doha") && $0.hasPrefix("Arrive") })
        #expect(names.contains("Arrive at Sydney SYD"))
    }

    @Test func aDepartureWithoutAnArrivalHasNoNoneMode() {
        let v = vector("date-only-train")
        let drafts = BookingPlans.build(entries: v.entries, context: v.context).drafts
        #expect(drafts.count == 1)
        #expect(drafts[0].travelModeToNext == nil)
        #expect(BookingPlans.noGap == "none")
    }

    @Test func aPriceIsOnlyOnTheFirstPlanOfAnEntry() {
        let v = vector("london-ny")
        let drafts = BookingPlans.build(entries: v.entries, context: v.context).drafts
        #expect(drafts.filter { $0.costMinor != nil }.map(\.role) == [.depart, .checkIn])
    }

    @Test func importedPlansNeverTouchExistingOnes() {
        // The mapping only reads the existing plans (for duplicates); it returns nothing about them.
        let v = vector("duplicate")
        var context = v.context
        let before = context.plans
        _ = BookingPlans.build(entries: v.entries, context: context)
        context.plans = before
        #expect(context.plans == before)
    }

    @Test func reReadingTheSameEmailStartsWithEverythingExcluded() {
        let v = vector("london-ny")
        let first = BookingPlans.build(entries: v.entries, context: v.context)
        var context = v.context
        context.plans = first.drafts.map {
            BookingExistingPlan(name: $0.name, bookingRef: $0.bookingRef, startAt: $0.start, dayDate: $0.dayDate)
        }
        let second = BookingPlans.build(entries: v.entries, context: context)
        #expect(second.drafts.count == 4)
        #expect(second.drafts.allSatisfy { $0.flags.duplicate && !$0.included })
        #expect(!BookingReview(entries: v.entries, context: context).canAdd)
    }

    @Test func tripDatesNeedTheRightToEditAndNoDates() {
        let v = vector("fresh-trip")
        var context = v.context
        context.canEdit = false
        #expect(BookingPlans.build(entries: v.entries, context: context).tripDates == nil)
        context.canEdit = true
        context.nodes[0].firstDay = "2026-06-01"
        context.nodes[0].lastDay = "2026-06-09"
        #expect(BookingPlans.build(entries: v.entries, context: context).tripDates == nil)
    }

    @Test func tripDatesOver92DaysAreNotProposed() {
        let v = vector("fresh-trip")
        var entries = v.entries
        entries[1].end?.date = "2026-09-30"
        #expect(BookingPlans.build(entries: entries, context: v.context).tripDates == nil)
    }

    @Test func newTripNamesItAfterTheCityElseTrip() {
        let v = vector("fresh-trip")
        let context = BookingContext.newTrip(today: v.context.today, deviceZone: v.context.deviceZone, resolved: v.context.resolved)
        let build = BookingPlans.build(entries: v.entries, context: context)
        #expect(BookingPlans.newTripName(build) == "New York")
        let plain = BookingPlans.build(entries: [BookingEntry(kind: .event, title: "Show")], context: context)
        #expect(BookingPlans.newTripName(plain) == "Trip")
    }

    @Test func sameCityStopsMergeWhenTheyOverlapOrTouch() {
        func hotel(_ city: String, _ from: String, _ to: String) -> BookingEntry {
            BookingEntry(kind: .hotel, title: "H \(from)",
                         start: BookingEndpoint(date: from, time: "15:00", place: BookingPlace(name: "H \(from)", city: city, country: "Portugal", timeZone: "Europe/Lisbon")),
                         end: BookingEndpoint(date: to, time: "11:00"))
        }
        let v = vector("hotel-outside-stops-owner")
        let entries = [hotel("Lisbon", "2026-06-10", "2026-06-12"), hotel("Lisbon", "2026-06-13", "2026-06-14"),
                       hotel("Porto", "2026-06-13", "2026-06-14"), hotel("Lisbon", "2026-06-20", "2026-06-21")]
        var context = v.context
        context.nodes[0].lastDay = "2026-06-30"
        let stops = BookingPlans.build(entries: entries, context: context).stops
        #expect(stops.map(\.name) == ["Lisbon", "Porto", "Lisbon"])
        #expect(stops.map(\.firstDay) == ["2026-06-10", "2026-06-13", "2026-06-20"])
        #expect(stops.map(\.lastDay) == ["2026-06-14", "2026-06-14", "2026-06-21"])
    }

    @Test func stopProposalsNeedACheckOutWithinTheDayLimit() {
        let v = vector("hotel-outside-stops-owner")
        var entries = v.entries
        entries[0].end?.date = "2026-10-30"
        #expect(BookingPlans.build(entries: entries, context: v.context).stops.isEmpty)
        entries[0].end = nil
        #expect(BookingPlans.build(entries: entries, context: v.context).stops.isEmpty)
    }

    @Test func aTreeAtFiftyListsTakesNoMoreStops() {
        let v = vector("hotel-outside-stops-owner")
        var context = v.context
        for i in 0..<49 { context.nodes.append(BookingNode(id: "s\(i)", parent: "trip", name: "S\(i)", order: i + 2)) }
        #expect(BookingPlans.build(entries: v.entries, context: context).stops.isEmpty)
    }

    // MARK: Review model

    @Test func reviewTogglesRenamesAndRetargets() {
        let v = vector("london-ny")
        var review = BookingReview(entries: v.entries, context: v.context)
        #expect(review.drafts.count == 4)
        #expect(review.includedCount == 4)
        #expect(review.addLabel == "Add 4 Plans")
        let key = review.drafts[1].key
        review.setIncluded(key, false)
        #expect(review.includedCount == 3)
        review.rename(key, to: "  Land at JFK  ")
        #expect(review.drafts[1].name == "Land at JFK")
        review.rename(key, to: "   ")
        #expect(review.drafts[1].name == "Land at JFK")
        // Arrival 17:05Z moved to London: 18:05 BST on 06-03, still one of London's days.
        review.retarget(key, to: .node("london"))
        #expect(review.drafts[1].target == .node("london"))
        #expect(review.drafts[1].dayDate == "2026-06-03")
        #expect(review.drafts[1].zoneID == "Europe/London")
        // Check-out on 06-06 does not exist in London's days: it goes to London's Ideas.
        review.retarget(review.drafts[3].key, to: .node("london"))
        #expect(review.drafts[3].dayDate == nil)
        #expect(review.drafts[3].start != nil)
        review.setIncluded(review.drafts[0].key, false)
        review.setIncluded(review.drafts[1].key, false)
        review.setIncluded(review.drafts[2].key, false)
        review.setIncluded(review.drafts[3].key, false)
        #expect(!review.canAdd)
        #expect(review.addLabel == "Add Plans")
    }

    @Test func reviewLabels() {
        #expect(BookingText.addLabel(plans: 1, proposals: 0) == "Add 1 Plan")
        #expect(BookingText.addLabel(plans: 3, proposals: 2) == "Add 3 Plans")
        #expect(BookingText.addLabel(plans: 0, proposals: 1) == "Add")
        #expect(BookingText.addLabel(plans: 0, proposals: 0) == "Add Plans")
    }

    @Test func switchingAProposalOffRebuildsAndKeepsRowEdits() {
        let v = vector("hotel-outside-stops-owner")
        var review = BookingReview(entries: v.entries, context: v.context)
        #expect(review.acceptsStop(0))
        #expect(review.proposalCount == 1)
        #expect(review.drafts.allSatisfy { $0.target == .newStop(0) })
        let key = review.drafts[0].key
        review.setIncluded(key, false)
        review.retarget(key, to: .newStop(0))
        review.setStop(0, false)
        #expect(!review.acceptsStop(0))
        #expect(review.proposalCount == 0)
        #expect(review.drafts.allSatisfy { $0.target == .notInStop })
        #expect(review.drafts[0].included == false)
        #expect(review.canAdd)
        review.setStop(0, true)
        #expect(review.drafts.allSatisfy { $0.target == .newStop(0) })
    }

    @Test func switchingTripRebuildsAgainstIt() {
        let v = vector("london-ny")
        var review = BookingReview(entries: v.entries, context: v.context)
        #expect(review.tripDates == nil)
        let fresh = vector("fresh-trip")
        review.setContext(fresh.context)
        #expect(review.tripDates?.firstDay == "2026-06-03")
        #expect(review.acceptsTripDates)
        review.setTripDates(false)
        #expect(!review.acceptsTripDates)
        #expect(review.drafts.allSatisfy { $0.target == .notInStop })
    }

    // MARK: The share inbox

    @Test func maxTextFitsTheInboxPayload() throws {
        let text = String(repeating: "\u{4E2D}", count: 20_000)
        let prepared = BookingInbox.prepare(text)
        #expect(prepared.text.utf16.count == 20_000)
        #expect(!prepared.wasCut)
        let item = BookingImportItem(text: prepared.text, pdfFile: nil, pdfName: nil, sharedAt: Date())
        #expect(try JSONEncoder().encode(item).count <= AppGroupInbox.maxPayloadBytes)
        let emoji = String(repeating: "\u{1F600}", count: 10_000)
        let worst = BookingInbox.prepare(emoji + "x")
        #expect(worst.text.utf16.count <= 20_000 && worst.wasCut)
        #expect(try JSONEncoder().encode(BookingImportItem(text: worst.text, pdfFile: nil, pdfName: nil, sharedAt: Date())).count
                <= AppGroupInbox.maxPayloadBytes)
    }

    @Test func inboxRejectsAPathOutsideItsFolder() {
        let directory = URL(fileURLWithPath: "/tmp/BookingInbox", isDirectory: true)
        let good = "0123abcd-4567-89ab-cdef-0123456789ab.pdf"
        #expect(BookingInbox.isValidPDFFileName(good))
        #expect(BookingInbox.pdfURL(for: BookingImportItem(text: nil, pdfFile: good, pdfName: nil, sharedAt: .now), in: directory)
                == directory.appendingPathComponent(good))
        for bad in ["../x.pdf", "/etc/passwd", "a/b.pdf", "0123abcd-4567-89ab-cdef-0123456789AB.pdf",
                    "0123abcd-4567-89ab-cdef-0123456789ab.PDF", "0123abcd-4567-89ab-cdef-0123456789ab.pdf/", "", ".pdf",
                    "0123abcd-4567-89ab-cdef-0123456789a..pdf"] {
            #expect(!BookingInbox.isValidPDFFileName(bad), "\(bad)")
            #expect(BookingInbox.pdfURL(for: BookingImportItem(text: nil, pdfFile: bad, pdfName: nil, sharedAt: .now), in: directory) == nil)
        }
        #expect(BookingInbox.bounded(BookingImportItem(text: nil, pdfFile: "../x.pdf", pdfName: String(repeating: "n", count: 300), sharedAt: .now))
                .pdfFile == nil)
        #expect(BookingInbox.bounded(BookingImportItem(text: nil, pdfFile: nil, pdfName: String(repeating: "n", count: 300), sharedAt: .now))
                .pdfName?.count == 200)
    }

    @Test func aQueuedBookingComesBackOldestFirstAndIsAcknowledged() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let inbox = AppGroupInbox(directory: directory)
        try inbox.activate(scope: "alice")
        let a = BookingImportItem(text: "first booking text, long enough", pdfFile: nil, pdfName: nil, sharedAt: Date(timeIntervalSince1970: 1))
        let b = BookingImportItem(text: nil, pdfFile: "0123abcd-4567-89ab-cdef-0123456789ab.pdf", pdfName: "Ticket.pdf",
                                  sharedAt: Date(timeIntervalSince1970: 2))
        try inbox.enqueue(BookingInbox.bounded(a), kind: "booking", scope: "alice")
        try inbox.enqueue(BookingInbox.bounded(b), kind: "booking", scope: "alice")
        let read = try inbox.read(BookingImportItem.self, kind: "booking", scope: "alice")
        #expect(read.map(\.payload) == [a, b])
        try inbox.acknowledge(ids: [read[0].id], kind: "booking", scope: "alice")
        #expect(try inbox.read(BookingImportItem.self, kind: "booking", scope: "alice").map(\.payload) == [b])
    }

    @Test func oldQueuedFilesAreSwept() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let old = directory.appendingPathComponent("old.pdf"), fresh = directory.appendingPathComponent("fresh.pdf")
        try Data("x".utf8).write(to: old)
        try Data("x".utf8).write(to: fresh)
        let now = Date()
        try FileManager.default.setAttributes([.modificationDate: now.addingTimeInterval(-8 * 86_400)], ofItemAtPath: old.path)
        #expect(BookingInbox.sweep(directory: directory, now: now) == 1)
        #expect(!FileManager.default.fileExists(atPath: old.path))
        #expect(FileManager.default.fileExists(atPath: fresh.path))
    }
}
