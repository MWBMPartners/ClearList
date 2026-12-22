//
//  UtilitiesCancelByReminder.swift
//  Clearlist
//
//  When to remind someone before a booking's cancel-by date (ClearList V2 G1): 10:00 the day before in the deadline's
//  zone, else 09:00 on the day while that is still before the deadline, else not at all. A date with no time lasts the
//  whole day. Pure. Android ports it on ClearlistTests/CancelByReminderVectors.json.
//

import Foundation

nonisolated enum CancelByReminder {
    static let dayBeforeMinute = 10 * 60
    static let sameDayMinute = 9 * 60

    /// Seconds since 1970; nil when there is nothing left to remind of. `stored` is `StoredCancelBy.text`.
    static func fireAt(_ stored: String?, now: Int) -> Int? {
        guard let by = StoredCancelBy(stored)?.by, let zone = TimeZone(identifier: by.zone),
              let parts = TripTime.parseDay(by.date),
              let deadline = TripTime.instant(day: by.date, minute: by.time.flatMap(CancelBy.minute) ?? 24 * 60 - 1, zone: zone)
        else { return nil }
        let before = TripTime.civil(fromDays: TripTime.daysFromCivil(parts.0, parts.1, parts.2) - 1)
        let dayBefore = String(format: "%04d-%02d-%02d", before.0, before.1, before.2)
        return [(dayBefore, dayBeforeMinute), (by.date, sameDayMinute)].lazy
            .compactMap { day, minute in TripTime.instant(day: day, minute: minute, zone: zone).map(TripTime.epoch) }
            .first { $0 > now && $0 < TripTime.epoch(deadline) }
    }
}
