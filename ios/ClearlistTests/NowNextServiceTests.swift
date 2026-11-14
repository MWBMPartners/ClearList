//
//  NowNextServiceTests.swift
//  ClearlistTests
//
//  Now and next, the app side (holiday plan M9a §2.2, §2.6-§2.8): the collector over an in-memory store, the leg
//  asking, the leave-reminder scheduler (an injected clock, a fake notification centre, isolated ledgers), the
//  64-request budget, the setting, the permission card's rule and the day link. The pure rules are NowNextTests.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

// MARK: - Fixtures

private let london = TimeZone(identifier: "Europe/London")!
private let british = Locale(identifier: "en_GB")
private let day1 = "2026-06-02"

/// Answers every request with the same time; counts calls.
private final class FixedETA: TravelETAProviding, @unchecked Sendable {
    var seconds = 840
    var calls: [TravelRequest] = []
    func eta(for request: TravelRequest) async throws -> TravelETA? {
        calls.append(request)
        return TravelETA(seconds: seconds, meters: 1_000)
    }
}

@MainActor private final class Ticks {
    var date = Date(timeIntervalSince1970: 1_800_000_000)
    var ms = 0
}

@MainActor
private func travelStore(_ provider: FixedETA, _ ticks: Ticks? = nil) -> TravelETAStore {
    let ticks = ticks ?? Ticks()
    return TravelETAStore(provider: provider, cache: TravelCache(directory: nil), now: { ticks.date }, ticks: { ticks.ms },
                   sleep: { ticks.ms += $0; ticks.date.addTimeInterval(TimeInterval($0) / 1000) })
}

private func isolatedDefaults() -> UserDefaults {
    let suite = "clearlist.test.nownext.\(UUID().uuidString)"
    let defaults = UserDefaults(suiteName: suite)!
    defaults.removePersistentDomain(forName: suite)
    return defaults
}

/// A trip fixture: a root with one London stop of two days (2026-06-02, 2026-06-03).
@MainActor
private struct TripFixture {
    let container: ModelContainer
    let context: ModelContext
    let root: ClearList
    let stop: ClearList

    init(rootName: String = "Spring tour") throws {
        container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
        root = ClearList(name: rootName, emoji: "🧭", listType: .general, accentColorHex: "#2DD4BF")
        root.layout = TripLayout.itinerary
        root.eventDate = TripTime.noon(day: day1, zone: london)
        root.eventEndDate = TripTime.noon(day: "2026-06-03", zone: london)
        context.insert(root)
        let place = Place(name: "London", address: "England", latitude: 51.5074, longitude: -0.1278, appleMapsID: nil,
                          timeZoneID: "Europe/London")
        stop = TripTreeEdits.addStop(named: "London", place: place, firstDay: day1, lastDay: "2026-06-03", under: root, lists: [root],
                                     in: context)!
    }

    /// A timed plan on `day` at `minute` of the day, optionally with a place.
    @discardableResult
    func plan(_ name: String, minute: Int?, day: String? = day1, duration: Int? = 60, at point: (Double, Double)? = nil,
              in list: ClearList? = nil) -> ListItem {
        let item = ListItem(name: name, emoji: "", category: .other, sortOrder: stop.items.count)
        item.dayDate = day
        if let minute, let day { item.startAt = TripTime.instant(day: day, minute: minute, zone: london) }
        item.durationMinutes = duration
        if let point {
            item.place = Place(name: name, address: "London", latitude: point.0, longitude: point.1, appleMapsID: nil,
                               timeZoneID: "Europe/London")
        }
        context.insert(item)
        (list ?? stop).items.append(item)
        return item
    }

    func collect(_ store: TravelETAStore, scope: String = "guest", me: String? = nil) -> NowNextCollection {
        NowNextCollector.collect(in: context, accountScope: scope, store: store, myUserID: me)
    }

    /// Two plans with places, so the second has a leg.
    func twoLegs() {
        plan("Museum", minute: 600, at: (51.5194, -0.127))
        plan("Lunch", minute: 720, at: (51.5128, -0.1269))
    }
}

private func at(_ day: String, _ minute: Int) -> Int { TripTime.epoch(TripTime.instant(day: day, minute: minute, zone: london)!) }

// MARK: - Collector

@MainActor
@Suite struct NowNextCollectorTests {
    @Test func timedPlansBecomeValuesWithLowercaseIdsAndTheStopsZone() throws {
        let trip = try TripFixture()
        let item = trip.plan("Tower of London", minute: 660, at: (51.5081, -0.0759))
        trip.plan("Walk", minute: nil)
        let collected = trip.collect(travelStore(FixedETA()))
        #expect(collected.plans.count == 1, "An untimed plan is not a Now and next plan")
        let plan = try #require(collected.plans.first)
        #expect(plan.id == item.id.uuidString.lowercased())
        #expect(plan.tripID == trip.root.id.uuidString.lowercased())
        #expect(plan.stopID == trip.stop.id.uuidString.lowercased())
        #expect(plan.day == day1 && plan.name == "Tower of London" && plan.placeName == "Tower of London")
        #expect(plan.start == at(day1, 660) && plan.zoneID == "Europe/London")
        #expect(plan.onDay && plan.remindsHere && !plan.checked && !plan.crossedOut)
        #expect(collected.trips[plan.tripID] == NowNextTrip(name: "Spring tour", emoji: "🧭", accentColorHex: "#2DD4BF"))
        #expect(collected.zones[plan.stopID]?.identifier == "Europe/London")
    }

