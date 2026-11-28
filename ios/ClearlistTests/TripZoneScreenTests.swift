//
//  TripZoneScreenTests.swift
//  ClearlistTests
//
//  The trip screens' side of time zones (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §3.3-3.4,
//  T7a): what the zone note's place shows (the note, the zone-less note, nothing), the device zone following the
//  system, the Item Details footer being wired in, and the `"none"` gap asking for nothing. The words themselves
//  are TripZoneTests'. Android: TripViewModelTest / TravelGapTest port these.
//

import Foundation
import SwiftUI
import Testing
import UIKit
@testable import Clearlist

@MainActor
@Suite struct TripZoneScreenTests {
    private let london = TimeZone(identifier: "Europe/London")!
    private let tokyo = TimeZone(identifier: "Asia/Tokyo")!
    private let en = Locale(identifier: "en_GB")
    private let june = ["2026-06-01", "2026-06-02", "2026-06-03"]
    private let viewed = ISO8601DateFormatter().date(from: "2026-11-12T10:00:00Z")!

    private func banner(stop: TimeZone, hasZone: Bool = true, timed: Int = 1, device: TimeZone? = nil, canEdit: Bool = true,
                        days: [String]? = nil) -> TripZoneBanner? {
        TripZoneText.banner(stopZone: stop, hasZone: hasZone, timedPlanCount: timed, deviceZone: device ?? london,
                            days: days ?? june, now: viewed, canEdit: canEdit, locale: en)
    }

    // MARK: The zone note

