//
//  NowNextActivityTests.swift
//  ClearlistTests
//
//  Now and next, the Live Activity service and the widget's rules (holiday plan M9a §2.3, §2.5, §5.1): the start, update
//  and end decisions against a fake activity centre (never ActivityKit), no duplicate starts, the system switch, and the
//  widget's timeline slots, words and tap links. The widget's views are drawn from these values.
//

import Foundation
import Testing
@testable import Clearlist

#if canImport(ActivityKit) && os(iOS)

typealias ActivityTarget = NowNextActivityPlanner.Target

func activityState(_ plan: String = "p1", start: TimeInterval = 1_000_000, leaveIn: TimeInterval? = 840) -> NowNextState {
    let date = Date(timeIntervalSince1970: start)
    return NowNextState(planID: plan, stopID: "s1", day: "2026-06-02", planName: "Tower of London",
                        caption: "Next · Tower of London · 11:00", start: date, startText: "11:00",
                        leaveBy: leaveIn.map { date.addingTimeInterval(-$0) }, journey: leaveIn == nil ? nil : "14 min walking",
                        modeSymbol: leaveIn == nil ? nil : "figure.walk")
}

func activityTarget(trip: String = "t1", state: NowNextState = activityState()) -> ActivityTarget {
    ActivityTarget(tripID: trip, tripName: "Spring tour", tripEmoji: "🧭", accentColorHex: "#2DD4BF", state: state)
}

/// Stands in for ActivityKit: holds the running activities and records every call.
@MainActor
final class FakeActivityCentre: NowNextActivityCentre {
    var areActivitiesEnabled = true
    var failStart = false
    var activities: [NowNextActivityPlanner.Running] = []
    var started: [ActivityTarget] = []
    var updated: [(id: String, state: NowNextState, stale: Date, relevance: Double)] = []
    var ended: [String] = []
    private var counter = 0

    func running() -> [NowNextActivityPlanner.Running] { activities }

    func end(_ ids: [String]) {
        ended += ids
        activities.removeAll { ids.contains($0.activityID) }
    }

    func update(_ id: String, state: NowNextState, staleDate: Date, relevance: Double) {
        updated.append((id, state, staleDate, relevance))
        if let i = activities.firstIndex(where: { $0.activityID == id }) { activities[i].target.state = state }
    }

    func start(_ target: ActivityTarget, staleDate: Date, relevance: Double) throws {
        struct Refused: Error {}
        if failStart { throw Refused() }
        counter += 1
        started.append(target)
        activities.append(.init(activityID: "a\(counter)", target: target))
    }
}

@MainActor
@Suite struct TripNowNextActivityServiceTests {
    private let now = Date(timeIntervalSince1970: 1_000_000 - 7_200)

    @Test func anActivityStartsForTheNextPlan() {
        let centre = FakeActivityCentre()
        TripNowNextActivityService(centre: centre).sync(target: activityTarget(), now: now)
        #expect(centre.started == [activityTarget()])
        #expect(centre.ended.isEmpty && centre.updated.isEmpty)
    }

    @Test func anActivityTheSystemEndedIsClearedAndAFreshOneStarted() {
        let centre = FakeActivityCentre()
        // A day of plans outlasts ActivityKit's 8 hours: the system ended the activity, which lingers on the Lock Screen
        // and can't be updated any more.
        centre.activities = [.init(activityID: "old", target: activityTarget(), isLive: false)]
        TripNowNextActivityService(centre: centre).sync(target: activityTarget(), now: now)
        #expect(centre.ended == ["old"])
        #expect(centre.started == [activityTarget()] && centre.updated.isEmpty)
        // Without a target it is only cleared away.
        let idle = FakeActivityCentre()
        idle.activities = [.init(activityID: "old", target: activityTarget(), isLive: false)]
        TripNowNextActivityService(centre: idle).sync(target: nil, now: now)
        #expect(idle.ended == ["old"] && idle.started.isEmpty)
    }