    @Test func ideasNeverAppearEvenWithARememberedTime() throws {
        let trip = try TripFixture()
        let idea = trip.plan("Idea", minute: 600, day: nil)
        idea.startAt = TripTime.instant(day: day1, minute: 600, zone: london)
        trip.plan("Off the trip", minute: 600, day: "2026-07-01")
        #expect(trip.collect(travelStore(FixedETA())).plans.isEmpty)
    }

    @Test func doneAndCrossedOutPlansAreCarriedForTheRulesToSkip() throws {
        let trip = try TripFixture()
        trip.plan("Done", minute: 600).isChecked = true
        trip.plan("Crossed", minute: 660).setCrossedOut(true, by: nil)
        let plans = trip.collect(travelStore(FixedETA())).plans
        #expect(plans.count == 2)
        #expect(NowNext.upcoming(plans, now: 0).isEmpty)
    }

    @Test func archivedTripsAndTemplatesAreLeftOut() throws {
        let trip = try TripFixture()
        trip.plan("Museum", minute: 600)
        trip.root.isArchived = true
        #expect(trip.collect(travelStore(FixedETA())).plans.isEmpty)
        trip.root.isArchived = false
        trip.root.isTemplate = true
        #expect(trip.collect(travelStore(FixedETA())).plans.isEmpty)
        trip.root.isTemplate = false
        #expect(trip.collect(travelStore(FixedETA())).plans.count == 1)
    }

    @Test func aSharedTripOfAnotherAccountIsLeftOut() throws {
        let trip = try TripFixture()
        trip.plan("Museum", minute: 600)
        trip.root.isSharedRemotely = true
        trip.root.sharedAccountScope = "acct-a"
        let store = travelStore(FixedETA())
        #expect(trip.collect(store, scope: "acct-b").plans.isEmpty)
        #expect(trip.collect(store, scope: "guest").plans.isEmpty)
        #expect(trip.collect(store, scope: "acct-a").plans.count == 1)
    }

    @Test func aLegIsFoundForTheSecondPlanAndValuedFromTheCache() async throws {
        let trip = try TripFixture()
        trip.twoLegs()
        let provider = FixedETA()
        let store = travelStore(provider)
        var collected = trip.collect(store)
        let lunch = try #require(collected.plans.first { $0.name == "Lunch" })
        let museum = try #require(collected.plans.first { $0.name == "Museum" })
        #expect(museum.travelSeconds == nil && collected.legs[museum.id] == nil, "The first plan of a day has no leg into it")
        let leg = try #require(collected.legs[lunch.id])
        #expect(leg.slot == "now-next|\(museum.id)|\(lunch.id)")
        #expect(lunch.travelSeconds == nil)
        store.want(slot: leg.slot, leg.request)
        await store.settle()
        collected = trip.collect(store)
        let valued = try #require(collected.plans.first { $0.name == "Lunch" })
        #expect(valued.travelSeconds == 840)
        #expect(valued.travelMode == .walk)
    }

    @Test func aStaleValueIsUsedAndTheLegUsesThePlansOwnMode() async throws {
        let trip = try TripFixture()
        trip.twoLegs()
        trip.stop.items.first { $0.name == "Museum" }?.travelModeToNext = TravelMode.drive.rawValue
        let provider = FixedETA()
        let ticks = Ticks()
        let store = travelStore(provider, ticks)
        let lunch = try #require(trip.collect(store).plans.first { $0.name == "Lunch" })
        let leg = try #require(trip.collect(store).legs[lunch.id])
        #expect(leg.request.mode == .drive)
        store.want(slot: leg.slot, leg.request)
        await store.settle()
        ticks.date.addTimeInterval(3 * 86_400)
        let later = try #require(trip.collect(store).plans.first { $0.name == "Lunch" })
        #expect(later.travelSeconds == 840, "A stale answer still counts")
        #expect(later.travelMode == .drive)
    }

    @Test func aSharedTripRemindsOnlyTheAssigneeOfAnAssignedPlan() throws {
        let trip = try TripFixture()
        trip.root.isSharedRemotely = true
        trip.root.sharedAccountScope = "me-scope"
        let mine = trip.plan("Mine", minute: 600)
        mine.assignedTo = "Me"
        mine.assignedToUserID = "USER-1"
        let theirs = trip.plan("Theirs", minute: 660)
        theirs.assignedTo = "Them"
        theirs.assignedToUserID = "user-2"
        trip.plan("Nobody", minute: 720)
        let plans = trip.collect(travelStore(FixedETA()), scope: "me-scope", me: "user-1").plans
        #expect(Dictionary(uniqueKeysWithValues: plans.map { ($0.name, $0.remindsHere) }) == ["Mine": true, "Theirs": false, "Nobody": true])
    }

