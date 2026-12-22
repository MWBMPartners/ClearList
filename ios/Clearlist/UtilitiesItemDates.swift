//
//  UtilitiesItemDates.swift
//  Clearlist
//
//  What an item's dates mean now (ClearList V2 A12): whether it has passed or expired, and exactly which reminders should
//  exist. Both are worked out each time and never stored, so every device agrees and nothing needs undoing. Pure. Android:
//  `core/features-logic` `ItemDates.kt`, the same answers on ClearlistTests/ItemDatesVectors.json.
//
//  How to call it:
//    ItemDates.state(facts, now:zone:)     .passed or .expired, with the date it rests on. Passed never means attended or done
//    ItemDates.reminders(item:…)           the whole set for one item. Make the phone match it: add what is missing, replace
//                                          one whose time differs, remove any other of this item's (`ItemDates.prefix(item:)`)
//  Call it again after an edit, a sync, a restart, a changed clock or zone, or a change of settings: the ids are the same, so
//  there is never a second copy. Remember the ids already delivered and don't add one again: after a zone change its time can
//  come round twice. `since` is when the reminders were accepted or the item's dates last changed, the later of the two.
//  Settings belong to one person and never go on a shared list.
//

import Foundation

/// A list's reminders, off until the person accepts them.
nonisolated struct ReminderSettings: Codable, Equatable, Sendable {
    var on = false
    /// `ItemFacts.DateRole` words. Only the first eight can remind.
    var roles = ItemDates.roles.map(\.rawValue)
    /// 0 to 365; at most five are used.
    var daysBefore = [1]
    /// "HH:MM" where the person is; anything else is 09:00.
    var time = "09:00"
    /// 0 to 2 more, each when half the time from the one before is left.
    var followUps = 0
    /// "HH:MM". A reminder due in the quiet hours comes when they end, or just before them if that would be too late.
    var quietFrom: String?
    var quietTo: String?

    init() {}

    /// A key that is missing keeps its default, so settings from another version still read.
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        on = try values.decodeIfPresent(Bool.self, forKey: .on) ?? on
        roles = try values.decodeIfPresent([String].self, forKey: .roles) ?? roles
        daysBefore = try values.decodeIfPresent([Int].self, forKey: .daysBefore) ?? daysBefore
        time = try values.decodeIfPresent(String.self, forKey: .time) ?? time
        followUps = try values.decodeIfPresent(Int.self, forKey: .followUps) ?? followUps
        quietFrom = try values.decodeIfPresent(String.self, forKey: .quietFrom)
        quietTo = try values.decodeIfPresent(String.self, forKey: .quietTo)
    }
}

/// One item's own choices. What is absent is as the list says.
nonisolated struct ReminderOverride: Codable, Equatable, Sendable {
    var on: Bool?
    var roles: [String]?
    var daysBefore: [Int]?
    var time: String?
    var followUps: Int?
}

nonisolated struct ItemReminder: Codable, Equatable, Sendable {
    /// The same for the same date and the same number of days before, whenever it is worked out.
    var id: String
    /// Seconds since 1970.
    var at: Int
    /// Which of the item's dates it is for, and which day: a repeat has many.
    var dateID: String
    var role: String
    var day: String
    /// before, followUp, or soon: the chosen time had gone but the date hasn't.
    var kind: String
    /// How many days before `day` it comes; absent for `soon`.
    var days: Int?
}

nonisolated struct DateState: Codable, Equatable, Sendable {
    /// open, passed or expired.
    var state: String
    /// The last of its dates, for passed and expired.
    var dateID: String?
}

