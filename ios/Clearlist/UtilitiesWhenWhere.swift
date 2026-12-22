//
//  UtilitiesWhenWhere.swift
//  Clearlist
//
//  The rules around an item's dates and the place a photo was taken (ClearList V2 A12, UNI-05 and UNI-06) that aren't in
//  `ItemDates` or `PlaceMatch`: which of an item's reminders this phone should really set, and what may be kept about
//  where a photo was taken. Pure. Android: `core/features-logic` `WhenWhere.kt`, on ClearlistTests/WhenWhereVectors.json.
//

import Foundation

nonisolated enum ReminderPlan {
    /// Entries older than this are forgotten.
    static let ledgerDays = 400

    /// What a change of dates, or of reminders being accepted, is told apart by. The same for the same dates on every run.
    static func mark(_ facts: ItemFacts, on: Bool) -> String {
        let dates = facts.dates.map { date in
            [date.id, date.role?.rawValue ?? "", date.when.start, date.when.end ?? "", date.when.zone ?? "",
             date.when.repeats.map { "\($0.every)\($0.unit)" } ?? "", date.basis?.rawValue ?? ""].joined(separator: ",")
        }
        return ([on ? "on" : "off"] + dates.sorted()).joined(separator: ";")
    }

    /// An item's reminders without the ones the phone already gives: a booking's own cancel-by reminder stands for every
    /// cancel-by date, and nothing is said on a day the item's due (or cancel-by) reminder already speaks.
    static func without(_ reminders: [ItemReminder], others: [Int], hasCancelBy: Bool, zone: TimeZone) -> [ItemReminder] {
        let days = Set(others.map { localDay($0, zone) })
        return reminders.filter { !(hasCancelBy && $0.role == ItemFacts.DateRole.cancelBy.rawValue) && !days.contains(localDay($0.at, zone)) }
    }

    /// Without those already delivered: a changed zone or time of day can bring the same reminder round again.
    static func undelivered(_ reminders: [ItemReminder], ledger: [String: Int], now: Int) -> [ItemReminder] {
        reminders.filter { reminder in ledger[reminder.id].map { $0 > now } ?? true }
    }

    /// The ledger after a sweep: what has been delivered, and what is now pending. What was pending and no longer is, is gone.
    static func ledger(_ old: [String: Int], scheduled: [String: Int], now: Int) -> [String: Int] {
        old.filter { $0.value <= now && $0.value > now - ledgerDays * 86_400 }.merging(scheduled) { kept, _ in kept }
    }

    // MARK: Snooze and dismiss

    /// The same date on the same day: a reminder's id without its last part.
    static func stem(_ id: String) -> Substring { id.lastIndex(of: ".").map { id[..<$0] } ?? id[...] }

    /// What the person has asked of one item's reminders. A snoozed one comes once at its new time and nothing else for
    /// that date before it; a dismissed one doesn't come, and neither do its follow-ups. `end` answers when the snoozed
    /// date is over (`ItemDates.end`), nil when it is, or when the item is ticked.
    static func held(_ reminders: [ItemReminder], hold: ReminderHold, end: Int?, now: Int) -> [ItemReminder] {
        var out = reminders
        var snoozed: ItemReminder?
        if let snooze = hold.snooze, let end, snooze.at > now, snooze.at < end {
            out.removeAll { stem($0.id) == stem(snooze.id) && $0.at <= snooze.at }
            snoozed = snooze
        }
        if let snoozed { out.append(snoozed) }
        // A follow-up belongs to the reminder before it: a later "days before" one in between keeps it.
        out.removeAll { reminder in
            hold.dismissed[reminder.id] != nil || reminder.kind == "followUp" && hold.dismissed.contains { id, at in
                stem(id) == stem(reminder.id) && at <= reminder.at && !reminders.contains {
                    $0.kind == "before" && stem($0.id) == stem(reminder.id) && $0.at > at && $0.at <= reminder.at
                }
            }
        }
        return out.sorted { ($0.at, $0.id) < ($1.at, $1.id) }
    }

    static func dismissing(_ reminder: ItemReminder, in hold: ReminderHold) -> ReminderHold {
        // A snooze stays, so that what it replaced doesn't come back.
        var hold = hold
        hold.dismissed[reminder.id] = reminder.at
        return hold
    }

    /// `reminder` again at `at`, once.
    static func snoozing(_ reminder: ItemReminder, item: String, until at: Int, in hold: ReminderHold) -> ReminderHold {
        var hold = hold
        let day = reminder.day.filter { $0 != "-" }
        hold.snooze = ItemReminder(id: "\(ItemDates.prefix(item: item))\(reminder.dateID).\(day).snooze\(at)", at: at,
                                   dateID: reminder.dateID, role: reminder.role, day: reminder.day, kind: "snooze", days: nil)
        return hold
    }

    /// The times "remind me again" can mean now, soonest first: only those before the date is over and outside the quiet
    /// hours. Evening is 18:00; tomorrow and next week are at the reminder's own time.
    static func snoozeChoices(now: Int, end: Int, time: String, quietFrom: String?, quietTo: String?,
                              zone: TimeZone) -> [(choice: SnoozeChoice, at: Int)] {
        let today = ItemDates.localDay(now, zone)
        let minute = CivilDate.minutes(time) ?? 540
        let hour = (now + 3600 + 59) / 60 * 60
        let all: [(SnoozeChoice, Int)] = [
            (.hour, hour), (.evening, ItemDates.instant(today, 18 * 60, zone)),
            (.tomorrow, ItemDates.instant(today + 1, minute, zone)), (.week, ItemDates.instant(today + 7, minute, zone)),
        ]
        func quiet(_ at: Int) -> Bool {
            guard let from = quietFrom.flatMap(CivilDate.minutes), let to = quietTo.flatMap(CivilDate.minutes), from != to
            else { return false }
            let local = at + zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(at)))
            let minute = (local % 86_400 + 86_400) % 86_400 / 60
            return from < to ? (from..<to).contains(minute) : minute >= from || minute < to
        }
        var out: [(choice: SnoozeChoice, at: Int)] = []
        for (choice, at) in all where at >= hour && at < end && !quiet(at) && !out.contains(where: { $0.at == at }) {
            out.append((choice, at))
        }
        return out
    }

    /// The time for a choice tapped on a notification, which may be old: the one asked, else a sooner one, never a later.
    static func snoozeTime(_ asked: SnoozeChoice, among choices: [(choice: SnoozeChoice, at: Int)]) -> Int? {
        let order = SnoozeChoice.allCases
        let limit = order.firstIndex(of: asked)!
        return choices.last { order.firstIndex(of: $0.choice)! <= limit }?.at
    }

    /// The reminder that will come next: the item's own date reminders, its due one and its cancel-by one.
    static func next(dated: [Int], others: [Int], now: Int) -> Int? { (dated + others).filter { $0 > now }.min() }

    private static func localDay(_ at: Int, _ zone: TimeZone) -> Int {
        let local = at + zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(at)))
        return (local - (local % 86_400 + 86_400) % 86_400) / 86_400
    }
}