    @Test func eachStopReadsInItsOwnZone() throws {
        let trip = try TripFixture()
        let paris = Place(name: "Paris", address: "France", latitude: 48.85, longitude: 2.35, appleMapsID: nil, timeZoneID: "Europe/Paris")
        let stop = try #require(TripTreeEdits.addStop(named: "Paris", place: paris, firstDay: "2026-06-04", lastDay: "2026-06-04",
                                                      under: trip.root, lists: [trip.root, trip.stop], in: trip.context))
        let item = ListItem(name: "Eiffel Tower", emoji: "", category: .other, sortOrder: 0)
        item.dayDate = "2026-06-04"
        item.startAt = TripTime.instant(day: "2026-06-04", minute: 660, zone: TimeZone(identifier: "Europe/Paris")!)
        trip.context.insert(item)
        stop.items.append(item)
        let collected = trip.collect(travelStore(FixedETA()))
        let plan = try #require(collected.plans.first)
        #expect(plan.zoneID == "Europe/Paris")
        #expect(collected.zones[stop.id.uuidString.lowercased()]?.identifier == "Europe/Paris")
        #expect(NowNextText.time(plan.start, zone: TimeZone(identifier: plan.zoneID)!, locale: british) == "11:00")
    }
}

// MARK: - Asking for legs

@MainActor
@Suite struct NowNextLegTests {
    private func plan(_ id: String, start: Int, travel: Int? = nil) -> NowNextPlan {
        NowNextPlan(id: id, tripID: "t", stopID: "s", day: day1, name: id, placeName: nil, start: start, zoneID: "Europe/London",
                    travelSeconds: travel, travelMode: travel == nil ? nil : .walk)
    }

    private func collection(_ plans: [NowNextPlan]) -> NowNextCollection {
        var result = NowNextCollection(plans: plans)
        for (index, plan) in plans.enumerated() {
            let from = TravelPoint(lat: 51.5, lng: -0.1), to = TravelPoint(lat: 51.5 + Double(index) / 100, lng: -0.05)
            result.legs[plan.id] = NowNextLeg(slot: "now-next|x|\(plan.id)",
                                              request: TravelRequests.of(from: from, to: to, mode: .walk, departure: nil, zone: london))
        }
        return result
    }

    @Test func onlyTheFirstThreeUpcomingPlansWithinTheHorizonAreAsked() async {
        let now = 1_000_000
        let plans = [plan("a", start: now + 600), plan("b", start: now + 1_200), plan("c", start: now + 1_800), plan("d", start: now + 2_400),
                     plan("far", start: now + 13 * 3_600)]
        let provider = FixedETA()
        let store = travelStore(provider)
        let asked = NowNextService.askForLegs(collection(plans), now: now, store: store)
        await store.settle()
        #expect(asked.map(\.slot) == ["now-next|x|a", "now-next|x|b", "now-next|x|c"])
        #expect(provider.calls.count == 3)
    }

    @Test func aPlanThatAlreadyHasATravelTimeOrNoLegIsNotAsked() async {
        let now = 1_000_000
        var set = collection([plan("a", start: now + 600, travel: 300), plan("b", start: now + 1_200), plan("c", start: now + 1_800)])
        set.legs["c"] = nil
        let provider = FixedETA()
        let store = travelStore(provider)
        let asked = NowNextService.askForLegs(set, now: now, store: store)
        await store.settle()
        #expect(asked.map(\.slot) == ["now-next|x|b"])
        #expect(provider.calls.count == 1)
    }

    @Test func aFreshAnswerIsNotAskedForAgain() async {
        let now = 1_000_000
        let set = collection([plan("a", start: now + 600)])
        let provider = FixedETA()
        let store = travelStore(provider)
        NowNextService.askForLegs(set, now: now, store: store)
        await store.settle()
        NowNextService.askForLegs(set, now: now, store: store)
        await store.settle()
        #expect(provider.calls.count == 1)
    }
}

// MARK: - Fake notification centre

@MainActor
private final class FakeCenter: LeaveNotificationCenter {
    var status = LeaveAuthorization.allowed
    var pending: [String: LeaveRequest] = [:]
    /// Pending ids of other kinds (lists' own reminders).
    var others: Set<String> = []
    var added: [LeaveRequest] = []
    var removed: [String] = []

    func authorization() async -> LeaveAuthorization { status }
    func pendingIDs() async -> [String] { Array(pending.keys) + others }
    func add(_ request: LeaveRequest) async {
        added.append(request)
        pending[request.id] = request
    }
    func remove(_ ids: [String]) {
        removed += ids
        for id in ids { pending[id] = nil }
    }
}

private func leavePlan(_ id: String, start: Int, travel: Int? = 900, name: String? = nil, zone: String = "Europe/London",
                       reminds: Bool = true) -> NowNextPlan {
    NowNextPlan(id: id, tripID: "11111111-2222-3333-4444-555555555555", stopID: "66666666-7777-8888-9999-aaaaaaaaaaaa", day: day1,
                name: name ?? "Plan \(id)", placeName: nil, start: start, zoneID: zone, remindsHere: reminds, travelSeconds: travel,
                travelMode: travel == nil ? nil : .walk)
}

// MARK: - The scheduler

@MainActor
@Suite struct LeaveReminderSchedulerTests {
    private let now = 1_780_000_000
    private let defaults = isolatedDefaults()
    private let center = FakeCenter()

    private func scheduler() -> LeaveReminderScheduler { LeaveReminderScheduler(center: center, defaults: defaults, locale: british) }

