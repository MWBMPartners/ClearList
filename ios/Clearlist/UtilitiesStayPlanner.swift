//
//  UtilitiesStayPlanner.swift
//  Clearlist
//
//  Where to stay (V2 brief §2.8): the best way to split a trip's nights between one, two and three bases, from the
//  places the person saved and a table of travel times. Pure: nothing is looked up and nothing is invented. A travel
//  time that isn't in the table is reported as unknown and scored with a stated penalty, never as zero.
//  Android: `core/features-logic` `StayPlanner.kt` gives the same answers on ClearlistTests/StayVectors.json.
//
//  The model:
//  - A trip of D days has D−1 nights. Day i is spent from the base slept at that night; the last day from the last
//    night's base. When the base changes, the transfer leg is counted and the new day starts from the new base.
//  - Places go into days one at a time (fixed-day first, then priority, visit length, id), each where it adds least to
//    that day's round trip from the base (cheapest insertion), while the day's visit minutes last.
//  - Score, lower is better: known and estimated travel minutes, plus `unknownLegMinutes` per unknown leg,
//    `transferMinutes` per transfer, `leftOutMinutes` × priority per place left out, and, only when every candidate
//    night is priced in one currency, the price of the unbooked nights ÷ `minorPerMinute`.
//  - Search: every sequence of stays is tried while there are at most `searchLimit` ("exact"). Above that
//    ("heuristic"), only `shortlist` candidates are kept (each in turn the one that brings the places closest) and,
//    if still too many, stays change only every few nights. Ties: fewer unknown legs, less travel, shorter longest
//    stay, then base ids.
//
//  What a person typed about a place or the trip changes the answer; a missing one is listed in `notChecked`, never
//  assumed:
//  - A base's minimum nights rules out shorter runs there (`minNights`).
//  - A visit longer than the place is open (the same hours every day) is left out (`openingHours`). Start times aren't
//    planned.
//  - Each journey over `maxLegMinutes` adds `longLegMinutes` to the score, so days and bases that avoid them rank higher.
//  - On a change of place, the time between checking out and checking in, less the journey, is waiting; a quarter of it
//    (`waitingDivisor`) is added.
//
//  Foundation only: no models, no clock, no network, no floating point outside coordinate checks.
//

import Foundation

// MARK: - Input

nonisolated struct StayPrice: Codable, Equatable, Sendable {
    /// Minor units per night.
    var minor: Int
    var currency: String
}

nonisolated struct StayPlace: Codable, Equatable, Sendable {
    var id: String
    var lat: Double
    var lng: Double
    var visitMinutes: Int
    /// 1 (if there's time) to 3 (must see).
    var priority: Int
    var fixedDay: String?
    /// "HH:MM", as typed, the same every day.
    var opens: String?
    var closes: String?
}

nonisolated struct StayBase: Codable, Equatable, Sendable {
    var id: String
    var lat: Double
    var lng: Double
    var price: StayPrice?
    /// "HH:MM": the earliest you can check in and the latest you can check out.
    var checkIn: String?
    var checkOut: String?
    var minNights: Int?
}

/// A stay already made: the nights from `checkIn` up to, not including, `checkOut`.
nonisolated struct StayBooking: Codable, Equatable, Sendable {
    var id: String
    var lat: Double
    var lng: Double
    var checkIn: String
    var checkOut: String
    var price: StayPrice?
}

nonisolated struct StayLeg: Codable, Equatable, Sendable {
    var from: String
    var to: String
    var minutes: Int?
    /// known, estimated or missing.
    var kind: String
}

nonisolated struct StayWeights: Codable, Equatable, Sendable {
    var unknownLegMinutes = 240
    var transferMinutes = 90
    var leftOutMinutes = 600
    /// Minor units of money worth one minute of travel; nil leaves price out of the score.
    var minorPerMinute: Int?
}

nonisolated struct StayInput: Codable, Equatable, Sendable {
    /// The trip's days, consecutive, "YYYY-MM-DD".
    var days: [String]
    var places: [StayPlace]
    /// Places to stay the person added; empty derives one at each distinct saved place.
    var bases: [StayBase]?
    var travel: [StayLeg]?
    var bookings: [StayBooking]?
    var weights: StayWeights?
    var dayVisitMinutes: Int?
    /// The longest walk or journey the person is comfortable with.
    var maxLegMinutes: Int?
}

// MARK: - Result

nonisolated struct StayLimits: Codable, Equatable, Sendable {
    var maxNights = 30
    var maxPlaces = 60
    var maxBases = 60
    var maxBookings = 6
    var searchLimit = 20_000
    var shortlist = 8
    var dayVisitMinutes = 480
}

