//
//  ViewsInboxSheet.swift
//  Clearlist
//
//  The Smart Inbox's one surface (S1-12): a compact sheet, opened from a discreet toolbar icon on Home. No tab, no
//  banner, no alert; the icon carries a count of what needs the person and nothing else. Questions about where
//  something goes are grouped in one section.
//
//  Identifiers: `inbox-button` (Home toolbar; its VoiceOver value reads the count), `inbox-badge`, `inbox-sheet`,
//  `inbox-done`, `inbox-empty`, `inbox-refresh-error`, and the row identifiers in `ViewsInboxRow.swift`.
//

import SwiftData
import SwiftUI

/// The count on the toolbar icon. Hidden from VoiceOver: the icon's value says the same.
struct InboxBadge: View {
    let count: Int

    var body: some View {
        if let text = InboxSheetModel.badge(count) {
            Text(text)
                .appFont(size: 11, weight: .bold)
                .foregroundStyle(Color.white)
                .padding(.horizontal, 5)
                .frame(minWidth: 16, minHeight: 16)
                .background(Theme.current.accentFill, in: Capsule())
                .offset(x: 6, y: -4)
                .accessibilityHidden(true)
                .accessibilityIdentifier("inbox-badge")
        }
    }
}

struct InboxSheet: View {
    let store: InboxStore
    /// Opens a list or trip on Home; the sheet has closed by then.
    let openList: (UUID) -> Void
    /// A pending camera request (S2-06's "Scan with ClearList"): the sheet opens the scanner once.
    @Binding var launchScanner: Bool

    @Environment(\.dismiss) private var dismiss
    @State private var receipt: Receipt?
    @State private var capture = InboxCaptureModel()

    var body: some View {
        NavigationStack {
            Group {
                if InboxSheetModel.grouped(store.rows).isEmpty {
                    emptyState
                } else {
                    content
                }
            }
            .safeAreaInset(edge: .top, spacing: 0) { InboxCaptureStatus(model: capture) }
            .inboxCapturePresentations(capture, launchScanner: $launchScanner)
            .navigationTitle("Inbox")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    InboxAddButton(model: capture)
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                        .accessibilityIdentifier("inbox-done")
                }
            }
            .navigationDestination(item: $receipt) { ReceiptDetailView(receipt: $0) }
        }
        .accessibilityIdentifier("inbox-sheet")
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .task { await store.refresh() }
    }

    private var content: some View {
        List {
            if store.lastError != nil {
                Text("ClearList couldn't refresh your inbox. Pull down to try again.")
                    .appFont(size: 13)
                    .foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("inbox-refresh-error")
            }
            ForEach(InboxSheetModel.grouped(store.rows), id: \.group) { section in
                Section {
                    ForEach(section.rows) { row in
                        InboxRowView(row: row, store: store, openList: { id in
                            dismiss()
                            openList(id)
                        }, openReceipt: { receipt = $0 })
                    }
                } header: {
                    Text(section.group.title)
                } footer: {
                    if section.group == .questions {
                        Text("ClearList wasn't sure where these go. Nothing is filed until you answer.")
                    }
                }
            }
        }
        .refreshable { await store.refresh() }
    }

    private var emptyState: some View {
        ContentUnavailableView("Nothing to Review", systemImage: "tray",
                               description: Text("Things you send to ClearList show up here while they're filed."))
            .accessibilityIdentifier("inbox-empty")
    }
}
