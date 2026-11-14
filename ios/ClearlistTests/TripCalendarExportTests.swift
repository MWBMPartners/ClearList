//
//  TripCalendarExportTests.swift
//  ClearlistTests
//
//  Calendar export, the app's side (holiday plan M9b T7b, docs/plans/designs/M9b-bookings-ics-offline.md §2.2, §2.5):
//  the snapshot read from a trip's tree (zones, days, live and crossed-out plans), the scope rules over it, the
//  empty export writing no file, and the file's name, bytes and folder. The `.ics` text itself is TripCalendarTests'.
//  Android: TripCalendarShareTest / TripViewModelTest port these.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct TripCalendarExportTests {
    private let london = Place(name: "London", latitude: 51.5072, longitude: -0.1276, timeZoneID: "Europe/London")
    private let rome = Place(name: "Rome", latitude: 41.893, longitude: 12.483, timeZoneID: "Europe/Rome")
    private let now = Date(timeIntervalSince1970: 1_794_564_000)   // 2026-11-12T10:00:00Z

    private struct Fixture {
        let context: ModelContext
        let container: ModelContainer
        let root: ClearList
        let stop: ClearList
        var lists: [ClearList] { [root, stop] }
    }

    /// A London trip with one Rome stop on 1-3 June 2026.
    private func fixture(rootName: String = "Italy trip") throws -> Fixture {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let root = ClearList(name: rootName, emoji: "🧭", accentColorHex: "#2DD4BF")
        root.layout = TripLayout.itinerary
        root.backupAccountScope = "acct"
        root.place = london
        context.insert(root)
        let stop = try #require(TripTreeEdits.addStop(named: "Rome", place: rome, firstDay: "2026-06-01", lastDay: "2026-06-03",
                                                      under: root, lists: [root], in: context))
        return Fixture(context: context, container: container, root: root, stop: stop)
    }

    @discardableResult
    private func plan(_ name: String, in f: Fixture, day: String?, hour: Int? = nil, crossedOut: Bool = false, checked: Bool = false,
                      order: Int = 0) -> ListItem {
        let item = ListItem(name: name, sortOrder: order)
        item.dayDate = day
        if let day, let hour, let noon = TripTime.noon(day: day, zone: TimeZone(identifier: "Europe/Rome")!) {
            item.startAt = noon.addingTimeInterval(TimeInterval(hour - 12) * 3600)
            item.durationMinutes = 60
        }
        if crossedOut { item.crossedOutAt = now }
        if checked { item.isChecked = true }
        f.stop.items.append(item)
        f.context.insert(item)
        return item
    }

    private func ics(_ f: Fixture, scope: TripCalendar.Scope) -> String? {
        TripCalendar.ics(TripCalendarExport.snapshot(root: f.root, lists: f.lists, now: now), scope: scope)
    }

    private func summaries(_ text: String) -> [String] {
        text.components(separatedBy: "\r\n").filter { $0.hasPrefix("SUMMARY:") }.map { String($0.dropFirst(8)) }
    }

    private func temporaryBase() throws -> URL {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("CalendarExportTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base
    }

    // MARK: The snapshot

    @Test func snapshotCarriesTheTreesNodesWithTheirZonesAndDays() throws {
        let f = try fixture()
        let snapshot = TripCalendarExport.snapshot(root: f.root, lists: f.lists, now: now)
        #expect(snapshot.title == "Italy trip")
        #expect(snapshot.exportedAt == now)
        let byName = Dictionary(uniqueKeysWithValues: snapshot.nodes.map { ($0.name, $0) })
        #expect(snapshot.nodes.count == 2)
        #expect(byName["Italy trip"]?.parent == nil)
        #expect(byName["Italy trip"]?.zoneID == "Europe/London")
        #expect(byName["Rome"]?.parent == f.root.id)
        #expect(byName["Rome"]?.zoneID == "Europe/Rome")
        #expect(byName["Rome"]?.firstDay == "2026-06-01")
        #expect(byName["Rome"]?.lastDay == "2026-06-03")
        #expect(byName["Rome"]?.place?.name == "Rome")
    }

    @Test func snapshotLeavesOutDeletedPlansAndKeepsCrossedOutOnesMarked() throws {
        let f = try fixture()
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        plan("Gelato", in: f, day: "2026-06-02", crossedOut: true)
        plan("Ticked", in: f, day: "2026-06-02", crossedOut: true, checked: true)
        let gone = plan("Gone", in: f, day: "2026-06-02")
        f.context.delete(gone)
        let snapshot = TripCalendarExport.snapshot(root: f.root, lists: f.lists, now: now)
        let byName = Dictionary(uniqueKeysWithValues: snapshot.plans.map { ($0.name, $0) })
        #expect(byName["Gone"] == nil, "a deleted plan never reaches the file")
        #expect(byName["Gelato"]?.crossedOut == true)
        #expect(byName["Ticked"]?.crossedOut == false, "a tick wins over a leftover cross-out")
        #expect(byName["Colosseum"]?.node == f.stop.id)
        #expect(byName["Colosseum"]?.startAt != nil)
    }

    @Test func aPlanCloudKitMirroredTwiceIsExportedOnce() throws {
        let f = try fixture()
        let item = plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        // CloudKit can briefly hold two rows with one id before the sync engine collapses them (ListViewSafety).
        let copy = ListItem(name: "Colosseum", sortOrder: 0)
        copy.id = item.id
        copy.dayDate = item.dayDate
        copy.startAt = item.startAt
        copy.durationMinutes = item.durationMinutes
        f.stop.items.append(copy)
        f.context.insert(copy)
        #expect(f.stop.items.filter { $0.id == item.id }.count == 2, "the fixture holds both copies")
        let snapshot = TripCalendarExport.snapshot(root: f.root, lists: f.lists, now: now)
        #expect(snapshot.plans.filter { $0.id == item.id }.count == 1)
        let text = try #require(ics(f, scope: .trip))
        #expect(summaries(text) == ["Rome", "Colosseum"])
        #expect(text.components(separatedBy: "UID:\(item.id.uuidString.lowercased())\r\n").count == 2, "one event for the UID")
    }

    // MARK: Scope

    @Test func tripScopeExportsTheStopAndEveryDatedPlanNotCrossedOut() throws {
        let f = try fixture()
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        plan("Pantheon", in: f, day: "2026-06-03")
        plan("Gelato", in: f, day: "2026-06-02", crossedOut: true)
        plan("Ticked", in: f, day: "2026-06-01", checked: true)
        plan("An idea", in: f, day: nil)
        let gone = plan("Gone", in: f, day: "2026-06-02")
        f.context.delete(gone)
        let text = try #require(ics(f, scope: .trip))
        #expect(summaries(text) == ["Rome", "Ticked", "Colosseum", "Pantheon"], "stops first, then plans by day")
        #expect(text.contains("DTSTART;TZID=Europe/Rome:20260602T100000"), "a timed plan reads in its stop's zone")
        #expect(text.contains("X-WR-CALNAME:Italy trip\r\n"))
    }

    @Test func dayScopeExportsOnlyThatStopsPlansOnThatDay() throws {
        let f = try fixture()
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        plan("Pantheon", in: f, day: "2026-06-03")
        plan("Gelato", in: f, day: "2026-06-02", crossedOut: true)
        plan("An idea", in: f, day: nil)
        let text = try #require(ics(f, scope: .day(node: f.stop.id, day: "2026-06-02")))
        #expect(summaries(text) == ["Colosseum"], "no stop banner, no other day, nothing crossed out")
        #expect(text.contains("X-WR-CALNAME:Italy trip · Day 2\r\n"))
        #expect(ics(f, scope: .day(node: f.stop.id, day: "2026-06-01")) == nil, "a day without plans has nothing to export")
    }

    @Test func dayScopeKeepsToTheStopWhenTwoStopsShareADay() throws {
        let f = try fixture()
        let naples = try #require(TripTreeEdits.addStop(named: "Naples", place: rome, firstDay: "2026-06-02", lastDay: "2026-06-03",
                                                        under: f.root, lists: f.lists, in: f.context))
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        let pizza = ListItem(name: "Pizza")
        pizza.dayDate = "2026-06-02"
        naples.items.append(pizza)
        f.context.insert(pizza)
        let lists = [f.root, f.stop, naples]
        let snapshot = TripCalendarExport.snapshot(root: f.root, lists: lists, now: now)
        #expect(TripCalendar.dayNumber("2026-06-02", nodes: snapshot.nodes) == 2)
        #expect(summaries(try #require(TripCalendar.ics(snapshot, scope: .day(node: f.stop.id, day: "2026-06-02")))) == ["Colosseum"])
        #expect(summaries(try #require(TripCalendar.ics(snapshot, scope: .day(node: naples.id, day: "2026-06-02")))) == ["Pizza"])
        #expect(summaries(try #require(TripCalendar.ics(snapshot, scope: .trip))) == ["Rome", "Naples", "Pizza", "Colosseum"])
    }

    @Test func aTripWithOnlyIdeasStillExportsItsStopButADayWithoutPlansDoesNot() throws {
        let f = try fixture()
        plan("An idea", in: f, day: nil)
        #expect(summaries(try #require(ics(f, scope: .trip))) == ["Rome"])
        #expect(ics(f, scope: .day(node: f.stop.id, day: "2026-06-02")) == nil)
    }

    // MARK: File name and writing

    @Test func fileNameIsTheTripsOrTheTripsDay() throws {
        let f = try fixture(rootName: "a/b:c*?")
        let snapshot = TripCalendarExport.snapshot(root: f.root, lists: f.lists, now: now)
        #expect(TripCalendarExport.fileName(snapshot, scope: .trip) == "a-b-c--.ics")
        #expect(TripCalendarExport.fileName(snapshot, scope: .day(node: f.stop.id, day: "2026-06-02")) == "a-b-c-- - Day 2.ics")
        let g = try fixture()
        let plain = TripCalendarExport.snapshot(root: g.root, lists: g.lists, now: now)
        #expect(TripCalendarExport.fileName(plain, scope: .trip) == "Italy trip.ics")
    }

    @Test func exportWritesUTF8WithoutAByteOrderMarkUnderCalendar() throws {
        let f = try fixture(rootName: "Café trip")
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        let base = try temporaryBase()
        defer { try? FileManager.default.removeItem(at: base) }
        guard case .file(let url) = TripCalendarExport.export(root: f.root, lists: f.lists, scope: .trip, now: now, in: base) else {
            Issue.record("expected a file")
            return
        }
        #expect(url == base.appendingPathComponent("Calendar").appendingPathComponent("Café trip.ics"))
        let data = try Data(contentsOf: url)
        #expect(Array(data.prefix(3)) != [0xEF, 0xBB, 0xBF], "no byte-order mark")
        let text = try #require(String(data: data, encoding: .utf8))
        #expect(text == ics(f, scope: .trip))
        #expect(text.hasPrefix("BEGIN:VCALENDAR\r\n") && text.hasSuffix("END:VCALENDAR\r\n"))
        #expect(text.contains("X-WR-CALNAME:Café trip"))
    }

    @Test func aReExportOverwritesTheSameFile() throws {
        let f = try fixture()
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        let base = try temporaryBase()
        defer { try? FileManager.default.removeItem(at: base) }
        let first = TripCalendarExport.export(root: f.root, lists: f.lists, scope: .trip, now: now, in: base)
        plan("Pantheon", in: f, day: "2026-06-03")
        let second = TripCalendarExport.export(root: f.root, lists: f.lists, scope: .trip, now: now.addingTimeInterval(600), in: base)
        #expect(first == second, "the same name")
        guard case .file(let url) = second else { Issue.record("expected a file"); return }
        #expect(try FileManager.default.contentsOfDirectory(atPath: url.deletingLastPathComponent().path) == ["Italy trip.ics"])
        let text = try String(contentsOf: url, encoding: .utf8)
        #expect(summaries(text) == ["Rome", "Colosseum", "Pantheon"])
        #expect(text.contains("SEQUENCE:"))
    }

    @Test func aDayFileIsNamedWithItsDayNumber() throws {
        let f = try fixture()
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        let base = try temporaryBase()
        defer { try? FileManager.default.removeItem(at: base) }
        guard case .file(let url) = TripCalendarExport.export(root: f.root, lists: f.lists, scope: .day(node: f.stop.id, day: "2026-06-02"),
                                                              now: now, in: base) else { Issue.record("expected a file"); return }
        #expect(url.lastPathComponent == "Italy trip - Day 2.ics")
    }

    @Test func nothingToExportWritesNoFile() throws {
        let f = try fixture()
        plan("An idea", in: f, day: nil)
        let base = try temporaryBase()
        defer { try? FileManager.default.removeItem(at: base) }
        let outcome = TripCalendarExport.export(root: f.root, lists: f.lists, scope: .day(node: f.stop.id, day: "2026-06-02"), now: now, in: base)
        #expect(outcome == .nothing)
        #expect(!FileManager.default.fileExists(atPath: TripCalendarExport.folder(in: base).path), "no folder and no empty file")
    }

    @Test func aFileThatCannotBeWrittenIsAFailureNotAnEmptyShare() throws {
        let f = try fixture()
        plan("Colosseum", in: f, day: "2026-06-02", hour: 10)
        let base = try temporaryBase()
        defer { try? FileManager.default.removeItem(at: base) }
        // The "Calendar" folder's place is taken by a plain file, so the folder can't be made.
        try Data("x".utf8).write(to: TripCalendarExport.folder(in: base))
        #expect(TripCalendarExport.export(root: f.root, lists: f.lists, scope: .trip, now: now, in: base) == .failed)
    }
}
