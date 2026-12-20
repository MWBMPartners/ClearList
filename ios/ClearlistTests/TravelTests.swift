//
//  TravelTests.swift
//  ClearlistTests
//
//  Travel time between plans (holiday plan M6): the pure rules on the shared vectors in TravelVectors.json (which
//  Android's TravelLogicTest reads too), and the cache, queue and store with a stubbed ETA provider.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private enum TravelVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: TravelVectorsBundleToken.self).url(forResource: "TravelVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("TravelVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("TravelVectors.json: \(error)")
        }
    }()

    static func rows(_ key: String) -> [[String: Any]] { root[key] as! [[String: Any]] }
    static func point(_ value: Any) -> TravelPoint {
        let pair = value as! [Double]
        return TravelPoint(lat: pair[0], lng: pair[1])
    }
}

private final class TravelVectorsBundleToken {}

@MainActor
@Suite struct TravelLogicTests {
    @Test func gapsFollowTheVectors() {
        for row in TravelVectors.rows("gaps") {
            let plans = (row["plans"] as! [[String: Any]]).map {
                TravelPlan(id: $0["id"] as! String, point: ($0["place"] as! Bool) ? TravelPoint(lat: 1, lng: 2) : nil,
                           start: $0["start"] as? Int, end: $0["end"] as? Int, crossedOut: $0["crossedOut"] as! Bool,
                           endsElsewhere: $0["endsElsewhere"] as? Bool ?? false)
            }
            let expected = (row["expect"] as! [[String]]).map { TravelPair(from: $0[0], to: $0[1]) }
            #expect(TravelGaps.pairs(plans) == expected, "\(row["name"] as? String ?? "")")
        }
    }

    /// M9b §1.9: the "none" gap value, on the vector rows that carry `endsElsewhere`.
    @Test func noneEndsTheGapAfterAPlan() {
        let rows = TravelVectors.rows("gaps").filter { ($0["plans"] as! [[String: Any]]).contains { $0["endsElsewhere"] != nil } }
        #expect(rows.count >= 3, "The vectors carry the none cases")
        let a = TravelPlan(id: "a", point: TravelPoint(lat: 1, lng: 2), endsElsewhere: true)
        let b = TravelPlan(id: "b", point: TravelPoint(lat: 3, lng: 4))
        let c = TravelPlan(id: "c", point: TravelPoint(lat: 5, lng: 6))
        #expect(TravelGaps.pairs([a, b, c]) == [TravelPair(from: "b", to: "c")])
        #expect(TravelGaps.pairs([b, a, c]) == [TravelPair(from: "b", to: "a")], "The gap before it stays")
    }

    @Test func minutesRoundUpAndFreeTimeRoundsDown() {
        for row in TravelVectors.root["minutes"] as! [[Int]] { #expect(TravelMath.minutes(seconds: row[0]) == row[1], "\(row[0]) s") }
        for row in TravelVectors.root["free"] as! [[Int]] { #expect(TravelMath.freeMinutes(end: row[0], nextStart: row[1]) == row[2], "\(row)") }
    }

    @Test func lateAndLeaveByFollowTheVectors() {
        for row in TravelVectors.rows("verdict") {
            let verdict = TravelMath.verdict(travelMinutes: row["travelMinutes"] as! Int, end: row["end"] as? Int,
                                             nextStart: row["nextStart"] as? Int, showsLeaveBy: row["showsLeaveBy"] as! Bool,
                                             now: row["now"] as! Int)
            let expect = row["expect"] as! [String: Any]
            let expected: TravelMath.Verdict
            switch expect["kind"] as! String {
            case "late": expected = .late(minutes: expect["value"] as! Int)
            case "leaveBy": expected = .leaveBy(epoch: expect["value"] as! Int)
            default: expected = .none
            }
            #expect(verdict == expected, "\(row["name"] as? String ?? "")")
        }
    }

    @Test func leaveByShowsOnlyDuringTheTrip() {
        for row in TravelVectors.rows("showsLeaveBy") {
            #expect(TravelMath.showsLeaveBy(day: row["day"] as! String, today: row["today"] as! String,
                                            tripFirst: row["first"] as? String, tripLast: row["last"] as? String) == (row["expect"] as! Bool), "\(row)")
        }
    }

