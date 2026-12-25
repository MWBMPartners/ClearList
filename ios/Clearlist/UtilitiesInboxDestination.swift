//
//  UtilitiesInboxDestination.swift
//  Clearlist
//
//  Choosing where a Smart Inbox item is saved (ClearList V2 phase 4; android/docs/API_CONTRACT.md §15,
//  docs/clearlist-v2/ARCHITECTURE.md A10), with no views and no models: the fields `inbox_state_v2` adds, the words
//  the review screen says, which one reason it shows, and the calendar entries an item would make.
//  Everything is read leniently: an unknown type, kind or field is ignored, never an error.
//

import Foundation

// MARK: - What the server adds

/// An import's `details`.
nonisolated struct InboxDetails: Equatable, Sendable {
    struct Fact: Equatable, Sendable { var plan: String?; var facts: BookingFacts }

    var type = "notSure"
    var subtype: String?
    var provider: String?
    /// Only a "From:" line says so, which anyone can write.
    var providerClaimed = false
    var cancelBy: String?
    var cancelByZoneAssumed = false
    /// When the message was sent (seconds since 1970), when it says.
    var sentAt: Int?
    var cancels = false
    var shapeInput: ShapeInput?
    var shapeResult: ShapeResult?
    var facts: [Fact] = []
    /// The item's printed words behind a suggestion, by action id and then field (`date`, `place`, `title`…).
    var quotes: [String: [String: String]] = [:]

    init() {}

    /// nil for an item read before the server kept details.
    init?(_ json: InboxJSON?) {
        guard json?.object != nil else { return nil }
        type = json?["type"]?.string ?? "notSure"
        subtype = json?["subtype"]?.string
        provider = json?["provider"]?.string
        providerClaimed = json?["provider_claimed"] == .bool(true)
        cancelBy = json?["cancel_by"]?.string
        cancelByZoneAssumed = json?["cancel_by_zone_assumed"] == .bool(true)
        sentAt = json?["sent_at"]?.string.flatMap(InboxPayloads.timestamp).map(TripTime.epoch)
        cancels = json?["cancels"] == .bool(true)
        shapeInput = Self.decode(ShapeInput.self, json?["shape"]?["input"])
        shapeResult = Self.decode(ShapeResult.self, json?["shape"]?["result"])
        facts = (json?["facts"]?.array ?? []).compactMap { row in
            Self.decode(BookingFacts.self, row).map { Fact(plan: row["plan"]?.string?.lowercased(), facts: $0) }
        }
        for row in json?["quotes"]?.array ?? [] {
            guard let action = row["action"]?.string?.lowercased(), let field = row["field"]?.string, let text = row["text"]?.string else { continue }
            quotes[action, default: [:]][field] = text
        }
    }

    private static func decode<T: Decodable>(_ type: T.Type, _ json: InboxJSON?) -> T? {
        guard let json, json.object != nil, let data = try? JSONEncoder().encode(json) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }
}

/// A choice that was handed back, and why.
nonisolated struct InboxAskedAgain: Equatable, Sendable {
    var destination: Destination
    var reason: String
}

extension InboxActionRow {
    private nonisolated static func destination(_ json: InboxJSON?) -> Destination? {
        guard json?.object != nil else { return nil }
        let destination = Destination(calendar: json?["calendar"] == .bool(true), kind: json?["kind"]?.string,
                                      id: json?["id"]?.string?.lowercased())
        return destination.calendar || destination.kind != nil ? destination : nil
    }

    /// What the person chose; nil until they have (or once it was handed back).
    nonisolated var chosen: Destination? { Self.destination(destination) }

    nonisolated var handedBack: InboxAskedAgain? {
        guard let choice = Self.destination(askedAgain), let reason = askedAgain?["reason"]?.string else { return nil }
        return InboxAskedAgain(destination: choice, reason: reason)
    }

    /// `saved`, `opened`, `cancelled` or nil.
    nonisolated var calendarOutcome: String? { destination?["calendar_outcome"]?.string }

    /// Whether an entry may be in the phone's calendar, which ClearList can't remove.
    nonisolated var calendarStays: Bool {
        if let flag = undo?["calendar_stays"] { return flag == .bool(true) }
        return chosen?.calendar == true && calendarOutcome != "cancelled"
    }

    /// What to file: the kind and payload the server says, else the action's own.
    nonisolated var applyKind: String { apply?["kind"]?.string ?? kind }
    nonisolated var applyPayload: InboxJSON { apply?["payload"]?.object == nil ? payload : apply!["payload"]! }

