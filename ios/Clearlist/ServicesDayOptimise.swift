//
//  ServicesDayOptimise.swift
//  Clearlist
//
//  Optimise Day's side of the app (holiday plan M9a, docs/plans/designs/M9a-now-next-map-optimise.md §4.3, §4.4):
//  the one door to the `places` function's `eta` op (`TravelMatrixProviding`, `PlacesETAReply`), the client's call
//  quota and gate (`EtaCallQuota`, `EtaCallControls`), the runner that builds a day's travel-time matrix and solves
//  it (`DayOptimiseRunner`), and the edits that apply a new order and take it back (`DayOptimiseEdits`). The maths
//  are the pure `DayOptimise`, `TravelEstimate` and `MatrixPlan` in UtilitiesDayOptimise.swift. Android:
//  `TravelEtaStore.fetchMatrix`, `TravelMatrix.kt`, `TripViewModel` optimise.
//
//  Never in the background: the runner runs only while the sheet is open, and stops when its task is cancelled.
//

import Foundation
import SwiftData

// MARK: - The wire: `places` `eta`

/// How one `eta` call ended (Android `EtaOutcome`).
nonisolated enum MatrixReply: Equatable, Sendable {
    /// One entry per destination, in order; nil where Apple gives no route.
    case etas([TravelETA?])
    /// 429: pause every eta call for this long (60 s...24 h).
    case retryAfter(TimeInterval)
    /// 503: close the gate for this long (60 s...6 h); `unconfigured` is `maps_unconfigured`.
    case unavailable(TimeInterval, unconfigured: Bool)
    /// 422: the server refused the request itself.
    case invalid
    /// Anything else: a bad reply, 4xx, 5xx, a reply of the wrong length.
    case failed
    /// No answer at all.
    case offline
}

/// The `places` function's `eta` requests and replies (API_CONTRACT §3.15; Android `PlacesReply.etaBody`, `.etas`).
nonisolated enum PlacesETAReply {
    /// `departAt` is sent only for a mode that depends on the hour, and only when now < departure <= now + 365 days.
    static let maxDepartSeconds = 365 * 86_400
    /// An answer outside 0..<this many seconds (or metres) is not a travel time.
    static let maxETA = 1e9

    /// `{"op":"eta","from":{lat,lng},"to":[…],"mode":…,"departAt"?}`: up to 10 destinations from one origin.
    static func body(from: TravelPoint, to: [TravelPoint], mode: TravelMode, departure: Int?, now: Int) -> [String: Any] {
        var body: [String: Any] = ["op": "eta", "from": coordinate(from), "to": to.map(coordinate), "mode": mode.rawValue]
        if let departAt = departAt(departure, mode: mode, now: now) { body["departAt"] = departAt }
        return body
    }

    /// Whole-second UTC `Z`, or nil to leave it out.
    static func departAt(_ departure: Int?, mode: TravelMode, now: Int) -> String? {
        guard mode != .walk, let departure, departure > now, departure <= now + maxDepartSeconds else { return nil }
        return ISO8601DateFormatter().string(from: Date(timeIntervalSince1970: TimeInterval(departure)))
    }

    private static func coordinate(_ point: TravelPoint) -> [String: Any] { ["lat": point.lat, "lng": point.lng] }

    /// The reply for `expected` destinations: 503 and 429 as the weather function's (the same clamps), 422 refused,
    /// 200 with `{"etas":[{"seconds","meters"}|null …]}` of exactly `expected` entries, anything else failed. An
    /// entry that is neither null nor an object with a usable `seconds` fails the whole reply, as on Android
    /// (`PlacesReply.etas`): a reply that bad says nothing, and a "no route" read from it would hide that gap's time.
    static func parse(status: Int, data: Data, expected: Int) -> MatrixReply {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        switch status {
        case 503:
            let seconds = number(object?["retryAfter"]) ?? WeatherReplies.unavailableDefault
            return .unavailable(min(max(seconds, WeatherReplies.unavailableRange.lowerBound), WeatherReplies.unavailableRange.upperBound),
                                unconfigured: object?["code"] as? String == "maps_unconfigured")
        case 429:
            let seconds = number(object?["retryAfter"]) ?? WeatherReplies.rateLimitRange.lowerBound
            return .retryAfter(min(max(seconds, WeatherReplies.rateLimitRange.lowerBound), WeatherReplies.rateLimitRange.upperBound))
        case 422:
            return .invalid
        case 200:
            guard let rows = object?["etas"] as? [Any], rows.count == expected else { return .failed }
            var etas: [TravelETA?] = []
            for row in rows {
                if row is NSNull { etas.append(nil); continue }
                guard let eta = eta(row) else { return .failed }
                etas.append(eta)
            }
            return .etas(etas)
        default:
            return .failed
        }
    }

    /// An object entry with a usable `seconds` (and `meters`, when usable); nil for anything else.
    private static func eta(_ row: Any) -> TravelETA? {
        guard let object = row as? [String: Any], let seconds = number(object["seconds"]), seconds >= 0, seconds < maxETA else { return nil }
        let meters = number(object["meters"]).flatMap { $0 >= 0 && $0 < maxETA ? Int($0) : nil }
        return TravelETA(seconds: Int(seconds), meters: meters)
    }

    private static func number(_ value: Any?) -> Double? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(), number.doubleValue.isFinite else { return nil }
        return number.doubleValue
    }
}

