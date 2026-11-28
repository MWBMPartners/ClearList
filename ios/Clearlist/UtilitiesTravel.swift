//
//  UtilitiesTravel.swift
//  Clearlist
//
//  The pure rules of travel time between plans (holiday plan M6, docs/plans/2026-11-holidays-itineraries-bills.md
//  M6): which plans get a gap row, the minutes and lateness maths, "leave by", the cache key, the debounce queue,
//  the batches, the call budget and the back-off. Foundation only, no models and no clock: times are whole seconds
//  since 1970 (or milliseconds for the queue), so Android's `TravelLogic.kt` gives the same answers on the shared
//  vectors (ClearlistTests/TravelVectors.json).
//
//  Rounding, stated once:
//  - travel time: seconds round UP to whole minutes, at least 1 ("14 min" for 13 min 10 s);
//  - free time: whole minutes, rounded DOWN (towards minus infinity: 90 s short is -2 min);
//  - lateness: travel minutes minus free minutes, shown only when positive;
//  - leave by: the next plan's start minus the travel minutes (a whole-minute subtraction).
//

import Foundation

// MARK: - Modes and points

/// How to get to the next plan. Stored on the earlier plan as `travelModeToNext` (`walk`, `drive`, `transit`);
/// anything else reads as the default.
nonisolated enum TravelMode: String, CaseIterable, Sendable {
    case walk, drive, transit

    /// The stored word for "the trip continues somewhere else: no travel gap after this plan" (a flight's
    /// departure, M9b). It isn't a mode: `effective` reads it as `fallback`, and no request is made for it.
    static let noGap = "none"

    /// The mode a plan's stored word means, else `fallback`.
    static func effective(_ stored: String?, fallback: TravelMode) -> TravelMode {
        stored.flatMap(TravelMode.init(rawValue:)) ?? fallback
    }
}

/// A place's coordinates.
nonisolated struct TravelPoint: Equatable, Hashable, Sendable {
    var lat: Double
    var lng: Double
}

/// A plan reduced to what the gap rules read. Times are whole seconds since 1970; `end` is the plan's end
/// (end, else start + duration, else start).
nonisolated struct TravelPlan: Equatable, Sendable {
    var id: String
    var point: TravelPoint?
    var start: Int?
    var end: Int?
    var crossedOut: Bool = false
    /// `travelModeToNext == TravelMode.noGap`: no gap is drawn after this plan.
    var endsElsewhere: Bool = false
}

// MARK: - Gaps

nonisolated struct TravelPair: Equatable, Sendable {
    var from: String
    var to: String
}

nonisolated enum TravelGaps {
    /// The gaps of a day's plans (in day order): crossed-out plans are skipped, then each two consecutive
    /// plans that both have a place make one gap, unless the earlier one ends elsewhere (`TravelMode.noGap`).
    static func pairs(_ plans: [TravelPlan]) -> [TravelPair] {
        let live = plans.filter { !$0.crossedOut }
        var result: [TravelPair] = []
        for index in live.indices.dropLast()
        where live[index].point != nil && live[index + 1].point != nil && !live[index].endsElsewhere {
            result.append(TravelPair(from: live[index].id, to: live[index + 1].id))
        }
        return result
    }
}

// MARK: - Minutes, lateness, leave by

