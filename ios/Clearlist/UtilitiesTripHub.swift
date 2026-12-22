//
//  UtilitiesTripHub.swift
//  Clearlist
//
//  The top of a trip's screen (V2 brief §2.8), from facts the app already has, with Home's conventions: days as
//  "yyyy-MM-dd" in the trip's zone, a stable order, a limit per group with a count of the rest. Pure: no model, no
//  clock. Overlaps are found by the trip screen's own rule (`TripDayRows`) and passed in. Money is minor units, never
//  added across currencies, and an amount nobody recorded is counted, not guessed.
//  Android: `core/features-logic` `TripHub.kt`, the same answers on ClearlistTests/TripHubVectors.json.
//

import Foundation

// MARK: - Facts

nonisolated struct TripHubPlan: Codable, Equatable, Sendable {
    var id: String
    var name: String
    var day: String?
    /// Seconds since 1970.
    var start: Int?
    /// It is a booking (a reference makes it one too).
    var booking: Bool?
    var bookingRef: String?
    var hasPlace: Bool?
    /// False when its source left it to be confirmed; nil when nothing says.
    var confirmed: Bool?
    var done: Bool?
    var cancelled: Bool?
    /// `CancelBy.text`.
    var cancelBy: String?
    var costMinor: Int?
    var currency: String?
}

/// Two plans of one day that overlap (`TripDayRows`), as Home's trip fact holds them.
nonisolated struct TripHubClash: Codable, Equatable, Sendable {
    var planID: String
    var day: String
    var planName: String
    var otherName: String
}

nonisolated struct TripHubPacking: Codable, Equatable, Sendable {
    var left: Int
    var total: Int
}

nonisolated struct TripHubMoney: Codable, Equatable, Sendable {
    var minor: Int?
    var currency: String?
}

nonisolated struct TripHubInput: Codable, Equatable, Sendable {
    /// Today in the trip's zone.
    var today: String
    var now: Int
    var startDay: String?
    var endDay: String?
    var plans: [TripHubPlan]?
    var clashes: [TripHubClash]?
    var packing: TripHubPacking?
    var budgets: [TripHubMoney]?
    /// One per bill on the trip.
    var bills: [TripHubMoney]?
}

// MARK: - Result

nonisolated struct TripHubStep: Codable, Equatable, Sendable {
    /// copyTrip, decideCancellation, fixOverlap, nextPlan, completeBooking, addDates, addPlan or pack.
    var kind: String
    var reason: String
    var planID: String?
}

nonisolated struct TripHubBooking: Codable, Equatable, Sendable {
    var planID: String
    var name: String
    var day: String?
    /// day, time, place, reference, confirmation.
    var missing: [String]
}

nonisolated struct TripHubDeadline: Codable, Equatable, Sendable {
    var planID: String
    var name: String
    var cancelBy: String
    var daysLeft: Int
    var level: String
}

nonisolated struct TripHubSpending: Codable, Equatable, Sendable {
    var currency: String
    var budgetMinor: Int?
    /// Costs written on plans, and bill totals. A bill may be for a plan's cost, so the two are not added.
    var bookedMinor: Int
    var billedMinor: Int
    /// The budget less the larger of the two: no more than this is left.
    var leftAtMostMinor: Int?
    var over: Bool
}

nonisolated struct TripHubResult: Codable, Equatable, Sendable {
    /// undated, upcoming, underway or over.
    var phase: String
    var daysToGo: Int?
    var dayNumber: Int?
    var dayCount: Int?
    var next: TripHubStep?
    var bookings: [TripHubBooking]
    var moreBookings: Int
    var deadlines: [TripHubDeadline]
    var moreDeadlines: Int
    var overlaps: [TripHubClash]
    var moreOverlaps: Int
    var packingLeft: Int?
    var spending: [TripHubSpending]
    /// Bookings without a cost and bills without a total.
    var unknownAmounts: Int
}

// MARK: - The hub