    @Test func syncingTwiceNeverStartsASecondActivity() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        service.sync(target: activityTarget(), now: now)
        service.sync(target: activityTarget(), now: now)
        #expect(centre.started.count == 1 && centre.activities.count == 1)
        #expect(centre.updated.isEmpty, "Nothing changed, so nothing is updated")
    }

    @Test func aNewNextPlanOnTheSameTripUpdatesTheActivityInPlace() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        let later = activityState("p2", start: 1_010_000)
        service.sync(target: activityTarget(state: later), now: now)
        #expect(centre.started.count == 1 && centre.ended.isEmpty)
        #expect(centre.updated.map(\.state) == [later])
        #expect(centre.updated.first?.id == "a1")
    }

    @Test func aChangedTravelTimeUpdatesTheActivity() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        service.sync(target: activityTarget(state: activityState(leaveIn: 1_200)), now: now)
        #expect(centre.updated.count == 1 && centre.started.count == 1)
    }

    @Test func theActivityEndsWhenThePlansRunOut() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        service.sync(target: nil, now: now)
        #expect(centre.ended == ["a1"] && centre.activities.isEmpty)
    }

    @Test func anotherTripEndsTheFirstAndStartsItsOwn() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        service.sync(target: activityTarget(trip: "t2"), now: now)
        #expect(centre.ended == ["a1"])
        #expect(centre.started.map(\.tripID) == ["t1", "t2"])
        #expect(centre.activities.map(\.target.tripID) == ["t2"])
    }

    @Test func aRenamedTripRestartsTheActivityBecauseAttributesAreFixed() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        var renamed = activityTarget()
        renamed.tripName = "Summer tour"
        service.sync(target: renamed, now: now)
        #expect(centre.ended == ["a1"] && centre.started.count == 2 && centre.activities.count == 1)
    }

    @Test func strayDuplicatesAreEnded() {
        let centre = FakeActivityCentre()
        centre.activities = [.init(activityID: "x1", target: activityTarget()), .init(activityID: "x2", target: activityTarget())]
        TripNowNextActivityService(centre: centre).sync(target: activityTarget(), now: now)
        #expect(centre.ended == ["x2"] && centre.started.isEmpty)
    }

    @Test func nothingStartsWhenTheUserTurnedLiveActivitiesOff() {
        let centre = FakeActivityCentre()
        centre.areActivitiesEnabled = false
        TripNowNextActivityService(centre: centre).sync(target: activityTarget(), now: now)
        #expect(centre.started.isEmpty && centre.activities.isEmpty)
    }

    @Test func turningLiveActivitiesOffStillLetsARunningOneEnd() {
        let centre = FakeActivityCentre()
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        centre.areActivitiesEnabled = false
        service.sync(target: nil, now: now)
        #expect(centre.activities.isEmpty)
    }

    @Test func aRefusedStartIsIgnoredAndTriedAgainAtTheNextSync() {
        let centre = FakeActivityCentre()
        centre.failStart = true
        let service = TripNowNextActivityService(centre: centre)
        service.sync(target: activityTarget(), now: now)
        #expect(centre.activities.isEmpty)
        centre.failStart = false
        service.sync(target: activityTarget(), now: now)
        #expect(centre.started.count == 1)
    }

    @Test func staleAtLeaveByWhenThereIsTravelElseAtTheStart() {
        let state = activityState()
        #expect(NowNextActivityPlanner.staleDate(state, now: now) == state.leaveBy)
        let bare = activityState(leaveIn: nil)
        #expect(NowNextActivityPlanner.staleDate(bare, now: now) == bare.start)
        // Once leave-by has passed the activity goes stale at the start.
        #expect(NowNextActivityPlanner.staleDate(state, now: state.leaveBy!.addingTimeInterval(1)) == state.start)
    }

    @Test func fromTheSecondOfLeaveByTheActivityIsStaleAtTheStart() {
        // At leave-by itself the big line already reads "Time to leave": a stale date of now would be in the past.
        let state = activityState()
        #expect(NowNextActivityPlanner.staleDate(state, now: state.leaveBy!) == state.start)
        #expect(NowNextActivityPlanner.staleDate(state, now: state.leaveBy!.addingTimeInterval(-1)) == state.leaveBy)
    }

    @Test func moreRelevantInTheLastHour() {
        let state = activityState()
        #expect(NowNextActivityPlanner.relevance(state, now: state.leaveBy!.addingTimeInterval(-3_600)) == 100)
        #expect(NowNextActivityPlanner.relevance(state, now: state.leaveBy!.addingTimeInterval(-3_601)) == 60)
    }
}

#endif

// MARK: - The widget's rules

@Suite struct TripNowNextWidgetTests {
    private let t0 = Date(timeIntervalSince1970: 2_000_000)

    private func entry(_ id: String, start: TimeInterval, leaveBy: TimeInterval? = nil, stop: String = "s1",
                       day: String = "2026-06-02") -> NowNextEntry {
        NowNextEntry(tripID: "t1", tripName: "Spring tour", tripEmoji: "🧭", accentColorHex: "#2DD4BF", stopID: stop, day: day,
                     planID: id, planName: id, start: t0.addingTimeInterval(start), leaveBy: leaveBy.map { t0.addingTimeInterval($0) },
                     caption: "Next · \(id) · 11:00", startText: "11:00", journey: nil, modeSymbol: nil)
    }