    /// The kinds a person chooses a destination for. The rest keep their own place (receipts, recipes, bills) or go
    /// where the booking already is.
    nonisolated var takesDestination: Bool {
        ["trip.add_plans", "list.add_link", "list.add_items", "item.save", "item.set_details"].contains(kind)
    }
    nonisolated var isDatedItem: Bool { kind == "trip.add_plans" }

    /// `applyPayload` as `trip.add_plans` reads it: `event.create`'s events are plans.
    nonisolated var plansPayload: InboxJSON { Self.asPlans(applyPayload) }

    nonisolated static func asPlans(_ payload: InboxJSON) -> InboxJSON {
        guard var object = payload.object, let events = object.removeValue(forKey: "events") else { return payload }
        object["plans"] = events
        if var ids = object["new_ids"]?.object {
            ids["plans"] = ids.removeValue(forKey: "events")
            object["new_ids"] = .object(ids)
        }
        return .object(object)
    }

    /// A correction made to the action's own payload, in the shape of `applyPayload` (§15.2).
    nonisolated func inApplyShape(_ corrected: InboxJSON) -> InboxJSON {
        guard applyKind == "event.create", var object = corrected.object, let plans = object.removeValue(forKey: "plans")
        else { return corrected }
        object["events"] = plans
        object["new_trip"] = nil
        if var ids = object["new_ids"]?.object {
            ids["events"] = ids.removeValue(forKey: "plans")
            ids["trip"] = nil
            object["new_ids"] = .object(ids)
        }
        return .object(object)
    }
}

// MARK: - Levels

/// How much ClearList does with one type of item (§15.5). A level is a limit, not a switch.
nonisolated struct InboxAutonomy: Equatable, Sendable, Identifiable {
    var type: String
    /// nil (not set), `ask`, `suggest` or `auto`.
    var level: String?
    var canFile: Bool
    var id: String { type }
}

// MARK: - Words

