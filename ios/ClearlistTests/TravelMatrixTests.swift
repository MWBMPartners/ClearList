//
//  TravelMatrixTests.swift
//  ClearlistTests
//
//  Optimise Day's side of the app (holiday plan M9a §4.3, §4.4, §5.3): which pairs the M6 cache already holds, the
//  `eta` calls the runner makes (batches, the 12-call cap, the client quota, the 15 s deadline, the pauses and
//  closures the replies ask for), what is estimated, how fetched times reach the gap rows, how the `eta` body and
//  reply read, and the apply and undo edits. A fake provider and in-memory stores: nothing reaches a server, MapKit
//  or the network. The maths themselves are DayOptimiseTests.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

// MARK: - Fakes

/// Answers from a script (then 600 s for everything); records every call. Used on the main actor only.
private final class FakeMatrix: TravelMatrixProviding, @unchecked Sendable {
    struct Call: Equatable { var from: TravelPoint; var to: [TravelPoint]; var mode: TravelMode; var departure: Int? }
    var script: [MatrixReply] = []
    var calls: [Call] = []
    /// Runs inside each call, after it is counted (to move the clock).
    var onCall: (@MainActor () -> Void)?

    func etas(from: TravelPoint, to: [TravelPoint], mode: TravelMode, departure: Int?) async -> MatrixReply {
        calls.append(Call(from: from, to: to, mode: mode, departure: departure))
        if let onCall { await MainActor.run { onCall() } }
        if !script.isEmpty { return script.removeFirst() }
        return .etas(to.map { _ in TravelETA(seconds: 600, meters: 800) })
    }
}

/// The gap rows' provider: the runner must never use it.
private struct NeverETA: TravelETAProviding {
    func eta(for request: TravelRequest) async throws -> TravelETA? {
        Issue.record("The runner asked MKDirections' provider")
        throw TravelETAError.failed
    }
}

private let start = 1_800_000_000

/// A runner over fakes, with a clock only its sleeps and calls move.
@MainActor
private final class Rig {
    var ms = 0
    var date = Date(timeIntervalSince1970: TimeInterval(start))
    var signedIn = true
    let fake = FakeMatrix()
    let store: TravelETAStore
    let controls: EtaCallControls

    init(perHour: Int = EtaCallQuota.perHour, perDay: Int = EtaCallQuota.perDay, callMs: Int = 0) {
        let box = ClockBox()
        store = TravelETAStore(provider: NeverETA(), cache: TravelCache(directory: nil), now: { box.date }, ticks: { box.ms },
                               sleep: { _ in })
        controls = EtaCallControls(quota: EtaCallQuota(directory: nil, perHour: perHour, perDay: perDay))
        box.rig = self
        self.box = box
        fake.onCall = { [weak self] in self?.advance(ms: callMs) }
    }

    private var box: ClockBox?

    func advance(ms: Int) {
        self.ms += ms
        date.addTimeInterval(TimeInterval(ms) / 1000)
    }

    var runner: DayOptimiseRunner {
        DayOptimiseRunner(provider: fake, store: store, controls: controls, isSignedIn: { [unowned self] in signedIn },
                          ticks: { [unowned self] in ms }, sleep: { [unowned self] in advance(ms: $0) })
    }
}

/// The store's clock closures read the rig through this (the store is built before the rig is complete).
@MainActor private final class ClockBox {
    weak var rig: Rig?
    var date: Date { rig?.date ?? Date(timeIntervalSince1970: TimeInterval(start)) }
    var ms: Int { rig?.ms ?? 0 }
}

private func point(_ n: Int) -> TravelPoint { TravelPoint(lat: 51.5 + Double(n) * 0.002, lng: -0.1 + Double(n % 3) * 0.001) }

/// k untimed plans with places, p00, p01, …: all movable.
private func movable(_ k: Int, mode: TravelMode = .walk, end: Int? = nil) -> [OptimisePlan] {
    (0..<k).map { OptimisePlan(id: String(format: "p%02d", $0), point: point($0), start: nil, end: end, checked: false, crossedOut: false, mode: mode) }
}