    @Test func cacheKeysFollowTheVectors() {
        for row in TravelVectors.root["coordinate"] as! [[Any]] { #expect(TravelKey.coordinate(row[0] as! Double) == row[1] as! String, "\(row[0])") }
        for row in TravelVectors.rows("hourOfWeek") {
            #expect(TravelKey.hourOfWeek(epoch: row["epoch"] as! Int, zone: TimeZone(identifier: row["zone"] as! String)!) == row["expect"] as! Int,
                    "\(row["name"] as? String ?? "")")
        }
        for row in TravelVectors.rows("key") {
            let key = TravelKey.key(from: TravelVectors.point(row["from"]!), to: TravelVectors.point(row["to"]!),
                                    mode: TravelMode(rawValue: row["mode"] as! String)!, departure: row["departure"] as? Int,
                                    zone: TimeZone(identifier: row["zone"] as! String)!)
            #expect(key == row["expect"] as! String)
        }
    }

    @Test func batchesGroupByOriginModeAndHourUpToTen() {
        for row in TravelVectors.rows("batches") {
            let requests = (row["requests"] as! [[String: Any]]).map {
                TravelRequest(key: $0["id"] as! String, from: TravelVectors.point($0["from"]!), to: TravelPoint(lat: 0, lng: 0),
                              mode: TravelMode(rawValue: $0["mode"] as! String)!, departure: $0["departure"] as? Int)
            }
            #expect(TravelBatcher.batches(requests).map { $0.map(\.key) } == row["expect"] as! [[String]], "\(row["name"] as? String ?? "")")
        }
    }

    @Test func theQueueDebouncesAndReplaces() {
        for row in TravelVectors.rows("queue") {
            var queue = TravelQueue()
            func request(_ key: String) -> TravelRequest {
                TravelRequest(key: key, from: TravelPoint(lat: 0, lng: 0), to: TravelPoint(lat: 1, lng: 1), mode: .walk, departure: nil)
            }
            for step in row["steps"] as! [[String: Any]] {
                switch step["op"] as! String {
                case "add": queue.add(slot: step["slot"] as! String, request(step["key"] as! String), now: step["at"] as! Int)
                case "take": #expect(queue.take(now: step["at"] as! Int).map(\.slot) == step["expect"] as! [String], "\(step)")
                default: #expect(queue.nextReadyAt == step["expect"] as? Int, "\(step)")
                }
            }
        }
    }

    @Test func aQueuedRequestCanBeTakenBackAndADeferralNeverOverwrites() {
        func request(_ key: String) -> TravelRequest {
            TravelRequest(key: key, from: TravelPoint(lat: 0, lng: 0), to: TravelPoint(lat: 1, lng: 1), mode: .walk, departure: nil)
        }
        var queue = TravelQueue()
        queue.add(slot: "s", request("k1"), now: 0)
        queue.remove(slot: "s", request: request("other"))
        #expect(!queue.isEmpty, "Only the request the slot holds can be taken back")
        queue.remove(slot: "s", request: request("k1"))
        #expect(queue.isEmpty)
        queue.add(slot: "s", request("new"), now: 0)
        queue.defer_(slot: "s", request("old"), until: 50_000)
        #expect(queue.nextReadyAt == 1_000, "A deferred old request does not replace a newer one")
        #expect(queue.take(now: 1_000).map(\.request.key) == ["new"])
        queue.defer_(slot: "s", request("old"), until: 50_000)
        #expect(queue.nextReadyAt == 50_000, "An empty slot takes the deferral")
    }

