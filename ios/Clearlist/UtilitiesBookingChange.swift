//
//  UtilitiesBookingChange.swift
//  Clearlist
//
//  A booking already on a trip and a newly captured confirmation (V2 brief §2.8): the same booking, an amendment, a
//  cancellation, a repeat, or nothing to do with it. Pure: it reads only the structured fields it is given, parses no
//  free text, applies nothing and never deletes. Matching follows the inbox's `_shared/inbox/reconcile.ts`: an exact
//  reference first, the provider, number, day and place to corroborate it.
//  A change to a value the person edited (it no longer reads as the last confirmation said), or that may have been
//  edited, is to be asked about. A message older than the one already filed only fills blanks.
//  Android: `core/features-logic` `BookingChange.kt`, the same answers on ClearlistTests/BookingChangeVectors.json.
//

import Foundation

// MARK: - Cancel by

/// The last moment to cancel, only as the source states it: "2027-03-05 18:00 Europe/London", or without the time
/// when none is printed. Stored as that one string.
nonisolated struct CancelBy: Equatable, Sendable {
    var date: String
    var time: String?
    var zone: String

    nonisolated struct Mention: Codable, Equatable, Sendable {
        /// Whole days from today in the deadline's zone.
        var daysLeft: Int
        /// passed, today, soon (1 or 2 days), coming (3 to 7) or later.
        var level: String
    }

    static let soonDays = 2
    static let mentionDays = 7

    /// Nil unless the date is real, the time (if any) is HH:MM and the zone is a named one.
    init?(_ text: String?) {
        let parts = (text ?? "").unicodeScalars.split(separator: " ").map { String($0) }
        guard parts.count == 2 || parts.count == 3, TripTime.parseDay(parts[0]) != nil else { return nil }
        let zone = parts[parts.count - 1]
        guard BookingShape.isZone(zone) else { return nil }
        if parts.count == 3, Self.minute(parts[1]) == nil { return nil }
        date = parts[0]
        time = parts.count == 3 ? parts[1] : nil
        self.zone = zone
    }

    var text: String { [date, time, zone].compactMap { $0 }.joined(separator: " ") }

    func mention(now: Int) -> Mention {
        let zone = TimeZone(identifier: zone) ?? .gmt
        // A wrong clock can't overflow the arithmetic.
        let now = min(max(now, -100_000_000_000), 100_000_000_000)
        let today = TripTime.localDate(epoch: now, zone: zone)
        let daysLeft = Self.days(today, date)
        var passed = daysLeft < 0
        if let minute = time.flatMap(Self.minute), let deadline = TripTime.instant(day: date, minute: minute, zone: zone) {
            passed = now >= TripTime.epoch(deadline)
        }
        let level = passed ? "passed" : daysLeft == 0 ? "today" : daysLeft <= Self.soonDays ? "soon"
            : daysLeft <= Self.mentionDays ? "coming" : "later"
        return Mention(daysLeft: daysLeft, level: level)
    }

    /// Whether it is worth saying: not passed, and within a week.
    func isDue(now: Int) -> Bool { !["passed", "later"].contains(mention(now: now).level) }

    static func minute(_ time: String) -> Int? {
        let s = Array(time.utf8)
        guard s.count == 5, s[2] == UInt8(ascii: ":"), [0, 1, 3, 4].allSatisfy({ (48...57).contains(s[$0]) }) else { return nil }
        let hour = Int(s[0] - 48) * 10 + Int(s[1] - 48), minute = Int(s[3] - 48) * 10 + Int(s[4] - 48)
        return hour < 24 && minute < 60 ? hour * 60 + minute : nil
    }

    private static func days(_ from: String, _ to: String) -> Int {
        guard let a = TripTime.parseDay(from), let b = TripTime.parseDay(to) else { return 0 }
        return TripTime.daysFromCivil(b.0, b.1, b.2) - TripTime.daysFromCivil(a.0, a.1, a.2)
    }
}

// MARK: - Input and result

/// A booking as structured fields; every one may be missing. Dates are "yyyy-MM-dd", times "HH:MM" as printed.
nonisolated struct BookingFacts: Codable, Equatable, Sendable {
    var type: String?
    var provider: String?
    var reference: String?
    var number: String?
    var title: String?
    var startDate: String?
    var startTime: String?
    var startZone: String?
    var endDate: String?
    var endTime: String?
    var endZone: String?
    var place: String?
    var costMinor: Int?
    var currency: String?
    /// `CancelBy.text`, only when the source states one.
    var cancelBy: String?
}