private func request(_ from: OptimisePlan, _ to: OptimisePlan) -> TravelRequest {
    TravelRequests.of(from: from.point!, to: to.point!, mode: from.mode, departure: from.end, zone: .gmt)
}

// MARK: - The matrix

@MainActor
@Suite struct TravelMatrixTests {
    @Test func cachedPairsAreNotFetched() async {
        let rig = Rig()
        let plans = movable(3)
        // Every pair is in the M6 cache, as a gap row would have left it.
        var matrix: [OptimisePair: Int] = [:]
        for (index, pair) in DayOptimise.neededPairs(plans).enumerated() {
            let from = plans.first { $0.id == pair.from }!, to = plans.first { $0.id == pair.to }!
            rig.store.absorb(request(from, to), TravelETA(seconds: 100 + index * 10, meters: nil))
            matrix[pair] = 100 + index * 10
        }
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.fake.calls.isEmpty && run.calls == 0, "Nothing is missing, so nothing is asked")
        #expect(!run.usesEstimates && !run.allEstimated)
        #expect(run.result == DayOptimise.solve(plans, matrix: matrix), "The cached times are what is solved")
    }

    @Test func onlyTheMissingPairsAreAsked() async {
        let rig = Rig()
        let plans = movable(3)
        for pair in DayOptimise.neededPairs(plans) where pair.from == "p00" {
            rig.store.absorb(request(plans[0], plans.first { $0.id == pair.to }!), TravelETA(seconds: 90, meters: nil))
        }
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(run.calls == 2)
        #expect(rig.fake.calls.map(\.from) == [point(1), point(2)], "Nothing is asked from the origin that was cached")
    }

    @Test func aBatchIsOneCallOfUpToTenDestinations() async {
        let rig = Rig()
        // 12 plans: each origin has 11 destinations, so a first chunk of 10 and a second of 1.
        _ = await rig.runner.run(plans: movable(12), zone: .gmt)
        #expect(rig.fake.calls.count == 12, "Chunk-major: every origin's first chunk is sent before any second one")
        #expect(rig.fake.calls.allSatisfy { $0.to.count == 10 })
        #expect(Set(rig.fake.calls.map(\.from)).count == 12, "One call per origin")
    }

    @Test func atMostTwelveCallsARun() async {
        let rig = Rig()
        let run = await rig.runner.run(plans: movable(15), zone: .gmt) // 15 origins x 2 chunks = 30 chunks
        #expect(rig.fake.calls.count == MatrixPlan.maxCalls && run.calls == 12)
        #expect(rig.controls.quota.count(nowSeconds: TripTime.epoch(rig.date)) == 12, "Each call counts against the quota")
    }

    @Test func fetchedTimesAreUsedAndTheRestIsEstimated() async {
        let rig = Rig()
        let plans = movable(15)
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(run.usesEstimates, "The 18 chunks past the cap are estimates")
        #expect(!run.allEstimated)
        #expect(run.result.order.count == 15 && Set(run.result.order) == Set(plans.map(\.id)))
    }

    @Test func quotaRunningOutMidMatrixEstimatesTheRest() async {
        let rig = Rig(perHour: 2)
        let plans = movable(4) // four chunks
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.fake.calls.count == 2 && run.calls == 2, "Two calls fit the hour; the quota's wait is far past the deadline")
        #expect(run.usesEstimates && !run.allEstimated)
        let again = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(again.calls == 0, "The next run starts with the hour still full")
        #expect(rig.fake.calls.count == 2)
    }

    @Test func aQuotaWaitInsideTheDeadlineIsWaitedForNotSkipped() async {
        let rig = Rig(perHour: 2)
        let now = TripTime.epoch(rig.date)
        // The hour is full, and its two calls age out 3 s and 4 s from now: inside the 15 s the run has.
        rig.controls.quota.record(nowSeconds: now - 3_600 + 3)
        rig.controls.quota.record(nowSeconds: now - 3_600 + 4)
        var sentAt: [Int] = []
        rig.fake.onCall = { [unowned rig] in sentAt.append(TripTime.epoch(rig.date)) }
        let run = await rig.runner.run(plans: movable(4), zone: .gmt)
        #expect(sentAt == [now + 3, now + 4], "Each call waits until the hour has room; the third's wait is past the deadline")
        #expect(run.calls == 2 && run.usesEstimates)
        #expect(rig.controls.quota.count(nowSeconds: now + 4) == 4, "Recorded when sent: the day holds the two before and the two of this run")
    }

    @Test func theQuotaAllowsAHundredAnHourAndFiveHundredADay() {
        let quota = EtaCallQuota(directory: nil)
        let now = start
        for index in 0..<99 { quota.record(nowSeconds: now - 3_000 + index) }
        #expect(quota.waitMs(nowSeconds: now) == 0, "99 in the hour: one more is allowed")
        quota.record(nowSeconds: now - 2_000)
        #expect(quota.waitMs(nowSeconds: now) == (now - 3_000 + 3_600 - now) * 1_000, "The 100th makes the oldest's hour the wait: 600 s")
        // The day: 500 spread over the last day, none in the last hour.
        let day = EtaCallQuota(directory: nil)
        for index in 0..<499 { day.record(nowSeconds: now - 80_000 + index * 10) }
        #expect(day.waitMs(nowSeconds: now) == 0, "499 in the day: one more is allowed")
        day.record(nowSeconds: now - 7_200)
        #expect(day.waitMs(nowSeconds: now) == (now - 80_000 + 86_400 - now) * 1_000, "500 in the day: wait until the oldest is a day old")
        #expect(day.waitMs(nowSeconds: now + 86_400) == 0, "A day later every call has aged out")
    }

    @Test func theQuotaIsKeptAcrossLaunches() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("eta-quota-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let first = EtaCallQuota(directory: directory, perHour: 2)
        first.record(nowSeconds: start - 10)
        first.record(nowSeconds: start - 5)
        first.save()
        let second = EtaCallQuota(directory: directory, perHour: 2)
        #expect(second.waitMs(nowSeconds: start) == (start - 10 + 3_600 - start) * 1_000)
        second.clear()
        #expect(EtaCallQuota(directory: directory, perHour: 2).waitMs(nowSeconds: start) == 0)
    }

    @Test func a429StopsAndEstimatesTheRest() async {
        let rig = Rig()
        rig.fake.script = [.etas([TravelETA(seconds: 300, meters: nil), TravelETA(seconds: 300, meters: nil)]), .retryAfter(120)]
        let plans = movable(3)
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.fake.calls.count == 2, "The 429 ended the run: the third chunk was never sent")
        #expect(run.usesEstimates)
        let paused = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(paused.calls == 0, "Every eta call waits while the pause holds")
        rig.advance(ms: 121_000)
        let after = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(after.calls > 0, "…and resumes when it ends")
    }

    @Test func a422SkipsOnlyThatBatch() async {
        let rig = Rig()
        rig.fake.script = [.invalid]
        let plans = movable(4)
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.fake.calls.count == 4, "The refused chunk is skipped and the other three are sent")
        #expect(run.usesEstimates && !run.allEstimated)
        #expect(rig.store.value(for: request(plans[1], plans[0]))?.seconds == 600, "Later chunks were cached")
        #expect(rig.store.value(for: request(plans[0], plans[1])) == nil, "The refused chunk was not")
    }

    @Test func unconfiguredUsesEstimatesOnly() async {
        let rig = Rig()
        rig.fake.script = [.unavailable(21_600, unconfigured: true)]
        let plans = movable(4)
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.fake.calls.count == 1 && run.allEstimated && run.usesEstimates)
        #expect(rig.controls.unconfigured)
        let again = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(again.calls == 0 && again.allEstimated, "The gate stays closed for what the server said")
        rig.advance(ms: 21_601_000)
        #expect(await rig.runner.run(plans: plans, zone: .gmt).calls > 0)
    }

    @Test func signedOutUsesEstimatesOnly() async {
        let rig = Rig()
        rig.signedIn = false
        let run = await rig.runner.run(plans: movable(4), zone: .gmt)
        #expect(rig.fake.calls.isEmpty && run.calls == 0)
        #expect(run.allEstimated && run.usesEstimates)
        #expect(rig.controls.quota.count(nowSeconds: TripTime.epoch(rig.date)) == 0)
    }

    @Test func noRouteIsEstimated() async {
        let rig = Rig()
        rig.fake.script = [.etas([nil, nil]), .etas([nil, nil]), .etas([nil, nil])]
        let plans = movable(3)
        let run = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(run.calls == 3 && run.allEstimated && run.usesEstimates, "Apple has no route, so every time is the straight-line one")
        #expect(rig.store.value(for: request(plans[0], plans[1])) == nil, "No route is cached as such")
        let estimate = TravelEstimate.seconds(from: plans[0].point!, to: plans[1].point!, mode: .walk)
        var matrix: [OptimisePair: Int] = [:]
        for pair in DayOptimise.neededPairs(plans) {
            let from = plans.first { $0.id == pair.from }!, to = plans.first { $0.id == pair.to }!
            matrix[pair] = TravelEstimate.seconds(from: from.point!, to: to.point!, mode: from.mode)
        }
        #expect(matrix[OptimisePair(from: "p00", to: "p01")] == estimate)
        #expect(run.result == DayOptimise.solve(plans, matrix: matrix))
    }

    @Test func offlineStopsTheRun() async {
        let rig = Rig()
        rig.fake.script = [.offline]
        let run = await rig.runner.run(plans: movable(4), zone: .gmt)
        #expect(rig.fake.calls.count == 1 && run.allEstimated)
        #expect(rig.controls.isOpen(nowMs: rig.ms), "Offline closes no gate: the next run tries again")
    }

    @Test func aReplyOfTheWrongLengthIsAFailure() async {
        let rig = Rig()
        rig.fake.script = [.etas([TravelETA(seconds: 5, meters: nil)])] // two were asked
        let run = await rig.runner.run(plans: movable(3), zone: .gmt)
        #expect(rig.fake.calls.count == 1 && run.allEstimated)
    }

    @Test func deadlineStopsFetching() async {
        let rig = Rig(callMs: 6_000)
        let run = await rig.runner.run(plans: movable(6), zone: .gmt) // six chunks, each call takes 6 s
        #expect(rig.fake.calls.count == 3, "Calls start at 0, 6 and 12 s; at 18 s the 15 s are gone")
        #expect(run.usesEstimates && !run.allEstimated)
    }

    @Test func theBudgetStopsARunThatWouldWaitPastTheDeadline() async {
        let rig = Rig()
        // 15 calls a minute: the 16th would wait about a minute, far past the 15 s deadline.
        rig.controls.budget = TravelBudget(limit: 1)
        let run = await rig.runner.run(plans: movable(4), zone: .gmt)
        #expect(rig.fake.calls.count == 1, "The second call would wait 60 s: estimated instead")
        #expect(run.usesEstimates)
        #expect(EtaCallControls.perMinute == 15)
    }

    @Test func theBudgetIsWaitedForWhenTheDeadlineAllowsIt() async {
        let rig = Rig()
        rig.controls.budget = TravelBudget(limit: 1)
        _ = await rig.runner.run(plans: movable(2), zone: .gmt)
        rig.advance(ms: 50_000) // the minute's call is 10 s from free
        let before = rig.ms
        let run = await rig.runner.run(plans: movable(3), zone: .gmt)
        #expect(run.calls == 1, "One call after waiting for the budget; the next would wait a minute")
        #expect(rig.ms - before == 10_000, "It slept the 10 s")
    }

    @Test func fetchedTimesReachTheGapRows() async {
        let rig = Rig()
        rig.fake.script = [.etas([TravelETA(seconds: 421, meters: 500), nil])]
        let plans = movable(3)
        let before = rig.store.revision
        _ = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.store.value(for: request(plans[0], plans[1])) == TravelValue(seconds: 421, isStale: false), "A gap row asks the same key")
        #expect(rig.store.value(for: request(plans[0], plans[2])) == nil, "No route")
        #expect(rig.store.revision > before, "Views that read the store redraw")
    }

    @Test func theRunnerSendsTheOriginsModeAndDeparture() async {
        let rig = Rig()
        let plans = movable(2, mode: .drive, end: start + 7_200)
        _ = await rig.runner.run(plans: plans, zone: .gmt)
        #expect(rig.fake.calls.map(\.mode) == [.drive, .drive])
        #expect(rig.fake.calls.map(\.departure) == [start + 7_200, start + 7_200])
    }

    // MARK: Wire

    @Test func etaRepliesParseLikeAndroid() {
        func parse(_ status: Int, _ json: String, expected: Int = 2) -> MatrixReply {
            PlacesETAReply.parse(status: status, data: Data(json.utf8), expected: expected)
        }
        #expect(parse(200, #"{"etas":[{"seconds":840,"meters":1100},null]}"#) == .etas([TravelETA(seconds: 840, meters: 1_100), nil]))
        #expect(parse(200, #"{"etas":[{"seconds":60},{"seconds":0,"meters":-4}]}"#) == .etas([TravelETA(seconds: 60, meters: nil),
                                                                                              TravelETA(seconds: 0, meters: nil)]))
        // An entry that is neither null nor a usable time fails the reply, as Android's `PlacesReply.etas` does (it is not
        // "no route", which would be cached and hide that gap's time).
        #expect(parse(200, #"{"etas":[{"seconds":-1},null]}"#) == .failed, "Not a travel time")
        #expect(parse(200, #"{"etas":[null,{"seconds":1e9}]}"#) == .failed)
        #expect(parse(200, #"{"etas":[{"seconds":true},null]}"#) == .failed)
        #expect(parse(200, #"{"etas":[{"meters":5},null]}"#) == .failed)
        #expect(parse(200, #"{"etas":["840",null]}"#) == .failed)
        #expect(parse(200, #"{"etas":[{"seconds":999999999},{"seconds":12.9,"meters":true}]}"#)
                == .etas([TravelETA(seconds: 999_999_999, meters: nil), TravelETA(seconds: 12, meters: nil)]))
        #expect(parse(200, #"{"etas":[null]}"#) == .failed, "One entry for two destinations")
        #expect(parse(200, #"{"etas":[null,null,null]}"#) == .failed)
        #expect(parse(200, #"{"results":[]}"#) == .failed)
        #expect(parse(200, "not json") == .failed)
        #expect(parse(500, #"{"etas":[null,null]}"#) == .failed)
        #expect(parse(404, "") == .failed)
        #expect(parse(422, #"{"code":"invalid"}"#) == .invalid)
        // 503: 60 s…6 h, 6 h when missing; `maps_unconfigured` is flagged.
        #expect(parse(503, #"{"code":"maps_unavailable","retryAfter":300}"#) == .unavailable(300, unconfigured: false))
        #expect(parse(503, #"{"code":"maps_unconfigured","retryAfter":10}"#) == .unavailable(60, unconfigured: true))
        #expect(parse(503, #"{"retryAfter":99999}"#) == .unavailable(21_600, unconfigured: false))
        #expect(parse(503, "") == .unavailable(21_600, unconfigured: false))
        // 429: 60 s…24 h, 60 s when missing.
        #expect(parse(429, #"{"code":"rate_limited","retryAfter":120}"#) == .retryAfter(120))
        #expect(parse(429, #"{"retryAfter":5}"#) == .retryAfter(60))
        #expect(parse(429, #"{"retryAfter":999999}"#) == .retryAfter(86_400))
        #expect(parse(429, "") == .retryAfter(60))
    }

    @Test func theEtaBodyIsAndroidsEtaBody() throws {
        let body = PlacesETAReply.body(from: TravelPoint(lat: 51.5, lng: -0.1), to: [TravelPoint(lat: 51.6, lng: -0.2)], mode: .walk,
                                       departure: start + 3_600, now: start)
        // As sent: serialised, then read back (so the doubles are what the server reads).
        let sent = try #require(JSONSerialization.jsonObject(with: JSONSerialization.data(withJSONObject: body)) as? [String: Any])
        #expect(Set(sent.keys) == ["op", "from", "to", "mode"], "No departAt for a walk")
        #expect(sent["op"] as? String == "eta" && sent["mode"] as? String == "walk")
        #expect(sent["from"] as? [String: Double] == ["lat": 51.5, "lng": -0.1])
        #expect(sent["to"] as? [[String: Double]] == [["lat": 51.6, "lng": -0.2]])
    }

    @Test func departAtIsSentOnlyForAFutureDriveOrTransit() {
        let now = start
        let day = 86_400
        #expect(PlacesETAReply.departAt(now + 3_600, mode: .walk, now: now) == nil, "A walk takes as long at any hour")
        #expect(PlacesETAReply.departAt(nil, mode: .drive, now: now) == nil)
        #expect(PlacesETAReply.departAt(now - 1, mode: .drive, now: now) == nil, "In the past")
        #expect(PlacesETAReply.departAt(now, mode: .drive, now: now) == nil, "Not after now")
        #expect(PlacesETAReply.departAt(now + 1, mode: .transit, now: now) == "2027-01-15T08:00:01Z")
        #expect(PlacesETAReply.departAt(now + 365 * day, mode: .drive, now: now) == "2028-01-15T08:00:00Z", "365 days ahead still goes")
        #expect(PlacesETAReply.departAt(now + 365 * day + 1, mode: .drive, now: now) == nil)
        let body = PlacesETAReply.body(from: point(0), to: [point(1)], mode: .drive, departure: now + 3_600, now: now)
        #expect(body["departAt"] as? String == "2027-01-15T09:00:00Z")
        #expect(PlacesETAReply.body(from: point(0), to: [point(1)], mode: .drive, departure: now - 5, now: now)["departAt"] == nil)
    }

    // MARK: Words

    @Test func theWordsAreTheDesigns() {
        #expect(OptimiseText.saving(seconds: 60) == "Saves about 1 min of travel")
        #expect(OptimiseText.saving(seconds: 119) == "Saves about 1 min of travel", "Minutes are floored: it never overclaims")
        #expect(OptimiseText.saving(seconds: 3_900) == "Saves about 1 h 5 min of travel")
        #expect(OptimiseText.undoMessage(seconds: 725) == "New order saves about 12 min")
        #expect(OptimiseText.rowLabel(number: 2, name: "Tate Modern", time: nil, moved: true) == "2, Tate Modern, any time, moved")
        #expect(OptimiseText.rowLabel(number: nil, name: "Picnic", time: "10:30", moved: false) == "Picnic, 10:30")
    }
}

