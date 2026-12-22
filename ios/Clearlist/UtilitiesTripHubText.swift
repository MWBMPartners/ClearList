//
//  UtilitiesTripHubText.swift
//  Clearlist
//
//  The words and small decisions of V2's trip screens (P7-1 to P7-4): what the hub, a booking's changes, a trip copy and
//  the choice of where to stay say. Pure: no model, no clock. Words are OWNER REVIEW.
//

import Foundation

nonisolated enum TripHubText {
    /// Where a saved place stands: its day, its list, or neither.
    static func savedPlace(_ place: SavedPlaces.Row, locale: Locale = .current) -> String {
        if let list = place.list { return "In \(list)" }
        return place.day.map { day($0, locale: locale) } ?? "Idea, not on a day yet"   // OWNER REVIEW
    }

    static let sharedNote = "Others on this trip will see your changes."   // OWNER REVIEW

    static func money(_ minor: Int, _ currency: String, locale: Locale = .current) -> String {
        MinorUnits.text(Int64(minor), code: currency, locale: locale)
    }

    static func travellers(_ count: Int) -> String { count == 1 ? "1 traveller" : "\(count) travellers" }

    /// "Europe/Rome" as "Rome time".
    static func zoneName(_ zone: String) -> String {
        let city = zone.split(separator: "/").last.map { $0.replacingOccurrences(of: "_", with: " ") } ?? zone
        return "\(city) time"
    }

    static func day(_ day: String, locale: Locale = .current) -> String {
        TripText.headerDate(day, locale: locale)
    }

    /// A stored cancel-by ("yyyy-MM-dd[ HH:mm] zone[ assumed]") in words; nil when there is none this app can read.
    static func cancelBy(_ stored: String?, now: Int, locale: Locale = .current) -> String? {
        guard let stored = StoredCancelBy(stored) else { return nil }
        let moment = [day(stored.by.date, locale: locale), stored.by.time].compactMap { $0 }.joined(separator: ", ")
        let zone = "(\(zoneName(stored.by.zone))\(stored.zoneAssumed ? ", assumed" : ""))"
        let text = "\(moment) \(zone)"
        let mention = stored.by.mention(now: now)
        switch mention.level {
        case "passed": return "Cancel-by date passed: \(text)"
        case "today": return "Cancel by today: \(text)"
        case "soon", "coming": return "Cancel by \(text): \(mention.daysLeft == 1 ? "1 day" : "\(mention.daysLeft) days") left"
        default: return "Cancel by \(text)"
        }
    }

    // MARK: Hub

    static func missing(_ fields: [String]) -> String? {
        guard !fields.isEmpty else { return nil }
        let words = fields.map { $0 == "reference" ? "booking reference" : $0 == "confirmation" ? "confirming" : $0 }
        return "Missing: \(words.joined(separator: ", "))"
    }

    struct Step: Equatable {
        var title: String
        var detail: String
    }

    static func step(_ step: TripHubStep, planName: String?, clash: TripHubClash?, missing: [String]) -> Step {
        let name = planName ?? "this booking"
        switch step.kind {
        case "copyTrip": return Step(title: "Copy this trip for next time", detail: "The trip is over.")
        case "decideCancellation":
            return Step(title: "Decide about \(name)", detail: step.reason == "cancelBySoon" ? "Its cancel-by date is close."
                        : "Its cancel-by date is coming up.")
        case "fixOverlap":
            return Step(title: "Check overlapping plans",
                        detail: clash.map { "\($0.planName) and \($0.otherName) overlap." } ?? "Two plans overlap.")
        case "nextPlan":
            return Step(title: "Next: \(planName ?? "your plan")", detail: step.reason == "happeningNext" ? "Happening next." : "Coming up.")
        case "completeBooking":
            return Step(title: "Finish \(name)", detail: self.missing(missing) ?? "Some details are missing.")
        case "addDates": return Step(title: "Add the trip's dates", detail: "No dates yet.")
        case "addPlan": return Step(title: "Add a first plan", detail: "Nothing is planned yet.")
        default: return Step(title: "Finish packing", detail: "You leave soon.")
        }
    }

    struct Booking: Equatable, Identifiable {
        var id: String
        var name: String
        var day: String?
        var cancelled: Bool
        var cancelBy: String?
    }

    /// The trip's bookings in date order; a stay's check-out is left to its check-in.
    static func bookings(_ plans: [TripHubPlan]) -> [Booking] {
        let booked = plans.filter { $0.booking == true || !($0.bookingRef ?? "").isEmpty }
        let names = Set(booked.map(\.name))
        return booked.filter { plan in
            guard plan.name.hasPrefix(StayPlanNames.checkOut) else { return true }
            return !names.contains(StayPlanNames.checkIn + plan.name.dropFirst(StayPlanNames.checkOut.count))
        }
        .sorted { ($0.day ?? "9999", $0.start ?? Int.max, $0.id) < ($1.day ?? "9999", $1.start ?? Int.max, $1.id) }
        .map { Booking(id: $0.id, name: $0.name, day: $0.day, cancelled: $0.cancelled == true, cancelBy: $0.cancelBy) }
    }

    /// One currency's budget against what is booked and billed. A bill may be for a plan's cost, so they aren't added.
    static func spending(_ spending: TripHubSpending, locale: Locale = .current) -> [String] {
        func money(_ minor: Int) -> String { self.money(minor, spending.currency, locale: locale) }
        var lines: [String] = []
        if let budget = spending.budgetMinor { lines.append("Budget \(money(budget))") }
        if spending.bookedMinor != 0 { lines.append("Costs on plans \(money(spending.bookedMinor))") }
        if spending.billedMinor != 0 { lines.append("Bills \(money(spending.billedMinor))") }
        if let left = spending.leftAtMostMinor {
            lines.append(spending.over ? "Over budget by at least \(money(left == .min ? .max : -left))" : "At most \(money(left)) left")
        }
        return lines
    }

    static func unknownAmounts(_ count: Int) -> String? {
        count == 0 ? nil : count == 1 ? "1 amount isn't known, so it isn't counted." : "\(count) amounts aren't known, so they aren't counted."
    }

    static func packing(_ packing: TripHubPacking) -> String {
        packing.total == 0 ? "Nothing on the packing list yet" : "\(packing.total - packing.left) of \(packing.total) packed"
    }

    /// The typed number of travellers: empty is none; nil for text that isn't 1 to 99.
    static func typedTravellers(_ text: String) -> Int?? {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty { return .some(nil) }
        guard let count = Int(text), (1...99).contains(count) else { return nil }
        return .some(count)
    }

    /// The typed budget: empty is none; nil for text that isn't an amount above nothing.
    @MainActor
    static func typedBudget(_ text: String, currency: String, locale: Locale = .current) -> TripHubMoney?? {
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .some(nil) }
        guard let minor = MinorUnits.parseExact(text, code: currency, locale: locale), minor > 0 else { return nil }
        return .some(TripHubMoney(minor: minor, currency: currency))
    }
}