/// Asks the routing service for one origin's travel times to several destinations. The app uses `places` `eta`; tests
/// use a fake. `departure` is the origin plan's end (whole seconds since 1970): the provider decides whether it is sent.
protocol TravelMatrixProviding: Sendable {
    func etas(from: TravelPoint, to: [TravelPoint], mode: TravelMode, departure: Int?) async -> MatrixReply
}

/// The app's provider: `SupabaseManager.places` and `PlacesETAReply`. Never reached from tests, which are signed out
/// or inject a fake.
struct PlacesMatrixProvider: TravelMatrixProviding {
    func etas(from: TravelPoint, to: [TravelPoint], mode: TravelMode, departure: Int?) async -> MatrixReply {
        let body = PlacesETAReply.body(from: from, to: to, mode: mode, departure: departure, now: TripTime.epoch(Date()))
        do {
            let reply = try await SupabaseManager.shared.places(body)
            return PlacesETAReply.parse(status: reply.status, data: reply.data, expected: to.count)
        } catch {
            return .offline
        }
    }
}

// MARK: - Limits

/// The `eta` calls this device has sent in the last day, kept across launches (`Caches/travel-eta-quota-v1.json`), so
/// the client's own limits of 100 an hour and 500 a day hold after a restart (a port of Android's `TravelQuota`).
/// Whole seconds, counted when sent.
@MainActor
final class EtaCallQuota {
    nonisolated static let perHour = 100
    nonisolated static let perDay = 500
    private static let hourSeconds = 3_600
    private static let daySeconds = 86_400

    private let file: URL?
    private let hourLimit: Int
    private let dayLimit: Int
    private var sent: [Int] = []

    /// `directory` nil keeps the count in memory only.
    init(directory: URL?, perHour: Int = EtaCallQuota.perHour, perDay: Int = EtaCallQuota.perDay) {
        file = directory?.appendingPathComponent("travel-eta-quota-v1.json")
        hourLimit = perHour
        dayLimit = perDay
        if let file, let data = try? Data(contentsOf: file),
           let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], let rows = object["sent"] as? [Any] {
            sent = rows.compactMap { ($0 as? NSNumber).map(\.intValue) }
        }
    }

    /// Milliseconds until the hour's and the day's counts both have room (0 when they do).
    func waitMs(nowSeconds: Int) -> Int {
        sent.removeAll { $0 <= nowSeconds - Self.daySeconds }
        return max(wait(nowSeconds, Self.hourSeconds, hourLimit), wait(nowSeconds, Self.daySeconds, dayLimit)) * 1_000
    }

    private func wait(_ now: Int, _ window: Int, _ limit: Int) -> Int {
        let recent = sent.filter { $0 > now - window }.sorted()
        guard recent.count >= limit else { return 0 }
        return recent[recent.count - limit] + window - now
    }

    func record(nowSeconds: Int) { sent.append(nowSeconds) }

    func save() {
        guard let file, let data = try? JSONSerialization.data(withJSONObject: ["sent": sent]) else { return }
        try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// Forgets the count, in memory and on disk (account deletion).
    func clear() {
        sent = []
        if let file { try? FileManager.default.removeItem(at: file) }
    }

    /// How many calls the last day holds (tests).
    func count(nowSeconds: Int) -> Int { sent.filter { $0 > nowSeconds - Self.daySeconds }.count }
}

