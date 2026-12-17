//
//  UtilitiesTripAIEditForm.swift
//  Clearlist
//
//  The edit sheet's form for an AI suggestion (AI trips I2; API_CONTRACT §3.30 `edit`), as a pure value: what the
//  person changed becomes `TripAIChanges` (only what differs, the time group all together), and what the server
//  would refuse is a `problem` the sheet shows first (`name` 1-200, a timed draft on a day of its stop, an end after
//  its start and at most 8 hours later). Times are read in the chosen stop's zone. Android: `TripAiEditForm.kt`.
//

import Foundation

nonisolated struct TripAIEditStop: Equatable, Identifiable, Sendable {
    var id: UUID
    var name: String
    var days: [String]
    var zoneID: String

    var zone: TimeZone { TimeZone(identifier: zoneID) ?? .current }
}

nonisolated struct TripAIEditForm: Equatable, Sendable {
    enum Problem: Equatable, Sendable { case name, ends, tooLong, day }

    static let maxMinutes = 8 * 60
    static let maxNameScalars = 200

    var original: TripAISuggestion
    var stops: [TripAIEditStop]
    var name: String
    var stopID: UUID
    /// The day, nil for an Idea.
    var day: String?
    var timed: Bool
    var startMinute: Int
    var endMinute: Int
    var travelMode: String

    init(draft: TripAISuggestion, stops: [TripAIEditStop]) {
        original = draft
        self.stops = stops
        name = draft.name
        stopID = draft.listId
        day = draft.dayDate
        timed = draft.startAt != nil
        let zone = stops.first { $0.id == draft.listId }?.zone ?? TimeZone(identifier: draft.zone) ?? .current
        startMinute = draft.startAt.map { TripTime.minuteOfDay($0, zone: zone) } ?? 9 * 60
        endMinute = draft.endAt.map { TripTime.minuteOfDay($0, zone: zone) } ?? min(23 * 60 + 59, (draft.startAt == nil ? 9 * 60 : startMinute) + 60)
        travelMode = draft.travelMode
    }

    var stop: TripAIEditStop? { stops.first { $0.id == stopID } }
    private var zone: TimeZone { stop?.zone ?? TimeZone(identifier: original.zone) ?? .current }

    /// The instants the form asks for (nil when untimed or without a day).
    private var instants: (start: Date, end: Date)? {
        guard timed, let day, let start = TripTime.instant(day: day, minute: startMinute, zone: zone),
              let end = TripTime.instant(day: day, minute: endMinute, zone: zone) else { return nil }
        return (start, end)
    }

    var trimmedName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// What the server would refuse, first problem only.
    var problem: Problem? {
        if trimmedName.isEmpty || trimmedName.unicodeScalars.count > Self.maxNameScalars { return .name }
        if let day, let stop, !stop.days.contains(day) { return .day }
        if timed, day == nil { return .day }
        if timed, let instants {
            let span = instants.end.timeIntervalSince(instants.start)
            if span <= 0 { return .ends }
            if span > TimeInterval(Self.maxMinutes * 60) { return .tooLong }
        } else if timed {
            return .ends
        }
        return nil
    }

    /// Only what differs from the draft; nil when nothing does (or the form has a problem).
    var changes: TripAIChanges? {
        guard problem == nil else { return nil }
        var out = TripAIChanges()
        if trimmedName != original.name { out.name = trimmedName }
        if stopID != original.listId { out.listId = stopID }
        if travelMode != original.travelMode { out.travelMode = travelMode }
        let wanted = TripAIChanges.Time(dayDate: day, startAt: timed ? instants?.start : nil, endAt: timed ? instants?.end : nil)
        let was = TripAIChanges.Time(dayDate: original.dayDate, startAt: original.startAt, endAt: original.endAt)
        if wanted != was || stopID != original.listId { out.time = wanted }
        return out.isEmpty ? nil : out
    }
}
