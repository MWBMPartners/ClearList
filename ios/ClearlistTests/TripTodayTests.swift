//
//  TripTodayTests.swift
//  ClearlistTests
//
//  Which stop a trip opens on during it (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §2.1), and the fresh-trip
//  mark that focuses the first add bar (§1.2). Android: `core/features-logic` `TripTodayTest` (same names; its
//  fallback-zone case is Android's only, since iOS reads a zone-less stop in the phone's zone).
//

import Foundation
import Testing
@testable import Clearlist

private let rome = Place(name: "Rome", latitude: 41.893, longitude: 12.483, timeZoneID: "Europe/Rome")
private let tokyo = Place(name: "Tokyo", latitude: 35.6762, longitude: 139.6503, timeZoneID: "Asia/Tokyo")
private let romeZone = TimeZone(identifier: "Europe/Rome")!
private let london = TimeZone(identifier: "Europe/London")!

@MainActor private func trip() -> ClearList {
    let list = ClearList(name: "Italy", emoji: "🧭")
    list.layout = TripLayout.itinerary
    return list
}

@MainActor private func stop(_ name: String, under parent: ClearList, order: Int, first: String, last: String,
                             place: Place = rome) -> ClearList {
    let zone = place.timeZoneID.flatMap(TimeZone.init(identifier:)) ?? london
    let list = ClearList(name: name)
    list.layout = TripLayout.itinerary
    list.parentListID = parent.id
    list.rootListID = parent.treeRootID
    list.sortOrderInParent = order
    list.eventPlace = place.name
    list.place = place
    list.eventDate = TripTime.noon(day: first, zone: zone)
    list.eventEndDate = last > first ? TripTime.noon(day: last, zone: zone) : nil
    return list
}

private func at(_ day: String, _ minute: Int, _ zone: TimeZone = romeZone) -> Date {
    TripTime.instant(day: day, minute: minute, zone: zone)!
}

@MainActor
@Suite struct TripTodayTests {
    @Test func noneBeforeOrAfterTheTrip() {
        let root = trip()
        let lists = [root, stop("Rome", under: root, order: 0, first: "2026-06-01", last: "2026-06-03"),
                     stop("Florence", under: root, order: 1, first: "2026-06-04", last: "2026-06-07")]
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-05-31", 12 * 60)) == nil)
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-08", 0)) == nil)
    }

    @Test func aStopOnToday() {
        let root = trip()
        let romeStop = stop("Rome", under: root, order: 0, first: "2026-06-01", last: "2026-06-03")
        let florence = stop("Florence", under: root, order: 1, first: "2026-06-04", last: "2026-06-07")
        let lists = [root, romeStop, florence]
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-02", 10 * 60))?.id == romeStop.id)
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-03", 23 * 60 + 59))?.id == romeStop.id)
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-07", 0))?.id == florence.id)
    }

    @Test func aSubStopBeatsItsStop() {
        let root = trip()
        let romeStop = stop("Rome", under: root, order: 0, first: "2026-06-01", last: "2026-06-05")
        let vatican = stop("Vatican", under: romeStop, order: 0, first: "2026-06-03", last: "2026-06-03")
        let lists = [root, romeStop, vatican]
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-03", 9 * 60))?.id == vatican.id)
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-02", 9 * 60))?.id == romeStop.id)
    }

    @Test func theFirstOfTwoOverlappingStops() {
        let root = trip()
        let first = stop("Rome", under: root, order: 0, first: "2026-06-01", last: "2026-06-04")
        let second = stop("Florence", under: root, order: 1, first: "2026-06-04", last: "2026-06-07")
        #expect(TripToday.stop(rootID: root.id, lists: [root, second, first], now: at("2026-06-04", 9 * 60))?.id == first.id)
        // The overview's order decides, not the order the lists were fetched in.
        second.sortOrderInParent = -1
        #expect(TripToday.stop(rootID: root.id, lists: [root, first, second], now: at("2026-06-04", 9 * 60))?.id == second.id)
    }

    @Test func todayReadInTheStopsZone() {
        let root = trip()
        let tokyoStop = stop("Tokyo", under: root, order: 0, first: "2026-06-03", last: "2026-06-05", place: tokyo)
        let lists = [root, tokyoStop]
        // 23:30 on 2 June in London is already 07:30 on 3 June in Tokyo: the stop's zone decides.
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-02", 23 * 60 + 30, london))?.id == tokyoStop.id)
        // 14:00 on 2 June in London is 22:00 the same day in Tokyo, before the stop.
        #expect(TripToday.stop(rootID: root.id, lists: lists, now: at("2026-06-02", 14 * 60, london)) == nil)
    }

    @Test func aTripWithoutStops() {
        let root = trip()
        root.eventDate = TripTime.noon(day: "2026-06-01", zone: london)
        root.eventEndDate = TripTime.noon(day: "2026-06-07", zone: london)
        #expect(TripToday.stop(rootID: root.id, lists: [root], now: at("2026-06-02", 12 * 60, london)) == nil)
        #expect(TripToday.stop(rootID: UUID(), lists: [], now: at("2026-06-02", 12 * 60, london)) == nil)
    }

    @Test func todayIsADayOnlyWhenTheStopHasIt() {
        let days = ["2026-06-01", "2026-06-02", "2026-06-03"]
        #expect(TripToday.day(in: days, zone: romeZone, now: at("2026-06-02", 10 * 60)) == "2026-06-02")
        #expect(TripToday.day(in: days, zone: romeZone, now: at("2026-05-31", 23 * 60 + 59)) == nil)
        #expect(TripToday.day(in: days, zone: romeZone, now: at("2026-06-04", 0)) == nil)
        // 23:30 on 31 May in London is 00:30 on 1 June in Rome: the stop's zone decides.
        #expect(TripToday.day(in: days, zone: romeZone, now: at("2026-05-31", 23 * 60 + 30, london)) == "2026-06-01")
        #expect(TripToday.day(in: [], zone: romeZone, now: at("2026-06-02", 10 * 60)) == nil)
    }
}

@MainActor
@Suite struct TripStartTests {
    @Test func aFreshMarkIsTakenOnce() {
        let id = UUID()
        #expect(!TripStart.takeFresh(id))
        TripStart.markFresh(id)
        #expect(TripStart.takeFresh(id))
        #expect(!TripStart.takeFresh(id))
        #expect(!TripStart.takeFresh(UUID()))
    }
}
