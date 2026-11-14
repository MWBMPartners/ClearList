//
//  NowNextPresentationTests.swift
//  ClearlistTests
//
//  Now and next (holiday plan M9a §2.3-2.5): the shared widget snapshot types, the Live Activity planner and the
//  stale date.
//

import ActivityKit
import Foundation
import Testing
@testable import Clearlist

private let t0 = Date(timeIntervalSince1970: 1_780_000_000)
private func at(_ seconds: Int) -> Date { t0.addingTimeInterval(TimeInterval(seconds)) }

private func entry(_ id: String, start: Int, leaveBy: Int? = nil, trip: String = "trip") -> NowNextEntry {
    NowNextEntry(tripID: trip, tripName: "Spring tour", tripEmoji: "🗼", accentColorHex: "#336699", stopID: "stop", day: "2026-06-02",
                 planID: id, planName: "Plan \(id)", start: at(start), leaveBy: leaveBy.map(at), caption: "Next · Plan \(id) · 11:00",
                 startText: "11:00", journey: leaveBy == nil ? nil : "14 min walking", modeSymbol: leaveBy == nil ? nil : "figure.walk")
}

private func state(_ id: String = "a", start: Int = 10_000, leaveBy: Int? = 9_000, caption: String = "Next · Plan · 11:00") -> TripNowNextAttributes.ContentState {
    .init(planID: id, stopID: "stop", day: "2026-06-02", planName: "Plan \(id)", caption: caption, start: at(start), startText: "11:00",
          leaveBy: leaveBy.map(at), journey: "14 min walking", modeSymbol: "figure.walk")
}

private func target(trip: String = "trip", name: String = "Spring tour", emoji: String = "🗼", hex: String = "#336699",
                    state: TripNowNextAttributes.ContentState = state()) -> NowNextActivityPlanner.Target {
    .init(tripID: trip, tripName: name, tripEmoji: emoji, accentColorHex: hex, state: state)
}

@Suite struct NowNextPresentationTests {
    @Test func phaseFollowsLeaveByAndStart() {
        let start = at(1_000), leave = at(400)
        #expect(NowNextPhase(start: start, leaveBy: leave, now: at(399)) == .leaveIn(leave))
        #expect(NowNextPhase(start: start, leaveBy: leave, now: at(400)) == .timeToLeave(start))
        #expect(NowNextPhase(start: start, leaveBy: leave, now: at(999)) == .timeToLeave(start))
        #expect(NowNextPhase(start: start, leaveBy: leave, now: at(1_000)) == .startingNow)
        #expect(NowNextPhase(start: start, leaveBy: nil, now: at(999)) == .startsIn(start))
        #expect(NowNextPhase(start: start, leaveBy: nil, now: at(1_000)) == .startingNow)
        #expect(NowNextPhase(state: state(), now: at(8_999)) == .leaveIn(at(9_000)))
        // The same rule on epochs (NowNext.phase) and on Dates agrees.
        let plan = NowNextPlan(id: "a", tripID: "t", stopID: "s", day: "d", name: "n", placeName: nil, start: 1_000, zoneID: "UTC",
                               travelSeconds: 600, travelMode: .walk)
        for now in [0, 389, 390, 999, 1_000, 2_000] {
            let want: NowNextPhase
            switch NowNext.phase(plan, now: now) {
            case .leaveIn(let until): want = .leaveIn(Date(timeIntervalSince1970: TimeInterval(until)))
            case .timeToLeave(let until): want = .timeToLeave(Date(timeIntervalSince1970: TimeInterval(until)))
            case .startsIn(let until): want = .startsIn(Date(timeIntervalSince1970: TimeInterval(until)))
            case .startingNow: want = .startingNow
            }
            #expect(NowNextPhase(start: Date(timeIntervalSince1970: 1_000), leaveBy: Date(timeIntervalSince1970: 400), now: Date(timeIntervalSince1970: TimeInterval(now))) == want, "now \(now)")
        }
    }