    @Test func theBudgetAllowsALimitPerMinute() {
        let spec = TravelVectors.root["budget"] as! [String: Any]
        var budget = TravelBudget(limit: spec["limit"] as! Int)
        for step in spec["steps"] as! [[String: Any]] {
            let at = step["at"] as! Int
            if step["op"] as! String == "spend" {
                #expect(budget.spend(now: at) == step["expect"] as! Bool, "\(step)")
            } else {
                #expect(budget.wait(now: at) == step["expect"] as! Int, "\(step)")
            }
        }
    }

    @Test func backoffDoublesUpToFifteenMinutes() {
        for row in TravelVectors.root["backoff"] as! [[Int]] { #expect(TravelBackoff.delayMs(failures: row[0]) == row[1], "\(row[0])") }
    }

    @Test func directionsLinks() {
        for row in TravelVectors.rows("directions") {
            let from = TravelVectors.point(row["from"]!), to = TravelVectors.point(row["to"]!)
            let mode = TravelMode(rawValue: row["mode"] as! String)!
            #expect(TravelDirections.appleMaps(from: from, to: to, mode: mode)?.absoluteString == row["apple"] as? String)
            #expect(TravelDirections.googleMaps(from: from, to: to, mode: mode)?.absoluteString == row["google"] as? String)
        }
    }

    @Test func wordsAndModes() {
        #expect(TravelText.time(minutes: 14) == "14 min")
        #expect(TravelText.time(minutes: 65) == "1 h 5 min")
        #expect(TravelText.late(minutes: 8) == "8 min late")
        #expect(TravelText.leaveBy("10:42") == "Leave by 10:42")
        #expect(TravelText.spoken(minutes: 14, locale: Locale(identifier: "en_GB")) == "14 minutes")
        #expect(TravelMode.effective("transit", fallback: .walk) == .transit)
        #expect(TravelMode.effective("hover", fallback: .drive) == .drive)
        #expect(TravelMode.effective(nil, fallback: .walk) == .walk)
        #expect(TravelText.symbol(.walk) == "figure.walk" && TravelText.symbol(.transit) == "tram.fill" && TravelText.symbol(.drive) == "car.fill")
    }
}

// MARK: - Store with a stub provider

/// Answers from a script; counts calls. Used on the main actor only.
private final class StubETA: TravelETAProviding, @unchecked Sendable {
    var script: [Result<TravelETA?, TravelETAError>] = []
    var calls: [TravelRequest] = []
    /// Runs inside each call, after it is counted.
    var onCall: (@MainActor () -> Void)?

    func eta(for request: TravelRequest) async throws -> TravelETA? {
        calls.append(request)
        if let onCall { await MainActor.run { onCall() } }
        let result = script.isEmpty ? .success(TravelETA(seconds: 840, meters: 1_100)) : script.removeFirst()
        return try result.get()
    }
}

/// A clock that only the store's sleeps move.
@MainActor private final class FakeClock {
    var date = Date(timeIntervalSince1970: 1_800_000_000)
    /// The monotonic clock the queue, budget and back-off run on.
    var ms = 0
    func advance(ms: Int) { date.addTimeInterval(TimeInterval(ms) / 1000); self.ms += ms }
}

@MainActor
@Suite struct TravelStoreTests {
    private func request(_ n: Int = 0, mode: TravelMode = .walk, departure: Int? = 1_800_003_600) -> TravelRequest {
        let from = TravelPoint(lat: 51.5, lng: -0.1), to = TravelPoint(lat: 51.5 + Double(n) / 100, lng: -0.05)
        return TravelRequest(key: TravelKey.key(from: from, to: to, mode: mode, departure: departure, zone: .gmt),
                             from: from, to: to, mode: mode, departure: departure)
    }

