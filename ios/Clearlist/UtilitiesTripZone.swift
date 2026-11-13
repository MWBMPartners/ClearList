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

/// Keeps a snapshot of the phone's zone and takes a new one when the system says it changed. The snapshot is a
/// fixed zone (so a change is a change of value and the screens that read it redraw), read from
/// `.autoupdatingCurrent` (which follows the system, unlike the cached `TimeZone.current`).
@MainActor @Observable
final class DeviceZoneFollower {
    private(set) var zone: TimeZone
    /// How many times the zone changed (tests).
    private(set) var changes = 0
    @ObservationIgnored private let system: () -> TimeZone

    init(system: @escaping () -> TimeZone = { .autoupdatingCurrent }) {
        self.system = system
        zone = Self.snapshot(system())
    }

    /// Reads the system zone again; true when it changed.
    @discardableResult
    func refresh() -> Bool {
        let latest = Self.snapshot(system())
        guard latest != zone else { return false }
        zone = latest
        changes += 1
        return true
    }

    /// The zone as a fixed value: a system zone that is itself "autoupdating" would never compare unequal.
    static func snapshot(_ zone: TimeZone) -> TimeZone { TimeZone(identifier: zone.identifier) ?? zone }
}

/// Applied once on the trip screens (`TripNodeView`, `TripDayView`): injects `\.deviceZone` and takes the system's
/// zone again when it changes (`NSSystemTimeZoneDidChange`) and when the app becomes active, so a flight that lands
/// in another zone is followed without a restart.
struct FollowsDeviceZone: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @State private var follower: DeviceZoneFollower

    /// `system` is where the zone is read (tests pass their own; the app reads `.autoupdatingCurrent`).
    init(system: @escaping () -> TimeZone = { .autoupdatingCurrent }) {
        _follower = State(initialValue: DeviceZoneFollower(system: system))
    }

    func body(content: Content) -> some View {
        content
            .environment(\.deviceZone, follower.zone)
            .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in follower.refresh() }
            .onChange(of: scenePhase) { _, phase in if phase == .active { follower.refresh() } }
    }
}

extension TripTree {
    /// Whether the node has an own or inherited zone (`ownZone` up to the root); false for a trip with no place.
    static func hasZone(of node: ClearList, in lists: [ClearList]) -> Bool {
        let byID = index(lists)
        var current: ClearList? = node
        for _ in 0..<TripLayout.maxDepth {
            guard let list = current else { return false }
            if ownZone(of: list) != nil { return true }
            current = list.parentListID.flatMap { byID[$0] }
        }
        return false
    }
}

/// What a trip screen shows in the zone note's place (`trip-zone-note` or `trip-zone-none`).
nonisolated enum TripZoneBanner: Equatable, Sendable {
    /// The one line, and what VoiceOver reads instead.
    case note(text: String, spoken: String)
    /// "Times follow this phone's time zone."; `canAddPlace` shows the "Add a Place" button (the person can edit).
    case zoneless(canAddPlace: Bool)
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

    /// The zone note's place: the zone-less note when the node has no zone and a timed plan, else the note when the
    /// stop's zone differs from the phone's at the reference instant, else nothing.
    static func banner(stopZone: TimeZone, hasZone: Bool, timedPlanCount: Int, deviceZone: TimeZone, days: [String], now: Date,
                       canEdit: Bool, locale: Locale = .current) -> TripZoneBanner? {
        if showsZonelessNote(hasZone: hasZone, timedPlanCount: timedPlanCount) { return .zoneless(canAddPlace: canEdit) }
        guard hasZone, let text = note(stopZone: stopZone, deviceZone: deviceZone, days: days, now: now),
              let spoken = spokenNote(stopZone: stopZone, deviceZone: deviceZone, days: days, now: now, locale: locale)
        else { return nil }
        return .note(text: text, spoken: spoken)
    }

    static let zonelessText = "Times follow this phone's time zone."
    static let addPlaceText = "Add a Place"
}