    @Test func widgetBoundariesAreEveryLeaveByAndStart() {
        let entries = [entry("a", start: 1_000, leaveBy: 400), entry("b", start: 2_000, leaveBy: 1_000), entry("c", start: 3_000)]
        #expect(NowNextPhase.boundaries(entries, after: at(0)) == [at(400), at(1_000), at(2_000), at(3_000)]) // 1 000 once
        #expect(NowNextPhase.boundaries(entries, after: at(1_000)) == [at(2_000), at(3_000)])
        #expect(NowNextPhase.boundaries([], after: at(0)).isEmpty)
        let many = (0..<20).map { entry("e\($0)", start: 1_000 + $0 * 100) }
        #expect(NowNextPhase.boundaries(many, after: at(0)).count == 16)
    }

    @Test func currentAndFollowingEntriesAtADate() {
        let entries = [entry("a", start: 1_000), entry("b", start: 2_000), entry("c", start: 3_000)]
        #expect(NowNextPhase.current(entries, at: at(0))?.planID == "a")
        #expect(NowNextPhase.following(entries, at: at(0))?.planID == "b")
        #expect(NowNextPhase.current(entries, at: at(1_000))?.planID == "b")
        #expect(NowNextPhase.following(entries, at: at(2_500)) == nil)
        #expect(NowNextPhase.current(entries, at: at(3_000)) == nil)
        #expect(NowNextPhase.current([], at: at(0)) == nil && NowNextPhase.following([], at: at(0)) == nil)
    }

    @Test func entryLinkNamesTheTripStopAndDay() {
        #expect(entry("a", start: 1).link?.absoluteString == "clearlist://list?id=trip&stop=stop&day=2026-06-02")
    }

    @Test func entriesRoundTripThroughJSON() throws {
        let entries = [entry("a", start: 1_000, leaveBy: 400), entry("b", start: 2_000)]
        let data = try JSONEncoder().encode(entries)
        #expect(try JSONDecoder().decode([NowNextEntry].self, from: data) == entries)
    }

    @Test func snapshotHoldsTheNextEightWithin36Hours() {
        let now = 1_000_000
        func p(_ i: Int, _ start: Int) -> NowNextPlan {
            NowNextPlan(id: "p\(i)", tripID: "t", stopID: "s", day: "2026-06-02", name: "Plan \(i)", placeName: nil, start: start,
                        zoneID: "Europe/London", travelSeconds: i % 2 == 0 ? 600 : nil, travelMode: i % 2 == 0 ? .walk : nil)
        }
        let plans = (0..<10).map { p($0, now + 100 + $0 * 100) } + [p(99, now + 36 * 3_600 + 1)]
        let trips = ["t": NowNextTrip(name: "Spring tour", emoji: "🗼", accentColorHex: "#336699")]
        let entries = NowNextText.snapshot(plans, trips: trips, now: now, locale: Locale(identifier: "en_GB"))
        #expect(entries.count == NowNext.snapshotCount)
        #expect(entries.map(\.planID) == (0..<8).map { "p\($0)" })
        #expect(entries[0].journey == "10 min walking" && entries[1].journey == nil)
        #expect(entries[0].leaveBy == Date(timeIntervalSince1970: TimeInterval(now + 100 - 600)))
        #expect(entries[0].modeSymbol == "figure.walk" && entries[1].modeSymbol == nil)
        // Beyond 36 h nothing is written, and a plan of an unknown trip is skipped.
        #expect(NowNextText.snapshot([p(1, now + 36 * 3_600 + 1)], trips: trips, now: now).isEmpty)
        #expect(NowNextText.snapshot([p(1, now + 10)], trips: [:], now: now).isEmpty)
        #expect(NowNextText.snapshot([p(1, now + 36 * 3_600)], trips: trips, now: now).count == 1)
    }