    private func store(_ provider: StubETA, _ clock: FakeClock, cache: TravelCache? = nil,
                       budget: TravelBudget = TravelBudget(), onSleep: (@MainActor (Int) -> Void)? = nil) -> TravelETAStore {
        TravelETAStore(provider: provider, cache: cache ?? TravelCache(directory: nil), budget: budget, now: { clock.date }, ticks: { clock.ms },
                       sleep: { clock.advance(ms: $0); onSleep?($0) })
    }

    @Test func aRequestWaitsASecondThenFetchesOnceAndIsCached() async {
        let stub = StubETA(), clock = FakeClock()
        let store = store(stub, clock)
        let r = request()
        store.want(slot: "s", r)
        store.want(slot: "s", r) // a redraw asks again: still one fetch
        #expect(store.value(for: r) == nil)
        await store.settle()
        #expect(stub.calls.count == 1)
        #expect(store.value(for: r) == TravelValue(seconds: 840, isStale: false))
        store.want(slot: "s", r)
        await store.settle()
        #expect(stub.calls.count == 1, "A fresh answer is not asked for again")
    }

    @Test func changingTheRequestInTheSlotReplacesIt() async {
        let stub = StubETA(), clock = FakeClock()
        let store = store(stub, clock)
        store.want(slot: "s", request(1))
        store.want(slot: "s", request(2, mode: .drive))
        await store.settle()
        #expect(stub.calls.map(\.mode) == [.drive], "Only the latest request for a gap is fetched")
    }

    @Test func aRequestTakenBackBeforeItsDwellIsNeverFetched() async {
        let stub = StubETA(), clock = FakeClock()
        let store = store(stub, clock)
        let a = request(1), b = request(2)
        store.want(slot: "s", a)
        store.want(slot: "t", b)
        store.unwant(slot: "s", a) // its row scrolled off
        store.unwant(slot: "t", request(3)) // some other request: slot t keeps b
        await store.settle()
        #expect(stub.calls.map(\.key) == [b.key])
        // A slot that has since asked for something else is not emptied by the old row's goodbye.
        store.want(slot: "u", a)
        store.want(slot: "u", request(4, mode: .drive))
        store.unwant(slot: "u", a)
        await store.settle()
        #expect(stub.calls.map(\.mode) == [.walk, .drive])
    }

    @Test func aNewerWantDuringAThrottledWaitIsNotReplacedByTheOlderRequest() async {
        let stub = StubETA(), clock = FakeClock()
        stub.script = [.failure(.throttled)]
        let old = request(1), newer = request(2, mode: .drive)
        let store = store(stub, clock)
        // While the first call is in flight (and about to be throttled) the row asks for something newer.
        stub.onCall = { [unowned stub] in
            if stub.calls.count == 1 { store.want(slot: "s", newer) }
        }
        store.want(slot: "s", old)
        await store.settle()
        #expect(stub.calls.map(\.key) == [old.key, newer.key], "The old request is not put back over the newer one")
        #expect(store.value(for: newer)?.seconds == 840)
        #expect(store.value(for: old) == nil)
    }

    @Test func aServerBackoffOverridesTheDoublingAndEarlierHoursAreShownGreyed() async {
        let stub = StubETA(), clock = FakeClock()
        stub.script = [.failure(.throttledFor(seconds: 7))]
        let store = store(stub, clock)
        let r = request(0, mode: .drive)
        let started = clock.date
        store.want(slot: "s", r)
        await store.settle()
        let waited = clock.date.timeIntervalSince(started)
        #expect(waited >= 8 && waited < 30, "1 s debounce plus the 7 s the service asked for, not 30 s")
        // The same trip an hour later has no entry of its own yet: the old answer shows, greyed.
        let later = request(0, mode: .drive, departure: 1_800_003_600 + 3_600)
        #expect(later.key != r.key)
        #expect(store.value(for: later) == TravelValue(seconds: 840, isStale: true))
        #expect(store.value(for: request(5, mode: .drive, departure: 1_800_007_200)) == nil, "Other places have nothing to fall back on")
    }