// MARK: - A booking's changes

nonisolated enum BookingChangeText {
    static func field(_ field: String) -> String {
        switch field {
        case "number": "Number"
        case "start": "Start"
        case "end": "End"
        case "place": "Place"
        case "cost": "Cost"
        default: "Cancel by"
        }
    }

    /// A change's value as a person reads it; "Not set" for none.
    static func value(_ field: String, _ value: String?, locale: Locale = .current) -> String {
        guard let value, !value.isEmpty else { return "Not set" }
        let parts = value.split(separator: " ").map(String.init)
        switch field {
        case "start", "end", "cancelBy":
            guard let day = parts.first, TripTime.parseDay(day) != nil else { return value }
            var text = TripText.headerDate(day, locale: locale)
            var rest = parts.dropFirst()
            if let time = rest.first, CancelBy.minute(time) != nil {
                text += ", \(time)"
                rest = rest.dropFirst()
            }
            if let zone = rest.first { text += " (\(TripHubText.zoneName(zone)))" }
            return text
        case "cost":
            guard parts.count == 2, let minor = Int(parts[0]) else { return value }
            return TripHubText.money(minor, parts[1], locale: locale)
        default:
            return value
        }
    }

    static func byHand(_ byHand: String) -> String? {
        switch byHand {
        case "yes": "You changed this yourself."
        case "unknown": "You may have changed this yourself."
        default: nil
        }
    }

    enum State: Equatable {
        /// Waiting for a tap.
        case offered
        case updated
        /// The plan reads as the message does.
        case already
        /// Accepted, but left alone: edited since, or the plan can't hold it.
        case kept
        /// The person said to leave it.
        case declined
    }

    struct Row: Equatable, Identifiable {
        var change: BookingFieldChange
        var state: State
        var id: String { change.field }
    }

    /// The rows on screen: the first preview's fields, each with what it replaces now (accepting one can move another, as
    /// a new start moves the end) and who is said to have edited it, which only the first preview can tell.
    static func rows(first: [BookingFieldChange], current: [BookingFieldChange], done: [String: State]) -> [Row] {
        first.map { change in
            if let state = done[change.field] { return Row(change: change, state: state) }
            guard var now = current.first(where: { $0.field == change.field }) else { return Row(change: change, state: .already) }
            now.byHand = change.byHand
            return Row(change: now, state: .offered)
        }
    }

    /// What accepting `field` did.
    static func state(_ field: String, _ edit: BookingEdit) -> State {
        edit.applied.contains(field) ? .updated : edit.already.contains(field) ? .already : .kept
    }

    static func status(_ state: State) -> String {
        switch state {
        case .offered: ""
        case .updated: "Updated"
        case .already: "Already matches"
        case .kept: "Kept as it is: the plan was edited since, or can't hold this"
        case .declined: "Kept as it was"
        }
    }
}