nonisolated struct StayScore: Codable, Equatable, Sendable {
    var total = 0
    var travel = 0
    var unknown = 0
    var transfers = 0
    var leftOut = 0
    var price = 0
    var longLegs = 0
    var waiting = 0
}

nonisolated struct StayTravel: Codable, Equatable, Sendable {
    var knownMinutes = 0
    var estimatedMinutes = 0
    var unknownLegs = 0
}

nonisolated struct StayPair: Codable, Equatable, Sendable {
    var from: String
    var to: String
}

nonisolated struct StayTotal: Codable, Equatable, Sendable {
    var currency: String
    var minor: Int
    var nights: Int
}

nonisolated struct StayCost: Codable, Equatable, Sendable {
    /// One per currency; they are never added together.
    var totals: [StayTotal]
    var unpricedNights: Int
}

nonisolated struct StayDay: Codable, Equatable, Sendable {
    var date: String
    /// In the order to visit.
    var places: [String]
}

nonisolated struct StayBlock: Codable, Equatable, Sendable {
    var baseId: String
    var from: String
    var nights: Int
    var bookedNights: Int
    var days: [StayDay]
}

nonisolated struct StayLeftOut: Codable, Equatable, Sendable {
    var id: String
    /// tooLong, openingHours, noRoom or outsideTrip.
    var reason: String
}

nonisolated struct StayPlan: Codable, Equatable, Sendable {
    var score: StayScore
    var travel: StayTravel
    var missing: [StayPair]
    var transfers: Int
    var cost: StayCost
    var stays: [StayBlock]
    var leftOut: [StayLeftOut]
    var flags: [String]
    /// Journeys longer than the person is comfortable with.
    var longJourneys: Int
    /// Between checking out and checking in, over all changes of place, less the journeys.
    var waitingMinutes: Int
    /// What nobody typed, so wasn't checked: openingHours, minNights, checkTimes, longJourney.
    var notChecked: [String]
}

nonisolated struct StayOption: Codable, Equatable, Sendable {
    var stays: Int
    var plan: StayPlan?
    /// Why there is no plan: tooFewNights, tooFewBases, minNights or bookings.
    var unavailable: String?
    /// Why it ranks below the suggested one: moreTravel, moreTransfers, moreUnknownLegs, moreLeftOut, moreLongJourneys,
    /// moreWaiting, dearer or moreStays.
    var behind: [String]?
}

/// A place to stay that no option can use.
nonisolated struct StayRuledOut: Codable, Equatable, Sendable {
    var base: String
    /// minNights.
    var reason: String
    var nights: Int
}

nonisolated struct StaySuggestion: Codable, Equatable, Sendable {
    var stays: Int
    /// onlyPossible, lowestScore or tieFewerStays, then what it does better than the next best.
    var reasons: [String]
}

nonisolated struct StayResult: Codable, Equatable, Sendable {
    /// ok or refused.
    var status: String
    /// Why refused: tooFewDays, daysNotConsecutive, noPlaces, tooLarge, invalidInput, conflictingBookings, noTravelTimes.
    var refusal: String?
    /// exact or heuristic.
    var method: String?
    var limits: StayLimits?
    var weights: StayWeights?
    var priceScored: Bool?
    /// Why price isn't scored: noWeight, unpriced or mixedCurrencies.
    var priceNote: String?
    var derivedBases: Bool?
    var options: [StayOption]?
    var suggested: StaySuggestion?
    var ruledOut: [StayRuledOut]?
}

// MARK: - The planner