    @Test func legsAreAskedForTheNextThreeWithinTwelveHours() {
        let now = 0
        func p(_ i: Int, _ start: Int) -> NowNextPlan {
            NowNextPlan(id: "p\(i)", tripID: "t", stopID: "s", day: "d", name: "n", placeName: nil, start: start, zoneID: "UTC")
        }
        let plans = [p(1, 100), p(2, 200), p(3, 12 * 3_600 + 1), p(4, 300), p(5, 400)]
        #expect(NowNext.legsWorthAsking(plans, now: now).map(\.id) == ["p1", "p2", "p4"])
        #expect(NowNext.legsWorthAsking([p(3, 12 * 3_600 + 1)], now: now).isEmpty)
        #expect(NowNext.legsWorthAsking([p(3, 12 * 3_600)], now: now).count == 1)
    }

    @Test func activityPlannerUpdatesInPlaceAndRestartsForAnotherTrip() {
        let running = NowNextActivityPlanner.Running(activityID: "A1", target: target())
        // Nothing changed: nothing to do.
        #expect(NowNextActivityPlanner.plan(target: target(), running: [running]) == .init())
        // A new plan for the same trip updates in place.
        let next = target(state: state("b", start: 20_000, leaveBy: 19_000))
        #expect(NowNextActivityPlanner.plan(target: next, running: [running]) == .init(update: .init(activityID: "A1", target: next)))
        // Another trip: end the old, start the new.
        let other = target(trip: "trip2")
        #expect(NowNextActivityPlanner.plan(target: other, running: [running]) == .init(end: ["A1"], start: other))
        // The trip renamed (fixed attributes differ): end and start again.
        let renamed = target(name: "Autumn tour")
        #expect(NowNextActivityPlanner.plan(target: renamed, running: [running]) == .init(end: ["A1"], start: renamed))
        #expect(NowNextActivityPlanner.plan(target: target(emoji: "🏖"), running: [running]).start != nil)
        #expect(NowNextActivityPlanner.plan(target: target(hex: "#000000"), running: [running]).start != nil)
        // Duplicates of the kept activity are ended; the first matching one stays.
        let dup = NowNextActivityPlanner.Running(activityID: "A2", target: target())
        #expect(NowNextActivityPlanner.plan(target: target(), running: [running, dup]) == .init(end: ["A2"]))
        // Nothing running: start.
        #expect(NowNextActivityPlanner.plan(target: target(), running: []) == .init(start: target()))
    }

    @Test func activityPlannerEndsWithoutATarget() {
        let running = [NowNextActivityPlanner.Running(activityID: "A1", target: target()),
                       NowNextActivityPlanner.Running(activityID: "A2", target: target(trip: "other"))]
        #expect(NowNextActivityPlanner.plan(target: nil, running: running) == .init(end: ["A1", "A2"]))
        #expect(NowNextActivityPlanner.plan(target: nil, running: []) == .init())
    }

    @Test func staleDateIsLeaveByElseStart() {
        #expect(NowNextActivityPlanner.staleDate(state(start: 10_000, leaveBy: 9_000), now: at(8_000)) == at(9_000))
        #expect(NowNextActivityPlanner.staleDate(state(start: 10_000, leaveBy: 9_000), now: at(9_000)) == at(10_000))
        #expect(NowNextActivityPlanner.staleDate(state(start: 10_000, leaveBy: nil), now: at(8_000)) == at(10_000))
        #expect(NowNextActivityPlanner.relevance(state(start: 10_000, leaveBy: 9_000), now: at(5_400)) == 100)
        #expect(NowNextActivityPlanner.relevance(state(start: 10_000, leaveBy: 9_000), now: at(5_399)) == 60)
    }

    @Test func attributesStateIsCompact() throws {
        // ActivityKit caps the content state at 4 KB.
        let data = try JSONEncoder().encode(state())
        #expect(data.count < 1_000)
    }
}
