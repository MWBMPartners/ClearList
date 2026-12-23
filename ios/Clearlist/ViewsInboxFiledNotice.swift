//
//  ViewsInboxFiledNotice.swift
//  Clearlist
//
//  "Added to <place> · Undo" after the Smart Inbox files something (ClearList V2 G8), on the screen the person is on:
//  over the tabs, and inside the inbox while its sheet covers them. It is announced to VoiceOver and stays long enough
//  to use. Words are OWNER REVIEW.
//
//  Identifiers: `inbox-filed`, `inbox-filed-undo`, `inbox-filed-close`.
//

import SwiftUI

struct InboxFiledNoticeView: View {
    let store: InboxStore
    /// This copy is inside the inbox sheet.
    var inSheet = false
    /// Something covers the notice (the calendar's editor): its time waits until it can be seen again.
    var covered = false

    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @State private var working = false

    private var seconds: Int { voiceOver ? 60 : 10 }
    private var shown: InboxFiledNotice? { inSheet || !store.isSheetOpen ? store.filed : nil }

    var body: some View {
        // A view even with no notice, so Undo's calendar question can outlast it.
        ZStack { content }
            .inboxCalendarAsk(store, active: !inSheet && !store.isSheetOpen)
    }

    @ViewBuilder
    private var content: some View {
        if let notice = shown {
            HStack(spacing: 12) {
                Text(notice.note ?? "Added to \(notice.place)")
                    .appFont(size: 15, weight: .semibold)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if notice.note == nil && store.canUndoFiled {
                    Button("Undo") {
                        working = true
                        Task {
                            await store.undoFiled()
                            working = false
                        }
                    }
                    .fontWeight(.semibold)
                    .foregroundStyle(Theme.current.accent)
                    .frame(minWidth: 44, minHeight: 44)
                    .disabled(working)
                    .accessibilityIdentifier("inbox-filed-undo")
                }
                Button { store.dismissFiled() } label: {
                    Image(systemName: "xmark").frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("Close")
                .accessibilityIdentifier("inbox-filed-close")
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .styledCard()
            .shadow(color: .black.opacity(0.15), radius: 8, y: 3)
            .padding(.horizontal, 16)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("inbox-filed")
            // The time runs only while this copy is the one on show.
            .task(id: "\(notice.serial) \(covered)") {
                guard !covered else { return }
                let undo = store.canUndoFiled && notice.note == nil ? ". Undo is available." : ""
                AccessibilityNotification.Announcement((notice.note ?? "Added to \(notice.place)") + undo).post()
                try? await Task.sleep(for: .seconds(seconds))
                if !Task.isCancelled { store.dismissFiled() }
            }
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }
}