// OWNER REVIEW: every sentence in this file and in the destination screens.
nonisolated enum InboxDestinationText {
    static func typeLabel(_ type: String, subtype: String? = nil) -> String {
        switch subtype {
        case "flight": return "Flight"
        case "train": return "Train journey"
        case "coach": return "Coach journey"
        case "ferry": return "Ferry crossing"
        case "hotel": return "Hotel stay"
        case "carHire": return "Car hire"
        case "concert": return "Concert"
        case "theatre": return "Theatre"
        case "sport": return "Sport"
        case "cinema": return "Cinema"
        case "restaurant": return "Restaurant booking"
        case "appointment": return "Appointment"
        case "delivery": return "Delivery"
        case "invoice": return "Invoice"
        case "place": return "Place"
        default: break
        }
        switch type {
        case "travel": return "Travel booking"
        case "event": return "Event"
        case "appointment": return "Appointment"
        case "shopping": return "Shopping"
        case "receipt": return "Receipt"
        case "recipe": return "Recipe"
        case "link": return "Link"
        case "document": return "Document"
        default: return "Not sure what this is"
        }
    }

    private static let providers = [
        "easyjet": "easyJet", "british-airways": "British Airways", "ryanair": "Ryanair", "jet2": "Jet2",
        "trainline": "Trainline", "lner": "LNER", "avanti": "Avanti West Coast", "eurostar": "Eurostar",
        "national-express": "National Express", "flixbus": "FlixBus", "brittany-ferries": "Brittany Ferries",
        "po-ferries": "P&O Ferries", "booking-com": "Booking.com", "hotels-com": "Hotels.com", "airbnb": "Airbnb",
        "premier-inn": "Premier Inn", "travelodge": "Travelodge", "hertz": "Hertz", "europcar": "Europcar",
        "enterprise": "Enterprise", "ticketmaster": "Ticketmaster", "see-tickets": "See Tickets", "odeon": "Odeon",
        "vue": "Vue", "opentable": "OpenTable", "royal-mail": "Royal Mail", "evri": "Evri", "dpd": "DPD",
    ]

    static func providerName(_ code: String) -> String {
        providers[code] ?? code.split(separator: "-").map { $0.prefix(1).uppercased() + $0.dropFirst() }.joined(separator: " ")
    }

    /// Who it is from. A "From:" line is only a claim and says so.
    static func providerLine(_ details: InboxDetails) -> String? {
        guard let code = details.provider, !code.isEmpty else { return nil }
        let name = providerName(code)
        return details.providerClaimed ? "Says it is from \(name). ClearList can't check that." : "Shared from \(name)"
    }

    static func cancelByLine(_ details: InboxDetails) -> String? {
        guard let cancel = CancelBy(details.cancelBy), let day = InboxDestinationText.day(cancel.date) else { return nil }
        let when = cancel.time.map { "\(day) at \($0)" } ?? day
        return details.cancelByZoneAssumed ? "Cancel by \(when) (no time zone given, so taken as local time)"
            : "Cancel by \(when) (\(cancel.zone))"
    }

    /// "2027-03-05" as "5 Mar 2027", in any time zone.
    static func day(_ text: String) -> String? {
        guard let date = TripTime.noon(day: text, zone: .gmt) else { return nil }
        var style = Date.FormatStyle(date: .omitted, time: .omitted).day().month(.abbreviated).year()
        style.timeZone = .gmt
        return date.formatted(style.locale(Locale(identifier: "en_GB")))
    }

    /// Why a saved choice was handed back.
    static func askedAgain(_ reason: String) -> String {
        switch reason {
        case "gone": return "The place you chose isn't there any more. Choose again."
        case "archived": return "The place you chose is archived. Choose again."
        case "view_only": return "You can only view the place you chose. Choose again."
        case "wrong_kind": return "The place you chose has changed. Choose again."
        case "cancelled": return "Nothing was added to your calendar. Choose again when you like."
        default: return "That didn't save. Try again."
        }
    }

    /// Where something goes, in one line. `name` is the list, group, project or trip's.
    static func title(_ destination: Destination, name: String?, newTripName: String? = nil, newListName: String? = nil) -> String {
        var parts: [String] = []
        if destination.calendar { parts.append("Phone calendar") } // OWNER REVIEW.
        if destination.kind == "newTrip" {
            parts.append(newTripName.map { "New trip \u{201C}\($0)\u{201D}" } ?? "New trip")
        } else if destination.kind == "newList" {
            parts.append(newList(newListName))
        } else if destination.kind == "keep" {
            parts.append(name ?? "Kept for later") // OWNER REVIEW.
        } else if destination.kind != nil {
            parts.append(name ?? "A place not on this iPhone")
        }
        return parts.joined(separator: " and ")
    }

    // OWNER REVIEW.
    static func newList(_ name: String?) -> String { name.map { "New list \u{201C}\($0)\u{201D}" } ?? "New list" }
    static let noneFits = "None of your lists fit this."

    static func reason(_ suggestion: DestinationSuggestion, shape: ShapeResult?) -> String {
        switch suggestion.reason {
        case "learned":
            let count = suggestion.count ?? DestinationLearning.threshold
            return suggestion.by == "sender" ? "You saved the last \(count) from this sender here."
                : "You saved the last \(count) like this here."
        case "datesInTrip":
            return shape?.reason == "daysAndPlace" ? "The dates and the place match this trip." : "It falls within this trip's dates."
        case "newTrip":
            return shape?.reason == "multiDay" ? "It lasts more than a day and no trip covers it." : "No trip covers these dates."
        case "dated":
            return shape?.reason == "shortItem" ? "It's short and has a date, so it goes in your calendar." : "It has a date."
        case "nameMatch":
            return suggestion.field == "sender" ? "Its name matches who it is from."
                : suggestion.field == "place" ? "Its name matches the place." : "Its name matches the title."
        case "groupMatch": return "Its folder's name matches."
        case "typeMatch": return "Its name fits this kind of item."
        case "tripNearby": return "This trip is close to these dates."
        case "recent": return "You used it recently."
        case "pattern": return "The last \(suggestion.count ?? FilingPatterns.hint) like it went here: \((suggestion.words ?? []).joined(separator: ", "))." // OWNER REVIEW.
        // A thing of any kind (A12). OWNER REVIEW.
        case "startedHere": return "You started here."
        case "rule": return "Your rule."
        case "related": return "It belongs with something you saved here."
        case "purpose":
            return suggestion.field == "about" ? "It fits what ClearList learned this list is for." : "It fits what this list is for."
        case "fits": return suggestion.by == "well" ? "The reading says it fits this list." : "The reading says it may fit this list."
        case "means": return "It may fit: this list is about something like it."
        case "earlierBooking": return "An earlier part of this booking is on this trip."
        default: return "Suggested from the item."
        }
    }

    /// The one reason shown (A10): a rule the person wrote, what they usually choose, a rule the server learned, then
    /// whatever the suggestion itself rests on.
    static func oneReason(match: InboxJSON?, ruleNote: String?, suggestion: DestinationSuggestion?, shape: ShapeResult?) -> String? {
        let origin = match?["rule"]?["origin"]?.string
        if origin == "explicit", let ruleNote { return ruleNote }
        if suggestion?.reason == "learned" { return suggestion.map { reason($0, shape: shape) } }
        if origin == "learned", let ruleNote { return ruleNote }
        return suggestion.map { reason($0, shape: shape) }
    }

    static let calendarStays = "Undo can't remove a calendar entry. You can delete it in Calendar."
    static let calendarNotYet = "Not in your calendar yet."

    static func calendarStatus(_ outcome: String?) -> String {
        switch outcome {
        case "saved": return "Added to your calendar."
        case "opened": return "Your calendar was opened."
        default: return calendarNotYet
        }
    }

    /// Receipts and recipes are saved by themselves until "Always ask" is chosen for them (`InboxSelfFiling`).
    static func levelLabel(_ level: String?, type: String) -> String {
        switch level ?? (InboxSelfFiling.types.values.contains(type) ? "auto" : nil) {
        case "ask": return "Always ask"
        case "suggest": return "Suggest"
        case "auto": return "File by itself"
        default: return "Not set"
        }
    }

    // OWNER REVIEW: the first two sentences.
    static let levelsNote = "Receipts and recipes are saved in their own sections by themselves, unless you choose \u{201C}Always ask\u{201D}. Things you said yes to filing by themselves go to their list, unless their type is set to \u{201C}Always ask\u{201D} or \u{201C}Suggest\u{201D}. For the rest, a level is a limit, not a switch. \u{201C}File by itself\u{201D} only happens when automatic filing is on and every check passes. Events, table bookings, shared places, changes and cancellations always ask."
}

