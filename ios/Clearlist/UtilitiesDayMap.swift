//
//  UtilitiesDayMap.swift
//  Clearlist
//
//  The Day map's rules (holiday plan M9a, docs/plans/designs/M9a-now-next-map-optimise.md §3.2), pure and shared
//  with Android's `DayMap.kt` through DayMapVectors.json: which plans are pins and their numbers, the mode of the
//  leg into each pin, the next stop, the card's caption, and the Apple Maps and Google Maps links.
//

import Foundation

/// A plan reduced to what the map reads. `start` is whole seconds since 1970. Callers pass a day's plans in `DayOrder`.
nonisolated struct DayMapPlan: Equatable, Sendable {
    var id: String
    var name: String
    var point: TravelPoint?
    var start: Int?
    var checked: Bool
    var crossedOut: Bool
    var travelModeToNext: String?
}

nonisolated struct DayMapPin: Equatable, Sendable, Identifiable {
    var id: String
    var number: Int
    var name: String
    var point: TravelPoint
    var start: Int?
    var checked: Bool
    /// How you get to this pin: the previous pin's mode to the next stop, else the default (the first pin: the default).
    var modeIn: TravelMode
}

nonisolated enum DayMap {
    /// The day's placed, not crossed-out plans in the order given, numbered from 1. `modeIn` = the previous pin's
    /// `travelModeToNext` (else `defaultMode`); the first pin's is `defaultMode`.
    static func pins(_ plans: [DayMapPlan], defaultMode: TravelMode) -> [DayMapPin] {
        var pins: [DayMapPin] = []
        var mode = defaultMode
        for plan in plans where !plan.crossedOut {
            guard let point = plan.point else { continue }
            pins.append(DayMapPin(id: plan.id, number: pins.count + 1, name: plan.name, point: point, start: plan.start,
                                  checked: plan.checked, modeIn: mode))
            mode = TravelMode.effective(plan.travelModeToNext, fallback: defaultMode)
        }
        return pins
    }

    /// Plans that aren't crossed out and have no place.
    static func unplacedCount(_ plans: [DayMapPlan]) -> Int {
        plans.filter { !$0.crossedOut && $0.point == nil }.count
    }

    /// The map button shows when there is at least one pin.
    static func isAvailable(_ plans: [DayMapPlan]) -> Bool {
        plans.contains { !$0.crossedOut && $0.point != nil }
    }

    /// The next stop: on today (in the stop's zone), the first unchecked pin after the last pin whose start <= now,
    /// else the first unchecked pin, else the first pin. On another day: the first unchecked pin, else the first pin.
    static func nextStop(_ pins: [DayMapPin], isToday: Bool, now: Int) -> String? {
        var after = 0
        if isToday, let last = pins.lastIndex(where: { ($0.start ?? Int.max) <= now }) { after = last + 1 }
        let found = pins[after...].first { !$0.checked } ?? pins.first { !$0.checked } ?? pins.first
        return found?.id
    }

    /// "Next plan" (today and this is the next stop) or "Plan n of total": the pins are the day's plans, not the trip's stops.
    static func caption(_ pin: DayMapPin, pins: [DayMapPin], isToday: Bool, now: Int) -> String {
        if isToday, nextStop(pins, isToday: true, now: now) == pin.id { return "Next plan" }
        return "Plan \(pin.number) of \(pins.count)"
    }

    private static func coordinates(_ point: TravelPoint) -> String {
        String(format: "%.6f,%.6f", locale: Locale(identifier: "en_US_POSIX"), point.lat, point.lng)
    }

    /// From the current location (no saddr): https://maps.apple.com/?daddr=<lat>,<lng>&dirflg=<w|d|r> (6 dp, POSIX).
    static func appleMaps(to: TravelPoint, mode: TravelMode) -> URL? {
        let flag = ["walk": "w", "drive": "d", "transit": "r"][mode.rawValue] ?? "w"
        return URL(string: "https://maps.apple.com/?daddr=\(coordinates(to))&dirflg=\(flag)")
    }

    /// https://www.google.com/maps/dir/?api=1&destination=<lat>,<lng>&travelmode=<walking|driving|transit>
    static func googleMaps(to: TravelPoint, mode: TravelMode) -> URL? {
        let word = ["walk": "walking", "drive": "driving", "transit": "transit"][mode.rawValue] ?? "walking"
        return URL(string: "https://www.google.com/maps/dir/?api=1&destination=\(coordinates(to))&travelmode=\(word)")
    }
}

nonisolated enum DayMapText {
    /// "1 plan without a place isn't on the map." / "3 plans without a place aren't on the map."
    static func unplaced(_ count: Int) -> String {
        count == 1 ? "1 plan without a place isn't on the map." : "\(count) plans without a place aren't on the map."
    }

    /// A pin's and a row's spoken label: "Plan 2, Lunch".
    static func pinLabel(number: Int, text: String) -> String { "Plan \(number), \(text)" }

    static let emptyTitle = "No Places on This Day"
    static let emptyMessage = "Add a place to a plan to see it on the map."
}
