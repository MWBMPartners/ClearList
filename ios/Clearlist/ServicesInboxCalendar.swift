//
//  ServicesInboxCalendar.swift
//  Clearlist
//
//  The phone's calendar, for the Smart Inbox's Add to Calendar (ClearList V2; ARCHITECTURE A9). With full access it adds
//  two things: a line about what is already at that time, and Undo for the event ClearList added. Without it the flow is
//  the system's editor alone.
//
//  • Access is asked in one place: `InboxCalendarKeeper.prepare`, which only a tap on Add to Calendar reaches.
//  • Calendar Scanning stays a separate choice: before asking, its setting is written as off unless the person has set
//    it (it is on by default, and was harmless only while there was no access).
//  • Events are read on the phone, for the time of the thing being added only. Nothing read is sent or stored.
//  • What is kept is the added event's id, name and times, on this device, by account and action.
//
//  `EKEventStore` queries are synchronous, so they run off the main actor, each on a store of its own: a store doesn't
//  see what the editor's store saved until it is made (or reset) afterwards.
//

import Foundation
#if canImport(EventKit)
import EventKit
#endif

nonisolated enum InboxCalendarAccess: Sendable { case notAsked, full, refused }

/// An event as ClearList saved it, to tell whether it has changed since.
nonisolated struct InboxKeptEvent: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var start: Int
    var end: Int
    var allDay: Bool
    /// The same events that were there besides it when it was added: the person's own, never taken for it.
    var others: [String]?
}

/// An event as it is now.
nonisolated struct InboxFoundEvent: Equatable, Sendable {
    var event: InboxKeptEvent
    var repeats: Bool
    var hasGuests: Bool
}

nonisolated protocol InboxPhoneCalendar: Sendable {
    func access() -> InboxCalendarAccess
    /// The system's own prompt. True when full access was given.
    func requestAccess() async -> Bool
    /// Every event touching `from..<to` (seconds since 1970).
    func events(from: Int, to: Int) async -> [CalendarClashEvent]
    func event(id: String) async -> InboxFoundEvent?
    /// The events touching `from..<to`, as `event(id:)` gives them.
    func found(from: Int, to: Int) async -> [InboxFoundEvent]
    /// Removes that one event. False when the calendar wouldn't.
    func remove(id: String) async -> Bool
}

#if canImport(EventKit)
nonisolated struct SystemPhoneCalendar: InboxPhoneCalendar {
    func access() -> InboxCalendarAccess {
        switch EKEventStore.authorizationStatus(for: .event) {
        case .notDetermined: return .notAsked
        case .fullAccess: return .full
        default: return .refused
        }
    }

    func requestAccess() async -> Bool {
        await Task.detached(priority: .userInitiated) {
            (try? await EKEventStore().requestFullAccessToEvents()) ?? false
        }.value
    }

    /// A store of its own, off the main actor. It is held until `read` has finished: an event read after its store has
    /// gone comes back empty.
    private func withStore<T: Sendable>(_ read: @escaping @Sendable (EKEventStore) -> T) async -> T {
        await Task.detached(priority: .userInitiated) {
            let store = EKEventStore()
            return withExtendedLifetime(store) { read(store) }
        }.value
    }

    private static func matching(_ store: EKEventStore, _ from: Int, _ to: Int) -> [EKEvent] {
        store.events(matching: store.predicateForEvents(withStart: Date(timeIntervalSince1970: TimeInterval(from)),
                                                        end: Date(timeIntervalSince1970: TimeInterval(to)), calendars: nil))
    }

    func events(from: Int, to: Int) async -> [CalendarClashEvent] {
        guard access() == .full else { return [] }
        return await withStore { Self.matching($0, from, to).compactMap(Self.clashEvent) }
    }

    func event(id: String) async -> InboxFoundEvent? {
        guard access() == .full else { return nil }
        return await withStore { $0.event(withIdentifier: id).flatMap(Self.found) }
    }

    func found(from: Int, to: Int) async -> [InboxFoundEvent] {
        guard access() == .full else { return [] }
        return await withStore { Self.matching($0, from, to).compactMap(Self.found) }
    }

    func remove(id: String) async -> Bool {
        guard access() == .full else { return false }
        return await withStore { store in
            guard let event = store.event(withIdentifier: id) else { return false }
            return (try? store.remove(event, span: .thisEvent, commit: true)) != nil
        }
    }

    private static func seconds(_ date: Date) -> Int { Int(date.timeIntervalSince1970.rounded()) }

    private static func kept(_ event: EKEvent) -> InboxKeptEvent? {
        guard let id = event.eventIdentifier, let start = event.startDate, let end = event.endDate else { return nil }
        return InboxKeptEvent(id: id, title: event.title ?? "", start: seconds(start), end: seconds(end), allDay: event.isAllDay)
    }

    private static func found(_ event: EKEvent) -> InboxFoundEvent? {
        guard let kept = kept(event) else { return nil }
        return InboxFoundEvent(event: kept, repeats: event.hasRecurrenceRules || event.isDetached,
                               hasGuests: event.attendees?.contains { !$0.isCurrentUser } ?? false)
    }

    private static func clashEvent(_ event: EKEvent) -> CalendarClashEvent? {
        guard let start = event.startDate, let end = event.endDate else { return nil }
        // An all-day event's first day, as the thing's own all-day start says it: that day's midnight here.
        let from = event.isAllDay ? Calendar.current.startOfDay(for: start) : start
        return CalendarClashEvent(
            id: event.eventIdentifier ?? "", title: event.title ?? "", start: seconds(from), end: seconds(end),
            allDay: event.isAllDay, busy: event.availability != .free,
            declined: event.attendees?.first { $0.isCurrentUser }?.participantStatus == .declined,
            cancelled: event.status == .canceled)
    }
}
#endif