nonisolated enum StayPlanner {
    static let maxMinutes = 100_000
    static let maxMinor = 1_000_000_000
    static let longLegMinutes = 120
    static let waitingDivisor = 4

    /// Minutes after midnight for "HH:MM" (24-hour, two digits each), else nil.
    static func clock(_ text: String) -> Int? {
        let bytes = Array(text.utf8)
        guard bytes.count == 5, bytes[2] == 58, [0, 1, 3, 4].allSatisfy({ (48...57).contains(bytes[$0]) }) else { return nil }
        let hours = Int(bytes[0] - 48) * 10 + Int(bytes[1] - 48), minutes = Int(bytes[3] - 48) * 10 + Int(bytes[4] - 48)
        return hours < 24 && minutes < 60 ? hours * 60 + minutes : nil
    }

    /// A travel time guessed from the straight-line distance, over a third further than the crow flies: on foot 80 m a
    /// minute; a ride only if it beats that: by car 30 km an hour and 5 minutes, by public transport 15 km an hour and
    /// 10 minutes, with no way of travelling chosen 20 km an hour and 5 minutes. Never stored.
    static func estimatedMinutes(meters: Double, mode: String?) -> Int {
        let road = max(meters, 0) * 1.3
        let walk = (road / 80).rounded(.up)
        let ride: Double = switch mode {
        case "walk": walk
        case "drive": 5 + (road / 500).rounded(.up)
        case "transit": 10 + (road / 250).rounded(.up)
        default: 5 + (road / 333).rounded(.up)
        }
        return Int(min(walk, ride, Double(maxMinutes)))
    }

    static func plan(_ input: StayInput) -> StayResult {
        var limits = StayLimits()
        if let minutes = input.dayVisitMinutes { limits.dayVisitMinutes = minutes }
        let weights = input.weights ?? StayWeights()
        let search: Search
        switch Search.make(input, limits: limits, weights: weights) {
        case let .refused(reason): return StayResult(status: "refused", refusal: reason)
        case let .ready(ready): search = ready
        }

        var heuristic = false
        var options: [StayOption] = []
        for stays in 1...3 {
            if stays > search.nights {
                options.append(StayOption(stays: stays, unavailable: "tooFewNights"))
                continue
            }
            let found = search.best(stays: stays)
            heuristic = heuristic || found.heuristic
            if let sequence = found.sequence {
                options.append(StayOption(stays: stays, plan: search.describe(sequence)))
            } else {
                let tooShort = search.minNights.contains { $0 > 1 } && search.best(stays: stays, checkingMinNights: false).sequence != nil
                let reason = tooShort ? "minNights" : search.booked.contains { $0 != nil } ? "bookings" : "tooFewBases"
                options.append(StayOption(stays: stays, unavailable: reason))
            }
        }
        let suggested = suggestion(options)
        if let suggested, let best = options.first(where: { $0.stays == suggested.stays })?.plan {
            for index in options.indices where options[index].stays != suggested.stays {
                if let plan = options[index].plan { options[index].behind = behind(plan, best) }
            }
        }
        let ruledOut = search.candidates.indices.filter { search.minNights[$0] > search.nights }
            .map { StayRuledOut(base: search.candidates[$0].id, reason: "minNights", nights: search.minNights[$0]) }
        return StayResult(
            status: "ok", method: heuristic ? "heuristic" : "exact", limits: limits, weights: weights,
            priceScored: search.priceNote == nil, priceNote: search.priceNote, derivedBases: search.derived,
            options: options, suggested: suggested, ruledOut: ruledOut.isEmpty ? nil : ruledOut
        )
    }

    private static func behind(_ plan: StayPlan, _ best: StayPlan) -> [String] {
        var reasons: [String] = []
        if plan.travel.knownMinutes + plan.travel.estimatedMinutes > best.travel.knownMinutes + best.travel.estimatedMinutes {
            reasons.append("moreTravel")
        }
        if plan.transfers > best.transfers { reasons.append("moreTransfers") }
        if plan.travel.unknownLegs > best.travel.unknownLegs { reasons.append("moreUnknownLegs") }
        if plan.score.leftOut > best.score.leftOut { reasons.append("moreLeftOut") }
        if plan.longJourneys > best.longJourneys { reasons.append("moreLongJourneys") }
        if plan.waitingMinutes > best.waitingMinutes { reasons.append("moreWaiting") }
        if plan.score.price > best.score.price { reasons.append("dearer") }
        return reasons.isEmpty ? ["moreStays"] : reasons
    }

    private static func suggestion(_ options: [StayOption]) -> StaySuggestion? {
        var ranked: [(stays: Int, plan: StayPlan)] = []
        for option in options { if let plan = option.plan { ranked.append((option.stays, plan)) } }
        ranked.sort { $0.plan.score.total != $1.plan.score.total ? $0.plan.score.total < $1.plan.score.total : $0.stays < $1.stays }
        guard let best = ranked.first else { return nil }
        guard ranked.count > 1 else { return StaySuggestion(stays: best.stays, reasons: ["onlyPossible"]) }
        let next = ranked[1].plan, plan = best.plan
        var reasons = [plan.score.total < next.score.total ? "lowestScore" : "tieFewerStays"]
        if plan.travel.knownMinutes + plan.travel.estimatedMinutes < next.travel.knownMinutes + next.travel.estimatedMinutes {
            reasons.append("lessTravel")
        }
        if plan.transfers < next.transfers { reasons.append("fewerTransfers") }
        if plan.travel.unknownLegs < next.travel.unknownLegs { reasons.append("fewerUnknownLegs") }
        if plan.score.leftOut < next.score.leftOut { reasons.append("fewerLeftOut") }
        if plan.longJourneys < next.longJourneys { reasons.append("fewerLongJourneys") }
        if plan.waitingMinutes < next.waitingMinutes { reasons.append("lessWaiting") }
        if plan.score.price < next.score.price { reasons.append("cheaper") }
        return StaySuggestion(stays: best.stays, reasons: reasons)
    }
}