nonisolated struct BookingChangeInput: Codable, Equatable, Sendable {
    /// The plan as it reads now.
    var existing: BookingFacts
    /// What the last confirmation filed on it said; nil when that wasn't kept, so hand edits can't be told apart.
    var lastSaid: BookingFacts?
    /// When that confirmation was sent (seconds since 1970).
    var existingAt: Int?
    /// The plan is already crossed out.
    var cancelled: Bool?
    var captured: BookingFacts
    var capturedAt: Int?
    /// The source says the booking is cancelled.
    var cancels: Bool?
}

nonisolated struct BookingFieldChange: Codable, Equatable, Sendable {
    /// number, start, end, place, cost or cancelBy.
    var field: String
    var old: String?
    var new: String
    /// yes, no or unknown: whether the person edited the value being replaced.
    var byHand: String
}

nonisolated struct BookingChangeResult: Codable, Equatable, Sendable {
    /// sameBooking (nothing to replace; blanks may be filled), amendment, cancellation, duplicate or unrelated.
    var verdict: String
    var reasons: [String]
    var changes: [BookingFieldChange]
    /// Ask before applying anything.
    var ask: Bool
}

// MARK: - The rules

nonisolated enum BookingChange {
    static let minReference = 5
    /// The fields a change can name, in the order they are compared.
    static let fields = ["number", "start", "end", "place", "cost", "cancelBy"]

    /// What `facts` holds for `field`, written as a change's `old` is.
    static func value(_ field: String, of facts: BookingFacts) -> String? {
        switch field {
        case "number": facts.number
        case "start": start(facts).text
        case "end": end(facts).text
        case "place": facts.place
        case "cost": cost(facts)
        case "cancelBy": CancelBy(facts.cancelBy)?.text
        default: nil
        }
    }

    static func compare(_ input: BookingChangeInput) -> BookingChangeResult {
        let old = input.existing, new = input.captured
        func result(_ verdict: String, _ reasons: [String], _ changes: [BookingFieldChange] = [], ask: Bool = false) -> BookingChangeResult {
            BookingChangeResult(verdict: verdict, reasons: reasons, changes: changes, ask: ask)
        }
        let (matched, why) = match(old, new)
        guard matched else { return result("unrelated", [why]) }
        var reasons = [why]
        let unsure = why == "uncorroborated"
        let stale = input.capturedAt.flatMap { sent in input.existingAt.map { sent < $0 } } ?? false
        if stale { reasons.append("olderMessage") }
        let cancelled = input.cancelled == true

        if input.cancels == true {
            if stale { return result("sameBooking", reasons) }
            if cancelled { return result("duplicate", reasons + ["alreadyCancelled"]) }
            return result("cancellation", reasons, ask: true)
        }

        if new.cancelBy != nil, CancelBy(new.cancelBy) == nil { reasons.append("cancelByIgnored") }
        var changes = differences(old, new, input.lastSaid)
        if stale { changes = changes.filter { $0.old == nil } }
        let revived = cancelled && !stale
        if revived { reasons.append("cancelledBefore") }
        let replaces = changes.contains { $0.old != nil }
        let ask = revived || (unsure && !changes.isEmpty) || changes.contains { $0.byHand != "no" }
        if replaces { return result("amendment", reasons, changes, ask: ask) }
        if changes.isEmpty, !stale, !cancelled { return result("duplicate", reasons) }
        return result("sameBooking", reasons, changes, ask: ask)
    }

    // MARK: Matching

    /// Letters and digits, upper case: "wt-71204" and "WT 71204" read the same. A letter keeps its marks, which tell
    /// "का" from "कि".
    static func key(_ text: String?) -> String? {
        var kept = String.UnicodeScalarView()
        var inWord = false
        for scalar in (text ?? "").uppercased().precomposedStringWithCanonicalMapping.unicodeScalars {
            switch scalar.properties.generalCategory {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter,
                 .decimalNumber, .letterNumber, .otherNumber:
                inWord = true
            case .nonspacingMark, .spacingMark, .enclosingMark:
                if !inWord { continue }
            default:
                inWord = false
                continue
            }
            kept.append(scalar)
        }
        return kept.isEmpty ? nil : String(kept)
    }

    private static func match(_ old: BookingFacts, _ new: BookingFacts) -> (Bool, String) {
        if let a = old.type, let b = new.type, a != b, a != "other", b != "other" { return (false, "kindConflict") }
        let providers = key(old.provider).flatMap { a in key(new.provider).map { (a, $0) } }
        // Literal: one name holds the other character for character, as Kotlin reads it.
        func holds(_ a: String, _ b: String) -> Bool { a.range(of: b, options: .literal) != nil }
        if let (a, b) = providers, !holds(a, b), !holds(b, a) { return (false, "providerConflict") }
        let numbers = key(old.number).flatMap { a in key(new.number).map { (a, $0) } }
        let sameNumber = numbers.map { $0.0 == $0.1 } ?? false
        let days = filled(old.startDate).flatMap { a in filled(new.startDate).map { (a, $0) } }
        let sameDay = days.map { $0.0 == $0.1 } ?? false
        let refs = [old.reference, new.reference].map { key($0).flatMap { $0.unicodeScalars.count >= minReference ? $0 : nil } }
        if let a = refs[0], let b = refs[1] {
            guard a == b else { return (false, "differentReference") }
            // One reference covers both legs of a return: another number on another day is the other leg.
            if numbers != nil, !sameNumber, days != nil, !sameDay { return (false, "otherLeg") }
            let samePlace = key(old.place) != nil && key(old.place) == key(new.place)
            return (true, providers != nil || sameNumber || sameDay || samePlace ? "sameReference" : "uncorroborated")
        }
        if sameNumber, sameDay { return (true, "sameNumberAndDay") }
        if key(old.title) != nil, key(old.title) == key(new.title), sameDay, filled(old.startTime) == filled(new.startTime) {
            return (true, "sameNameAndStart")
        }
        return (false, "noReference")
    }

    // MARK: Fields

    private struct Moment {
        var date: String?
        var time: String?
        var zone: String?

        var text: String? {
            let parts = [date, time, time == nil ? nil : zone].compactMap { $0 }
            return parts.isEmpty ? nil : parts.joined(separator: " ")
        }

        func reads(as other: Moment) -> Bool {
            date == other.date && time == other.time && (zone == nil || other.zone == nil || zone == other.zone)
        }
    }

    /// An empty field says nothing.
    private static func filled(_ text: String?) -> String? { text?.isEmpty == false ? text : nil }

    private static func start(_ f: BookingFacts) -> Moment {
        Moment(date: filled(f.startDate), time: filled(f.startTime), zone: filled(f.startZone))
    }
    private static func end(_ f: BookingFacts) -> Moment {
        Moment(date: filled(f.endDate), time: filled(f.endTime), zone: filled(f.endZone))
    }

    private static func cost(_ f: BookingFacts) -> String? {
        f.costMinor.map { minor in f.currency.flatMap { $0.isEmpty ? nil : "\(minor) \($0)" } ?? "\(minor)" }
    }

    private static func differences(_ old: BookingFacts, _ new: BookingFacts, _ said: BookingFacts?) -> [BookingFieldChange] {
        var changes: [BookingFieldChange] = []
        func add(_ field: String, _ was: String?, _ now: String, asSaid: Bool?) {
            let byHand = was == nil ? "no" : asSaid.map { $0 ? "no" : "yes" } ?? "unknown"
            changes.append(BookingFieldChange(field: field, old: was, new: now, byHand: byHand))
        }
        func text(_ field: String, _ read: (BookingFacts) -> String?, _ same: (String?) -> String?) {
            guard let value = read(new), same(value) != nil, same(value) != same(read(old)) else { return }
            add(field, read(old), value, asSaid: said.flatMap(read).map { same($0) == same(read(old)) })
        }
        /// A new cost needs its currency. An amount filed without one is still a value, not a blank to fill, unless it
        /// is the same amount now naming its currency.
        func money() {
            guard let minor = new.costMinor, new.currency?.isEmpty == false, let value = Self.cost(new), value != Self.cost(old) else { return }
            let was = old.currency?.isEmpty != false && old.costMinor == minor ? nil : Self.cost(old)
            add("cost", was, value, asSaid: said.flatMap(Self.cost).map { $0 == Self.cost(old) })
        }
        func moment(_ field: String, _ read: (BookingFacts) -> Moment) {
            let was = read(old), printed = read(new)
            let date = printed.date ?? was.date
            // A date that moved without a printed time keeps no old time.
            let next = Moment(date: date, time: printed.time ?? (date == was.date ? was.time : nil), zone: printed.zone ?? was.zone)
            guard let value = next.text, printed.date != nil || printed.time != nil, !next.reads(as: was) else { return }
            let before = said.map(read).flatMap { $0.text == nil ? nil : $0 }
            add(field, was.text, value, asSaid: before.map { $0.reads(as: was) })
        }
        text("number", { $0.number }, key)
        moment("start", start)
        moment("end", end)
        text("place", { $0.place }, key)
        money()
        text("cancelBy", { CancelBy($0.cancelBy)?.text }, { $0 })
        return changes
    }
}
