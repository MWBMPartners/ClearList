//
//  UtilitiesDateRange.swift
//  Clearlist
//
//  The range calendar's rules (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.3): two taps set a stop's or a
//  trip's days, and a month laid out in weeks. Days are local dates ("yyyy-MM-dd"), which order as strings. Pure, so
//  ClearlistTests/DateRangeTests.swift and Android's `DateRange.kt` pin the same answers.
//

import Foundation

nonisolated struct DateRangePick: Equatable {
    var first: String?
    var last: String?
    /// A range the app proposed and nobody has tapped yet (F5 §2, docs/plans/designs/F5-trip-setup.md): its first day
    /// is likely right, so a later day only moves its last day.
    var proposed: Bool

    init(first: String? = nil, last: String? = nil, proposed: Bool = false) {
        self.first = first
        self.last = last
        self.proposed = proposed
    }

    /// The pick after a tap on `day`. On an untouched proposal a later day than its first becomes the last day. Otherwise,
    /// with a whole range, or nothing, the tap starts a new range. With only a first day, a day before it becomes the new
    /// first day, and the same day or a later one becomes the last day.
    func tap(_ day: String) -> DateRangePick {
        if proposed, let first, day > first { return DateRangePick(first: first, last: day) }
        guard let first, last == nil else { return DateRangePick(first: day) }
        return day < first ? DateRangePick(first: day) : DateRangePick(first: first, last: day)
    }

    /// True while the first day is set and the last isn't: the caption says "Tap the last day".
    var awaitingLast: Bool { first != nil && last == nil }

    /// The first and last day to save: an unset last day is the first (one day). Nil with nothing picked.
    var saved: (first: String, last: String)? {
        guard let first else { return nil }
        guard let last, last > first else { return (first, first) }
        return (first, last)
    }

    /// Whether `day` is inside the saved range, ends included: the calendar fills these.
    func contains(_ day: String) -> Bool {
        guard let (first, last) = saved else { return false }
        return first <= day && day <= last
    }

    /// Whether a tap on `day` is offered. While the last day is awaited, a day more than `TripTime.dayLimit` days into
    /// the range isn't, because a stop reads at most that many days. Every other day is.
    func canTap(_ day: String) -> Bool {
        guard awaitingLast, let first, day > first else { return true }
        guard let (y1, m1, d1) = TripTime.parseDay(first) else { return true }
        guard let (y2, m2, d2) = TripTime.parseDay(day) else { return false }
        return TripTime.daysFromCivil(y2, m2, d2) - TripTime.daysFromCivil(y1, m1, d1) < TripTime.dayLimit
    }

    /// How many days the saved range spans, ends included; nil with nothing picked.
    var dayCount: Int? {
        guard let (first, last) = saved, let (y1, m1, d1) = TripTime.parseDay(first),
              let (y2, m2, d2) = TripTime.parseDay(last) else { return nil }
        return TripTime.daysFromCivil(y2, m2, d2) - TripTime.daysFromCivil(y1, m1, d1) + 1
    }
}

/// A trip's days shared between its places (F5 §1): the stops follow each other in order, each starting on the day the
/// one before ends (a travel day both share), and the last ends on the trip's last day.
nonisolated enum TripSplit {
    /// With `d` days and `count` places, each stop is `(d + count − 1) / count` days long, the earlier ones a day longer
    /// when that doesn't divide. Empty for no places or days that don't parse.
    static func ranges(first: String, last: String, count: Int) -> [(first: String, last: String)] {
        guard count > 0, let (y1, m1, d1) = TripTime.parseDay(first), let (y2, m2, d2) = TripTime.parseDay(last) else { return [] }
        let days = max(TripTime.daysFromCivil(y2, m2, d2) - TripTime.daysFromCivil(y1, m1, d1) + 1, 1)
        let total = days + count - 1
        var ranges: [(first: String, last: String)] = []
        var start = first
        for index in 0..<count {
            let length = total / count + (index < total % count ? 1 : 0)
            guard let end = TripTime.addingDays(length - 1, to: start) else { return [] }
            ranges.append((start, end))
            start = end
        }
        return ranges
    }

    /// F7 §1 (docs/plans/designs/F7-suggest-dont-decide.md): the shares when some places' days are the user's
    /// (`pinned[index]`). Those keep their days; each run of the others shares the days between its neighbours (from the
    /// pinned place before, else the trip's first day, to the pinned place after, else the trip's last day), as a trip's
    /// are shared. A run with no days between its neighbours gets the day it starts on. Empty when a day doesn't parse.
    static func ranges(first: String, last: String, count: Int,
                       pinned: [Int: (first: String, last: String)]) -> [(first: String, last: String)] {
        guard count > 0, TripTime.parseDay(first) != nil, TripTime.parseDay(last) != nil else { return [] }
        var result: [(first: String, last: String)] = []
        var index = 0
        while index < count {
            if let pin = pinned[index] {
                result.append(pin)
                index += 1
                continue
            }
            var end = index
            while end < count, pinned[end] == nil { end += 1 }
            let from = result.last?.last ?? first
            let to = max(end < count ? pinned[end]?.first ?? last : last, from)
            let shares = ranges(first: from, last: to, count: end - index)
            guard shares.count == end - index else { return [] }
            result += shares
            index = end
        }
        return result
    }
}

/// A month laid out for the range calendar. Weekdays are numbered as `Calendar` numbers them: 1 is Sunday, 2 Monday,
/// through 7 Saturday.
nonisolated enum CalendarMonth {
    /// `month` (1...12) of `year` as rows of 7 slots, each a day ("yyyy-MM-dd") or nil: blanks before the 1st, so it
    /// falls under its weekday when the week starts on `firstWeekday`, and after the last day, to fill the last row.
    static func weeks(year: Int, month: Int, firstWeekday: Int) -> [[String?]] {
        let blanks = ((weekday(year: year, month: month, day: 1) - firstWeekday) % 7 + 7) % 7
        var slots: [String?] = Array(repeating: nil, count: blanks)
        for day in 1...length(year: year, month: month) { slots.append(TripTime.dayString(year, month, day)) }
        while slots.count % 7 != 0 { slots.append(nil) }
        return stride(from: 0, to: slots.count, by: 7).map { Array(slots[$0..<($0 + 7)]) }
    }

    /// The year and month `months` after `year`-`month` (before, when negative).
    static func adding(_ months: Int, year: Int, month: Int) -> (year: Int, month: Int) {
        let index = year * 12 + (month - 1) + months
        return (TripTime.floorDiv(index, 12), index - TripTime.floorDiv(index, 12) * 12 + 1)
    }

    /// The weekday of a date, 1 (Sunday) to 7 (Saturday). 1 January 1970 was a Thursday (5).
    static func weekday(year: Int, month: Int, day: Int) -> Int {
        let days = TripTime.daysFromCivil(year, month, day)
        return ((days + 4) % 7 + 7) % 7 + 1
    }

    /// The number of days in `month` of `year` (Gregorian).
    static func length(year: Int, month: Int) -> Int {
        let next = adding(1, year: year, month: month)
        return TripTime.daysFromCivil(next.year, next.month, 1) - TripTime.daysFromCivil(year, month, 1)
    }

    /// The seven weekdays (1 = Sunday) in the order a week starting on `firstWeekday` shows them.
    static func weekdayOrder(firstWeekday: Int) -> [Int] {
        (0..<7).map { (firstWeekday - 1 + $0) % 7 + 1 }
    }
}