nonisolated enum SnoozeChoice: String, Codable, CaseIterable, Sendable {
    case hour, evening, tomorrow, week
}

/// One item's snoozed and dismissed reminders. Forgotten when its dates change (`mark`).
nonisolated struct ReminderHold: Codable, Equatable, Sendable {
    var mark = ""
    var snooze: ItemReminder?
    /// Reminder id to the second it was for.
    var dismissed: [String: Int] = [:]

    var isEmpty: Bool { snooze == nil && dismissed.isEmpty }
}

/// Where a photo was taken: kept on the phone, shown with how exact it is, and never taken for where the thing is.
nonisolated enum CapturePlace {
    /// A position this far out names a region, not a place to remember.
    static let maxAccuracy = 10_000.0

    /// A fix worth keeping: a real position, taken with the photo.
    static func usable(_ fix: PlaceMatch.Fix, takenAt: Int) -> Bool {
        abs(fix.lat) <= 90 && abs(fix.lon) <= 180 && (fix.lat != 0 || fix.lon != 0) && fix.accuracy > 0
            && fix.accuracy <= maxAccuracy && abs(takenAt - fix.at) <= PlaceMatch.maxAge
    }

    static func taken(_ facts: ItemFacts) -> ItemFacts.Place? { facts.places.first { $0.role == .taken } }

    /// `facts` with where the photo was taken, five decimals (about a metre) and whole metres. Unchanged when it has one
    /// already or has no room.
    static func adding(_ fix: PlaceMatch.Fix, to facts: ItemFacts) -> ItemFacts {
        guard taken(facts) == nil else { return facts }
        let place = ItemFacts.Place(id: "", role: .taken, lat: degrees(fix.lat), lon: degrees(fix.lon),
                                    accuracy: String(Int(fix.accuracy.rounded(.up))))
        return facts.setPlace(place) ?? facts
    }

    static func degrees(_ value: Double) -> String {
        let scaled = Int((abs(value) * 100_000).rounded())
        let fraction = String(100_000 + scaled % 100_000).dropFirst()
        return "\(value < 0 && scaled != 0 ? "-" : "")\(scaled / 100_000).\(fraction)"
    }

    static func fix(_ place: ItemFacts.Place) -> PlaceMatch.Fix? {
        guard let lat = place.lat.flatMap(Double.init), let lon = place.lon.flatMap(Double.init) else { return nil }
        // Kept without its time: the match then offers places and never says it is sure.
        return PlaceMatch.Fix(lat: lat, lon: lon, accuracy: place.accuracy.flatMap(Double.init) ?? 0, at: 0)
    }

    /// The only words a place search is sent: the name the item gives for a place, else the item's own name.
    static func searchName(_ facts: ItemFacts, title: String) -> String? {
        let named = facts.places.first { $0.role != .taken && $0.name?.isEmpty == false }?.name
        let name = (named ?? title).trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? nil : String(name.prefix(80))
    }

    /// Whether the place the item shows is already one with a position.
    static func isPlaced(_ facts: ItemFacts) -> Bool { facts.places.contains { $0.role != .taken && $0.lat != nil } }

    /// Words about something at a time of its own: a poster may hang somewhere else.
    static func isPoster(_ facts: ItemFacts) -> Bool {
        facts.look == .event || facts.dates.contains { $0.role == .starts || $0.role == .ends }
    }

    /// The place the person chose from a search, in place of a nameless one of the same role.
    static func choosing(name: String, address: String?, lat: Double, lon: Double, maps: String?, in facts: ItemFacts) -> ItemFacts? {
        let held = facts.places.first { $0.role != .taken && $0.lat == nil }
        let place = ItemFacts.Place(id: held?.id ?? "", role: held?.role ?? .shows, name: name, address: address,
                                    lat: degrees(lat), lon: degrees(lon), maps: maps)
        return facts.setPlace(id: held?.id, place)
    }
}