    @Test func zoneNoteShowsOnATripInAnotherZone() {
        #expect(banner(stop: tokyo) == .note(text: "Tokyo time (GMT+9) · 8 h ahead of you",
                                             spoken: "Times are Tokyo time, 8 hours ahead of you"))
        #expect(banner(stop: london, device: tokyo) == .note(text: "London time (GMT+1) · 8 h behind you",
                                                             spoken: "Times are London time, 8 hours behind you"))
    }

    @Test func zoneNoteShowsOnAStopWithoutDays() {
        #expect(banner(stop: tokyo, days: []) == .note(text: "Tokyo time (GMT+9) · 9 h ahead of you",
                                                       spoken: "Times are Tokyo time, 9 hours ahead of you"))
    }

    @Test func zoneNoteIsAbsentWhenTheOffsetsMatch() {
        #expect(banner(stop: london) == nil)
        #expect(banner(stop: TimeZone(identifier: "Europe/Dublin")!) == nil)
    }

    @Test func zoneNoteDoesNotNeedATimedPlan() {
        // The zone-less note is the one that waits for a timed plan; a stop with a place says its zone regardless.
        #expect(banner(stop: tokyo, timed: 0) != nil)
    }

    // MARK: The zone-less note

    @Test func zonelessNoteShowsForATripWithNoPlaceAndATimedPlan() {
        #expect(banner(stop: london, hasZone: false, timed: 1) == .zoneless(canAddPlace: true))
        #expect(banner(stop: london, hasZone: false, timed: 4, canEdit: false) == .zoneless(canAddPlace: false),
                "a viewer reads the note without the button")
    }

    @Test func zonelessNoteIsAbsentWithoutATimedPlanOrWithAZone() {
        #expect(banner(stop: london, hasZone: false, timed: 0) == nil)
        #expect(banner(stop: tokyo, hasZone: true, timed: 3) != .zoneless(canAddPlace: true))
    }

    @Test func aNodeHasAZoneFromItsOwnPlaceOrItsAncestors() {
        let root = ClearList(name: "Trip", emoji: "🧭")
        root.layout = TripLayout.itinerary
        let stop = ClearList(name: "Stop")
        stop.layout = TripLayout.itinerary
        stop.parentListID = root.id
        stop.rootListID = root.id
        let sub = ClearList(name: "Sub")
        sub.layout = TripLayout.itinerary
        sub.parentListID = stop.id
        sub.rootListID = root.id
        let lists = [root, stop, sub]
        #expect(!TripTree.hasZone(of: sub, in: lists), "no place anywhere: the phone's zone")
        root.place = Place(name: "Tokyo", latitude: 35.6762, longitude: 139.6503, timeZoneID: "Asia/Tokyo")
        #expect(TripTree.hasZone(of: sub, in: lists) && TripTree.hasZone(of: root, in: lists), "inherited from the root")
        root.place = Place(name: "Somewhere", latitude: 1, longitude: 2, timeZoneID: nil)
        #expect(!TripTree.hasZone(of: stop, in: lists), "a place without a zone is no zone")
    }

    // MARK: The device zone

    @Test func theDeviceZoneIsFollowedWhenTheSystemChanges() {
        var system = london
        let follower = DeviceZoneFollower(system: { system })
        #expect(follower.zone == london && follower.changes == 0)
        #expect(!follower.refresh(), "the same zone is no change")
        system = tokyo
        #expect(follower.refresh())
        #expect(follower.zone == tokyo && follower.changes == 1)
        #expect(!follower.refresh() && follower.changes == 1)
    }

    @Test func theFollowersZoneIsAFixedValueSoAChangeIsVisible() {
        let snapshot = DeviceZoneFollower.snapshot(.autoupdatingCurrent)
        #expect(snapshot.identifier == TimeZone.autoupdatingCurrent.identifier)
        #expect(DeviceZoneFollower.snapshot(tokyo) != DeviceZoneFollower.snapshot(london))
    }

    /// The modifier itself, hosted in a window: a view under it that reads `\.deviceZone` is drawn again with the new
    /// zone when the system says the zone changed. No `.id()` reset is needed, and none happens (the view's state
    /// survives).
    @Test func aViewUnderTheFollowerIsRedrawnWhenTheSystemZoneChanges() async throws {
        let system = ZoneBox(london)
        let probe = ZoneProbe()
        let host = UIHostingController(rootView: ZoneProbeView(probe: probe).modifier(FollowsDeviceZone(system: { system.zone })))
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        let window = scene.map(UIWindow.init(windowScene:)) ?? UIWindow(frame: .zero)
        window.frame = CGRect(x: 0, y: 0, width: 240, height: 80)
        window.rootViewController = host
        window.isHidden = false
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }
        #expect(await probe.waits(for: "Europe/London"), "first drawn with the phone's zone: \(probe.seen)")
        let stateBefore = probe.stateID
        system.zone = tokyo
        NotificationCenter.default.post(name: .NSSystemTimeZoneDidChange, object: nil)
        #expect(await probe.waits(for: "Asia/Tokyo"), "drawn again with the new zone: \(probe.seen)")
        #expect(probe.stateID == stateBefore, "the view kept its state: no reset")
    }

    @Test func tripScreensReadTheDeviceZoneFromTheEnvironment() throws {
        let folder = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Clearlist")
        func source(_ name: String) throws -> String { try String(contentsOf: folder.appendingPathComponent(name), encoding: .utf8) }
        for name in ["ViewsTripDayView.swift", "ViewsPlanCard.swift", "ViewsStopAgendaView.swift", "ViewsPlanDetailsSection.swift",
                     "ViewsWeatherStrip.swift"] {
            let text = try source(name)
            #expect(!text.contains("deviceZone: .current"), "\(name) reads the device zone from the environment")
            #expect(text.contains("@Environment(\\.deviceZone)"), "\(name) follows the device zone")
        }
        #expect(try source("ViewsTripRootView.swift").contains(".modifier(FollowsDeviceZone())"))
        #expect(try source("ViewsTripDayView.swift").contains(".modifier(FollowsDeviceZone())"))
    }

    // MARK: Item Details

    @Test func itemDetailsShowsTheZoneFooterBelowThePlanCard() throws {
        let folder = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Clearlist")
        let text = try String(contentsOf: folder.appendingPathComponent("ViewsPlanDetailsSection.swift"), encoding: .utf8)
        #expect(text.contains("TripZoneText.planFooter(stopZone: zone, deviceZone: deviceZone, start: item.startAt, days: days"))
        #expect(text.contains("\"plan-zone-footer\""))
        // The words it shows: the zone, and the start in the phone's zone.
        let start = ISO8601DateFormatter().date(from: "2026-06-02T01:00:00Z")!
        #expect(TripZoneText.planFooter(stopZone: tokyo, deviceZone: london, start: start, days: june, now: viewed, locale: en)
                == "Times are Tokyo time (GMT+9). Starts at 02:00 your time.")
        #expect(TripZoneText.planFooter(stopZone: london, deviceZone: london, start: start, days: june, now: viewed, locale: en) == nil)
    }

    // MARK: The none gap

    private func plan(_ name: String, at point: TravelPoint?, mode: String? = nil) -> ListItem {
        let item = ListItem(name: name, emoji: "", category: .other, sortOrder: 0)
        item.place = point.map { Place(name: name, latitude: $0.lat, longitude: $0.lng) }
        item.travelModeToNext = mode
        return item
    }

    private let a = TravelPoint(lat: 51.5, lng: -0.12)
    private let b = TravelPoint(lat: 51.51, lng: -0.1)

    @Test func theNoneGapShowsNoTravelTimeAndMakesNoRequest() async {
        let flight = plan("Flight to Tokyo", at: a, mode: TravelMode.noGap)
        let arrival = plan("Arrive at Haneda", at: b)
        #expect(TravelGapSlot.makeRequest(from: flight, to: arrival, mode: .walk, zone: london) == nil)
        for mode in TravelMode.allCases {
            #expect(TravelGapSlot.makeRequest(from: flight, to: arrival, mode: mode, zone: london) == nil)
        }
        // And nothing reaches the store or the provider, even if a row had been drawn.
        let provider = CountingProvider()
        let store = TravelETAStore(provider: provider, cache: TravelCache(directory: nil))
        if let request = TravelGapSlot.makeRequest(from: flight, to: arrival, mode: .walk, zone: london) { store.want(slot: "x", request) }
        await store.settle()
        #expect(provider.calls == 0 && store.calls == 0)
        // The same pair as a walk does ask.
        let walk = plan("Lunch", at: a, mode: "walk")
        #expect(TravelGapSlot.makeRequest(from: walk, to: arrival, mode: .walk, zone: london) != nil)
        #expect(TravelGapSlot.makeRequest(from: plan("Lunch", at: a), to: arrival, mode: .drive, zone: london)?.mode == .drive)
        // Now and next and the leave reminders (M9a) ask `TravelRequests.gap`, the row's own request: none here either.
        #expect(TravelRequests.gap(from: flight, to: arrival, zone: london) == nil)
        #expect(TravelRequests.gap(from: walk, to: arrival, zone: london)
            == TravelGapSlot.makeRequest(from: walk, to: arrival, mode: .walk, zone: london))
    }

    @Test func aGapNeedsBothPlacesAndTheNoneWordDrawsNoPair() {
        #expect(TravelGapSlot.makeRequest(from: plan("A", at: a), to: plan("B", at: nil), mode: .walk, zone: london) == nil)
        #expect(TravelGapSlot.makeRequest(from: plan("A", at: nil), to: plan("B", at: b), mode: .walk, zone: london) == nil)
        let plans = [plan("Flight", at: a, mode: TravelMode.noGap), plan("Arrive", at: b), plan("Hotel", at: a)]
        let pairs = TravelGaps.pairs(plans.map(TripPlanEdits.travelPlan))
        #expect(pairs.map(\.from) == [plans[1].id.uuidString], "only the pair after Arrive remains")
    }
}

@MainActor
private final class ZoneBox {
    var zone: TimeZone
    init(_ zone: TimeZone) { self.zone = zone }
}

/// What the probe view drew, in order, and the identity of its state.
@MainActor
private final class ZoneProbe {
    var seen: [String] = []
    var stateID: UUID?

    func waits(for zoneID: String) async -> Bool {
        let deadline = Date().addingTimeInterval(5)
        while seen.last != zoneID, Date() < deadline { try? await Task.sleep(for: .milliseconds(20)) }
        return seen.last == zoneID
    }
}

private struct ZoneProbeView: View {
    let probe: ZoneProbe
    @Environment(\.deviceZone) private var zone
    @State private var stateID = UUID()

    var body: some View {
        Text(verbatim: zone.identifier)
            .onAppear {
                probe.stateID = stateID
                probe.seen.append(zone.identifier)
            }
            .onChange(of: zone) { _, new in
                probe.stateID = stateID
                probe.seen.append(new.identifier)
            }
    }
}

private final class CountingProvider: TravelETAProviding, @unchecked Sendable {
    private(set) var calls = 0
    func eta(for request: TravelRequest) async throws -> TravelETA? {
        calls += 1
        return TravelETA(seconds: 60, meters: 80)
    }
}
