//
//  PlaceTests.swift
//  ClearlistTests
//
//  Places and date ranges on a list's event (holiday plan M4,
//  docs/plans/designs/M4-places-weather.md §1, §4.2 and the Addendum): the
//  bounds, the "a place counts only while the text names it" rule, the two
//  merge groups and their wire rules, and MapKit's map items as places.
//

import CoreLocation
import Foundation
import MapKit
import Testing
@testable import Clearlist

private func utc(_ string: String) -> Date {
    ISO8601DateFormatter().date(from: string) ?? .distantPast
}

private let gb = Locale(identifier: "en_GB")
private let london = TimeZone(identifier: "Europe/London")!

private let sagrada = Place(name: "Sagrada Família", address: "Carrer de Mallorca, 401, Barcelona, Spain",
                            latitude: 41.403629, longitude: 2.174356, appleMapsID: "I6FD7B6A1B8C2D3E4",
                            timeZoneID: "Europe/Madrid")

/// A `grocery_lists` row as PostgREST sends it, with `extra` columns appended.
private func remoteList(_ extra: String = "") throws -> RemoteList {
    try JSONDecoder().decode(RemoteList.self, from: Data("""
    {"id":"\(UUID().uuidString.lowercased())","user_id":"\(UUID().uuidString.lowercased())","name":"Barcelona","emoji":"🏖️",
     "list_type":"packing","accent_color_hex":"#FF9500","updated_at":"2026-11-07T09:00:00.123456+00:00"\(extra)}
    """.utf8))
}

@MainActor
@Suite struct PlaceTests {