    @Test func walkingIsOneKeyAllWeek() {
        #expect(request(0, mode: .walk, departure: 1_800_003_600).key == request(0, mode: .walk, departure: 1_800_090_000).key)
        #expect(request(0, mode: .drive, departure: 1_800_003_600).key != request(0, mode: .drive, departure: 1_800_090_000).key)
    }

    @Test func theCacheFileIsProtectedAndCanBeWiped() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("travel-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let clock = FakeClock()
        let store = store(StubETA(), clock, cache: TravelCache(directory: directory))
        let r = request()
        store.want(slot: "s", r)
        await store.settle()
        TravelCache.flushAll() // the write waits a second for the rest of a burst; backgrounding writes it at once
        let file = directory.appendingPathComponent("travel-eta-v1.json")
        #expect(FileManager.default.fileExists(atPath: file.path))
        #if !targetEnvironment(simulator)
        let protection = try FileManager.default.attributesOfItem(atPath: file.path)[.protectionKey] as? FileProtectionType
        #expect(protection == .completeUntilFirstUserAuthentication)
        #endif
        store.clearCache()
        #expect(!FileManager.default.fileExists(atPath: file.path))
        #expect(store.value(for: r) == nil)
    }

    @Test func manyRequestsAreFetchedOnceEachInBatchOrder() async {
        let stub = StubETA(), clock = FakeClock()
        let store = store(stub, clock)
        for n in 0..<12 { store.want(slot: "s\(n)", request(n)) }
        await store.settle()
        #expect(stub.calls.count == 12)
        #expect(Set(stub.calls.map(\.key)).count == 12)
    }

    @Test func throttlingBacksOffThenRetries() async {
        let stub = StubETA(), clock = FakeClock()
        stub.script = [.failure(.throttled), .failure(.throttled)]
        let store = store(stub, clock)
        let r = request()
        let started = clock.date
        store.want(slot: "s", r)
        await store.settle()
        #expect(stub.calls.count == 3, "Two throttled answers, then the real one")
        #expect(store.value(for: r)?.seconds == 840)
        // 1 s debounce + 30 s + 60 s of back-off.
        #expect(clock.date.timeIntervalSince(started) >= 91)
    }

    @Test func aFailureShowsNothingAndIsNotRetriedForAMinute() async {
        let stub = StubETA(), clock = FakeClock()
        stub.script = [.failure(.failed)]
        let store = store(stub, clock)
        let r = request()
        store.want(slot: "s", r)
        await store.settle()
        #expect(store.value(for: r) == nil)
        store.want(slot: "s", r)
        await store.settle()
        #expect(stub.calls.count == 1, "Not again within a minute")
        clock.advance(ms: 61_000)
        store.want(slot: "s", r)
        await store.settle()
        #expect(stub.calls.count == 2)
        #expect(store.value(for: r)?.seconds == 840)
    }

    @Test func theBudgetSpreadsCallsOverMinutes() async {
        let stub = StubETA(), clock = FakeClock()
        let store = store(stub, clock, budget: TravelBudget(limit: 2))
        let started = clock.date
        for n in 0..<5 { store.want(slot: "s\(n)", request(n)) }
        await store.settle()
        #expect(stub.calls.count == 5)
        #expect(clock.date.timeIntervalSince(started) >= 120, "Two a minute: the fifth waits for the third minute")
    }

    @Test func aStaleAnswerIsGreyedAndRefreshed() async {
        let stub = StubETA(), clock = FakeClock()
        let store = store(stub, clock)
        let r = request()
        store.want(slot: "s", r)
        await store.settle()
        clock.advance(ms: 25 * 3_600_000)
        #expect(store.value(for: r) == TravelValue(seconds: 840, isStale: true), "Older than a day: shown greyed")
        stub.script = [.failure(.failed)]
        store.want(slot: "s", r)
        await store.settle()
        #expect(store.value(for: r) == TravelValue(seconds: 840, isStale: true), "A failed refresh keeps the last value, greyed")
    }