    @Test func aReminderIsTenMinutesBeforeLeaveByWithTheRightWords() async throws {
        // Starts in 2 h, 15 min of travel: leave by +1 h 45; fires at +1 h 35.
        let plan = leavePlan("p1", start: now + 7_200, name: "Tower of London")
        await scheduler().refresh(plans: [plan], now: now)
        let request = try #require(center.added.first)
        #expect(request.id == "clearlist.leave.p1")
        #expect(request.interval == TimeInterval(7_200 - 900 - 600))
        #expect(request.title == "Leave in 10 min for Tower of London")
        #expect(request.body.hasSuffix("starts \(NowNextText.time(plan.start, zone: london, locale: british))"))
        #expect(request.body.hasPrefix("15 min walking"))
        #expect(request.threadID == "clearlist.leave.11111111-2222-3333-4444-555555555555")
        #expect(request.userInfo == ["listID": plan.tripID, "tripStopID": plan.stopID, "tripDay": day1])
    }

    @Test func aPlanWithoutTravelGetsNoReminder() async {
        await scheduler().refresh(plans: [leavePlan("p1", start: now + 7_200, travel: nil)], now: now)
        #expect(center.added.isEmpty)
    }

    @Test func neverLateAReminderLessThanFiveSecondsAheadIsNotScheduled() async {
        let late = leavePlan("late", start: now + 1_500 + 4)      // fires in 4 s
        let ok = leavePlan("ok", start: now + 1_500 + 5)          // fires in 5 s
        await scheduler().refresh(plans: [late, ok], now: now)
        #expect(center.added.map(\.id) == ["clearlist.leave.ok"])
        #expect(center.added.first?.interval == 5)
    }

    @Test func nothingBeyondADayAheadAndAtMostSixAreHeld() async {
        var plans = (0..<8).map { leavePlan("p\($0)", start: now + 3_600 + $0 * 600) }
        plans.append(leavePlan("tomorrow", start: now + 86_400 + 3_600))
        await scheduler().refresh(plans: plans, now: now)
        #expect(center.added.map(\.id) == (0..<6).map { "clearlist.leave.p\($0)" })
        #expect(center.pending.count == LeaveNotices.maxPending)
    }