nonisolated enum TravelMath {
    /// Seconds to whole minutes, rounded up, at least 1.
    static func minutes(seconds: Int) -> Int { max(1, (max(seconds, 0) + 59) / 60) }

    /// Whole minutes from the end of one plan to the start of the next, rounded down (negative when they overlap).
    static func freeMinutes(end: Int, nextStart: Int) -> Int { TripTime.floorDiv(nextStart - end, 60) }

    enum Verdict: Equatable, Sendable {
        /// The travel time is longer than the free time by this many minutes (always at least 1).
        case late(minutes: Int)
        /// The latest moment to set off and still arrive at the next plan's start (seconds since 1970).
        case leaveBy(epoch: Int)
        case none
    }

    /// Late when both times are known and the travel is longer than the free time; else, while `showsLeaveBy`
    /// and the next plan has a start, when to leave; else nothing.
    static func verdict(travelMinutes: Int, end: Int?, nextStart: Int?, showsLeaveBy: Bool, now: Int) -> Verdict {
        if let end, let nextStart {
            let late = travelMinutes - freeMinutes(end: end, nextStart: nextStart)
            if late > 0 { return .late(minutes: late) }
        }
        if showsLeaveBy, let nextStart {
            let leave = nextStart - travelMinutes * 60
            if leave >= now { return .leaveBy(epoch: leave) }
        }
        return .none
    }

    /// "Leave by" shows during the trip only: today (a local date in the stop's zone) is one of the trip's dates
    /// and the gap's day isn't already past.
    static func showsLeaveBy(day: String, today: String, tripFirst: String?, tripLast: String?) -> Bool {
        guard let tripFirst, let tripLast else { return false }
        return today >= tripFirst && today <= tripLast && day >= today
    }
}

// MARK: - Cache keys

nonisolated enum TravelKey {
    /// A coordinate at 4 decimals (about 11 m), halves away from zero, never "-0.0000": 51.51945 -> "51.5195".
    /// The rounding is decided on the shortest decimal text of the Double ("51.51945"), not on its binary value
    /// (51.519449999...), so a half is a half. Kotlin: `BigDecimal(value.toString()).setScale(4, RoundingMode.HALF_UP)`.
    static func coordinate(_ value: Double) -> String {
        let exact = Decimal(string: "\(value)", locale: Locale(identifier: "en_US_POSIX")) ?? Decimal(value)
        var source = exact, rounded = Decimal()
        NSDecimalRound(&rounded, &source, 4, .plain) // .plain: halves go away from zero
        let scaled = NSDecimalNumber(decimal: rounded * 10_000).intValue
        let magnitude = abs(scaled)
        let fraction = String(magnitude % 10_000)
        return (scaled < 0 ? "-" : "") + "\(magnitude / 10_000)." + String(repeating: "0", count: 4 - fraction.count) + fraction
    }

    /// A key up to and including the "|" before its hour: the same mode and places at any hour.
    static func withoutHour(_ key: String) -> String { key.lastIndex(of: "|").map { String(key[...$0]) } ?? key }

    static func point(_ point: TravelPoint) -> String { "\(coordinate(point.lat)),\(coordinate(point.lng))" }

    /// 0...167: the hour of the week in `zone`, counted from Monday 00:00 (Monday 09:xx is 9, Sunday 23:xx is 167).
    static func hourOfWeek(epoch: Int, zone: TimeZone) -> Int {
        let local = epoch + TripTime.offset(zone, at: epoch)
        let days = TripTime.floorDiv(local, 86_400)
        let weekday = ((days + 3) % 7 + 7) % 7 // 1970-01-01 was a Thursday
        let hour = (local - days * 86_400) / 3_600
        return weekday * 24 + hour
    }

    /// The departure a request carries: walking takes the same time at any hour, so a walk has none (and one key
    /// for the whole week); driving and transit keep it.
    static func departure(_ departure: Int?, mode: TravelMode) -> Int? { mode == .walk ? nil : departure }

    /// `v1|<mode>|<from>|<to>|h<hour of week>` (`hx` without a departure time, and always for a walk).
    static func key(from: TravelPoint, to: TravelPoint, mode: TravelMode, departure: Int?, zone: TimeZone) -> String {
        let hour = Self.departure(departure, mode: mode).map { String(hourOfWeek(epoch: $0, zone: zone)) } ?? "x"
        return "v1|\(mode.rawValue)|\(point(from))|\(point(to))|h\(hour)"
    }
}

// MARK: - Requests, batches, queue, budget, back-off

/// One ETA to fetch: `key` is the cache key.
nonisolated struct TravelRequest: Equatable, Hashable, Sendable {
    var key: String
    var from: TravelPoint
    var to: TravelPoint
    var mode: TravelMode
    /// When to set off (the earlier plan's end), whole seconds since 1970; nil when it isn't known.
    var departure: Int?
}