/// Everything that limits `eta` calls, in one place so every run shares it: the quota, a per-minute budget of 15 (a
/// separate one from the gap rows' MKDirections budget of 20), and the pauses a 429 or a 503 asks for (in memory).
@MainActor
final class EtaCallControls {
    static let perMinute = 15

    let quota: EtaCallQuota
    var budget = TravelBudget(limit: EtaCallControls.perMinute)
    private(set) var pausedUntilMs = 0
    private(set) var closedUntilMs = 0
    /// The last 503 was `maps_unconfigured`.
    private(set) var unconfigured = false

    static let shared = EtaCallControls(quota: EtaCallQuota(directory: TravelCache.cachesDirectory))

    init(quota: EtaCallQuota) { self.quota = quota }

    /// False while a 429 pause or a 503 closure holds.
    func isOpen(nowMs: Int) -> Bool { nowMs >= pausedUntilMs && nowMs >= closedUntilMs }

    func pause(forSeconds seconds: TimeInterval, nowMs: Int) { pausedUntilMs = nowMs + Int(seconds * 1_000) }

    func close(forSeconds seconds: TimeInterval, unconfigured: Bool, nowMs: Int) {
        closedUntilMs = nowMs + Int(seconds * 1_000)
        self.unconfigured = unconfigured
    }

    /// Opens the gate again (account deletion, tests).
    func reset() {
        pausedUntilMs = 0
        closedUntilMs = 0
        unconfigured = false
        budget = TravelBudget(limit: Self.perMinute)
    }
}

// MARK: - The runner

/// What a run found: the day it read, the solution, and how much of the matrix is a guess.
nonisolated struct OptimiseRun: Equatable, Sendable {
    var plans: [OptimisePlan]
    var result: DayOptimise.Result
    /// Any leg of the current order or of the new one (legs with a movable end) is a straight-line estimate.
    var usesEstimates: Bool
    /// Every needed pair is an estimate.
    var allEstimated: Bool
    /// How many `eta` calls it made.
    var calls: Int
}

/// Builds the day's matrix (the M6 cache, then `eta` calls, then estimates) and solves it (§4.3). Nothing here runs
/// until `run` is called, which is when the sheet opens; it stops when its task is cancelled.
@MainActor
struct DayOptimiseRunner {
    /// The fetching of one run stops this long after it starts.
    static let deadlineMs = 15_000

    var provider: any TravelMatrixProviding
    var store: TravelETAStore
    var controls: EtaCallControls
    var isSignedIn: @MainActor () -> Bool
    /// Milliseconds on a clock that doesn't jump (the deadline, the budget, the pauses).
    var ticks: @MainActor () -> Int = TravelETAStore.monotonicMilliseconds
    var sleep: @MainActor (Int) async -> Void = { try? await Task.sleep(for: .milliseconds($0)) }

    /// The app's runner: `places` `eta` when signed in, the shared limits, the shared cache.
    static func live() -> DayOptimiseRunner {
        DayOptimiseRunner(provider: PlacesMatrixProvider(), store: .shared, controls: .shared,
                          isSignedIn: { SupabaseManager.shared.isAuthenticated })
    }

    func run(plans: [OptimisePlan], zone: TimeZone) async -> OptimiseRun {
        let deadline = ticks() + Self.deadlineMs
        let needed = DayOptimise.neededPairs(plans)
        let byID = Dictionary(plans.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })

        // 1. The M6 cache, by the gap row's own request.
        func request(_ pair: OptimisePair) -> TravelRequest? {
            guard let from = byID[pair.from], let to = byID[pair.to], let a = from.point, let b = to.point else { return nil }
            return TravelRequests.of(from: a, to: b, mode: from.mode, departure: from.end, zone: zone)
        }
        var matrix: [OptimisePair: Int] = [:]
        var missing: [OptimisePair] = []
        for pair in needed {
            if let request = request(pair), let seconds = store.value(for: request)?.seconds {
                matrix[pair] = seconds
            } else {
                missing.append(pair)
            }
        }