    @Test func aChangedEtaMovesTheReminderByReplacingTheSameId() async throws {
        let sut = scheduler()
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200, travel: 900)], now: now)
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200, travel: 1_800)], now: now + 60)
        #expect(center.added.map(\.id) == ["clearlist.leave.p1", "clearlist.leave.p1"])
        #expect(center.pending.count == 1)
        let moved = try #require(center.pending["clearlist.leave.p1"])
        #expect(moved.interval == TimeInterval(7_200 - 1_800 - 600 - 60))
        #expect(sut.scheduled["clearlist.leave.p1"]?.fireAt == now + 7_200 - 1_800 - 600)
        #expect(sut.scheduled["clearlist.leave.p1"]?.start == now + 7_200)
    }

    @Test func aPlanThatMovedOrWentAwayIsRemovedOrReplaced() async {
        let sut = scheduler()
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200), leavePlan("p2", start: now + 9_000)], now: now)
        // p1 is done (not in the plans any more, as the collector keeps it but the rules skip it), p2 moved later.
        var done = leavePlan("p1", start: now + 7_200)
        done.checked = true
        await sut.refresh(plans: [done, leavePlan("p2", start: now + 10_800)], now: now + 30)
        #expect(center.removed == ["clearlist.leave.p1"])
        #expect(center.pending.keys.sorted() == ["clearlist.leave.p2"])
        #expect(center.pending["clearlist.leave.p2"]?.interval == TimeInterval(10_800 - 900 - 600 - 30))
    }

    @Test func aFiredReminderIsNotRepeatedForTheSameStartButIsForAMovedPlan() async {
        let sut = scheduler()
        let plan = leavePlan("p1", start: now + 7_200)
        await sut.refresh(plans: [plan], now: now)
        let fireAt = now + 7_200 - 900 - 600
        // The reminder has fired by the next refresh, which is 5 minutes later: it is recorded, and not added again.
        center.pending = [:]
        center.added = []
        await sut.refresh(plans: [plan], now: fireAt + 300)
        #expect(sut.fired == ["p1": plan.start])
        #expect(center.added.isEmpty)
        #expect(sut.scheduled.isEmpty)
        // The plan moves an hour later: a new start, so it is reminded again.
        var moved = plan
        moved.start += 3_600
        await sut.refresh(plans: [moved], now: fireAt + 600)
        #expect(center.added.map(\.id) == ["clearlist.leave.p1"])
    }

    @Test func aFiredReminderIsNotRepeatedWhenAShorterJourneyMovesItLater() async {
        // The dedupe on its own: the new moment is still ahead, so only the fired ledger keeps it from coming again.
        let sut = scheduler()
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200, travel: 900)], now: now)
        let fireAt = now + 7_200 - 900 - 600
        center.pending = [:]   // it went off
        // Two minutes later the journey is 5 min: leave-by is 10 min later and its reminder time still ahead, but the
        // start is the same.
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200, travel: 300)], now: fireAt + 120)
        #expect(sut.fired == ["p1": now + 7_200])
        #expect(center.added.count == 1, "Reminded once for this start")
        #expect(sut.scheduled.isEmpty && center.pending.isEmpty)
    }

    @Test func aReminderAboutToGoOffIsLeftToFire() async {
        let sut = scheduler()
        let plan = leavePlan("p1", start: now + 7_200)
        await sut.refresh(plans: [plan], now: now)
        let fireAt = now + 7_200 - 900 - 600
        // A refresh 3 s before it goes off: too late to add it again (never late), and removing it would lose it.
        await sut.refresh(plans: [plan], now: fireAt - 3)
        #expect(center.removed.isEmpty, "It is left to fire")
        #expect(center.added.count == 1, "…and not added again")
        #expect(center.pending.keys.sorted() == ["clearlist.leave.p1"])
        #expect(sut.scheduled["clearlist.leave.p1"] == LeaveScheduledRecord(plan: "p1", fireAt: fireAt, start: plan.start),
                "It stays in the ledger…")
        // It goes off; the next refresh records it, and a shorter journey (a later moment, the same start) doesn't repeat it.
        center.pending = [:]
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200, travel: 300)], now: fireAt + 60)
        #expect(sut.fired == ["p1": plan.start], "…until it has fired")
        #expect(center.added.count == 1)
    }

    @Test func inItsLastSecondsADonePlansReminderGoesAndALongerJourneyKeepsIt() async {
        let sut = scheduler()
        let plans = ["p1", "p2", "p3"].map { leavePlan($0, start: now + 7_200) }
        await sut.refresh(plans: plans, now: now)
        let fireAt = now + 7_200 - 900 - 600
        var done = plans[0]
        done.checked = true
        var moved = plans[2]
        moved.start += 3_600
        // 3 s before they go off: p1 is done, p2's journey grows by a minute (its new moment has passed: it still goes off
        // at the one armed), p3 moved an hour later (the same id, armed again for the new start).
        await sut.refresh(plans: [done, leavePlan("p2", start: now + 7_200, travel: 960), moved], now: fireAt - 3)
        #expect(center.removed == ["clearlist.leave.p1"])
        #expect(center.pending.keys.sorted() == ["clearlist.leave.p2", "clearlist.leave.p3"])
        #expect(sut.scheduled["clearlist.leave.p2"]?.fireAt == fireAt)
        #expect(sut.scheduled["clearlist.leave.p3"]?.fireAt == moved.start - 900 - 600)
        #expect(center.added.map(\.id) == ["clearlist.leave.p1", "clearlist.leave.p2", "clearlist.leave.p3", "clearlist.leave.p3"])
    }

    @Test func theFiredLedgerForgetsPlansFromMoreThanADayAgo() async {
        let sut = scheduler()
        sut.fired = ["old": now - 86_400 - 1, "recent": now - 3_600]
        await sut.refresh(plans: [], now: now)
        #expect(sut.fired == ["recent": now - 3_600])
    }

    @Test func turningTheSettingOffRemovesEverythingButKeepsTheFiredLedger() async {
        let sut = scheduler()
        sut.fired = ["x": now + 100]
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now)
        center.others = ["clearlist.reset.abc"]
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now, enabled: false)
        #expect(center.pending.isEmpty)
        #expect(center.removed == ["clearlist.leave.p1"], "Only leave reminders are removed, never a list's own")
        #expect(sut.scheduled.isEmpty)
        #expect(sut.fired == ["x": now + 100])
        // Turned back on, it is scheduled again.
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now + 10)
        #expect(center.pending.keys.sorted() == ["clearlist.leave.p1"])
    }

    @Test(arguments: [LeaveAuthorization.notDetermined, .denied])
    func withoutPermissionNothingIsScheduledAndPendingOnesGo(status: LeaveAuthorization) async {
        let sut = scheduler()
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now)
        center.status = status
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now + 10)
        #expect(center.pending.isEmpty)
        #expect(sut.scheduled.isEmpty)
        #expect(center.added.count == 1)
    }

    @Test func aTripOverLeavesNothingPending() async {
        let sut = scheduler()
        await sut.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now)
        await sut.refresh(plans: [], now: now + 10)
        #expect(center.pending.isEmpty)
    }

    @Test func plansForSomeoneElseAreNotReminded() async {
        await scheduler().refresh(plans: [leavePlan("p1", start: now + 7_200, reminds: false)], now: now)
        #expect(center.added.isEmpty)
    }

    @Test func theLedgersSurviveALaunch() async {
        await scheduler().refresh(plans: [leavePlan("p1", start: now + 7_200)], now: now)
        let again = scheduler()   // a fresh scheduler over the same defaults, as after a relaunch
        #expect(again.scheduled.keys.sorted() == ["clearlist.leave.p1"])
        let fireAt = now + 7_200 - 900 - 600
        await again.refresh(plans: [leavePlan("p1", start: now + 7_200)], now: fireAt + 1)
        #expect(again.fired == ["p1": now + 7_200])
    }

    @Test func theIntervalIsAbsoluteAcrossTheSpringForwardGap() async throws {
        // 2026-03-29 01:00 GMT is the UK spring-forward moment. A plan at 02:30 BST (01:30 GMT... 3 600 s after) with the
        // clock at 00:00 GMT: the reminder is plain seconds, whatever the wall clock does in between.
        let midnight = TripTime.epoch(TripTime.instant(day: "2026-03-29", minute: 0, zone: london)!)
        let start = TripTime.epoch(TripTime.instant(day: "2026-03-29", minute: 3 * 60, zone: london)!)   // 03:00 BST = 02:00 GMT
        #expect(start - midnight == 2 * 3_600, "Midnight to 03:00 is two real hours on the change day")
        await scheduler().refresh(plans: [leavePlan("dst", start: start, travel: 600)], now: midnight)
        let request = try #require(center.added.first)
        #expect(request.interval == TimeInterval(2 * 3_600 - 600 - 600))
        #expect(request.body.hasSuffix("starts 03:00"))
    }

    @Test func aZoneChangeMovesTheWordsButNotTheMoment() async throws {
        let start = now + 7_200
        let uk = leavePlan("uk", start: start, zone: "Europe/London")
        let ny = leavePlan("ny", start: start, zone: "America/New_York")
        await scheduler().refresh(plans: [uk, ny], now: now)
        let ukRequest = try #require(center.pending["clearlist.leave.uk"])
        let nyRequest = try #require(center.pending["clearlist.leave.ny"])
        #expect(ukRequest.interval == nyRequest.interval)
        #expect(ukRequest.body != nyRequest.body, "The start reads in each plan's own zone")
        #expect(nyRequest.body.hasSuffix(NowNextText.time(start, zone: TimeZone(identifier: "America/New_York")!, locale: british)))
    }
}