// MARK: - Calendar entries

nonisolated enum InboxCalendarEntries {
    /// One entry per booking the action files, from what the source printed (which keeps its own zone), else from the
    /// plan itself. An entry with no date is left out.
    static func drafts(_ action: InboxActionRow, details: InboxDetails?, deviceZone: TimeZone) -> [CalendarDraft] {
        let payload = action.plansPayload
        let ids = (payload["new_ids"]?["plans"]?.array ?? []).map { $0.string?.lowercased() }
        return (payload["plans"]?.array ?? []).enumerated().compactMap { index, plan in
            let id = index < ids.count ? ids[index] : nil
            let fact = details?.facts.first { $0.plan != nil && $0.plan == id }?.facts
            guard let entry = entry(plan, fact: fact, type: fact?.type ?? details?.subtype, deviceZone: deviceZone) else { return nil }
            return CalendarDraft.make(CalendarDraftInput(calendar: entry, deviceZone: deviceZone.identifier,
                                                         fallbackTitle: plan["title"]?.string))
        }
    }

    private static func entry(_ plan: InboxJSON, fact: BookingFacts?, type: String?, deviceZone: TimeZone) -> ShapeCalendar? {
        // The plan's title and place win over the source's: the person may have corrected them.
        let title = plan["title"]?.string ?? fact?.title
        let place = plan["place"]?.string ?? fact?.place
        var start = ShapeMoment(date: fact?.startDate, time: fact?.startTime, zone: fact?.startZone)
        var end = ShapeMoment(date: fact?.endDate, time: fact?.endTime, zone: fact?.endZone)
        if start.date == nil {
            start = moment(plan["starts_at"]?.string, day: plan["start_date"]?.string, deviceZone: deviceZone)
            end = moment(plan["ends_at"]?.string, day: plan["end_date"]?.string, deviceZone: deviceZone)
        }
        return BookingShape.classify(ShapeInput(type: type ?? "other", title: title, start: start, end: end,
                                                place: ShapePlace(name: place))).calendar
    }

    /// A plan's time as the device's clock reads that instant; a day alone stays a day, with no time made up.
    private static func moment(_ stamp: String?, day: String?, deviceZone: TimeZone) -> ShapeMoment {
        guard let stamp, let instant = InboxPayloads.timestamp(stamp) else { return ShapeMoment(date: day) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = deviceZone
        let parts = calendar.dateComponents([.hour, .minute], from: instant)
        return ShapeMoment(date: TripTime.localDate(instant, zone: deviceZone),
                           time: String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0), zone: deviceZone.identifier)
    }
}
