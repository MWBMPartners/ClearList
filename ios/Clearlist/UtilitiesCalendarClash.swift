//
//  UtilitiesCalendarClash.swift
//  Clearlist
//
//  What the calendar already holds at the time of a thing about to be added (ClearList V2; ARCHITECTURE A9). Android
//  runs the same rule, on ClearlistTests/CalendarClashVectors.json.
//
//  • Already there: the same name (spaces, marks and capitals aside) and the same start; an all-day thing, the same
//    first day (its start is that day's midnight, as an all-day event's is). A thing with no name is never already
//    there. Two such events: the first by id.
//  • Clash: a timed event overlaps a timed thing. Touching ends don't count. An event with no length counts from the
//    thing's start up to, not at, its end.
//  • Ignored: cancelled and declined events; for clashes also events shown as free, all-day ones, and timed ones of
//    24 hours or longer. An all-day thing clashes with nothing.
//  • At most three clashes: the earliest first, then by name, then by id.
//
//  Foundation only: times are seconds since 1970, an end is the first moment after. No clock, no calendar.
//

import Foundation

nonisolated struct CalendarClashDraft: Codable, Equatable, Sendable {
    var title: String
    var start: Int
    var end: Int
    var allDay: Bool
}

nonisolated struct CalendarClashEvent: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var start: Int
    var end: Int
    var allDay: Bool
    var busy: Bool
    var declined: Bool
    var cancelled: Bool
}

nonisolated struct CalendarClashResult: Equatable, Sendable {
    var already: CalendarClashEvent?
    var clashes: [CalendarClashEvent] = []

    var isEmpty: Bool { already == nil && clashes.isEmpty }
}

nonisolated enum CalendarClash {
    static let most = 3
    private static let day = 86_400

    static func check(_ draft: CalendarClashDraft, _ events: [CalendarClashEvent]) -> CalendarClashResult {
        let live = events.filter { !$0.cancelled && !$0.declined }
        let name = key(draft.title)
        let already = name.isEmpty ? nil : live
            .filter { $0.allDay == draft.allDay && $0.start == draft.start && key($0.title) == name }
            .min { $0.id < $1.id }
        guard !draft.allDay else { return CalendarClashResult(already: already) }
        let clashes = live
            .filter { event in
                event != already && event.busy && !event.allDay && event.end - event.start < day
                    && (event.end == event.start ? event.start >= draft.start && event.start < draft.end
                                                 : event.start < draft.end && event.end > draft.start)
            }
            .sorted { ($0.start, key($0.title), $0.id) < ($1.start, key($1.title), $1.id) }
        return CalendarClashResult(already: already, clashes: Array(clashes.prefix(most)))
    }

    /// A name with its spaces, marks and capitals set aside.
    static func key(_ title: String) -> String {
        String(String.UnicodeScalarView(IdeaSuggestions.fold(title).unicodeScalars.filter(CharacterSet.alphanumerics.contains)))
    }
}
