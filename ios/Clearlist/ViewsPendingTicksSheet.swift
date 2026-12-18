//
//  ViewsPendingTicksSheet.swift
//  Clearlist
//
//  Ticks that wait for an admin (docs/groups/DESIGN.md D33, §5.3 8; scope 21): the banner on the list ("{n} ticks to
//  approve", Review), and the sheet where an admin approves or rejects each one or all of them. The ticker withdraws
//  their own from the row's menu. Words are OWNER REVIEW.
//
//  Identifiers: `pending-banner`, `pending-review`, `pending-sheet`, `pending-row-<name>`, `pending-approve-<name>`,
//  `pending-reject-<name>`, `pending-approve-all`.
//

import SwiftUI

/// One waiting tick, as the sheet draws it.
struct PendingTickRow: Identifiable, Equatable {
    let id: UUID
    let itemName: String
    let emoji: String
    let tickerName: String?
    let at: Date?
}

/// "{n} ticks to approve" with a Review button, above the list for admins.
struct PendingTicksBanner: View {
    let count: Int
    let onReview: () -> Void

    var body: some View {
        let theme = Theme.current
        HStack(spacing: 10) {
            Image(systemName: "clock.badge.checkmark").foregroundStyle(theme.accent).accessibilityHidden(true)
            Text(count == 1 ? "1 tick to approve" : "\(count) ticks to approve")   // OWNER REVIEW
                .appFont(size: 14, weight: .semibold)
            Spacer(minLength: 8)
            Button("Review", action: onReview)
                .appFont(size: 14, weight: .semibold)
                .frame(minHeight: 44)
                .accessibilityIdentifier("pending-review")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 4)
        .styledCard(fill: theme.field)
        .padding(.horizontal, 16)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("pending-banner")
    }
}

/// The review sheet's content: pure, so the gallery draws it from values.
struct PendingTicksContent: View {
    var rows: [PendingTickRow]
    var message: String?
    var onApprove: (PendingTickRow) -> Void = { _ in }
    var onReject: (PendingTickRow) -> Void = { _ in }
    var onApproveAll: () -> Void = {}

    var body: some View {
        let theme = Theme.current
        List {
            if let message {
                Section { Text(message).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            Section {
                ForEach(rows) { row in
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.emoji.isEmpty ? row.itemName : "\(row.emoji) \(row.itemName)")
                                .appFont(size: 16, weight: .semibold)
                            Text(ItemRow<EmptyView>.pendingText(by: row.tickerName))
                                .appFont(size: 12)
                                .foregroundStyle(theme.textSecondary)
                        }
                        Spacer(minLength: 8)
                        Button { onReject(row) } label: { Image(systemName: "xmark.circle") }
                            .buttonStyle(.borderless)
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityLabel("Reject \(row.itemName)")
                            .accessibilityIdentifier("pending-reject-\(row.itemName)")
                        Button { onApprove(row) } label: { Image(systemName: "checkmark.circle.fill") }
                            .buttonStyle(.borderless)
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityLabel("Approve \(row.itemName)")
                            .accessibilityIdentifier("pending-approve-\(row.itemName)")
                    }
                    .swipeActions(edge: .leading) {
                        Button { onApprove(row) } label: { Label("Approve", systemImage: "checkmark") }.tint(.green)
                    }
                    .swipeActions(edge: .trailing) {
                        Button(role: .destructive) { onReject(row) } label: { Label("Reject", systemImage: "xmark") }
                    }
                    .accessibilityIdentifier("pending-row-\(row.itemName)")
                }
                if rows.isEmpty {
                    Text("Nothing is waiting.")   // OWNER REVIEW
                        .appFont(size: 15)
                        .foregroundStyle(theme.textSecondary)
                        .frame(minHeight: 44)
                }
            }
            .styledRow()
            if rows.count > 1 {
                Section {
                    Button("Approve all", action: onApproveAll)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("pending-approve-all")
                }
                .styledRow()
            }
        }
        .styledList()
        .accessibilityIdentifier("pending-sheet")
    }
}

/// The sheet on a list: its waiting ticks, from the items on this device.
struct PendingTicksSheet: View {
    let list: ClearList
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Environment(\.dismiss) private var dismiss
    @State private var message: String?

    private var waiting: [ListItem] {
        list.items.filter(\.isTickPending).sorted { ($0.tickPendingAt ?? .distantPast) < ($1.tickPendingAt ?? .distantPast) }
    }

    private var rows: [PendingTickRow] {
        waiting.map { PendingTickRow(id: $0.id, itemName: $0.name, emoji: $0.emoji, tickerName: $0.tickPendingName, at: $0.tickPendingAt) }
    }

    var body: some View {
        NavigationStack {
            PendingTicksContent(rows: rows, message: message,
                                onApprove: { review([$0], .confirm) }, onReject: { review([$0], .reject) },
                                onApproveAll: { review(rows, .confirm) })
                .navigationTitle("Ticks to approve")   // OWNER REVIEW
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar { ToolbarItem(placement: .confirmationAction) { BarButton("Done", systemImage: "checkmark") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private func review(_ chosen: [PendingTickRow], _ action: GroupWire.ReviewAction) {
        let items = waiting.filter { item in chosen.contains { $0.id == item.id } }
        Task {
            do { try await engine.reviewTicks(items, in: list, action: action); message = nil } catch {
                message = error.localizedDescription
            }
        }
    }
}

/// The list screen's sheets for item rules, as one modifier so the screen's own modifier chain stays short enough to
/// type-check: "Done and removed", List Rules and the ticks to approve, and the engine's notices (the server kept an
/// item as it was, or made a tick wait; docs/groups/DESIGN.md D22, D33).
struct ListRulesSheets: ViewModifier {
    let list: ClearList
    @Binding var showHistory: Bool
    @Binding var showRules: Bool
    @Binding var showPending: Bool
    var toast: (String) -> Void
    @ObservedObject private var engine = SharedListSyncEngine.shared

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $showHistory) {
                NavigationStack {
                    ItemHistoryView(list: list)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { BarButton("Done", systemImage: "checkmark") { showHistory = false } } }
                }
            }
            .sheet(isPresented: $showRules) {
                NavigationStack {
                    ListRulesView(list: list)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { BarButton("Done", systemImage: "checkmark") { showRules = false } } }
                }
            }
            .sheet(isPresented: $showPending) { PendingTicksSheet(list: list) }
            .onChange(of: engine.itemNotice) { _, notice in
                guard let notice, notice.listID == list.id else { return }
                toast(notice.text)
                engine.clearItemNotice(notice.id)
            }
    }
}