// MARK: - Apply and undo

private let london = TimeZone(identifier: "Europe/London")!
private let day = "2026-06-02"

/// A stop with a timed hotel breakfast then three untimed plans with places, in a bad order (the seeded optimise day).
@MainActor
private struct DayFixture {
    let context: ModelContext
    let container: ModelContainer
    let root: ClearList
    let stop: ClearList
    let hotel: ListItem, tate: ListItem, museum: ListItem, paul: ListItem

    init() throws {
        container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
        root = ClearList(name: "Spring tour", emoji: "🧭", listType: .general, accentColorHex: "#2DD4BF")
        root.layout = TripLayout.itinerary
        root.eventDate = TripTime.noon(day: day, zone: london)
        root.eventEndDate = TripTime.noon(day: "2026-06-03", zone: london)
        context.insert(root)
        let city = Place(name: "London", address: "England", latitude: 51.5074, longitude: -0.1278, appleMapsID: nil, timeZoneID: "Europe/London")
        stop = TripTreeEdits.addStop(named: "London", place: city, firstDay: day, lastDay: "2026-06-03", under: root, lists: [root], in: context)!
        let context = self.context, stop = self.stop
        func item(_ name: String, minute: Int?, order: Int, _ lat: Double, _ lng: Double) -> ListItem {
            let item = ListItem(name: name, emoji: "", category: .other, sortOrder: order)
            item.dayDate = day
            if let minute { item.startAt = TripTime.instant(day: day, minute: minute, zone: london); item.durationMinutes = 60 }
            item.place = Place(name: name, address: "London", latitude: lat, longitude: lng, appleMapsID: nil, timeZoneID: "Europe/London")
            context.insert(item)
            stop.items.append(item)
            return item
        }
        hotel = item("Hotel breakfast", minute: 480, order: 0, 51.5117, -0.124)
        tate = item("Tate Modern", minute: nil, order: 1, 51.5076, -0.0994)
        museum = item("Natural History Museum", minute: nil, order: 2, 51.4967, -0.1764)
        paul = item("St Paul's Cathedral", minute: nil, order: 3, 51.5138, -0.0984)
    }