    @Test func noRouteIsRememberedForAnHour() async {
        let stub = StubETA(), clock = FakeClock()
        stub.script = [.success(nil)]
        let store = store(stub, clock)
        let r = request()
        store.want(slot: "s", r)
        await store.settle()
        #expect(store.value(for: r) == nil)
        store.want(slot: "s", r)
        await store.settle()
        #expect(stub.calls.count == 1)
    }

    @Test func theCacheSurvivesOnDisk() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("travel-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let clock = FakeClock()
        let first = store(StubETA(), clock, cache: TravelCache(directory: directory))
        let r = request()
        first.want(slot: "s", r)
        await first.settle()
        TravelCache.flushAll() // as when the app goes to the background
        let stub = StubETA()
        let second = store(stub, clock, cache: TravelCache(directory: directory))
        #expect(second.value(for: r)?.seconds == 840)
        second.want(slot: "s", r)
        await second.settle()
        #expect(stub.calls.isEmpty, "A relaunch uses the cache")
    }
}

// MARK: - Mode persistence

@MainActor
@Suite struct TravelModeTests {
    @Test func theModeIsStoredOnTheEarlierPlanAndFallsBackToTheDefault() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let stop = ClearList(name: "London", emoji: "🧭")
        let a = ListItem(name: "A"), b = ListItem(name: "B")
        a.place = Place(name: "A", latitude: 51.5, longitude: -0.1)
        b.place = Place(name: "B", latitude: 51.6, longitude: -0.2)
        context.insert(stop); context.insert(a); context.insert(b)
        stop.items.append(a); stop.items.append(b)
        #expect(TravelMode.effective(a.travelModeToNext, fallback: .walk) == .walk)
        a.travelModeToNext = TravelMode.transit.rawValue
        try context.save()
        #expect(TravelMode.effective(a.travelModeToNext, fallback: .walk) == .transit)
        #expect(ServerBounds.travelMode(a.travelModeToNext) == "transit", "The stored word passes the wire rule, so it syncs")
        #expect(TripPlanEdits.travelPlan(a).point == TravelPoint(lat: 51.5, lng: -0.1))
        #expect(TravelGaps.pairs([a, b].map(TripPlanEdits.travelPlan)).count == 1)
        b.crossedOutAt = Date()
        #expect(TravelGaps.pairs([a, b].map(TripPlanEdits.travelPlan)).isEmpty)
    }

    /// M9b §1.9: "none" is stored on the earlier plan, syncs as a word, and is not a mode, so no request exists
    /// for it (`TravelGapSlot` builds requests only from a mode and two points).
    @Test func noneModeHasNoRequest() throws {
        let a = ListItem(name: "Flight"), b = ListItem(name: "Hotel")
        a.place = Place(name: "LHR", latitude: 51.47, longitude: -0.45)
        b.place = Place(name: "Hotel", latitude: 51.5, longitude: -0.1)
        a.travelModeToNext = TravelMode.noGap
        #expect(TravelMode.noGap == "none")
        #expect(TravelMode(rawValue: TravelMode.noGap) == nil, "It is not a mode")
        #expect(TravelMode.effective(a.travelModeToNext, fallback: .drive) == .drive)
        #expect(ServerBounds.travelMode(a.travelModeToNext) == "none", "The wire rule lets it through")
        #expect(TripPlanEdits.travelPlan(a).endsElsewhere)
        #expect(!TripPlanEdits.travelPlan(b).endsElsewhere)
        a.travelModeToNext = TravelMode.walk.rawValue
        #expect(!TripPlanEdits.travelPlan(a).endsElsewhere)
        a.travelModeToNext = TravelMode.noGap
        #expect(TravelGaps.pairs([a, b].map(TripPlanEdits.travelPlan)).isEmpty)
    }
}