/// The input as integers: points (candidates then places), a matrix of travel times and the nights.
nonisolated private struct Search {
    enum Made {
        case ready(Search)
        case refused(String)
    }

    struct Candidate {
        var id: String
        var price: StayPrice?
    }

    struct Visit {
        var id: String
        var minutes: Int
        var priority: Int
        /// The day index it must be on; -1 when that day isn't in the trip.
        var fixed: Int?
        /// How long the place is open; nil when both hours weren't typed.
        var window: Int?
    }

    let limits: StayLimits
    let weights: StayWeights
    let dates: [String]
    var nights: Int { dates.count - 1 }
    /// Sorted by id.
    let candidates: [Candidate]
    /// In the order they are placed.
    let visits: [Visit]
    /// Per night: the booked candidate, and its price.
    let booked: [Int?]
    let bookedPrice: [StayPrice?]
    /// `from * size + to` over candidates then places; -1 is unknown.
    let times: [Int]
    let estimated: [Bool]
    var size: Int { candidates.count + visits.count }
    let derived: Bool
    let priceNote: String?
    /// By candidate; 0 when not typed.
    let minNights: [Int]
    let checkIns: [Int?]
    let checkOuts: [Int?]
    let longest: Int?

    // MARK: Reading

    static func make(_ input: StayInput, limits: StayLimits, weights: StayWeights) -> Made {
        guard input.days.count >= 2 else { return .refused("tooFewDays") }
        guard input.days.count <= limits.maxNights + 1 else { return .refused("tooLarge") }
        var numbers: [Int] = []
        for date in input.days {
            guard let day = CivilDate.day(date) else { return .refused("invalidInput") }
            if let previous = numbers.last, day != previous + 1 { return .refused("daysNotConsecutive") }
            numbers.append(day)
        }
        let nights = numbers.count - 1
        guard !input.places.isEmpty else { return .refused("noPlaces") }
        let inputBases = input.bases ?? [], bookings = input.bookings ?? []
        guard input.places.count <= limits.maxPlaces, inputBases.count <= limits.maxBases,
              bookings.count <= limits.maxBookings, (input.travel?.count ?? 0) <= 20_000 else { return .refused("tooLarge") }

        func validPoint(_ lat: Double, _ lng: Double) -> Bool {
            lat.isFinite && lng.isFinite && abs(lat) <= 90 && abs(lng) <= 180
        }
        func validPrice(_ price: StayPrice?) -> Bool {
            guard let price else { return true }
            return (0...StayPlanner.maxMinor).contains(price.minor) && price.currency.utf8.count == 3
                && price.currency.utf8.allSatisfy { (65...90).contains($0) }
        }
        let weightRange = 0...StayPlanner.maxMinutes
        guard weightRange.contains(weights.unknownLegMinutes), weightRange.contains(weights.transferMinutes),
              weightRange.contains(weights.leftOutMinutes), weights.minorPerMinute.map({ (1...StayPlanner.maxMinor).contains($0) }) ?? true,
              (1...1440).contains(limits.dayVisitMinutes) else { return .refused("invalidInput") }

        guard input.maxLegMinutes.map({ (1...StayPlanner.maxMinutes).contains($0) }) ?? true else { return .refused("invalidInput") }
        func validClock(_ text: String?) -> Bool { text.map { StayPlanner.clock($0) != nil } ?? true }

        var placeIds = Set<String>()
        for place in input.places {
            guard !place.id.isEmpty, placeIds.insert(place.id).inserted, validPoint(place.lat, place.lng),
                  (0...1440).contains(place.visitMinutes), (1...3).contains(place.priority),
                  place.fixedDay.map({ CivilDate.day($0) != nil }) ?? true,
                  validClock(place.opens), validClock(place.closes) else { return .refused("invalidInput") }
        }
        var baseIds = Set<String>()
        for base in inputBases {
            guard !base.id.isEmpty, !placeIds.contains(base.id), baseIds.insert(base.id).inserted,
                  validPoint(base.lat, base.lng), validPrice(base.price), validClock(base.checkIn), validClock(base.checkOut),
                  base.minNights.map({ (1...limits.maxNights).contains($0) }) ?? true else { return .refused("invalidInput") }
        }

        /// A base before it has its place in the sorted list: `key` is the id the travel table knows it by.
        struct Point {
            var id: String
            var key: String
            var point: Coordinate
            var price: StayPrice?
            var base: StayBase?
        }
        var points = inputBases.map { Point(id: $0.id, key: $0.id, point: Coordinate($0.lat, $0.lng), price: $0.price, base: $0) }
        var bookedIds = [String?](repeating: nil, count: nights)
        var bookedPrice = [StayPrice?](repeating: nil, count: nights)
        for booking in bookings {
            guard !booking.id.isEmpty, !placeIds.contains(booking.id), validPoint(booking.lat, booking.lng),
                  validPrice(booking.price), let from = CivilDate.day(booking.checkIn),
                  let to = CivilDate.day(booking.checkOut), to > from else { return .refused("invalidInput") }
            let start = max(0, from - numbers[0]), end = min(nights, to - numbers[0])
            guard start < end else { continue }
            let coordinate = Coordinate(booking.lat, booking.lng)
            if let same = points.first(where: { $0.id == booking.id }) {
                guard same.point == coordinate else { return .refused("invalidInput") }
            } else {
                points.append(Point(id: booking.id, key: booking.id, point: coordinate, price: nil))
            }
            for night in start..<end {
                guard bookedIds[night] == nil else { return .refused("conflictingBookings") }
                bookedIds[night] = booking.id
                bookedPrice[night] = booking.price
            }
        }

        let derived = inputBases.isEmpty && bookedIds.contains(nil)
        if derived {
            var seen: [Coordinate] = points.map(\.point)
            for place in input.places.sorted(by: { $0.id.utf8.lexicographicallyPrecedes($1.id.utf8) }) {
                let coordinate = Coordinate(place.lat, place.lng)
                if seen.contains(coordinate) { continue }
                seen.append(coordinate)
                let id = "near:\(place.id)"
                guard !placeIds.contains(id), !points.contains(where: { $0.id == id }) else { return .refused("invalidInput") }
                points.append(Point(id: id, key: place.id, point: coordinate, price: nil))
            }
        }
        points.sort { $0.id.utf8.lexicographicallyPrecedes($1.id.utf8) }

        let ordered = input.places.sorted { a, b in
            if (a.fixedDay == nil) != (b.fixedDay == nil) { return a.fixedDay != nil }
            if a.priority != b.priority { return a.priority > b.priority }
            if a.visitMinutes != b.visitMinutes { return a.visitMinutes > b.visitMinutes }
            return a.id.utf8.lexicographicallyPrecedes(b.id.utf8)
        }
        let visits = ordered.map { place in
            Visit(id: place.id, minutes: place.visitMinutes, priority: place.priority,
                  fixed: place.fixedDay.map { numbers.firstIndex(of: CivilDate.day($0) ?? 0) ?? -1 },
                  window: place.opens.flatMap(StayPlanner.clock).flatMap { open in
                      place.closes.flatMap(StayPlanner.clock).map { close in close > open ? close - open : close - open + 1440 }
                  })
        }

        let keys = points.map(\.key) + visits.map(\.id)
        let coordinates = points.map(\.point) + ordered.map { Coordinate($0.lat, $0.lng) }
        // Points at one spot share their travel times: `spot` is the first point there.
        let spots = coordinates.map { coordinate in coordinates.firstIndex(of: coordinate) ?? 0 }
        var spotOf: [String: Int] = [:]
        for (index, key) in keys.enumerated() { spotOf[key] = spots[index] }
        for (index, point) in points.enumerated() { spotOf[point.id] = spots[index] }

        var table: [StayKey: (minutes: Int, estimated: Bool)] = [:]
        for leg in input.travel ?? [] {
            if leg.kind == "missing" { continue }
            guard leg.kind == "known" || leg.kind == "estimated", let minutes = leg.minutes,
                  (0...StayPlanner.maxMinutes).contains(minutes) else { return .refused("invalidInput") }
            guard let from = spotOf[leg.from], let to = spotOf[leg.to] else { continue }
            let pair = StayKey(from: from, to: to)
            // Given twice: a known time beats an estimate, then the longer one, whatever the order.
            if let have = table[pair] {
                let better = have.estimated != (leg.kind == "estimated") ? have.estimated : minutes > have.minutes
                if !better { continue }
            }
            table[pair] = (minutes, leg.kind == "estimated")
        }

        let size = keys.count
        var times = [Int](repeating: -1, count: size * size)
        var estimated = [Bool](repeating: false, count: size * size)
        var anyFromTable = false, anyApart = false
        for a in 0..<size {
            for b in 0..<size {
                if spots[a] == spots[b] {
                    times[a * size + b] = 0
                    continue
                }
                let candidateToPlace = (a < points.count) != (b < points.count)
                if candidateToPlace { anyApart = true }
                if let entry = table[StayKey(from: spots[a], to: spots[b])] {
                    times[a * size + b] = entry.minutes
                    estimated[a * size + b] = entry.estimated
                    if candidateToPlace { anyFromTable = true }
                }
            }
        }
        if anyApart && !anyFromTable { return .refused("noTravelTimes") }

        let candidates = points.map { Candidate(id: $0.id, price: $0.price) }
        let booked = bookedIds.map { id in id.flatMap { id in candidates.firstIndex { $0.id == id } } }
        var priceNote: String?
        if weights.minorPerMinute == nil {
            priceNote = "noWeight"
        } else if booked.contains(nil) {
            if candidates.contains(where: { $0.price == nil }) {
                priceNote = "unpriced"
            } else if Set(candidates.compactMap(\.price?.currency)).count > 1 {
                priceNote = "mixedCurrencies"
            }
        }
        return .ready(Search(
            limits: limits, weights: weights, dates: input.days, candidates: candidates, visits: visits, booked: booked,
            bookedPrice: bookedPrice, times: times, estimated: estimated, derived: derived, priceNote: priceNote,
            minNights: points.map { $0.base?.minNights ?? 0 },
            checkIns: points.map { $0.base?.checkIn.flatMap(StayPlanner.clock) },
            checkOuts: points.map { $0.base?.checkOut.flatMap(StayPlanner.clock) },
            longest: input.maxLegMinutes
        ))
    }

    // MARK: Scoring one sequence

    /// One night-by-night choice of base, placed and costed.
    struct Evaluation {
        var score = StayScore()
        var travel = StayTravel()
        var transfers = 0
        /// Per day, visit indices in order.
        var days: [[Int]]
        var leftOut: [(visit: Int, reason: String)] = []
        var longJourneys = 0
        var waitingMinutes = 0
    }

    /// A leg's cost in score minutes.
    private func cost(_ from: Int, _ to: Int) -> Int {
        let minutes = times[from * size + to]
        return minutes < 0 ? weights.unknownLegMinutes : minutes + (tooLong(minutes) ? StayPlanner.longLegMinutes : 0)
    }

    private func tooLong(_ minutes: Int) -> Bool { longest.map { minutes > $0 } ?? false }

    private func evaluate(_ sequence: [Int]) -> Evaluation {
        var result = Evaluation(days: Array(repeating: [], count: dates.count))
        var load = [Int](repeating: 0, count: dates.count)
        let base = (0..<dates.count).map { sequence[min($0, nights - 1)] }
        for (index, visit) in visits.enumerated() {
            let point = candidates.count + index
            var reason = "noRoom"
            if visit.fixed == -1 {
                reason = "outsideTrip"
            } else if visit.minutes > limits.dayVisitMinutes {
                reason = "tooLong"
            } else if let window = visit.window, visit.minutes > window {
                reason = "openingHours"
            }
            var best: (delta: Int, load: Int, day: Int, at: Int)?
            if reason == "noRoom" {
                for day in 0..<dates.count where visit.fixed == nil || visit.fixed == day {
                    if load[day] + visit.minutes > limits.dayVisitMinutes { continue }
                    let stops = result.days[day]
                    for at in 0...stops.count {
                        let before = at == 0 ? base[day] : candidates.count + stops[at - 1]
                        let after = at == stops.count ? base[day] : candidates.count + stops[at]
                        var delta = cost(before, point) + cost(point, after)
                        if !stops.isEmpty { delta -= cost(before, after) }
                        if best == nil || (delta, load[day]) < (best!.delta, best!.load) {
                            best = (delta, load[day], day, at)
                        }
                    }
                }
            }
            guard let best else {
                result.leftOut.append((index, reason))
                result.score.leftOut += weights.leftOutMinutes * visit.priority
                continue
            }
            result.days[best.day].insert(index, at: best.at)
            load[best.day] += visit.minutes
        }

        func add(_ from: Int, _ to: Int) {
            let minutes = times[from * size + to]
            if tooLong(minutes) { result.longJourneys += 1 }
            if minutes < 0 {
                result.travel.unknownLegs += 1
            } else if estimated[from * size + to] {
                result.travel.estimatedMinutes += minutes
            } else {
                result.travel.knownMinutes += minutes
            }
        }
        var scoredPrice = 0
        for night in 0..<nights {
            if night > 0 && sequence[night] != sequence[night - 1] {
                result.transfers += 1
                add(sequence[night - 1], sequence[night])
                if let out = checkOuts[sequence[night - 1]], let into = checkIns[sequence[night]] {
                    result.waitingMinutes += max(into - out - max(times[sequence[night - 1] * size + sequence[night]], 0), 0)
                }
            }
            if booked[night] == nil && priceNote == nil { scoredPrice += candidates[sequence[night]].price?.minor ?? 0 }
        }
        for (day, stops) in result.days.enumerated() where !stops.isEmpty {
            var from = base[day]
            for stop in stops {
                add(from, candidates.count + stop)
                from = candidates.count + stop
            }
            add(from, base[day])
        }
        result.score.travel = result.travel.knownMinutes + result.travel.estimatedMinutes
        result.score.unknown = result.travel.unknownLegs * weights.unknownLegMinutes
        result.score.transfers = result.transfers * weights.transferMinutes
        if priceNote == nil, let rate = weights.minorPerMinute { result.score.price = scoredPrice / rate }
        result.score.total = result.score.travel + result.score.unknown + result.score.transfers
            + result.score.leftOut + result.score.price
        result.score.longLegs = result.longJourneys * StayPlanner.longLegMinutes
        result.score.waiting = result.waitingMinutes / StayPlanner.waitingDivisor
        result.score.total += result.score.longLegs + result.score.waiting
        return result
    }

    // MARK: Search

    /// The best sequence with exactly `stays` runs of one base, if any can be made.
    func best(stays: Int, checkingMinNights: Bool = true) -> (sequence: [Int]?, heuristic: Bool) {
        var pool = Array(candidates.indices)
        var boundaries = Array(1..<max(nights, 1))
        var heuristic = false
        if bound(boundaries.count, pool.count, stays) > limits.searchLimit {
            heuristic = true
            pool = shortlist()
            var step = 1
            while bound(boundaries.count, pool.count, stays) > limits.searchLimit && step < nights {
                step += 1
                boundaries = (1..<nights).filter { $0 % step == 0 || booked[$0] != booked[$0 - 1] }
            }
        }

        var bestKey: (total: Int, unknown: Int, travel: Int, longest: Int)?
        var bestSequence: [Int]?
        var sequence = [Int](repeating: 0, count: nights)
        func consider() {
            let result = evaluate(sequence)
            var longest = 0, run = 0
            for night in 0..<nights {
                run = night > 0 && sequence[night] == sequence[night - 1] ? run + 1 : 1
                longest = max(longest, run)
            }
            let key = (result.score.total, result.travel.unknownLegs, result.score.travel, longest)
            // Candidates are sorted by id, so comparing indices compares ids.
            if let bestKey, let bestSequence,
               !(key < bestKey || (key == bestKey && sequence.lexicographicallyPrecedes(bestSequence))) { return }
            bestKey = key
            bestSequence = sequence
        }
        func fill(_ block: Int, from start: Int, previous: Int, nextBoundary: Int) {
            let last = block == stays - 1
            let ends: [Int] = last ? [nights] : boundaries[nextBoundary...].map { $0 }
            for (offset, end) in ends.enumerated() {
                for base in pool where base != previous {
                    if (start..<end).contains(where: { booked[$0] != nil && booked[$0] != base }) { continue }
                    if checkingMinNights && end - start < minNights[base] { continue }
                    for night in start..<end { sequence[night] = base }
                    if last {
                        consider()
                    } else {
                        fill(block + 1, from: end, previous: base, nextBoundary: nextBoundary + offset + 1)
                    }
                }
            }
        }
        fill(0, from: 0, previous: -1, nextBoundary: 0)
        return (bestSequence, heuristic)
    }

    /// An upper bound on the sequences: choices of boundaries × bases per stay, capped just past the limit.
    private func bound(_ boundaries: Int, _ bases: Int, _ stays: Int) -> Int {
        let cap = limits.searchLimit + 1
        var choices = 1
        for index in 0..<(stays - 1) { choices = choices * max(boundaries - index, 0) / (index + 1) }
        var total = min(choices, cap)
        for index in 0..<stays { total = min(total * (index == 0 ? bases : max(bases - 1, 0)), cap) }
        return total
    }

    /// Every booked base, and `shortlist` others: each in turn the one that most shortens the priority-weighted time
    /// from the nearest kept base to every place (ties to the first id).
    private func shortlist() -> [Int] {
        var kept = Set(booked.compactMap { $0 })
        var nearest = [Int](repeating: StayPlanner.maxMinutes * 2, count: visits.count)
        func keep(_ base: Int) {
            for index in visits.indices { nearest[index] = min(nearest[index], cost(base, candidates.count + index)) }
        }
        kept.forEach(keep)
        for _ in 0..<limits.shortlist {
            var pick: (total: Int, alone: Int, base: Int)?
            for base in candidates.indices where !kept.contains(base) {
                var total = 0, alone = 0
                for index in visits.indices {
                    let time = cost(base, candidates.count + index)
                    total += visits[index].priority * min(nearest[index], time)
                    alone += visits[index].priority * time
                }
                if pick == nil || (total, alone) < (pick!.total, pick!.alone) { pick = (total, alone, base) }
            }
            guard let pick else { break }
            kept.insert(pick.base)
            keep(pick.base)
        }
        return kept.sorted()
    }

    // MARK: Describing the winner

    func describe(_ sequence: [Int]) -> StayPlan {
        let result = evaluate(sequence)
        var missing: [StayPair] = []
        var seen = Set<[Int]>()
        let names = candidates.map(\.id) + visits.map(\.id)
        func note(_ from: Int, _ to: Int) {
            guard times[from * size + to] < 0 else { return }
            if seen.insert([from, to]).inserted { missing.append(StayPair(from: names[from], to: names[to])) }
        }

        var stays: [StayBlock] = []
        var night = 0
        while night < nights {
            let base = sequence[night]
            var end = night
            while end < nights && sequence[end] == base { end += 1 }
            if night > 0 { note(sequence[night - 1], base) }
            let dayEnd = end == nights ? dates.count : end
            let days = (night..<dayEnd).map { day in
                var from = base
                for stop in result.days[day] {
                    note(from, candidates.count + stop)
                    from = candidates.count + stop
                }
                if !result.days[day].isEmpty { note(from, base) }
                return StayDay(date: dates[day], places: result.days[day].map { visits[$0].id })
            }
            stays.append(StayBlock(
                baseId: candidates[base].id, from: dates[night], nights: end - night,
                bookedNights: (night..<end).filter { booked[$0] != nil }.count, days: days
            ))
            night = end
        }

        var totals: [String: StayTotal] = [:]
        var unpriced = 0
        for night in 0..<nights {
            let price = booked[night] == nil ? candidates[sequence[night]].price : bookedPrice[night]
            guard let price else {
                unpriced += 1
                continue
            }
            var total = totals[price.currency] ?? StayTotal(currency: price.currency, minor: 0, nights: 0)
            total.minor += price.minor
            total.nights += 1
            totals[price.currency] = total
        }

        let leftOut = result.leftOut.map { StayLeftOut(id: visits[$0.visit].id, reason: $0.reason) }.sorted { $0.id.utf8.lexicographicallyPrecedes($1.id.utf8) }
        var flags: [String] = []
        if result.travel.estimatedMinutes > 0 { flags.append("estimatedTimes") }
        if result.travel.unknownLegs > 0 { flags.append("unknownTimes") }
        if !leftOut.isEmpty { flags.append("placesLeftOut") }
        if unpriced > 0 { flags.append("unpricedNights") }
        if totals.count > 1 { flags.append("mixedCurrencies") }
        missing.sort { a, b in
            a.from != b.from ? a.from.utf8.lexicographicallyPrecedes(b.from.utf8) : a.to.utf8.lexicographicallyPrecedes(b.to.utf8)
        }
        return StayPlan(
            score: result.score, travel: result.travel, missing: missing,
            transfers: result.transfers,
            cost: StayCost(totals: totals.values.sorted { $0.currency < $1.currency }, unpricedNights: unpriced),
            stays: stays, leftOut: leftOut, flags: flags, longJourneys: result.longJourneys,
            waitingMinutes: result.waitingMinutes, notChecked: notChecked(sequence)
        )
    }

    private func notChecked(_ sequence: [Int]) -> [String] {
        var missing: [String] = []
        if visits.contains(where: { $0.window == nil }) { missing.append("openingHours") }
        if (0..<nights).contains(where: { booked[$0] == nil && minNights[sequence[$0]] == 0 }) { missing.append("minNights") }
        if (1..<max(nights, 1)).contains(where: {
            sequence[$0] != sequence[$0 - 1] && (checkOuts[sequence[$0 - 1]] == nil || checkIns[sequence[$0]] == nil)
        }) { missing.append("checkTimes") }
        if longest == nil { missing.append("longJourney") }
        return missing
    }
}

nonisolated private struct StayKey: Hashable {
    var from: Int
    var to: Int
}

/// A point for telling places at the same spot apart from others: longitude 180 is −180, and at a pole every
/// longitude is one point.
nonisolated private struct Coordinate: Equatable {
    var lat: Double
    var lng: Double

    init(_ lat: Double, _ lng: Double) {
        self.lat = lat
        self.lng = abs(lat) == 90 ? 0 : (lng == 180 ? -180 : lng)
    }
}