    var plans: [OptimisePlan] { DayOptimiseEdits.plans(of: stop, on: day) }
    var names: [String] { TripPlanEdits.plans(of: stop, on: day).map(\.name) }
    func id(_ item: ListItem) -> String { item.id.uuidString.lowercased() }

    /// The run the straight-line estimates give (what a signed-out person sees).
    func run() -> OptimiseRun {
        let plans = plans
        var matrix: [OptimisePair: Int] = [:]
        for pair in DayOptimise.neededPairs(plans) {
            let from = plans.first { $0.id == pair.from }!, to = plans.first { $0.id == pair.to }!
            matrix[pair] = TravelEstimate.seconds(from: from.point!, to: to.point!, mode: from.mode)
        }
        return OptimiseRun(plans: plans, result: DayOptimise.solve(plans, matrix: matrix), usesEstimates: true, allEstimated: true, calls: 0)
    }
}

@MainActor
@Suite struct DayOptimiseEditsTests {
    @Test func theSeededDayReadsAsOneFixedPlanAndThreeMovableOnes() throws {
        let fixture = try DayFixture()
        #expect(fixture.names == ["Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral"])
        #expect(DayOptimise.isEligible(fixture.plans))
        #expect(fixture.plans.map(DayOptimise.isMovable) == [false, true, true, true])
        let run = fixture.run()
        #expect(DayOptimise.isWorthApplying(run.result), "Saves \(run.result.saved) s")
        #expect(run.result.order.first == fixture.id(fixture.hotel), "The timed plan holds its place")
    }

