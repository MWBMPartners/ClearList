//
//  UtilitiesBookingPlan.swift
//  Clearlist
//
//  A trip's plan as `BookingChange` reads it, and what accepting a change does to it (V2 P7-3; ARCHITECTURE.md A11).
//  Pure: the plan goes in and the plan as it should read comes out; the writer stores it. Each accepted change names the
//  value it replaces: a field that no longer holds it was edited since, so it is kept and said so. Nothing here deletes.
//  Android: `core/features-logic` `BookingPlan.kt`, the same answers on ClearlistTests/BookingPlanVectors.json.
//

import Foundation

/// `list_items.cancel_by`: a `CancelBy`, then " assumed" when the message printed no zone and one was taken for it.
nonisolated struct StoredCancelBy: Equatable, Sendable {
    var by: CancelBy
    var zoneAssumed: Bool

    private static let mark = " assumed"

    init(_ by: CancelBy, zoneAssumed: Bool = false) {
        self.by = by
        self.zoneAssumed = zoneAssumed
    }

    /// Nil when there is none, or this app can't read it (a zone this device doesn't know).
    init?(_ stored: String?) {
        guard let stored else { return nil }
        let assumed = stored.hasSuffix(Self.mark)
        guard let by = CancelBy(assumed ? String(stored.dropLast(Self.mark.count)) : stored) else { return nil }
        self.init(by, zoneAssumed: assumed)
    }

    var text: String { by.text + (zoneAssumed ? Self.mark : "") }
}

/// What a confirmation said and when it was sent, for a booking the inbox didn't file. Kept on this person's devices only.
nonisolated struct BookingSaid: Codable, Equatable, Sendable {
    var facts: BookingFacts
    /// Seconds since 1970.
    var sentAt: Int?

    init(facts: BookingFacts, sentAt: Int?) {
        self.facts = facts
        self.sentAt = sentAt
    }

    init?(_ text: String?) {
        guard let data = text?.data(using: .utf8), let said = try? JSONDecoder().decode(Self.self, from: data) else { return nil }
        self = said
    }

    var text: String? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return (try? encoder.encode(self)).flatMap { String(data: $0, encoding: .utf8) }
    }
}

nonisolated struct BookedPlan: Codable, Equatable, Sendable {
    var name: String
    var day: String?
    /// Seconds since 1970, as `end`.
    var start: Int?
    var end: Int?
    /// The day it ends, when no time is known.
    var endDay: String?
    /// The end is another plan (a stay's check-out): it moves only when a change to it is accepted.
    var endIsOwnPlan: Bool?
    /// The notes are the person's, so an end day can't be written there.
    var hasNotes: Bool?
    var place: String?
    var bookingRef: String?
    var costMinor: Int?
    var currency: String?
    /// As stored (`StoredCancelBy.text`).
    var cancelBy: String?
}

nonisolated struct BookingPlanInput: Codable, Equatable, Sendable {
    var plan: BookedPlan
    /// The zone the trip shows the plan in.
    var zone: String
    var said: BookingFacts?
    var saidAt: Int?
    var captured: BookingFacts
    var capturedAt: Int?
    var cancelled: Bool?
    var cancels: Bool?
    /// The captured cancel-by date's zone was assumed.
    var zoneAssumed: Bool?
}

nonisolated struct BookingComparison: Codable, Equatable, Sendable {
    var result: BookingChangeResult
    /// A number the message has and the plan's name doesn't show: say it, as there is no field to put it in.
    var unplacedNumber: String?
}

nonisolated struct BookingEdit: Codable, Equatable, Sendable {
    var plan: BookedPlan
    /// Fields written.
    var applied: [String] = []
    /// Fields that already read as the message says.
    var already: [String] = []
    /// Fields left alone: edited since the preview, or the plan can't hold the value.
    var kept: [String] = []
    /// `end`, when the new start has no time and the plan's end needed one.
    var cleared: [String] = []
}