// MARK: - Copying a trip

nonisolated enum TripCopyText {
    static func count(_ count: Int, _ one: String, _ many: String) -> String { "\(count) \(count == 1 ? one : many)" }

    /// What the copy holds, without the parts it holds none of.
    static func counts(_ counts: TripCopyCounts) -> [String] {
        [(counts.plans, "plan", "plans"), (counts.places, "idea", "ideas"), (counts.listItems, "list item", "list items"),
         (counts.notes, "note", "notes"), (counts.budgets, "budget", "budgets"), (counts.reminders, "reminder", "reminders")]
            .filter { $0.0 > 0 }.map { count($0.0, $0.1, $0.2) }
    }

    /// "2 booking references (from the old booking)"; nil for what isn't worth telling.
    static func leftOut(_ left: TripCopyLeftOut) -> String? {
        let words: (String, String)
        switch left.what {
        case "lists": words = ("list", "lists")
        case "listItems": words = ("list item", "list items")
        case "budgets": words = ("budget", "budgets")
        case "places": words = ("idea", "ideas")
        case "plans": words = ("plan", "plans")
        case "bookingReferences": words = ("booking reference", "booking references")
        case "prices": words = ("price", "prices")
        case "attachments": words = ("photo", "photos")
        case "votes": words = ("vote", "votes")
        case "assignments": words = ("assignment", "assignments")
        case "ticks": words = ("tick", "ticks")
        case "notes": words = ("note", "notes")
        case "links": words = ("link", "links")
        case "reminders": words = ("reminder", "reminders")
        case "members": words = ("person", "people")
        case "bills": words = ("bill", "bills")
        default: return nil
        }
        let why = switch left.why {
        case "oldBooking": "from the old booking"
        case "oldTrip": "from the old trip"
        case "people": "other people aren't copied"
        case "private": "private to the old trip"
        case "done": "the copy starts unticked"
        case "past": "the date would be past"
        case "cancelled": "crossed out"
        case "notChosen": "not chosen"
        case "tooDeep": "nested too deeply"
        default: "too many to copy"
        }
        return "\(count(left.count, words.0, words.1)) (\(why))"
    }
}

// MARK: - Where to stay