    @Test func applyWritesOnlyChangedSortOrders() throws {
        let fixture = try DayFixture()
        let run = fixture.run()
        let order = run.result.order
        let expectedChanged = order.enumerated().filter { index, id in
            [fixture.hotel, fixture.tate, fixture.museum, fixture.paul].first { fixture.id($0) == id }!.sortOrder != index
        }.map(\.element).sorted()
        #expect(!expectedChanged.isEmpty)
        guard case .applied(let undo, let written) = DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: fixture.context) else {
            Issue.record("Not applied")
            return
        }
        #expect(written == expectedChanged, "Only plans whose sort order changed are written")
        #expect(!written.contains(fixture.id(fixture.hotel)), "The fixed plan is never written")
        #expect(undo.saved == run.result.saved && undo.day == day && undo.stopID == fixture.stop.id)
        #expect(Set(undo.sortOrders.keys) == Set(order), "Undo keeps the old sort order of every plan on the day")
        #expect(TripPlanEdits.plans(of: fixture.stop, on: day).map { fixture.id($0) } == order, "The day reads in the new order")
        #expect(fixture.hotel.startAt != nil && fixture.tate.startAt == nil, "Times are not touched")
        #expect(undo.message == "New order saves about \(TripText.duration(minutes: run.result.saved / 60))")
    }

    @Test func applyingTheOrderTheDayAlreadyHasWritesNothing() throws {
        let fixture = try DayFixture()
        var run = fixture.run()
        run.result.order = TripPlanEdits.plans(of: fixture.stop, on: day).map { fixture.id($0) }
        guard case .applied(_, let written) = DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: nil) else {
            Issue.record("Not applied")
            return
        }
        #expect(written.isEmpty)
    }

    @Test func undoRestoresTheOrder() throws {
        let fixture = try DayFixture()
        let before = fixture.names
        let sortOrders = [fixture.hotel, fixture.tate, fixture.museum, fixture.paul].map(\.sortOrder)
        let run = fixture.run()
        guard case .applied(let undo, let written) = DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: fixture.context) else {
            Issue.record("Not applied")
            return
        }
        #expect(fixture.names != before)
        let restored = DayOptimiseEdits.undo(undo, stop: fixture.stop, context: fixture.context)
        #expect(restored == written, "Undo writes back exactly what Apply wrote")
        #expect(fixture.names == before)
        #expect([fixture.hotel, fixture.tate, fixture.museum, fixture.paul].map(\.sortOrder) == sortOrders)
    }

    @Test func undoLeavesAPlanThatLeftTheDay() throws {
        let fixture = try DayFixture()
        let run = fixture.run()
        guard case .applied(let undo, let written) = DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: fixture.context) else {
            Issue.record("Not applied")
            return
        }
        let moved = try #require([fixture.tate, fixture.museum, fixture.paul].first { written.contains(fixture.id($0)) })
        moved.dayDate = "2026-06-03"
        moved.sortOrder = 99
        let restored = DayOptimiseEdits.undo(undo, stop: fixture.stop, context: fixture.context)
        #expect(!restored.contains(fixture.id(moved)) && moved.sortOrder == 99, "A plan that is no longer on the day is not touched")
    }

    @Test func undoOnAnotherStopDoesNothing() throws {
        let fixture = try DayFixture()
        let run = fixture.run()
        guard case .applied(var undo, _) = DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: nil) else {
            Issue.record("Not applied")
            return
        }
        undo.stopID = UUID()
        #expect(DayOptimiseEdits.undo(undo, stop: fixture.stop, context: nil).isEmpty)
    }

    @Test func applyRefusesWhenTheDayChanged() throws {
        // A plan arrived: the movable set differs.
        var fixture = try DayFixture()
        var run = fixture.run()
        let arrival = ListItem(name: "Borough Market", emoji: "", category: .other, sortOrder: 4)
        arrival.dayDate = day
        arrival.place = Place(name: "Borough", address: "London", latitude: 51.505, longitude: -0.091, appleMapsID: nil, timeZoneID: "Europe/London")
        fixture.context.insert(arrival)
        fixture.stop.items.append(arrival)
        var before = [fixture.hotel, fixture.tate, fixture.museum, fixture.paul].map(\.sortOrder)
        #expect(DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: fixture.context) == .dayChanged)
        #expect([fixture.hotel, fixture.tate, fixture.museum, fixture.paul].map(\.sortOrder) == before, "Nothing was written")

        // A movable plan was done meanwhile: it is fixed now.
        fixture = try DayFixture()
        run = fixture.run()
        fixture.tate.isChecked = true
        before = [fixture.hotel, fixture.tate, fixture.museum, fixture.paul].map(\.sortOrder)
        #expect(DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: fixture.context) == .dayChanged)
        #expect([fixture.hotel, fixture.tate, fixture.museum, fixture.paul].map(\.sortOrder) == before)

        // Two timed plans swapped places: a fixed plan's index differs.
        fixture = try DayFixture()
        let lunch = ListItem(name: "Lunch", emoji: "", category: .other, sortOrder: 4)
        lunch.dayDate = day
        lunch.startAt = TripTime.instant(day: day, minute: 720, zone: london)
        lunch.durationMinutes = 60
        lunch.place = Place(name: "Lunch", address: "London", latitude: 51.51, longitude: -0.12, appleMapsID: nil, timeZoneID: "Europe/London")
        fixture.context.insert(lunch)
        fixture.stop.items.append(lunch)
        run = fixture.run()
        lunch.startAt = TripTime.instant(day: day, minute: 420, zone: london) // before the hotel breakfast now
        #expect(DayOptimiseEdits.apply(run, day: day, stop: fixture.stop, context: fixture.context) == .dayChanged)
    }

    @Test func theDayIsOnlyEligibleWithTwoToTwentyMovablePlans() throws {
        let fixture = try DayFixture()
        #expect(DayOptimise.isEligible(fixture.plans))
        fixture.tate.isChecked = true
        fixture.museum.setCrossedOut(true, by: nil)
        #expect(!DayOptimise.isEligible(fixture.plans), "One movable plan left")
    }
}