// MARK: - What is kept

/// The events ClearList added for one account, by action. On this device only, and gone with the inbox's other data.
nonisolated struct InboxCalendarKept: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String
    /// The most actions remembered; the oldest go first.
    static let most = 200

    private struct Entry: Codable { var events: [InboxKeptEvent]; var added: Date }

    private static func key(_ scope: String) -> String { "clearlist.inbox.calendar.\(scope)" }

    private func load() -> [String: Entry] {
        defaults.data(forKey: Self.key(scope)).flatMap { try? JSONDecoder().decode([String: Entry].self, from: $0) } ?? [:]
    }

    private func save(_ all: [String: Entry]) {
        if all.isEmpty { defaults.removeObject(forKey: Self.key(scope)) }
        else if let data = try? JSONEncoder().encode(all) { defaults.set(data, forKey: Self.key(scope)) }
    }

    func events(_ action: UUID) -> [InboxKeptEvent] { load()[action.uuidString.lowercased()]?.events ?? [] }

    func set(_ events: [InboxKeptEvent], for action: UUID) {
        var all = load()
        let key = action.uuidString.lowercased()
        all[key] = events.isEmpty ? nil : Entry(events: events, added: all[key]?.added ?? Date())
        if all.count > Self.most, let oldest = all.min(by: { $0.value.added < $1.value.added })?.key { all[oldest] = nil }
        save(all)
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: key(scope)) }
}

// MARK: - The rules

/// What the line on a suggestion, and the question after the tap, say about one calendar entry.
nonisolated struct InboxCalendarNotice: Equatable, Sendable {
    /// The thing, so a notice already seen is known again.
    var draft: CalendarClashDraft
    var result: CalendarClashResult
}

/// What Undo did with one added event.
nonisolated enum InboxCalendarUndo: Equatable, Sendable {
    case removed, gone, repeats, hasGuests, noAccess, failed
    /// Changed since: nothing is removed until the person says so.
    case changed(InboxKeptEvent)
}

struct InboxCalendarKeeper {
    /// Home and Settings' "Calendar Scanning".
    static let scanningKey = "clearlist.travelDetectionEnabled"

    let calendar: any InboxPhoneCalendar
    let defaults: UserDefaults

    func kept(scope: String) -> InboxCalendarKept { InboxCalendarKept(defaults: defaults, scope: scope) }

    static func clashDraft(_ draft: CalendarDraft) -> CalendarClashDraft {
        // An all-day entry's end is its last day's midnight: the day itself is inside.
        CalendarClashDraft(title: draft.title, start: draft.eventKitStart,
                           end: draft.eventKitEnd + (draft.allDay ? 86_400 : 0), allDay: draft.allDay)
    }

    /// What the calendar holds at this entry's time, or nil when there is nothing to say or no access. Never asks.
    func notice(_ draft: CalendarDraft) async -> InboxCalendarNotice? {
        guard calendar.access() == .full else { return nil }
        let thing = Self.clashDraft(draft)
        // The thing's own time only, a second either side so an event of no length at its start is seen.
        let events = await calendar.events(from: thing.start - 1, to: max(thing.end, thing.start) + 1)
        let result = CalendarClash.check(thing, events)
        return result.isEmpty ? nil : InboxCalendarNotice(draft: thing, result: result)
    }

    /// The person tapped Add to Calendar: asks for access the first time, then answers what to ask them about, if
    /// anything. Nil: open the editor.
    func prepare(_ draft: CalendarDraft) async -> InboxCalendarNotice? {
        if calendar.access() == .notAsked {
            // Before the prompt: whatever is answered there, it isn't a yes to scanning.
            if defaults.object(forKey: Self.scanningKey) == nil { defaults.set(false, forKey: Self.scanningKey) }
            _ = await calendar.requestAccess()
        }
        return await notice(draft)
    }