nonisolated enum TravelRequests {
    /// The request for one leg. A walk has no departure (one key all week); drive and transit keep it.
    static func of(from: TravelPoint, to: TravelPoint, mode: TravelMode, departure: Int?, zone: TimeZone) -> TravelRequest {
        let departure = TravelKey.departure(departure, mode: mode)
        return TravelRequest(key: TravelKey.key(from: from, to: to, mode: mode, departure: departure, zone: zone),
                             from: from, to: to, mode: mode, departure: departure)
    }
}

nonisolated enum TravelBatcher {
    /// The Edge function's limit on destinations per `eta` call.
    static let maxDestinations = 10

    /// Requests with the same origin, mode and departure hour go together, at most `maxDestinations` to a batch;
    /// a key already seen is dropped. Groups and requests keep their first-seen order. (MKDirections has no
    /// many-destination call, so iOS runs a batch as one call per destination; Android sends it as one `eta` op.)
    static func batches(_ requests: [TravelRequest], maxDestinations: Int = maxDestinations) -> [[TravelRequest]] {
        var seen = Set<String>()
        var order: [String] = []
        var groups: [String: [TravelRequest]] = [:]
        for request in requests where seen.insert(request.key).inserted {
            let hour = request.departure.map { String(TripTime.floorDiv($0, 3_600)) } ?? "x"
            let group = "\(request.mode.rawValue)|\(TravelKey.point(request.from))|\(hour)"
            if groups[group] == nil { order.append(group) }
            groups[group, default: []].append(request)
        }
        return order.flatMap { group -> [[TravelRequest]] in
            let all = groups[group] ?? []
            return stride(from: 0, to: all.count, by: max(1, maxDestinations)).map { Array(all[$0..<min($0 + max(1, maxDestinations), all.count)]) }
        }
    }
}

/// What waits to be fetched, one request per slot (a gap, named "<from>|<to>"). A slot asking for something new
/// replaces its old request and starts its wait again; asking for the same thing again changes nothing, so a
/// view that redraws doesn't push the fetch back. Times are milliseconds.
nonisolated struct TravelQueue: Equatable, Sendable {
    static let debounceMs = 1_000

    private struct Entry: Equatable, Sendable {
        var request: TravelRequest
        var readyAt: Int
    }

    private var entries: [String: Entry] = [:]

    var isEmpty: Bool { entries.isEmpty }

    /// Queues `request` for `slot`, ready `delay` ms from `now`.
    mutating func add(slot: String, _ request: TravelRequest, now: Int, delay: Int = debounceMs) {
        if let old = entries[slot], old.request == request { return }
        entries[slot] = Entry(request: request, readyAt: now + delay)
    }

    /// Puts a request back to wait until `readyAt` (after a back-off or a full budget). A slot that has asked for
    /// something since (it was taken, so it is free again) keeps the newer request.
    mutating func defer_(slot: String, _ request: TravelRequest, until readyAt: Int) {
        guard entries[slot] == nil else { return }
        entries[slot] = Entry(request: request, readyAt: readyAt)
    }

    /// Takes a request back (its row scrolled away, or its page is no longer current), only if the slot still holds
    /// that very request. The debounce is thereby a dwell time.
    mutating func remove(slot: String, request: TravelRequest) {
        if entries[slot]?.request == request { entries[slot] = nil }
    }

    /// The requests whose wait is over, oldest first (ties by slot), as (slot, request); they leave the queue.
    mutating func take(now: Int) -> [(slot: String, request: TravelRequest)] {
        let ready = entries.filter { $0.value.readyAt <= now }
            .sorted { ($0.value.readyAt, $0.key) < ($1.value.readyAt, $1.key) }
        for (slot, _) in ready { entries[slot] = nil }
        return ready.map { ($0.key, $0.value.request) }
    }

    /// When the next request is ready, if any.
    var nextReadyAt: Int? { entries.values.map(\.readyAt).min() }
}