// MARK: - The 64-request budget

@MainActor
@Suite struct NotificationBudgetTests {
    @Test func sixSlotsAreAlwaysLeftForLeaveReminders() {
        #expect(NotificationService.dueRoom(reservedByLists: 0, pendingLeave: 0) == 54)
        // Leave reminders already pending are counted in the reserved total, and come off it.
        #expect(NotificationService.dueRoom(reservedByLists: 6, pendingLeave: 6) == 54)
        #expect(NotificationService.dueRoom(reservedByLists: 10, pendingLeave: 4) == 48)
        // Whatever the lists use, due reminders never take the last six of the 64.
        for lists in 0...54 {
            let room = NotificationService.dueRoom(reservedByLists: lists, pendingLeave: 0)
            #expect(lists + room + LeaveNotices.maxPending <= 64)
            #expect(room >= 0)
        }
        #expect(NotificationService.dueRoom(reservedByLists: 60, pendingLeave: 0) == 0)
    }

    @Test func fullyUsedBudgetStillHoldsTheSixSoonestLeaveReminders() async {
        let center = FakeCenter()
        center.others = Set((0..<54).map { "clearlist.due.\($0)" })   // the most due reminders the budget now allows
        let now = 1_780_000_000
        let sut = LeaveReminderScheduler(center: center, defaults: isolatedDefaults(), locale: british)
        await sut.refresh(plans: (0..<10).map { leavePlan("p\($0)", start: now + 3_600 + $0 * 600) }, now: now)
        #expect(center.pending.count == 6)
        #expect(center.pending.count + center.others.count == 60)
    }
}

// MARK: - The service

@MainActor
@Suite struct NowNextServiceRefreshTests {
    private func service(_ centre: FakeActivityCentre) -> (NowNextService, TravelETAStore) {
        let store = travelStore(FixedETA())
        return (NowNextService(scheduler: LeaveReminderScheduler(center: FakeCenter(), defaults: isolatedDefaults()),
                               store: { store }, publish: { _, _ in false },
                               activity: TripNowNextActivityService(centre: centre)), store)
    }

    private func refresh(_ service: NowNextService, _ trip: TripFixture, at now: Int) async {
        await service.refresh(in: trip.context, accountScope: "guest", isActive: false, now: Date(timeIntervalSince1970: TimeInterval(now)))
    }

    @Test func aRefreshStartsTheActivityOnlyWithinEightHoursOfTheNextPlan() async throws {
        let trip = try TripFixture()
        trip.plan("Museum", minute: 600)
        let centre = FakeActivityCentre()
        let (service, _) = service(centre)
        await refresh(service, trip, at: at(day1, 600) - 8 * 3_600 - 1)
        #expect(centre.started.isEmpty)
        await refresh(service, trip, at: at(day1, 600) - 8 * 3_600)
        #expect(centre.started.count == 1)
        #expect(centre.started.first?.state.planName == "Museum" && centre.started.first?.tripName == "Spring tour")
        await refresh(service, trip, at: at(day1, 600) - 7 * 3_600)
        #expect(centre.started.count == 1 && centre.activities.count == 1, "A later refresh does not start another")
    }

    @Test func aRefreshMovesTheActivityToTheFollowingPlanOnceTheFirstHasStarted() async throws {
        let trip = try TripFixture()
        trip.plan("Museum", minute: 600)
        trip.plan("Lunch", minute: 720)
        let centre = FakeActivityCentre()
        let (service, _) = service(centre)
        await refresh(service, trip, at: at(day1, 540))
        #expect(centre.activities.first?.target.state.planName == "Museum")
        await refresh(service, trip, at: at(day1, 601))
        #expect(centre.updated.last?.state.planName == "Lunch" && centre.started.count == 1)
    }

