//
//  ViewsInboxCalendar.swift
//  Clearlist
//
//  The Smart Inbox's calendar line and the question Undo asks (ARCHITECTURE A9). A line is an icon and words, never
//  colour alone. Identifiers: `inbox-already-<id>`, `inbox-clash-<id>` (`<id>` is the lower-case action id).
//

import SwiftUI

/// "Already in your calendar" and "At the same time: …". Nothing when there is nothing to say.
struct InboxCalendarLines: View {
    let notices: [InboxCalendarNotice]
    let store: InboxStore
    let id: String

    var body: some View {
        ForEach(Array(notices.enumerated()), id: \.offset) { _, notice in
            VStack(alignment: .leading, spacing: 4) {
                if notice.result.already != nil {
                    line(InboxCalendarText.already, "calendar.badge.checkmark").accessibilityIdentifier("inbox-already-\(id)")
                }
                if !notice.result.clashes.isEmpty {
                    line(InboxCalendarText.clash(notice.result.clashes), "exclamationmark.triangle")
                        .accessibilityIdentifier("inbox-clash-\(id)")
                }
            }
            .onAppear { store.calendarNoticeShown(notice) }
            .onChange(of: notice) { store.calendarNoticeShown(notice) }
        }
    }

    private func line(_ text: String, _ symbol: String) -> some View {
        Label {
            Text(text).fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: symbol).accessibilityHidden(true)
        }
        .appFont(size: 13, weight: .medium)
        .foregroundStyle(Color.warningText)
    }
}

extension InboxCalendarNotice {
    /// The lines as one message, for the question after the tap.
    var message: String {
        var lines: [String] = []
        if result.already != nil { lines.append(InboxCalendarText.already) }
        if !result.clashes.isEmpty { lines.append(InboxCalendarText.clash(result.clashes)) }
        return lines.joined(separator: "\n")
    }
}

extension View {
    /// Undo found an entry the person changed since: remove it, or leave it. `active` picks the one screen that asks.
    func inboxCalendarAsk(_ store: InboxStore, active: Bool) -> some View {
        alert(InboxCalendarText.changedTitle,
              isPresented: Binding(get: { active && store.calendarAsk != nil }, set: { _ in }),
              presenting: store.calendarAsk) { ask in
            Button(InboxCalendarText.removeAnyway, role: .destructive) { Task { await store.answerCalendarAsk(ask, remove: true) } }
            Button(InboxCalendarText.keep, role: .cancel) { Task { await store.answerCalendarAsk(ask, remove: false) } }
        } message: { ask in
            Text(InboxCalendarText.changed(ask.events.first?.title ?? ""))
        }
    }
}