nonisolated enum ItemDates {
    static let roles: [ItemFacts.DateRole] = [.starts, .ends, .bookBy, .cancelBy, .expires, .delivery, .renews, .serviceDue]
    /// The last moment counts for these, the first for the others.
    private static let deadlines: Set<ItemFacts.DateRole> = [.ends, .bookBy, .cancelBy, .expires]
    static let maxDaysBefore = 5
    /// An expiry whose first reminder is further off than this has none unless the person asks for it on the item itself.
    static let farExpiry = 366 * 86_400
    /// How many turns of a repeating date, the one under way among them, have reminders at once.
    static let turns = 3
    /// "Still time" isn't worth saying with less than this left.
    static let leastSoon = 3600

    static func prefix(item: String) -> String { "\(item)." }

    // MARK: - Passed

    /// Passed once every start, end, deadline and delivery that is printed, checked or the person's own is over. A renewal or a
    /// service that is late isn't over. A repeating date never is, and one with no year can't be said to be.
    static func state(_ facts: ItemFacts, now: Int, zone: TimeZone) -> DateState {
        let dates = relevant(facts).filter { $0.role != .renews && $0.role != .serviceDue }
        var last: (until: Int, date: ItemFacts.DateFact)?
        for date in dates {
            guard date.when.repeats == nil, let until = until(date, among: dates, zone), until <= now else { return .init(state: "open") }
            if last == nil || until > last!.until || (until == last!.until && date.role == .expires) { last = (until, date) }
        }
        guard let last else { return .init(state: "open") }
        return .init(state: last.date.role == .expires ? "expired" : "passed", dateID: last.date.id)
    }

    /// When the date a reminder is for is over (`day` is the reminder's own). nil once it is, and for what is done or
    /// cancelled: nothing may be said of it any more.
    static func end(dateID: String, day: String, facts: ItemFacts, now: Int, zone: TimeZone) -> Int? {
        let status = facts.status.flatMap { $0.basis?.isFirm ?? false ? $0.value : nil }
        let all = relevant(facts)
        guard status != .done, status != .cancelled, let date = all.first(where: { $0.id == dateID }) else { return nil }
        let rule = Rule(ReminderSettings(), nil, zone)
        for turn in occurrences(date, now: now, zone) {
            guard let until = until(turn.date, among: all, zone), until > now,
                  rule.slots(turn.date, until: until)?.day == day else { continue }
            return until
        }
        return nil
    }

    /// The dates that can be acted on. A run of days gives way to the one evening in it that the item has too.
    private static func relevant(_ facts: ItemFacts) -> [ItemFacts.DateFact] {
        let firm = facts.dates.filter { date in date.role.map(roles.contains) ?? false && date.basis?.isFirm ?? false }
        return firm.filter { run in
            guard let days = run.when.days, days.count > 1, run.when.end != nil else { return true }
            return !firm.contains { one in
                guard one.role == run.role, let inner = one.when.days else { return false }
                return inner.count < days.count && days.contains(inner.lowerBound) && days.contains(inner.upperBound)
            }
        }
    }

    /// When a date is over. A day lasts until the end of it where it is, or where the person is when the zone isn't known.
    private static func until(_ date: ItemFacts.DateFact, among dates: [ItemFacts.DateFact], _ zone: TimeZone) -> Int? {
        guard let last = date.when.last, let day = ItemFacts.When.day(last, last: true) else { return nil }
        let zone = own(date, zone)
        if let minute = last.minute {
            // How long something lasts isn't known from its start alone.
            let known = date.role != .starts || date.when.end != nil || dates.contains { other in
                guard other.role == .ends, let end = other.when.days else { return false }
                return end.upperBound >= day
            }
            if known { return instant(day, minute, zone) }
        }
        return instant(day + 1, 0, zone)
    }

    private static func own(_ date: ItemFacts.DateFact, _ zone: TimeZone) -> TimeZone {
        date.when.zone.flatMap(TimeZone.init(identifier:)) ?? zone
    }

    static func instant(_ day: Int, _ minute: Int, _ zone: TimeZone) -> Int {
        BookingShape.instant(day * 86_400 + minute * 60, zone)
    }

    /// The local day of an instant.
    static func localDay(_ at: Int, _ zone: TimeZone) -> Int {
        let local = at + zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(at)))
        return (local - (local % 86_400 + 86_400) % 86_400) / 86_400
    }

    // MARK: - Reminders

    /// Every reminder that should exist from `now` on, soonest first. Nothing for a closed item (ticked or crossed out), nor for
    /// one that is done or cancelled. Starts, ends, deadlines and dates to be somewhere are for doing something about. An expiry
    /// may only be printed there, so the list's settings alone don't make one of an expiry that says no more than its year, or
    /// whose reminder is over a year off (`farExpiry`): it gets one when it is nearer. Whether to offer reminders for an item
    /// is the same question: offer them when this has any with the settings on.
    static func reminders(item: String, facts: ItemFacts, settings: ReminderSettings, override: ReminderOverride? = nil,
                          closed: Bool = false, since: Int, now: Int, zone: TimeZone) -> [ItemReminder] {
        guard override?.on ?? settings.on, !closed else { return [] }
        let status = facts.status.flatMap { $0.basis?.isFirm ?? false ? $0.value : nil }
        guard status != .done, status != .cancelled else { return [] }
        let rule = Rule(settings, override, zone)
        let wanted = Set(override?.roles ?? settings.roles)
        let since = min(since, now)
        let isAsked = override?.on == true || override?.roles != nil
        // A date the reader wasn't sure can be acted on waits for the person: theirs to say it is right, or to ask for reminders.
        let all = relevant(facts).filter { isAsked || !$0.isAsk }
        var found: [(reminder: ItemReminder, until: Int)] = []
        var soon: (reminder: ItemReminder, until: Int)?
        for date in all {
            // What is booked needs no more reminding to book it.
            guard let role = date.role, wanted.contains(role.rawValue), !(role == .bookBy && status == .confirmed) else { continue }
            for turn in occurrences(date, now: now, zone) {
                guard let until = until(turn.date, among: all, zone), let slots = rule.slots(turn.date, until: until) else { continue }
                if role == .expires, !isAsked, turn.date.when.last?.month == nil || (slots.times.map(\.at).min() ?? now) - now > farExpiry { continue }
                func reminder(_ kind: String, _ days: Int?, _ at: Int) -> ItemReminder {
                    let name = days.map(String.init) ?? "soon"
                    return ItemReminder(id: "\(prefix(item: item))\(date.id).\(slots.day.filter { $0 != "-" }).\(name)", at: at,
                                        dateID: date.id, role: role.rawValue, day: slots.day, kind: kind, days: days)
                }
                for slot in slots.times where slot.at > now { found.append((reminder(slot.kind, slot.days, slot.at), until)) }
                // All of them had gone when this began, and it isn't over: one more, for the date that ends first.
                if turn.isFirst, !slots.times.contains(where: { $0.at > since }), until < soon?.until ?? .max,
                   let at = rule.soon(since: since, until: until) {
                    soon = (reminder("soon", nil, at), until)
                }
            }
        }
        if let soon, soon.reminder.at > now { found.append(soon) }
        found.sort { a, b in
            if a.reminder.at != b.reminder.at { return a.reminder.at < b.reminder.at }
            if a.until != b.until { return a.until < b.until }
            return a.reminder.id.utf8.lexicographicallyPrecedes(b.reminder.id.utf8)
        }
        // One item never speaks twice at once: the date that ends first is the one to say.
        var out: [ItemReminder] = []
        for (reminder, _) in found where out.last?.at != reminder.at { out.append(reminder) }
        return out
    }

    /// The settings in force, as numbers.
    private struct Rule {
        var days: [Int]
        var minute: Int
        var followUps: Int
        var quiet: (from: Int, to: Int)?
        var zone: TimeZone

        init(_ settings: ReminderSettings, _ override: ReminderOverride?, _ zone: TimeZone) {
            let asked = (override?.daysBefore ?? settings.daysBefore).filter { (0...365).contains($0) }
            days = Array(Set(asked).sorted(by: >).prefix(ItemDates.maxDaysBefore))
            minute = CivilDate.minutes(override?.time ?? settings.time) ?? 540
            followUps = min(max(override?.followUps ?? settings.followUps, 0), 2)
            if let from = settings.quietFrom.flatMap(CivilDate.minutes), let to = settings.quietTo.flatMap(CivilDate.minutes), from != to {
                quiet = (from, to)
            }
            self.zone = zone
        }

        struct Slots {
            /// The date's own day, "YYYY-MM-DD".
            var day: String
            var times: [(days: Int, at: Int, kind: String)]
        }

        /// Its times, all before the date itself. nil with none asked for, or a date too vague to count days back from.
        func slots(_ date: ItemFacts.DateFact, until: Int) -> Slots? {
            let deadline = ItemDates.deadlines.contains(date.role!)
            guard !days.isEmpty, let moment = deadline ? date.when.last : date.when.first, let day = ItemFacts.When.day(moment, last: deadline),
                  moment.day != nil || date.role == .expires else { return nil }
            var before = until, counted = day
            if let minute = moment.minute {
                before = ItemDates.instant(day, minute, ItemDates.own(date, zone))
                // The day it is where the person is.
                if date.when.zone != nil { counted = ItemDates.localDay(before, zone) }
            } else if !deadline {
                before = ItemDates.instant(day + 1, 0, ItemDates.own(date, zone))
            }
            var days = days
            if let repeats = date.when.repeats {
                // Not so early that it is about the time before.
                let length = repeats.every * ["day": 1, "week": 7, "month": 28, "year": 365][repeats.unit]!
                days = Array(Set(days.map { min($0, length - 1) })).sorted(by: >)
            }
            var times: [(days: Int, at: Int, kind: String)] = []
            func add(_ days: Int, _ kind: String) {
                // Its day's own time may be too late: then the day before.
                for days in [days, days + 1] {
                    guard let at = at(counted - days, before: before) else { continue }
                    if !times.contains(where: { $0.days == days || $0.at == at }) { times.append((days, at, kind)) }
                    return
                }
            }
            days.forEach { add($0, "before") }
            if var left = days.last {
                for _ in 0..<followUps where left > 0 {
                    left /= 2
                    add(left, "followUp")
                }
            }
            return Slots(day: CivilDate.text(day), times: times)
        }

        /// The chosen time on a day, moved out of the quiet hours; nil when that isn't before `limit`.
        func at(_ day: Int, before limit: Int) -> Int? {
            let plain = ItemDates.instant(day, minute, zone)
            guard isQuiet(minute), let quiet else { return plain < limit ? plain : nil }
            let after = ItemDates.instant(quiet.to > minute ? day : day + 1, quiet.to, zone)
            if after < limit { return after }
            let early = ItemDates.instant(quiet.from <= minute ? day : day - 1, quiet.from, zone) - 60
            return early < limit ? early : nil
        }

        func isQuiet(_ minute: Int) -> Bool {
            guard let quiet else { return false }
            return quiet.from < quiet.to ? (quiet.from..<quiet.to).contains(minute) : minute >= quiet.from || minute < quiet.to
        }

        /// The next chosen time after `since`; failing that, half way to the end if that is worth it and not in the quiet hours.
        func soon(since: Int, until: Int) -> Int? {
            guard until > since else { return nil }
            let today = ItemDates.localDay(since, zone)
            for day in (today - 1)...(today + 1) {
                if let at = at(day, before: until), at > since { return at }
            }
            guard until - since >= ItemDates.leastSoon else { return nil }
            let half = (since + (until - since) / 2) / 60 * 60
            let local = half + zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(half)))
            return isQuiet((local % 86_400 + 86_400) % 86_400 / 60) ? nil : half
        }
    }

    // MARK: - Repeats

    /// The date itself, or a repeating one's next turns that aren't over. A date with no year has turns only when it repeats
    /// every year, and then the year is no guess.
    private static func occurrences(_ date: ItemFacts.DateFact, now: Int, _ zone: TimeZone) -> [(date: ItemFacts.DateFact, isFirst: Bool)] {
        guard let first = date.when.first else { return [] }
        guard let repeats = date.when.repeats else { return first.year == nil ? [] : [(date, true)] }
        let today = localDay(now, zone)
        var when = date.when
        if first.exact == .dayNoYear {
            guard repeats.unit == "year", repeats.every == 1, let last = when.last else { return [] }
            // From a leap year, so 29 February is found again.
            let year = (Int(CivilDate.text(today).prefix(4))! - 1) / 4 * 4
            when.start = text(year, first.month!, first.day!, when.time.map { "T\($0)" })
            if when.end != nil || when.endTime != nil {
                let wraps = (last.month!, last.day!) < (first.month!, first.day!)
                let day = text(year + (wraps ? 1 : 0), last.month!, last.day!, nil)
                // "22:00 to 02:00" ends the next morning.
                let isLate = when.end == nil && when.endTime! <= when.time!
                when.end = (isLate ? CivilDate.text(CivilDate.day(day)! + 1) : day) + (when.endTime.map { "T\($0)" } ?? "")
            }
            (when.time, when.endTime) = (nil, nil)
        }
        guard let start = when.first, let startDay = start.day.flatMap({ CivilDate.day(start.year!, start.month!, $0) }) else { return [] }
        // Close to today without counting through every turn, then on to the first that isn't over.
        let length = repeats.every * ["day": 1, "week": 7, "month": 31, "year": 366][repeats.unit]!
        let span = (when.days?.count ?? 1) + 2
        var turn = max(0, (today - startDay - span) / length)
        var out: [(date: ItemFacts.DateFact, isFirst: Bool)] = []
        var tries = 0
        while out.count < turns, tries < 200 {
            tries += 1
            var next = date
            (next.when.time, next.when.endTime) = (nil, nil)
            guard let from = shifted(when.start, repeats, turn) else { break }
            next.when.start = from
            if let end = when.end {
                guard let to = shifted(end, repeats, turn) else { break }
                next.when.end = to
            }
            if let until = until(next, among: [], zone), until > now { out.append((next, turn == 0 && first.year != nil)) }
            turn += 1
        }
        return out
    }

    /// A written date moved on by `turn` repeats. The 31st of a month stays the last day of a shorter one.
    private static func shifted(_ text: String, _ repeats: ItemFacts.Repeats, _ turn: Int) -> String? {
        guard let m = ItemFacts.When.moment(text), let year = m.year, let month = m.month, let day = m.day else { return nil }
        let step = repeats.every * turn
        if repeats.unit == "day" || repeats.unit == "week" {
            guard let from = CivilDate.day(year, month, day) else { return nil }
            let to = CivilDate.text(from + step * (repeats.unit == "week" ? 7 : 1))
            return CivilDate.day(to) == nil ? nil : to + text.dropFirst(10)
        }
        let months = year * 12 + month - 1 + step * (repeats.unit == "year" ? 12 : 1)
        guard months / 12 <= 2100 else { return nil }
        return self.text(months / 12, months % 12 + 1, day, String(text.dropFirst(10)))
    }

    private static func text(_ year: Int, _ month: Int, _ day: Int, _ time: String?) -> String {
        func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }
        let digits = "000\(year)".suffix(4)
        return "\(digits)-\(two(month))-\(two(min(day, CivilDate.length(month, of: year))))\(time ?? "")"
    }
}