    @Test func aRefreshEndsTheActivityWhenThePlansAreOver() async throws {
        let trip = try TripFixture()
        trip.plan("Museum", minute: 600)
        let centre = FakeActivityCentre()
        let (service, _) = service(centre)
        await refresh(service, trip, at: at(day1, 540))
        #expect(centre.activities.count == 1)
        await refresh(service, trip, at: at(day1, 601))
        #expect(centre.activities.isEmpty && centre.ended.count == 1)
    }

    @Test func aRefreshEndsTheActivityWhenThePlanIsDoneOrTheTripIsArchived() async throws {
        let trip = try TripFixture()
        let museum = trip.plan("Museum", minute: 600)
        let centre = FakeActivityCentre()
        let (service, _) = service(centre)
        await refresh(service, trip, at: at(day1, 540))
        museum.isChecked = true
        await refresh(service, trip, at: at(day1, 541))
        #expect(centre.activities.isEmpty)
        museum.isChecked = false
        await refresh(service, trip, at: at(day1, 542))
        #expect(centre.activities.count == 1)
        trip.root.isArchived = true
        await refresh(service, trip, at: at(day1, 543))
        #expect(centre.activities.isEmpty, "An archived trip ends its activity")
    }

    @Test func aRefreshPublishesTheSnapshotAsksForLegsAndSchedules() async throws {
        let trip = try TripFixture()
        trip.twoLegs()
        let now = at(day1, 480)   // 08:00 on the first day
        let center = FakeCenter()
        let scheduler = LeaveReminderScheduler(center: center, defaults: isolatedDefaults(), locale: british)
        let provider = FixedETA()
        let store = travelStore(provider)
        var published: [(entries: [NowNextEntry], scope: String)] = []
        let service = NowNextService(scheduler: scheduler, store: { store }, publish: { entries, scope in
            published.append((entries, scope))
            return true
        }, activity: TripNowNextActivityService(centre: FakeActivityCentre()))
        await service.refresh(in: trip.context, accountScope: "guest", isActive: true, now: Date(timeIntervalSince1970: TimeInterval(now)))
        await store.settle()
        #expect(provider.calls.count == 1, "The one leg is asked for in the foreground")
        #expect(published.count == 1 && published[0].scope == "guest")
        #expect(published[0].entries.map(\.planName) == ["Museum", "Lunch"])
        #expect(published[0].entries.first?.caption == "Next · Museum · 10:00".replacingOccurrences(of: "10:00", with: NowNextText.time(at(day1, 600), zone: london)))
        #expect(center.added.isEmpty, "No travel time yet, so no reminder yet")

        // The answer arrives: the next refresh knows the leg and schedules Lunch's reminder.
        await service.refresh(in: trip.context, accountScope: "guest", isActive: true, now: Date(timeIntervalSince1970: TimeInterval(now)))
        #expect(provider.calls.count == 1, "Nothing is asked twice")
        #expect(center.added.map(\.id) == ["clearlist.leave.\(service.collection.plans.first { $0.name == "Lunch" }!.id)"])
        #expect(published.last?.entries.last?.journey != nil)
    }

    @Test func inTheBackgroundNothingIsFetched() async throws {
        let trip = try TripFixture()
        trip.twoLegs()
        let provider = FixedETA()
        let store = travelStore(provider)
        let service = NowNextService(scheduler: LeaveReminderScheduler(center: FakeCenter(), defaults: isolatedDefaults()),
                                     store: { store }, publish: { _, _ in false },
                                     activity: TripNowNextActivityService(centre: FakeActivityCentre()))
        await service.refresh(in: trip.context, accountScope: "guest", isActive: false,
                              now: Date(timeIntervalSince1970: TimeInterval(at(day1, 480))))
        await store.settle()
        #expect(provider.calls.isEmpty)
    }
}

// MARK: - The setting and the permission card

@MainActor
@Suite struct LeavePromptTests {
    @Test func leaveRemindersAreOnByDefault() {
        let defaults = isolatedDefaults()
        #expect(LeaveReminders.isOn(in: defaults))
        defaults.set(false, forKey: LeaveReminders.key)
        #expect(!LeaveReminders.isOn(in: defaults))
        defaults.set(true, forKey: LeaveReminders.key)
        #expect(LeaveReminders.isOn(in: defaults))
        #expect(LeaveReminders.key == "clearlist.trip.leaveReminders")
    }

    @Test func theCardAsksOnlyWhenNotificationsWereNeverAsked() {
        func shows(_ status: LeaveAuthorization?, enabled: Bool = true, dismissed: Bool = false, today: Bool = true,
                   upcoming: Bool = true) -> Bool {
            LeavePrompt.shows(enabled: enabled, notAskedYet: LeavePromptCard.notAskedYet(status), dismissed: dismissed,
                              isToday: today, hasUpcomingTimedPlan: upcoming)
        }
        #expect(shows(.notDetermined))
        #expect(!shows(nil), "Until the answer is read nothing shows")
        #expect(!shows(.allowed))
        #expect(!shows(.denied))
        #expect(!shows(.notDetermined, enabled: false))
        #expect(!shows(.notDetermined, dismissed: true))
        #expect(!shows(.notDetermined, today: false))
        #expect(!shows(.notDetermined, upcoming: false))
    }