nonisolated enum TripHub {
    static let limit = 3
    static let bookingSoonDays = 14
    static let packingDays = 3

    static func make(_ input: TripHubInput) -> TripHubResult {
        let today = dayIndex(input.today) ?? 0
        let first = dayIndex(input.startDay)
        let last = dayIndex(input.endDay) ?? first
        var phase = "undated"
        var toGo: Int?, number: Int?, count: Int?
        if let first, let last {
            count = max(last - first, 0) + 1
            if today < first {
                phase = "upcoming"
                toGo = first - today
            } else if today <= last {
                phase = "underway"
                number = today - first + 1
            } else {
                phase = "over"
            }
        }
        let over = phase == "over"
        let plans = input.plans ?? []
        let live = plans.filter { $0.cancelled != true }
        /// Still ahead: not over, ticked or on a day gone by.
        let ahead = over ? [] : live.filter { plan in plan.done != true && (dayIndex(plan.day).map { $0 >= today } ?? true) }
            .sorted { ($0.day ?? "9999", $0.start ?? Int.max, $0.id) < ($1.day ?? "9999", $1.start ?? Int.max, $1.id) }

        let names = Set(live.map(\.name))
        let bookings = ahead.compactMap { plan -> TripHubBooking? in
            guard isBooking(plan) else { return nil }
            // A stay is two plans; its check-in speaks for both.
            if plan.name.hasPrefix("Check out: "), names.contains("Check in: " + plan.name.dropFirst("Check out: ".count)) { return nil }
            var missing: [String] = []
            if plan.day == nil { missing.append("day") }
            if plan.start == nil { missing.append("time") }
            if plan.hasPlace == false { missing.append("place") }
            if (plan.bookingRef ?? "").isEmpty { missing.append("reference") }
            if plan.confirmed == false { missing.append("confirmation") }
            return missing.isEmpty ? nil : TripHubBooking(planID: plan.id, name: plan.name, day: plan.day, missing: missing)
        }

        // A deadline counts even when its plan's day has passed or isn't set: the money is still at stake.
        let deadlines = (over ? [] : live).compactMap { plan -> (CancelBy, TripHubDeadline)? in
            guard plan.done != true, let by = CancelBy(plan.cancelBy), by.isDue(now: input.now) else { return nil }
            let mention = by.mention(now: input.now)
            return (by, TripHubDeadline(planID: plan.id, name: plan.name, cancelBy: by.text, daysLeft: mention.daysLeft, level: mention.level))
        }.sorted { ($0.0.date, $0.0.time ?? "", $0.1.planID) < ($1.0.date, $1.0.time ?? "", $1.1.planID) }.map(\.1)

        let liveIDs = Set(live.map(\.id))
        let overlaps = (over ? [] : input.clashes ?? [])
            .filter { liveIDs.contains($0.planID) && (dayIndex($0.day).map { $0 >= today } ?? false) }
            .sorted { ($0.day, $0.planID) < ($1.day, $1.planID) }

        let packingLeft = over ? nil : input.packing.flatMap { $0.left > 0 ? $0.left : nil }
        let upNext = ahead.filter { ($0.start ?? Int.min) >= input.now }.min { ($0.start ?? 0, $0.id) < ($1.start ?? 0, $1.id) }

        func step() -> TripHubStep? {
            if over { return TripHubStep(kind: "copyTrip", reason: "tripOver") }
            if let due = deadlines.first, due.daysLeft <= CancelBy.soonDays {
                return TripHubStep(kind: "decideCancellation", reason: "cancelBySoon", planID: due.planID)
            }
            if let clash = overlaps.first { return TripHubStep(kind: "fixOverlap", reason: "plansOverlap", planID: clash.planID) }
            if phase == "underway" || toGo == 1, let upNext {
                return TripHubStep(kind: "nextPlan", reason: "happeningNext", planID: upNext.id)
            }
            if let soon = bookings.first(where: { dayIndex($0.day).map { $0 - today <= bookingSoonDays } ?? false }) {
                return TripHubStep(kind: "completeBooking", reason: "bookingIncomplete", planID: soon.planID)
            }
            if phase == "undated" { return TripHubStep(kind: "addDates", reason: "noDates") }
            if live.isEmpty { return TripHubStep(kind: "addPlan", reason: "nothingPlanned") }
            if packingLeft != nil, let toGo, toGo <= packingDays { return TripHubStep(kind: "pack", reason: "packingBeforeLeaving") }
            if let due = deadlines.first { return TripHubStep(kind: "decideCancellation", reason: "cancelByComing", planID: due.planID) }
            if let booking = bookings.first {
                return TripHubStep(kind: "completeBooking", reason: "bookingIncomplete", planID: booking.planID)
            }
            return upNext.map { TripHubStep(kind: "nextPlan", reason: "comingUp", planID: $0.id) }
        }

        var booked: [String: Int] = [:], billed: [String: Int] = [:], budgets: [String: Int] = [:]
        var unknown = 0
        for plan in live {
            if let minor = plan.costMinor, let currency = plan.currency {
                booked[currency, default: 0] += minor
            } else if isBooking(plan), !plan.name.hasPrefix("Check out: ") {
                unknown += 1
            }
        }
        for bill in input.bills ?? [] {
            if let minor = bill.minor, let currency = bill.currency { billed[currency, default: 0] += minor } else { unknown += 1 }
        }
        for budget in input.budgets ?? [] {
            if let minor = budget.minor, let currency = budget.currency { budgets[currency, default: 0] += minor }
        }
        let spending = Set(booked.keys).union(billed.keys).union(budgets.keys).sorted().map { currency -> TripHubSpending in
            let plansMinor = booked[currency] ?? 0, billsMinor = billed[currency] ?? 0
            let left = budgets[currency].map { $0 - max(plansMinor, billsMinor) }
            return TripHubSpending(currency: currency, budgetMinor: budgets[currency], bookedMinor: plansMinor, billedMinor: billsMinor,
                                   leftAtMostMinor: left, over: (left ?? 0) < 0)
        }

        return TripHubResult(
            phase: phase, daysToGo: toGo, dayNumber: number, dayCount: count, next: step(),
            bookings: Array(bookings.prefix(limit)), moreBookings: max(bookings.count - limit, 0),
            deadlines: Array(deadlines.prefix(limit)), moreDeadlines: max(deadlines.count - limit, 0),
            overlaps: Array(overlaps.prefix(limit)), moreOverlaps: max(overlaps.count - limit, 0),
            packingLeft: packingLeft, spending: spending, unknownAmounts: unknown)
    }

    private static func isBooking(_ plan: TripHubPlan) -> Bool { plan.booking == true || !(plan.bookingRef ?? "").isEmpty }

    private static func dayIndex(_ day: String?) -> Int? {
        day.flatMap(TripTime.parseDay).map { TripTime.daysFromCivil($0.0, $0.1, $0.2) }
    }
}