nonisolated enum StayText {
    static let unchecked = "Prices and availability aren't checked. Nothing is booked."   // OWNER REVIEW

    static func duration(_ minutes: Int) -> String {
        let hours = minutes / 60, rest = minutes % 60
        return hours == 0 ? "\(rest) min" : rest == 0 ? "\(hours) h" : "\(hours) h \(rest) min"
    }

    static func nights(_ nights: Int) -> String { nights == 1 ? "1 night" : "\(nights) nights" }

    static func bases(_ count: Int) -> String { count == 1 ? "One base" : count == 2 ? "Two bases" : "Three bases" }

    static func travel(_ travel: StayTravel) -> [String] {
        var lines: [String] = []
        if travel.knownMinutes > 0 { lines.append("\(duration(travel.knownMinutes)) of travel you typed") }
        if travel.estimatedMinutes > 0 {
            lines.append("About \(duration(travel.estimatedMinutes)) of travel, estimated from straight-line distances")
        }
        if travel.unknownLegs > 0 {
            lines.append(travel.unknownLegs == 1 ? "1 journey's time is unknown" : "\(travel.unknownLegs) journeys' times are unknown")
        }
        return lines
    }

    static func cost(_ cost: StayCost, locale: Locale = .current) -> [String] {
        var lines = cost.totals.map { "\(TripHubText.money($0.minor, $0.currency, locale: locale)) for \(nights($0.nights)), from your prices" }
        if cost.unpricedNights > 0 { lines.append("\(nights(cost.unpricedNights)) without a price") }
        return lines
    }

    static func unavailable(_ reason: String?) -> String {
        switch reason {
        case "tooFewNights": "The trip has too few nights."
        case "tooFewBases": "Add more places to stay to compare this."
        case "minNights": "The minimum nights you typed don't fit this."
        default: "The stays already booked don't allow this."
        }
    }

    static func why(_ reasons: [String]) -> String {
        let words = reasons.compactMap { reason -> String? in
            switch reason {
            case "onlyPossible": "the only one that works"
            case "lowestScore": "best balance overall"
            case "tieFewerStays": "as good with fewer moves"
            case "lessTravel": "less travel"
            case "fewerTransfers": "fewer changes of place"
            case "fewerUnknownLegs": "fewer unknown journeys"
            case "fewerLeftOut": "fits more of your activities"
            case "cheaper": "cheaper at your prices"
            case "fewerLongJourneys": "fewer journeys over your limit"
            case "lessWaiting": "less waiting to check in"
            default: nil
            }
        }
        return "Suggested: \(words.joined(separator: ", "))"
    }

    static func behind(_ reasons: [String]) -> String {
        let words = reasons.compactMap { reason -> String? in
            switch reason {
            case "moreTravel": "more travel"
            case "moreTransfers": "more changes of place"
            case "moreUnknownLegs": "more unknown journeys"
            case "moreLeftOut": "fits fewer of your activities"
            case "moreLongJourneys": "more journeys over your limit"
            case "moreWaiting": "more waiting to check in"
            case "dearer": "dearer at your prices"
            case "moreStays": "no better, with more moves"
            default: nil
            }
        }
        return "Ranked lower: \(words.joined(separator: ", "))"
    }

    static func leftOut(_ name: String, _ reason: String) -> String {
        let why = switch reason {
        case "openingHours": "open for less time than the visit"
        case "tooLong": "longer than a day of visits"
        case "outsideTrip": "its day isn't in the trip"
        default: "no room on the days"
        }
        return "Doesn't fit: \(name) (\(why))"
    }

    static func ruledOut(_ name: String, _ nights: Int) -> String {
        "\(name) isn't used: it needs at least \(Self.nights(nights)), more than the trip has."
    }

    /// The journeys over the limit, the waiting at changes of place and what nobody typed.
    static func checks(_ plan: StayPlan) -> [String] {
        var lines: [String] = []
        if plan.longJourneys > 0 {
            lines.append(plan.longJourneys == 1 ? "1 journey is over your limit" : "\(plan.longJourneys) journeys are over your limit")
        }
        if plan.waitingMinutes > 0 { lines.append("\(duration(plan.waitingMinutes)) between checking out and checking in") }
        let missing = plan.notChecked.compactMap { item -> String? in
            switch item {
            case "openingHours": "opening hours"
            case "minNights": "minimum stays"
            case "checkTimes": "check-in and check-out times"
            case "longJourney": "journey length"
            default: nil
            }
        }
        if !missing.isEmpty { lines.append("Not checked: \(missing.joined(separator: ", "))") }
        return lines
    }

    static func mode(_ word: String) -> String { word == "walk" ? "Walking" : word == "drive" ? "Car" : "Public transport" }

    /// "9:00" or "15.30" as typed, made "09:00" and "15:30"; nil when it isn't a time.
    static func clock(_ typed: String) -> String? {
        var text = typed.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ".", with: ":")
        if text.count == 4 { text = "0" + text }
        return StayPlanner.clock(text) == nil ? nil : text
    }

    static func refusal(_ reason: String?) -> String {
        switch reason {
        case "tooFewDays": "The trip needs at least two days, so there is a night to stay."
        case "daysNotConsecutive": "The trip's days have a gap. Give its stops dates that follow on."
        case "noPlaces": "Tick at least one activity that has a place."
        case "tooLarge": "This trip is too long to compare here: 30 nights at most."
        case "conflictingBookings": "Two stays already on the trip overlap."
        case "noTravelTimes": "There are no travel times between these places."
        case "noStays": "Choose an option first."
        case "baseMissing": "A chosen place to stay was removed. Compare again."
        case "outsideTrip": "The chosen nights are outside the trip's dates. Compare again."
        case "overlap": "The chosen nights overlap a stay already on the trip."
        default: "These places couldn't be compared."
        }
    }
}
