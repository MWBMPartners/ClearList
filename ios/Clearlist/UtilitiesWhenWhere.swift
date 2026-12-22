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

    private static func localDay(_ at: Int, _ zone: TimeZone) -> Int {
        let local = at + zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(at)))
        return (local - (local % 86_400 + 86_400) % 86_400) / 86_400
    }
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