        // 2. `eta` calls for the rest, one chunk at a time, until something says stop.
        var calls = 0
        let send = MatrixPlan.batches(plans, missing: missing).send
        for batch in send {
            guard let origin = byID[batch.origin], let from = origin.point else { continue }
            guard await mayCall(deadline: deadline) else { break }
            let targets = batch.to.compactMap { id in byID[id].flatMap { plan in plan.point.map { (id: id, plan: plan, point: $0) } } }
            calls += 1
            let reply = await provider.etas(from: from, to: targets.map(\.point), mode: origin.mode, departure: origin.end)
            var keepGoing = true
            switch reply {
            case .etas(let etas) where etas.count == targets.count:
                for (target, eta) in zip(targets, etas) {
                    let pair = OptimisePair(from: batch.origin, to: target.id)
                    if let request = request(pair) { store.absorb(request, eta) }
                    if let eta { matrix[pair] = eta.seconds }
                }
            case .etas, .failed, .offline:
                keepGoing = false
            case .retryAfter(let seconds):
                controls.pause(forSeconds: seconds, nowMs: ticks())
                keepGoing = false
            case .unavailable(let seconds, let unconfigured):
                controls.close(forSeconds: seconds, unconfigured: unconfigured, nowMs: ticks())
                keepGoing = false
            case .invalid:
                break // this chunk is estimated; the next one is tried
            }
            if !keepGoing { break }
        }

        // 3. Straight-line estimates for anything still missing.
        var estimated = Set<OptimisePair>()
        for pair in needed where matrix[pair] == nil {
            guard let from = byID[pair.from], let a = from.point, let b = byID[pair.to]?.point else { continue }
            matrix[pair] = TravelEstimate.seconds(from: a, to: b, mode: from.mode)
            estimated.insert(pair)
        }

        let result = DayOptimise.solve(plans, matrix: matrix)
        let identity = Array(0..<result.assignment.count)
        let legs = Set(DayOptimise.legs(plans, assignment: identity) + DayOptimise.legs(plans, assignment: result.assignment))
        return OptimiseRun(plans: plans, result: result, usesEstimates: !legs.isDisjoint(with: estimated),
                           allEstimated: !needed.isEmpty && needed.allSatisfy(estimated.contains), calls: calls)
    }

    /// The checks before each chunk (§4.3): signed in, the gate open, time left, then the quota and the per-minute
    /// budget (waiting for the budget if the deadline allows). Records the quota when it says yes.
    private func mayCall(deadline: Int) async -> Bool {
        guard !Task.isCancelled, isSignedIn() else { return false }
        let nowMs = ticks()
        guard controls.isOpen(nowMs: nowMs) else { return false }
        let remaining = deadline - nowMs
        guard remaining > 0 else { return false }
        let quotaWait = controls.quota.waitMs(nowSeconds: TripTime.epoch(store.now))
        guard quotaWait <= remaining else { return false }
        let budgetWait = controls.budget.wait(now: nowMs)
        guard budgetWait <= remaining else { return false }
        // Both limits are waited for, so a call never goes over the hour's or the day's count.
        let wait = max(quotaWait, budgetWait)
        if wait > 0 { await sleep(wait) }
        let sentAt = TripTime.epoch(store.now)
        guard !Task.isCancelled, controls.quota.waitMs(nowSeconds: sentAt) == 0, controls.budget.spend(now: ticks()) else { return false }
        controls.quota.record(nowSeconds: sentAt)
        controls.quota.save()
        return true
    }
}

// MARK: - Reading a day

extension OptimisePlan {
    /// The plan as the optimiser reads it; ids are lowercase. The mode is the leg leaving it: its own, else the device's.
    @MainActor init(_ item: ListItem, defaultMode: TravelMode = TravelDefaults.mode) {
        self.init(id: item.id.uuidString.lowercased(), point: item.travelPoint, start: item.startAt.map(TripTime.epoch),
                  end: item.planEnd.map(TripTime.epoch), checked: item.isChecked, crossedOut: item.isCrossedOut,
                  mode: TravelMode.effective(item.travelModeToNext, fallback: defaultMode))
    }
}

// MARK: - Words (§4.6)

nonisolated enum OptimiseText {
    static let title = "Optimise Day"
    static let loading = "Checking travel times…"
    static let newOrder = "New Order"
    static let moved = "Moved"
    static let anyTime = "No time"
    static let apply = "Use This Order"
    static let keep = "Keep Current Order"
    static let done = "Done"
    static let already = "Your plans are already in the quickest order."
    static let rules = "Only plans without a time move. Plans with a time, done plans and plans without a place stay where they are."
    static let someEstimates = "Some travel times are estimates."
    static let allEstimates = "Travel times aren't available right now, so this order uses straight-line estimates."
    static let changedTitle = "The Day Changed"
    static let changedMessage = "Plans on this day changed while you were looking. Try again."

    /// "Saves about 12 min of travel": the minutes are floored, so it never overclaims.
    static func saving(seconds: Int) -> String { "Saves about \(TripText.duration(minutes: seconds / 60)) of travel" }

    /// The toast after Apply.
    static func undoMessage(seconds: Int) -> String { "New order saves about \(TripText.duration(minutes: seconds / 60))" }

    /// A row's one VoiceOver label: "2, Tate Modern, no time", plus ", moved". Rows without a number (placeless and
    /// crossed-out plans) start at the name.
    static func rowLabel(number: Int?, name: String, time: String?, moved: Bool) -> String {
        var parts: [String] = []
        if let number { parts.append(String(number)) }
        parts.append(name)
        parts.append(time ?? anyTime.lowercased())
        return parts.joined(separator: ", ") + (moved ? ", moved" : "")
    }
}