    @Test func aTimedPlanToComeIsOneThatHasNotStartedAndIsOpen() throws {
        let trip = try TripFixture()
        let now = Date(timeIntervalSince1970: TimeInterval(at(day1, 600)))
        let past = trip.plan("Past", minute: 540)
        let done = trip.plan("Done", minute: 660)
        done.isChecked = true
        let crossed = trip.plan("Crossed", minute: 700)
        crossed.setCrossedOut(true, by: nil)
        let untimed = trip.plan("Untimed", minute: nil)
        #expect(!LeavePromptCard.hasUpcomingTimedPlan([past, done, crossed, untimed], now: now))
        let later = trip.plan("Later", minute: 720)
        #expect(LeavePromptCard.hasUpcomingTimedPlan([past, later], now: now))
        let starting = trip.plan("Starting", minute: 600)
        #expect(!LeavePromptCard.hasUpcomingTimedPlan([starting], now: now), "A plan starting this second is now, not next")
    }

    @Test func theNewKeysAreTheOnesTheDesignNames() {
        #expect(LeaveReminders.dismissedKey == "clearlist.trip.leavePromptDismissed")
        #expect(LeaveReminders.scheduledKey == "clearlist.trip.leaveScheduled")
        #expect(LeaveReminders.firedKey == "clearlist.trip.leaveFired")
        #expect(LeaveReminders.openTripDayKey == "clearlist.openTripDay")
        #expect(LeaveNotices.prefix == "clearlist.leave.")
    }
}

// MARK: - The day link

@MainActor
@Suite struct TripDayLinkRoutingTests {
    private let stop = "66666666-7777-8888-9999-AAAAAAAAAAAA"

    @Test func aLinkWithAStopAndADayStoresTheKeyLowercase() {
        let defaults = isolatedDefaults()
        #expect(TripDayLink.record(stop: stop, day: "2026-06-02", in: defaults))
        #expect(defaults.string(forKey: "clearlist.openTripDay") == "66666666-7777-8888-9999-aaaaaaaaaaaa|2026-06-02")
    }

    @Test func aPlainListLinkOrABadDayStoresNothing() {
        let defaults = isolatedDefaults()
        #expect(!TripDayLink.record(stop: nil, day: nil, in: defaults))
        #expect(!TripDayLink.record(stop: stop, day: "2026-02-30", in: defaults))
        #expect(!TripDayLink.record(stop: "not-a-uuid", day: "2026-06-02", in: defaults))
        #expect(!TripDayLink.record(stop: stop, day: nil, in: defaults))
        #expect(defaults.string(forKey: "clearlist.openTripDay") == nil)
    }

    @Test func aReminderTapRoundTripsThroughTheRequestsUserInfo() async {
        let center = FakeCenter()
        let plan = leavePlan("p1", start: 1_780_007_200)
        await LeaveReminderScheduler(center: center, defaults: isolatedDefaults()).refresh(plans: [plan], now: 1_780_000_000)
        let info = center.added[0].userInfo
        let defaults = isolatedDefaults()
        #expect(TripDayLink.record(stop: info["tripStopID"], day: info["tripDay"], in: defaults))
        #expect(TripDayLink.parseStored(defaults.string(forKey: LeaveReminders.openTripDayKey)) == TripDayLink.Target(stopID: plan.stopID, day: day1))
        #expect(info["listID"] == plan.tripID, "The list opens through clearlist.openListID as before")
    }

    @Test func theTripPushesTheDayOnceWhenTheStopIsInItAndLeavesOtherTripsKeys() {
        let mine = UUID(), other = UUID()
        let key = "\(mine.uuidString.lowercased())|2026-06-02"
        #expect(TripDayLinkOpener.resolve(key, stops: [mine]) == .open(TripDayRequest(stop: mine, day: "2026-06-02")))
        #expect(TripDayLinkOpener.resolve(key, stops: [other]) == .keep)
        #expect(TripDayLinkOpener.resolve(key, stops: []) == .keep)
        #expect(TripDayLinkOpener.resolve("", stops: [mine]) == .keep)
        #expect(TripDayLinkOpener.resolve("garbage", stops: [mine]) == .clear)
        #expect(TripDayLinkOpener.resolve("\(mine.uuidString)|2026-13-45", stops: [mine]) == .clear)
    }

    @Test func theRequestIsIdentifiableByItsStopAndDay() {
        let id = UUID()
        #expect(TripDayRequest(stop: id, day: day1).id == "\(id.uuidString.lowercased())|\(day1)")
        #expect(TripDayRequest(stop: id, day: day1) != TripDayRequest(stop: id, day: "2026-06-03"))
    }
}

// MARK: - Trip roots and the event countdown

@MainActor
@Suite struct TripRootCountdownTests {
    @Test func aTripRootAndItsStopsAreTripNodesSoTheCountdownSkipsThem() throws {
        let trip = try TripFixture()
        let plain = ClearList(name: "Birthday", emoji: "🎂")
        plain.eventDate = Date(timeIntervalSince1970: 1_900_000_000)
        trip.context.insert(plain)
        #expect(trip.root.eventDate != nil && trip.stop.eventDate != nil, "The trip does have event dates")
        let events = EventCountdownEvent.events(of: [trip.root, trip.stop, plain])
        #expect(events.map(\.name) == ["Birthday"], "Only an ordinary event keeps its countdown")
    }
}