nonisolated enum BookingPlan {
    // MARK: Reading

    /// The plan as facts. Its times are read in the message's zones when it names them, so one instant reads alike on both
    /// sides. A plan has no number of its own: it is looked for in the name, by what the messages said it is.
    static func facts(_ input: BookingPlanInput) -> BookingFacts {
        let plan = input.plan
        var facts = BookingFacts(type: input.said?.type, provider: input.said?.provider, reference: plan.bookingRef, title: plan.name)
        facts.number = [input.said?.number, input.captured.number].lazy.compactMap { numberRange($0, in: plan.name) }.first.map { String(plan.name[$0]) }
        if let start = plan.start {
            let zone = zone(input.captured.startZone, input.zone)
            (facts.startDate, facts.startTime, facts.startZone) = (TripTime.localDate(epoch: start, zone: zone), clock(start, zone), zone.identifier)
        } else {
            facts.startDate = plan.day
        }
        if let end = plan.end {
            let zone = zone(input.captured.endZone, input.zone)
            (facts.endDate, facts.endTime, facts.endZone) = (TripTime.localDate(epoch: end, zone: zone), clock(end, zone), zone.identifier)
        } else {
            facts.endDate = plan.endDay
        }
        facts.place = plan.place
        facts.costMinor = plan.costMinor
        facts.currency = plan.currency
        facts.cancelBy = StoredCancelBy(plan.cancelBy)?.by.text
        return facts
    }

    /// `BookingChange.compare` for a plan.
    static func compare(_ input: BookingPlanInput) -> BookingComparison {
        let existing = facts(input)
        var captured = input.captured
        // Matching needs a number on both sides, so taking it off this one changes no verdict.
        if existing.number == nil { captured.number = nil }
        let result = BookingChange.compare(BookingChangeInput(
            existing: existing, lastSaid: input.said, existingAt: input.saidAt, cancelled: input.cancelled, captured: captured,
            capturedAt: input.capturedAt, cancels: input.cancels))
        let unplaced = result.verdict != "unrelated" && existing.number == nil ? input.captured.number : nil
        return BookingComparison(result: result, unplacedNumber: unplaced)
    }

    // MARK: Accepting

    /// The plan after the person accepted `changes` of `compare`'s, in whichever order they come.
    static func accept(_ changes: [BookingFieldChange], _ input: BookingPlanInput) -> BookingEdit {
        let now = facts(input)
        var edit = BookingEdit(plan: input.plan)
        for field in BookingChange.fields {
            guard let change = changes.first(where: { $0.field == field }) else { continue }
            let value = BookingChange.value(field, of: now)
            if value == change.new {
                edit.already.append(field)
            } else if value == change.old, write(change, input, to: &edit) {
                edit.applied.append(field)
            } else {
                edit.kept.append(field)
            }
        }
        if edit.applied.contains("end") { edit.cleared.removeAll() }
        return edit
    }

    /// False when the plan can't hold the value.
    private static func write(_ change: BookingFieldChange, _ input: BookingPlanInput, to edit: inout BookingEdit) -> Bool {
        switch change.field {
        case "number":
            guard let range = numberRange(change.old, in: edit.plan.name) else { return false }
            edit.plan.name.replaceSubrange(range, with: change.new)
        case "start":
            guard let moment = moment(change.new, zone(input.captured.startZone, input.zone)) else { return false }
            let ownEnd = input.plan.endIsOwnPlan == true
            if let start = moment.epoch {
                // A plan that moves keeps its length, unless its new end is accepted too.
                if !ownEnd, let old = edit.plan.start, let end = edit.plan.end { edit.plan.end = end + (start - old) }
                edit.plan.start = start
                edit.plan.day = TripTime.localDate(epoch: start, zone: zone(nil, input.zone))
            } else {
                edit.plan.start = nil
                edit.plan.day = moment.day
                if !ownEnd, edit.plan.end != nil {
                    edit.plan.end = nil
                    edit.cleared = ["end"]
                }
            }
        case "end":
            guard let moment = moment(change.new, zone(input.captured.endZone, input.zone)) else { return false }
            let ownEnd = input.plan.endIsOwnPlan == true
            if let end = moment.epoch {
                guard edit.plan.start.map({ end > $0 }) ?? ownEnd else { return false }
                edit.plan.end = end
                edit.plan.endDay = nil
            } else {
                guard edit.plan.day.map({ $0 < moment.day }) ?? false, ownEnd || edit.plan.hasNotes != true else { return false }
                edit.plan.end = nil
                edit.plan.endDay = moment.day
            }
        case "place":
            edit.plan.place = change.new
        case "cost":
            let parts = change.new.split(separator: " ")
            guard parts.count == 2, let minor = Int(parts[0]) else { return false }
            edit.plan.costMinor = minor
            edit.plan.currency = String(parts[1])
        case "cancelBy":
            guard let by = CancelBy(change.new) else { return false }
            edit.plan.cancelBy = StoredCancelBy(by, zoneAssumed: input.zoneAssumed == true).text
        default:
            return false
        }
        return true
    }

    // MARK: Parts

    private static func zone(_ name: String?, _ fallback: String) -> TimeZone {
        [name, fallback].lazy.compactMap { $0 }.filter(BookingShape.isZone).compactMap(TimeZone.init(identifier:)).first ?? .gmt
    }

    private static func clock(_ epoch: Int, _ zone: TimeZone) -> String {
        let minute = TripTime.minuteOfDay(epoch: epoch, zone: zone)
        func two(_ n: Int) -> String { (n < 10 ? "0" : "") + String(n) }
        return "\(two(minute / 60)):\(two(minute % 60))"
    }

    /// "date[ time[ zone]]", as `BookingChange` writes a start or an end.
    private static func moment(_ text: String, _ fallback: TimeZone) -> (day: String, epoch: Int?)? {
        let parts = text.split(separator: " ").map(String.init)
        guard let day = parts.first, TripTime.parseDay(day) != nil else { return nil }
        guard parts.count > 1 else { return (day, nil) }
        guard let minute = CancelBy.minute(parts[1]) else { return nil }
        let zone = parts.count > 2 && BookingShape.isZone(parts[2]) ? TimeZone(identifier: parts[2]) ?? fallback : fallback
        return TripTime.instant(day: day, minute: minute, zone: zone).map { (day, TripTime.epoch($0)) }
    }

    /// Where the name shows this number, however it is spaced ("BA 2490"). Three characters or more, one a digit, so that a
    /// date or a word isn't taken for one.
    private static func numberRange(_ number: String?, in name: String) -> Range<String.Index>? {
        guard let key = BookingChange.key(number), (3...10).contains(key.utf8.count),
              key.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) }), key.utf8.contains(where: { $0 < 58 }) else { return nil }
        let pattern = "(?<![A-Za-z0-9])" + key.map(String.init).joined(separator: "[ -]?") + "(?![A-Za-z0-9])"
        return name.range(of: pattern, options: [.regularExpression, .caseInsensitive])
    }
}