// MARK: - Apply and undo (§4.4)

/// What Undo needs: the old sort order of every plan on the day.
nonisolated struct OptimiseUndo: Equatable, Sendable {
    var stopID: UUID
    var day: String
    var sortOrders: [String: Int]
    var saved: Int

    var message: String { OptimiseText.undoMessage(seconds: saved) }
}

@MainActor
enum DayOptimiseEdits {
    enum Outcome: Equatable {
        /// `written`: the ids of the plans whose sort order changed.
        case applied(OptimiseUndo, written: [String])
        /// The day's movable plans or a fixed plan's place differ from when the run read it: nothing was written.
        case dayChanged
    }

    /// The day's plans as the optimiser reads them now, in `DayOrder`.
    static func plans(of stop: ClearList, on day: String) -> [OptimisePlan] {
        TripPlanEdits.plans(of: stop, on: day).map { OptimisePlan($0) }
    }

    /// True when the day still has the same movable plans and every other plan at the same index.
    static func isUnchanged(_ before: [OptimisePlan], _ now: [OptimisePlan]) -> Bool {
        func shape(_ plans: [OptimisePlan]) -> (movable: Set<String>, fixed: [String: Int]) {
            var movable = Set<String>(), fixed: [String: Int] = [:]
            for (index, plan) in plans.enumerated() {
                if DayOptimise.isMovable(plan) { movable.insert(plan.id) } else { fixed[plan.id] = index }
            }
            return (movable, fixed)
        }
        let a = shape(before), b = shape(now)
        return a.movable == b.movable && a.fixed == b.fixed
    }

    /// Writes the new order's sort orders, only where they differ, then marks the stop updated and saves: the write
    /// path of `TripPlanEdits.reorder`, so a shared trip syncs it through the item journal as a reorder. Times are
    /// not touched, so nothing re-flows. Reads the day again first and refuses when it changed.
    static func apply(_ run: OptimiseRun, day: String, stop: ClearList, context: ModelContext?) -> Outcome {
        let items = TripPlanEdits.plans(of: stop, on: day)
        guard isUnchanged(run.plans, items.map { OptimisePlan($0) }) else { return .dayChanged }
        let all = TripPlanEdits.plans(of: stop).filter { $0.dayDate == day }
        let current = Dictionary(all.map { ($0.id.uuidString.lowercased(), $0.sortOrder) }, uniquingKeysWith: { first, _ in first })
        let changes = DayOptimise.sortOrders(order: run.result.order, current: current)
        let undo = OptimiseUndo(stopID: stop.id, day: day, sortOrders: current, saved: run.result.saved)
        let written = write(changes, to: all)
        stop.markAsUpdated()
        try? context?.save()
        return .applied(undo, written: written)
    }

    /// Puts the old sort orders back for the plans still on that day, only where they differ, then normalises and saves.
    @discardableResult
    static func undo(_ undo: OptimiseUndo, stop: ClearList, context: ModelContext?) -> [String] {
        guard stop.id == undo.stopID else { return [] }
        let all = TripPlanEdits.plans(of: stop).filter { $0.dayDate == undo.day }
        let written = write(undo.sortOrders, to: all)
        TripPlanEdits.normalize(day: undo.day, in: stop)
        stop.markAsUpdated()
        try? context?.save()
        return written
    }

    /// Sets each item's sort order from `sortOrders` (by lowercase id) where it differs; the ids it wrote.
    private static func write(_ sortOrders: [String: Int], to items: [ListItem]) -> [String] {
        var written: [String] = []
        for item in items {
            let id = item.id.uuidString.lowercased()
            guard let order = sortOrders[id], item.sortOrder != order else { continue }
            item.sortOrder = order
            written.append(id)
        }
        return written.sorted()
    }
}
