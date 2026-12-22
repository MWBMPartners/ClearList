//
//  UtilitiesTripTravel.swift
//  Clearlist
//
//  Two things the trip hub says about getting there (ClearList V2 G1): a move between stops with no travel plan, and an
//  arrival before check-in. Only from days, places and times the trip already holds: nothing is guessed, and a missing
//  one says nothing. Pure. Android ports it on ClearlistTests/TripTravelVectors.json.
//

import Foundation

nonisolated struct TripTravelStop: Codable, Equatable, Sendable {
    var name: String
    var place: String?
    var first: String?
    var last: String?
}

nonisolated struct TripTravelPlan: Codable, Equatable, Sendable {
    var id: String
    var name: String
    /// What the booking's confirmation called it (`BookingFacts.type`), when one is kept.
    var kind: String?
    var day: String?
    /// Seconds since 1970, as `end`.
    var start: Int?
    var endDay: String?
    var end: Int?
    var cancelled: Bool?
}

nonisolated struct TripTravelInput: Codable, Equatable, Sendable {
    /// Today in the trip's zone.
    var today: String
    var stops: [TripTravelStop]
    var plans: [TripTravelPlan]
}

nonisolated struct TripTravelLeg: Codable, Equatable, Sendable {
    var from: String
    var to: String
    var day: String
}

nonisolated struct TripEarlyArrival: Codable, Equatable, Sendable {
    var arrivalID: String
    var arrivalName: String
    var stayID: String
    var stayName: String
    var day: String
    var arrival: Int
    var checkIn: Int
}

nonisolated struct TripTravelResult: Codable, Equatable, Sendable {
    var legs: [TripTravelLeg]
    var early: [TripEarlyArrival]
}

nonisolated enum TripTravel {
    static let limit = 3
    private static let journeyKinds: Set<String> = ["flight", "train", "coach", "ferry"]
    private static let journeyWords: Set<String> = [
        "flight", "flights", "fly", "train", "rail", "eurostar", "coach", "bus", "ferry", "drive", "driving", "transfer", "taxi",
    ]
    private static let stayWords: Set<String> = ["hotel", "hostel", "airbnb", "resort", "lodge", "motel", "apartment"]

    static func isJourney(_ plan: TripTravelPlan) -> Bool {
        if let kind = plan.kind, journeyKinds.contains(kind) { return true }
        if plan.kind == "hotel" || isCheck(plan.name) { return false }
        return plan.name.contains("→") || InboxChecks.words(plan.name).contains(where: journeyWords.contains)
    }

    static func isStay(_ plan: TripTravelPlan) -> Bool {
        if plan.name.hasPrefix(StayPlanNames.checkOut) { return false }
        if plan.name.hasPrefix(StayPlanNames.checkIn) || plan.kind == "hotel" { return true }
        return !isJourney(plan) && InboxChecks.words(plan.name).contains(where: stayWords.contains)
    }

    private static func isCheck(_ name: String) -> Bool {
        name.hasPrefix(StayPlanNames.checkIn) || name.hasPrefix(StayPlanNames.checkOut)
    }

    static func make(_ input: TripTravelInput) -> TripTravelResult {
        let live = input.plans.filter { $0.cancelled != true }
        let journeys = live.filter(isJourney)

        let stops = input.stops.filter { $0.first != nil }
            .sorted { ($0.first!, $0.name) < ($1.first!, $1.name) }
        let legs = zip(stops, stops.dropFirst()).compactMap { a, b -> TripTravelLeg? in
            guard let from = key(a.place), let to = key(b.place), from != to, let left = a.last, let arrive = b.first,
                  left <= arrive, arrive >= input.today else { return nil }
            let covered = journeys.contains { plan in
                [plan.day, plan.endDay].contains { day in day.map { $0 >= left && $0 <= arrive } ?? false }
            }
            return covered ? nil : TripTravelLeg(from: a.name, to: b.name, day: arrive)
        }

        let stays = live.filter(isStay)
        let early = journeys.compactMap { journey -> TripEarlyArrival? in
            guard let arrival = journey.end, let day = journey.endDay ?? journey.day, day >= input.today,
                  let stay = stays.filter({ $0.day == day && $0.id != journey.id }).min(by: { ($0.start ?? .max) < ($1.start ?? .max) }),
                  let checkIn = stay.start, arrival < checkIn else { return nil }
            return TripEarlyArrival(arrivalID: journey.id, arrivalName: journey.name, stayID: stay.id, stayName: stay.name,
                                    day: day, arrival: arrival, checkIn: checkIn)
        }.sorted { ($0.arrival, $0.arrivalID) < ($1.arrival, $1.arrivalID) }

        return TripTravelResult(legs: Array(legs.prefix(limit)), early: Array(early.prefix(limit)))
    }

    private static func key(_ place: String?) -> String? {
        let text = (place ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return text.isEmpty ? nil : text
    }
}
