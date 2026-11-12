//
//  UtilitiesTripDays.swift
//  Clearlist
//
//  Days and time for trips (holiday plan M5, docs/plans/designs/M5-trips.md §5): a stop's days come from its date
//  range in its time zone, a stop's dates are stored at local noon, a plan's time is a UTC instant shown in the
//  stop's zone. Pure Foundation, no models: it takes instants, local dates ("yyyy-MM-dd") and time zones.
//  Android: `core/features-logic` `TripTime.kt` (java.time), which gives the same answers on the shared vectors
//  (ClearlistTests/TripVectors.json).
//

import Foundation

nonisolated enum TripTime {
    /// A stop reads at most this many days (`ServerBounds` allows a 366-day span; a trip view stops here).
    static let dayLimit = 92

    // MARK: Instants and local time

    /// The zone's offset from UTC, in seconds, at `epoch` (whole seconds since 1970).
    static func offset(_ zone: TimeZone, at epoch: Int) -> Int {
        zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(epoch)))
    }

    /// Whole seconds since 1970 of `instant` (rounded down).
    static func epoch(_ instant: Date) -> Int { Int(instant.timeIntervalSince1970.rounded(.down)) }

    /// `yyyy-MM-dd` of the instant in the zone.
    static func localDate(_ instant: Date, zone: TimeZone) -> String { localDate(epoch: epoch(instant), zone: zone) }

    /// `yyyy-MM-dd` of `epoch` (seconds) in the zone.
    static func localDate(epoch: Int, zone: TimeZone) -> String {
        let local = epoch + offset(zone, at: epoch)
        let (y, m, d) = civil(fromDays: floorDiv(local, 86_400))
        return dayString(y, m, d)
    }

    /// Minutes since local midnight (0...1439) of the instant in the zone.
    static func minuteOfDay(_ instant: Date, zone: TimeZone) -> Int { minuteOfDay(epoch: epoch(instant), zone: zone) }

    static func minuteOfDay(epoch: Int, zone: TimeZone) -> Int {
        let local = epoch + offset(zone, at: epoch)
        return (local - floorDiv(local, 86_400) * 86_400) / 60
    }

    /// The instant of local `day` at `minute` (0...1439) in `zone`; nil when `day` isn't a real "yyyy-MM-dd" date.
    ///
    /// The wall time read as UTC is `naive`; `offA` is the zone's offset a day before it and `offB` a day after;
    /// the candidates are `naive - offA` and `naive - offB`, each valid when the zone's offset at it is the one
    /// used. Both valid and different (a repeated hour) takes the earlier; one valid takes it; none (a skipped
    /// hour) takes the first, which lands after the gap, shifted forward by its length. That is
    /// `ZonedDateTime.of(...)`'s rule, so both platforms agree (`Calendar.date(from:)` doesn't say what a gap does).
    static func instant(day: String, minute: Int, zone: TimeZone) -> Date? {
        guard let (y, m, d) = parseDay(day) else { return nil }
        let naive = daysFromCivil(y, m, d) * 86_400 + minute * 60
        let offA = offset(zone, at: naive - 86_400)
        let offB = offset(zone, at: naive + 86_400)
        let c1 = naive - offA
        let c2 = naive - offB
        let valid1 = offset(zone, at: c1) == offA
        let valid2 = offset(zone, at: c2) == offB
        let chosen: Int
        switch (valid1, valid2) {
        case (true, true): chosen = min(c1, c2)
        case (false, true): chosen = c2
        default: chosen = c1
        }
        return Date(timeIntervalSince1970: TimeInterval(chosen))
    }

    /// Local noon of `day` in `zone`: how a stop's first and last day are stored.
    static func noon(day: String, zone: TimeZone) -> Date? { instant(day: day, minute: 720, zone: zone) }

    // MARK: Days

    /// A stop's local days: `EventRange.days` from its start to its (effective) end in `zone`, at most `limit`;
    /// no start means no days (the stop's plans are Ideas).
    static func days(start: Date?, end: Date?, zone: TimeZone, limit: Int = dayLimit) -> [String] {
        guard let start else { return [] }
        return EventRange.days(start: start, end: end, in: zone, limit: limit)
    }

    /// A trip's days: the sorted union of every node's days (a trip without stops: the root's own).
    static func tripDays(_ nodeDays: [[String]]) -> [String] {
        Array(Set(nodeDays.flatMap { $0 })).sorted()
    }

    /// 1-based position of `day` counted from the first of `tripDays` by calendar arithmetic on the strings, so a
    /// clock change never shifts it. Nil without trip days or for a day that isn't a date.
    static func dayNumber(_ day: String, in tripDays: [String]) -> Int? {
        guard let first = tripDays.first, let a = parseDay(first), let b = parseDay(day) else { return nil }
        return daysFromCivil(b.0, b.1, b.2) - daysFromCivil(a.0, a.1, a.2) + 1
    }

    // MARK: Moving between days and zones

    /// `instant` on `toDay` at the same local time of day, read in `zone` and written in `zone2`.
    static func moveTime(_ instant: Date, from zone: TimeZone, toDay: String, in zone2: TimeZone) -> Date? {
        self.instant(day: toDay, minute: minuteOfDay(instant, zone: zone), zone: zone2)
    }

    /// The same local date and wall-clock time in another zone: what a stop's range noons and its timed plans
    /// become when the stop's place (and so its zone) is replaced.
    static func rezone(_ instant: Date, from zone: TimeZone, to zone2: TimeZone) -> Date? {
        self.instant(day: localDate(instant, zone: zone), minute: minuteOfDay(instant, zone: zone), zone: zone2)
    }

    // MARK: Calendar arithmetic (proleptic Gregorian, no Calendar)

    /// "yyyy-MM-dd" for a year, month and day (ASCII digits).
    static func dayString(_ y: Int, _ m: Int, _ d: Int) -> String { String(format: "%04d-%02d-%02d", y, m, d) }

    /// A real "yyyy-MM-dd" date's parts; nil otherwise.
    static func parseDay(_ day: String) -> (Int, Int, Int)? {
        let parts = day.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              parts.allSatisfy({ $0.utf8.allSatisfy { (48...57).contains($0) } }),
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]), (1...12).contains(m), d >= 1
        else { return nil }
        let (y2, m2, d2) = civil(fromDays: daysFromCivil(y, m, d))
        return (y2, m2, d2) == (y, m, d) ? (y, m, d) : nil
    }

    /// The day after `day` ("yyyy-MM-dd"), or nil when it isn't a date.
    static func addingDays(_ n: Int, to day: String) -> String? {
        guard let (y, m, d) = parseDay(day) else { return nil }
        let (y2, m2, d2) = civil(fromDays: daysFromCivil(y, m, d) + n)
        return dayString(y2, m2, d2)
    }

    /// Days since 1970-01-01 of a civil date (Howard Hinnant's algorithm).
    static func daysFromCivil(_ y0: Int, _ m: Int, _ d: Int) -> Int {
        let y = m <= 2 ? y0 - 1 : y0
        let era = floorDiv(y, 400)
        let yoe = y - era * 400
        let doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    static func civil(fromDays z0: Int) -> (Int, Int, Int) {
        let z = z0 + 719_468
        let era = floorDiv(z, 146_097)
        let doe = z - era * 146_097
        let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let d = doy - (153 * mp + 2) / 5 + 1
        let m = mp < 10 ? mp + 3 : mp - 9
        return (yoe + era * 400 + (m <= 2 ? 1 : 0), m, d)
    }

    static func floorDiv(_ a: Int, _ b: Int) -> Int {
        let q = a / b
        return (a % b != 0 && (a < 0) != (b < 0)) ? q - 1 : q
    }
}