/// At most `limit` MKDirections calls in any 60 seconds. Apple allows 50 a minute per app; 20 leaves room for the
/// rest of the app (place search shares Maps' quota).
nonisolated struct TravelBudget: Equatable, Sendable {
    static let defaultLimit = 20
    var limit: Int = defaultLimit
    private var calls: [Int] = []

    init(limit: Int = defaultLimit) { self.limit = limit }

    /// Spends one call if one is free in the minute before `now` (milliseconds).
    mutating func spend(now: Int) -> Bool {
        calls.removeAll { $0 <= now - 60_000 }
        guard calls.count < limit else { return false }
        calls.append(now)
        return true
    }

    /// Milliseconds until a call is free (0 when one is).
    func wait(now: Int) -> Int {
        let recent = calls.filter { $0 > now - 60_000 }.sorted()
        guard recent.count >= limit else { return 0 }
        return recent[recent.count - limit] + 60_000 - now
    }
}

nonisolated enum TravelBackoff {
    static let baseMs = 30_000
    static let maxMs = 900_000

    /// How long to stop asking after `failures` throttling errors in a row: none for 0, then 30 s doubling up to 15 min.
    static func delayMs(failures: Int) -> Int {
        guard failures > 0 else { return 0 }
        return min(maxMs, baseMs << min(failures - 1, 10))
    }

    /// The same, but when the service said how long to wait (seconds), wait that long (at least 1 s, at most 15 min).
    static func delayMs(failures: Int, serverSeconds: Int?) -> Int {
        guard let serverSeconds, serverSeconds > 0 else { return delayMs(failures: failures) }
        return min(maxMs, max(1_000, serverSeconds * 1_000))
    }
}

// MARK: - Directions links

nonisolated enum TravelDirections {
    private static func coordinates(_ point: TravelPoint) -> String {
        String(format: "%.6f,%.6f", point.lat, point.lng)
    }

    /// Apple Maps directions (`dirflg`: w walking, d driving, r transit). Coordinates only.
    static func appleMaps(from: TravelPoint, to: TravelPoint, mode: TravelMode) -> URL? {
        let flag = ["walk": "w", "drive": "d", "transit": "r"][mode.rawValue] ?? "w"
        return URL(string: "https://maps.apple.com/?saddr=\(coordinates(from))&daddr=\(coordinates(to))&dirflg=\(flag)")
    }

    /// Google Maps directions: an https link, which opens the Google Maps app when it is installed and the
    /// browser otherwise.
    static func googleMaps(from: TravelPoint, to: TravelPoint, mode: TravelMode) -> URL? {
        let word = ["walk": "walking", "drive": "driving", "transit": "transit"][mode.rawValue] ?? "walking"
        return URL(string: "https://www.google.com/maps/dir/?api=1&origin=\(coordinates(from))&destination=\(coordinates(to))&travelmode=\(word)")
    }
}

// MARK: - Words

nonisolated enum TravelText {
    static func modeName(_ mode: TravelMode) -> String {
        switch mode {
        case .walk: return "Walk"
        case .drive: return "Drive"
        case .transit: return "Transit"
        }
    }

    /// The SF Symbol of a mode.
    static func symbol(_ mode: TravelMode) -> String {
        switch mode {
        case .walk: return "figure.walk"
        case .drive: return "car.fill"
        case .transit: return "tram.fill"
        }
    }

    /// "14 min", "1 h 5 min".
    static func time(minutes: Int) -> String { TripText.duration(minutes: minutes) }

    /// "8 min late".
    static func late(minutes: Int) -> String { "\(TripText.duration(minutes: minutes)) late" }

    /// "Leave by 10:42".
    static func leaveBy(_ clock: String) -> String { "Leave by \(clock)" }

    /// "14 minutes", "1 hour, 5 minutes": a duration spoken in full.
    static func spoken(minutes: Int, locale: Locale = .current) -> String {
        Duration.seconds(minutes * 60).formatted(.units(allowed: [.hours, .minutes], width: .wide).locale(locale))
    }

    /// "14 min walking", "9 min driving", "22 min by public transport".
    static func journey(minutes: Int, mode: TravelMode) -> String { "\(TripText.duration(minutes: minutes)) \(spokenMode(mode))" }

    /// "walking", "driving", "by public transport".
    static func spokenMode(_ mode: TravelMode) -> String {
        switch mode {
        case .walk: return "walking"
        case .drive: return "driving"
        case .transit: return "by public transport"
        }
    }
}
