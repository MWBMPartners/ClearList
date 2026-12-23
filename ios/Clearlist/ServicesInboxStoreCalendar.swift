//
//  ServicesInboxStoreCalendar.swift
//  Clearlist
//
//  The Smart Inbox and the phone's calendar (ClearList V2; ARCHITECTURE A9): the line on a suggestion, the question
//  after the tap, what is kept of an added event, and Undo. The rules are `InboxCalendarKeeper`'s; this ties them to
//  the account and the screen. With V2 off, nothing here asks for access or reads the calendar.
//

import Foundation

/// An Undo that waits for an answer: these entries changed since ClearList added them.
struct InboxCalendarAsk: Equatable, Identifiable {
    var action: UUID
    var events: [InboxKeptEvent]
    var id: String { "\(action.uuidString) \(events.first?.id ?? "")" }
}

extension InboxStore {
    /// The lines for an action's calendar entries. Never asks for access.
    func calendarNotices(for action: InboxActionRow) async -> [InboxCalendarNotice] {
        guard destinationsOn() else { return [] }
        var notices: [InboxCalendarNotice] = []
        for draft in calendarDrafts(for: action) {
            if let notice = await phoneCalendar.notice(draft) { notices.append(notice) }
        }
        return notices
    }

    func calendarNoticeShown(_ notice: InboxCalendarNotice) {
        if !calendarSeen.contains(notice) { calendarSeen.append(notice) }
    }

    /// The person tapped to add to the calendar: what was on screen up to now is what they have seen.
    func calendarTapped() { calendarSeenAtTap = calendarSeen }

    /// Before the editor opens. Asks for access the first time, and answers what to ask the person first, if anything.
    func prepareCalendar(_ draft: CalendarDraft) async -> InboxCalendarNotice? {
        guard destinationsOn() else { return nil }
        let asked = phoneCalendar.calendar.access() == .notAsked
        let notice = await phoneCalendar.prepare(draft)
        if asked { calendarRevision += 1 }
        return notice.flatMap { calendarSeenAtTap.contains($0) ? nil : $0 }
    }

    /// The editor saved an entry: kept, so Undo can take it back.
    func calendarAdded(_ eventID: String, for action: UUID) async {
        let account = currentAccount
        guard destinationsOn(), account != "guest" else { return }
        await phoneCalendar.added(eventID, for: action, scope: account)
        // Signed out meanwhile: nothing of that account stays.
        if currentAccount != account { InboxCalendarKept.removeAll(scope: account, defaults: phoneCalendar.defaults) }
        calendarRevision += 1
    }

    /// Whether Undo can take the calendar entry back from here.
    func holdsCalendarEvent(_ action: UUID) -> Bool {
        _ = calendarRevision
        return phoneCalendar.calendar.access() == .full && !phoneCalendar.kept(scope: currentAccount).events(action).isEmpty
    }

    /// `entryStays`: an entry may be there that this phone never kept (access was refused, or another device added it).
    /// The card said before the tap that Undo can't remove it, and the notice says so again.
    func removeFromCalendar(_ action: UUID, scope: String, entryStays: Bool) async {
        let results = await phoneCalendar.undo(action, scope: scope)
        guard currentAccount == scope, !results.isEmpty || entryStays else { return }
        calendarNotes[action] = results.isEmpty ? InboxDestinationText.calendarStays : InboxCalendarText.undone(results)
        let changed = results.compactMap { if case .changed(let event) = $0 { event } else { nil } }
        if !changed.isEmpty { calendarAsk = InboxCalendarAsk(action: action, events: changed) }
        sayUndone(action)
        calendarRevision += 1
    }

    /// The answer about the first changed entry: remove it, or leave it.
    func answerCalendarAsk(_ ask: InboxCalendarAsk, remove: Bool) async {
        let account = currentAccount
        guard let event = ask.events.first else { return }
        calendarAsk = nil
        var line = InboxCalendarText.kept
        if remove {
            let result = await phoneCalendar.remove(event, evenIfChanged: true)
            line = InboxCalendarText.undone([result]) ?? line
        }
        guard currentAccount == account else { return }
        let kept = phoneCalendar.kept(scope: account)
        kept.set(kept.events(ask.action).filter { $0.id != event.id }, for: ask.action)
        let said = calendarNotes[ask.action]
        calendarNotes[ask.action] = said.map { $0.contains(line) ? $0 : "\($0) \(line)" } ?? line
        sayUndone(ask.action)
        if ask.events.count > 1 { calendarAsk = InboxCalendarAsk(action: ask.action, events: Array(ask.events.dropFirst())) }
        calendarRevision += 1
    }

    /// Consent withdrawn: what is kept of added entries goes.
    func forgetKeptCalendar() {
        InboxCalendarKept.removeAll(scope: currentAccount, defaults: phoneCalendar.defaults)
        calendarNotes = [:]
        calendarAsk = nil
        calendarRevision += 1
    }
}