    @Test func theTimelineHasAnEntryNowAndOneAtEveryLeaveByAndStart() {
        let entries = [entry("A", start: 3_600, leaveBy: 2_760), entry("B", start: 7_200)]
        let result = NowNextTimeline.slots(entries, now: t0)
        #expect(result.slots.map(\.date) == [t0, t0 + 2_760, t0 + 3_600, t0 + 7_200])
        #expect(result.slots.map { $0.entry?.planID } == ["A", "A", "B", nil])
        #expect(result.slots.map { $0.following?.planID } == ["B", "B", nil, nil])
        #expect(result.reloadAt == t0 + 7_200, "Reload after the last boundary")
    }

    @Test func eachSlotShowsItsOwnPhase() {
        let a = entry("A", start: 3_600, leaveBy: 2_760)
        let slots = NowNextTimeline.slots([a], now: t0).slots
        let phases = slots.compactMap { slot in slot.entry.map { NowNextPhase(start: $0.start, leaveBy: $0.leaveBy, now: slot.date) } }
        #expect(phases == [.leaveIn(t0 + 2_760), .timeToLeave(t0 + 3_600)])
    }

    @Test func withNoEntriesTheTimelineIsOneEmptySlotReloadedInSixHours() {
        let result = NowNextTimeline.slots([], now: t0)
        #expect(result.slots == [NowNextTimeline.Slot(date: t0, entry: nil, following: nil)])
        #expect(result.reloadAt == t0 + 6 * 3_600)
    }

    @Test func entriesAllInThePastReloadInAnHour() {
        let result = NowNextTimeline.slots([entry("Old", start: -60)], now: t0)
        #expect(result.slots.count == 1 && result.slots[0].entry == nil)
        #expect(result.reloadAt == t0 + 3_600)
    }

    @Test func theTimelineKeepsAtMostSixteenBoundaries() {
        let many = (1...20).map { entry("P\($0)", start: TimeInterval($0 * 600), leaveBy: TimeInterval($0 * 600 - 300)) }
        #expect(NowNextTimeline.slots(many, now: t0).slots.count == 17)
    }

    @Test func aPlanThatHasStartedMovesTheWidgetOnToTheNext() {
        let entries = [entry("A", start: 600), entry("B", start: 3_600)]
        #expect(NowNextPhase.current(entries, at: t0 + 600)?.planID == "B")
        #expect(NowNextPhase.current(entries, at: t0 + 599)?.planID == "A")
    }

    @Test func theWordsFollowThePhase() {
        #expect(NowNextPhase.leaveIn(t0).words == "Leave in ")
        #expect(NowNextPhase.timeToLeave(t0).words == "Time to leave")
        #expect(NowNextPhase.startsIn(t0).words == "Starts in ")
        #expect(NowNextPhase.startingNow.words == "Starting now")
    }

    @Test func onlyLeaveInAndStartsInCountDown() {
        #expect(NowNextPhase.leaveIn(t0).countdownTo == t0)
        #expect(NowNextPhase.startsIn(t0).countdownTo == t0)
        #expect(NowNextPhase.timeToLeave(t0).countdownTo == nil)
        #expect(NowNextPhase.startingNow.countdownTo == nil)
    }

    @Test func theLinkCarriesTheTripTheStopAndTheDay() throws {
        let link = try #require(entry("A", start: 60, stop: "stop-1", day: "2026-06-03").link)
        #expect(link.absoluteString == "clearlist://list?id=t1&stop=stop-1&day=2026-06-03")
        let parts = try #require(URLComponents(url: link, resolvingAgainstBaseURL: false))
        #expect(parts.scheme == "clearlist" && parts.host == "list")
        #expect(parts.queryItems?.first { $0.name == "stop" }?.value == "stop-1")
        #expect(parts.queryItems?.first { $0.name == "day" }?.value == "2026-06-03")
    }

    @Test func theLinkIsTheOneTheAppReadsBackAsTheDay() throws {
        let stop = UUID().uuidString.lowercased()
        let link = try #require(entry("A", start: 60, stop: stop, day: "2026-06-03").link)
        #expect(link == TripDayLink.url(tripID: "t1", stopID: stop, day: "2026-06-03"))
        let parts = try #require(URLComponents(url: link, resolvingAgainstBaseURL: false))
        let read = TripDayLink.parse(stop: parts.queryItems?.first { $0.name == "stop" }?.value,
                                     day: parts.queryItems?.first { $0.name == "day" }?.value)
        #expect(read == TripDayLink.Target(stopID: stop, day: "2026-06-03"))
    }

    @Test func anEmptyWidgetOpensTheApp() {
        #expect(NowNextTimeline.link(nil).absoluteString == "clearlist://")
        #expect(NowNextTimeline.link(entry("A", start: 60)).absoluteString.hasPrefix("clearlist://list?id=t1"))
    }
}