    /// The editor saved `eventID`: it is read back and kept, so it can be undone.
    func added(_ eventID: String, for action: UUID, scope: String) async {
        guard calendar.access() == .full, let found = await calendar.event(id: eventID) else { return }
        let store = kept(scope: scope)
        var event = found.event
        let others = await copies(of: event).map(\.event.id).filter { $0 != event.id }
        event.others = others.isEmpty ? nil : others
        store.set(store.events(action).filter { $0.id != event.id } + [event], for: action)
    }

    /// The events that look exactly like it: title, start, end and all day.
    private func copies(of kept: InboxKeptEvent) async -> [InboxFoundEvent] {
        await calendar.found(from: kept.start - 1, to: max(kept.end, kept.start) + 1).filter {
            $0.event.title == kept.title && $0.event.start == kept.start && $0.event.end == kept.end && $0.event.allDay == kept.allDay
        }
    }

    /// Takes back what was added for `action`. What is left to ask about (changed since) stays kept.
    func undo(_ action: UUID, scope: String) async -> [InboxCalendarUndo] {
        let store = kept(scope: scope)
        var results: [InboxCalendarUndo] = []
        var asking: [InboxKeptEvent] = []
        for event in store.events(action) {
            let result = await remove(event, evenIfChanged: false)
            if case .changed = result { asking.append(event) }
            results.append(result)
        }
        store.set(asking, for: action)
        return results
    }

    /// One added event, by A9's rules.
    func remove(_ kept: InboxKeptEvent, evenIfChanged: Bool) async -> InboxCalendarUndo {
        guard calendar.access() == .full else { return .noAccess }
        var found = await calendar.event(id: kept.id)
        let isCopy = found == nil
        if isCopy {
            // An identifier can change (a first sync, a move to another calendar). Only an exact copy is taken for it, never
            // one that was there before. Of several, there is no telling which is ours.
            let same = await copies(of: kept).filter { kept.others?.contains($0.event.id) != true }
            guard same.count < 2 else { return .failed }
            found = same.first
        }
        guard let now = found else { return .gone }
        if now.repeats { return .repeats }
        if now.hasGuests { return .hasGuests }
        var unchanged = now.event
        (unchanged.id, unchanged.others) = (kept.id, kept.others)
        // A copy may be the person's own, so it is asked about like a changed one.
        if !evenIfChanged && (isCopy || unchanged != kept) { return .changed(kept) }
        return await calendar.remove(id: now.event.id) ? .removed : .failed
    }
}

// MARK: - Words (OWNER REVIEW; docs/clearlist-v2/WORDING.md)

nonisolated enum InboxCalendarText {
    static let already = "Already in your calendar"
    static let askTitle = "Add to your calendar?"
    static let addAnyway = "Add Anyway"
    static let dontAdd = "Don\u{2019}t Add"
    static let changedTitle = "Changed in your calendar"
    static let removeAnyway = "Remove"
    static let keep = "Keep"
    static let kept = "Left in your calendar."
    static let untitled = "Untitled event"

    static func changed(_ title: String) -> String {
        "You\u{2019}ve changed \u{201C}\(title.isEmpty ? untitled : title)\u{201D} since it was added. Remove it anyway?"
    }

    /// "At the same time: Swimming, 10:30"
    static func clash(_ events: [CalendarClashEvent], locale: Locale = .current, zone: TimeZone = .current) -> String {
        var style = Date.FormatStyle(date: .omitted, time: .shortened, locale: locale)
        style.timeZone = zone
        let names = events.map { event in
            let name = event.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return "\(name.isEmpty ? untitled : name), \(Date(timeIntervalSince1970: TimeInterval(event.start)).formatted(style))"
        }
        return "At the same time: \(names.joined(separator: "; "))"
    }

    static func undone(_ results: [InboxCalendarUndo]) -> String? {
        var lines: [String] = []
        for result in results {
            let line: String?
            switch result {
            case .removed: line = "Removed from your calendar."
            case .gone: line = "It was already gone from your calendar."
            case .repeats: line = "This entry repeats, so delete it in Calendar."
            case .hasGuests: line = "Other people are invited, so delete it in Calendar."
            case .noAccess: line = "ClearList can\u{2019}t see your calendar now. Delete the entry in Calendar."
            case .failed: line = "ClearList couldn\u{2019}t remove it. Delete it in Calendar."
            case .changed: line = nil
            }
            if let line, !lines.contains(line) { lines.append(line) }
        }
        return lines.isEmpty ? nil : lines.joined(separator: " ")
    }
}
