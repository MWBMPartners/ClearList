//
//  UtilitiesCalendarDraft.swift
//  Clearlist
//
//  `BookingShape`'s calendar entry as the exact fields the platform's event editor is opened with. The person sees and
//  can change all of them there before anything is saved. Android: `core/features-logic` `CalendarDraft.kt`, on
//  ClearlistTests/DestinationVectors.json.
//
//  The rules:
//  - No printed start time: all day. The last day is the printed end date (kept inclusive in `lastDate`), else the start.
//    EventKit takes local midnight of the first and of the LAST day; Android takes UTC midnight of the first day and of
//    the day AFTER the last.
//  - No printed end: a timed event gets one hour, as the calendar apps default to, and `endAssumed` says so.
//  - A printed end date on a later day but no end time (a hotel's check-out): all day across the days, so no time is
//    made up; `droppedTime` keeps the printed start time for the screen to show.
//  - Different start and end zones: each end is turned into its instant in its own zone. The event is kept in the
//    start's zone; iOS events have only one.
//  - Clock changes: a time the clocks skip is one hour later, a time they repeat is the earlier one.
//  - The booking reference goes in the notes only when asked for.
//
//  Foundation only: no clock. The device's zone is passed in.
//

import Foundation

nonisolated struct CalendarDraftInput: Codable, Equatable, Sendable {
    var calendar: ShapeCalendar
    var deviceZone: String
    /// Used when the item has no title.
    var fallbackTitle: String?
    /// The line for the notes, as the screen words it.
    var reference: String?
    var includeReference: Bool?
}

nonisolated struct CalendarDraft: Codable, Equatable, Sendable {
    var title: String
    var allDay: Bool
    var startDate: String
    /// The last day the event is on.
    var lastDate: String
    var startZone: String
    var endZone: String
    var location: String?
    var notes: String?
    var endAssumed: Bool
    var droppedTime: String?
    /// Seconds since 1970, as `EKEvent.startDate` and `endDate` take them.
    var eventKitStart: Int
    var eventKitEnd: Int
    /// Seconds since 1970, for `CalendarContract`'s begin and end.
    var androidBegin: Int
    var androidEnd: Int

    static let defaultSeconds = 3600

    /// nil when there is no usable start date.
    static func make(_ input: CalendarDraftInput) -> CalendarDraft? {
        let entry = input.calendar
        guard let startDay = CivilDate.day(entry.startDate) else { return nil }
        func zone(_ name: String?) -> (name: String, zone: TimeZone)? {
            guard let name, BookingShape.isZone(name), let zone = TimeZone(identifier: name) else { return nil }
            return (name, zone)
        }
        let device = zone(input.deviceZone) ?? ("UTC", TimeZone(secondsFromGMT: 0)!)
        let startZone = zone(entry.startZone) ?? device
        let endZone = zone(entry.endZone) ?? startZone
        var endDay = entry.endDate.flatMap(CivilDate.day)
        if let day = endDay, abs(day - startDay) > BookingShape.maxSpanDays { endDay = nil }
        let startMinute = entry.allDay ? nil : entry.startTime.flatMap(CivilDate.minutes)
        let endMinute = entry.endTime.flatMap(CivilDate.minutes)

        var draft = CalendarDraft(
            title: BookingShape.clean(entry.title) ?? BookingShape.clean(input.fallbackTitle) ?? "",
            allDay: true, startDate: CivilDate.text(startDay), lastDate: CivilDate.text(startDay), startZone: "UTC",
            endZone: "UTC", location: BookingShape.clean(entry.place),
            notes: input.includeReference == true ? BookingShape.clean(input.reference) : nil, endAssumed: false,
            eventKitStart: 0, eventKitEnd: 0, androidBegin: 0, androidEnd: 0)

        if let startMinute, endMinute != nil || (endDay ?? startDay) <= startDay {
            let start = BookingShape.instant(startDay * 86_400 + startMinute * 60, startZone.zone)
            var end: Int?
            var lastDay = startDay
            if let endDay, let endMinute {
                let instant = BookingShape.instant(endDay * 86_400 + endMinute * 60, endZone.zone)
                if instant >= start {
                    end = instant
                    lastDay = endDay
                }
            }
            draft.allDay = false
            draft.lastDate = CivilDate.text(lastDay)
            draft.startZone = startZone.name
            draft.endZone = end == nil ? startZone.name : endZone.name
            draft.endAssumed = end == nil
            draft.eventKitStart = start
            draft.eventKitEnd = end ?? start + defaultSeconds
            draft.androidBegin = draft.eventKitStart
            draft.androidEnd = draft.eventKitEnd
        } else {
            let lastDay = max(endDay ?? startDay, startDay)
            draft.lastDate = CivilDate.text(lastDay)
            if startMinute != nil { draft.droppedTime = entry.startTime }
            draft.eventKitStart = BookingShape.instant(startDay * 86_400, device.zone)
            draft.eventKitEnd = BookingShape.instant(lastDay * 86_400, device.zone)
            draft.androidBegin = startDay * 86_400
            draft.androidEnd = (lastDay + 1) * 86_400
        }
        return draft
    }
}
