//
//  UtilitiesTripText.swift
//  Clearlist
//
//  The words and the small rules behind the trip screens (holiday plan M5, docs/plans/designs/M5-trips.md §6.3-6.5):
//  dates in words, plan and day labels for VoiceOver, the countdown's target, "Now and next", overlap and free-time
//  notes, the add bar's target, who sees the owner-only controls. Pure Foundation over value snapshots, so
//  ClearlistTests/TripViewModelTests.swift and Android's `TripText.kt` pin the same answers.
//  Dates are always read as Gregorian "yyyy-MM-dd" in UTC (they are local dates, not instants); only the display
//  follows the reader's locale.
//

import Foundation

// MARK: - Words

nonisolated enum TripText {
    /// A local date "yyyy-MM-dd" as a `Date` at UTC noon, for formatting its fields in the reader's locale.
    private static func utcNoon(_ day: String) -> Date? {
        guard let (y, m, d) = TripTime.parseDay(day) else { return nil }
        return Date(timeIntervalSince1970: TimeInterval(TripTime.daysFromCivil(y, m, d) * 86_400 + 43_200))
    }

    private static func style(_ locale: Locale) -> Date.FormatStyle {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        calendar.locale = locale
        return Date.FormatStyle(locale: locale, calendar: calendar, timeZone: TimeZone(identifier: "UTC") ?? .gmt)
    }

    private static func format(_ day: String, locale: Locale, _ build: (Date.FormatStyle) -> Date.FormatStyle) -> String {
        guard let date = utcNoon(day) else { return day }
        return date.formatted(build(style(locale)))
    }

    /// "Sun 2 Jun" (day headers).
    static func headerDate(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.weekday(.abbreviated).day().month(.abbreviated) }
    }

    /// "2 Jun" (the add bar's placeholder).
    static func shortDate(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.day().month(.abbreviated) }
    }

    /// "Sunday 2 June" (labels read aloud).
    static func longDate(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.weekday(.wide).day().month(.wide) }
    }

    /// "Sun" (a day chip).
    static func weekday(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.weekday(.abbreviated) }
    }

    /// "2" (a day chip), in the reader's digits.
    static func dayOfMonth(_ day: String, locale: Locale = .current) -> String {
        format(day, locale: locale) { $0.day() }
    }

    /// "Mon 1 – Tue 9 Jun": the first day without its month when both are in one month, the whole of each
    /// otherwise (with the year when the years differ); one day reads "Mon 1 Jun".
    static func dayRange(first: String, last: String?, locale: Locale = .current) -> String {
        guard let last, last > first else { return headerDate(first, locale: locale) }
        guard let (y1, m1, _) = TripTime.parseDay(first), let (y2, m2, _) = TripTime.parseDay(last) else { return first }
        if y1 != y2 {
            let withYear: (String) -> String = { day in
                format(day, locale: locale) { $0.weekday(.abbreviated).day().month(.abbreviated).year() }
            }
            return "\(withYear(first)) – \(withYear(last))"
        }
        if m1 == m2 {
            let start = format(first, locale: locale) { $0.weekday(.abbreviated).day() }
            return "\(start) – \(headerDate(last, locale: locale))"
        }
        return "\(headerDate(first, locale: locale)) – \(headerDate(last, locale: locale))"
    }

    /// "10:30" in the zone (12 or 24 hour from the locale).
    static func time(_ instant: Date, zone: TimeZone, locale: Locale = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        calendar.locale = locale
        return instant.formatted(Date.FormatStyle(locale: locale, calendar: calendar, timeZone: zone).hour().minute())
    }

    /// "1 h 30 min", "45 min", "2 h".
    static func duration(minutes: Int) -> String {
        let h = minutes / 60, m = minutes % 60
        if h > 0 && m > 0 { return "\(h) h \(m) min" }
        if h > 0 { return "\(h) h" }
        return "\(m) min"
    }

    /// "12 plans", "1 plan", "No plans yet".
    static func planCount(_ n: Int) -> String {
        n == 0 ? "No plans yet" : String(AttributedString(localized: "^[\(n) plan](inflect: true)").characters)
    }

    /// "2 stops", "1 stop".
    static func stopCount(_ n: Int) -> String { String(AttributedString(localized: "^[\(n) stop](inflect: true)").characters) }

    /// "4 days", "1 day": the range calendar's count (F2 §4.3).
    static func dayCount(_ n: Int) -> String { String(AttributedString(localized: "^[\(n) day](inflect: true)").characters) }

    /// "June 2026": the range calendar's month (F2 §4.3).
    static func monthTitle(year: Int, month: Int, locale: Locale = .current) -> String {
        format(TripTime.dayString(year, month, 1), locale: locale) { $0.month(.wide).year() }
    }

    /// "Plan Colosseum on Tue 16 Jun": an idea suggestion chip's label (F2 §3.2).
    static func planIdeaOn(name: String, day: String, locale: Locale = .current) -> String {
        "Plan \(name) on \(headerDate(day, locale: locale))"
    }

    /// "Day 2 · Sun 2 Jun".
    static func dayTitle(number: Int, day: String, locale: Locale = .current) -> String {
        "Day \(number) · \(headerDate(day, locale: locale))"
    }

    /// One day's weather as the views know it: the condition's name ("Clear"), its symbol and the high.
    struct DayWeather: Equatable {
        var conditionName: String
        var symbol: String
        var high: String
    }

    /// "Sunday 2 June, Clear, high 22°" (a chip's label): the weather part only when known.
    static func dayLabel(_ day: String, weather: DayWeather?, locale: Locale = .current) -> String {
        var label = longDate(day, locale: locale)
        if let weather { label += ", \(weather.conditionName), high \(weather.high)" }
        return label
    }

    /// "Day 2, Sunday 2 June, Clear, high 22°" (a header's label).
    static func dayHeaderLabel(number: Int, day: String, weather: DayWeather?, locale: Locale = .current) -> String {
        "Day \(number), \(dayLabel(day, weather: weather, locale: locale))"
    }

    /// "10:30–12:00", "10:30 · 1 h 30 min", "10:30"; nil for an untimed plan.
    static func planTime(start: Date?, end: Date?, durationMinutes: Int?, zone: TimeZone, locale: Locale = .current) -> String? {
        guard let start else { return nil }
        let from = time(start, zone: zone, locale: locale)
        if let end { return "\(from)–\(time(end, zone: zone, locale: locale))" }
        if let durationMinutes { return "\(from) · \(duration(minutes: durationMinutes))" }
        return from
    }

    /// The secondary line: place name, "Ref ABC123" and the cost, joined with " · "; nil when none.
    static func planDetails(placeName: String?, bookingRef: String?, costMinor: Int?, currency: String?,
                            locale: Locale = .current) -> String? {
        var parts: [String] = []
        if let placeName, !placeName.isEmpty { parts.append(placeName) }
        if let bookingRef, !bookingRef.isEmpty { parts.append("Ref \(bookingRef)") }
        if let cost = cost(costMinor, currency, locale: locale) { parts.append(cost) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    static func cost(_ minor: Int?, _ currency: String?, locale: Locale = .current) -> String? {
        guard let minor, let currency, !currency.isEmpty else { return nil }
        return MinorUnits.text(Int64(minor), code: currency, locale: locale)
    }

    /// A plan read aloud: "10:30 to 12:00, British Museum, Great Russell Street, booking ABC123, £24.00", then
    /// ", done" or ", crossed out". A duration reads "10:30, 1 h 30 min".
    static func planLabel(name: String, start: Date?, end: Date?, durationMinutes: Int?, zone: TimeZone, placeName: String?,
                          bookingRef: String?, costMinor: Int?, currency: String?, isChecked: Bool, isCrossedOut: Bool,
                          locale: Locale = .current) -> String {
        var parts: [String] = []
        if let start {
            let from = time(start, zone: zone, locale: locale)
            if let end { parts.append("\(from) to \(time(end, zone: zone, locale: locale))") }
            else if let durationMinutes { parts.append(from); parts.append(duration(minutes: durationMinutes)) }
            else { parts.append(from) }
        }
        parts.append(name)
        if let placeName, !placeName.isEmpty, placeName != name { parts.append(placeName) }
        if let bookingRef, !bookingRef.isEmpty { parts.append("booking \(bookingRef)") }
        if let cost = cost(costMinor, currency, locale: locale) { parts.append(cost) }
        if isChecked { parts.append("done") } else if isCrossedOut { parts.append("crossed out") }
        return parts.joined(separator: ", ")
    }

    /// "09:30 your time": a plan's start on the device's clock, only when the stop's zone differs from the device's
    /// at that moment (the "your time" hint); nil otherwise.
    static func yourTime(_ instant: Date, stopZone: TimeZone, deviceZone: TimeZone, locale: Locale = .current) -> String? {
        guard stopZone.secondsFromGMT(for: instant) != deviceZone.secondsFromGMT(for: instant) else { return nil }
        return "\(time(instant, zone: deviceZone, locale: locale)) your time"
    }
}

// MARK: - Countdown, now and next

/// What the overview's flip clock counts down to (§6.3).
nonisolated enum TripCountdown {
    /// The earliest timed plan on the trip's first day, else local midnight of that day in `zone`; nil without days.
    static func target(firstDay: String?, startsOnFirstDay: [Date], zone: TimeZone) -> Date? {
        guard let firstDay else { return nil }
        if let first = startsOnFirstDay.min() { return first }
        return TripTime.instant(day: firstDay, minute: 0, zone: zone)
    }

    enum Phase: Equatable {
        case before(Date)
        /// Day n of total.
        case during(day: Int, of: Int)
        case after
    }

    /// Before departure the clock; during the trip "Day n of total"; after it nothing. `target` is the clock's
    /// time, `days` the trip's days and `today` the local date in the first node's zone.
    static func phase(target: Date?, days: [String], today: String, now: Date) -> Phase {
        guard let target, let first = days.first, let last = days.last else { return .after }
        if now < target && today <= first { return .before(target) }
        if today > last { return .after }
        if today < first { return .before(target) }
        let number = TripTime.dayNumber(today, in: days) ?? (days.firstIndex(where: { $0 >= today }).map { $0 + 1 } ?? days.count)
        return .during(day: number, of: days.count)
    }
}

/// One timed plan, for "Now and next".
nonisolated struct TimedPlan: Equatable {
    var id: String
    var name: String
    var start: Date?
    /// `planEnd`: the end, else start + duration, else the start.
    var end: Date?
    var crossedOut: Bool = false
}

nonisolated enum TripNowNext {
    struct Result: Equatable {
        /// The plan under way: `start ≤ now < end` (zero-length plans are never now).
        var current: TimedPlan?
        /// The first plan starting after now.
        var next: TimedPlan?
    }

    static func compute(_ plans: [TimedPlan], now: Date) -> Result {
        let timed = plans.filter { $0.start != nil && !$0.crossedOut }
        let current = timed
            .filter { plan in
                guard let start = plan.start, let end = plan.end else { return false }
                return start <= now && now < end
            }
            .min { ($0.start ?? .distantFuture, $0.id) < ($1.start ?? .distantFuture, $1.id) }
        let next = timed
            .filter { ($0.start ?? .distantPast) > now }
            .min { ($0.start ?? .distantFuture, $0.id) < ($1.start ?? .distantFuture, $1.id) }
        return Result(current: current, next: next)
    }

    /// "Now · Tower of London · until 12:00".
    static func nowLine(_ plan: TimedPlan, zone: TimeZone, locale: Locale = .current) -> String? {
        guard let end = plan.end else { return nil }
        return "Now · \(plan.name) · until \(TripText.time(end, zone: zone, locale: locale))"
    }

    /// "Next · Dinner · 19:00".
    static func nextLine(_ plan: TimedPlan, zone: TimeZone, locale: Locale = .current) -> String? {
        guard let start = plan.start else { return nil }
        return "Next · \(plan.name) · \(TripText.time(start, zone: zone, locale: locale))"
    }

    /// The day's map pin (`DayMap.pins`) of the "Next" plan, for the card's Directions (F4 §2); nil when nothing is next or
    /// it has no place. Ids are compared without case: a `TimedPlan`'s is `uuidString`, a pin's lowercase.
    static func directions(_ result: Result, pins: [DayMapPin]) -> DayMapPin? {
        guard let next = result.next?.id.lowercased() else { return nil }
        return pins.first { $0.id.lowercased() == next }
    }
}

// MARK: - Day rows

/// A plan on a day as the Day screen's rows read it.
nonisolated struct DayRowPlan: Equatable {
    var id: String
    var name: String
    var start: Int?
    var end: Int?
    var crossedOut: Bool = false
}

nonisolated enum TripDayRows {
    /// "Overlaps \(previous name)" per plan id: a timed plan that starts before the previous timed, not crossed-out
    /// plan (in day order) ends. `plans` are in day order (`DayOrder`).
    static func overlaps(_ plans: [DayRowPlan]) -> [String: String] {
        overlapping(plans).mapValues { "Overlaps \($0)" }
    }

    /// The name of the plan each overlapping plan runs into, by the later plan's id.
    static func overlapping(_ plans: [DayRowPlan]) -> [String: String] {
        var result: [String: String] = [:]
        var previous: DayRowPlan?
        for plan in plans where plan.start != nil && !plan.crossedOut {
            if let previous, let end = previous.end ?? previous.start, let start = plan.start, start < end {
                result[plan.id] = previous.name
            }
            previous = plan
        }
        return result
    }

    /// The free time ≥ 15 minutes between consecutive timed, not crossed-out plans: the earlier plan's id and the
    /// minutes. `plans` are in day order.
    static func freeTime(_ plans: [DayRowPlan]) -> [String: Int] {
        var result: [String: Int] = [:]
        var previous: DayRowPlan?
        for plan in plans where plan.start != nil && !plan.crossedOut {
            if let previous, let end = previous.end ?? previous.start, let start = plan.start, start - end >= 15 * 60 {
                result[previous.id] = (start - end) / 60
            }
            previous = plan
        }
        return result
    }
}

// MARK: - Add bar, access

nonisolated enum TripAddBar {
    /// Where a submitted plan goes: the selected day, or Ideas while Ideas is at the top or the stop has no days.
    static func targetDay(selected: String?, days: [String], ideasAtTop: Bool) -> String? {
        guard !ideasAtTop, !days.isEmpty else { return nil }
        if let selected, days.contains(selected) { return selected }
        return days.first
    }

    /// "Add a plan to 2 Jun…" or "Add an idea…".
    static func placeholder(selected: String?, days: [String], ideasAtTop: Bool, locale: Locale = .current) -> String {
        guard let day = targetDay(selected: selected, days: days, ideasAtTop: ideasAtTop) else { return "Add an idea…" }
        return "Add a plan to \(TripText.shortDate(day, locale: locale))…"
    }
}

/// What a stop's screen shows (F1 §1): the Ideas, one day, or the whole itinerary.
nonisolated enum StopAgendaSelection: Hashable {
    case ideas
    case day(String)
    case all

    /// The selection a stop's screen opens on: today (in the stop's zone) if it is one of the days, else the first day.
    /// Nil when the stop has no days (no strip, no selection).
    static func opening(days: [String], today: String) -> StopAgendaSelection? {
        guard let first = days.first else { return nil }
        return .day(days.contains(today) ? today : first)
    }

    /// `selection` kept while it still exists; a vanished day applies the opening rule again, and no days leaves none.
    static func reconciled(_ selection: StopAgendaSelection?, days: [String], today: String) -> StopAgendaSelection? {
        guard !days.isEmpty else { return nil }
        switch selection {
        case .ideas?, .all?: return selection
        case .day(let day)? where days.contains(day): return selection
        default: return opening(days: days, today: today)
        }
    }
}

extension TripAddBar {
    /// Where the bar's plan goes for a selection: the day, Ideas, or (All) today's rule with the day in view.
    static func targetDay(selection: StopAgendaSelection?, days: [String], dayInView: String?, ideasAtTop: Bool) -> String? {
        switch selection {
        case .day(let day)? where days.contains(day): return day
        case .day?, .ideas?: return nil
        case .all?, nil: return targetDay(selected: dayInView, days: days, ideasAtTop: ideasAtTop)
        }
    }

    static func placeholder(selection: StopAgendaSelection?, days: [String], dayInView: String?, ideasAtTop: Bool,
                            locale: Locale = .current) -> String {
        guard let day = targetDay(selection: selection, days: days, dayInView: dayInView, ideasAtTop: ideasAtTop) else {
            return "Add an idea…"
        }
        return "Add a plan to \(TripText.shortDate(day, locale: locale))…"
    }
}

/// What this person may do on a trip: owners (and personal trips) shape it and add stops; editors and owners change
/// plans; viewers only read.
nonisolated struct TripAccess: Equatable {
    var canShape: Bool
    var canEdit: Bool

    init(canShape: Bool, canEdit: Bool) {
        self.canShape = canShape
        self.canEdit = canEdit
    }

    init(isShared: Bool, role: String?) {
        let owner = !isShared || role == "owner"
        canShape = owner
        canEdit = !isShared || owner || role == "editor" || role == "member"
    }

    var showsAddStop: Bool { canShape }
    var showsOwnerOnlyNote: Bool { !canShape }
    var showsStopMenu: Bool { canShape }
    var allowsDrag: Bool { canEdit }
    var showsAddBar: Bool { canEdit }
}

/// The drag payload for a plan: a plain string, so no custom type is declared (Info.plist doesn't change).
nonisolated enum PlanDrag {
    static let prefix = "clearlist-plan:"
    static func payload(_ id: UUID) -> String { prefix + id.uuidString.lowercased() }
    static func plan(in payload: String) -> UUID? {
        guard payload.hasPrefix(prefix) else { return nil }
        return UUID(uuidString: String(payload.dropFirst(prefix.count)))
    }
}

/// Features that exist in the code but aren't switched on yet.
nonisolated enum TripFeatures {
    /// M9's map button on the Day screen (on since M9a).
    static let dayMap = true
}
