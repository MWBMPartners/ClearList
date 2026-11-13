//
//  UtilitiesTripZone.swift
//  Clearlist
//
//  Time zones on trip screens (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §3.3-3.4): the
//  device zone as an environment value that follows the system, and `TripZoneText`, the pure words of the trip-wide
//  zone note ("Tokyo time (GMT+9) · 8 h ahead of you"), its spoken form and the Item Details footer. The strings
//  are literals, as `TripText.yourTime` is. Android: `core/features-logic` `TripZone.kt` gives the same answers
//  (ClearlistTests/TripZoneTests.swift pins them).
//

import Foundation
import SwiftUI

extension EnvironmentValues {
    /// The phone's current zone. `.autoupdatingCurrent` follows a change of the system zone; `TimeZone.current` is
    /// cached for the life of the process. The trip screens' `FollowsDeviceZone` modifier (T7a) redraws on a change.
    @Entry var deviceZone: TimeZone = .autoupdatingCurrent
}

nonisolated enum TripZoneText {
    /// `GMT` for 0; else `GMT+9`, `GMT-3`, `GMT+5:30`, `GMT+12:45` (ASCII sign, hours without a leading zero,
    /// `:mm` when the minutes aren't 0; seconds are ignored).
    static func gmt(offsetSeconds: Int) -> String {
        let minutes = abs(offsetSeconds) / 60
        guard minutes > 0 else { return "GMT" }
        let hours = minutes / 60, rest = minutes % 60
        return "GMT" + (offsetSeconds < 0 ? "-" : "+") + String(hours) + (rest == 0 ? "" : ":" + (rest < 10 ? "0" : "") + String(rest))
    }

    /// The city of a zone id: nil for ids without `/` and for `Etc/...`; else the last component with `_` as a
    /// space (`America/Argentina/Buenos_Aires` -> `Buenos Aires`).
    static func city(_ zoneID: String) -> String? {
        guard zoneID.contains("/"), !zoneID.hasPrefix("Etc/"),
              let last = zoneID.split(separator: "/", omittingEmptySubsequences: false).last, !last.isEmpty
        else { return nil }
        return last.replacingOccurrences(of: "_", with: " ")
    }

    /// `"<city> time (<gmt>)"`, or the GMT text alone when the zone has no city.
    static func label(_ zone: TimeZone, at instant: Date) -> String {
        let gmtText = gmt(offsetSeconds: zone.secondsFromGMT(for: instant))
        return city(zone.identifier).map { "\($0) time (\(gmtText))" } ?? gmtText
    }

    /// The moment the note's difference is read at: `now` when the stop has no days or today (in `zone`) is one of
    /// them; noon of the first day when today is before them; noon of the last when after. A trip viewed in
    /// November about June reads June's offsets, not November's.
    static func referenceInstant(days: [String], zone: TimeZone, now: Date) -> Date {
        guard let first = days.first, let last = days.last else { return now }
        let today = TripTime.localDate(now, zone: zone)
        if today < first { return TripTime.noon(day: first, zone: zone) ?? now }
        if today > last { return TripTime.noon(day: last, zone: zone) ?? now }
        return now
    }

    /// Stop offset minus device offset, in seconds, at the reference instant.
    private static func difference(stopZone: TimeZone, deviceZone: TimeZone, at instant: Date) -> Int {
        stopZone.secondsFromGMT(for: instant) - deviceZone.secondsFromGMT(for: instant)
    }

    /// `"Tokyo time (GMT+9) · 8 h ahead of you"` (or `behind you`); nil when the offsets are the same.
    static func note(stopZone: TimeZone, deviceZone: TimeZone, days: [String], now: Date) -> String? {
        let at = referenceInstant(days: days, zone: stopZone, now: now)
        let d = difference(stopZone: stopZone, deviceZone: deviceZone, at: at)
        guard d != 0 else { return nil }
        return "\(label(stopZone, at: at)) · \(TripText.duration(minutes: abs(d) / 60)) \(d > 0 ? "ahead of" : "behind") you"
    }

    /// `"Times are Tokyo time, 8 hours ahead of you"`; `"Times are GMT+9, …"` without a city. nil when the same.
    static func spokenNote(stopZone: TimeZone, deviceZone: TimeZone, days: [String], now: Date, locale: Locale = .current) -> String? {
        let at = referenceInstant(days: days, zone: stopZone, now: now)
        let d = difference(stopZone: stopZone, deviceZone: deviceZone, at: at)
        guard d != 0 else { return nil }
        let name = city(stopZone.identifier).map { "\($0) time" } ?? gmt(offsetSeconds: stopZone.secondsFromGMT(for: at))
        return "Times are \(name), \(TravelText.spoken(minutes: abs(d) / 60, locale: locale)) \(d > 0 ? "ahead of" : "behind") you"
    }

    /// Item Details' footer: `"Times are Tokyo time (GMT+9)."`, plus `" Starts at 09:30 your time."` when a start is
    /// set; nil when `note` is nil.
    static func planFooter(stopZone: TimeZone, deviceZone: TimeZone, start: Date?, days: [String], now: Date,
                           locale: Locale = .current) -> String? {
        let at = referenceInstant(days: days, zone: stopZone, now: now)
        guard difference(stopZone: stopZone, deviceZone: deviceZone, at: at) != 0 else { return nil }
        var footer = "Times are \(label(stopZone, at: at))."
        if let start { footer += " Starts at \(TripText.time(start, zone: deviceZone, locale: locale)) your time." }
        return footer
    }

    /// Whether the zone-less note ("Times follow this phone's time zone.") replaces the zone note: the node has no
    /// own or inherited zone and at least one timed plan.
    static func showsZonelessNote(hasZone: Bool, timedPlanCount: Int) -> Bool { !hasZone && timedPlanCount > 0 }

    static let zonelessText = "Times follow this phone's time zone."
    static let addPlaceText = "Add a Place"
}