    /// Pushed by `isPresented` or `item`, Find a Place could freeze the sheet it opens in (`PlacePage` says how).
    @Test func findAPlaceIsPushedByValue() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        var pushes = 0
        for file in try FileManager.default.contentsOfDirectory(at: app, includingPropertiesForKeys: nil) where file.pathExtension == "swift" {
            let lines = try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n")
            for (index, line) in lines.enumerated() where line.contains(".navigationDestination(") {
                guard lines[index...min(index + 3, lines.count - 1)].contains(where: { $0.contains("PlaceSearchView(") }) else { continue }
                pushes += 1
                #expect(line.contains("(for: PlacePage.self)"), "\(file.lastPathComponent):\(index + 1)")
            }
        }
        #expect(pushes == 5, "Every sheet that opens it was read")
    }

    // MARK: Bounds

    @Test func placeBoundsKeepValidPlacesAndDropOthers() {
        // Coordinates: 6 decimals, half away from zero, -0 → 0, identical on Android.
        #expect(ServerBounds.coordinate(51.50735095) == 51.507351)
        #expect(ServerBounds.coordinate(-0.12775829) == -0.127758)
        #expect(ServerBounds.coordinate(-0.0000004) == 0.0)
        #expect(ServerBounds.coordinate(-0.0000004).sign == .plus)
        #expect(ServerBounds.coordinate(89.99999995) == 90.0)
        #expect(ServerBounds.coordinate(-180) == -180)

        func bounded(_ change: (inout Place) -> Void) -> Place? {
            var place = sagrada
            change(&place)
            return ServerBounds.place(place)
        }
        // Out of range or not a number: no place at all.
        #expect(bounded { $0.latitude = 90.0000001 } == nil)
        #expect(bounded { $0.latitude = -91 } == nil)
        #expect(bounded { $0.longitude = 181 } == nil)
        #expect(bounded { $0.latitude = .nan } == nil)
        #expect(bounded { $0.longitude = .infinity } == nil)
        #expect(bounded { $0.name = " \n " } == nil)
        #expect(ServerBounds.place(nil) == nil)
        #expect(bounded { $0.latitude = 89.99999995 }?.latitude == 90)

        // The name is trimmed, cut to 200 scalars at a character and trimmed again.
        #expect(bounded { $0.name = "  Sagrada Família \n" }?.name == "Sagrada Família")
        let long = String(repeating: "a", count: 199) + " é" + String(repeating: "b", count: 50)
        #expect(bounded { $0.name = long }?.name == String(repeating: "a", count: 199))
        #expect(bounded { $0.name = String(repeating: "é", count: 250) }?.name.unicodeScalars.count == 200)

        // The address goes on one line; nothing left means none.
        #expect(bounded { $0.address = " Carrer de Mallorca, 401 \r\n\r\n 08013 Barcelona\nSpain " }?.address
                == "Carrer de Mallorca, 401, 08013 Barcelona, Spain")
        #expect(bounded { $0.address = " \n \r " }.map { $0.address == nil } == true)
        #expect(bounded { $0.address = String(repeating: "x", count: 600) }?.address?.count == 500)

        // The Maps ID and the zone are dropped when invalid, never cut; the place stays.
        #expect(bounded { $0.appleMapsID = "I6FD 7B6A" }?.appleMapsID == nil)
        #expect(bounded { $0.appleMapsID = String(repeating: "I", count: 201) }?.appleMapsID == nil)
        #expect(bounded { $0.appleMapsID = String(repeating: "I", count: 200) }?.appleMapsID?.count == 200)
        #expect(bounded { $0.appleMapsID = "Iñ" }?.appleMapsID == nil)
        #expect(bounded { $0.appleMapsID = "" }?.appleMapsID == nil)
        for zone in ["Europe/London", "America/Argentina/Buenos_Aires", "Etc/GMT+10", "UTC", "America/Port-au-Prince"] {
            #expect(bounded { $0.timeZoneID = zone }?.timeZoneID == zone)
        }
        for zone in ["Europe/London/X/Y", "../etc", "1Europe", "Europe//London", "Europe/", "/London", "Europe/Lon don",
                     String(repeating: "A", count: 65), ""] {
            #expect(bounded { $0.timeZoneID = zone }?.timeZoneID == nil, "\(zone)")
        }

        // Idempotent.
        let cases: [Place] = [
            sagrada,
            Place(name: long, address: " a \n b ", latitude: 51.50735095, longitude: -0.12775829),
            Place(name: "x", address: String(repeating: "y ", count: 300), latitude: -0.0000004, longitude: 179.9999999,
                  appleMapsID: "I~!", timeZoneID: "Etc/GMT-14"),
        ]
        for place in cases {
            let once = ServerBounds.place(place)
            #expect(once != nil)
            #expect(ServerBounds.place(once) == once)
        }
    }

    @Test func aStructuredPlaceCountsOnlyWhileTheTextNamesIt() {
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.place = sagrada
        #expect(list.effectivePlace == nil)          // no text
        list.eventPlace = sagrada.name
        #expect(list.effectivePlace == sagrada)
        #expect(list.placeTimeZoneID == "Europe/Madrid")

        // An older build edits or clears the text: the place no longer counts.
        list.eventPlace = "Sagrada Familia"
        #expect(list.effectivePlace == nil)
        list.eventPlace = nil
        #expect(list.effectivePlace == nil)
        // Canonically equal isn't equal: the server compares scalars.
        list.eventPlace = "Sagrada Fami\u{0301}lia"
        #expect(list.eventPlace == sagrada.name)
        #expect(list.effectivePlace == nil)

        // A raw place outside the bounds never counts.
        list.eventPlace = sagrada.name
        list.placeLatitude = 95
        #expect(list.effectivePlace == nil)
        list.placeLatitude = sagrada.latitude

        // Fitting keeps the pair a pair.
        list.place = Place(name: " Park Güell ", latitude: 41.41449251, longitude: 2.15269731)
        list.eventPlace = " Park Güell "
        list.fitServerBounds()
        #expect(list.eventPlace == "Park Güell")
        #expect(list.placeName == "Park Güell")
        #expect(list.placeLatitude == 41.414493)
        #expect(list.effectivePlace?.name == "Park Güell")
        // ...and drops a place that can't be bounded, keeping the text.
        list.placeLongitude = 200
        list.fitServerBounds()
        #expect(list.place == nil && list.placeName == nil && list.placeLongitude == nil)
        #expect(list.eventPlace == "Park Güell")

        // Clearing the place clears all six fields.
        list.place = sagrada
        list.place = nil
        #expect([list.placeName, list.placeAddress, list.placeMapsID, list.placeTimeZoneID].allSatisfy { $0 == nil })
        #expect(list.placeLatitude == nil && list.placeLongitude == nil)
    }

    @Test func eventEndDropsWithoutAStartOrBeforeIt() {
        let start = utc("2026-11-20T09:00:00Z")
        #expect(ServerBounds.eventEnd(nil, start: start) == nil)
        #expect(ServerBounds.eventEnd(start, start: nil) == nil)
        #expect(ServerBounds.eventEnd(start.addingTimeInterval(-1), start: start) == nil)
        #expect(ServerBounds.eventEnd(start, start: start) == start)
        // Whole seconds, as stored: a later sub-second start in the same second still keeps the end.
        #expect(ServerBounds.eventEnd(start.addingTimeInterval(0.2), start: start.addingTimeInterval(0.7)) != nil)
        let end = start.addingTimeInterval(3 * 86_400)
        #expect(ServerBounds.eventEnd(end, start: start) == end)
        #expect(ServerBounds.eventEnd(.distantFuture, start: start) == nil)

        let list = ClearList(name: "Barcelona", listType: .packing)
        list.eventEndDate = end
        #expect(list.effectiveEventEnd == nil)       // no start
        #expect(SyncedListMetadata(list).eventEndAt == nil)
        list.eventDate = start
        #expect(list.effectiveEventEnd == end)
        #expect(SyncedListMetadata(list).eventEndAt == 1_795_165_200 + 3 * 86_400)
        // An older build moves the start past the end: the end no longer counts, and fitting drops it.
        list.eventDate = end.addingTimeInterval(60)
        #expect(list.effectiveEventEnd == nil)
        list.fitServerBounds()
        #expect(list.eventEndDate == nil)
    }

    @Test func endsMoreThan366DaysAfterTheStartAreDropped() throws {
        let start = utc("2026-11-20T09:00:00Z")
        let longest = start.addingTimeInterval(366 * 86_400)
        #expect(ServerBounds.eventEnd(longest, start: start) == longest)
        #expect(ServerBounds.eventEnd(longest.addingTimeInterval(1), start: start) == nil)
        #expect(ServerBounds.eventEndSeconds(366 * 86_400, start: 0) == 366 * 86_400)
        #expect(ServerBounds.eventEndSeconds(366 * 86_400 + 1, start: 0) == nil)

        // Never sent, and fitted away.
        let list = ClearList(name: "Gap year", listType: .packing)
        list.eventDate = start
        list.eventEndDate = longest.addingTimeInterval(1)
        #expect(SyncedListMetadata(list).eventEndAt == nil)
        #expect(SyncedListMetadata(list).eventFields["event_end_at"] == nil)
        #expect(list.effectiveEventEnd == nil)
        list.fitServerBounds()
        #expect(list.eventEndDate == nil)

        // A remote end that far out reads as none.
        let remote = try remoteList(#","event_at":"2026-11-20T09:00:00+00:00","event_end_at":"2027-11-22T09:00:00+00:00""#)
        #expect(SyncedListMetadata(remote).eventEndAt == nil)
    }

    @Test func infiniteTimestampsReadAsAbsent() throws {
        for word in ["infinity", "-infinity", "Infinity", "+infinity"] {
            #expect(SupabaseTimestamp.parse(word) == nil, "\(word)")
        }
        let remote = try remoteList(#","event_at":"infinity","event_end_at":"-infinity","event_place":"Hall""#)
        let fields = SyncedListMetadata(remote)
        #expect(fields.eventAt == nil && fields.eventEndAt == nil)
        #expect(fields.eventPlace == "Hall")
        // An infinite end with a real start is no end either.
        let open = try remoteList(#","event_at":"2026-11-20T09:00:00+00:00","event_end_at":"infinity""#)
        #expect(SyncedListMetadata(open).eventAt == 1_795_165_200)
        #expect(SyncedListMetadata(open).eventEndAt == nil)
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.eventDate = utc("2026-11-20T09:00:00Z")
        list.eventEndDate = utc("2026-11-23T09:00:00Z")
        fields.apply(to: list)
        #expect(list.eventDate == nil && list.eventEndDate == nil)
    }

    // MARK: Sync

    @Test func placeAndDatesSyncAsGroupsOnlyOnceSet() throws {
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.eventDate = utc("2026-11-20T09:00:00Z")
        list.eventPlace = "Barcelona"
        let plain = SyncedListMetadata(list)
        // Never set: no end and no place columns, in full rows or first pushes.
        #expect(Set(plain.eventFields.keys) == ["event_at", "event_place"])
        #expect(Set(plain.changes(since: nil).keys).isDisjoint(with: ["event_end_at", "place_name", "place_lat"]))

        // A date move on a list that never had an end sends the start alone.
        list.eventDate = utc("2026-11-21T09:00:00Z")
        let moved = SyncedListMetadata(list)
        #expect(Set(moved.changes(since: plain).keys) == ["event_at"])
        // A text edit on a list that never had a place sends the text alone.
        list.eventPlace = "Barcelona, Spain"
        let renamed = SyncedListMetadata(list)
        #expect(Set(renamed.changes(since: moved).keys) == ["event_place"])

        // An end and a place: each group travels whole.
        list.eventEndDate = utc("2026-11-23T18:00:00Z")
        let dated = SyncedListMetadata(list)
        let dates = dated.changes(since: renamed)
        #expect(Set(dates.keys) == ["event_at", "event_end_at"])
        #expect(dates["event_at"] as? String == "2026-11-21T09:00:00Z")
        #expect(dates["event_end_at"] as? String == "2026-11-23T18:00:00Z")

        var noAddress = sagrada
        noAddress.address = nil
        noAddress.appleMapsID = nil
        list.place = noAddress
        list.eventPlace = noAddress.name
        let placed = SyncedListMetadata(list)
        let pick = placed.changes(since: dated)
        #expect(Set(pick.keys) == ["event_place", "place_name", "place_lat", "place_lng", "place_address", "place_maps_id", "place_tz"])
        #expect(pick["event_place"] as? String == "Sagrada Família")
        #expect(pick["place_name"] as? String == "Sagrada Família")
        #expect(pick["place_lat"] as? Double == 41.403629)
        #expect(pick["place_lng"] as? Double == 2.174356)
        #expect(pick["place_address"] is NSNull && pick["place_maps_id"] is NSNull)
        #expect(pick["place_tz"] as? String == "Europe/Madrid")

        // Full rows carry both groups once set (missing optionals as null).
        let row = SupabaseRows.list(list, userID: nil)
        #expect(row["event_end_at"] as? String == "2026-11-23T18:00:00Z")
        #expect(row["place_name"] as? String == "Sagrada Família")
        #expect(row["place_address"] is NSNull)
        #expect(Set(placed.eventFields.keys) == ["event_at", "event_end_at", "event_place", "place_name", "place_lat",
                                                 "place_lng", "place_address", "place_maps_id", "place_tz"])

        // Only the end moves: the start goes with it.
        list.eventEndDate = utc("2026-11-24T18:00:00Z")
        let longer = SyncedListMetadata(list)
        #expect(Set(longer.changes(since: placed).keys) == ["event_at", "event_end_at"])
        // Clearing the end sends an explicit null.
        list.eventEndDate = nil
        let ended = SyncedListMetadata(list)
        #expect(ended.changes(since: longer)["event_end_at"] is NSNull)
        #expect(ended.changes(since: longer)["event_at"] as? String == "2026-11-21T09:00:00Z")
        // Removing the place sends all six as null, with the text.
        list.place = nil
        list.eventPlace = nil
        let removed = SyncedListMetadata(list)
        let clear = removed.changes(since: ended)
        #expect(clear["event_place"] is NSNull)
        for column in ["place_name", "place_lat", "place_lng", "place_address", "place_maps_id", "place_tz"] {
            #expect(clear[column] is NSNull, "\(column)")
        }
        // A rename alone never touches the event groups.
        list.name = "Barça"
        #expect(Set(SyncedListMetadata(list).changes(since: removed).keys) == ["name"])
        // The applied fields come back as the same snapshot.
        let copy = ClearList(name: "Copy", listType: .packing)
        placed.apply(to: copy)
        #expect(SyncedListMetadata(copy).eventEndAt == placed.eventEndAt)
        #expect(copy.place == placed.place && copy.eventPlace == placed.eventPlace)
        #expect(copy.effectivePlace == placed.place)
    }

    /// M3/M4 review 9 and 10: text is compared scalar by scalar, and a place the text no longer names isn't sent.
    @Test func placeTextComparesByScalarAndAStalePlaceIsNeverSent() {
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.place = sagrada
        list.eventPlace = sagrada.name
        let baseline = SyncedListMetadata(list)
        #expect(baseline.place == sagrada)

        // NFC and NFD spellings are one string to Swift, two to the server.
        var decomposed = baseline
        decomposed.eventPlace = "Sagrada Fami\u{0301}lia"
        #expect(decomposed.eventPlace == baseline.eventPlace)
        #expect(decomposed != baseline)
        #expect(decomposed.changes(since: baseline)["event_place"] as? String == "Sagrada Fami\u{0301}lia")
        // Nothing changed locally: the merge keeps the remote text; a respelling is a real local change.
        #expect(baseline.merging(local: baseline, baseline: baseline) == baseline)
        #expect(baseline.merging(local: decomposed, baseline: baseline) == decomposed)
        var remote = baseline
        remote.eventPlace = "Elsewhere"
        #expect(remote.merging(local: decomposed, baseline: baseline).eventPlace?.unicodeScalars.count
                == "Sagrada Fami\u{0301}lia".unicodeScalars.count)

        // An older build edits the text and leaves the place fields behind: only the text goes.
        list.eventPlace = "Sagrada Familia"
        let stale = SyncedListMetadata(list)
        #expect(stale.place == nil && stale.eventPlace == "Sagrada Familia")
        #expect(stale.changes(since: baseline)["place_name"] is NSNull)
    }

    @Test func placeGroupMergesAsAWhole() {
        let list = ClearList(name: "Barcelona", listType: .packing)
        list.eventDate = utc("2026-11-20T09:00:00Z")
        list.eventPlace = "Barcelona"
        let baseline = SyncedListMetadata(list)

        // Here: the text edited (no place). There: a place picked. The local group wins whole.
        list.eventPlace = "Barcelona old town"
        let local = SyncedListMetadata(list)
        var remote = baseline
        remote.eventPlace = sagrada.name
        remote.place = sagrada
        let merged = remote.merging(local: local, baseline: baseline)
        #expect(merged.eventPlace == "Barcelona old town")
        #expect(merged.place == nil)

        // Here: an end. There: a new start. The local dates win whole.
        var withEnd = baseline
        withEnd.eventEndAt = baseline.eventAt.map { $0 + 3 * 86_400 }
        var moved = baseline
        moved.eventAt = baseline.eventAt.map { $0 + 7 * 86_400 }
        let dates = moved.merging(local: withEnd, baseline: baseline)
        #expect(dates.eventAt == baseline.eventAt)
        #expect(dates.eventEndAt == withEnd.eventEndAt)

        // Untouched groups take the server's: its place pick lands with its text.
        let pick = remote.merging(local: withEnd, baseline: baseline)
        #expect(pick.eventPlace == sagrada.name && pick.place == sagrada)
        #expect(pick.eventEndAt == withEnd.eventEndAt)

        // Through the journal: the pending edit is sent as its whole group.
        var journal = ListMetadataJournal()
        _ = journal.receive(baseline, local: baseline, listID: list.id)
        journal.record(local, listID: list.id)
        _ = journal.receive(remote, local: local, listID: list.id)
        let entry = journal.pending[list.id.uuidString]
        let patch = entry.map { $0.fields.changes(since: $0.baseline) } ?? [:]
        #expect(patch["event_place"] as? String == "Barcelona old town")
        #expect(patch["place_name"] is NSNull)
    }

    @Test func remoteListsCarryPlacesAndOlderServersSendNone() throws {
        let full = try remoteList("""
        ,"event_at":"2026-11-20T09:00:00+00:00","event_end_at":"2026-11-23T18:00:00.000000+00:00",
        "event_place":"Sagrada Família","place_name":"Sagrada Família","place_address":"Carrer de Mallorca, 401",
        "place_lat":41.403629,"place_lng":2.174356,"place_maps_id":"I6FD7B6A1B8C2D3E4","place_tz":"Europe/Madrid"
        """)
        let fields = SyncedListMetadata(full)
        #expect(fields.eventAt == 1_795_165_200)
        #expect(fields.eventEndAt == 1_795_165_200 + 3 * 86_400 + 9 * 3600)
        #expect(fields.place == Place(name: "Sagrada Família", address: "Carrer de Mallorca, 401", latitude: 41.403629,
                                      longitude: 2.174356, appleMapsID: "I6FD7B6A1B8C2D3E4", timeZoneID: "Europe/Madrid"))
        let list = ClearList(name: "Barcelona", listType: .packing)
        fields.apply(to: list)
        #expect(list.effectivePlace?.timeZoneID == "Europe/Madrid")
        #expect(list.effectiveEventEnd == utc("2026-11-23T18:00:00Z"))

        // A server before 20261107140000, explicit nulls, a half place and an end before the start: none.
        let older = try remoteList(#","event_at":"2026-11-20T09:00:00+00:00","event_place":"Hall""#)
        #expect(SyncedListMetadata(older).eventEndAt == nil && SyncedListMetadata(older).place == nil)
        let nulls = try remoteList(#","event_end_at":null,"place_name":null,"place_lat":null,"place_lng":null,"place_tz":null"#)
        #expect(SyncedListMetadata(nulls).place == nil)
        let half = try remoteList(#","event_place":"Hall","place_name":"Hall","place_lat":51.5"#)
        #expect(SyncedListMetadata(half).place == nil)
        let backwards = try remoteList(#","event_at":"2026-11-20T09:00:00Z","event_end_at":"2026-11-19T09:00:00Z""#)
        #expect(SyncedListMetadata(backwards).eventEndAt == nil)
        let endOnly = try remoteList(#","event_end_at":"2026-11-19T09:00:00Z""#)
        #expect(SyncedListMetadata(endOnly).eventEndAt == nil)
    }

    @Test func remotePlacesAreBoundedSoTheyDontEcho() throws {
        let list = ClearList(name: "Barcelona", listType: .packing)
        let first = try remoteList()
        var journal = ListMetadataJournal()
        let start = journal.receive(SyncedListMetadata(first), local: SyncedListMetadata(list), listID: list.id)
        start.apply(to: list)
        journal.record(SyncedListMetadata(list), listID: list.id)
        #expect(journal.pending.isEmpty)

        // Another writer stored 8 decimals and a Maps ID this app drops: bounded on receive, so applying it is no edit.
        let precise = try remoteList("""
        ,"event_place":"Sagrada Família","place_name":"Sagrada Família","place_lat":41.40362949,"place_lng":2.17435551,
        "place_maps_id":"bad id","place_tz":"Europe/Madrid"
        """)
        let fields = SyncedListMetadata(precise)
        #expect(fields.place?.latitude == 41.403629 && fields.place?.longitude == 2.174356)
        #expect(fields.place?.appleMapsID == nil && fields.place?.timeZoneID == "Europe/Madrid")
        let merged = journal.receive(fields, local: SyncedListMetadata(list), listID: list.id)
        merged.apply(to: list)
        #expect(list.placeLatitude == 41.403629)
        journal.record(SyncedListMetadata(list), listID: list.id)
        list.fitServerBounds()
        journal.record(SyncedListMetadata(list), listID: list.id)
        #expect(journal.pending.isEmpty)
        #expect(list.effectivePlace?.name == "Sagrada Família")
    }

    @Test func journalEntriesWithoutPlacesStillDecode() throws {
        let id = UUID()
        let older = Data("""
        {"pending":{"\(id.uuidString)":{"fields":{"name":"Party","emoji":"🎉","accentColorHex":"#FF2D55",
         "eventAt":1795165200,"eventPlace":"Hall"},"baseline":{"name":"Party","emoji":"🎉","accentColorHex":"#FF2D55"},
         "revision":"\(UUID().uuidString)"}},
         "acknowledged":{"\(id.uuidString)":{"name":"Party","emoji":"🎉","accentColorHex":"#FF2D55"}}}
        """.utf8)
        let journal = try JSONDecoder().decode(ListMetadataJournal.self, from: older)
        let entry = try #require(journal.pending[id.uuidString])
        #expect(entry.fields.eventEndAt == nil && entry.fields.place == nil)
        #expect(entry.fields.eventPlace == "Hall")
        #expect(Set(entry.fields.changes(since: entry.baseline).keys) == ["event_at", "event_place"])

        // And a journal with them round-trips.
        var fields = entry.fields
        fields.eventEndAt = 1_795_165_200 + 86_400
        fields.place = sagrada
        let decoded = try JSONDecoder().decode(SyncedListMetadata.self, from: JSONEncoder().encode(fields))
        #expect(decoded == fields)
    }

    // MARK: MapKit

    @Test func placeFromAMapItemUsesItsNameCoordinatesAndZone() throws {
        let address = try #require(MKAddress(fullAddress: "Carrer de Mallorca, 401, 08013 Barcelona, Spain",
                                             shortAddress: "Carrer de Mallorca, 401, Barcelona"))
        let item = MKMapItem(location: CLLocation(latitude: 41.40362949, longitude: 2.17435551), address: address)
        item.name = "Sagrada Família"
        item.timeZone = TimeZone(identifier: "Europe/Madrid")
        let place = try #require(PlaceSearch.place(from: item, title: "Sagrada Fam", subtitle: "Barcelona"))
        #expect(place.name == "Sagrada Família")
        #expect(place.address == "Carrer de Mallorca, 401, Barcelona")
        #expect(place.latitude == 41.403629 && place.longitude == 2.174356)
        #expect(place.timeZoneID == "Europe/Madrid")
        #expect(place.timeZone.identifier == "Europe/Madrid")
        #expect(place.appleMapsID == item.identifier?.rawValue)

        // Without a name or an address, the suggestion's title and subtitle stand in.
        let bare = MKMapItem(location: CLLocation(latitude: 51.5007, longitude: -0.1246), address: nil)
        bare.name = "  "
        let fallback = try #require(PlaceSearch.place(from: bare, title: "Big Ben", subtitle: "London, England"))
        #expect(fallback.name == "Big Ben" && fallback.address == "London, England")
        #expect(fallback.timeZoneID == nil)
    }

    /// F7 §3 (docs/plans/designs/F7-suggest-dont-decide.md): a search centred on a point (Add Stay's leg) asks near it;
    /// one without asks with no point.
    @Test func placeSearchLooksNearTheStaysStop() {
        let capeTown = TravelPoint(lat: -33.9249, lng: 18.4241)
        let completer = FakeCompleter()
        let search = PlaceSearch(completer: completer, near: capeTown)
        search.query = "table bay"
        #expect(completer.fragments == ["table bay"])
        #expect(completer.nears == [capeTown])

        let plain = FakeCompleter()
        let anywhere = PlaceSearch(completer: plain)
        anywhere.query = "table bay"
        #expect(plain.nears == [nil])
    }

    @Test func placeSearchShowsTheFirstEightSuggestionsAndResolvesTheTappedOne() async {
        let completer = FakeCompleter()
        let search = PlaceSearch(completer: completer)
        search.query = "s"
        #expect(completer.fragments.isEmpty)        // under 2 characters: nothing asked
        search.query = "  sa  "
        #expect(completer.fragments == ["sa"])
        #expect(search.isSearching && !search.showsNoResults)

        completer.onResults?((0..<10).map { PlaceCompletion(title: "Place \($0)", subtitle: "Somewhere \($0)") })
        #expect(search.suggestions.count == 8)
        #expect(search.suggestions[3] == .init(id: 3, title: "Place 3", subtitle: "Somewhere 3"))
        #expect(!search.isSearching && !search.failed)

        completer.resolved = Place(name: "  Place 3 ", latitude: 41.40362949, longitude: 2.17435551, timeZoneID: "Europe/Madrid")
        let place = await search.resolve(search.suggestions[3])
        #expect(place?.name == "Place 3" && place?.latitude == 41.403629)
        #expect(completer.resolvedTitles == ["Place 3"])
        #expect(!search.isResolving && !search.resolveFailed)

        completer.resolved = nil
        #expect(await search.resolve(search.suggestions[0]) == nil)
        #expect(search.resolveFailed)

        // No results, then a failure, then a short query clears everything.
        completer.onResults?([])
        #expect(search.showsNoResults)
        search.query = "sag"
        completer.onFailure?()
        #expect(search.failed && search.suggestions.isEmpty && !search.showsNoResults)
        search.query = "s"
        #expect(search.suggestions.isEmpty && !search.failed && completer.cancels > 0)
        completer.onResults?([PlaceCompletion(title: "Late", subtitle: "")])
        #expect(search.suggestions.isEmpty)          // a late answer for a cleared query
    }

    // MARK: Ranges

    @Test func eventRangeTextReadsOneDayOrSeveral() {
        let start = utc("2026-11-20T09:00:00Z")
        // `when` is the system's en_GB form ("Fri 20 Nov at 09:00" on iOS 26); the range adds to it.
        let when = EventText.when(start, locale: gb, timeZone: london)
        #expect(when.hasPrefix("Fri 20 Nov") && when.hasSuffix("09:00"))
        #expect(EventText.range(start, nil, locale: gb, timeZone: london) == when)
        #expect(EventText.range(start, utc("2026-11-20T23:00:00Z"), locale: gb, timeZone: london) == when + "–23:00")
        #expect(EventText.range(start, utc("2026-11-23T18:00:00Z"), locale: gb, timeZone: london) == when + " – Mon 23 Nov")
        // The same local day is the reader's zone's: 23:30 in London is the next day in Tokyo.
        let tokyoDay = TimeZone(identifier: "Asia/Tokyo")!
        #expect(EventText.range(start, utc("2026-11-20T15:30:00Z"), locale: gb, timeZone: tokyoDay)
                == EventText.when(start, locale: gb, timeZone: tokyoDay) + " – Sat 21 Nov")

        // The local days a range covers, in the place's zone.
        let tokyo = TimeZone(identifier: "Asia/Tokyo")!
        #expect(EventRange.days(start: utc("2026-11-20T23:30:00Z"), end: nil, in: london) == ["2026-11-20"])
        #expect(EventRange.days(start: utc("2026-11-20T23:30:00Z"), end: nil, in: tokyo) == ["2026-11-21"])
        #expect(EventRange.days(start: start, end: utc("2026-11-23T18:00:00Z"), in: london)
                == ["2026-11-20", "2026-11-21", "2026-11-22", "2026-11-23"])
        #expect(EventRange.days(start: start, end: start.addingTimeInterval(-86_400), in: london) == ["2026-11-20"])
        #expect(EventRange.days(start: start, end: start.addingTimeInterval(90 * 86_400), in: london).count == 31)
        #expect(EventRange.days(start: utc("2026-03-28T12:00:00Z"), end: utc("2026-03-30T12:00:00Z"), in: london)
                == ["2026-03-28", "2026-03-29", "2026-03-30"])      // across the clocks going forward
    }

    @Test func defaultEndIsAWeekForTripsAndThreeHoursOtherwise() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = london
        let start = utc("2026-10-20T09:00:00Z")      // 10:00 BST
        #expect(EventRange.defaultEnd(start: start, tripLike: false, calendar: calendar) == utc("2026-10-20T12:00:00Z"))
        // A week later at the same local time, across the clocks going back.
        #expect(EventRange.defaultEnd(start: start, tripLike: true, calendar: calendar) == utc("2026-10-27T10:00:00Z"))
    }

    @Test func tripLikeListsArePackingHolidayTravelAndCamping() {
        #expect(EventRange.isTripLike(ClearList(name: "Bag", listType: .packing)))
        #expect(EventRange.isTripLike(ClearList(name: "Beach", emoji: "🏖️", listType: .general)))
        #expect(EventRange.isTripLike(ClearList(name: "Flight", emoji: "✈️", listType: .todo)))
        #expect(EventRange.isTripLike(ClearList(name: "Tent", emoji: "🏕️", listType: .general)))
        #expect(!EventRange.isTripLike(ClearList(name: "Shop", emoji: "🛒", listType: .grocery)))
        #expect(!EventRange.isTripLike(ClearList(name: "Party", emoji: "🎉", listType: .general)))
    }
}

/// Stands in for MapKit's completer.
@MainActor private final class FakeCompleter: PlaceCompleting {
    var onResults: (([PlaceCompletion]) -> Void)?
    var onFailure: (() -> Void)?
    var fragments: [String] = []
    var nears: [TravelPoint?] = []
    var cancels = 0
    var resolved: Place?
    var resolvedTitles: [String] = []

    func search(_ fragment: String, near: TravelPoint?) {
        fragments.append(fragment)
        nears.append(near)
    }
    func cancel() { cancels += 1 }
    func resolve(_ completion: PlaceCompletion) async -> Place? {
        resolvedTitles.append(completion.title)
        return resolved
    }
}
